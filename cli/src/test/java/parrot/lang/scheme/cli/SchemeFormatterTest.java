package parrot.lang.scheme.cli;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SchemeFormatterTest {
    @Test void indentsNestedFormsAndIsIdempotent() {
        String text = "(define (f x)\n(+ x\n1))\n";
        String expected = "(define (f x)\n  (+ x\n    1))\n";
        assertEquals(expected, SchemeFormatter.format("x", text));
        assertEquals(expected, SchemeFormatter.format("x", expected));
    }
    @Test void preservesStringsCommentsCharactersAndPhysicalNewlines() {
        String text = "(list #\\( #\\) #\\; #\\\"\r\n\"line\n  literal\" ; )\r\n#| comment (\n untouched |#\n#;(ignored\n1)\n[1\n2])\n";
        String formatted = SchemeFormatter.format("x", text);
        assertTrue(formatted.contains("\"line\n  literal\""));
        assertTrue(formatted.contains("; )\r\n"));
        assertTrue(formatted.contains(" untouched |#"));
        assertTrue(formatted.contains("#\\( #\\) #\\; #\\\"\r\n"));
        assertEquals(formatted, SchemeFormatter.format("x", formatted));
    }
    @Test void rejectsMalformedInputBeforeReturningAnyEdit() {
        assertThrows(parrot.lang.scheme.Source.Error.class, () -> SchemeFormatter.format("x", "(1]"));
    }
    @Test void unicodeLineEndingsAndEscapedContinuationsPreserveRuntimeStringValues() {
        String text = "(list ; comment\u0085(quote a)\u2028\"first\\\r\u0085   second\"\n\"literal\u2028  keep\")";
        String formatted = SchemeFormatter.format("x", text);
        try (parrot.lang.scheme.Engine before = new parrot.lang.scheme.Engine(); parrot.lang.scheme.Engine after = new parrot.lang.scheme.Engine()) {
            assertEquals(before.evaluate("before", text).value.toString(), after.evaluate("after", formatted).value.toString());
        }
        assertEquals(formatted, SchemeFormatter.format("x", formatted));
        assertTrue(formatted.contains("first\\\r\u0085   second"));
    }
}
