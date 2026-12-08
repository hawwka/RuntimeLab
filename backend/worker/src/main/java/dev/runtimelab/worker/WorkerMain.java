package dev.runtimelab.worker;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.worker.command.CommandReader;
import dev.runtimelab.worker.experiment.ExperimentEngine;
import dev.runtimelab.worker.telemetry.JfrTelemetry;
import dev.runtimelab.worker.telemetry.JvmSampler;
import dev.runtimelab.worker.transport.WorkerOutput;

public final class WorkerMain {
    private static final long SAMPLE_INTERVAL_SECONDS = 1;

    private WorkerMain() {
    }

    public static void main(String[] args) {
        UUID epoch;
        try {
            epoch = parseEpoch(args);
        } catch (IllegalArgumentException invalidArguments) {
            System.err.println("Expected one worker epoch argument in UUID form.");
            System.exit(2);
            return;
        }

        try {
            run(epoch);
        } catch (ExecutionException failure) {
            fail(epoch, failure.getCause());
        } catch (IOException | RuntimeException failure) {
            fail(epoch, failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail(epoch, interrupted);
        }
    }

    private static void run(UUID epoch) throws IOException, InterruptedException, ExecutionException {
        var stopped = new CompletableFuture<Void>();
        var sampler = new JvmSampler();
        var stdout = new BufferedOutputStream(new FileOutputStream(FileDescriptor.out));

        try (var output = new WorkerOutput(epoch, stdout, stopped::completeExceptionally);
             var jfr = new JfrTelemetry(output::publish, stopped::completeExceptionally);
             var experiment = new ExperimentEngine(event -> output.publish(event, Instant.now()),
                     stopped::completeExceptionally)) {
            output.publish(new WorkerEvent.Ready(sampler.identity(), experiment.snapshot()), Instant.now());
            jfr.start();
            output.start();
            System.err.println("RuntimeLab worker started. workerEpoch=" + epoch);

            var sampling = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("worker-samples").factory());
            try {
                sampling.scheduleWithFixedDelay(() -> sample(sampler, experiment, stopped),
                        SAMPLE_INTERVAL_SECONDS, SAMPLE_INTERVAL_SECONDS, TimeUnit.SECONDS);
                Thread.ofPlatform().daemon().name("worker-commands")
                        .start(() -> readCommands(epoch, experiment, output, stopped));
                stopped.get();
            } finally {
                sampling.shutdownNow();
            }
        }
    }

    private static void sample(JvmSampler sampler, ExperimentEngine experiment, CompletableFuture<Void> stopped) {
        try {
            experiment.publishSample(sampler.read()::withCounters);
        } catch (RuntimeException failure) {
            stopped.completeExceptionally(new IOException("MXBean sampling failed", failure));
        }
    }

    private static void readCommands(UUID epoch, ExperimentEngine experiment, WorkerOutput output,
                                     CompletableFuture<Void> stopped) {
        try {
            var shutdownId = CommandReader.read(new BufferedInputStream(System.in), epoch, experiment::handle);
            experiment.close();
            shutdownId.ifPresent(id -> output.publish(new WorkerEvent.Ack(id, WorkerEvent.AckStatus.ACCEPTED, null),
                    Instant.now()));
            stopped.complete(null);
        } catch (IOException | RuntimeException failure) {
            stopped.completeExceptionally(failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            stopped.completeExceptionally(interrupted);
        }
    }

    private static UUID parseEpoch(String[] args) {
        if (args.length == 1) {
            UUID epoch = UUID.fromString(args[0]);
            if (epoch.toString().equalsIgnoreCase(args[0])) {
                return epoch;
            }
        }
        throw new IllegalArgumentException("Invalid worker epoch");
    }

    private static void fail(UUID epoch, Throwable failure) {
        System.err.println("RuntimeLab worker failed. workerEpoch=" + epoch + " " + failure);
        System.exit(1);
    }
}
