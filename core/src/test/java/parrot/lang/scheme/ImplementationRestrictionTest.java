package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImplementationRestrictionTest {
    private static String eval(String body) {
        try (Engine engine = new Engine()) {
            return Engine.write(engine.evaluate("restriction.ss", "(import (rnrs) (rnrs mutable-strings)) " + body).value);
        }
    }
    private static String classified(String form) {
        return eval("(guard (c ((implementation-restriction-violation? c) 'restriction) "
            + "((assertion-violation? c) 'assertion)) " + form + " 'success)");
    }
    @Test void legalUnsupportedConstructorLengthsRaiseImplementationRestriction() {
        for (String length : new String[]{"1048576", "1099511627776", "(expt 2 4096)"})
            for (String constructor : new String[]{"make-vector", "make-string", "make-bytevector"})
                assertEquals("restriction", classified("(" + constructor + " " + length + ")"));
    }
    @Test void largestSupportedConstructorLengthsStillAllocateCorrectly() {
        assertEquals("1048575", eval("(vector-length (make-vector 1048575 42))"));
        assertEquals("1048575", eval("(string-length (make-string 1048575 #\\x1F642))"));
        assertEquals("1048575", eval("(bytevector-length (make-bytevector 1048575 255))"));
    }
    @Test void largeHashtableHintsDoNotRequireLargeCollections() {
        for (String form : new String[]{"(make-eq-hashtable 1048576)", "(make-eqv-hashtable 1099511627776)",
                "(make-hashtable symbol-hash eq? (expt 2 4096))", "(hashtable-clear! (make-eq-hashtable) 1048576)"})
            assertEquals("success", classified(form));
    }
    @Test void formattingUsesTheRequestedWidthWithoutAllocatingThatManyBits() {
        for (String precision : new String[]{"1048575", "1048576", "1099511627776", "(expt 2 4096)"})
            assertEquals("#t", eval("(let* ((p " + precision + ") (s (number->string 1.5 10 p))) "
                + "(and (string=? s (string-append \"1.5|\" (number->string p))) (eqv? 1.5 (string->number s))))"));
    }
    @Test void exactDyadicInputWithHugeWidthSurvivesBothReaderAndStringConversion() {
        assertEquals("(5/4 -5/2 0 #f 5/4)", eval("(list #e1.25|1048576 #e-2.5|2147483648 "
            + "#e0e-2147483648|2147483648 (string->number \"#e1.1|2147483648\") "
            + "(string->number \"#e1.25|340282366920938463463374607431768211457\"))"));
    }
    @Test void invalidLengthCapacityAndPrecisionDomainsRemainAssertions() {
        for (String invalid : new String[]{"-1", "-1099511627776", "1.0", "1/2", "#f", "'()"}) {
            for (String constructor : new String[]{"make-vector", "make-string", "make-bytevector", "make-eq-hashtable", "make-eqv-hashtable"})
                assertEquals("assertion", classified("(" + constructor + " " + invalid + ")"));
            assertEquals("assertion", classified("(number->string 1.0 10 " + invalid + ")"));
        }
        assertEquals("assertion", classified("(number->string 1.0 10 0)"));
    }
    @Test void outOfBoundsIndicesRemainAssertionsEvenWhenTheirIntegersAreHuge() {
        for (String index : new String[]{"1", "1048576", "1099511627776", "(expt 2 4096)"}) {
            for (String form : new String[]{"(vector-ref '#(42) " + index + ")", "(string-ref \"x\" " + index + ")",
                    "(bytevector-u8-ref #vu8(42) " + index + ")", "(list-ref '(42) " + index + ")",
                    "(vector-set! (vector 42) " + index + " 0)", "(string-set! (string #\\x) " + index + " #\\y)",
                    "(bytevector-u8-set! (make-bytevector 1) " + index + " 0)"})
                assertEquals("assertion", classified(form));
        }
    }
    @Test void rejectedCapacityDoesNotClearTheTableAndTheInteractionRemainsUsable() {
        assertEquals("(assertion 1 42)", eval("(define h (make-eq-hashtable)) (hashtable-set! h 'key 42) "
            + "(list (guard (c ((assertion-violation? c) 'assertion)) "
            + "(hashtable-clear! h -1) 'wrong) (hashtable-size h) (hashtable-ref h 'key #f))"));
        try (Engine engine = new Engine(); Engine.Interaction repl = engine.interaction()) {
            repl.evaluate("define.ss", "(define n 40)");
            Source.Error error = assertThrows(Source.Error.class,
                () -> repl.evaluate("rejected.ss", "(make-vector 1048576)"));
            assertEquals("unsupported", error.code);
            assertEquals("42", Engine.write(repl.evaluate("reuse.ss", "(+ n 2)").value));
        }
    }
    @Test void storedObjectsKeepTheirLocationsAndImmutableObjectsRejectMutation() {
        assertEquals("#t", eval("(define-record-type cell (fields (mutable item))) "
            + "(let* ((item (list 42)) (p (cons item '())) (v (vector item)) (r (make-cell item)) "
            + "(h (make-eq-hashtable))) (hashtable-set! h 'key item) "
            + "(and (eqv? item (car p)) (eqv? item (vector-ref v 0)) "
            + "(eqv? item (cell-item r)) (eqv? item (hashtable-ref h 'key #f))))"));
        for (String form : new String[]{"(vector-set! '#(1) 0 42)", "(bytevector-u8-set! #vu8(1) 0 42)",
                "(string-set! (symbol->string 'x) 0 #\\y)"})
            assertEquals("assertion", classified(form));
    }
}
