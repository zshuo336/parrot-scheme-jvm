package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.Printer;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.SchemeMessage;

/** Codec boundaries for empty, maximum and malformed payloads. */
class BuiltinCodecBoundaryTest {
    @Test void rawBytesRoundTripAtEveryBoundary() {
        for (int size : new int[]{0, 1, SchemeMessage.MAX_PAYLOAD_BYTES}) {
            byte[] payload = new byte[size];
            for (int index = 0; index < size; index++) payload[index] = (byte) (index * 31);
            Value.Bytes decoded = (Value.Bytes) BuiltinCodecs.rawValue(BuiltinCodecs.raw(new Value.Bytes(payload, false)));
            assertEquals(size, decoded.length());
            if (size > 0) {
                assertEquals(0, decoded.ref(0));
                assertEquals(((size - 1) * 31) & 0xff, decoded.ref(size - 1));
            }
        }
    }

    @Test void textRejectsInvalidUtf8AndAcceptsTheEmptyString() {
        assertEquals("", ((Value.Str) BuiltinCodecs.textValue(BuiltinCodecs.text(new Value.Str("", false)))).text());
        assertEquals("订单 🚀", ((Value.Str) BuiltinCodecs.textValue(
                BuiltinCodecs.text(new Value.Str("订单 🚀", false)))).text());
        for (byte[] invalid : new byte[][]{
                {(byte) 0xc3, 0x28},
                {(byte) 0xed, (byte) 0xa0, (byte) 0x80},
                {(byte) 0xe2, (byte) 0x82},
                {(byte) 0xff}})
            assertThrows(IllegalArgumentException.class,
                    () -> BuiltinCodecs.textValue(new SchemeMessage(BuiltinCodecs.TEXT, invalid)));
    }

    @Test void codecTypeKeysAreCheckedBeforeDecoding() {
        SchemeMessage text = new SchemeMessage(BuiltinCodecs.TEXT, "ok".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.rawValue(text));
        assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.datumValue(text));
        assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.textValue(
                new SchemeMessage(BuiltinCodecs.RAW, new byte[]{1})));
        assertThrows(IllegalArgumentException.class,
                () -> BuiltinCodecs.text(new Value.Int(1)));
        assertThrows(IllegalArgumentException.class,
                () -> BuiltinCodecs.raw(new Value.Str("x", false)));
    }

    @Test void datumOutputIsCanonicalAndReparsesToOneDatum() {
        Value original = Value.list(List.of(new Value.Str("a", false), Value.list(
                List.of(new Value.Int(1), new Value.Int(2)), false)), false);
        String canonical = Printer.render(original, false);
        SchemeMessage message = BuiltinCodecs.datum(original);
        assertEquals(canonical, new String(message.payload(), StandardCharsets.UTF_8));
        assertEquals(canonical, Printer.render(BuiltinCodecs.datumValue(message), false));
        assertEquals("😀", ((Value.Str) BuiltinCodecs.datumValue(
                new SchemeMessage(BuiltinCodecs.DATUM,
                        "\"\\x1F600;\"".getBytes(StandardCharsets.UTF_8)))).text());
    }

    @Test void datumRejectsTrailingDataEmptyAndDuplicatesAndUnknownKeys() {
        for (String invalid : new String[]{"", "   ", "1 2", "(1", "#<nope>"})
            assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.datumValue(
                    new SchemeMessage(BuiltinCodecs.DATUM, invalid.getBytes(StandardCharsets.UTF_8))));
        assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.datumValue(
                new SchemeMessage(BuiltinCodecs.DATUM, new byte[]{(byte) 0xc3, 0x28})));
        CodecRegistry registry = BuiltinCodecs.defaultRegistry();
        assertEquals(3, registry.size());
        assertTrue(registry.find("bin:unknown#v1").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new CodecRegistry(List.of(
                codec("dup"), codec("dup"))));
        assertTrue(registry.find(BuiltinCodecs.RAW).orElseThrow().javaType().isAssignableFrom(Value.Bytes.class));
    }

    private static SchemeMessageCodec<Value> codec(String key) {
        return new SchemeMessageCodec<Value>() {
            @Override public String typeKey() { return key; }
            @Override public Class<Value> javaType() { return Value.class; }
            @Override public Value toScheme(Value value) { return value; }
            @Override public Value fromScheme(Value value) { return value; }
        };
    }
}
