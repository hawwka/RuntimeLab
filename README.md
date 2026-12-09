# RuntimeLab v0.1 - Codex Implementation kit

Build a Java 21 G1 memory lab in two milestones. By phase 03 you can run a standalone experiment and inspect a real JFR recording. Phases 04–10 turn that experiment into a local browser application. This kit contains specifications and prompts. Each phase produces the code and commands used by the next one.

## Build and run the standalone worker

| Component | Pinned version |
|---|---|
| [Eclipse Temurin JDK](https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.13.1%2B2) | `21.0.13.1+2` (runtime build `21.0.13.1+2-LTS`) |
| [Apache Maven](https://maven.apache.org/docs/3.9.16/release-notes.html) | `3.9.16` |
| [Apache Maven Wrapper](https://maven.apache.org/tools/wrapper/) | `3.3.4`, script-only |
| [Spring Boot dependency BOM](https://spring.io/blog/2026/11/20/spring-boot-4-1-3-available-now/) | `4.1.3` |
| [Apache Maven Shade Plugin](https://maven.apache.org/plugins/maven-shade-plugin/plugin-info.html) | `3.6.2`, standalone JAR packaging |

Boot 4.1.3 supports Java 17 through 27 and Maven 3.6.3 or later. The API uses the BOM's Spring MVC starter and embedded Tomcat 11.0.27. The BOM also manages Jackson Databind 3.1.8, JUnit Jupiter 6.0.3 and AssertJ 3.27.7. [Boot system requirements](https://docs.spring.io/spring-boot/4.1/system-requirements.html) · [Managed versions](https://docs.spring.io/spring-boot/4.1/appendix/dependency-versions/coordinates.html)

Install the full Temurin JDK for your platform and set `JAVA_HOME` to its installation directory. The Maven toolchain checks for the pinned Temurin build, and the compiler targets Java 21 with `--release 21`. With the pinned JDK in `JAVA_HOME`, Maven uses it directly without a separate toolchains file. The wrapper downloads and verifies Maven on the first run. A fresh build needs access to Maven Central. On POSIX, the first wrapper run needs `unzip` and either `sha256sum` or `shasum`. On Windows Command Prompt, use `mvnw.cmd` and `"%JAVA_HOME%\bin\java.exe"` in place of the POSIX commands.

```sh
export JAVA_HOME=/path/to/jdk-21.0.13.1+2
"$JAVA_HOME/bin/java" -version
./mvnw --version
./mvnw verify
"$JAVA_HOME/bin/java" -cp backend/worker/target/runtimelab-worker.jar examples/StandaloneLab.java
```

The fixed-input exercise runs all six presets in one child JVM and prints a path to its bounded JFR recording. Use the [standalone memory lesson](docs/lessons/standalone-memory.md) to compare the results, find the retaining source line, and inspect the recording.

To drive the worker directly over NDJSON, start it with a worker epoch.

```sh
epoch=aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa
"$JAVA_HOME/bin/java" -Xms64m -Xmx256m -XX:+UseG1GC \
  -jar backend/worker/target/runtimelab-worker.jar "$epoch"
```

Use a fresh epoch UUID for each separately tracked worker. Keep stdin open to observe the `ready` handshake, roughly one `sample` and idle `state` per second, and `gcEvent` updates when JFR delivers GC events. Standard output contains UTF-8 NDJSON. Startup and failure diagnostics go to stderr. End stdin to stop the worker (Ctrl+D in a POSIX terminal at an empty input line). The following v1 shutdown frame works with the example epoch. The worker flushes its correlated ack before exiting successfully.

```json
{"version":1,"type":"shutdown","workerEpoch":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa","messageId":"bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb5","timestamp":"2026-01-01T00:00:00Z","payload":{}}
```

The real-child tests cover startup, sampling, workload commands, shutdown, EOF and protocol failures. The JFR smoke test applies bounded pressure in the test JVM. When its raw listener observes a collection, the test requires a live publication with the same GC ID and pause sum, and checks the cycle against a covering recording. If the raw listener sees no collection during the bounded wait, the test reports that outcome. You can inspect the event schemas with the JDK.

```sh
"$JAVA_HOME/bin/jfr" metadata --events 'jdk.GarbageCollection,jdk.GCPhasePause,jdk.GCHeapSummary'
```

The worker's standalone JAR bundles its runtime dependencies. Maven Enforcer bans direct and transitive Spring dependencies in the worker and protocol modules.

The root POM aggregates three modules. The worker and API each depend on the protocol. To build and test just the standalone modules, run `./mvnw -pl backend/worker -am verify`.

```text
backend/worker ──depends on──▶ backend/protocol
backend/api    ──depends on──▶ backend/protocol
```

The protocol JAR provides the shared preset defaults, immutable messages, Jackson codec and bounded NDJSON framing. Run its tests with `./mvnw -pl backend/protocol -am test`. [Child IPC contract and examples](docs/CONTRACT.md#child-ipc)

## Run the control API (phase 04)

From the repository root with the pinned JDK in `JAVA_HOME`, package both runnable JARs and start the API.

```sh
./mvnw package
"$JAVA_HOME/bin/java" -jar backend/api/target/runtimelab-api.jar
```

In another terminal, check liveness independently of the worker and poll the lab until `workerStatus` is `READY`. Repeat the lab request to see actual samples arrive about once per second.

```sh
curl -fsS http://127.0.0.1:8080/api/v1/health
curl -fsS http://127.0.0.1:8080/api/v1/lab
curl -fsS -H 'Content-Type: application/json' \
  -d '{"payloadBytes":1024,"allocationRateMiBps":4,"durationSeconds":15,"retain":true}' \
  http://127.0.0.1:8080/api/v1/experiments
```

Copy the returned `runId` into the stop URL. Stop only while the run is active. Release works after the run ends. Reset ends a run and replaces the child, including when a failed child has already exited.

```sh
run_id=PASTE_THE_RETURNED_RUN_ID
curl -fsS -H 'Content-Type: application/json' -d '{}' \
  "http://127.0.0.1:8080/api/v1/experiments/$run_id/stop"
curl -fsS -H 'Content-Type: application/json' -d '{}' http://127.0.0.1:8080/api/v1/memory/release
curl -fsS -H 'Content-Type: application/json' -d '{}' http://127.0.0.1:8080/api/v1/gc/request
curl -fsS -H 'Content-Type: application/json' -d '{}' http://127.0.0.1:8080/api/v1/worker/reset
```

Stop the API with Ctrl+C. Normal Spring shutdown closes the child. The default worker JAR path is relative to the repository root. From another working directory, pass `"--runtimelab.worker.jar=/absolute/path/to/runtimelab-worker.jar"` to Spring. This path is trusted launch configuration.

The API listens on loopback. The later Vite server should proxy `/api/v1` on its own loopback origin and preserve the original Host. Phase 04 uses REST polling. The OpenAPI document also specifies the planned SSE route. Run `./mvnw verify` from the root to build the separate worker artifact before the API integration tests. [REST contract](docs/CONTRACT.md#rest-all-under-apiv1) · [OpenAPI](docs/openapi.yaml)

## Build guide

1. Open the **RuntimeLab** project folder in your IDE. It starts with a working copy of the kit. Keep the sibling **RuntimeLab v0.1 - Codex Implementation kit** as your reference. If starting elsewhere, copy `AGENTS.md`, `README.md`, `docs/` and `prompts/` into the new project root.
2. Start a Codex session in the project folder. Send the first prompt below. Phase 00 sets up the Maven wrapper and records the chosen Java 21 build. The standalone milestone needs a full JDK for the `jfr` tool. Node enters in phase 06 and Docker in phase 09.
3. After each phase, read its report, review the changed files, and repeat its verification commands. Resolve failures or record a genuine environment blocker before proceeding. Use the same instruction with the next numbered filename from `prompts/`. Each prompt ends at its own acceptance criteria.

```text
Read AGENTS.md and prompts/00-foundation.md. Implement phase 00 only. Run its checks and report the results.
```

| Phases | Deliverable | What to try |
|---|---|---|
| 00–03 | Maven foundation, typed protocol, worker telemetry, workload and standalone lesson | Follow the phase 03 README commands. Predict the Allocation/Retention difference, find the retaining line, release the references and check a recording with the JDK jfr tool. This is a complete stopping point for studying the heap. |
| 04–07 | Spring MVC supervisor, SSE, React lab and six lessons | Repeat the same experiment in the browser. Compare Allocation with Allocation pressure while keeping payload size and duration fixed. |
| 08–10 | Reliability checks, one Compose service and release review | Follow the clean-checkout demo. Verify the browser and worker recover after a worker reset and that shutdown cleans up the child. |

## Where decisions live

- [Product](docs/PRODUCT.md) defines the learning goals, preset defaults and acceptance criteria.
- [Architecture](docs/ARCHITECTURE.md) and [ADRs](docs/adr/) explain the processes, memory limits, telemetry and packaging.
- [Contract](docs/CONTRACT.md) defines worker messages, HTTP operations, event fields and units.
- [Quality](docs/QUALITY.md) defines the tests and manual exercises. [Phase prompts](prompts/) specify when to implement them.
- [Repository instructions](AGENTS.md) apply in every phase. Record actual observations and explain any deviation from the specifications.

## Technical references

- [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html) and [JSON support](https://docs.spring.io/spring-boot/reference/features/json.html)
- [MemoryMXBean](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/MemoryMXBean.html), [RecordingStream](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jfr/jdk/jfr/consumer/RecordingStream.html) and [ProcessBuilder](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ProcessBuilder.html)
- [Java 21 jfr command](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jfr.html) and [OpenJDK 21 GC event metadata](https://github.com/openjdk/jdk21u/blob/master/src/hotspot/share/jfr/metadata/metadata.xml)
