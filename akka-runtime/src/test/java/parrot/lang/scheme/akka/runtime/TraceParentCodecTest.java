package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import parrot.lang.scheme.akka.TraceParent;

class TraceParentCodecTest {
    @Test void parrotPrefixRoundTrips() {
        TraceParent trace = new TraceParent("0123456789abcdef0123456789abcdef", "fedcba9876543210");
        byte[] prefix = TraceParentCodec.encode(trace);
        assertEquals(25, prefix.length);
        assertEquals(1, prefix[0]);
        assertEquals(trace, TraceParentCodec.decodePrefix(prefix));
    }
}
