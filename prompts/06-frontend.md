# Phase 06 — Minimalistic interactive laboratory

## Objective
Build working one-page React UI connected to actual REST/SSE endpoints.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Create the frontend with React, TypeScript and Vite. Verify compatible versions, pin a supported Node LTS, commit the npm lockfile, and configure lint, type checking, Vitest and Testing Library. Implement feature-oriented components, typed API client and event parsing, six preset navigation, real metric cards, chart, control panel, timeline, worker/connection state, reset and recovery. Implement education tab shell and architecture view. Use the Vite development proxy and ECharts with gaps for missing samples. Plain CSS is sufficient and Tailwind is optional. Place GC markers at occurrence time and label pauseDurationMs as the collector-reported sum of pauses. Follow product visual rules, no scroll/entrance animation, no rounded pills, no fabricated fallback data. Handle delayed GC, nulls, reconnect, worker epoch changes and stale samples. Prevent unconfirmed optimistic state and clearly show pending/errors.

## Acceptance criteria and tests
Frontend lint/typecheck/test/build; component tests for control state, errors, reconnect, null metrics, delayed event placement and history bounds. If browser available, inspect desktop and mobile layouts and run live integration smoke. Report any browser verification blocker explicitly. Keyboard-accessible controls and text status.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain React state vs server state, REST mutations, EventSource, chart buffer and stale data. Stop after this phase.
