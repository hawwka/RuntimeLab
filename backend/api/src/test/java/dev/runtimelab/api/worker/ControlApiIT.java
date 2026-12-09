package dev.runtimelab.api.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;

import dev.runtimelab.api.RuntimeLabApplication;
import dev.runtimelab.protocol.Ndjson;
import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.protocol.WorkerEvent.AckReason;
import dev.runtimelab.protocol.WorkerEvent.AckStatus;
import dev.runtimelab.protocol.WorkerMessage;
import dev.runtimelab.protocol.WorkerState.WorkerStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext
class ControlApiIT {
    private static final String RETAINING =
            """
            {"payloadBytes":1024,"allocationRateMiBps":4,"durationSeconds":30,"retain":true}
            """;
    private static final Duration WAIT = Duration.ofSeconds(15);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private ControlledWorkerLauncher launcher;
    @LocalServerPort
    private int port;
    private final HttpClient http = HttpClient.newHttpClient();
    private boolean started;

    @BeforeEach
    void freshWorker() throws Exception {
        if (started) {
            String previous = lab().path("workerEpoch").asString();
            accepted(post("/worker/reset", "{}"));
            awaitReadyAfter(previous);
        } else {
            awaitReadyAfter("");
            started = true;
        }
    }

    @AfterAll
    void closeHttpClient() {
        http.close();
    }

