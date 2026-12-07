package dev.runtimelab.protocol;

import static dev.runtimelab.protocol.ProtocolException.Reason.*;

import java.io.OutputStream;
import java.math.BigInteger;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.LogicalType;

final class MessageJson {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .addModule(new SimpleModule()
                    .addDeserializer(UUID.class, new UuidDeserializer())
                    .addDeserializer(Instant.class, new UtcInstantDeserializer()))
            .build();

    private MessageJson() {
    }

    static WorkerMessage read(String json) throws ProtocolException {
        JsonNode node;
        try {
            node = MAPPER.readTree(json);
        } catch (JacksonException invalidJson) {
            throw new ProtocolException(MALFORMED_JSON);
        }
        if (node == null || node.isMissingNode()) {
            throw new ProtocolException(MALFORMED_JSON);
        }
        if (!node.isObject()) {
            throw new ProtocolException(INVALID_ENVELOPE);
        }

        IncomingEnvelope envelope;
        try {
            envelope = MAPPER.treeToValue(node, IncomingEnvelope.class);
        } catch (JacksonException invalidEnvelope) {
            throw new ProtocolException(INVALID_ENVELOPE);
        }
        if (!envelope.version().equals(BigInteger.valueOf(WorkerMessage.VERSION))) {
            throw new ProtocolException(UNSUPPORTED_VERSION);
        }
        MessageType type = MessageType.fromWireName(envelope.type());
        if (!envelope.payload().isObject()) {
            throw new ProtocolException(INVALID_PAYLOAD);
        }
        try {
            WorkerPayload payload = MAPPER.treeToValue(envelope.payload(), type.payloadClass);
            return new WorkerMessage(envelope.workerEpoch(), envelope.messageId(), envelope.timestamp(), payload);
        } catch (JacksonException invalidPayload) {
            throw new ProtocolException(INVALID_PAYLOAD);
        }
    }

    static void write(WorkerMessage message, OutputStream output) throws ProtocolException {
        MessageType type = switch (message.payload()) {
            case Command.Start ignored -> MessageType.START;
            case Command.Stop ignored -> MessageType.STOP;
            case Command.Release ignored -> MessageType.RELEASE;
            case Command.RequestGc ignored -> MessageType.REQUEST_GC;
            case Command.Shutdown ignored -> MessageType.SHUTDOWN;
            case WorkerEvent.Ready ignored -> MessageType.READY;
            case WorkerEvent.Ack ignored -> MessageType.ACK;
            case WorkerState ignored -> MessageType.STATE;
            case WorkerEvent.Sample ignored -> MessageType.SAMPLE;
            case WorkerEvent.GcEvent ignored -> MessageType.GC_EVENT;
            case WorkerEvent.Notice ignored -> MessageType.NOTICE;
        };
        try {
            MAPPER.writeValue(output, new OutgoingEnvelope(WorkerMessage.VERSION, type.wireName, message.workerEpoch(),
                    message.messageId(), message.timestamp(), message.payload()));
        } catch (JacksonException encodingFailure) {
            if (encodingFailure.getCause() instanceof ProtocolException protocolFailure) {
                throw protocolFailure;
            }
            throw new ProtocolException(INVALID_PAYLOAD);
        }
    }

    private record IncomingEnvelope(BigInteger version, String type, UUID workerEpoch, UUID messageId, Instant timestamp,
                                    JsonNode payload) {
        private IncomingEnvelope {
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(workerEpoch, "workerEpoch");
            Objects.requireNonNull(messageId, "messageId");
            Objects.requireNonNull(timestamp, "timestamp");
            Objects.requireNonNull(payload, "payload");
        }
    }

    private record OutgoingEnvelope(int version, String type, UUID workerEpoch, UUID messageId, Instant timestamp,
                                    WorkerPayload payload) {
    }

    private enum MessageType {
        START("start", Command.Start.class),
        STOP("stop", Command.Stop.class),
        RELEASE("release", Command.Release.class),
        REQUEST_GC("requestGc", Command.RequestGc.class),
        SHUTDOWN("shutdown", Command.Shutdown.class),
        READY("ready", WorkerEvent.Ready.class),
        ACK("ack", WorkerEvent.Ack.class),
        STATE("state", WorkerState.class),
        SAMPLE("sample", WorkerEvent.Sample.class),
        GC_EVENT("gcEvent", WorkerEvent.GcEvent.class),
        NOTICE("notice", WorkerEvent.Notice.class);

        private final String wireName;
        private final Class<? extends WorkerPayload> payloadClass;

        MessageType(String wireName, Class<? extends WorkerPayload> payloadClass) {
            this.wireName = wireName;
            this.payloadClass = payloadClass;
        }

        static MessageType fromWireName(String wireName) throws ProtocolException {
            for (MessageType type : values()) {
                if (type.wireName.equals(wireName)) {
                    return type;
                }
            }
            throw new ProtocolException(UNKNOWN_TYPE);
        }
    }

    private static final class UuidDeserializer extends ValueDeserializer<UUID> {
        private static final Pattern UUID_TEXT =
                Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

        @Override
        public UUID deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.hasToken(JsonToken.VALUE_STRING) && UUID_TEXT.matcher(parser.getString()).matches()) {
                return UUID.fromString(parser.getString());
            }
            return context.reportInputMismatch(UUID.class, "Expected a UUID string in 8-4-4-4-12 form");
        }
    }

    private static final class UtcInstantDeserializer extends ValueDeserializer<Instant> {
        @Override
        public Instant deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                String timestamp = parser.getString();
                if (timestamp.endsWith("Z") || timestamp.endsWith("+00:00")) {
                    try {
                        return Instant.parse(timestamp);
                    } catch (DateTimeParseException invalidTimestamp) {
                        return context.reportInputMismatch(Instant.class, "Invalid ISO-8601 timestamp");
                    }
                }
            }
            return context.reportInputMismatch(Instant.class, "Expected an ISO-8601 timestamp in UTC");
        }
    }
}
