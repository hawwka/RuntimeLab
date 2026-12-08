package dev.runtimelab.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.runtimelab.protocol.Command;
import dev.runtimelab.protocol.ExperimentConfig;
import dev.runtimelab.protocol.Ndjson;
import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.protocol.WorkerMessage;
import dev.runtimelab.protocol.WorkerPayload;
import dev.runtimelab.protocol.WorkerState;

class WorkerStartupIT {
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final Duration PROCESS_TIMEOUT = Duration.ofSeconds(10);

    @Test
    void startsPackagedWorkerWithG1SamplesAndFlushesShutdownAck(@TempDir Path directory) throws Exception {
        try (var worker = ChildWorker.start(directory, EPOCH.toString())) {
            WorkerEvent.Ready ready = worker.readReady();
            assertThat(ready.identity().javaRuntimeVersion()).isEqualTo(System.getProperty("java.runtime.version"));
            assertThat(ready.identity().javaVendor()).isEqualTo("Eclipse Adoptium");
            assertThat(ready.identity().vmName()).isNotBlank();
            assertThat(ready.identity().collectorNames()).contains("G1 Young Generation", "G1 Old Generation");
            assertThat(ready.identity().heapFlags()).containsExactly("-Xms64m", "-Xmx256m", "-XX:+UseG1GC");
            assertThat(ready.state().workerStatus()).isEqualTo(WorkerState.WorkerStatus.READY);
            assertThat(ready.state().runStatus()).isEqualTo(WorkerState.RunStatus.IDLE);

            var sample = (WorkerEvent.Sample) worker.await(WorkerEvent.Sample.class).payload();
            assertSample(sample, ready.identity());
            assertThat(worker.await(WorkerState.class).payload()).isEqualTo(ready.state());

            UUID shutdownId = worker.send(new Command.Shutdown(), EPOCH);
            WorkerMessage ack = worker.await(WorkerEvent.Ack.class);
            assertThat(ack.messageId()).isNotEqualTo(shutdownId);
            assertThat(ack.payload()).isEqualTo(new WorkerEvent.Ack(shutdownId, WorkerEvent.AckStatus.ACCEPTED, null));
            worker.assertExit(0);
            worker.assertStdoutContainsOnlyFrames();
            assertThat(worker.stderr()).contains("Using G1", "RuntimeLab worker started.", "workerEpoch=" + EPOCH);
        }
    }

    @Test
    void acceptsAnIdleReleaseAndKeepsSamplingUntilEof(@TempDir Path directory) throws Exception {
        try (var worker = ChildWorker.start(directory, EPOCH.toString())) {
            WorkerEvent.Ready ready = worker.readReady();
            UUID releaseId = worker.send(new Command.Release(), EPOCH);
            assertThat(worker.awaitAck(releaseId)).isEqualTo(
                    new WorkerEvent.Ack(releaseId, WorkerEvent.AckStatus.ACCEPTED, null));

            var sample = (WorkerEvent.Sample) worker.await(WorkerEvent.Sample.class).payload();
            assertSample(sample, ready.identity());
            worker.closeStdin();
            worker.assertExit(0);
            worker.assertStdoutContainsOnlyFrames();
        }
    }

