# Phase 09 — Docker Compose and CI

## Objective
Produce a reproducible local release and automated verification pipeline.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Build one multi-stage image. Compile the Vite bundle, package it as Spring static resources, and stage the worker jar separately at the fixed trusted path. One non-root Compose service runs the API and its child with the specified heap flags and initial resource limits. Publish only 127.0.0.1:8080:8080. Spring serves the UI, REST and SSE on that origin. Provide an API liveness health check and graceful shutdown. Add GitHub Actions for backend verify and frontend lint/typecheck/test/build; Compose smoke if runner supports it. Document native dev and Compose commands, versions and resource overhead.

## Acceptance criteria and tests
Clean build and docker compose up --build; UI live telemetry and controls; forced worker exit/reset; Compose down cleanup; verify that the root page and its assets load and that ordered SSE updates arrive incrementally from the same origin. CI YAML and local checks; if Docker unavailable, do not claim smoke passed. No public deployment.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain image vs container vs process vs JVM, same-origin static assets and streaming, resource limits and CI gates. Stop after this phase.
