package dev.runtimelab.worker.telemetry;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.RuntimeMXBean;
import java.util.List;

import dev.runtimelab.protocol.WorkerEvent;
import dev.runtimelab.protocol.WorkerState;

public final class JvmSampler {
    private final RuntimeMXBean runtime = ManagementFactory.getRuntimeMXBean();
    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
    private final List<MemoryPoolMXBean> pools = ManagementFactory.getMemoryPoolMXBeans();

    public WorkerEvent.WorkerIdentity identity() {
        List<String> collectorNames = collectors.stream().map(GarbageCollectorMXBean::getName).toList();
        List<String> heapFlags = runtime.getInputArguments().stream()
                .filter(arg -> arg.startsWith("-Xms") || arg.startsWith("-Xmx") || arg.equals("-XX:+UseG1GC"))
                .toList();
        return new WorkerEvent.WorkerIdentity(System.getProperty("java.runtime.version"), runtime.getVmVendor(),
                runtime.getVmName(), collectorNames, heapFlags);
    }

    public Reading read() {
        return new Reading(usage(memory.getHeapMemoryUsage()), usage(memory.getNonHeapMemoryUsage()),
                known(runtime.getUptime()), collectors.stream().map(JvmSampler::collectorStats).toList(),
                pools.stream().map(pool -> new WorkerEvent.MemoryPool(pool.getName(), usage(pool.getUsage()))).toList());
    }

    public record Reading(WorkerEvent.MemoryUsage heap, WorkerEvent.MemoryUsage nonHeap, Long uptimeMs,
                          List<WorkerEvent.CollectorStats> collectors, List<WorkerEvent.MemoryPool> pools) {
        public WorkerEvent.Sample withCounters(WorkerState state) {
            return new WorkerEvent.Sample(heap, nonHeap, uptimeMs, collectors, pools,
                    state.allocatedPayloadBytesThisRun(), state.retainedPayloadBytes(), state.retainedObjectCount());
        }
    }

    static WorkerEvent.MemoryUsage usage(java.lang.management.MemoryUsage memory) {
        if (memory == null) {
            return new WorkerEvent.MemoryUsage(null, null, null);
        }
        return new WorkerEvent.MemoryUsage(known(memory.getUsed()), known(memory.getCommitted()), known(memory.getMax()));
    }

    private static WorkerEvent.CollectorStats collectorStats(GarbageCollectorMXBean collector) {
        return new WorkerEvent.CollectorStats(collector.getName(), known(collector.getCollectionCount()),
                known(collector.getCollectionTime()));
    }

    static Long known(long metric) {
        return metric < 0 ? null : metric;
    }
}
