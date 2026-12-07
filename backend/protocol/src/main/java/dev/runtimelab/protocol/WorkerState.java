package dev.runtimelab.protocol;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

public record WorkerState(
        WorkerStatus workerStatus,
        RunStatus runStatus,
        UUID runId,
        ExperimentConfig config,
        @JsonProperty(required = true) long allocatedPayloadBytesThisRun,
        @JsonProperty(required = true) long retainedPayloadBytes,
        @JsonProperty(required = true) int retainedObjectCount,
        StopReason stopReason,
        Instant retentionExpiresAt) implements WorkerEvent {

    public WorkerState {
        Objects.requireNonNull(workerStatus, "workerStatus");
        Objects.requireNonNull(runStatus, "runStatus");
        WireValues.checkPayloadCounters(allocatedPayloadBytesThisRun, retainedPayloadBytes, retainedObjectCount);

        if (runStatus == RunStatus.IDLE) {
            if (runId != null || config != null || allocatedPayloadBytesThisRun != 0) {
                throw new IllegalArgumentException("Idle state requires an empty run");
            }
        } else {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(config, "config");
        }

        boolean terminal = switch (runStatus) {
            case IDLE, RUNNING -> false;
            case COMPLETED, STOPPED, FAILED -> true;
        };
        if (terminal != (stopReason != null)) {
            throw new IllegalArgumentException("A stop reason is required exactly when the run is terminal");
        }
        if ((terminal && retainedPayloadBytes > 0) != (retentionExpiresAt != null)) {
            throw new IllegalArgumentException("Retention expiry is required for retained payload in a terminal run");
        }
    }

    public enum WorkerStatus { STARTING, READY, FAILED, STOPPING }

    public enum RunStatus { IDLE, RUNNING, COMPLETED, STOPPED, FAILED }

    public enum StopReason {
        DURATION_ELAPSED, STOP_REQUESTED, RETENTION_BYTE_LIMIT, RETENTION_OBJECT_LIMIT, ALLOCATION_FAILED
    }
}
