package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MinMaxCheckingTest {
    private String eval(String source) {
        return new Engine().evaluate("minmax.ss","(import (rnrs)) " + source).value.toString();
    }
    private void rejects(String expression) {
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t) (else #f)) " + expression + " #f)"),expression);
    }
    @Test void minChecksEveryArgumentEvenAfterNaN() {
        for (String bad : new String[] {"#f","'bad","'()","1+i","1.0+0.0i"}) {
            rejects("(min +nan.0 " + bad + ")");
            rejects("(min 1 +nan.0 2 " + bad + ")");
            rejects("(min " + bad + " +nan.0)");
        }
    }
    @Test void maxChecksEveryArgumentEvenAfterNaN() {
        for (String bad : new String[] {"#f","'bad","'()","1+i","1.0+0.0i"}) {
            rejects("(max +nan.0 " + bad + ")");
            rejects("(max 1 +nan.0 2 " + bad + ")");
            rejects("(max " + bad + " +nan.0)");
        }
    }
    @Test void legalNaNsStillPropagateAtEveryArgumentPosition() {
        assertEquals("#t",eval("(for-all (lambda (f) (and (nan? (f +nan.0)) "
            + "(nan? (f +nan.0 -inf.0)) (nan? (f -inf.0 +nan.0 +inf.0)) "
            + "(nan? (f +inf.0 +nan.0)) (nan? (f +nan.0 +nan.0)))) (list min max))"));
    }
    @Test void ordinarySelectionPreservesExactComparisonAndInexactResults() {
        assertEquals("(1/9 4/3 -inf.0 +inf.0 1.0 2.0)",eval("(list (min 1/9 1/8) "
            + "(max 4/3 5/4) (min -inf.0 1 +inf.0) (max -inf.0 1 +inf.0) "
            + "(min 1 2.0) (max 1 2.0))"));
        assertEquals("#t",eval("(and (= (min 9007199254740993 9007199254740992) 9007199254740992) "
            + "(= (max 9007199254740993 9007199254740992) 9007199254740993))"));
    }
    @Test void signedZeroChoiceAndArityRemainConsistent() {
        assertEquals("#t",eval("(and (eqv? (min -0.0) -0.0) (eqv? (max -0.0) -0.0) "
            + "(= (min -0.0 0.0) 0.0) (= (max 0.0 -0.0) 0.0))"));
        rejects("(min)"); rejects("(max)");
    }
    @Test void caughtErrorsDoNotInterruptArgumentEvaluationOrPoisonLaterCalls() {
        assertEquals("(caught 2 3)",eval("(define n 0) (define (tick x) (set! n (+ n 1)) x) "
            + "(define result (guard (c ((assertion-violation? c) 'caught)) "
            + "(min (tick +nan.0) (tick #f)))) (list result n (max 1 2 3))"));
    }
    @Test void dynamicEvaluationAndFlonumVariantsAlsoKeepFullChecks() {
        assertEquals("#t",new Engine().evaluate("eval.ss","(import (rnrs) (rnrs eval)) "
            + "(guard (c ((assertion-violation? c) #t) (else #f)) "
            + "(eval '(max +nan.0 #f) (environment '(rnrs))) #f)").value.toString());
        rejects("(flmin +nan.0 #f)"); rejects("(flmax 1.0 +nan.0 #f)");
    }
}
