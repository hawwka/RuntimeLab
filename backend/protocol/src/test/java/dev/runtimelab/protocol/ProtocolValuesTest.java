package dev.runtimelab.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ProtocolValuesTest {
    private static final UUID RUN_ID = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    private static final ExperimentConfig CONFIG = new ExperimentConfig(1024, 4, 15, true);

    @Test
    void acceptsInclusiveBoundsAndConvertsMebibytesWithBinaryUnits() {
        assertThat(new ExperimentConfig(256, 1, 1, false).allocationBytesPerSecond()).isEqualTo(1_048_576L);
        assertThat(new ExperimentConfig(65_536, 16, 30, true).allocationBytesPerSecond()).isEqualTo(16_777_216L);
        assertThat(CONFIG.allocationBytesPerSecond()).isEqualTo(4_194_304L);
    }

    @ParameterizedTest
    @CsvSource({"255,4,15", "65537,4,15", "1024,0,15", "1024,17,15", "1024,4,0", "1024,4,31",
            "1024,2147483647,15"})
    void rejectsConfigurationOutsideEachLimit(int payload, int rate, int duration) {
        assertThatIllegalArgumentException().isThrownBy(() -> new ExperimentConfig(payload, rate, duration, true));
    }

    @Test
    void enforcesBothRetentionCapsIndependently() {
        assertThat(sample(67_108_864, 67_108_864, 65_536).retainedObjectCount()).isEqualTo(65_536);
        assertThatIllegalArgumentException().isThrownBy(() -> sample(67_108_865, 67_108_865, 16_384));
        assertThatIllegalArgumentException().isThrownBy(() -> sample(16_777_472, 16_777_472, 65_537));
        assertThatIllegalArgumentException().isThrownBy(() -> sample(1024, 2048, 2));
        assertThatIllegalArgumentException().isThrownBy(() -> sample(0, 0, 1));
    }

    @Test
    void enforcesThePresenceOfRunAndRetentionFieldsInState() {
        assertThatIllegalArgumentException().isThrownBy(() -> new WorkerState(WorkerState.WorkerStatus.READY,
                WorkerState.RunStatus.IDLE, RUN_ID, CONFIG, 0, 0, 0, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new WorkerState(WorkerState.WorkerStatus.READY,
                WorkerState.RunStatus.RUNNING, RUN_ID, CONFIG, 1024, 1024, 1, null, Instant.EPOCH));
        assertThatIllegalArgumentException().isThrownBy(() -> new WorkerState(WorkerState.WorkerStatus.READY,
                WorkerState.RunStatus.STOPPED, RUN_ID, CONFIG, 1024, 1024, 1, WorkerState.StopReason.STOP_REQUESTED, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new WorkerState(WorkerState.WorkerStatus.READY,
                WorkerState.RunStatus.COMPLETED, RUN_ID, CONFIG, 1024, 0, 0, null, null));
        assertThat(new WorkerState(WorkerState.WorkerStatus.READY, WorkerState.RunStatus.STOPPED,
                RUN_ID, CONFIG, 1024, 0, 0, WorkerState.StopReason.STOP_REQUESTED, null).retentionExpiresAt()).isNull();
    }

    @Test
    void copiesListInputsAndExposesImmutableLists() {
        var collectorNames = new ArrayList<>(List.of("G1 Young Generation"));
        var heapFlags = new ArrayList<>(List.of("-XX:+UseG1GC"));
        var identity = new WorkerEvent.WorkerIdentity("21.0.13.1+2-LTS", "Eclipse Adoptium",
                "OpenJDK 64-Bit Server VM", collectorNames, heapFlags);
        collectorNames.clear();
        heapFlags.clear();
        assertThat(identity.collectorNames()).containsExactly("G1 Young Generation");
        assertThat(identity.heapFlags()).containsExactly("-XX:+UseG1GC");

        var usage = new WorkerEvent.MemoryUsage(0L, 0L, null);
        var collectors = new ArrayList<>(List.of(new WorkerEvent.CollectorStats("G1 Young Generation", 0L, null)));
        var pools = new ArrayList<>(List.of(new WorkerEvent.MemoryPool("G1 Eden Space", usage)));
        var sample = new WorkerEvent.Sample(usage, usage, 0L, collectors, pools, 0, 0, 0);
        collectors.clear();
        pools.clear();
        assertThat(sample.collectors()).hasSize(1);
        assertThat(sample.pools()).hasSize(1);
        assertThatThrownBy(() -> sample.collectors().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> sample.pools().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    private static WorkerEvent.Sample sample(long allocated, long retained, int count) {
        var usage = new WorkerEvent.MemoryUsage(0L, 0L, null);
        return new WorkerEvent.Sample(usage, usage, null, List.of(), null, allocated, retained, count);
    }
}
