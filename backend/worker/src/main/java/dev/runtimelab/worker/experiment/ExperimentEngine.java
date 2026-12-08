package dev.runtimelab.worker.experiment;

import static dev.runtimelab.protocol.ExperimentConfig.MAX_RETAINED_OBJECTS;
import static dev.runtimelab.protocol.ExperimentConfig.MAX_RETAINED_PAYLOAD_BYTES;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

import dev.runtimelab.protocol.Command;
import dev.runtimelab.protocol.ExperimentConfig;
import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.protocol.WorkerEvent.Ack;
import dev.runtimelab.protocol.WorkerEvent.AckReason;
import dev.runtimelab.protocol.WorkerEvent.AckStatus;
import dev.runtimelab.protocol.WorkerEvent.Notice;
import dev.runtimelab.protocol.WorkerEvent.NoticeCode;
import dev.runtimelab.protocol.WorkerState;
import dev.runtimelab.protocol.WorkerState.RunStatus;
import dev.runtimelab.protocol.WorkerState.StopReason;

public final class ExperimentEngine implements AutoCloseable {
    private static final long TICK_MILLIS = 10;
    private static final Duration RETENTION_TTL = Duration.ofSeconds(60);
    private static final long GC_COOLDOWN_NANOS = Duration.ofSeconds(5).toNanos();

