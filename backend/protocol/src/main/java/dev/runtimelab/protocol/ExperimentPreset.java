package dev.runtimelab.protocol;

import java.util.Optional;

public enum ExperimentPreset {
    IDLE("Idle", null),
    ALLOCATION("Allocation", new ExperimentConfig(1024, 4, 15, false)),
    RETENTION("Retention", new ExperimentConfig(1024, 4, 15, true)),
    GC("GC", new ExperimentConfig(4096, 4, 10, true)),
    ALLOCATION_PRESSURE("Allocation pressure", new ExperimentConfig(1024, 16, 15, false)),
    LEAK_SIMULATION("Leak simulation", new ExperimentConfig(4096, 4, 30, true));

    private final String label;
    private final ExperimentConfig config;

    ExperimentPreset(String label, ExperimentConfig config) {
        this.label = label;
        this.config = config;
    }

    public String label() {
        return label;
    }

    public Optional<ExperimentConfig> config() {
        return Optional.ofNullable(config);
    }
}
