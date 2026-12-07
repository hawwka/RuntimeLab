package dev.runtimelab.protocol;

public sealed interface WorkerPayload permits Command, WorkerEvent {
}
