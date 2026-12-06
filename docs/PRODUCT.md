# Product specification — RuntimeLab v0.1

## Goal
Make actual JVM memory behavior observable and understandable. One question: what happens when Java creates, retains and releases objects? The first four phases teach heap allocation, reachability and GC observation on a single Java 21 G1 worker. The browser edition makes the same experiments accessible to learners and interviewers. Workflow: hypothesis → configure → run → observe → explain → repeat. Not a benchmark or production hosting service.

## Six presets, one engine
| Preset | Payload bytes | Target MiB/s | Seconds | Retain | Educational action |
|---|---:|---:|---:|---|---|
| Idle | — | — | — | — | Observe without starting workload |
| Allocation | 1024 | 4 | 15 | no | Observe allocation and collection |
| Retention | 1024 | 4 | 15 | yes | Stop then release references |
| GC | 4096 | 4 | 10 | yes | Release then request GC |
| Allocation pressure | 1024 | 16 | 15 | no | Repeat Allocation at four times the target rate |
| Leak simulation | 4096 | 4 | 30 | yes | Predict which limit stops retention, check the stop reason, then release |

Defaults are hypotheses to validate, not guaranteed GC patterns. Allow parameter edits within server/worker limits. A bounded simulated leak is not an actual uncontrolled leak. No intentional OOM feature. A single shared worker/run; no concurrent experiments. Run controls: start, stop, release retained references (only when not running), request GC (only when not running), reset worker. Stop ends allocation but preserves retained data; auto-clear 60 seconds after run ends unless reset/released earlier. Retained data must be cleared before a new run. Idle continuously monitors the same worker. Worker restart clears history and state, visibly changes worker epoch.

## Standalone learning milestone (phase 03)

Start with Idle to see the cost of the worker and its instrumentation. Predict the effect of retaining references, then run Allocation and Retention with identical payload size, rate and duration. Find the Java line that keeps arrays reachable. Compare the allocated and retained payload counters with sampled heap usage before and after releasing the references. Observe release on its own before requesting GC as a separate action. Use actual GC events to establish whether a collection was observed. Record the exact worker JDK build, collector and heap flags alongside the results. Reuse this exercise in the browser lessons.

For Allocation pressure, predict how the higher rate changes cumulative payload and inspect the collections actually observed. For Leak simulation, the byte cap at the target rate predicts 64 MiB ÷ 4 MiB/s = 16 seconds and 16,384 arrays, below the 65,536-array limit. Compare that prediction with the actual stop reason and counters. Deciding whether retained objects constitute a leak requires knowing whether the application still needs them.

## UI
One laboratory page: compact header (version, worker Java, collector, connection), desktop sidebar with six presets and architecture section, responsive main workspace with heap cards, chart, controls, timestamped event timeline, explanation/source/technical tabs. Mobile stacks panels. Use near-black background, neutral panels, thin borders, 0–4px radii, muted blue accent, monospace metrics, keyboard focus, readable contrast and text for status. No scroll reveals, entrance effects, decorative gradients, glassmorphism or pointless motion. Disable chart animation; stable chart scale/layout and respect reduced motion. Bounded chart and timeline; indicate stale/disconnected states; never display fake zeroes in place of unknown values. Explicit units (MiB = 2^20 bytes). Disable controls based on authoritative state; surface errors; no optimistic start/stop. Architecture section shows actual components and links to source/doc paths; no animated architecture canvas necessary.

## Teaching content
Every preset: hypothesis, what to do, what to observe, why it may happen, relevant real source excerpt, limits. Explain used/committed/max, object reachability, GC roots, allocation versus retention, non-heap, stop-the-world pauses versus total collection duration, and asynchronous GC requests. Label payload estimates distinct from heap occupancy. Source excerpts must be synchronized with code using a test or generated build artifact; label omissions. Observations must be conditional and based on actual measurements, not guaranteed curves. Do not present retention as proof of a real application leak or a GC request as a guarantee.

## Out of scope
Diagnosing an unknown retaining path, thread stacks, direct buffers and total process memory are outside v0.1. Non-heap readings provide context only. Other exclusions include accounts, database, saved sessions, cloud deployment, arbitrary user Java, user JVM flags, multiple collectors, JMH, virtual-thread experiments, heap dumps, Kafka, Redis, Kubernetes, dashboards from external services, microservices, AI explanations.

## Release acceptance
From a clean checkout, a learner can complete the standalone exercise using a Java 21 JDK and Maven wrapper and inspect a real recording with the JDK jfr tool. For the browser edition, a learner can start one local Compose service, open the UI, observe real worker memory, run each preset safely, inspect GC events when they occur, release retained objects, request GC, reset the worker, recover from disconnect/worker failure, and read relevant source and explanations. Backend stays alive on worker termination; no orphan workers during normal shutdown. Tests, docs, CI and a reproducible demo checklist exist. No fabricated data or public hosting claim.
