package parrot.lang.scheme.akka;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Exact boundaries of the type key, payload and trace contract. */
class SchemeMessageBoundaryTest {
    @Test void emptyAndMaximumPayloadsAreAcceptedAndCopied() {
        SchemeMessage empty = new SchemeMessage("demo.empty", new byte[0]);
        assertArrayEquals(new byte[0], empty.payload());

        byte[] maximum = new byte[SchemeMessage.MAX_PAYLOAD_BYTES];
        Arrays.fill(maximum, (byte) 7);
        SchemeMessage message = new SchemeMessage("demo.max", maximum);
        maximum[0] = 0;
        byte[] copy = message.payload();
        assertEquals(SchemeMessage.MAX_PAYLOAD_BYTES, copy.length);
        assertEquals(7, copy[0], "constructor must copy its input");
        copy[1] = 0;
        assertEquals(7, message.payload()[1], "payload() must return a copy");
        assertThrows(IllegalArgumentException.class,
                () -> new SchemeMessage("demo.over", new byte[SchemeMessage.MAX_PAYLOAD_BYTES + 1]));
    }

    @Test void typeKeysEnforceByteLengthAndRejectWhitespaceAndControls() {
        String maximumAscii = "a".repeat(SchemeMessage.MAX_TYPE_KEY_BYTES);
        assertEquals(maximumAscii, new SchemeMessage(maximumAscii, new byte[0]).typeKey());
        assertThrows(IllegalArgumentException.class,
                () -> new SchemeMessage("a".repeat(SchemeMessage.MAX_TYPE_KEY_BYTES + 1), new byte[0]));
        // Three-byte UTF-8 characters must be measured in bytes, not UTF-16 units.
        String multilingual = "订单".repeat(43);
        assertTrue(multilingual.getBytes(StandardCharsets.UTF_8).length > SchemeMessage.MAX_TYPE_KEY_BYTES);
        assertThrows(IllegalArgumentException.class, () -> new SchemeMessage(multilingual, new byte[0]));
        for (String invalid : new String[]{"a b", "a\tb", "a\nb", "a\u0000b", " a", "a "})
            assertThrows(IllegalArgumentException.class, () -> new SchemeMessage(invalid, new byte[0]), invalid);
    }

    @Test void traceIdentityRequiresLowercaseNonZeroHex() {
        TraceParent trace = new TraceParent("0123456789abcdef0123456789abcdef", "fedcba9876543210");
        SchemeMessage message = new SchemeMessage("demo.trace", new byte[0], java.util.Optional.of(trace));
        assertEquals(trace, message.traceParent().orElseThrow());
        for (String[] invalid : new String[][]{
                {"0123456789ABCDEF0123456789ABCDEF", "0123456789abcdef"},
                {"0123456789abcdef", "0123456789abcdef"},
                {"0123456789abcdef0123456789abcdef", "0123456789abcde"},
                {"00000000000000000000000000000000", "0123456789abcdef"},
                {"0123456789abcdef0123456789abcdef", "0000000000000000"}})
            assertThrows(IllegalArgumentException.class, () -> new TraceParent(invalid[0], invalid[1]));
    }
}
