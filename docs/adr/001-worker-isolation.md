# ADR 001 — Separate child JVM
Status: accepted design. Phase 04 implements child process supervision by the control API.
Use a plain Java child JVM started by the Spring API, with fixed G1 and heap flags. Self-monitoring is simpler but mixes experimental and API allocations and shares failure risk. Separate container per run provides stronger resource isolation but adds orchestration and control complexity. Child process is a deliberate middle ground for local use, not a security sandbox. Revisit for concurrent users or collector comparisons.

For the browser release, package the Vite build with Spring and run the API and worker in one local Compose service. Separate JVMs preserve heap isolation. Serving assets and SSE on one origin removes a frontend server and its streaming proxy configuration. The standalone phase 03 exercise runs before either browser component is needed.
