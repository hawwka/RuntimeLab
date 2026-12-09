package dev.runtimelab.api.worker;

public enum WorkerFailure {
    LAUNCH_FAILED, READY_TIMEOUT, WORKER_EXITED, INVALID_PROTOCOL, IPC_FAILURE, TERMINATION_FAILED
}
