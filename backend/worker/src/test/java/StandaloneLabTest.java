import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import dev.runtimelab.protocol.WorkerEvent.GcEvent;

class StandaloneLabTest {
    private static final Instant OCCURRED_AT = Instant.parse("2026-01-01T00:00:00Z");
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final StandaloneLab.GcSummaryPrinter summaries =
            new StandaloneLab.GcSummaryPrinter(new PrintStream(output, false, StandardCharsets.UTF_8));

    @Test
    void printsOnceWhenCycleDurationArrivesBeforeTheLateHeapSummary() {
        summaries.print(OCCURRED_AT, new GcEvent(7, null, null, null, null, 2_048L, null));
        assertThat(output.toString(StandardCharsets.UTF_8)).isEmpty();

        String summary = "JFR gcId=7 occurrence=2026-01-01T00:00:00Z cause=G1 Evacuation Pause"
                + " cycleMs=3.125 pauseSumMs=0.75";
        summaries.print(OCCURRED_AT, new GcEvent(7, "G1New", "G1 Evacuation Pause", 3.125, 0.75, 2_048L, null));
        assertThat(output.toString(StandardCharsets.UTF_8).lines()).containsExactly(summary);

        summaries.print(OCCURRED_AT, new GcEvent(7, "G1New", "G1 Evacuation Pause", 3.125, 0.75, 2_048L, 1_024L));
        assertThat(output.toString(StandardCharsets.UTF_8).lines()).containsExactly(summary);
    }

    @Test
    void evictsTheOldestPrintedIdAfter128NewerCollections() {
        var first = new GcEvent(0, "G1New", "G1 Evacuation Pause", 0.0, null, null, null);
        summaries.print(OCCURRED_AT, first);
        for (long id = 1; id < 128; id++) {
            summaries.print(OCCURRED_AT, new GcEvent(id, "G1New", "G1 Evacuation Pause", 1.0, null, null, null));
        }
        summaries.print(OCCURRED_AT, first);
        assertThat(output.toString(StandardCharsets.UTF_8).lines()).hasSize(128);

        summaries.print(OCCURRED_AT, new GcEvent(128, "G1New", "G1 Evacuation Pause", 1.0, null, null, null));
        summaries.print(OCCURRED_AT, first);
        assertThat(output.toString(StandardCharsets.UTF_8).lines().filter(line -> line.startsWith("JFR gcId=0 ")))
                .hasSize(2);
    }
}
