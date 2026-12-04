package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ZeroExponentiationTest {
    private Value evaluate(String source) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("zero-expt.ss", "(import (rnrs)) " + source).value;
        }
    }
    @Test void exactZeroWithPositiveRealComplexExponentsIsZero() {
        assertEquals("#t", evaluate("(for-all (lambda (z) (let ((n (expt 0 z))) (and (= n 0) (eq? (exact? z) (exact? n))))) "
            + "'(1+i 1-i 1.0+1.0i 1.0-1.0i 5+.0000312i))").toString());
    }
    @Test void constructedZerosAndRealExponentsUseTheSamePath() {
        assertEquals("#t", evaluate("(for-all (lambda (base) (for-all (lambda (z) (= (expt base z) 0)) "
            + "'(1 1/2 1.0 1+i 1-i))) (list 0 0/7 #e0.0 0+0i (make-rectangular 0 0) (exact -0.0)))").toString());
    }
    @Test void positiveExactRealComponentsAreNotRoundedToZero() {
        assertEquals("#t", evaluate("(let ((tiny (expt 10 -400))) "
            + "(for-all (lambda (z) (= (expt 0 z) 0)) "
            + "(list tiny (make-rectangular tiny 1) (make-rectangular tiny -1))))").toString());
    }
    @Test void inexactAndSignedComplexZeroBasesReturnInexactResults() {
        assertEquals("#t", evaluate("(for-all (lambda (base) (for-all (lambda (z) "
            + "(let ((n (expt base z))) (and (= n 0) (inexact? n)))) '(1 1/2 1+i 1-i 1.0+1.0i))) "
            + "'(0.0 -0.0 0.0+0.0i 0.0-0.0i -0.0+0.0i -0.0-0.0i))").toString());
    }
    @Test void zeroExponentsPreserveExactIntegerRequirements() {
        assertEquals("(1 1.0 1.0 1.0)", evaluate("(list (expt 0 0) (expt 0 0.0) (expt 0.0 0) (expt 0.0 0.0))").toString());
        assertEquals("#t", evaluate("(for-all (lambda (base) (for-all (lambda (power) (= (expt base power) 1)) "
            + "'(0 0.0 -0.0 0.0+0.0i 0.0-0.0i))) '(0 0.0 -0.0 0.0+0.0i 0.0-0.0i))").toString());
    }
    @Test void undefinedZeroPowersUseThePermittedImplementationRestrictionCondition() {
        assertEquals("#t", evaluate("(for-all (lambda (base) (for-all (lambda (z) "
            + "(guard (c ((implementation-restriction-violation? c) (not (assertion-violation? c))) (else #f)) "
            + "(expt base z) #f)) '(-1 -1/2 -1.0 -1+i +i -i +nan.0))) '(0 0.0 0.0-0.0i))").toString());
        assertEquals("(#t (before after))", evaluate("(let ((events '())) (let ((answer "
            + "(guard (c ((implementation-restriction-violation? c) #t) (else #f)) "
            + "(dynamic-wind (lambda () (set! events (cons 'before events))) (lambda () (expt 0 +i)) "
            + "(lambda () (set! events (cons 'after events))))))) (list answer (reverse events))))").toString());
    }
    @Test void typeFailuresAndUnhandledRestrictionsKeepTheirSourceAndEngineReuse() {
        try (Engine engine = new Engine()) {
            for (String expression : new String[]{"(expt 0 #f)", "(expt #f 0)", "(expt 0 -1)"}) {
                Source.Error failure = assertThrows(Source.Error.class,
                    () -> engine.evaluate("unhandled-expt.ss", "(import (rnrs))\n" + expression));
                assertEquals(expression.equals("(expt 0 -1)") ? "unsupported" : "assertion", failure.code);
                assertEquals("unhandled-expt.ss", failure.span.name);
                assertEquals(2, failure.span.line);
                assertEquals("42", engine.evaluate("reuse.ss", "(import (rnrs)) (+ 40 2)").value.toString());
            }
        }
    }
    @Test void renamedImportsDynamicEvaluationAndNonzeroPowersRemainUsable() {
        try (Engine engine = new Engine()) {
            assertEquals("#t", engine.evaluate("renamed-expt.ss", "(import (rnrs) "
                + "(rename (only (rnrs base) expt) (expt power))) (= (power 0 1+i) 0)").value.toString());
            assertEquals("#t", engine.evaluate("eval-expt.ss", "(import (rnrs) (rnrs eval)) "
                + "(= (eval '(expt 0 1+i) (environment '(rnrs))) 0)").value.toString());
        }
        assertEquals("(125 1/125 1 0 #t #t)", evaluate("(list (expt 5 3) (expt 5 -3) (expt 5 0) "
            + "(expt 0 5) (= (expt 1+i 2) 0+2i) (< (magnitude (- (expt -1 0.5) +i)) 1e-12))").toString());
    }
}
