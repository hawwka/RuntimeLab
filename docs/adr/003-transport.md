# ADR 003 — NDJSON and SSE
Status: accepted design, implementation pending.
Use stdin/stdout NDJSON for local child IPC and REST + SSE for browser. No internal HTTP server, broker or WebSocket needed for one-way telemetry plus discrete commands. Require framing, bounds, acknowledgements, versioning and snapshot reconnect. No persistent replay. Revisit if remote workers or bidirectional high-frequency commands become necessary.
