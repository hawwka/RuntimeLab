# Phase 01 — Typed worker protocol

## Objective
Build the contract shared by worker and controller, independently of Spring.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Define immutable records, enums, validation rules, envelope version and JSON serialization using the BOM-managed Jackson 3 codec. Implement bounded UTF-8 NDJSON framing, explicit decoding and rejection of unknown types/version, invalid/oversized frames. Use stable error reasons and command correlations. Document examples of each message family and wire units. No process supervisor or UI changes.

## Acceptance criteria and tests
Round-trip tests for all message types, invalid types/versions, missing fields, frame bounds, null unsupported values; no Spring dependency in protocol. Validate arithmetic and parameter limits.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain serialization, framing, immutable DTOs and why an interface between processes is a contract. Stop after this phase.
