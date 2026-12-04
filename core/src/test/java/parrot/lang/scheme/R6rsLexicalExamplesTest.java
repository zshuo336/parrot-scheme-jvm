package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Independent values from the R6RS 4.2/4.3 example tables, through all reader entries. */
class R6rsLexicalExamplesTest {
    private static final String IMPORT = "(import (rnrs) (rnrs mutable-strings)) ";

    private String port(String input, boolean custom) {
        String literal = Engine.write(new Value.Str(input, false));
        if (!custom) return "(open-string-input-port " + literal + ")";
        return "(let ((s " + literal + ") (at 0)) "
            + "(make-custom-textual-input-port \"official-one-scalar\" "
            + "(lambda (b start count) (if (or (= count 0) (= at (string-length s))) 0 "
            + "(begin (string-set! b start (string-ref s at)) (set! at (+ at 1)) 1))) #f #f #f))";
    }

    private void datum(String input, String expected) {
        assertEquals(expected, new Reader("official.ss", input).readNext().orElseThrow().toValue(true).toString(), input);
        for (boolean custom : List.of(false, true)) {
            try (Engine engine = new Engine()) {
                assertEquals(expected, engine.evaluate("official-port.ss", IMPORT
                    + "(get-datum " + port(input, custom) + ")").value.toString(), input);
            }
        }
    }

    private void character(String input, int expected) {
        assertEquals(expected, ((Value.Chr) new Reader("official.ss", input)
            .readNext().orElseThrow().toValue(true)).scalar, input);
        for (boolean custom : List.of(false, true)) {
            try (Engine engine = new Engine()) {
                assertEquals(Integer.toString(expected), engine.evaluate("official-port.ss", IMPORT
                    + "(char->integer (get-datum " + port(input, custom) + "))").value.toString(), input);
            }
        }
    }

    private void string(String input, String expected) {
        assertEquals(expected, ((Value.Str) new Reader("official.ss", input)
            .readNext().orElseThrow().toValue(true)).text(), input);
        for (boolean custom : List.of(false, true)) {
            try (Engine engine = new Engine()) {
                assertEquals(expected, ((Value.Str) engine.evaluate("official-port.ss", IMPORT
                    + "(get-datum " + port(input, custom) + ")").value).text(), input);
            }
        }
    }

    private void reject(String input) {
        assertEquals("reader", assertThrows(Source.Error.class,
            () -> new Reader("official.ss", input).readAll(), input).code, input);
        for (boolean custom : List.of(false, true)) {
            try (Engine engine = new Engine()) {
                assertSame(Value.TRUE, engine.evaluate("official-port.ss", IMPORT
                    + "(let ((p " + port(input, custom) + ")) "
                    + "(guard (c ((lexical-violation? c) (and (i/o-read-error? c) "
                    + "(eq? p (i/o-error-port c))))) (get-datum p) #f))").value, input);
            }
        }
    }

    @Test void officialCharacterTableHasIndependentScalarExpectations() {
        String[] inputs = {"#\\a", "#\\A", "#\\(", "#\\ ", "#\\nul", "#\\alarm", "#\\backspace",
            "#\\tab", "#\\linefeed", "#\\newline", "#\\vtab", "#\\page", "#\\return", "#\\esc",
            "#\\space", "#\\delete", "#\\xFF", "#\\x03BB", "#\\x00006587", "#\\\u03bb", "#\\xA",
            "#\\xff", "#\\x000000001", "#\\x10FFFF"};
        int[] values = {97, 65, 40, 32, 0, 7, 8, 9, 10, 10, 11, 12, 13, 27, 32, 127,
            255, 955, 25991, 955, 10, 255, 1, 0x10ffff};
        for (int i = 0; i < inputs.length; i++) character(inputs[i], values[i]);
    }

    @Test void officialCharacterRejectionsRaiseLexicalAndPortConditions() {
        for (String input : List.of("#\\x0001z", "#\\\u03bbx", "#\\alarmx", "#\\Alarm", "#\\alert",
            "#\\(x)", "#\\(x", "#\\x00110000", "#\\xD800")) reject(input);
        for (boolean custom : List.of(false, true)) {
            try (Engine engine = new Engine()) {
                for (String[] example : new String[][]{{"#\\alarm x", "(7 x #t)"},
                    {"#\\x ff", "(120 ff #t)"}, {"#\\x(ff)", "(120 (ff) #t)"}, {"#\\((x)", "(40 (x) #t)"}}) {
                    assertEquals(example[1], engine.evaluate("official-following.ss", IMPORT
                        + "(let ((p " + port(example[0], custom) + ")) "
                        + "(list (char->integer (get-datum p)) (get-datum p) (eof-object? (get-datum p))))").value.toString());
                }
            }
        }
    }

