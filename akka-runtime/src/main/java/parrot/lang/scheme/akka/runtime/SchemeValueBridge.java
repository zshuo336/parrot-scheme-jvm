package parrot.lang.scheme.akka.runtime;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.SchemeMessage;

/** Explicit Scheme scalar/list/bytevector conversions at trusted host boundaries. */
public final class SchemeValueBridge {
    private SchemeValueBridge() {}

    public static Value messageValue(SchemeMessage message) {
        return Value.list(List.of(
                new Value.Str(message.typeKey(), false),
                new Value.Bytes(message.payload(), false)), false);
    }

    public static SchemeMessage messageFrom(Value value) {
        List<Value> parts = Value.properList(value);
        if (parts.size() != 2 || !(parts.get(0) instanceof Value.Str) || !(parts.get(1) instanceof Value.Bytes))
            throw new IllegalArgumentException("message must be a pair of type-key string and bytevector");
        Value.Bytes payload = (Value.Bytes) parts.get(1);
        byte[] bytes = new byte[payload.length()];
        for (int index = 0; index < bytes.length; index++) bytes[index] = (byte) payload.ref(index);
        return new SchemeMessage(((Value.Str) parts.get(0)).text(), bytes);
    }

    public static Value scalar(Object value) {
        if (value instanceof Value) return (Value) value;
        if (value instanceof Boolean) return Value.bool((Boolean) value);
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
            return new Value.Int(((Number) value).longValue());
        if (value instanceof BigInteger) return new Value.Int((BigInteger) value);
        if (value instanceof Float || value instanceof Double) return new Value.Real(((Number) value).doubleValue());
        if (value instanceof String) return new Value.Str((String) value, false);
        throw new IllegalArgumentException("unsupported scalar host value: "
                + (value == null ? "null" : value.getClass().getName()));
    }

    /** Reads a positive millisecond duration, rejecting fractional or out-of-range values. */
    public static Duration timeout(Value value, Source.Span span) {
        if (!(value instanceof Value.Int)) throw new Source.Error("host-argument", "timeout must be an exact integer of milliseconds", span);
        BigInteger millis = ((Value.Int) value).value;
        if (millis.signum() <= 0 || millis.bitLength() > 31)
            throw new Source.Error("host-argument", "timeout must be between 1 and 2147483647 milliseconds", span);
        return Duration.ofMillis(millis.longValue());
    }

    public static Object scalarFrom(Value value) {
        if (value instanceof Value.Bool) return ((Value.Bool) value).value;
        if (value instanceof Value.Int) return ((Value.Int) value).value;
        if (value instanceof Value.Real) return ((Value.Real) value).value;
        if (value instanceof Value.Str) return ((Value.Str) value).text();
        if (value instanceof Value.Bytes) {
            Value.Bytes bytes = (Value.Bytes) value;
            byte[] result = new byte[bytes.length()];
            for (int index = 0; index < result.length; index++) result[index] = (byte) bytes.ref(index);
            return result;
        }
        throw new IllegalArgumentException("value is not a supported scalar");
    }

    public static Value list(java.util.Collection<?> values) {
        List<Value> result = new ArrayList<>(values.size());
        for (Object value : values) result.add(scalar(value));
        return Value.list(result, false);
    }

    public static Source.Error error(String code, String detail, Source.Span span) {
        return new Source.Error(code, detail, span);
    }
}
