package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.Reader;
import parrot.lang.scheme.akka.SchemeMessage;

class BuiltinCodecsTest {
    @Test void builtinsRoundTrip() {
        assertEquals(BuiltinCodecs.RAW, BuiltinCodecs.defaultRegistry().find(BuiltinCodecs.RAW).orElseThrow().typeKey());
        assertEquals(BuiltinCodecs.TEXT, BuiltinCodecs.defaultRegistry().find(BuiltinCodecs.TEXT).orElseThrow().typeKey());

        SchemeMessage text = BuiltinCodecs.text(new Value.Str("订单", true));
        assertEquals("订单", ((Value.Str) BuiltinCodecs.textValue(text)).text());

        SchemeMessage raw = BuiltinCodecs.raw(new Value.Bytes(new byte[]{1, 2, 3}, false));
        Value.Bytes decoded = (Value.Bytes) BuiltinCodecs.rawValue(raw);
        assertEquals(List.of(1, 2, 3), List.of(decoded.ref(0), decoded.ref(1), decoded.ref(2)));
    }

    @Test void malformedUtf8IsRejected() {
        SchemeMessage bad = new SchemeMessage(BuiltinCodecs.TEXT, new byte[]{(byte) 0xc3, 0x28});
        assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.textValue(bad));
    }

    @Test void datumCodecRoundTripsOneBoundedR6rsDatum() {
        assertTrue(BuiltinCodecs.defaultRegistry().find(BuiltinCodecs.DATUM).isPresent());
        Value original = Value.list(List.of(new Value.Str("订单", false),
                new Value.Bytes(new byte[]{1, 2, 3}, false)), false);
        SchemeMessage encoded = BuiltinCodecs.datum(original);
        assertEquals("bin:parrot.datum#v1", encoded.typeKey());
        String text = new String(encoded.payload(), StandardCharsets.UTF_8);
        Value decoded = Reader.readDatum("test", text, parrot.lang.scheme.ResourceLimits.DEFAULT);
        assertEquals(2, Value.properList(decoded).size());

        SchemeMessage two = new SchemeMessage(BuiltinCodecs.DATUM,
                "1 2".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.datumValue(two));
        SchemeMessage empty = new SchemeMessage(BuiltinCodecs.DATUM, new byte[0]);
        assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.datumValue(empty));
        SchemeMessage invalid = new SchemeMessage(BuiltinCodecs.DATUM, new byte[]{(byte) 0xc3, 0x28});
        assertThrows(IllegalArgumentException.class, () -> BuiltinCodecs.datumValue(invalid));
    }
}
