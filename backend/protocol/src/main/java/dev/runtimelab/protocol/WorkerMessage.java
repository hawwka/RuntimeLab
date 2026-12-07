package dev.runtimelab.protocol;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record WorkerMessage(UUID workerEpoch, UUID messageId, Instant timestamp, WorkerPayload payload) {
    public static final int VERSION = 1;

    public WorkerMessage {
        Objects.requireNonNull(workerEpoch, "workerEpoch");
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(payload, "payload");
    }
}
