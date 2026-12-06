# Phase 07 — Educational content and source explorer

## Objective
Make each experiment teach an observable JVM concept without expanding scope.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Reuse the phase 03 standalone exercise for Idle, Allocation and Retention. For Allocation pressure, change only the rate relative to Allocation. For Leak simulation, ask learners to predict the first limit and compare it with the actual stop reason. Present release and GC request as separate actions. Write six concise lessons with hypothesis, controls, expected patterns conditional on measurements, JVM explanation, pitfalls and actual source excerpts. Add technical tab displaying real units, data provenance and event details; add architecture view reflecting actual modules, IPC and telemetry paths. Implement source excerpt synchronization via build-generated excerpts or deterministic test; ensure excerpts safe and escaped. Explain memory retention vs leak, GC request caveats, payload bytes vs heap, cycle vs pause and JFR delays. No invented measurements or AI explanations.

## Acceptance criteria and tests
Every lesson maps to existing functionality and actual source. Verify synchronization and rendered source safety, keyboard tabs, correct preset defaults, the three phase 03 learning questions and conditional language. Test all six user paths with real worker where possible.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain how to read heap curves and distinguish observations, estimates and hypotheses. Stop after this phase.
