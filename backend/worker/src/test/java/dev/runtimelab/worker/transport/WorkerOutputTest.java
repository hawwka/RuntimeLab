package dev.runtimelab.worker.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import dev.runtimelab.protocol.Ndjson;
import dev.runtimelab.protocol.WorkerEvent;

class WorkerOutputTest {
    private static final UUID EPOCH = UUID.randomUUID();

    @Test
    void boundsBacklogAndDrainsOnlyAcceptedFrames() throws Exception {
        var enteredWrite = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var bytes = new ByteArrayOutputStream();
        var slowPipe = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                enteredWrite.countDown();
                try {
                    if (!unblock.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("Test did not release blocked write");
                    }
                    bytes.write(value);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
            }
        };
        var failed = new CompletableFuture<IOException>();
        var output = new WorkerOutput(EPOCH, slowPipe, failed::complete);
        output.start();
        try {
            output.publish(ack(0), Instant.EPOCH);
            assertThat(enteredWrite.await(5, TimeUnit.SECONDS)).isTrue();
            for (int i = 1; i <= WorkerOutput.CAPACITY; i++) {
                output.publish(ack(i), Instant.EPOCH);
            }
            output.publish(ack(WorkerOutput.CAPACITY + 1), Instant.EPOCH);
            assertThat(failed.get(5, TimeUnit.SECONDS)).hasMessage("Worker stdout queue is full");
        } finally {
            unblock.countDown();
            assertThatIOException().isThrownBy(output::close).withMessage("Worker stdout queue is full");
        }
        var input = new ByteArrayInputStream(bytes.toByteArray());
        for (int i = 0; i <= WorkerOutput.CAPACITY; i++) {
            var message = Ndjson.read(input).orElseThrow();
            assertThat(message.workerEpoch()).isEqualTo(EPOCH);
            assertThat(message.payload()).isEqualTo(ack(i));
        }
        assertThat(Ndjson.read(input)).isEmpty();
    }

    @Test
    void reportsABrokenOutputPipe() throws Exception {
        var brokenPipe = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("Broken pipe fixture");
            }
        };
        var failed = new CompletableFuture<IOException>();
        var output = new WorkerOutput(EPOCH, brokenPipe, failed::complete);
        output.start();
        try {
            output.publish(ack(0), Instant.EPOCH);
            assertThat(failed.get(5, TimeUnit.SECONDS)).hasMessage("Could not write worker stdout");
        } finally {
            assertThatIOException().isThrownBy(output::close).withMessage("Could not write worker stdout");
        }
    }

    private static WorkerEvent.Ack ack(int id) {
        return new WorkerEvent.Ack(new UUID(0, id), WorkerEvent.AckStatus.ACCEPTED, null);
    }
}
