package dev.runtimelab.api.experiment;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import dev.runtimelab.api.worker.WorkerCommandException;

@RestControllerAdvice
class RestProblems {
    @ExceptionHandler(WorkerCommandException.class)
    ProblemDetail commandFailure(WorkerCommandException failure) {
        ProblemDetail problem = switch (failure.reason()) {
            case MUTATION_PENDING -> conflict("A worker mutation is pending.");
            case INVALID_STATE -> conflict("The worker rejected the command in its current state.");
            case STALE_RUN_ID -> conflict("The run ID does not match the worker's current run.");
            case RETENTION_NOT_CLEARED -> conflict("Release retained references before starting a new run.");
            case UNSUPPORTED_COMMAND -> conflict("The worker rejected this command.");
            case GC_THROTTLED -> ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
                    "The worker limits explicit GC requests to one invocation per five seconds.");
            case WORKER_UNAVAILABLE -> ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                    "The worker is unavailable. Check /api/v1/lab for its status.");
            case ACK_TIMEOUT -> ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT,
                    "Command outcome is unknown. Match the command ID against lastTimedOutCommandResult in /api/v1/lab.");
        };
        problem.setProperty("code", failure.reason().name());
        if (failure.commandId() != null) {
            problem.setProperty("commandId", failure.commandId());
        }
        if (failure.runId() != null) {
            problem.setProperty("runId", failure.runId());
        }
        return problem;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadableBody() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                "Send a valid JSON body with all required fields and values within the documented limits.");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail invalidRequest(ResponseStatusException failure) {
        return failure.getBody();
    }

    private static ProblemDetail conflict(String detail) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
    }
}
