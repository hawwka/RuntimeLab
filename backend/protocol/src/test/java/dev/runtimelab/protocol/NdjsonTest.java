package dev.runtimelab.protocol;

import static dev.runtimelab.protocol.ProtocolException.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.json.JsonMapper;

class NdjsonTest {
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID MESSAGE_ID = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    private static final UUID RUN_ID = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    private static final UUID COMMAND_ID = UUID.fromString("dddddddd-dddd-4ddd-8ddd-dddddddddddd");
    private static final Instant TIMESTAMP = Instant.parse("2026-01-01T00:00:00.123456789Z");
    private static final ExperimentConfig CONFIG = new ExperimentConfig(1024, 4, 15, true);
    private static final WorkerState IDLE = new WorkerState(WorkerState.WorkerStatus.READY,
            WorkerState.RunStatus.IDLE, null, null, 0, 0, 0, null, null);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @ParameterizedTest
    @MethodSource("messageTypes")
    void roundTripsEveryMessageType(String type, WorkerPayload payload) throws IOException {
        WorkerMessage message = message(payload);
        byte[] frame = encode(message);
        var wire = JSON.readTree(frame);

        assertThat(wire.size()).isEqualTo(6);
        assertThat(wire.get("version").asInt()).isEqualTo(1);
        assertThat(wire.get("type").asString()).isEqualTo(type);
        assertThat(wire.get("workerEpoch").asString()).isEqualTo(EPOCH.toString());
        assertThat(wire.get("messageId").asString()).isEqualTo(MESSAGE_ID.toString());
        assertThat(wire.get("timestamp").asString()).isEqualTo(TIMESTAMP.toString());
        assertThat(wire.get("payload").isObject()).isTrue();
        assertThat(Ndjson.read(new ByteArrayInputStream(frame))).contains(message);
    }

    private static Stream<Arguments> messageTypes() {
        return Stream.of(
                Arguments.of("start", new Command.Start(RUN_ID, CONFIG)),
                Arguments.of("stop", new Command.Stop(RUN_ID)),
                Arguments.of("release", new Command.Release()),
                Arguments.of("requestGc", new Command.RequestGc()),
                Arguments.of("shutdown", new Command.Shutdown()),
                Arguments.of("ready", new WorkerEvent.Ready(new WorkerEvent.WorkerIdentity(
                        "21.0.13.1+2-LTS", "Eclipse Adoptium", "OpenJDK 64-Bit Server VM",
                        List.of("G1 Young Generation", "G1 Old Generation"),
                        List.of("-Xms64m", "-Xmx256m", "-XX:+UseG1GC")), IDLE)),
                Arguments.of("ack", new WorkerEvent.Ack(COMMAND_ID, WorkerEvent.AckStatus.ACCEPTED, null)),
                Arguments.of("ack", new WorkerEvent.Ack(COMMAND_ID, WorkerEvent.AckStatus.REJECTED,
                        WorkerEvent.AckReason.STALE_RUN_ID)),
                Arguments.of("state", new WorkerState(WorkerState.WorkerStatus.READY, WorkerState.RunStatus.STOPPED,
                        RUN_ID, CONFIG, 4096, 2048, 2, WorkerState.StopReason.STOP_REQUESTED, TIMESTAMP.plusSeconds(60))),
                Arguments.of("sample", new WorkerEvent.Sample(new WorkerEvent.MemoryUsage(1024L, 2048L, 4096L),
                        new WorkerEvent.MemoryUsage(null, null, null), null,
                        List.of(new WorkerEvent.CollectorStats("G1 Young Generation", 0L, null)),
                        List.of(new WorkerEvent.MemoryPool("G1 Eden Space", new WorkerEvent.MemoryUsage(0L, 2048L, null))),
                        4096, 2048, 2)),
                Arguments.of("gcEvent", new WorkerEvent.GcEvent(7, "G1New", "G1 Evacuation Pause", 3.125, 0.75,
                        4096L, 2048L)),
                Arguments.of("notice", new WorkerEvent.Notice(WorkerEvent.NoticeCode.GC_REQUESTED, "Collecté 🧪\n\r", null)));
    }

