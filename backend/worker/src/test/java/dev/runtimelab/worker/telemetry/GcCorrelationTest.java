package dev.runtimelab.worker.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class GcCorrelationTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void lateCollectionReplacesProvisionalOccurrenceAndKeepsBothHeapSummaries() {
        var cycles = new GcCorrelation();
        Instant after = START.plusMillis(8);
        Instant before = START.plusMillis(1);
        var partial = cycles.heapSummary(7, after, GcCorrelation.HeapMoment.AFTER, 2048).orElseThrow();
        assertThat(partial.occurredAt()).isEqualTo(after);
        assertThat(partial.event().afterHeapBytes()).isEqualTo(2048);
        assertThat(partial.event().cycleDurationMs()).isNull();
        assertThat(partial.event().pauseDurationMs()).isNull();
        assertThat(partial.event().beforeHeapBytes()).isNull();
        assertThat(cycles.heapSummary(7, before, GcCorrelation.HeapMoment.BEFORE, 8192).orElseThrow().occurredAt())
                .isEqualTo(before);

        var collection = cycles.collection(7, START, "G1New", "Test fixture",
                Duration.ofNanos(8_250_000), Duration.ofNanos(1_125_000)).orElseThrow();
        assertThat(collection.occurredAt()).isEqualTo(START);
        assertThat(collection.event().gcId()).isEqualTo(7);
        assertThat(collection.event().cycleDurationMs()).isEqualTo(8.25);
        assertThat(collection.event().pauseDurationMs()).isEqualTo(1.125);
        assertThat(collection.event().beforeHeapBytes()).isEqualTo(8192);
        assertThat(collection.event().afterHeapBytes()).isEqualTo(2048);
        assertThat(cycles.heapSummary(7, after, GcCorrelation.HeapMoment.AFTER, 2048)).isEmpty();
    }

    @Test
    void usesOnlyTheReportedPauseSumAndPreservesObservedZero() {
        var cycles = new GcCorrelation();
        var pauseOnly = cycles.topLevelPause(17, START.plusNanos(20)).orElseThrow();
        assertThat(pauseOnly.event().pauseDurationMs()).isNull();

        var missingSum = cycles.collection(17, START, "G1New", null, Duration.ofMillis(4), null).orElseThrow();
        assertThat(missingSum.event().pauseDurationMs()).isNull();
        assertThat(missingSum.event().cycleDurationMs()).isEqualTo(4.0);
        assertThat(cycles.topLevelPause(17, START.plusNanos(30))).isEmpty();

        var zeroSum = cycles.collection(18, START, "G1Old", null, Duration.ofMillis(2), Duration.ZERO).orElseThrow();
        assertThat(zeroSum.event().pauseDurationMs()).isZero();
        var lateAfter = cycles.heapSummary(18, START.plusMillis(3), GcCorrelation.HeapMoment.AFTER, 0).orElseThrow();
        assertThat(lateAfter.occurredAt()).isEqualTo(START);
        assertThat(lateAfter.event().pauseDurationMs()).isZero();
        assertThat(lateAfter.event().afterHeapBytes()).isZero();
        assertThat(lateAfter.event().beforeHeapBytes()).isNull();
    }

    @Test
    void boundsCorrelationAndTreatsAComponentForAnEvictedCycleAsPartial() {
        var cycles = new GcCorrelation();
        for (long id = 0; id <= GcCorrelation.MAX_TRACKED_CYCLES; id++) {
            cycles.heapSummary(id, START, GcCorrelation.HeapMoment.BEFORE, 4096);
        }

        var evicted = cycles.heapSummary(0, START.plusMillis(1), GcCorrelation.HeapMoment.AFTER, 2048).orElseThrow();
        assertThat(evicted.event().beforeHeapBytes()).isNull();
        assertThat(evicted.event().afterHeapBytes()).isEqualTo(2048);
        var recent = cycles.heapSummary(GcCorrelation.MAX_TRACKED_CYCLES, START.plusMillis(1),
                GcCorrelation.HeapMoment.AFTER, 2048).orElseThrow();
        assertThat(recent.event().beforeHeapBytes()).isEqualTo(4096);
    }
}
