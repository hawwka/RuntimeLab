package dev.runtimelab.worker.experiment;

import java.util.concurrent.TimeUnit;

import dev.runtimelab.protocol.ExperimentConfig;

final class AllocationPacer {
    static final long MAX_BATCH_BYTES = ExperimentConfig.BYTES_PER_MIB;
    private static final long NANOS_PER_SECOND = TimeUnit.SECONDS.toNanos(1);
    private static final long MAX_CREDIT = MAX_BATCH_BYTES * NANOS_PER_SECOND;

    private final long bytesPerSecond;
    private final long creditPerObject;
    private long accountedNanos;
    private long credit;

    AllocationPacer(ExperimentConfig config) {
        bytesPerSecond = config.allocationBytesPerSecond();
        creditPerObject = Math.multiplyExact(config.payloadBytes(), NANOS_PER_SECOND);
    }

    int take(long elapsedNanos, int objectLimit) {
        long elapsed = elapsedNanos - accountedNanos;
        accountedNanos = elapsedNanos;
        long earned = Math.multiplyExact(Math.min(elapsed, NANOS_PER_SECOND), bytesPerSecond);
        credit = Math.min(MAX_CREDIT, Math.addExact(credit, earned));
        int objects = Math.toIntExact(Math.min(objectLimit, credit / creditPerObject));
        credit -= objects * creditPerObject;
        return objects;
    }
}
