package dev.runtimelab.worker.transport;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import dev.runtimelab.protocol.Ndjson;
import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.protocol.WorkerMessage;

public final class WorkerOutput implements AutoCloseable {
    static final int CAPACITY = 64;
    private static final Duration DRAIN_TIMEOUT = Duration.ofSeconds(2);

    private final UUID epoch;
    private final OutputStream stdout;
    private final Consumer<IOException> onFailure;
    private final ArrayBlockingQueue<Optional<WorkerMessage>> pending = new ArrayBlockingQueue<>(CAPACITY);
    private final AtomicReference<IOException> failure = new AtomicReference<>();
    private final Thread writer = Thread.ofPlatform().daemon().name("worker-stdout").unstarted(this::write);
    private boolean closing;

    public WorkerOutput(UUID epoch, OutputStream stdout, Consumer<IOException> onFailure) {
        this.epoch = epoch;
        this.stdout = stdout;
        this.onFailure = onFailure;
    }

    public void start() {
        writer.start();
    }

    public synchronized void publish(WorkerEvent event, Instant timestamp) {
        if (closing || failure.get() != null) {
            return;
        }
        var message = new WorkerMessage(epoch, UUID.randomUUID(), timestamp, event);
        if (!pending.offer(Optional.of(message))) {
            fail(new IOException("Worker stdout queue is full"));
        }
    }

    @Override
    public void close() throws IOException, InterruptedException {
        synchronized (this) {
            closing = true;
        }
        if (writer.isAlive()) {
            long deadline = System.nanoTime() + DRAIN_TIMEOUT.toNanos();
            pending.offer(Optional.empty(), DRAIN_TIMEOUT.toNanos(), TimeUnit.NANOSECONDS);
            Duration remaining = Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
            if (!writer.join(remaining)) {
                throw new IOException("Timed out draining worker stdout");
            }
        }
        IOException writeFailure = failure.get();
        if (writeFailure != null) {
            throw writeFailure;
        }
    }

    private void write() {
        try {
            for (Optional<WorkerMessage> frame = pending.take(); frame.isPresent(); frame = pending.take()) {
                Ndjson.write(stdout, frame.orElseThrow());
            }
        } catch (IOException problem) {
            fail(new IOException("Could not write worker stdout", problem));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail(new IOException("Worker stdout writer was interrupted", interrupted));
        } catch (RuntimeException problem) {
            fail(new IOException("Could not encode worker stdout", problem));
        }
    }

    private void fail(IOException problem) {
        if (failure.compareAndSet(null, problem)) {
            onFailure.accept(problem);
        }
    }
}
