package dev.runtimelab.worker.telemetry;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingStream;

import dev.runtimelab.protocol.WorkerEvent.GcEvent;

public final class JfrTelemetry implements AutoCloseable {
    static final String COLLECTION = "jdk.GarbageCollection";
    static final String HEAP_SUMMARY = "jdk.GCHeapSummary";
    static final String TOP_LEVEL_PAUSE = "jdk.GCPhasePause";
    private static final Duration RECORDING_MAX_AGE = Duration.ofSeconds(30);
    private static final long RECORDING_MAX_BYTES = 16L * 1024 * 1024;

    private final RecordingStream stream;

    public JfrTelemetry(BiConsumer<GcEvent, Instant> publish, Consumer<Throwable> onFailure) {
        this(new RecordingStream(), publish, onFailure);
    }

    JfrTelemetry(RecordingStream stream, BiConsumer<GcEvent, Instant> publish, Consumer<Throwable> onFailure) {
        this.stream = stream;
        var cycles = new GcCorrelation();
        stream.setMaxAge(RECORDING_MAX_AGE);
        stream.setMaxSize(RECORDING_MAX_BYTES);
        stream.setOrdered(false);
        for (String eventName : new String[]{COLLECTION, HEAP_SUMMARY, TOP_LEVEL_PAUSE}) {
            stream.enable(eventName).withoutThreshold().withoutStackTrace();
            stream.onEvent(eventName, event -> observe(event, cycles)
                    .ifPresent(observation -> publish.accept(observation.event(), observation.occurredAt())));
        }
        stream.onError(failure -> onFailure.accept(new IOException("JFR streaming failed", failure)));
    }

    public void start() {
        stream.startAsync();
    }

    @Override
    public void close() {
        stream.close();
    }

    static Optional<GcCorrelation.Observation> observe(RecordedEvent event, GcCorrelation cycles) {
        long id = Integer.toUnsignedLong(event.getInt("gcId"));
        Instant start = event.getStartTime();
        return switch (event.getEventType().getName()) {
            case COLLECTION -> cycles.collection(id, start, event.getString("name"), event.getString("cause"),
                    event.getDuration(), pauseSum(event));
            case HEAP_SUMMARY -> cycles.heapSummary(id, start, heapMoment(event.getString("when")),
                    event.getLong("heapUsed"));
            case TOP_LEVEL_PAUSE -> cycles.topLevelPause(id, start);
            default -> throw new IllegalArgumentException("Unexpected JFR GC event type");
        };
    }

    private static Duration pauseSum(RecordedEvent event) {
        if (event.hasField("sumOfPauses") && event.getValue("sumOfPauses") != null) {
            return event.getDuration("sumOfPauses");
        }
        return null;
    }

    private static GcCorrelation.HeapMoment heapMoment(String when) {
        return switch (when) {
            case "Before GC" -> GcCorrelation.HeapMoment.BEFORE;
            case "After GC" -> GcCorrelation.HeapMoment.AFTER;
            default -> throw new IllegalArgumentException("Unexpected JFR heap summary phase");
        };
    }
}