    private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("worker-experiment").factory());
    private final Consumer<WorkerEvent> publish;
    private final Consumer<Throwable> fail;
    private final LongSupplier nanoTime;
    private final Clock clock;
    private final Runnable requestCollection;
    private final Duration retentionTtl;
    private final ArrayList<byte[]> retained = new ArrayList<>(MAX_RETAINED_OBJECTS);

    // Publishing the batch makes the touched arrays escape even when retention is disabled.
    private volatile byte[][] transientBatch;
    private boolean closed;
    private Run run;
    private long retainedBytes;
    private Instant retentionExpiresAt;
    private ScheduledFuture<?> workloadTask;
    private ScheduledFuture<?> expiryTask;
    private UUID pendingStop;
    private boolean gcPending;
    private boolean gcRequested;
    private long lastGcRequest;

    public ExperimentEngine(Consumer<WorkerEvent> publish, Consumer<Throwable> fail) {
        this(publish, fail, System::nanoTime, Clock.systemUTC(), System::gc, RETENTION_TTL);
    }

    ExperimentEngine(Consumer<WorkerEvent> publish, Consumer<Throwable> fail, LongSupplier nanoTime,
                     Clock clock, Runnable requestCollection, Duration retentionTtl) {
        this.publish = publish;
        this.fail = fail;
        this.nanoTime = nanoTime;
        this.clock = clock;
        this.requestCollection = requestCollection;
        this.retentionTtl = retentionTtl;
        executor.setRemoveOnCancelPolicy(true);
    }

    public synchronized WorkerState snapshot() {
        return new WorkerState(WorkerState.WorkerStatus.READY, run == null ? RunStatus.IDLE : run.status,
                run == null ? null : run.id, run == null ? null : run.config,
                run == null ? 0 : run.allocatedBytes, retainedBytes, retained.size(),
                run == null ? null : run.reason, retentionExpiresAt);
    }

    public synchronized void publishSample(Function<WorkerState, WorkerEvent.Sample> sample) {
        if (!closed) {
            WorkerState state = snapshot();
            publish.accept(sample.apply(state));
            publish.accept(state);
        }
    }

    public synchronized void handle(UUID commandId, Command command) {
        if (closed) {
            return;
        }
        switch (command) {
            case Command.Start start -> start(commandId, start);
            case Command.Stop stop -> stop(commandId, stop);
            case Command.Release ignored -> release(commandId);
            case Command.RequestGc ignored -> requestGc(commandId);
            case Command.Shutdown ignored -> throw new IllegalArgumentException("Shutdown belongs to worker lifecycle");
        }
    }

    private void start(UUID commandId, Command.Start command) {
        if (running() || gcPending) {
            reject(commandId, AckReason.INVALID_STATE);
        } else if (retainedBytes != 0) {
            reject(commandId, AckReason.RETENTION_NOT_CLEARED);
        } else if (run != null && run.id.equals(command.runId())) {
            reject(commandId, AckReason.STALE_RUN_ID);
        } else {
            Run started = new Run(command.runId(), command.config(), nanoTime.getAsLong());
            run = started;
            workloadTask = executor.scheduleWithFixedDelay(() -> tick(started), 0, TICK_MILLIS, TimeUnit.MILLISECONDS);
            accept(commandId);
            publish.accept(snapshot());
        }
    }

    private void stop(UUID commandId, Command.Stop command) {
        if (run == null || !run.id.equals(command.runId())) {
            reject(commandId, AckReason.STALE_RUN_ID);
        } else if (!running() || pendingStop != null) {
            reject(commandId, AckReason.INVALID_STATE);
        } else {
            pendingStop = commandId;
            run.cancelled = true;
        }
    }

    private void release(UUID commandId) {
        if (running()) {
            reject(commandId, AckReason.INVALID_STATE);
            return;
        }
        accept(commandId);
        clearRetention(NoticeCode.RETENTION_RELEASED,
                retainedBytes > 0 ? "Retained references released" : "No retained references to release");
    }

    private void requestGc(UUID commandId) {
        if (running()) {
            reject(commandId, AckReason.INVALID_STATE);
        } else if (gcPending || (gcRequested && nanoTime.getAsLong() - lastGcRequest < GC_COOLDOWN_NANOS)) {
            reject(commandId, AckReason.GC_THROTTLED);
        } else {
            gcPending = true;
            executor.execute(this::invokeGc);
            accept(commandId);
        }
    }

    private void invokeGc() {
        try {
            synchronized (this) {
                if (closed) {
                    return;
                }
                gcRequested = true;
                lastGcRequest = nanoTime.getAsLong();
                publish.accept(new Notice(NoticeCode.GC_REQUESTED, "Explicit GC requested", null));
            }
            requestCollection.run();
        } catch (RuntimeException | OutOfMemoryError failure) {
            fail.accept(failure);
        } finally {
            synchronized (this) {
                gcPending = false;
            }
        }
    }

    private void tick(Run active) {
        try {
            allocateBatch(active);
        } catch (RuntimeException | OutOfMemoryError failure) {
            fail.accept(failure);
            throw failure;
        }
    }

    private void allocateBatch(Run active) {
        int budget;
        synchronized (this) {
            long elapsed = nanoTime.getAsLong() - active.startedNanos;
            if (closed || finishIfDone(active, elapsed)) {
                return;
            }
            int limit = active.config.retain() ? Math.min(MAX_RETAINED_OBJECTS - retained.size(),
                    Math.toIntExact((MAX_RETAINED_PAYLOAD_BYTES - retainedBytes) / active.config.payloadBytes()))
                    : Integer.MAX_VALUE;
            budget = active.pacer.take(elapsed, limit);
        }
        if (budget == 0) {
            return;
        }

        byte[][] batch = new byte[budget][];
        int count = 0;
        while (count < budget && !active.cancelled && nanoTime.getAsLong() - active.startedNanos < active.durationNanos) {
            byte[] payload = new byte[active.config.payloadBytes()];
            payload[0] = 1;
            payload[payload.length - 1] = 2;
            batch[count++] = payload;
        }
        transientBatch = batch;

        synchronized (this) {
            long bytes = Math.multiplyExact((long) count, active.config.payloadBytes());
            active.allocatedBytes = Math.addExact(active.allocatedBytes, bytes);
            if (active.config.retain()) {
                for (int i = 0; i < count; i++) {
                    retained.add(batch[i]);
                }
                retainedBytes = Math.addExact(retainedBytes, bytes);
            }
            Arrays.fill(batch, null);
            transientBatch = null;
            if (!closed) {
                finishIfDone(active, nanoTime.getAsLong() - active.startedNanos);
            }
        }
    }

    private boolean finishIfDone(Run active, long elapsed) {
        if (pendingStop != null) {
            finish(active, RunStatus.STOPPED, StopReason.STOP_REQUESTED);
        } else if (active.config.retain() && MAX_RETAINED_PAYLOAD_BYTES - retainedBytes < active.config.payloadBytes()) {
            finish(active, RunStatus.COMPLETED, StopReason.RETENTION_BYTE_LIMIT);
        } else if (active.config.retain() && retained.size() == MAX_RETAINED_OBJECTS) {
            finish(active, RunStatus.COMPLETED, StopReason.RETENTION_OBJECT_LIMIT);
        } else if (elapsed >= active.durationNanos) {
            finish(active, RunStatus.COMPLETED, StopReason.DURATION_ELAPSED);
        } else {
            return false;
        }
        return true;
    }

    private void finish(Run active, RunStatus status, StopReason reason) {
        workloadTask.cancel(false);
        active.status = status;
        active.reason = reason;
        if (retainedBytes > 0) {
            retentionExpiresAt = clock.instant().plus(retentionTtl);
            if (!closed) {
                expiryTask = executor.schedule(() -> expire(active), retentionTtl.toNanos(), TimeUnit.NANOSECONDS);
            }
        }
        publish.accept(snapshot());
        if (pendingStop != null) {
            accept(pendingStop);
            pendingStop = null;
        }
    }

    private synchronized void expire(Run finished) {
        if (!closed && run == finished && retentionExpiresAt != null) {
            clearRetention(NoticeCode.RETENTION_AUTO_CLEARED, "Retained references expired and were released");
        }
    }

    private void clearRetention(NoticeCode code, String message) {
        if (expiryTask != null) {
            expiryTask.cancel(false);
            expiryTask = null;
        }
        retained.clear();
        retainedBytes = 0;
        retentionExpiresAt = null;
        publish.accept(snapshot());
        publish.accept(new Notice(code, message, run == null ? null : run.id));
    }

    private boolean running() {
        return run != null && run.status == RunStatus.RUNNING;
    }

    private void accept(UUID commandId) {
        publish.accept(new Ack(commandId, AckStatus.ACCEPTED, null));
    }

    private void reject(UUID commandId, AckReason reason) {
        publish.accept(new Ack(commandId, AckStatus.REJECTED, reason));
    }

    @Override
    public void close() throws InterruptedException, IOException {
        synchronized (this) {
            closed = true;
            if (running()) {
                run.cancelled = true;
            }
            executor.shutdownNow();
        }
        if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
            throw new IOException("Timed out stopping worker experiment");
        }
        synchronized (this) {
            if (pendingStop != null) {
                finish(run, RunStatus.STOPPED, StopReason.STOP_REQUESTED);
            }
        }
    }

    private static final class Run {
        private final UUID id;
        private final ExperimentConfig config;
        private final long startedNanos;
        private final long durationNanos;
        private final AllocationPacer pacer;
        private volatile boolean cancelled;
        private RunStatus status = RunStatus.RUNNING;
        private StopReason reason;
        private long allocatedBytes;

        private Run(UUID id, ExperimentConfig config, long startedNanos) {
            this.id = id;
            this.config = config;
            this.startedNanos = startedNanos;
            durationNanos = TimeUnit.SECONDS.toNanos(config.durationSeconds());
            pacer = new AllocationPacer(config);
        }
    }
}