    @Test
    void runsStopsReleasesAndStartsWithFreshCounters(@TempDir Path directory) throws Exception {
        try (var worker = ChildWorker.start(directory, EPOCH.toString())) {
            worker.readReady();
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            var retaining = new ExperimentConfig(1024, 4, 15, true);
            var allocating = new ExperimentConfig(1024, 4, 1, false);
            assertThat(worker.awaitAck(worker.send(new Command.Start(first, retaining), EPOCH)).status())
                    .isEqualTo(WorkerEvent.AckStatus.ACCEPTED);
            var running = (WorkerEvent.Sample) worker.await(event -> event instanceof WorkerEvent.Sample sample
                    && sample.retainedObjectCount() > 0).payload();
            assertThat(running.allocatedPayloadBytesThisRun()).isEqualTo(running.retainedPayloadBytes());
            assertThat(worker.awaitAck(worker.send(new Command.Start(second, allocating), EPOCH)).reason())
                    .isEqualTo(WorkerEvent.AckReason.INVALID_STATE);
            assertThat(worker.awaitAck(worker.send(new Command.Stop(second), EPOCH)).reason())
                    .isEqualTo(WorkerEvent.AckReason.STALE_RUN_ID);
            UUID stop = worker.send(new Command.Stop(first), EPOCH);
            WorkerState stopped = (WorkerState) worker.await(event -> event instanceof WorkerState state
                    && state.runStatus() == WorkerState.RunStatus.STOPPED).payload();
            assertThat(worker.awaitAck(stop).status()).isEqualTo(WorkerEvent.AckStatus.ACCEPTED);
            assertThat(stopped.stopReason()).isEqualTo(WorkerState.StopReason.STOP_REQUESTED);
            assertThat(stopped.retentionExpiresAt()).isNotNull();
            var afterStop = (WorkerEvent.Sample) worker.await(WorkerEvent.Sample.class).payload();
            assertThat(afterStop.allocatedPayloadBytesThisRun()).isEqualTo(stopped.allocatedPayloadBytesThisRun());
            assertThat(afterStop.retainedPayloadBytes()).isEqualTo(stopped.retainedPayloadBytes());
            assertThat(worker.awaitAck(worker.send(new Command.Start(second, allocating), EPOCH)).reason())
                    .isEqualTo(WorkerEvent.AckReason.RETENTION_NOT_CLEARED);
            assertThat(worker.awaitAck(worker.send(new Command.Release(), EPOCH)).status())
                    .isEqualTo(WorkerEvent.AckStatus.ACCEPTED);
            WorkerState released = (WorkerState) worker.await(event -> event instanceof WorkerState state
                    && state.retainedPayloadBytes() == 0).payload();
            assertThat(released.allocatedPayloadBytesThisRun()).isEqualTo(stopped.allocatedPayloadBytesThisRun());
            assertThat(released.retentionExpiresAt()).isNull();
            assertThat(worker.awaitAck(worker.send(new Command.Start(second, allocating), EPOCH)).status())
                    .isEqualTo(WorkerEvent.AckStatus.ACCEPTED);
            WorkerState started = (WorkerState) worker.await(event -> event instanceof WorkerState state
                    && state.runStatus() == WorkerState.RunStatus.RUNNING && second.equals(state.runId())).payload();
            assertThat(started.allocatedPayloadBytesThisRun()).isZero();
            WorkerState completed = (WorkerState) worker.await(event -> event instanceof WorkerState state
                    && state.runStatus() == WorkerState.RunStatus.COMPLETED).payload();
            assertThat(completed.allocatedPayloadBytesThisRun()).isPositive();
            assertThat(completed.retainedPayloadBytes()).isZero();
            assertThat(worker.awaitAck(worker.send(new Command.RequestGc(), EPOCH)).status())
                    .isEqualTo(WorkerEvent.AckStatus.ACCEPTED);
            worker.await(event -> event instanceof WorkerEvent.Notice notice
                    && notice.code() == WorkerEvent.NoticeCode.GC_REQUESTED);
            assertThat(worker.awaitAck(worker.send(new Command.RequestGc(), EPOCH)).reason())
                    .isEqualTo(WorkerEvent.AckReason.GC_THROTTLED);
            worker.closeStdin();
            worker.assertExit(0);
            worker.assertStdoutContainsOnlyFrames();
        }
    }

    @Test
    void exitsWhenStdoutDisconnectsEvenWhileStdinStaysOpen(@TempDir Path directory) throws Exception {
        try (var worker = ChildWorker.start(directory, EPOCH.toString())) {
            worker.readReady();
            worker.closeStdout();
            worker.assertExit(1);
            assertThat(worker.stderr()).contains("workerEpoch=" + EPOCH, "Could not write worker stdout");
        }
    }

    @ParameterizedTest
    @CsvSource({"malformed,MALFORMED_JSON", "oversize,FRAME_TOO_LARGE",
            "staleEpoch,WORKER_EPOCH_MISMATCH", "workerEvent,UNEXPECTED_MESSAGE_DIRECTION"})
    void invalidInputFailsTheWorkerEpoch(String input, String reason, @TempDir Path directory) throws Exception {
        try (var worker = ChildWorker.start(directory, EPOCH.toString())) {
            worker.readReady();
            switch (input) {
                case "malformed" -> worker.sendRaw("{bad}\n");
                case "oversize" -> worker.sendRaw(" ".repeat(Ndjson.MAX_FRAME_BYTES + 1));
                case "staleEpoch" -> worker.send(new Command.Shutdown(), UUID.randomUUID());
                case "workerEvent" -> worker.send(new WorkerEvent.Notice(WorkerEvent.NoticeCode.GC_REQUESTED,
                        "Unexpected direction", null), EPOCH);
                default -> throw new AssertionError(input);
            }
            worker.assertExit(1);
            worker.assertStdoutContainsOnlyFrames();
            assertThat(worker.stderr()).contains("workerEpoch=" + EPOCH, reason);
        }
    }

    @Test
    void invalidStartupEpochHasOnlyAStderrDiagnostic(@TempDir Path directory) throws Exception {
        try (var worker = ChildWorker.start(directory, "1-1-1-1-1")) {
            worker.assertExit(2);
            assertThat(worker.read(System.nanoTime() + PROCESS_TIMEOUT.toNanos())).isEmpty();
            assertThat(worker.stderr()).contains("Expected one worker epoch argument in UUID form.");
        }
    }

    private static void assertSample(WorkerEvent.Sample sample, WorkerEvent.WorkerIdentity identity) {
        assertUsage(sample.heap());
        assertUsage(sample.nonHeap());
        assertThat(sample.heap().maxBytes()).isPositive();
        assertThat(sample.uptimeMs()).isNotNegative();
        assertThat(sample.collectors()).extracting(WorkerEvent.CollectorStats::name)
                .containsExactlyElementsOf(identity.collectorNames());
        assertThat(sample.pools()).isNotEmpty().allSatisfy(pool -> assertUsage(pool.usage()));
        assertThat(sample.allocatedPayloadBytesThisRun()).isZero();
        assertThat(sample.retainedPayloadBytes()).isZero();
        assertThat(sample.retainedObjectCount()).isZero();
    }

