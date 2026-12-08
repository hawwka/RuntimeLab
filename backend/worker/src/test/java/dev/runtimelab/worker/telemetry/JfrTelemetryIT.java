package dev.runtimelab.worker.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import jdk.jfr.consumer.RecordingStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JfrTelemetryIT {
    private static final int LIVE_WAIT_SECONDS = 6;
    private static volatile byte[] allocation;

    @Test
    void comparesRealRecordingWithTheProductionMapping(@TempDir Path directory) throws Exception {
        var liveCycle = new AtomicReference<GcCorrelation.Observation>();
        var firstStreamEvent = new AtomicReference<RecordedEvent>();
        var liveFailure = new AtomicReference<Throwable>();
        var collectionBatchDispatched = new CountDownLatch(1);
        Path recordingPath = directory.resolve("gc-smoke.jfr");
        RecordedEvent raw;
        GcCorrelation.Observation live;

        var liveRecording = new RecordingStream();
        liveRecording.setReuse(false);
        liveRecording.onEvent(JfrTelemetry.COLLECTION, event -> firstStreamEvent.compareAndSet(null, event));
        // Wait until both listeners have had a chance to process the raw collection.
        liveRecording.onFlush(() -> {
            if (firstStreamEvent.get() != null) {
                collectionBatchDispatched.countDown();
            }
        });
        try (var recording = new Recording();
             var stream = new JfrTelemetry(liveRecording, (event, occurredAt) -> {
                 if (event.cycleDurationMs() != null) {
                     liveCycle.compareAndSet(null, new GcCorrelation.Observation(event, occurredAt));
                 }
             }, failure -> {
                 liveFailure.set(failure);
                 collectionBatchDispatched.countDown();
             })) {
            for (String eventName : new String[]{JfrTelemetry.COLLECTION, JfrTelemetry.HEAP_SUMMARY,
                    JfrTelemetry.TOP_LEVEL_PAUSE}) {
                recording.enable(eventName).withoutThreshold().withoutStackTrace();
            }
            recording.setMaxSize(16L * 1024 * 1024);
            recording.setMaxAge(Duration.ofSeconds(30));
            recording.start();
            stream.start();
            createBoundedGcPressure();
            collectionBatchDispatched.await(LIVE_WAIT_SECONDS, TimeUnit.SECONDS);
            raw = firstStreamEvent.get();
            live = liveCycle.get();
            recording.stop();
            recording.dump(recordingPath);
        }
        assertThat(liveFailure.get()).isNull();
        if (raw != null) {
            assertThat(live).as("production publication for raw JFR collection gcId=%d",
                    Integer.toUnsignedLong(raw.getInt("gcId"))).isNotNull();
            assertMappedEvent(raw, live);
        }

        var cycles = new GcCorrelation();
        int collections = 0;
        int summaries = 0;
        int pauses = 0;
        boolean matchedLiveCycle = false;
        try (var recorded = new RecordingFile(recordingPath)) {
            while (recorded.hasMoreEvents()) {
                RecordedEvent event = recorded.readEvent();
                switch (event.getEventType().getName()) {
                    case JfrTelemetry.COLLECTION -> {
                        var observation = JfrTelemetry.observe(event, cycles).orElseThrow();
                        assertMappedEvent(event, observation);
                        collections++;
                        if (raw != null && live.event().gcId() == observation.event().gcId()) {
                            // Compare the recorded timespans to avoid rounding from different timestamp anchors.
                            assertThat(event.getDuration("duration")).isEqualTo(raw.getDuration("duration"));
                            assertCollectionFields(event, live);
                            matchedLiveCycle = true;
                        }
                    }
                    case JfrTelemetry.HEAP_SUMMARY -> {
                        JfrTelemetry.observe(event, cycles).ifPresent(observation -> {
                            if ("Before GC".equals(event.getString("when"))) {
                                assertThat(observation.event().beforeHeapBytes()).isEqualTo(event.getLong("heapUsed"));
                            } else {
                                assertThat(observation.event().afterHeapBytes()).isEqualTo(event.getLong("heapUsed"));
                            }
                        });
                        summaries++;
                    }
                    case JfrTelemetry.TOP_LEVEL_PAUSE -> {
                        JfrTelemetry.observe(event, cycles);
                        pauses++;
                    }
                    default -> throw new AssertionError(event.getEventType().getName());
                }
            }
        }
        if (raw != null) {
            assertThat(matchedLiveCycle).as("live cycle also exists in the covering recording").isTrue();
        }
        String liveOutcome = raw == null
                ? "raw stream observed no collection within " + LIVE_WAIT_SECONDS + " seconds"
                : "live publication matched raw gcId=" + live.event().gcId();
        System.out.printf("JFR smoke recording observed %d collections, %d heap summaries, %d top-level pauses. %s.%n",
                collections, summaries, pauses, liveOutcome);
    }

    private static void assertMappedEvent(RecordedEvent raw, GcCorrelation.Observation observation) {
        assertThat(observation.occurredAt()).isEqualTo(raw.getStartTime());
        assertThat(observation.event().cycleDurationMs())
                .isCloseTo(raw.getDuration().toNanos() / 1_000_000.0, within(1e-9));
        assertCollectionFields(raw, observation);
    }

    private static void assertCollectionFields(RecordedEvent raw, GcCorrelation.Observation observation) {
        assertThat(observation.event().gcId()).isEqualTo(Integer.toUnsignedLong(raw.getInt("gcId")));
        assertThat(observation.event().name()).isEqualTo(raw.getString("name"));
        assertThat(observation.event().cause()).isEqualTo(raw.getString("cause"));
        assertThat(observation.event().pauseDurationMs())
                .isCloseTo(raw.getDuration("sumOfPauses").toNanos() / 1_000_000.0, within(1e-9));
    }

    private static void createBoundedGcPressure() {
        try {
            for (int i = 0; i < 128; i++) {
                byte[] payload = new byte[1024 * 1024];
                payload[0] = (byte) i;
                allocation = payload;
            }
        } finally {
            allocation = null;
        }
        System.gc();
    }
}
