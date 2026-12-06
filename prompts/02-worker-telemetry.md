# Phase 02 — Standalone JVM and live telemetry

## Objective
Build runnable worker with real memory samples and GC events before implementing workloads.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Implement ready handshake, stdin command reader with shutdown/EOF, stdout serialized writer, stderr logs, worker runtime identity, 1s MXBean samples and JFR stream with bounded lifecycle. Verify actual event fields using Java 21 metadata. Include the worker JDK build, vendor, collector and heap flags in ready. Map cycle duration from the GC event duration and pauseDurationMs exclusively from its sumOfPauses. Preserve a missing sum as null, even when individual phase events are available. Emit the collection start time. Correlate summaries by gcId with bounded state and allow late updates. Keep JFR open until shutdown; no fake events. Build standalone executable jar at deterministic path.

## Acceptance criteria and tests
Run real child JVM integration tests: handshake, sample invariants, graceful shutdown, stdin EOF, invalid input handling, stdout protocol-only; test JFR mappings with fixtures and a real smoke recording. Cover unequal duration and pause sum, missing sum, observed zero and partial delivery. Document whether actual GC events were observed; no deterministic GC timing assertions.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain heap used/committed/max, JFR versus JMX, process stdin/stdout and event timing. Stop after this phase.