    @Test
    void preservesUnknownMetricsAndObservedZero() throws IOException {
        WorkerMessage partial = message(new WorkerEvent.GcEvent(5, null, null, null, null, 0L, null));
        WorkerMessage observed = message(new WorkerEvent.GcEvent(5, "G1New", null, 1.25, 0.0, 0L, null));
        var partialPayload = JSON.readTree(encode(partial)).get("payload");
        var observedPayload = JSON.readTree(encode(observed)).get("payload");

        assertThat(partialPayload.get("pauseDurationMs").isNull()).isTrue();
        assertThat(partialPayload.get("afterHeapBytes").isNull()).isTrue();
        assertThat(partialPayload.get("beforeHeapBytes").isIntegralNumber()).isTrue();
        assertThat(partialPayload.get("beforeHeapBytes").asLong()).isZero();
        assertThat(observedPayload.get("pauseDurationMs").isNumber()).isTrue();
        assertThat(observedPayload.get("pauseDurationMs").asDouble()).isZero();
        assertThat(Ndjson.read(new ByteArrayInputStream(encode(partial)))).contains(partial);
        assertThat(Ndjson.read(new ByteArrayInputStream(encode(observed)))).contains(observed);

        String sample = """
                {"heap":{"usedBytes":0,"committedBytes":null,"maxBytes":null},
                 "nonHeap":{"usedBytes":null,"committedBytes":null,"maxBytes":null},
                 "uptimeMs":null,"collectors":[{"name":"G1 Young Generation","collectionCount":null,"collectionTimeMs":0}],
                 "allocatedPayloadBytesThisRun":0,"retainedPayloadBytes":0,"retainedObjectCount":0}
                """.lines().reduce("", String::concat);
        WorkerEvent.Sample decoded = (WorkerEvent.Sample) read(line("sample", sample)).orElseThrow().payload();
        assertThat(decoded.heap().usedBytes()).isZero();
        assertThat(decoded.nonHeap().usedBytes()).isNull();
        assertThat(decoded.uptimeMs()).isNull();
        assertThat(decoded.pools()).isNull();
        assertThat(decoded.collectors().getFirst().collectionCount()).isNull();
        assertThat(decoded.collectors().getFirst().collectionTimeMs()).isZero();
    }

