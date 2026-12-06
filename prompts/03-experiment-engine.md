# Phase 03 — Bounded workload engine

## Objective
Deliver a standalone JVM memory lab. Use the six presets in docs/PRODUCT.md and one engine with configurable allocation and retention.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Implement lifecycle state machine, start/stop, bounded allocations and retention, release, request GC, auto-clear and notices. Use monotonic pacing, real escaping/touched arrays in bounded batches, cap object count AND payload bytes, cooperative cancellation, independent command and telemetry processing. Enforce both validation and run/state rules. Emit state/acks and payload counters; no claim exact heap usage. Preserve retained data after stop until release/expiry. No Spring or API changes except protocol corrections with rationale.

## Standalone exercise

Provide one documented, runnable way to drive the real worker from a clean checkout using the Java 21 JDK and Maven wrapper. A small fixed-input demonstration driver or documented protocol harness can reuse the existing codec. Include build/run commands in the README and save the lesson where phase 07 can reuse it.

1. Capture Idle and record the full worker JDK build, collector and heap flags. Predict which counters will differ between Allocation and Retention.
2. Run the matched pair, locate the exact Java statement that retains the array and compare cumulative allocation, retained payload and sampled heap use.
3. After the run, release the references and observe the counters before separately requesting GC. Distinguish the request notice from any observed collection.
4. Document how to take a bounded, local developer JFR recording of this same worker over the exercise and inspect it with Java 21, for example `jfr print --events jdk.GarbageCollection,jdk.GCPhasePause,jdk.GCHeapSummary worker.jfr` when the recording is named `worker.jfr`. Keep this manual capture outside the application protocol. Compare collection IDs and pause sums over the recorded interval or report that no matching event was observed.

## Acceptance criteria and tests
Tests for limits, pacing strategy, stop and no further allocation, retention/clear/expiry, throttling, duplicate start and stale run IDs, real worker run/stop/release, no leak across runs. Verify worker responsiveness and the product preset defaults, including Allocation pressure changing only the rate relative to Allocation. Run the standalone instructions end to end. In the report use the actual output to answer which source line kept arrays reachable, why release changed the retained counter immediately, and what evidence established whether GC occurred. Record the observed stop reason for Leak simulation alongside the cap prediction. No deterministic GC timing assertions or intentional OOM.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain GC roots, strong references, object lifetime, allocation optimization, synchronization and cancellation. Stop after this phase.
