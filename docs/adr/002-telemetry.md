# ADR 002 — MXBeans and JFR
Status: accepted design. Phase 02 implements worker sampling and JFR streaming.
Use MXBeans for periodic state and JFR for actual GC events. Keep control API liveness independent of worker telemetry. Actuator-only hides JVM API learning; JFR-only is less direct for current periodic heap state. Separate event occurrence and receipt; GC duration is not pause time. Use the collector-reported sumOfPauses for the cycle pause total and null when unavailable. Phase events can arrive independently. Measurements include worker instrumentation overhead.
