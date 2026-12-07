package dev.runtimelab.protocol;

import java.util.Objects;

final class WireValues {
    private WireValues() {
    }

    static void requireText(String value, String field) {
        if (Objects.requireNonNull(value, field).isBlank()) {
            throw new IllegalArgumentException(field + " must contain text");
        }
    }

    static void nonNegative(Long value, String field) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(field + " must be nonnegative");
        }
    }

    static void nonNegative(Double value, String field) {
        if (value != null && (!Double.isFinite(value) || value < 0)) {
            throw new IllegalArgumentException(field + " must be finite and nonnegative");
        }
    }

    static void checkPayloadCounters(long allocated, long retained, int retainedObjects) {
        if (allocated < 0 || retained < 0 || retained > allocated
                || retained > ExperimentConfig.MAX_RETAINED_PAYLOAD_BYTES
                || retainedObjects < 0 || retainedObjects > ExperimentConfig.MAX_RETAINED_OBJECTS
                || (retained == 0) != (retainedObjects == 0)) {
            throw new IllegalArgumentException("Invalid allocated or retained payload counters");
        }
    }
}
