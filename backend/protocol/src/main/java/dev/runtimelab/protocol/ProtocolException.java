package dev.runtimelab.protocol;

import java.io.IOException;

public final class ProtocolException extends IOException {
    private final Reason reason;

    ProtocolException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason {
        FRAME_TOO_LARGE,
        TRUNCATED_FRAME,
        INVALID_LINE_ENDING,
        INVALID_UTF8,
        MALFORMED_JSON,
        INVALID_ENVELOPE,
        UNSUPPORTED_VERSION,
        UNKNOWN_TYPE,
        INVALID_PAYLOAD
    }
}
