package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HostReferenceTest {
    @Test void typeTokensUseIdentityRatherThanPublicNamesOrPayloadClasses() {
        Value.HostType<String> first = new Value.HostType<>("example.node", String.class);
        Value.HostType<String> second = new Value.HostType<>("example.node", String.class);
        Value value = first.wrap("private");
        assertTrue(first.accepts(value)); assertFalse(second.accepts(value));
        assertEquals("private", first.unwrap(value));
        assertThrows(IllegalArgumentException.class, () -> second.unwrap(value));
        assertThrows(IllegalArgumentException.class, () -> first.unwrap(new Value.Str("private", false)));
    }

    @Test void invalidNamesAndNullPayloadsNeverEnterTheValueBoundary() {
        for (String name : new String[]{"", "Bad", "space name", "x>leak", "x".repeat(65)})
            assertThrows(IllegalArgumentException.class, () -> new Value.HostType<>(name, Object.class));
        assertThrows(NullPointerException.class, () -> new Value.HostType<>("valid", null));
        assertThrows(NullPointerException.class, () -> new Value.HostType<>("valid", Object.class).wrap(null));
    }

    @Test void printingDoesNotInspectThePayloadAndTheMarkerIsNotReadable() {
        Object payload = new Object() { @Override public String toString() { throw new AssertionError("Payload leaked"); } };
        Value reference = new Value.HostType<>("example.resource", Object.class).wrap(payload);
        assertEquals("#<host:example.resource>", Engine.write(reference));
        assertSame(reference, reference.toJava()); assertSame(reference, Value.fromJava(reference));
        assertThrows(Source.Error.class, () -> new Reader("reference.ss", Engine.write(reference)).readAll());
    }

    @Test void equalityUsesTheReferenceIdentityEvenForSharedEqualPayloads() {
        Value.HostType<String> type = new Value.HostType<>("example.resource", String.class);
        Value first = type.wrap("same"), second = type.wrap("same");
        assertTrue(Primitives.eqv(first, first)); assertTrue(Primitives.equal(first, first));
        assertFalse(Primitives.eqv(first, second)); assertFalse(Primitives.equal(first, second));
        assertFalse(Primitives.equal(first, new Value.Str("same", false)));
    }

    @Test void hostReferencesCrossTheVmWithoutBecomingProceduresRecordsOrData() {
        Value.HostType<String> type = new Value.HostType<>("example.resource", String.class);
        Value first = type.wrap("same"), second = type.wrap("same");
        NativeLibrary library = new NativeLibrary("probe references", List.of(BigInteger.ONE), Map.of(
            "first", new NativeLibrary.Function(0, 0, (args, span) -> List.of(first)),
            "second", new NativeLibrary.Function(0, 0, (args, span) -> List.of(second))));
        try (Engine engine = new Engine(text -> {}, Map.of(), List.of(library))) {
            String program = "(import (rnrs) (probe references)) (let* ((a (first)) (b (second)) (h (make-eq-hashtable))) "
                + "(hashtable-set! h a 42) (list (eq? a a) (eqv? a b) (equal? a b) (procedure? a) (record? a) "
                + "(vector? a) (hashtable-ref h a #f) (hashtable-ref h b #f) (call-with-values (lambda () (values a b)) list)))";
            assertEquals("(#t #f #f #f #f #f 42 #f (#<host:example.resource> #<host:example.resource>))",
                Engine.write(engine.evaluate("reference.ss", program).value));
        }
    }
}
