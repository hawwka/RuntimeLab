package dev.runtimelab.worker.telemetry;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Optional;

import dev.runtimelab.protocol.WorkerEvent.GcEvent;

final class GcCorrelation {
    static final int MAX_TRACKED_CYCLES = 128;
    private final LinkedHashMap<Long, PartialGc> cycles = new LinkedHashMap<>(16, 0.75f, true);

    Optional<Observation> collection(long id, Instant start, String name, String cause, Duration duration,
                                     Duration pauseSum) {
        PartialGc cycle = forComponent(id, start);
        cycle.collectionStart = start;
        cycle.name = name;
        cycle.cause = cause;
        cycle.cycleDurationMs = millis(duration);
        cycle.pauseDurationMs = millis(pauseSum);
        return cycle.changedObservation(id);
    }

    Optional<Observation> heapSummary(long id, Instant timestamp, HeapMoment moment, long usedBytes) {
        PartialGc cycle = forComponent(id, timestamp);
        Long knownBytes = usedBytes < 0 ? null : usedBytes;
        switch (moment) {
            case BEFORE -> cycle.beforeHeapBytes = knownBytes;
            case AFTER -> cycle.afterHeapBytes = knownBytes;
        }
        return cycle.changedObservation(id);
    }

    Optional<Observation> topLevelPause(long id, Instant timestamp) {
        return forComponent(id, timestamp).changedObservation(id);
    }

    private PartialGc forComponent(long id, Instant timestamp) {
        PartialGc cycle = cycles.computeIfAbsent(id, ignored -> new PartialGc(timestamp));
        if (cycles.size() > MAX_TRACKED_CYCLES) {
            cycles.pollFirstEntry();
        }
        if (timestamp.isBefore(cycle.earliestComponent)) {
            cycle.earliestComponent = timestamp;
        }
        return cycle;
    }

    private static Double millis(Duration duration) {
        if (duration == null || duration.isNegative()) {
            return null;
        }
        return duration.getSeconds() * 1_000.0 + duration.getNano() / 1_000_000.0;
    }

    enum HeapMoment { BEFORE, AFTER }

    record Observation(GcEvent event, Instant occurredAt) {
    }

    private static final class PartialGc {
        private Instant earliestComponent;
        private Instant collectionStart;
        private String name;
        private String cause;
        private Double cycleDurationMs;
        private Double pauseDurationMs;
        private Long beforeHeapBytes;
        private Long afterHeapBytes;
        private Observation lastPublished;

        private PartialGc(Instant timestamp) {
            earliestComponent = timestamp;
        }

        private Optional<Observation> changedObservation(long id) {
            Instant occurredAt = collectionStart == null ? earliestComponent : collectionStart;
            var event = new GcEvent(id, name, cause, cycleDurationMs, pauseDurationMs, beforeHeapBytes, afterHeapBytes);
            var observation = new Observation(event, occurredAt);
            if (observation.equals(lastPublished)) {
                return Optional.empty();
            }
            lastPublished = observation;
            return Optional.of(observation);
        }
    }
}
