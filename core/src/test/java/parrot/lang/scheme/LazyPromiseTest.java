package parrot.lang.scheme;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LazyPromiseTest {
    private static final String IMPORT = "(import (rnrs) (rnrs r5rs)) ";
    private String eval(String source) { return new Engine().evaluate("lazy.ss",IMPORT+source).value.toString(); }
    @Test void delayDefersEvaluationAndMemoizesTheValueAndObjectIdentity() {
        assertEquals("(0 (1) (1) 1 #t)",eval("(define count 0) "
            + "(define p (delay (begin (set! count (+ count 1)) (list count)))) "
            + "(list count (force p) (force p) count (eq? (force p) (force p)))"));
        assertEquals("#<promise>",eval("(delay (raise 'unforced))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (force (lambda () 1)))"));
    }
    @Test void recursiveForcingUsesTheFirstCompletedValue() {
        assertEquals("(6 6 6)",eval("(define count 0) (define x 5) "
            + "(define p (delay (begin (set! count (+ count 1)) "
            + "(if (> count x) count (force p))))) (list (force p) (force p) count)"));
        assertEquals("(5 5 3)",eval("(define count 0) (define p "
            + "(delay (begin (set! count (+ count 1)) (if (= count 3) 5 (+ (force p) 1))))) "
            + "(list (force p) (force p) count)"));
    }
    @Test void failuresDoNotCacheAValueAndCanBeRetried() {
        assertEquals("(failed 2 2)",eval("(define count 0) "
            + "(define p (delay (begin (set! count (+ count 1)) (if (= count 1) (raise 'first) count)))) "
            + "(list (guard (c (else 'failed)) (force p)) (force p) count)"));
    }
    @Test void reenteringTheThunkContinuationCannotOverwriteTheMemoizedValue() {
        assertEquals("(7 7)",eval("(define saved #f) (define phase 0) "
            + "(define p (delay (call/cc (lambda (k) (set! saved k) 7)))) "
            + "(let ((value (force p))) (if (= phase 0) (begin (set! phase 1) (saved 99)) (list value (force p))))"));
    }
    @Test void lazyStreamsRunThroughTheExplicitVmAndRespectBudgets() {
        assertEquals("1000",eval("(define (stream n) (cons n (delay (stream (+ n 1))))) "
            + "(let loop ((s (stream 0)) (n 1000)) (if (= n 0) (car s) (loop (force (cdr s)) (- n 1))))"));
        Source.Error failure = assertThrows(Source.Error.class,() -> new Engine().evaluate("budget.ss",IMPORT
            + "(define p (delay (force p))) (force p)",50000,new AtomicBoolean()));
        assertEquals("resource",failure.code);
    }
    @Test void compatibilityArithmeticUsesTruncationAndDivisorSignedModulo() {
        assertEquals("(-3 -1 2 -2 -1 2.0 1.0 1/2)",eval("(list (quotient -13 4) (remainder -13 4) (modulo -13 5) "
            + "(modulo 13 -5) (modulo -13 -4) (modulo -13.0 5) (exact->inexact 1) (inexact->exact 0.5))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (quotient 1 0))"));
    }
    @Test void standardCompositeDoesNotExportLazyCompatibilityBindings() {
        assertEquals("compile",assertThrows(Source.Error.class,() -> new Engine().evaluate("strict.ss","(import (rnrs)) (force 1)")).code);
        assertEquals("3",new Engine().evaluate("renamed.ss","(import (rnrs base) (prefix (rnrs r5rs) r:)) "
            + "(r:force (r:delay (+ 1 2)))").value.toString());
    }
}
