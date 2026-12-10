package parrot.lang.scheme.akka;

import java.util.Objects;

/** W3C-compatible 128-bit trace id and 64-bit span id carried through a request. */
public final class TraceParent {
    private final String traceId;
    private final String spanId;

    public TraceParent(String traceId, String spanId) {
        this.traceId = lowerHex(traceId, 32, "trace id");
        this.spanId = lowerHex(spanId, 16, "span id");
        if (isZero(traceId) || isZero(spanId))
            throw new IllegalArgumentException("trace and span identifiers must be non-zero");
    }

    public String traceId() { return traceId; }
    public String spanId() { return spanId; }

    private static String lowerHex(String value, int length, String label) {
        Objects.requireNonNull(value, label);
        if (value.length() != length) throw new IllegalArgumentException(label + " must have " + length + " hex characters");
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (!(ch >= '0' && ch <= '9') && !(ch >= 'a' && ch <= 'f'))
                throw new IllegalArgumentException(label + " requires lowercase hexadecimal");
        }
        return value;
    }

    private static boolean isZero(String value) {
        for (int index = 0; index < value.length(); index++) if (value.charAt(index) != '0') return false;
        return true;
    }

    @Override public boolean equals(Object other) {
        return other instanceof TraceParent && traceId.equals(((TraceParent) other).traceId)
                && spanId.equals(((TraceParent) other).spanId);
    }

    @Override public int hashCode() { return 31 * traceId.hashCode() + spanId.hashCode(); }

    @Override public String toString() { return "00-" + traceId + "-" + spanId + "-01"; }
}
