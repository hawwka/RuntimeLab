package dev.runtimelab.api.worker;

import static dev.runtimelab.protocol.ExperimentConfig.*;

import java.time.Instant;
import java.util.UUID;

import dev.runtimelab.protocol.ExperimentConfig;
import dev.runtimelab.protocol.WorkerEvent.Ack;
import dev.runtimelab.protocol.WorkerEvent.Sample;
import dev.runtimelab.protocol.WorkerEvent.WorkerIdentity;
import dev.runtimelab.protocol.WorkerState;
import dev.runtimelab.protocol.WorkerState.RunStatus;
import dev.runtimelab.protocol.WorkerState.StopReason;
import dev.runtimelab.protocol.WorkerState.WorkerStatus;

public record LabSnapshot(WorkerStatus workerStatus, UUID workerEpoch, WorkerIdentity workerIdentity,
                          WorkerFailure failureReason, Limits limits, CurrentRun currentRun, SampleReading latestSample,
                          long stateSequence, UUID pendingCommandId, boolean commandOutcomeUnknown,
                          Ack lastTimedOutCommandResult) {
    public record Bounds(int min, int max) {
    }

    public record Limits(Bounds payloadBytes, Bounds allocationRateMiBps, Bounds durationSeconds,
                         long maxRetainedPayloadBytes, int maxRetainedObjects) {
        static final Limits EXPERIMENT = new Limits(new Bounds(MIN_PAYLOAD_BYTES, MAX_PAYLOAD_BYTES),
                new Bounds(MIN_RATE_MIB_PER_SECOND, MAX_RATE_MIB_PER_SECOND),
                new Bounds(MIN_DURATION_SECONDS, MAX_DURATION_SECONDS), MAX_RETAINED_PAYLOAD_BYTES,
                MAX_RETAINED_OBJECTS);
    }

    public record CurrentRun(UUID runId, RunStatus runStatus, ExperimentConfig config,
                             long allocatedPayloadBytesThisRun, long retainedPayloadBytes, int retainedObjectCount,
                             StopReason stopReason, Instant retentionExpiresAt) {
        static CurrentRun from(WorkerState state) {
            if (state == null || state.runId() == null) {
                return null;
            }
            return new CurrentRun(state.runId(), state.runStatus(), state.config(),
                    state.allocatedPayloadBytesThisRun(), state.retainedPayloadBytes(), state.retainedObjectCount(),
                    state.stopReason(), state.retentionExpiresAt());
        }
    }

    public record SampleReading(Instant occurredAt, Instant receivedAt, Sample payload) {
    }
}
