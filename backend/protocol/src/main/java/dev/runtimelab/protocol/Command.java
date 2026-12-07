package dev.runtimelab.protocol;

import java.util.Objects;
import java.util.UUID;

public sealed interface Command extends WorkerPayload {
    record Start(UUID runId, ExperimentConfig config) implements Command {
        public Start {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(config, "config");
        }
    }

    record Stop(UUID runId) implements Command {
        public Stop {
            Objects.requireNonNull(runId, "runId");
        }
    }

    record Release() implements Command {
    }

    record RequestGc() implements Command {
    }

    record Shutdown() implements Command {
    }
}
