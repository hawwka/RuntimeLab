package dev.runtimelab.api.worker;

import static dev.runtimelab.api.worker.WorkerCommandException.Reason.*;
import static dev.runtimelab.protocol.WorkerState.WorkerStatus.*;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import dev.runtimelab.protocol.Command;
import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.protocol.WorkerEvent.Ack;
import dev.runtimelab.protocol.WorkerMessage;
import dev.runtimelab.protocol.WorkerState;
import dev.runtimelab.protocol.WorkerState.WorkerStatus;

@Component
public final class WorkerSupervisor {
    private static final Logger LOG = LoggerFactory.getLogger(WorkerSupervisor.class);
    private static final long READY_TIMEOUT_NANOS = Duration.ofSeconds(10).toNanos();
    private static final long ACK_TIMEOUT_NANOS = Duration.ofSeconds(3).toNanos();

    // Lifecycle transitions admit at most one replacement, one failure cleanup and one ready timer.
    // The monitor protects the epoch, observed state and the single mutation slot. Pipe I/O stays outside it.
    private final ScheduledThreadPoolExecutor lifecycle = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("worker-lifecycle").factory());
    private final WorkerLauncher launcher;

    private WorkerStatus status = STARTING;
    private UUID epoch;
    private WorkerProcess child;
    private ScheduledFuture<?> readyTimeout;
    private long readyDeadline;
    private WorkerEvent.WorkerIdentity identity;
    private WorkerState state;
    private LabSnapshot.SampleReading latestSample;
    private WorkerFailure failureReason;
    private long stateSequence;
    private Pending pending;
    private Ack lastTimedOutCommandResult;
    private boolean resetting;
    private boolean closed;

    WorkerSupervisor(WorkerLauncher launcher) {
        this.launcher = launcher;
        lifecycle.setRemoveOnCancelPolicy(true);
    }

    @PostConstruct
    synchronized void start() {
        beginEpoch();
        lifecycle.execute(this::launch);
    }

    public synchronized LabSnapshot snapshot() {
        return new LabSnapshot(status, epoch, identity, failureReason, LabSnapshot.Limits.EXPERIMENT,
                LabSnapshot.CurrentRun.from(state), latestSample, stateSequence,
                pending == null ? null : pending.id, pending != null && pending.timedOut(), lastTimedOutCommandResult);
    }

    public synchronized CommandReceipt execute(Command command) {
        if (pending != null || resetting) {
            throw new WorkerCommandException(MUTATION_PENDING);
        }
        if (status != READY || closed) {
            throw new WorkerCommandException(WORKER_UNAVAILABLE);
        }
        var request = new Pending(command);
        pending = request;
        if (!child.offer(new WorkerMessage(epoch, request.id, Instant.now(), command))) {
            fail(epoch, WorkerFailure.IPC_FAILURE, "command queue full");
        }
        try {
            while (!request.resolved()) {
                long remaining = request.deadline - System.nanoTime();
                if (remaining <= 0) {
                    expire(request);
                } else {
                    TimeUnit.NANOSECONDS.timedWait(this, remaining);
                }
            }
        } catch (InterruptedException interrupted) {
            if (!request.resolved()) {
                expire(request);
            }
            Thread.currentThread().interrupt();
        }
        if (request.error != null) {
            throw request.error;
        }
        return request.receipt;
    }

    public synchronized CommandReceipt reset() {
        if (closed) {
            throw new WorkerCommandException(WORKER_UNAVAILABLE);
        }
        if (status == STARTING || resetting || (pending != null && !pending.timedOut())) {
            throw new WorkerCommandException(MUTATION_PENDING);
        }
        var receipt = new CommandReceipt(UUID.randomUUID(), Instant.now(), null);
        LOG.info("workerEpoch={} commandId={} reset accepted", epoch, receipt.commandId());
        pending = null;
        resetting = true;
        changeStatus(STOPPING);
        lifecycle.execute(this::replace);
        return receipt;
    }

    private void replace() {
        boolean stopped = stopChild();
        synchronized (this) {
            if (closed) {
                return;
            }
            if (!stopped) {
                fail(epoch, WorkerFailure.TERMINATION_FAILED, "previous child is still alive");
                return;
            }
            beginEpoch();
        }
        launch();
    }

    private void beginEpoch() {
        epoch = UUID.randomUUID();
        identity = null;
        state = null;
        latestSample = null;
        lastTimedOutCommandResult = null;
        failureReason = null;
        changeStatus(STARTING);
    }

    private void launch() {
        UUID launchingEpoch;
        synchronized (this) {
            if (closed) {
                return;
            }
            launchingEpoch = epoch;
        }
        try {
            Process process = launcher.start(launchingEpoch);
            var launched = new WorkerProcess(process, launchingEpoch,
                    (message, receivedAt) -> receive(launchingEpoch, message, receivedAt),
                    (reason, detail) -> fail(launchingEpoch, reason, detail));
            synchronized (this) {
                child = launched;
                if (!closed) {
                    readyDeadline = System.nanoTime() + READY_TIMEOUT_NANOS;
                    readyTimeout = lifecycle.schedule(
                            () -> checkReadyDeadline(launchingEpoch), READY_TIMEOUT_NANOS, TimeUnit.NANOSECONDS);
                }
            }
            LOG.info("workerEpoch={} pid={} started", launchingEpoch, process.pid());
            launched.start();
        } catch (IOException | RuntimeException failure) {
            fail(launchingEpoch, WorkerFailure.LAUNCH_FAILED, failure.toString());
        }
    }

    private synchronized void checkReadyDeadline(UUID sourceEpoch) {
        if (status == STARTING) {
            fail(sourceEpoch, WorkerFailure.READY_TIMEOUT, "ready deadline elapsed");
        }
    }

    private synchronized void receive(UUID sourceEpoch, WorkerMessage message, Instant receivedAt) {
        if (ignores(sourceEpoch)) {
            return;
        }
        if (!epoch.equals(message.workerEpoch()) || !(message.payload() instanceof WorkerEvent event)) {
            fail(sourceEpoch, WorkerFailure.INVALID_PROTOCOL, "unexpected message epoch or direction");
            return;
        }
        if (status == STARTING) {
            if (readyDeadline - System.nanoTime() <= 0) {
                fail(sourceEpoch, WorkerFailure.READY_TIMEOUT, "ready deadline elapsed");
            } else if (event instanceof WorkerEvent.Ready ready) {
                cancelReadyTimer();
                identity = ready.identity();
                state = ready.state();
                resetting = false;
                changeStatus(READY);
                LOG.info("workerEpoch={} ready", epoch);
            } else {
                fail(sourceEpoch, WorkerFailure.INVALID_PROTOCOL, "first message was not ready");
            }
            return;
        }
        switch (event) {
            case Ack ack -> acknowledge(ack, message.timestamp());
            case WorkerState observed -> {
                if (observed.workerStatus() != READY) {
                    fail(sourceEpoch, WorkerFailure.INVALID_PROTOCOL, "invalid worker status in state");
                } else {
                    state = observed;
                    stateSequence++;
                    if (pending != null && pending.awaitingState) {
                        pending = null;
                    }
                }
            }
            case WorkerEvent.Sample sample ->
                    latestSample = new LabSnapshot.SampleReading(message.timestamp(), receivedAt, sample);
            case WorkerEvent.Ready ignored ->
                    fail(sourceEpoch, WorkerFailure.INVALID_PROTOCOL, "duplicate ready message");
            case WorkerEvent.GcEvent ignored -> { } // Phase 05 publishes the timeline.
            case WorkerEvent.Notice ignored -> { }
        }
    }

    private void acknowledge(Ack ack, Instant acceptedAt) {
        Pending request = pending;
        if (request == null || request.awaitingState || !request.id.equals(ack.commandId())) {
            fail(epoch, WorkerFailure.INVALID_PROTOCOL, "unexpected acknowledgement commandId=" + ack.commandId());
            return;
        }
        if (!request.resolved() && request.deadline - System.nanoTime() <= 0) {
            expire(request);
        }
        boolean accepted = ack.status() == WorkerEvent.AckStatus.ACCEPTED;
        boolean timedOut = request.timedOut();
        if (timedOut) {
            lastTimedOutCommandResult = ack;
        } else if (accepted) {
            request.receipt = new CommandReceipt(request.id, acceptedAt, request.runId);
        } else {
            request.error = new WorkerCommandException(switch (ack.reason()) {
                case INVALID_STATE -> INVALID_STATE;
                case STALE_RUN_ID -> STALE_RUN_ID;
                case RETENTION_NOT_CLEARED -> RETENTION_NOT_CLEARED;
                case GC_THROTTLED -> GC_THROTTLED;
                case UNSUPPORTED_COMMAND -> UNSUPPORTED_COMMAND;
            });
        }
        LOG.info("workerEpoch={} commandId={} runId={} ack={} reason={} late={}",
                epoch, request.id, request.runId, ack.status(), ack.reason(), timedOut);
        // The worker publishes state after a successful start or release ack, and before a stop ack.
        request.awaitingState = timedOut && accepted
                && (request.command instanceof Command.Start || request.command instanceof Command.Release);
        if (!request.awaitingState) {
            pending = null;
        }
        notifyAll();
    }

    private void expire(Pending request) {
        request.error = new WorkerCommandException(ACK_TIMEOUT, request.id, request.runId);
        LOG.warn("workerEpoch={} commandId={} runId={} acknowledgement unavailable; outcome unknown",
                epoch, request.id, request.runId);
    }

    private synchronized void fail(UUID sourceEpoch, WorkerFailure reason, String detail) {
        if (closed || !sourceEpoch.equals(epoch) || status == FAILED
                || (status == STOPPING && reason != WorkerFailure.TERMINATION_FAILED)) {
            return;
        }
        LOG.warn("workerEpoch={} worker failure={} {}", epoch, reason, detail);
        cancelReadyTimer();
        failPending();
        resetting = false;
        failureReason = reason;
        changeStatus(FAILED);
        if (reason != WorkerFailure.TERMINATION_FAILED) {
            lifecycle.execute(this::cleanFailedChild);
        }
    }

    private void cleanFailedChild() {
        if (!stopChild()) {
            LOG.error("Worker did not exit after forced termination");
        }
    }

    private boolean ignores(UUID sourceEpoch) {
        return closed || !sourceEpoch.equals(epoch) || status == FAILED || status == STOPPING;
    }

    private void changeStatus(WorkerStatus next) {
        status = next;
        stateSequence++;
    }

    private void cancelReadyTimer() {
        if (readyTimeout != null) {
            readyTimeout.cancel(false);
            readyTimeout = null;
        }
    }

    private void failPending() {
        if (pending != null && !pending.resolved()) {
            if (pending.deadline - System.nanoTime() <= 0) {
                expire(pending);
            } else {
                pending.error = new WorkerCommandException(WORKER_UNAVAILABLE);
            }
        }
        pending = null;
        notifyAll();
    }

    private boolean stopChild() {
        WorkerProcess stopping;
        synchronized (this) {
            stopping = child;
        }
        if (stopping == null) {
            return true;
        }
        try {
            if (!stopping.stop()) {
                return false;
            }
            synchronized (this) {
                child = null;
            }
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @PreDestroy
    void close() {
        synchronized (this) {
            closed = true;
            cancelReadyTimer();
            failPending();
            changeStatus(STOPPING);
            lifecycle.execute(this::cleanFailedChild);
            lifecycle.shutdown();
        }
        try {
            if (!lifecycle.awaitTermination(12, TimeUnit.SECONDS)) {
                LOG.error("Worker lifecycle did not terminate within the shutdown deadline");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class Pending {
        private final Command command;
        private final UUID id = UUID.randomUUID();
        private final long deadline = System.nanoTime() + ACK_TIMEOUT_NANOS;
        private final UUID runId;
        private CommandReceipt receipt;
        private WorkerCommandException error;
        private boolean awaitingState;

        private Pending(Command command) {
            this.command = command;
            runId = switch (command) {
                case Command.Start start -> start.runId();
                case Command.Stop stop -> stop.runId();
                default -> null;
            };
        }

        private boolean resolved() {
            return receipt != null || error != null;
        }

        private boolean timedOut() {
            return error != null && error.reason() == ACK_TIMEOUT;
        }
    }
}
