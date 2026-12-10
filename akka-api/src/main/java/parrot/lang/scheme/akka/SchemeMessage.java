package parrot.lang.scheme.akka;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/** A bounded protocol message crossing the Scheme and Akka boundary. */
public final class SchemeMessage {
    public static final int MAX_TYPE_KEY_BYTES = 256;
    public static final int MAX_PAYLOAD_BYTES = 1024 * 1024;

    private final String typeKey;
    private final byte[] payload;
    private final Optional<TraceParent> traceParent;

    public SchemeMessage(String typeKey, byte[] payload) {
        this(typeKey, payload, Optional.empty());
    }

    public SchemeMessage(String typeKey, byte[] payload, Optional<TraceParent> traceParent) {
        Objects.requireNonNull(traceParent, "traceParent");
        this.typeKey = checkTypeKey(typeKey);
        this.payload = checkPayload(payload);
        traceParent.ifPresent(value -> Objects.requireNonNull(value, "trace parent"));
        this.traceParent = traceParent;
    }

    public String typeKey() { return typeKey; }

    /** Returns a defensive copy; callers may mutate the result without affecting this message. */
    public byte[] payload() { return payload.clone(); }

    public Optional<TraceParent> traceParent() { return traceParent; }

    public static String checkTypeKey(String value) {
        Objects.requireNonNull(value, "typeKey");
        if (value.isEmpty()) throw new IllegalArgumentException("type key must not be empty");
        if (value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_TYPE_KEY_BYTES)
            throw new IllegalArgumentException("type key exceeds " + MAX_TYPE_KEY_BYTES + " bytes");
        for (int offset = 0; offset < value.length();) {
            int point = value.codePointAt(offset);
            if (Character.isISOControl(point) || Character.isWhitespace(point))
                throw new IllegalArgumentException("type key contains whitespace or control characters");
            offset += Character.charCount(point);
        }
        return value;
    }

    public static byte[] checkPayload(byte[] value) {
        Objects.requireNonNull(value, "payload");
        if (value.length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("payload exceeds " + MAX_PAYLOAD_BYTES + " bytes");
        return value.clone();
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof SchemeMessage)) return false;
        SchemeMessage message = (SchemeMessage) other;
        return typeKey.equals(message.typeKey) && Arrays.equals(payload, message.payload)
                && traceParent.equals(message.traceParent);
    }

    @Override public int hashCode() {
        return 31 * (31 * typeKey.hashCode() + Arrays.hashCode(payload)) + traceParent.hashCode();
    }

    @Override public String toString() {
        return "SchemeMessage[" + typeKey + ", " + payload.length + " bytes, trace="
                + traceParent.map(TraceParent::traceId).orElse("none") + "]";
    }
}