    @Test
    void readsConsecutiveFramesAndReturnsEmptyOnlyAtCleanEof() throws IOException {
        WorkerMessage first = message(new Command.Release());
        WorkerMessage second = message(new WorkerEvent.Notice(WorkerEvent.NoticeCode.GC_REQUESTED, "Café\n\r", null));
        var output = new ByteArrayOutputStream();
        Ndjson.write(output, first);
        Ndjson.write(output, second);
        String wire = output.toString(StandardCharsets.UTF_8);
        assertThat(wire).contains("Café\\n\\r");
        assertThat(wire.lines()).hasSize(2);
        assertThat(wire).endsWith("\n").doesNotContain("\r");

        var input = new ByteArrayInputStream(wire.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8));
        assertThat(Ndjson.read(input)).contains(first);
        assertThat(Ndjson.read(input)).contains(second);
        assertThat(Ndjson.read(input)).isEmpty();
    }

    @Test
    void flushesEachWrittenFrame() throws IOException {
        var output = new ByteArrayOutputStream() {
            private boolean flushed;

            @Override
            public void flush() {
                flushed = true;
            }
        };
        Ndjson.write(output, message(new Command.Shutdown()));
        assertThat(output.flushed).isTrue();
    }

    @Test
    void acceptsAnExplicitUtcOffsetAndWritesCanonicalUtc() throws IOException {
        String offsetTime = TIMESTAMP.toString().replace("Z", "+00:00");
        WorkerMessage decoded = read(line("release", "{}").replace(TIMESTAMP.toString(), offsetTime)).orElseThrow();
        assertThat(decoded.timestamp()).isEqualTo(TIMESTAMP);
        assertThat(JSON.readTree(encode(decoded)).get("timestamp").asString()).isEqualTo(TIMESTAMP.toString());
    }

    @Test
    void enforcesTheExactUtf8ByteLimitOnReadAndWrite() throws IOException {
        int overhead = encode(notice("x")).length - 2;
        int available = Ndjson.MAX_FRAME_BYTES - overhead;
        String text = "é".repeat(available / 2) + "x".repeat(available % 2);
        WorkerMessage maximum = notice(text);
        byte[] frame = encode(maximum);
        assertThat(frame).hasSize(Ndjson.MAX_FRAME_BYTES + 1);
        assertThat(Ndjson.read(new ByteArrayInputStream(frame))).contains(maximum);
        assertThat(read(new String(frame, StandardCharsets.UTF_8).replace("\n", "\r\n"))).contains(maximum);
        assertFailure(new String(frame, StandardCharsets.UTF_8).replace(text, text + "x"), FRAME_TOO_LARGE);

        var output = new ByteArrayOutputStream();
        Ndjson.write(output, message(new Command.Release()));
        byte[] original = output.toByteArray();
        assertThatExceptionOfType(ProtocolException.class)
                .isThrownBy(() -> Ndjson.write(output, notice(text + "x")))
                .satisfies(error -> assertThat(error.reason()).isEqualTo(FRAME_TOO_LARGE));
        assertThat(output.toByteArray()).isEqualTo(original);
    }

    @Test
    void stopsReadingAnUnterminatedOversizedFrameAsSoonAsTheLimitIsExceeded() {
        var input = new ByteArrayInputStream(" ".repeat(Ndjson.MAX_FRAME_BYTES + 2).getBytes(StandardCharsets.UTF_8));
        assertThatExceptionOfType(ProtocolException.class)
                .isThrownBy(() -> Ndjson.read(input))
                .satisfies(error -> assertThat(error.reason()).isEqualTo(FRAME_TOO_LARGE));
        assertThat(input.available()).isEqualTo(1);
    }

    @Test
    void rejectsMalformedUtf8InsteadOfReplacingBytes() {
        byte[] frame = line("notice", "{\"code\":\"GC_REQUESTED\",\"message\":\"xyz\"}").getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < frame.length; i++) {
            if (frame[i] == 'x') {
                frame[i] = (byte) 0xC3;
                break;
            }
        }
        assertThatExceptionOfType(ProtocolException.class)
                .isThrownBy(() -> Ndjson.read(new ByteArrayInputStream(frame)))
                .satisfies(error -> assertThat(error.reason()).isEqualTo(INVALID_UTF8));
    }

    @ParameterizedTest
    @MethodSource("invalidFrames")
    void rejectsMalformedFramesAndEnvelopes(String wire, ProtocolException.Reason reason) {
        assertFailure(wire, reason);
    }

    private static Stream<Arguments> invalidFrames() {
        String release = line("release", "{}");
        return Stream.of(
                Arguments.of("\n", MALFORMED_JSON),
                Arguments.of("{bad}\n", MALFORMED_JSON),
                Arguments.of("[]\n", INVALID_ENVELOPE),
                Arguments.of(release.stripTrailing(), TRUNCATED_FRAME),
                Arguments.of(release.replace("\n", "\r"), TRUNCATED_FRAME),
                Arguments.of(release.replace("\"type\"", "\r\"type\""), INVALID_LINE_ENDING),
                Arguments.of(release.replace("\n", " {}\n"), MALFORMED_JSON),
                Arguments.of(release.replace("\"version\":1", "\"version\":1,\"version\":1"), MALFORMED_JSON),
                Arguments.of(release.replace("\"version\":1,", ""), INVALID_ENVELOPE),
                Arguments.of(release.replace("\"version\":1", "\"version\":1.0"), INVALID_ENVELOPE),
                Arguments.of(release.replace("\"version\":1", "\"version\":\"1\""), INVALID_ENVELOPE),
                Arguments.of(release.replace("\"version\":1", "\"version\":2"), UNSUPPORTED_VERSION),
                Arguments.of(release.replace("\"version\":1", "\"version\":4294967297"), UNSUPPORTED_VERSION),
                Arguments.of(release.replace("\"type\":\"release\",", ""), INVALID_ENVELOPE),
                Arguments.of(release.replace("\"release\"", "\"java.lang.Runtime\""), UNKNOWN_TYPE),
                Arguments.of(release.replace("\"payload\":{}", "\"extra\":{},\"payload\":{}"), INVALID_ENVELOPE),
                Arguments.of(release.replace(",\"payload\":{}", ""), INVALID_ENVELOPE),
                Arguments.of(release.replace("\"payload\":{}", "\"payload\":null"), INVALID_PAYLOAD),
                Arguments.of(release.replace(EPOCH.toString(), "1-1-1-1-1"), INVALID_ENVELOPE),
                Arguments.of(release.replace("\"messageId\":\"" + MESSAGE_ID + "\",", ""), INVALID_ENVELOPE),
                Arguments.of(release.replace(TIMESTAMP.toString(), "2026-01-01T01:00:00+01:00"), INVALID_ENVELOPE),
                Arguments.of(release.replace(TIMESTAMP.toString(), "no-dateZ"), INVALID_ENVELOPE),
                Arguments.of(release.replace("\"" + TIMESTAMP + "\"", "0"), INVALID_ENVELOPE));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"allocationRateMiBps\":4,\"durationSeconds\":15,\"retain\":true}",
            "{\"payloadBytes\":1024,\"durationSeconds\":15,\"retain\":true}",
            "{\"payloadBytes\":1024,\"allocationRateMiBps\":4,\"retain\":true}",
            "{\"payloadBytes\":1024,\"allocationRateMiBps\":4,\"durationSeconds\":15}",
            "{\"payloadBytes\":1024,\"allocationRateMiBps\":4,\"durationSeconds\":15,\"retain\":null}",
            "{\"payloadBytes\":1024,\"allocationRateMiBps\":4,\"durationSeconds\":15,\"retain\":\"true\"}",
            "{\"payloadBytes\":1024,\"allocationRateMiBps\":4,\"durationSeconds\":15,\"retain\":0}",
            "{\"payloadBytes\":1024,\"allocationRateMiBps\":4.5,\"durationSeconds\":15,\"retain\":false}",
            "{\"payloadBytes\":\"1024\",\"allocationRateMiBps\":4,\"durationSeconds\":15,\"retain\":false}",
            "{\"payloadBytes\":2147483648,\"allocationRateMiBps\":4,\"durationSeconds\":15,\"retain\":false}",
            "{\"payloadBytes\":255,\"allocationRateMiBps\":4,\"durationSeconds\":15,\"retain\":false}"
    })
    void rejectsMissingCoercedAndOutOfRangeConfigFields(String config) {
        assertFailure(line("start", "{\"runId\":\"" + RUN_ID + "\",\"config\":" + config + "}"), INVALID_PAYLOAD);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"status\":\"REJECTED\"",
            "\"status\":\"REJECTED\",\"reason\":null",
            "\"status\":\"REJECTED\",\"reason\":\"BOGUS\"",
            "\"status\":\"ACCEPTED\",\"reason\":\"INVALID_STATE\"",
            "\"status\":0",
            "\"status\":\"0\"",
            "\"status\":null",
            "\"reason\":null"
    })
    void rejectsMalformedAcknowledgements(String fields) {
        assertFailure(line("ack", "{\"commandId\":\"" + MESSAGE_ID + "\"," + fields + "}"), INVALID_PAYLOAD);
    }

    @Test
    void rejectsUnexpectedPayloadFieldsAndMissingCorrelationIds() {
        assertFailure(line("shutdown", "{\"unexpected\":true}"), INVALID_PAYLOAD);
        assertFailure(line("ack", "{\"status\":\"ACCEPTED\"}"), INVALID_PAYLOAD);
        assertFailure(line("stop", "{\"runId\":\"AAAAAAAAAAAAAAAAAAAAAA==\"}"), INVALID_PAYLOAD);
        assertFailure(line("stop", "{\"runId\":null}"), INVALID_PAYLOAD);
        assertFailure(line("stop", "{\"runId\":\"" + RUN_ID + "\",\"runId\":null}"), MALFORMED_JSON);
        assertFailure(line("notice", "{\"code\":\"GC_REQUESTED\",\"message\":1}"), INVALID_PAYLOAD);
        assertFailure(line("gcEvent", "{\"gcId\":0,\"pauseDurationMs\":1e999}"), INVALID_PAYLOAD);
        assertFailure(line("gcEvent", "{\"gcId\":0,\"beforeHeapBytes\":-1}"), INVALID_PAYLOAD);
        assertFailure(line("gcEvent", "{\"pauseDurationMs\":0}"), INVALID_PAYLOAD);
    }

    private static void assertFailure(String frame, ProtocolException.Reason reason) {
        assertThatExceptionOfType(ProtocolException.class)
                .isThrownBy(() -> read(frame))
                .satisfies(error -> assertThat(error.reason()).isEqualTo(reason));
    }

    private static String line(String type, String payload) {
        return "{\"version\":1,\"type\":\"%s\",\"workerEpoch\":\"%s\",\"messageId\":\"%s\",\"timestamp\":\"%s\",\"payload\":%s}\n"
                .formatted(type, EPOCH, MESSAGE_ID, TIMESTAMP, payload);
    }

    private static Optional<WorkerMessage> read(String frame) throws IOException {
        return Ndjson.read(new ByteArrayInputStream(frame.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] encode(WorkerMessage message) throws IOException {
        var output = new ByteArrayOutputStream();
        Ndjson.write(output, message);
        return output.toByteArray();
    }

    private static WorkerMessage notice(String text) {
        return message(new WorkerEvent.Notice(WorkerEvent.NoticeCode.GC_REQUESTED, text, null));
    }

    private static WorkerMessage message(WorkerPayload payload) {
        return new WorkerMessage(EPOCH, MESSAGE_ID, TIMESTAMP, payload);
    }
}
