# Standalone memory lab

The driver starts one Java 21 G1 worker, runs the six product presets through NDJSON, and prints its actual counters and heap samples. Allow roughly a minute and a half. The default rates describe targets. Thread scheduling, GC and process overhead can change what you observe.

From the repository root with the documented Temurin JDK in `JAVA_HOME`, run the build and the fixed-input driver.

```sh
./mvnw verify
"$JAVA_HOME/bin/java" -cp backend/worker/target/runtimelab-worker.jar examples/StandaloneLab.java
```

Each run keeps one bounded diagnostic recording under `backend/worker/target/standalone-*/worker.jfr`. The driver starts it with developer-only JVM recording options and prints the exact path after a graceful shutdown. These options operate outside the worker protocol. The recording uses a two-minute age and 16 MiB size setting, subject to JFR chunk rotation. [JDK Flight Recorder configuration](https://docs.oracle.com/en/java/javase/21/jfapi/flight-recorder-configurations.html)

1. **Idle.** Record the JDK build, vendor, collectors and heap flags printed in the handshake. Record heap used, committed and max. Used includes live objects and memory that a collection may reclaim. Committed reports the capacity available to the JVM, and max is its reported ceiling. The worker and its instrumentation use heap even with zero workload counters.
2. **Allocation and Retention.** Both runs target 4 MiB/s for 15 seconds with 1,024-byte arrays. Predict similar cumulative payload and different retained payload. Find the `retained.add` call that keeps each array reachable in the worker's experiment engine. Record the two cumulative payload counters, the retained counters and the heap-used samples. Payload counts cover array contents. Heap occupancy also includes object headers, alignment, references and other JVM activity. [ExperimentEngine.java](../../backend/worker/src/main/java/dev/runtimelab/worker/experiment/ExperimentEngine.java)
3. **Release and GC.** Compare the Retention sample immediately after the run with the sample after release. Release clears the worker's strong references and the retained counters, while cumulative allocation stays the same. Check whether heap usage changed in the sampled interval. The driver requests GC separately after the release sample, then demonstrates the GC preset. Compare the request notice with actual GC events and their cause and occurrence time. `System.gc()` asks the JVM to collect. A request can have no corresponding observed event.
4. **Allocation pressure.** The rate changes from 4 to 16 MiB/s while payload size, duration and retention stay fixed. Compare cumulative counters and collections actually observed with Allocation. A fourfold target rate can produce a different observed ratio after pacing and JVM scheduling.
5. **Leak simulation.** Predict which cap will stop retention. At 4 MiB/s, 64 MiB takes approximately 16 seconds and 16,384 arrays of 4,096 bytes. Compare the prediction with the actual stop reason and counters. Decide whether keeping those objects is a leak only after deciding whether the application still needs them. Observe release again.

Inspect the printed recording path with the Java 21 JFR tool.

```sh
recording='paste the exact worker.jfr path printed by the driver'
"$JAVA_HOME/bin/jfr" print --events jdk.GarbageCollection,jdk.GCPhasePause,jdk.GCHeapSummary "$recording"
```

Match `gcId` to the driver's JFR lines and compare the recording's `sumOfPauses` with `pauseSumMs` after converting to milliseconds. The cycle duration measures the full collection cycle. The driver prints a summary as soon as it sees that duration and suppresses repeat summaries for the 128 most recently printed IDs. JFR delivery can lag, events may arrive in pieces, and the worker can finish before its live stream delivers every recorded event. Record any IDs missing on either side. Use the worker's GC event and its cause as evidence of what was observed after a request, and report when you find no match.
