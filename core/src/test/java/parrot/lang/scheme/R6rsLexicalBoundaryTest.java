package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class R6rsLexicalBoundaryTest {
    private static final String IMPORT = "(import (rnrs)) ";
    private static String quoted(String text) { return Engine.write(new Value.Str(text, false)); }
    private static String port(String text, boolean custom) {
        String input = "(open-string-input-port " + quoted(text) + ")";
        if (!custom) return input;
        return "(let ((source " + input + ")) (make-custom-textual-input-port \"lexical\" "
            + "(lambda (buffer start count) (let ((n (get-string-n! source buffer start count))) "
            + "(if (eof-object? n) 0 n))) #f #f #f))";
    }
    @Test void abbreviationPrefixesDoNotTerminateIdentifiersNumbersBooleansCharactersOrDots() {
        for (String prefix : List.of("name", "1", "#t", "#\\a", "(a .")) {
            for (String abbreviation : List.of("'", "`", ",", ",@")) {
                String text = prefix + abbreviation + "x" + (prefix.startsWith("(") ? ")" : "");
                Source.Error error = assertThrows(Source.Error.class,
                    () -> new Reader("boundary.ss", text).readAll(), text);
                assertEquals("reader", error.code, text);
                for (boolean custom : List.of(false, true)) {
                    String program = IMPORT + "(define p " + port(text, custom) + ") "
                        + "(guard (c ((lexical-violation? c) (list (i/o-read-error? c) "
                        + "(eq? p (i/o-error-port c))))) (read p) #f)";
                    assertEquals("(#t #t)", new Engine().evaluate("boundary-port.ss", program).value.toString(),
                        text + "; custom=" + custom);
                }
            }
        }
    }
    @Test void abbreviationCharactersRemainLegalCharacterDataAndEscapedIdentifierCharacters() {
        for (String text : List.of("#\\'", "#\\`", "#\\,", "a\\x27;b", "a\\x60;b", "a\\x2c;b")) {
            Value expected = new Reader("character.ss", text).readNext().orElseThrow().toValue(true);
            for (boolean custom : List.of(false, true)) {
                Value actual = new Engine().evaluate("character-port.ss", IMPORT + "(read " + port(text, custom) + ")").value;
                assertEquals(expected.toString(), actual.toString(), text + "; custom=" + custom);
            }
        }
    }
    @Test void actualDelimitersAndCompoundBoundariesStillSeparateData() {
        for (String text : List.of("1#t", "name(2)", "()'x", "\"s\"'x", "1 'x", "#\\a ,x")) {
            assertEquals(2, new Reader("adjacent.ss", text).readAll().size(), text);
            for (boolean custom : List.of(false, true)) {
                String program = IMPORT + "(let ((p " + port(text, custom) + ")) "
                    + "(let* ((a (read p)) (b (read p))) (eof-object? (read p))))";
                assertSame(Value.TRUE, new Engine().evaluate("adjacent-port.ss", program).value, text);
            }
        }
    }
}
