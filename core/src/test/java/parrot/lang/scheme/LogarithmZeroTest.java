package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LogarithmZeroTest {
    private Value evaluate(String source) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("logarithm-zero.ss", "(import (rnrs)) " + source).value;
        }
    }
    private void rejects(String expression) {
        assertEquals("#t", evaluate("(guard (c ((assertion-violation? c) #t) (else #f)) "
            + expression + " #f)").toString(), expression);
    }
    @Test void everyExactZeroRepresentationRaisesAnAssertion() {
        for (String zero : new String[]{"0", "0/7", "#x0", "#e0.0", "0+0i", "#e0.0+0.0i",
                "(make-rectangular 0 0)", "(exact -0.0)"}) rejects("(log " + zero + ")");
    }
    @Test void bothArgumentsAreCheckedBeforeRealOrComplexDispatch() {
        for (String other : new String[]{"2", "-2", "2.0", "-2.0", "1+i", "1.0-1.0i", "0.0", "0"}) {
            rejects("(log 0 " + other + ")");
            rejects("(log " + other + " 0)");
        }
    }
    @Test void inexactZeroAndTinyNonzeroExactInputsKeepTheirDistinctDomains() {
        assertEquals("(#t #t #t #t #t)", evaluate("(let ((tiny (expt 10 -400))) (list "
            + "(eqv? (log 0.0) -inf.0) (eqv? (log -0.0) -inf.0) "
            + "(finite? (log tiny)) (finite? (real-part (log (- tiny)))) (= (log tiny tiny) 1)))").toString());
    }
    @Test void theAssertionIsNoncontinuableAndUnwindsItsDynamicExtent() {
        assertEquals("(#t (before after))", evaluate("(let ((events '())) "
            + "(let ((answer (guard (c ((assertion-violation? c) "
            + "(and (condition? c) (serious-condition? c) (message-condition? c))) (else #f)) "
            + "(dynamic-wind (lambda () (set! events (cons 'before events))) (lambda () (log 0 1+i)) "
            + "(lambda () (set! events (cons 'after events))))))) (list answer (reverse events))))").toString());
        assertEquals("#t", evaluate("(guard (c ((non-continuable-violation? c) #t) (else #f)) "
            + "(with-exception-handler (lambda (c) 'returned) (lambda () (log 0))))").toString());
    }
    @Test void unhandledAssertionsRetainSourceLocationsAndDoNotPoisonTheEngine() {
        try (Engine engine = new Engine()) {
            for (String expression : new String[]{"(log 0)", "(log 0 1+i)", "(log 1+i 0)"}) {
                Source.Error failure = assertThrows(Source.Error.class,
                    () -> engine.evaluate("unhandled-log.ss", "(import (rnrs))\n" + expression));
                assertEquals("assertion", failure.code);
                assertEquals("unhandled-log.ss", failure.span.name);
                assertEquals(2, failure.span.line);
                assertTrue(failure.span.source.isPresent());
                assertEquals("42", engine.evaluate("reuse.ss", "(import (rnrs)) (+ 40 2)").value.toString());
            }
        }
    }
    @Test void renamedImportsAndDynamicEvaluationShareTheDomainCheck() {
        try (Engine engine = new Engine()) {
            assertEquals("#t", engine.evaluate("renamed-log.ss", "(import (rnrs) "
                + "(rename (only (rnrs base) log) (log ln))) "
                + "(guard (c ((assertion-violation? c) #t) (else #f)) (ln 0) #f)").value.toString());
        }
        try (Engine engine = new Engine()) {
            assertEquals("#t", engine.evaluate("eval-log.ss", "(import (rnrs) (rnrs eval)) "
                + "(guard (c ((assertion-violation? c) #t) (else #f)) "
                + "(eval '(log 1+i 0) (environment '(rnrs))) #f)").value.toString());
        }
    }
    @Test void otherNumericProceduresContinueToAcceptExactZero() {
        assertEquals("(0 1.0 0.0 1.0 0.0 0)", evaluate("(list (sqrt 0) (exp 0) (sin 0) (cos 0) (atan 0) (magnitude 0))").toString());
    }
}