    @Test
    void shutdownReapsCurrentChild() throws Exception {
        Process child = null;
        try {
            try (var application = new SpringApplicationBuilder(RuntimeLabApplication.class, TestLaunchConfiguration.class)
                    .web(WebApplicationType.NONE).run()) {
                WorkerSupervisor worker = application.getBean(WorkerSupervisor.class);
                await().atMost(WAIT).until(() -> worker.snapshot().workerStatus() == WorkerStatus.READY);
                child = application.getBean(ControlledWorkerLauncher.class).current.get();
                assertThat(child.isAlive()).isTrue();
            }
            assertThat(child.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isZero();
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
                child.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void samplesStartsStopsReleasesAndThrottlesGc() throws Exception {
        assertHealthy();
        JsonNode worker = awaitLab(node -> assertThat(node.path("latestSample").isObject()).isTrue());
        assertThat(worker.at("/workerIdentity/javaRuntimeVersion").asString())
                .isEqualTo(System.getProperty("java.runtime.version"));
        assertThat(worker.at("/workerIdentity/heapFlags").toString())
                .isEqualTo("[\"-Xms64m\",\"-Xmx256m\",\"-XX:+UseG1GC\"]");
        assertThat(worker.at("/latestSample/payload/heap/maxBytes").asLong()).isPositive();
        assertThat(Instant.parse(worker.at("/latestSample/occurredAt").asString())).isNotNull();
        assertThat(Instant.parse(worker.at("/latestSample/receivedAt").asString())).isNotNull();
        assertThat(worker.at("/limits/payloadBytes/max").asInt()).isEqualTo(65_536);
        assertThat(worker.path("currentRun").isNull()).isTrue();

        JsonNode startedRun = accepted(post("/experiments", RETAINING));
        String runId = startedRun.path("runId").asString();
        UUID.fromString(runId);
        awaitLab(node -> {
            assertThat(node.at("/currentRun/runId").asString()).isEqualTo(runId);
            assertThat(node.at("/currentRun/runStatus").asString()).isEqualTo("RUNNING");
            assertThat(node.at("/currentRun/retainedPayloadBytes").asLong()).isPositive();
        });
        problem(post("/experiments", RETAINING), 409, "INVALID_STATE");
        problem(post("/memory/release", "{}"), 409, "INVALID_STATE");
        problem(post("/gc/request", "{}"), 409, "INVALID_STATE");
        problem(post("/experiments/" + UUID.randomUUID() + "/stop", "{}"), 409, "STALE_RUN_ID");
        assertThat(accepted(post("/experiments/" + runId + "/stop", "{}")).path("runId").asString())
                .isEqualTo(runId);
        JsonNode stopped = lab().path("currentRun");
        assertThat(stopped.path("runStatus").asString()).isEqualTo("STOPPED");
        assertThat(stopped.path("retentionExpiresAt").isString()).isTrue();
        problem(post("/experiments", RETAINING), 409, "RETENTION_NOT_CLEARED");
        assertThat(accepted(post("/memory/release", "{}")).path("runId").isNull()).isTrue();
        awaitLab(node -> {
            assertThat(node.at("/currentRun/retainedPayloadBytes").asLong()).isZero();
            assertThat(node.at("/currentRun/allocatedPayloadBytesThisRun").asLong())
                    .isEqualTo(stopped.path("allocatedPayloadBytesThisRun").asLong());
        });
        accepted(post("/gc/request", "{}"));
        problem(post("/gc/request", "{}"), 429, "GC_THROTTLED");
    }

    @Test
    void validatesJsonLimitsAndLocalOrigin() throws Exception {
        for (String invalid : new String[] {
                "{}", "null", "[]", RETAINING.replace("1024", "255"), RETAINING.replace("1024", "65537"),
                RETAINING.replace(":4", ":17"), RETAINING.replace(":30", ":0"),
                RETAINING.replace("1024", "\"1024\""), RETAINING.replace("1024", "1024.0"),
                RETAINING.replace(":true", ":null"), RETAINING.replace(":true", ":\"true\""),
                RETAINING.replace("\"retain\"", "\"other\""),
                RETAINING.replace("\"retain\":true", "\"retain\":true,\"retain\":false"),
                RETAINING + "{}", RETAINING + " ".repeat(1024)
        }) {
            problem(post("/experiments", invalid), 400, null);
        }
        problem(post("/experiments/1-1-1-1-1/stop", "{}"), 400, null);
        problem(post("/worker/reset", "[]"), 400, null);
        problem(post("/worker/reset", "{\"workerJar\":\"/other/path\"}"), 400, null);
        problem(post("/worker/reset", ""), 400, null);
        problem(send(request("/memory/release").POST(HttpRequest.BodyPublishers.ofString("{}")).build()), 415, null);
        for (String origin : new String[] {"https://example.test", "null", "http://127.0.0.1:5173"}) {
            HttpResponse<String> denied = send(mutation("/memory/release", "{}").header("Origin", origin).build());
            problem(denied, 403, null);
            assertThat(denied.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
        }
        problem(send(mutation("/memory/release", "{}").header("Sec-Fetch-Site", "cross-site").build()), 403, null);
        accepted(send(mutation("/memory/release", "{}").header("Origin", base())
                .header("Sec-Fetch-Site", "same-origin").build()));
        assertThat(lab().path("currentRun").isNull()).isTrue();
    }

    @Test
    void rejectsConcurrentMutationsAndReconcilesARealLateAck() throws Exception {
        try (FrameGate gate = launcher.holdNext(WorkerEvent.Ack.class)) {
            var start = http.sendAsync(mutation("/experiments", RETAINING).build(),
                    HttpResponse.BodyHandlers.ofString());
            WorkerEvent.Ack realAck = (WorkerEvent.Ack) gate.awaitFrame().payload();
            assertThat(realAck.status()).isEqualTo(WorkerEvent.AckStatus.ACCEPTED);
            problem(post("/memory/release", "{}"), 409, "MUTATION_PENDING");
            problem(post("/worker/reset", "{}"), 409, "MUTATION_PENDING");
            assertHealthy();

            JsonNode timedOut = problem(start.get(5, TimeUnit.SECONDS), 504, "ACK_TIMEOUT");
            assertThat(timedOut.path("commandId").asString()).isEqualTo(realAck.commandId().toString());
            assertThat(lab().path("commandOutcomeUnknown").asBoolean()).isTrue();
            assertThat(lab().path("pendingCommandId").asString()).isEqualTo(realAck.commandId().toString());
            problem(post("/experiments", RETAINING), 409, "MUTATION_PENDING");
            gate.close();
            String runId = timedOut.path("runId").asString();
            awaitLab(node -> {
                assertThat(node.path("pendingCommandId").isNull()).isTrue();
                assertThat(node.path("commandOutcomeUnknown").asBoolean()).isFalse();
                assertThat(node.at("/currentRun/runId").asString()).isEqualTo(runId);
                assertThat(node.at("/currentRun/runStatus").asString()).isEqualTo("RUNNING");
            });
            accepted(post("/experiments/" + runId + "/stop", "{}"));
        }
    }

    @ParameterizedTest
    @CsvSource({"ACCEPTED,", "REJECTED,INVALID_STATE"})
    void recordsLateGcDecision(AckStatus status, AckReason reason) throws Exception {
        String epoch = lab().path("workerEpoch").asString();
        if (status == AckStatus.REJECTED) {
            accepted(post("/experiments", RETAINING));
        }

        JsonNode result;
        try (FrameGate gate = launcher.holdNext(WorkerEvent.Ack.class)) {
            JsonNode timeout = problem(post("/gc/request", "{}"), 504, "ACK_TIMEOUT");
            WorkerEvent.Ack ack = (WorkerEvent.Ack) gate.awaitFrame().payload();
            String commandId = timeout.path("commandId").asString();
            assertThat(ack).isEqualTo(new WorkerEvent.Ack(UUID.fromString(commandId), status, reason));
            JsonNode pending = lab();
            assertThat(pending.path("pendingCommandId").asString()).isEqualTo(commandId);
            assertThat(pending.path("commandOutcomeUnknown").asBoolean()).isTrue();

            gate.close();
            JsonNode reconciled = awaitLab(node -> {
                assertThat(node.path("pendingCommandId").isNull()).isTrue();
                assertThat(node.path("commandOutcomeUnknown").asBoolean()).isFalse();
            });
            result = reconciled.path("lastTimedOutCommandResult");
            assertThat(result).isEqualTo(JSON.valueToTree(ack));
        }

        if (status == AckStatus.ACCEPTED) {
            accepted(post("/memory/release", "{}"));
        } else {
            problem(post("/gc/request", "{}"), 409, "INVALID_STATE");
        }
        assertThat(lab().path("lastTimedOutCommandResult")).isEqualTo(result);
        accepted(post("/worker/reset", "{}"));
        assertThat(awaitReadyAfter(epoch).path("lastTimedOutCommandResult").isNull()).isTrue();
    }

    @Test
    void resetsAnActiveRunAndIgnoresTransportFromTheRetiredEpoch() throws Exception {
        JsonNode before = lab();
        String previous = before.path("workerEpoch").asString();
        Process old = launcher.current.get();
        accepted(post("/experiments", RETAINING));
        awaitLab(node -> assertThat(node.at("/currentRun/runStatus").asString()).isEqualTo("RUNNING"));
        try (FrameGate sample = launcher.holdNext(WorkerEvent.Sample.class)) {
            sample.awaitFrame();
            try (FrameGate ready = launcher.holdNext(WorkerEvent.Ready.class)) {
                assertThat(accepted(post("/worker/reset", "{}")).path("runId").isNull()).isTrue();
                assertThat(ready.awaitFrame().workerEpoch().toString()).isNotEqualTo(previous);
                assertThat(old.isAlive()).isFalse();
                assertThat(old.exitValue()).isZero();
                problem(post("/worker/reset", "{}"), 409, "MUTATION_PENDING");
                problem(post("/experiments", RETAINING), 409, "MUTATION_PENDING");
                sample.close();
                JsonNode starting = lab();
                assertThat(starting.path("currentRun").isNull()).isTrue();
                assertThat(starting.path("latestSample").isNull()).isTrue();
                assertThat(starting.path("stateSequence").asLong()).isGreaterThan(before.path("stateSequence").asLong());
            }
        }
        assertThat(awaitReadyAfter(previous).path("currentRun").isNull()).isTrue();
    }

    @Test
    void resetAbandonsAnUnknownCommandWithoutReplayingIt() throws Exception {
        String previous = lab().path("workerEpoch").asString();
        try (FrameGate ack = launcher.holdNext(WorkerEvent.Ack.class)) {
            assertThat(problem(post("/experiments", RETAINING), 504, "ACK_TIMEOUT").path("runId").isString())
                    .isTrue();
            assertThat(lab().path("commandOutcomeUnknown").asBoolean()).isTrue();
            accepted(post("/worker/reset", "{}"));
            awaitReadyAfter(previous);
        }
        JsonNode replacement = awaitLab(node -> assertThat(node.path("latestSample").isObject()).isTrue());
        assertThat(replacement.path("currentRun").isNull()).isTrue();
        assertThat(replacement.path("pendingCommandId").isNull()).isTrue();
        assertThat(replacement.path("commandOutcomeUnknown").asBoolean()).isFalse();
    }

    @Test
    void mismatchedAckFailsTheCurrentEpochAndUnblocksTheCaller() throws Exception {
        String previous = lab().path("workerEpoch").asString();
        Process invalid = launcher.current.get();
        launcher.corruptNextAck.set(true);
        problem(post("/memory/release", "{}"), 503, "WORKER_UNAVAILABLE");
        assertThat(lab().path("failureReason").asString()).isEqualTo("INVALID_PROTOCOL");
        assertThat(invalid.waitFor(5, TimeUnit.SECONDS)).isTrue();
        assertHealthy();
        accepted(post("/worker/reset", "{}"));
        awaitReadyAfter(previous);
    }

    @Test
    void reportsForcedExitAndStaysLiveUntilExplicitReset() throws Exception {
        JsonNode before = lab();
        Process failed = launcher.current.get();
        assertThat(failed.toHandle().destroyForcibly()).isTrue();
        assertThat(failed.waitFor(5, TimeUnit.SECONDS)).isTrue();
        JsonNode failure = awaitLab(node -> assertThat(node.path("workerStatus").asString()).isEqualTo("FAILED"));
        assertThat(failure.path("failureReason").asString()).isEqualTo("WORKER_EXITED");
        assertThat(failure.path("workerEpoch")).isEqualTo(before.path("workerEpoch"));
        assertThat(failure.path("workerIdentity")).isEqualTo(before.path("workerIdentity"));
        assertHealthy();
        problem(post("/memory/release", "{}"), 503, "WORKER_UNAVAILABLE");
        assertThat(launcher.current.get()).isSameAs(failed);
        accepted(post("/worker/reset", "{}"));
        awaitReadyAfter(before.path("workerEpoch").asString());
    }

    @Test
    void enforcesReadyDeadlineAndReapsTheChild() throws Exception {
        String previous = lab().path("workerEpoch").asString();
        String stalledEpoch;
        try (FrameGate ready = launcher.holdNext(WorkerEvent.Ready.class)) {
            accepted(post("/worker/reset", "{}"));
            stalledEpoch = ready.awaitFrame().workerEpoch().toString();
            assertThat(stalledEpoch).isNotEqualTo(previous);
            Process stalled = launcher.current.get();
            awaitLab(node -> assertThat(node.path("failureReason").asString()).isEqualTo("READY_TIMEOUT"));
            assertThat(stalled.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertHealthy();
        }
        accepted(post("/worker/reset", "{}"));
        awaitReadyAfter(stalledEpoch);
    }

    private JsonNode awaitReadyAfter(String oldEpoch) {
        return awaitLab(node -> {
            assertThat(node.path("workerStatus").asString()).isEqualTo("READY");
            assertThat(node.path("workerEpoch").asString()).isNotEqualTo(oldEpoch);
        });
    }

    private JsonNode awaitLab(Consumer<JsonNode> predicate) {
        var observed = new AtomicReference<JsonNode>();
        await().atMost(WAIT).untilAsserted(() -> {
            JsonNode current = lab();
            predicate.accept(current);
            observed.set(current);
        });
        return observed.get();
    }

    private void assertHealthy() throws Exception {
        var response = send(request("/health").GET().build());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(response.body()).path("status").asString()).isEqualTo("UP");
    }

    private JsonNode lab() throws Exception {
        var response = send(request("/lab").GET().build());
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private String base() {
        return "http://127.0.0.1:" + port;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base() + "/api/v1" + path)).timeout(Duration.ofSeconds(6));
    }

    private HttpRequest.Builder mutation(String path, String json) {
        return request(path).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json));
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        return send(mutation(path, json).build());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode accepted(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
        JsonNode receipt = JSON.readTree(response.body());
        assertThat(UUID.fromString(receipt.path("commandId").asString())).isNotNull();
        assertThat(Instant.parse(receipt.path("acceptedAt").asString())).isNotNull();
        return receipt;
    }

    private static JsonNode problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.path("status").asInt()).isEqualTo(status);
        if (code != null) {
            assertThat(body.path("code").asString()).isEqualTo(code);
        }
        return body;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestLaunchConfiguration {
        @Bean(destroyMethod = "cleanStaging")
        @Primary
        ControlledWorkerLauncher testWorkerLauncher() throws IOException {
            Path staging = Files.createTempDirectory("runtimelab-api-test");
            Path jar = Files.copy(Path.of(System.getProperty("worker.jar")), staging.resolve("real worker jar.jar"));
            return new ControlledWorkerLauncher(jar);
        }
    }

    private static final class ControlledWorkerLauncher extends WorkerLauncher {
        private final AtomicReference<Process> current = new AtomicReference<>();
        private final AtomicBoolean corruptNextAck = new AtomicBoolean();
        private final ConcurrentMap<Class<?>, FrameGate> gates = new ConcurrentHashMap<>();
        private final Path jar;

        ControlledWorkerLauncher(Path jar) {
            super(jar.toString());
            this.jar = jar;
        }

        void cleanStaging() throws IOException {
            Files.deleteIfExists(jar);
            Files.deleteIfExists(jar.getParent());
        }

        FrameGate holdNext(Class<? extends WorkerEvent> event) {
            var gate = new FrameGate(() -> gates.remove(event));
            assertThat(gates.putIfAbsent(event, gate)).isNull();
            return gate;
        }

        @Override
        Process start(UUID epoch) throws IOException {
            Process real = super.start(epoch);
            current.set(real);
            var stdout = new InputStream() {
                private ByteArrayInputStream frame = new ByteArrayInputStream(new byte[0]);

                @Override
                public int read(byte[] destination, int offset, int length) throws IOException {
                    if (frame.available() == 0) {
                        var next = Ndjson.read(real.getInputStream());
                        if (next.isEmpty()) {
                            return -1;
                        }
                        WorkerMessage message = next.orElseThrow();
                        FrameGate gate = gates.remove(message.payload().getClass());
                        if (gate != null) {
                            gate.capture(message);
                        }
                        if (message.payload() instanceof WorkerEvent.Ack ack && corruptNextAck.compareAndSet(true, false)) {
                            message = new WorkerMessage(message.workerEpoch(), message.messageId(), message.timestamp(),
                                    new WorkerEvent.Ack(UUID.randomUUID(), ack.status(), ack.reason()));
                        }
                        var bytes = new ByteArrayOutputStream();
                        Ndjson.write(bytes, message);
                        frame = new ByteArrayInputStream(bytes.toByteArray());
                    }
                    return frame.read(destination, offset, length);
                }

                @Override
                public int read() throws IOException {
                    byte[] single = new byte[1];
                    return read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
                }

                @Override
                public void close() throws IOException {
                    real.getInputStream().close();
                }
            };
            return new Process() {
                @Override public InputStream getInputStream() { return stdout; }
                @Override public OutputStream getOutputStream() { return real.getOutputStream(); }
                @Override public InputStream getErrorStream() { return real.getErrorStream(); }
                @Override public int waitFor() throws InterruptedException { return real.waitFor(); }
                @Override public boolean waitFor(long time, TimeUnit unit) throws InterruptedException {
                    return real.waitFor(time, unit);
                }
                @Override public int exitValue() { return real.exitValue(); }
                @Override public void destroy() { real.destroy(); }
                @Override public ProcessHandle toHandle() { return real.toHandle(); }
                @Override public long pid() { return real.pid(); }
            };
        }
    }

    private static final class FrameGate implements AutoCloseable {
        private final CountDownLatch captured = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private final Runnable remove;
        private WorkerMessage message;

        FrameGate(Runnable remove) {
            this.remove = remove;
        }

        void capture(WorkerMessage frame) throws IOException {
            message = frame;
            captured.countDown();
            try {
                if (!released.await(20, TimeUnit.SECONDS)) {
                    throw new IOException("Test did not release frame");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        }

        WorkerMessage awaitFrame() throws InterruptedException {
            assertThat(captured.await(WAIT.toSeconds(), TimeUnit.SECONDS)).as("observed real worker frame").isTrue();
            return message;
        }

        @Override
        public void close() {
            remove.run();
            released.countDown();
        }
    }
}
