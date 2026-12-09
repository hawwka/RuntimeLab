package dev.runtimelab.api.worker;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.runtimelab.protocol.Ndjson;
import dev.runtimelab.protocol.ProtocolException;
import dev.runtimelab.protocol.WorkerMessage;

final class WorkerProcess {
    private static final Logger LOG = LoggerFactory.getLogger(WorkerProcess.class);
    private static final int STDERR_LINE_BYTES = 512;
    private static final int STDERR_LOG_LINES = 32;

    private final Process process;
    private final UUID epoch;
    private final BiConsumer<WorkerMessage, Instant> receive;
    private final BiConsumer<WorkerFailure, String> fail;
    private final ArrayBlockingQueue<WorkerMessage> commands = new ArrayBlockingQueue<>(1);
    private final Thread stdout;
    private final Thread stderr;
    private final Thread stdin;

    WorkerProcess(Process process, UUID epoch, BiConsumer<WorkerMessage, Instant> receive,
                  BiConsumer<WorkerFailure, String> fail) {
        this.process = process;
        this.epoch = epoch;
        this.receive = receive;
        this.fail = fail;
        var threads = Thread.ofPlatform().daemon();
        stdout = threads.name("worker-stdout").unstarted(this::readStdout);
        stderr = threads.name("worker-stderr").unstarted(this::drainStderr);
        stdin = threads.name("worker-stdin").unstarted(this::writeCommands);
    }

    void start() {
        stdout.start();
        stderr.start();
        stdin.start();
    }

    boolean offer(WorkerMessage command) {
        return commands.offer(command);
    }

    private void readStdout() {
        try (var input = new BufferedInputStream(process.getInputStream())) {
            for (var frame = Ndjson.read(input); frame.isPresent(); frame = Ndjson.read(input)) {
                receive.accept(frame.orElseThrow(), Instant.now());
            }
            String detail = process.isAlive() ? "stdout closed" : "exitCode=" + process.exitValue();
            fail.accept(WorkerFailure.WORKER_EXITED, detail);
        } catch (ProtocolException invalid) {
            fail.accept(WorkerFailure.INVALID_PROTOCOL, invalid.reason().name());
        } catch (IOException | RuntimeException failure) {
            fail.accept(WorkerFailure.IPC_FAILURE, "stdout handling failed: " + failure);
        }
    }

    private void writeCommands() {
        try (var output = process.getOutputStream()) {
            while (!Thread.currentThread().isInterrupted()) {
                Ndjson.write(output, commands.take());
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException failure) {
            fail.accept(WorkerFailure.IPC_FAILURE, "stdin write or close failed");
        }
    }

    private void drainStderr() {
        try (var input = new BufferedInputStream(process.getErrorStream())) {
            byte[] line = new byte[STDERR_LINE_BYTES];
            int length = 0;
            int lines = 0;
            for (int next = input.read(); next != -1; next = input.read()) {
                if (next == '\n') {
                    if (length > 0) {
                        logStderr(line, length);
                        length = 0;
                    }
                    if (++lines == STDERR_LOG_LINES) {
                        LOG.info("workerEpoch={} stderr log limit reached; draining remaining output", epoch);
                        byte[] discard = new byte[4096];
                        while (input.read(discard) != -1) {
                            // Keep the child pipe draining after the log budget is exhausted.
                        }
                        return;
                    }
                } else if (length < line.length) {
                    line[length++] = (byte) next;
                }
            }
            if (length > 0) {
                logStderr(line, length);
            }
        } catch (IOException failure) {
            fail.accept(WorkerFailure.IPC_FAILURE, "stderr read failed");
        }
    }

    private void logStderr(byte[] line, int length) {
        String message = new String(line, 0, length, StandardCharsets.UTF_8).replaceAll("\\p{Cntrl}", " ");
        LOG.info("workerEpoch={} stderr={}", epoch, message);
    }

    boolean stop() throws InterruptedException {
        // The writer owns stdin. Interrupting its queue wait closes the pipe and gives the worker EOF.
        stdin.interrupt();
        if (process.waitFor(3, TimeUnit.SECONDS)) {
            return true;
        }
        // Signal the process directly so stream closure cannot hold up escalation.
        process.toHandle().destroy();
        if (process.waitFor(1, TimeUnit.SECONDS)) {
            return true;
        }
        process.toHandle().destroyForcibly();
        return process.waitFor(1, TimeUnit.SECONDS);
    }
}