    private static void assertUsage(WorkerEvent.MemoryUsage usage) {
        if (usage.usedBytes() != null && usage.committedBytes() != null) {
            assertThat(usage.usedBytes()).isBetween(0L, usage.committedBytes());
        }
        if (usage.committedBytes() != null && usage.maxBytes() != null) {
            assertThat(usage.committedBytes()).isBetween(0L, usage.maxBytes());
        }
    }

    private static final class ChildWorker implements AutoCloseable {
        private final Process process;
        private final Path stderr;
        private final InputStream stdout;
        private final ExecutorService pipe = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());

        private ChildWorker(Process process, Path stderr) {
            this.process = process;
            this.stderr = stderr;
            stdout = new BufferedInputStream(process.getInputStream());
        }

        static ChildWorker start(Path directory, String epoch) throws Exception {
            String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            Path java = Path.of(System.getProperty("java.home"), "bin", executable);
            Path jar = Files.copy(Path.of(System.getProperty("worker.jar")), directory.resolve("worker smoke test.jar"));
            Path stderr = directory.resolve("worker.stderr");
            var child = new ProcessBuilder(java.toString(), "-Xms64m", "-Xmx256m", "-XX:+UseG1GC",
                    "-Xlog:gc=info:stderr", "-jar", jar.toString(), epoch).redirectError(stderr.toFile()).start();
            return new ChildWorker(child, stderr);
        }

        WorkerEvent.Ready readReady() throws Exception {
            WorkerMessage first = read(System.nanoTime() + PROCESS_TIMEOUT.toNanos()).orElseThrow();
            assertThat(first.payload()).isInstanceOf(WorkerEvent.Ready.class);
            return (WorkerEvent.Ready) first.payload();
        }

        WorkerMessage await(Class<? extends WorkerEvent> payloadType) throws Exception {
            return await(payloadType::isInstance);
        }

        WorkerEvent.Ack awaitAck(UUID commandId) throws Exception {
            return (WorkerEvent.Ack) await(event -> event instanceof WorkerEvent.Ack ack
                    && commandId.equals(ack.commandId())).payload();
        }

        WorkerMessage await(Predicate<WorkerEvent> matches) throws Exception {
            long deadline = System.nanoTime() + PROCESS_TIMEOUT.toNanos();
            for (Optional<WorkerMessage> frame = read(deadline); frame.isPresent(); frame = read(deadline)) {
                WorkerMessage message = frame.orElseThrow();
                if (matches.test((WorkerEvent) message.payload())) {
                    return message;
                }
            }
            throw new AssertionError("Worker closed stdout before the expected event\n" + stderr());
        }

        Optional<WorkerMessage> read(long deadline) throws Exception {
            Optional<WorkerMessage> frame = pipe.submit(() -> Ndjson.read(stdout))
                    .get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            frame.ifPresent(message -> {
                assertThat(message.workerEpoch()).isEqualTo(EPOCH);
                assertThat(message.payload()).isInstanceOf(WorkerEvent.class);
            });
            return frame;
        }

        UUID send(WorkerPayload payload, UUID epoch) throws Exception {
            UUID id = UUID.randomUUID();
            Ndjson.write(process.getOutputStream(), new WorkerMessage(epoch, id, Instant.now(), payload));
            return id;
        }

        void sendRaw(String frame) throws Exception {
            var write = pipe.submit(() -> {
                process.getOutputStream().write(frame.getBytes(StandardCharsets.UTF_8));
                process.getOutputStream().flush();
                return null;
            });
            write.get(PROCESS_TIMEOUT.toNanos(), TimeUnit.NANOSECONDS);
        }

        void closeStdin() throws Exception {
            process.getOutputStream().close();
        }

        void closeStdout() throws Exception {
            stdout.close();
        }

        void assertExit(int expected) throws Exception {
            assertThat(process.waitFor(PROCESS_TIMEOUT.toNanos(), TimeUnit.NANOSECONDS))
                    .as("worker termination").isTrue();
            assertThat(process.exitValue()).as("worker exit code (stderr was %s)", stderr()).isEqualTo(expected);
        }

        void assertStdoutContainsOnlyFrames() throws Exception {
            long deadline = System.nanoTime() + PROCESS_TIMEOUT.toNanos();
            while (read(deadline).isPresent()) {
                // Every remaining line must parse as a worker event in this epoch.
            }
        }

        String stderr() throws Exception {
            return Files.readString(stderr);
        }

        @Override
        public void close() throws Exception {
            try {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    assertThat(process.waitFor(5, TimeUnit.SECONDS)).as("worker forced cleanup").isTrue();
                }
            } finally {
                pipe.shutdownNow();
                closeStdin();
                closeStdout();
            }
        }
    }
}
