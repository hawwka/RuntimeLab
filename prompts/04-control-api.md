# Phase 04 — Spring Boot controller and worker supervision

## Objective
Connect the control application to the real standalone worker and expose REST.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Add the Maven API module with Spring Boot 4.x MVC on the selected BOM. Implement the ProcessBuilder supervisor, fixed trusted paths and JVM flags, ready deadline, stdout/stderr draining, bounded queues, command correlation and acknowledgement deadlines, reset/shutdown, epoch filtering, worker failure status. Implement REST contract, validation, ProblemDetail, a minimal API liveness endpoint and a checked-in OpenAPI document for REST and SSE. Dedicated metrics and an interactive API documentation UI are optional future work. Keep API alive when worker fails. Ensure bounded pending mutation and no auto replay; reconcile unknown outcome. Configure local dev origin policy.

## Acceptance criteria and tests
Spring integration tests with real worker: start, sample, experiment, invalid request, concurrent commands, timeout, reset during run, forced worker exit, no orphan on shutdown, path with spaces. Verify correct REST status and API health. Document startup commands.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain Spring MVC request flow, dependency injection, process lifecycle, failure isolation and 202 semantics. Stop after this phase.
