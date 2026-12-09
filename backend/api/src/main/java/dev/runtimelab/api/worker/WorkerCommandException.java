package dev.runtimelab.api.worker;

import java.util.UUID;

public final class WorkerCommandException extends RuntimeException {
    public enum Reason {
        MUTATION_PENDING, WORKER_UNAVAILABLE, ACK_TIMEOUT,
        INVALID_STATE, STALE_RUN_ID, RETENTION_NOT_CLEARED, GC_THROTTLED, UNSUPPORTED_COMMAND
    }

    private final Reason reason;
    private final UUID commandId;
    private final UUID runId;

    WorkerCommandException(Reason reason) {
        this(reason, null, null);
    }

    WorkerCommandException(Reason reason, UUID commandId, UUID runId) {
        super(reason.name());
        this.reason = reason;
        this.commandId = commandId;
        this.runId = runId;
    }

    public Reason reason() {
        return reason;
    }

    public UUID commandId() {
        return commandId;
    }

    public UUID runId() {
        return runId;
    }
}
