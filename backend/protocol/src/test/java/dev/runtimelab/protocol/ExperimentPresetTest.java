package dev.runtimelab.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ExperimentPresetTest {
    @Test
    void matchesTheSixProductDefaults() {
        assertThat(ExperimentPreset.values()).hasSize(6);
        assertThat(ExperimentPreset.IDLE.config()).isEmpty();
        assertThat(ExperimentPreset.ALLOCATION.config()).contains(new ExperimentConfig(1024, 4, 15, false));
        assertThat(ExperimentPreset.RETENTION.config()).contains(new ExperimentConfig(1024, 4, 15, true));
        assertThat(ExperimentPreset.GC.config()).contains(new ExperimentConfig(4096, 4, 10, true));
        assertThat(ExperimentPreset.LEAK_SIMULATION.config()).contains(new ExperimentConfig(4096, 4, 30, true));
        ExperimentConfig allocation = ExperimentPreset.ALLOCATION.config().orElseThrow();
        assertThat(ExperimentPreset.ALLOCATION_PRESSURE.config()).contains(new ExperimentConfig(
                allocation.payloadBytes(), allocation.allocationRateMiBps() * 4,
                allocation.durationSeconds(), allocation.retain()));
    }
}
