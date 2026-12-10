package parrot.lang.scheme.akka.runtime;

import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.TraceParent;

/** Converts the existing Parrot 25-byte causal prefix without exposing tracing internals. */
public final class TraceParentCodec {
    private TraceParentCodec() {}

    public static byte[] encode(TraceParent trace) {
        byte[] result = new byte[25];
        result[0] = 1;
        System.arraycopy(hex(trace.traceId()), 0, result, 1, 16);
        System.arraycopy(hex(trace.spanId()), 0, result, 17, 8);
        return result;
    }

    public static TraceParent decodePrefix(byte[] payload) {
        if (payload.length < 25 || payload[0] != 1) throw new IllegalArgumentException("invalid causal prefix");
        return new TraceParent(hex(payload, 1, 16), hex(payload, 17, 8));
    }

    public static Value toScheme(TraceParent trace) {
        return Value.list(java.util.List.of(new Value.Str(trace.traceId(), false),
                new Value.Str(trace.spanId(), false)), false);
    }

    private static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int index = 0; index < result.length; index++) result[index] = (byte) Integer.parseInt(value.substring(index * 2, index * 2 + 2), 16);
        return result;
    }

    private static String hex(byte[] bytes, int offset, int count) {
        StringBuilder result = new StringBuilder(count * 2);
        for (int index = 0; index < count; index++) result.append(String.format("%02x", bytes[offset + index]));
        return result.toString();
    }
}
