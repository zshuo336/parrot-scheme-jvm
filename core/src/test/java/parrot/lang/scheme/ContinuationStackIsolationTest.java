package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContinuationStackIsolationTest {
    private static String result(String source) {
        try (Engine engine = new Engine()) { return engine.evaluate("continuation-stack.ss", source).value.toString(); }
    }
    @Test void repeatedReentryRetainsEveryPendingOperandAndProgramCounter() {
        assertEquals("(131 132 133)", result("(define saved #f) (define phase 0) (define results '()) "
            + "(let ((value (+ 100 (call/cc (lambda (k) (set! saved k) 1)) 30))) "
            + "(set! results (cons value results))) (set! phase (+ phase 1)) "
            + "(cond ((= phase 1) (saved 2)) ((= phase 2) (saved 3))) (reverse results)"));
    }
    @Test void siblingSnapshotsRetainTheirOwnPartiallyEvaluatedArgumentLists() {
        assertEquals("(103 112 121)", result("(define first #f) (define second #f) "
            + "(define phase 0) (define results '()) "
            + "(let ((value (+ 100 (call/cc (lambda (k) (set! first k) 1)) "
            + "(call/cc (lambda (k) (unless second (set! second k)) 2))))) "
            + "(set! results (cons value results))) (set! phase (+ phase 1)) "
            + "(cond ((= phase 1) (first 10)) ((= phase 2) (second 20))) (reverse results)"));
    }
    @Test void operandIsolationPreservesIdentityAndMutationOfSchemeValues() {
        assertEquals("((1 2 3) #t)", result("(define saved #f) (define box (vector 0)) "
            + "(define phase 0) (define results '()) (define same #t) "
            + "(let ((pair (cons box (call/cc (lambda (k) (set! saved k) 'initial))))) "
            + "(set! same (and same (eq? (car pair) box))) "
            + "(vector-set! box 0 (+ 1 (vector-ref box 0))) "
            + "(set! results (cons (vector-ref (car pair) 0) results))) "
            + "(set! phase (+ phase 1)) (when (< phase 3) (saved 'again)) "
            + "(list (reverse results) same)"));
    }
    @Test void unusedLaterCapturesCannotOverwriteAnOlderSavedStack() {
        assertEquals("((501 700) 1000)", result("(define saved #f) (define phase 0) "
            + "(define captures 0) (define results '()) "
            + "(let ((value (+ 500 (call/cc (lambda (k) (set! saved k) 1))))) "
            + "(do ((i 0 (+ i 1))) ((= i 500)) "
            + "(call/cc (lambda (ignored) (set! captures (+ captures 1))))) "
            + "(set! results (cons value results))) "
            + "(set! phase (+ phase 1)) (when (= phase 1) (saved 200)) "
            + "(list (reverse results) captures)"));
    }
    @Test void multiValueReceiversStayIndependentAcrossReentry() {
        assertEquals("((1 2) (3 4) (5 6))", result("(define saved #f) (define phase 0) (define results '()) "
            + "(call-with-values (lambda () (call/cc (lambda (k) (set! saved k) (values 1 2)))) "
            + "(lambda (a b) (set! results (cons (list a b) results)))) "
            + "(set! phase (+ phase 1)) (cond ((= phase 1) (saved 3 4)) ((= phase 2) (saved 5 6))) "
            + "(reverse results)"));
    }
    @Test void guardNormalPathCapturesCannotCorruptASavedCaller() {
        assertEquals("(11 12 13)", result("(define saved #f) (define phase 0) (define results '()) "
            + "(let ((value (+ 10 (call/cc (lambda (k) (set! saved k) 1))))) "
            + "(do ((i 0 (+ i 1))) ((= i 100)) (guard (e (else 'caught)) (+ i 1))) "
            + "(set! results (cons value results))) (set! phase (+ phase 1)) "
            + "(cond ((= phase 1) (saved 2)) ((= phase 2) (saved 3))) (reverse results)"));
    }
}
