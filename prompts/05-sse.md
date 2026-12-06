# Phase 05 — Real-time event stream

## Objective
Expose live telemetry to clients with bounded resource use and deterministic reconnect behavior.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Implement bounded snapshot store, sequence numbers, atomic initial snapshot/subscriber registration, SSE event serialization, heartbeats, slow-client eviction, max clients, epoch/reset handling and cleanup. Avoid blocking worker reader on network writes; document overflow behavior. Expose actual worker telemetry only. Keep REST contracts and docs current.

## Acceptance criteria and tests
Test initial snapshot followed by ordered increments, reconnect with new snapshot, no race gaps, stale epoch ignored, slow client eviction, bounded history, disconnected cleanup and worker failure notice. Demonstrate using curl or equivalent against actual running service.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain HTTP streaming, SSE vs WebSocket, backpressure, race-free registration and bounded queues. Stop after this phase.