    @Test void officialStringTableHasIndependentScalarExpectations() {
        String[][] examples = {{"\"abc\"", "abc"}, {"\"\\x41;bc\"", "Abc"}, {"\"\\x41; bc\"", "A bc"},
            {"\"\\x41bc;\"", "\u41bc"}, {"\"\\x00000041;\"", "A"},
            {"\"\\x0010FFFF;\"", new String(Character.toChars(0x10ffff))}, {"\"\\x000000001;\"", "\u0001"},
            {"\"A\nbc\"", "A\nbc"}, {"\"\u03bb\"", "\u03bb"}, {"\"\\x03bb;\"", "\u03bb"},
            {"\"\\a\\b\\t\\n\\v\\f\\r\\\"\\\\\"", "\u0007\b\t\n\u000b\f\r\"\\"}};
        for (String[] example : examples) string(example[0], example[1]);
    }

    @Test void officialStringRejectionsRaiseLexicalAndPortConditions() {
        for (String input : List.of("\"\\x41\"", "\"\\x;\"", "\"\\x41bx;\"", "\"\\x00110000;\"",
            "\"\\xD800;\"", "\"\\A\"", "\"\\X41;\"", "\"\\q\"", "\"unfinished")) reject(input);
    }

    @Test void booleansAndEscapedIdentifiersHaveIndependentValues() {
        datum("#t", "#t"); datum("#T", "#t"); datum("#f", "#f"); datum("#F", "#f");
        datum("H\\x65;llo", "Hello"); datum("\\x3BB;", "\u03bb");
        for (String input : List.of("#true", "#false", "#t0", "#Fz", "{", "}", "|x|", "#1=(a)")) reject(input);
        for (boolean custom : List.of(false, true)) {
            try (Engine engine = new Engine()) {
                assertSame(Value.FALSE, engine.evaluate("official-case.ss", IMPORT
                    + "(let ((p " + port("Foo FOO", custom) + ")) (eq? (get-datum p) (get-datum p)))").value);
            }
        }
    }

    @Test void datumExamplesDistinguishDataFromEvaluationAndRequireMatchingDelimiters() {
        datum("(4 . 5)", "(4 . 5)"); datum("(+ 2 6)", "(+ 2 6)");
        datum("(a . (b . (c . (d . (e . ())))))", "(a b c d e)");
        datum("[]", "()"); datum("[a b . [c d]]", "(a b c d)");
        datum("#(0 (2 2 2 2) \"Anna\")", "#(0 (2 2 2 2) \"Anna\")");
        datum("#vu8(2 24 123)", "#vu8(2 24 123)"); datum("#vu8()", "#vu8()"); datum("#()", "#()");
        for (String input : List.of("[a)", "(a]", "(. a)", "(a .)", "(a . b c)", "#(a . b)",
            "#vu8(1 . 2)", "#vu8(1.0)", "#vu8(1/2)", "#vu8(256)", "#vu8(-1)", "#vu8(a)")) reject(input);
    }

    @Test void commentsRequireCompleteDatumsAndAbbreviationsRequireAnOperand() {
        datum("#;#;a b 42", "42"); datum("#| ;\" #| nested |# text |#42", "42");
        datum("#!r6rs42", "42"); datum("(#;(+ 2 6) 7)", "(7)");
        for (String input : List.of("#;", "#;#;a", "#;(a .)", "#|", "#|#||#", "'", "`", ",", ",@",
            "#'", "#`", "#,", "#,@", "(')", "(#;)", "#;(bad . tail extra)")) reject(input);
        for (boolean custom : List.of(false, true)) {
            try (Engine engine = new Engine()) {
                for (String input : List.of("", "; eof", "#;42", "#!r6rs", "#|done|#", "#;#;a b")) {
                    assertSame(Value.TRUE, engine.evaluate("official-eof.ss", IMPORT
                        + "(eof-object? (get-datum " + port(input, custom) + "))").value, input);
                }
            }
        }
    }
}
