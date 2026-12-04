package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LanguageFoundationTest {
    private Engine.Result run(String source) { return new Engine().evaluate("r6rs.scm", source); }
    private String printed(String source) { return Engine.write(run(source).value); }
    private void error(String code, String source) {
        assertEquals(code, assertThrows(Source.Error.class, () -> run(source)).code);
    }
    @Test void embeddingUsesTypedValuesAndRejectsForeignObjects() {
        assertInstanceOf(Value.Int.class, run("42").value);
        assertEquals(BigInteger.valueOf(42), run("42").value.toJava());
        assertNotSame(Value.NIL, Value.FALSE);
        assertNotSame(Value.NIL, Value.UNSPECIFIED);
        assertThrows(IllegalArgumentException.class, () -> Value.fromJava(null));
        assertThrows(IllegalArgumentException.class, () -> Value.fromJava(new Object()));
        assertThrows(IllegalArgumentException.class, () -> new Value.Str("\uD800", true));
        assertThrows(IllegalArgumentException.class, () -> new Value.Sym("\uD800"));
    }
    @Test void dottedDatumsAndR6rsBytevectorsRoundTrip() {
        assertEquals("(a b . c)", printed("'(a b . c)"));
        assertEquals("#(a (b . c))", printed("'#(a (b . c))"));
        assertEquals("#vu8(0 255 16)", printed("#vu8(0 #xFF 16)"));
        assertEquals("(1 2)", printed("'[1 2]"));
        error("reader", "[1 2)"); error("reader", "#vu8(256)");
        error("compile", "(1 . 2)");
    }
    @Test void unicodeEscapesCharactersAndAllLineEndings() {
        assertEquals("\"A😀\"", printed("\"\\x41;\\x1f600;\""));
        assertEquals("#\\x1f600", printed("#\\x1f600"));
        assertEquals("#\\x28", printed("#\\("));
        assertEquals("\"a\\nb\\nc\\nd\"", printed("\"a\rb\r\nc\u0085d\""));
        assertEquals("\"ab\"", printed("\"a\\  \r\n  b\""));
        assertEquals("hello", printed("'h\\x65;llo"));
        assertEquals("λname", printed("'\\x3bb;name"));
        for (String source : List.of("#\\xD800", "#\\Alarm", "\"\\x110000;\"", "#\\(x"))
            error("reader", source);
    }
    @Test void datumCommentsAreBoundedAndDoNotConsumeFollowingForms() {
        assertEquals("42", printed("#!r6rs #;(a . b) #; #; 0 1 42"));
        error("restriction", "#;".repeat(150) + "0 ".repeat(160));
        error("restriction", "#|".repeat(150) + "|#".repeat(150));
    }
    @Test void strictIdentifiersRejectOtherDialectSyntax() {
        for(String source : List.of("|a b|", "#u8(1)", ".", "1abc", "@foo", "#true", "#0=(1)"))
            error("reader", source);
        assertEquals("->result", printed("'->result"));
        assertEquals("#t", printed("#T"));
    }
    @Test void printedNonLexicalSymbolNamesRoundTripThroughInlineEscapes() {
        for (String name : List.of("123", "a b", ".", "#t", "a|b", "1+i", "a\u0000b")) {
            String source = "'" + Engine.write(new Value.Sym(name));
            assertEquals(name, ((Value.Sym) run(source).value).name);
        }
        assertEquals("+inf.0", printed("+INF.0"));
        assertEquals("+nan.0", printed("+NAN.0"));
    }
    @Test void fixedRestAndDottedProcedureDefinitions() {
        assertEquals("(1 2 3)", printed("((lambda args args) 1 2 3)"));
        assertEquals("(2 3)", printed("((lambda (x . rest) rest) 1 2 3)"));
        assertEquals("()", printed("(define (f x . rest) rest) (f 1)"));
        error("arity", "((lambda (a b . c) a) 1)");
        error("compile", "(lambda (x . x) x)");
    }
    @Test void applyIsATailTransferAndChecksProperLists() {
        assertEquals("10", printed("(apply + 1 2 '(3 4))"));
        assertEquals("42", printed("(apply (lambda (x . rest) (+ x (car rest))) '(40 2))"));
        Engine.Result result=run("(define (f n) (if (= n 0) 0 (apply f (list (- n 1))))) (f 10000)");
        assertEquals("0", Engine.write(result.value)); assertEquals(1, result.maxFrames);
        error("type", "(apply + '(1 . 2))");
    }
    @Test void multipleValuesAreNotSilentlyCoercedToLists() {
        assertEquals(0, run("(values)").values.size());
        assertEquals(2, run("(values 1 2)").values.size());
        assertEquals("3", printed("(call-with-values (lambda () (values 1 2)) +)"));
        assertEquals("(1 2)", printed("(call-with-values (lambda () (values 1 2)) (lambda args args))"));
        assertEquals("7", printed("(begin (values 1 2 3) 7)"));
        error("values", "(+ (values 1 2) 3)");
        error("values", "(if (values) 1 2)");
        error("arity", "(call-with-values (lambda () (values 1 2)) (lambda (x) x))");
    }
    @Test void continuationsEscapeAndRestorePendingOperandStacks() {
        assertEquals("99", printed("(call/cc (lambda (escape) (+ 1 (escape 99))))"));
        assertEquals("6", printed("(+ 1 (+ 2 (call/cc (lambda (k) (k 3)))))"));
        assertEquals("(4 5)", printed("(call-with-values (lambda () (call/cc (lambda (k) (k 4 5)))) list)"));
    }
    @Test void continuationsAreMultiShotAndPreserveSharedCells() {
        assertEquals("(13 3)", printed("(define saved #f) (define n 0) "
            + "(define result (+ 10 (call/cc (lambda (k) (set! saved k) 1)))) "
            + "(set! n (+ n 1)) (if (< n 3) (saved (+ n 1)) (list result n))"));
    }
    @Test void pairsHaveIdentityAndMutableAliasing() {
        assertEquals("(#t #f 9)", printed("(define tail (list 2 3)) (define p (cons 1 tail)) "
            + "(set-car! tail 9) (list (eq? (cdr p) tail) (eq? (list 1) (list 1)) (car (cdr p)))"));
        assertEquals("#t", printed("(equal? '(1 (2 . 3)) (list 1 (cons 2 3)))"));
        error("assertion", "(set-car! '(1 2) 3)");
    }
    @Test void cyclicEqualityTerminatesAndWritersRejectUnrepresentableCycles() {
        assertEquals("(#t #f)", printed("(define a (cons 1 '())) (define b (cons 1 '())) "
            + "(set-cdr! a a) (set-cdr! b b) (list (equal? a b) (list? a))"));
        Value cycle=run("(define a (cons 1 '())) (set-cdr! a a) a").value;
        assertThrows(IllegalArgumentException.class, () -> Engine.write(cycle));
        error("type", "(define a (cons 1 '())) (set-cdr! a a) (length a)");
    }
    @Test void unicodeStringIndexesAreScalarsAndLiteralsAreImmutable() {
        assertEquals("(3 #\\x1f600 \"a中b\")", printed("(define s (string-copy \"a😀b\")) "
            + "(define before (string-ref s 1)) (string-set! s 1 #\\中) (list (string-length s) before s)"));
        error("assertion", "(string-set! \"abc\" 0 #\\x)");
        assertEquals("\"😀b\"", printed("(substring \"a😀b\" 1 3)"));
        assertEquals("#t", printed("(string<? \"\\xE000;\" \"😀\")"));
    }
    @Test void vectorAndBytevectorMutationsAreTypedAndBounded() {
        assertEquals("#(9 2)", printed("(define v (vector 1 2)) (vector-set! v 0 9) v"));
        assertEquals("#vu8(0 255)", printed("(define b (make-bytevector 2 0)) (bytevector-u8-set! b 1 255) b"));
        error("assertion", "(vector-set! '#(1) 0 2)");
        error("assertion", "(bytevector-u8-set! #vu8(1) 0 2)");
        error("range", "(vector-ref (vector 1) 9)");
    }
    @Test void rationalArithmeticNormalizesAndExactnessIsPreserved() {
        assertEquals("1/2", printed("(+ 1/3 1/6)"));
        assertEquals("2", printed("(/ 4 2)"));
        assertEquals("-1/2", printed("(/ 1 -2)"));
        assertEquals("5/4", printed("#e1.25"));
        assertEquals("10", printed("#e#xA"));
        assertEquals("10", printed("#x#eA"));
        assertEquals("(#t #f #t)", printed("(list (exact? 1/2) (exact? #i1) (= 0.0 -0.0))"));
        assertEquals("1.5", printed("(+ 1/2 1.0)"));
        error("numeric", "(/ 1 0)");
        error("restriction", "#e1e9999999");
    }
}
