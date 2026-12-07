package dev.runtimelab.protocol;

import static dev.runtimelab.protocol.ProtocolException.Reason.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

public final class Ndjson {
    public static final int MAX_FRAME_BYTES = 64 * 1024;

    private Ndjson() {
    }

    /** Returns empty only at EOF between frames. The caller owns the stream. */
    public static Optional<WorkerMessage> read(InputStream input) throws IOException {
        int nextByte = input.read();
        if (nextByte == -1) {
            return Optional.empty();
        }

        var frame = new ByteArrayOutputStream();
        while (nextByte != '\n') {
            if (nextByte == '\r') {
                nextByte = input.read();
                if (nextByte == '\n') {
                    break;
                }
                if (nextByte != -1) {
                    throw new ProtocolException(INVALID_LINE_ENDING);
                }
            }
            if (nextByte == -1) {
                throw new ProtocolException(TRUNCATED_FRAME);
            }
            if (frame.size() == MAX_FRAME_BYTES) {
                throw new ProtocolException(FRAME_TOO_LARGE);
            }
            frame.write(nextByte);
            nextByte = input.read();
        }

        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(frame.toByteArray())).toString();
            return Optional.of(MessageJson.read(json));
        } catch (CharacterCodingException invalidUtf8) {
            throw new ProtocolException(INVALID_UTF8);
        }
    }

    /** Writes and flushes one LF-terminated frame. Serialize callers sharing an output stream. */
    public static void write(OutputStream output, WorkerMessage message) throws IOException {
        var frame = new FrameBuffer();
        MessageJson.write(message, frame);
        frame.bytes.writeTo(output);
        output.write('\n');
        output.flush();
    }

    private static final class FrameBuffer extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        @Override
        public void write(int value) throws IOException {
            requireCapacity(1);
            bytes.write(value);
        }

        @Override
        public void write(byte[] source, int offset, int length) throws IOException {
            requireCapacity(length);
            bytes.write(source, offset, length);
        }

        private void requireCapacity(int length) throws ProtocolException {
            if (length > MAX_FRAME_BYTES - bytes.size()) {
                throw new ProtocolException(FRAME_TOO_LARGE);
            }
        }
    }
}
