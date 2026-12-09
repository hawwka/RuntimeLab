import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import dev.runtimelab.protocol.Command;
import dev.runtimelab.protocol.ExperimentPreset;
import dev.runtimelab.protocol.Ndjson;
import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.protocol.WorkerMessage;
import dev.runtimelab.protocol.WorkerState;

class StandaloneLab {
    private static final Duration REPLY_TIMEOUT = Duration.ofSeconds(10);
    private final UUID epoch = UUID.randomUUID();
    private final ArrayBlockingQueue<Optional<WorkerMessage>> events = new ArrayBlockingQueue<>(64);
    private final GcSummaryPrinter gcSummaries = new GcSummaryPrinter(System.out);
    private final Process worker;
    private volatile IOException readerFailure;

    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            throw new IllegalArgumentException("This exercise uses fixed inputs");
        }
        Path jar = Path.of("backend/worker/target/runtimelab-worker.jar").toAbsolutePath();
        if (!Files.isRegularFile(jar)) {
            throw new IOException("Build the worker from the repository root with ./mvnw verify");
        }
        Path capture = Files.createTempDirectory(jar.getParent(), "standalone-");
        var lesson = new StandaloneLab(jar, capture);
        lesson.run();
        System.out.println("JFR recording " + capture.resolve("worker.jfr"));
    }

    private StandaloneLab(Path jar, Path capture) throws IOException {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", executable);
        worker = new ProcessBuilder(java.toString(), "-Xms64m", "-Xmx256m", "-XX:+UseG1GC",
                "-Xlog:disable", "-Xlog:jfr+startup=off",
                "-XX:StartFlightRecording=name=phase03,settings=default,maxage=2m,maxsize=16m,"
                        + "dumponexit=true,filename=worker.jfr",
                "-jar", jar.toString(), epoch.toString()).directory(capture.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        Thread.ofPlatform().daemon().name("lesson-events").start(this::readWorker);
    }

    private void run() throws Exception {
        try {
            var ready = (WorkerEvent.Ready) await(WorkerEvent.Ready.class::isInstance, REPLY_TIMEOUT).payload();
            System.out.printf("Worker %s | %s | %s | %s | %s%n", epoch, ready.identity().javaRuntimeVersion(),
                    ready.identity().javaVendor(), ready.identity().collectorNames(), ready.identity().heapFlags());
            showSample("Idle", nextSample());
            System.out.println("Prediction: matched runs target similar cumulative payload; Retention keeps the arrays reachable.");
            runPreset(ExperimentPreset.ALLOCATION);
            runPreset(ExperimentPreset.RETENTION);
            releaseAndRequestGc("Retention");
            runPreset(ExperimentPreset.GC);
            releaseAndRequestGc("GC");
            runPreset(ExperimentPreset.ALLOCATION_PRESSURE);
            System.out.println("Prediction: the byte cap stops Leak simulation near 16 s with 16384 arrays.");
            runPreset(ExperimentPreset.LEAK_SIMULATION);
            release("Leak simulation");
            send(new Command.Shutdown());
            if (!worker.waitFor(10, TimeUnit.SECONDS) || worker.exitValue() != 0) {
                throw new IOException("Worker did not exit successfully after shutdown");
            }
        } finally {
            if (worker.isAlive()) {
                try {
                    worker.getOutputStream().close();
                } finally {
                    if (!worker.waitFor(3, TimeUnit.SECONDS)) {
                        worker.destroyForcibly();
                        if (!worker.waitFor(3, TimeUnit.SECONDS)) {
                            throw new IOException("Worker did not terminate after forced cleanup");
                        }
                    }
                }
            }
        }
    }

    private void runPreset(ExperimentPreset preset) throws Exception {
        UUID runId = UUID.randomUUID();
        var config = preset.config().orElseThrow();
        System.out.printf("Running %s | %d B | %d MiB/s | %d s | retain=%s%n", preset.label(),
                config.payloadBytes(), config.allocationRateMiBps(), config.durationSeconds(), config.retain());
        send(new Command.Start(runId, config));
        var terminal = (WorkerState) await(event -> event instanceof WorkerState state
                && runId.equals(state.runId()) && state.stopReason() != null,
                Duration.ofSeconds(config.durationSeconds() + 10L)).payload();
        System.out.printf("%s finished | reason=%s | allocated=%d B | retained=%d B | arrays=%d%n",
                preset.label(), terminal.stopReason(), terminal.allocatedPayloadBytesThisRun(),
                terminal.retainedPayloadBytes(), terminal.retainedObjectCount());
        showSample(preset.label() + " after run", nextSample());
        if (terminal.runStatus() != WorkerState.RunStatus.COMPLETED) {
            throw new IOException("Preset ended in " + terminal.runStatus());
        }
    }

    private void release(String label) throws Exception {
        send(new Command.Release());
        await(event -> event instanceof WorkerEvent.Notice notice
                && notice.code() == WorkerEvent.NoticeCode.RETENTION_RELEASED, REPLY_TIMEOUT);
        showSample(label + " after release", nextSample());
    }

    private void releaseAndRequestGc(String label) throws Exception {
        release(label);
        send(new Command.RequestGc());
        WorkerMessage notice = await(event -> event instanceof WorkerEvent.Notice item
                && item.code() == WorkerEvent.NoticeCode.GC_REQUESTED, REPLY_TIMEOUT);
        System.out.println("GC request notice " + notice.timestamp() + " | look for a separate JFR event");
        for (int i = 0; i < 3; i++) {
            showSample(label + " after request", nextSample());
        }
    }

    private void send(Command command) throws Exception {
        UUID id = UUID.randomUUID();
        Ndjson.write(worker.getOutputStream(), new WorkerMessage(epoch, id, Instant.now(), command));
        var ack = (WorkerEvent.Ack) await(event -> event instanceof WorkerEvent.Ack item && id.equals(item.commandId()),
                REPLY_TIMEOUT).payload();
        if (ack.status() != WorkerEvent.AckStatus.ACCEPTED) {
            throw new IOException(command.getClass().getSimpleName() + " rejected with " + ack.reason());
        }
    }

    private WorkerEvent.Sample nextSample() throws Exception {
        return (WorkerEvent.Sample) await(WorkerEvent.Sample.class::isInstance, REPLY_TIMEOUT).payload();
    }

    private WorkerMessage await(Predicate<WorkerEvent> predicate, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            if (readerFailure != null) {
                throw readerFailure;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new IOException("Timed out waiting for worker output");
            }
            var item = events.poll(remaining, TimeUnit.NANOSECONDS);
            if (item == null) {
                throw new IOException("Timed out waiting for worker output");
            }
            if (item.isEmpty()) {
                throw new IOException("Worker stdout ended while waiting for an event", readerFailure);
            }
            WorkerMessage message = item.orElseThrow();
            if (!epoch.equals(message.workerEpoch()) || !(message.payload() instanceof WorkerEvent event)) {
                throw new IOException("Unexpected worker envelope");
            }
            if (event instanceof WorkerEvent.GcEvent gc) {
                gcSummaries.print(message.timestamp(), gc);
            }
            if (predicate.test(event)) {
                return message;
            }
        }
    }

    private void readWorker() {
        try (var stdout = new BufferedInputStream(worker.getInputStream())) {
            for (var item = Ndjson.read(stdout); item.isPresent(); item = Ndjson.read(stdout)) {
                if (!events.offer(item)) {
                    throw new IOException("Lesson event queue filled");
                }
            }
        } catch (IOException failure) {
            readerFailure = failure;
        } finally {
            events.offer(Optional.empty());
        }
    }

    private static void showSample(String label, WorkerEvent.Sample sample) {
        System.out.printf("%s sample | uptime=%s ms | heap used=%s B | committed=%s B | max=%s B"
                        + " | allocated=%d B | retained=%d B | arrays=%d%n",
                label, sample.uptimeMs(), sample.heap().usedBytes(), sample.heap().committedBytes(),
                sample.heap().maxBytes(), sample.allocatedPayloadBytesThisRun(), sample.retainedPayloadBytes(),
                sample.retainedObjectCount());
    }

    static final class GcSummaryPrinter {
        private static final int RECENT_GC_ID_LIMIT = 128;
        private final PrintStream out;
        private final LinkedHashSet<Long> printedGcIds = new LinkedHashSet<>();

        GcSummaryPrinter(PrintStream out) {
            this.out = out;
        }

        void print(Instant occurredAt, WorkerEvent.GcEvent gc) {
            if (gc.cycleDurationMs() == null || !printedGcIds.add(gc.gcId())) {
                return;
            }
            if (printedGcIds.size() > RECENT_GC_ID_LIMIT) {
                printedGcIds.removeFirst();
            }
            out.printf("JFR gcId=%d occurrence=%s cause=%s cycleMs=%s pauseSumMs=%s%n", gc.gcId(),
                    occurredAt, gc.cause(), gc.cycleDurationMs(), gc.pauseDurationMs());
        }
    }
}
