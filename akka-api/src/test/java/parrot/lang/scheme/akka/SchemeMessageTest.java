package parrot.lang.scheme.akka;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SchemeMessageTest {
    @Test void payloadIsDefensiveAndBounded() {
        byte[] input = "hello".getBytes(StandardCharsets.UTF_8);
        SchemeMessage message = new SchemeMessage("demo.text.v1", input);
        input[0] = 0;
        assertEquals("hello", new String(message.payload(), StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,
                () -> new SchemeMessage("demo", new byte[SchemeMessage.MAX_PAYLOAD_BYTES + 1]));
    }

    @Test void typeKeyAndTraceAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> new SchemeMessage("", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new SchemeMessage("a b", new byte[0]));
        TraceParent trace = new TraceParent("0123456789abcdef0123456789abcdef", "0123456789abcdef");
        assertEquals(Optional.of(trace), new SchemeMessage("demo", new byte[0], Optional.of(trace)).traceParent());
        assertThrows(IllegalArgumentException.class,
                () -> new TraceParent("00000000000000000000000000000000", "0123456789abcdef"));
    }
}
