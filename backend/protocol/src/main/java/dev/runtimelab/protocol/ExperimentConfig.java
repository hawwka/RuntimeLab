package dev.runtimelab.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;

public record ExperimentConfig(
        @JsonProperty(required = true) int payloadBytes,
        @JsonProperty(required = true) int allocationRateMiBps,
        @JsonProperty(required = true) int durationSeconds,
        @JsonProperty(required = true) boolean retain) {
    public static final long BYTES_PER_MIB = 1L << 20;
    public static final int MIN_PAYLOAD_BYTES = 256;
    public static final int MAX_PAYLOAD_BYTES = 64 * 1024;
    public static final int MIN_RATE_MIB_PER_SECOND = 1;
    public static final int MAX_RATE_MIB_PER_SECOND = 16;
    public static final int MIN_DURATION_SECONDS = 1;
    public static final int MAX_DURATION_SECONDS = 30;
    public static final long MAX_RETAINED_PAYLOAD_BYTES = 64 * BYTES_PER_MIB;
    public static final int MAX_RETAINED_OBJECTS = 65_536;

    public ExperimentConfig {
        requireRange("payloadBytes", payloadBytes, MIN_PAYLOAD_BYTES, MAX_PAYLOAD_BYTES);
        requireRange("allocationRateMiBps", allocationRateMiBps, MIN_RATE_MIB_PER_SECOND, MAX_RATE_MIB_PER_SECOND);
        requireRange("durationSeconds", durationSeconds, MIN_DURATION_SECONDS, MAX_DURATION_SECONDS);
    }

    public long allocationBytesPerSecond() {
        return Math.multiplyExact(allocationRateMiBps, BYTES_PER_MIB);
    }

    private static void requireRange(String field, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(field + " must be between " + min + " and " + max);
        }
    }
}
