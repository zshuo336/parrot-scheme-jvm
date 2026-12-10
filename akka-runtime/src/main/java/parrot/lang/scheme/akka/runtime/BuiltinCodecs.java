package parrot.lang.scheme.akka.runtime;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.Printer;
import parrot.lang.scheme.Reader;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.akka.SchemeMessage;

/** Stable binary and textual codecs shared by local and remote actors. */
public final class BuiltinCodecs {
    public static final String RAW = "bin:parrot.raw#v1";
    public static final String TEXT = "bin:parrot.text#v1";
    /** Canonical Scheme datum text. The payload is UTF-8 and must contain one datum. */
    public static final String DATUM = "bin:parrot.datum#v1";

    private BuiltinCodecs() {}

    public static SchemeMessage raw(Value value) {
        if (!(value instanceof Value.Bytes)) throw new IllegalArgumentException("raw codec requires a bytevector");
        Value.Bytes bytes = (Value.Bytes) value;
        byte[] payload = new byte[bytes.length()];
        for (int index = 0; index < payload.length; index++) payload[index] = (byte) bytes.ref(index);
        return new SchemeMessage(RAW, payload);
    }

    public static SchemeMessage text(Value value) {
        if (!(value instanceof Value.Str)) throw new IllegalArgumentException("text codec requires a string");
        return new SchemeMessage(TEXT, ((Value.Str) value).text().getBytes(StandardCharsets.UTF_8));
    }

    public static Value rawValue(SchemeMessage message) {
        if (!RAW.equals(message.typeKey())) throw new IllegalArgumentException("not a raw message");
        return new Value.Bytes(message.payload(), false);
    }

    public static Value textValue(SchemeMessage message) {
        if (!TEXT.equals(message.typeKey())) throw new IllegalArgumentException("not a text message");
        try {
            CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(message.payload()));
            return new Value.Str(decoded.toString(), false);
        } catch (CharacterCodingException error) {
            throw new IllegalArgumentException("text payload is not valid UTF-8", error);
        }
    }

    public static SchemeMessage datum(Value value) {
        return new SchemeMessage(DATUM, Printer.render(value, false).getBytes(StandardCharsets.UTF_8));
    }

    /** Re-reads through the bounded R6RS reader and rejects trailing data. */
    public static Value datumValue(SchemeMessage message) {
        if (!DATUM.equals(message.typeKey())) throw new IllegalArgumentException("not a datum message");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(message.payload())).toString();
        } catch (CharacterCodingException error) {
            throw new IllegalArgumentException("datum payload is not valid UTF-8", error);
        }
        try {
            return Reader.readDatum("akka-datum", text, ResourceLimits.DEFAULT);
        } catch (RuntimeException error) {
            if (error instanceof IllegalArgumentException) throw error;
            throw new IllegalArgumentException("datum payload is not one valid Scheme datum", error);
        }
    }

    public static CodecRegistry defaultRegistry() {
        return new CodecRegistry(java.util.List.of(
                new SchemeMessageCodec<Value.Bytes>() {
                    @Override public String typeKey() { return RAW; }
                    @Override public Class<Value.Bytes> javaType() { return Value.Bytes.class; }
                    @Override public Value toScheme(Value.Bytes value) { return value; }
                    @Override public Value.Bytes fromScheme(Value value) {
                        if (!(value instanceof Value.Bytes)) throw new IllegalArgumentException("expected bytevector");
                        return (Value.Bytes) value;
                    }
                },
                new SchemeMessageCodec<Value.Str>() {
                    @Override public String typeKey() { return TEXT; }
                    @Override public Class<Value.Str> javaType() { return Value.Str.class; }
                    @Override public Value toScheme(Value.Str value) { return value; }
                    @Override public Value.Str fromScheme(Value value) {
                        if (!(value instanceof Value.Str)) throw new IllegalArgumentException("expected string");
                        return (Value.Str) value;
                    }
                },
                new SchemeMessageCodec<Value>() {
                    @Override public String typeKey() { return DATUM; }
                    @Override public Class<Value> javaType() { return Value.class; }
                    @Override public Value toScheme(Value value) { return value; }
                    @Override public Value fromScheme(Value value) { return datumValue(datum(value)); }
                }));
    }
}
