package dev.runtimelab.worker.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.management.MemoryUsage;

import org.junit.jupiter.api.Test;

class JvmSamplerTest {
    @Test
    void mapsUnavailableAndZeroMxBeanValuesDistinctly() {
        assertThat(JvmSampler.usage(null).usedBytes()).isNull();
        assertThat(JvmSampler.usage(new MemoryUsage(-1, 0, 2048, -1)).usedBytes()).isZero();
        assertThat(JvmSampler.usage(new MemoryUsage(-1, 0, 2048, -1)).committedBytes()).isEqualTo(2048);
        assertThat(JvmSampler.usage(new MemoryUsage(-1, 0, 2048, -1)).maxBytes()).isNull();
        assertThat(JvmSampler.known(-1)).isNull();
        assertThat(JvmSampler.known(0)).isZero();
    }
}
