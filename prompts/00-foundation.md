# Phase 00 — Repository foundation

## Objective
Create the buildable repository skeleton; no experiment implementation.

## Context and execution rules
Read AGENTS.md and all four normative documents plus ADRs. Inspect current repository, preserve existing work, identify the previous phase outputs and verify relevant prerequisites. Work autonomously within this phase only. Resolve implementation details pragmatically; document any contract deviation rather than silently changing it. No unrelated features, destructive operations, publishing or commits. If tool/network access blocks a check, report it.

## Implementation requirements
Create the root Maven parent, protocol and worker modules and a minimal plain worker entry point. Pin a maintained Java 21 JDK build and Maven wrapper. Import a stable Spring Boot 4.x dependency BOM for shared Jackson 3 version management. Verify official compatibility and document the selected versions. Spring MVC enters in phase 04 and frontend tooling in phase 06. Preserve supplied README content or move kit instructions to docs with links. Document commands, chosen versions and module dependency graph.

## Acceptance criteria and tests
Run ./mvnw verify from a clean checkout with the documented Java 21 JDK. Verify the worker entry point starts and the worker runtime classpath is free of Spring.

## Final report
List changed files and key runtime paths, design decisions and alternatives, exact commands and pass/fail/not-run outcomes, blockers, remaining limitations, and whether the phase is complete. Update relevant docs. Include three short learning questions and answers. Explain Maven reactor, dependency management, the JDK toolchain and worker startup. Stop after this phase.
