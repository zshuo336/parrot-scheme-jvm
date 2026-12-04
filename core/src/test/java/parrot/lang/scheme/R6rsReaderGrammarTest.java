package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class R6rsReaderGrammarTest {
    private static final String IMPORT = "(import (rnrs)) ";
    private static String quoted(String text) { return Engine.write(new Value.Str(text, false)); }
    private static String port(String text, boolean custom) {
        String input = "(open-string-input-port " + quoted(text) + ")";
        if (!custom) return input;
        return "(let ((source " + input + ")) (make-custom-textual-input-port \"grammar\" "
            + "(lambda (b s n) (let ((count (get-string-n! source b s n))) "
            + "(if (eof-object? count) 0 count))) #f #f #f))";
    }
    private static Value read(String text, boolean custom) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("grammar-port.ss", IMPORT + "(read " + port(text, custom) + ")").value;
        }
    }
    private static void sameDatum(String text, String expected) {
        assertEquals(expected, new Reader("grammar.ss", text).readNext().orElseThrow().toValue(true).toString(), text);
        for (boolean custom : List.of(false, true)) assertEquals(expected, read(text, custom).toString(), text);
    }
    private static void reject(String text) {
        assertEquals("reader", assertThrows(Source.Error.class,
            () -> new Reader("grammar.ss", text).readAll(), text).code, text);
        for (boolean custom : List.of(false, true)) {
            String program = IMPORT + "(let ((p " + port(text, custom) + ")) "
                + "(guard (c ((lexical-violation? c) (and (i/o-read-error? c) "
                + "(eq? p (i/o-error-port c))))) (read p) #f))";
            try (Engine engine = new Engine()) {
                assertSame(Value.TRUE, engine.evaluate("grammar-error.ss", program).value, text);
            }
        }
    }
    @Test void nonFiniteNumbersUseTheGrammarOfEveryRadix() {
        for (String radix : List.of("#b", "#o", "#d", "#x")) {
            for (String exactness : List.of("", "#i")) {
                for (String number : List.of("+inf.0", "-inf.0", "+nan.0", "-nan.0", "+inf.0i", "1+inf.0i")) {
                    String text = exactness + radix + number;
                    Value expected = new Reader("decimal.ss", exactness + number).readNext().orElseThrow().toValue(true);
                    sameDatum(text, expected.toString());
                    try (Engine engine = new Engine()) {
                        assertEquals(expected.toString(), engine.evaluate("number.ss", IMPORT
                            + "(string->number " + quoted(text) + ")").value.toString(), text);
                        assertEquals(expected.toString(), engine.evaluate("number-radix.ss", IMPORT
                            + "(string->number " + quoted(number) + " "
                            + (radix.equals("#b") ? 2 : radix.equals("#o") ? 8 : radix.equals("#x") ? 16 : 10)
                            + ")").value.toString(), text);
                    }
                }
            }
            sameDatum(radix + "+inf.0@0", "+inf.0");
            reject("#e" + radix + "+inf.0");
            reject(radix + "#e-nan.0");
        }
        sameDatum("#xA+inf.0i", "10.0+inf.0i");
        sameDatum("#X+INF.0+Ai", "+inf.0+10.0i");
    }
    @Test void r6rsCommentRequiresNoDelimiterAfterItsLastCharacter() {
        for (String prefix : List.of("#!r6rs", "#!r6rs#!r6rs", "#|x|##!r6rs")) {
            sameDatum(prefix + "42", "42");
            sameDatum(prefix + "'x", "(quote x)");
            sameDatum(prefix + "X", "X");
            sameDatum(prefix + "#t", "#t");
            sameDatum(prefix + "()", "()");
        }
        sameDatum("(a #!r6rs. b)", "(a . b)");
    }
    @Test void unicodeWhitespaceAndLineCommentsUseAllStandardSeparators() {
        for (int cp : new int[]{9, 10, 11, 12, 13, 0x85, 0xa0, 0x1680, 0x2000, 0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000}) {
            String space = new String(Character.toChars(cp));
            sameDatum("(" + space + "a" + space + "b" + space + ")", "(a b)");
        }
        for (String ending : List.of("\n", "\r", "\r\n", "\u0085", "\r\u0085", "\u2028", "\u2029"))
            sameDatum("; ignored" + ending + "42", "42");
        for (String comment : List.of("#| #| nested |# other |#", "#;#;a b", "#;(a . b)", "#!r6rs"))
            sameDatum("(" + comment + " 42)", "(42)");
    }
    @Test void identifiersPreserveCaseAndAcceptOnlyTheSpecifiedUnicodeCategories() {
        for (String text : List.of("+", "-", "...", "->", "->-", "->0", "lambda", "Foo", "FOO", "a1+-.@", "中😀", "\u0301a", "\ue000", "a\u0661\u0903\u20dd"))
            for (boolean custom : List.of(false, true)) assertEquals(text, ((Value.Sym) read(text, custom)).name, text);
        for (String text : List.of("\\x0;", "\\x31;", "a\\x27;b", "\\x10ffff;", "\\x7b;", "->\\x20;")) {
            Value expected = new Reader("identifier.ss", text).readNext().orElseThrow().toValue(true);
            for (boolean custom : List.of(false, true)) assertEquals(((Value.Sym) expected).name, ((Value.Sym) read(text, custom)).name, text);
        }
        for (String text : List.of(".", "..", "+name", "-name", "@name", "{", "}", "a|b", "\u0661a", "\u0903a", "\u20dda", "\\X41;", "\\x;", "\\xD800;", "\\x110000;")) reject(text);
    }
    @Test void charactersHaveCaseSensitiveNamesAndBoundedScalarEscapes() {
        for (String text : List.of("#\\nul", "#\\alarm", "#\\backspace", "#\\tab", "#\\linefeed", "#\\newline", "#\\vtab", "#\\page", "#\\return", "#\\esc", "#\\space", "#\\delete", "#\\x00000001", "#\\x10FFFF", "#\\😀")) {
            Value expected = new Reader("character.ss", text).readNext().orElseThrow().toValue(true);
            for (boolean custom : List.of(false, true)) assertEquals(((Value.Chr) expected).scalar, ((Value.Chr) read(text, custom)).scalar, text);
        }
        for (String text : List.of("#\\Alarm", "#\\alert", "#\\XFF", "#\\xD800", "#\\xDFFF", "#\\x110000", "#\\x1z", "#\\(x", "#\\😀x")) reject(text);
    }
    @Test void hexEscapesDistinguishIrrecoverableInputFromExtendiblePrefixes() {
        for (String prefix : List.of("\"\\x", "\\x", "name\\x")) {
            for (String suffix : List.of("G", "４", "F\n", "110000", ";", "D800;")) {
                String text = prefix + suffix;
                Source.Error failure = assertThrows(Source.Error.class, () -> new Reader("hex.ss", text).readAll());
                assertEquals("reader", failure.code, text);
                assertFalse(failure.incomplete, text);
            }
            for (String suffix : List.of("", "0", "D800", "10ffff")) {
                String text = prefix + suffix;
                assertTrue(assertThrows(Source.Error.class, () -> new Reader("hex.ss", text).readAll()).incomplete, text);
            }
        }
        for (boolean custom : List.of(false, true)) {
            String scalar = Character.toString(0xd8000);
            assertEquals(scalar, ((Value.Str) read("\"\\x000D8000;\"", custom)).text());
            assertEquals(scalar, ((Value.Sym) read("\\x000D8000;", custom)).name);
            assertEquals(0xd8000, ((Value.Chr) read("#\\x000D8000", custom)).scalar);
        }
    }
    @Test void malformedStringEscapesLeaveTheFollowingCharacterAvailable() {
        for (String prefix : List.of("\"😀\\q", "\"x\\  q", "\"x\\\u00a0q", "\"x\\\t\u2029")) {
            String text = quoted(prefix + "!other\"Z");
            String program = "(import (rnrs) (rnrs mutable-strings)) "
                + "(define source (open-string-input-port " + text + ")) "
                + "(define p (make-custom-textual-input-port \"one\" (lambda (s i n) "
                + "(let ((c (get-char source))) (if (eof-object? c) 0 "
                + "(begin (string-set! s i c) 1)))) #f #f #f)) "
                + "(define (recover p) (guard (c ((and (lexical-violation? c) (i/o-read-error? c) "
                + "(eq? p (i/o-error-port c))) (char->integer (get-char p)))) (get-datum p))) "
                + "(list (recover (open-string-input-port " + text + ")) (recover p))";
            try (Engine engine = new Engine()) {
                assertEquals("(33 33)", Engine.write(engine.evaluate("escape-recovery.ss", program).value), prefix);
            }
        }
    }

    @Test void malformedInlineScalarsDoNotRequestAnotherCharacterFromThePort() {
        for (String prefix : List.of("\"\\x", "\\x")) {
            for (String suffix : List.of("４", "G", "110000", ";", "D800;")) {
                String text = prefix + suffix;
                String program = "(import (rnrs) (rnrs mutable-strings)) (define source (open-string-input-port " + quoted(text) + ")) "
                    + "(define p (make-custom-textual-input-port \"one-char\" (lambda (buf start count) "
                    + "(let ((ch (get-char source))) (when (eof-object? ch) (error 'port \"unexpected read\")) "
                    + "(string-set! buf start ch) 1)) #f #f #f)) "
                    + "(guard (c ((lexical-violation? c) (and (i/o-read-error? c) (eq? p (i/o-error-port c))))) (read p) #f)";
                try (Engine engine = new Engine()) {
                    assertSame(Value.TRUE, engine.evaluate("hex-callback.ss", program).value, text);
                }
            }
        }
    }
    @Test void stringsNormalizePhysicalLineEndingsButPreserveExplicitEscapes() {
        for (String ending : List.of("\n", "\r", "\r\n", "\u0085", "\r\u0085", "\u2028")) {
            for (boolean custom : List.of(false, true)) {
                assertEquals("a\nb", ((Value.Str) read("\"a" + ending + "b\"", custom)).text());
                assertEquals("ab", ((Value.Str) read("\"a\\ \t" + ending + "\u2000 b\"", custom)).text());
            }
        }
        for (boolean custom : List.of(false, true)) {
            assertEquals("\u0007\b\t\n\u000b\f\r\"\\A😀", ((Value.Str) read("\"\\a\\b\\t\\n\\v\\f\\r\\\"\\\\\\x41;\\x1f600;\"", custom)).text());
            assertEquals("a\u2029b", ((Value.Str) read("\"a\u2029b\"", custom)).text());
        }
        for (String text : List.of("\"\\X41;\"", "\"\\q\"", "\"\\x;\"", "\"\\xD800;\"", "\"\\x110000;\"", "\"a\\ b\"", "\"a\\\u2029b\"")) reject(text);
    }
    @Test void compoundGrammarAndAllEightAbbreviationsProduceTheExpectedData() {
        String[] prefixes = {"'", "`", ",", ",@", "#'", "#`", "#,", "#,@"};
        String[] names = {"quote", "quasiquote", "unquote", "unquote-splicing", "syntax", "quasisyntax", "unsyntax", "unsyntax-splicing"};
        for (int i = 0; i < prefixes.length; i++) sameDatum(prefixes[i] + "[a . b]", "(" + names[i] + " (a . b))");
        sameDatum("[a [b . c] #(d #vu8(#xFF #e1.0 2/1))]", "(a (b . c) #(d #vu8(255 1 2)))");
        for (String text : List.of("[)", "(]", "[a . b c]", "[. a]", "#(a . b)", "#vu8(1 . 2)", "#vu8(256)", "#vu8(-1)", "#vu8(1.0)", "#vu8(#i1)", "#VU8(1)", "#u8(1)", "#true", "#false", "#1=(a)", "|symbol|")) reject(text);
    }
    @Test void vectorSyntaxRejectsAnExplicitDotEvenWhenTheTailIsAProperList() {
        for (String text : List.of("#(a . (b))", "#(a . ())", "#(a . [b])",
                "#vu8(1 . (2))", "#vu8(1 . ())", "#vu8(1 . [2])")) reject(text);
        sameDatum("#((a . b) (x . [y]) .5 ...)", "#((a . b) (x y) 0.5 ...)");
        sameDatum("#vu8(#x1 #e2.0)", "#vu8(1 2)");
    }
    @Test void numericProductionsCoverExactnessRadixExponentAndComplexForms() {
        String[][] cases = {{"#e#b101/10", "5/2"}, {"#O#I17", "15.0"}, {"#D+1", "1"}, {"#x-f/10", "-15/16"},
            {".5", "0.5"}, {"1.", "1.0"}, {"1e+2", "100.0"}, {"1S-2", "0.01"}, {"#e1.25L1", "25/2"},
            {"1.5|53", "1.5"}, {"#x1e+fi", "30+15i"}, {"#x+fi", "0+15i"}, {"-i", "0-1i"}, {"1e+2-3i", "100.0-3.0i"}};
        for (String[] entry : cases) sameDatum(entry[0], entry[1]);
        for (String text : List.of("#b2", "#o8", "#xg", "#x1.0", "#b1e2", "#e#e1", "#x#d1", "1/0", "1/-2", "1/+2", "1/2/3", "1e", "1|", "1|x", "1.0|53|53", "1@2@3", "1+-2i", "2i", "#e+inf.0", "#e+nan.0")) reject(text);
    }
}
