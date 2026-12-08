package dev.runtimelab.worker.command;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

import dev.runtimelab.protocol.Command;
import dev.runtimelab.protocol.Ndjson;
import dev.runtimelab.protocol.WorkerMessage;

public final class CommandReader {
    private CommandReader() {
    }

    public static Optional<UUID> read(InputStream input, UUID epoch, BiConsumer<UUID, Command> handle)
            throws IOException {
        for (Optional<WorkerMessage> frame = Ndjson.read(input); frame.isPresent(); frame = Ndjson.read(input)) {
            WorkerMessage message = frame.orElseThrow();
            if (!epoch.equals(message.workerEpoch())) {
                throw new IOException("WORKER_EPOCH_MISMATCH");
            }
            if (!(message.payload() instanceof Command command)) {
                throw new IOException("UNEXPECTED_MESSAGE_DIRECTION");
            }
            UUID runId = switch (command) {
                case Command.Start start -> start.runId();
                case Command.Stop stop -> stop.runId();
                default -> null;
            };
            System.err.printf("RuntimeLab command %s workerEpoch=%s commandId=%s runId=%s%n",
                    command.getClass().getSimpleName(), epoch, message.messageId(), runId);
            if (command instanceof Command.Shutdown) {
                return Optional.of(message.messageId());
            }
            handle.accept(message.messageId(), command);
        }
        return Optional.empty();
    }
}
