package dev.runtimelab.api.worker;

import java.time.Instant;
import java.util.UUID;

public record CommandReceipt(UUID commandId, Instant acceptedAt, UUID runId) {
}
