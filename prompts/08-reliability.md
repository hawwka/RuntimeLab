# Phase 08 — Engineering hardening and verification

## Objective
Review and test the complete vertical slice before packaging.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Audit bounds, validation on both sides, queue ownership, process cleanup, synchronization and timeouts, JSON framing, local origin restrictions, HTTP errors, logs, JFR lifetime, measurement accuracy and UI stale states. Add missing integration and browser smoke coverage as appropriate. Verify the Maven module boundaries. Introduce ArchUnit only if a concrete boundary regression warrants it. Fix demonstrated issues without redesigning unrelated code. Run the manual demo checklist and record real findings and environment.

## Acceptance criteria and tests
Pass relevant full suites; force worker failure and reset; verify history bounds and no orphan processes; exercise all presets and reconnection. Record actual observed GC behavior or explain non-observation, never fabricate. List remaining risks and environment-blocked checks.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain how to investigate a worker failure end-to-end and why test timing must be tolerant of nondeterministic GC. Stop after this phase.
