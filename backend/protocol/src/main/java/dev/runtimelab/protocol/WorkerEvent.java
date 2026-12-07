package dev.runtimelab.protocol;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

public sealed interface WorkerEvent extends WorkerPayload permits
        WorkerEvent.Ready, WorkerEvent.Ack, WorkerState, WorkerEvent.Sample, WorkerEvent.GcEvent, WorkerEvent.Notice {
    record Ready(WorkerIdentity identity, WorkerState state) implements WorkerEvent {
        public Ready {
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(state, "state");
            if (state.workerStatus() != WorkerState.WorkerStatus.READY || state.runStatus() != WorkerState.RunStatus.IDLE) {
                throw new IllegalArgumentException("Ready requires an idle, ready worker");
            }
        }
    }

    record WorkerIdentity(
            String javaRuntimeVersion,
            String javaVendor,
            String vmName,
            List<String> collectorNames,
            List<String> heapFlags) {
        public WorkerIdentity {
            WireValues.requireText(javaRuntimeVersion, "javaRuntimeVersion");
            WireValues.requireText(javaVendor, "javaVendor");
            WireValues.requireText(vmName, "vmName");
            collectorNames = List.copyOf(collectorNames);
            heapFlags = List.copyOf(heapFlags);
            collectorNames.forEach(name -> WireValues.requireText(name, "collectorNames"));
            heapFlags.forEach(flag -> WireValues.requireText(flag, "heapFlags"));
        }
    }

    record Ack(UUID commandId, AckStatus status, AckReason reason) implements WorkerEvent {
        public Ack {
            Objects.requireNonNull(commandId, "commandId");
            Objects.requireNonNull(status, "status");
            if ((status == AckStatus.REJECTED) != (reason != null)) {
                throw new IllegalArgumentException("A reason is required exactly when the command is rejected");
            }
        }
    }

    enum AckStatus { ACCEPTED, REJECTED }

    enum AckReason { INVALID_STATE, STALE_RUN_ID, RETENTION_NOT_CLEARED, GC_THROTTLED, UNSUPPORTED_COMMAND }

    record Sample(
            MemoryUsage heap,
            MemoryUsage nonHeap,
            Long uptimeMs,
            List<CollectorStats> collectors,
            List<MemoryPool> pools,
            @JsonProperty(required = true) long allocatedPayloadBytesThisRun,
            @JsonProperty(required = true) long retainedPayloadBytes,
            @JsonProperty(required = true) int retainedObjectCount) implements WorkerEvent {
        public Sample {
            Objects.requireNonNull(heap, "heap");
            Objects.requireNonNull(nonHeap, "nonHeap");
            WireValues.nonNegative(uptimeMs, "uptimeMs");
            collectors = List.copyOf(collectors);
            pools = pools == null ? null : List.copyOf(pools);
            WireValues.checkPayloadCounters(allocatedPayloadBytesThisRun, retainedPayloadBytes, retainedObjectCount);
        }
    }

    record MemoryUsage(Long usedBytes, Long committedBytes, Long maxBytes) {
        public MemoryUsage {
            WireValues.nonNegative(usedBytes, "usedBytes");
            WireValues.nonNegative(committedBytes, "committedBytes");
            WireValues.nonNegative(maxBytes, "maxBytes");
        }
    }

    record CollectorStats(String name, Long collectionCount, Long collectionTimeMs) {
        public CollectorStats {
            WireValues.requireText(name, "name");
            WireValues.nonNegative(collectionCount, "collectionCount");
            WireValues.nonNegative(collectionTimeMs, "collectionTimeMs");
        }
    }

    record MemoryPool(String name, MemoryUsage usage) {
        public MemoryPool {
            WireValues.requireText(name, "name");
            Objects.requireNonNull(usage, "usage");
        }
    }

    record GcEvent(
            @JsonProperty(required = true) long gcId,
            String name,
            String cause,
            Double cycleDurationMs,
            Double pauseDurationMs,
            Long beforeHeapBytes,
            Long afterHeapBytes) implements WorkerEvent {
        public GcEvent {
            WireValues.nonNegative(gcId, "gcId");
            WireValues.nonNegative(cycleDurationMs, "cycleDurationMs");
            WireValues.nonNegative(pauseDurationMs, "pauseDurationMs");
            WireValues.nonNegative(beforeHeapBytes, "beforeHeapBytes");
            WireValues.nonNegative(afterHeapBytes, "afterHeapBytes");
        }
    }

    record Notice(NoticeCode code, String message, UUID runId) implements WorkerEvent {
        public Notice {
            Objects.requireNonNull(code, "code");
            WireValues.requireText(message, "message");
        }
    }

    enum NoticeCode { GC_REQUESTED, RETENTION_RELEASED, RETENTION_AUTO_CLEARED, TELEMETRY_UNAVAILABLE }
}
