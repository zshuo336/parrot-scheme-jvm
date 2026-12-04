package parrot.lang.scheme;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExactTranscendentalTest {
    private Value evaluate(String source) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("exact-transcendentals.ss", "(import (rnrs)) " + source).value;
        }
    }
    private void closeTo(double expected, Value result) {
        double actual = Primitives.real(result);
        assertEquals(expected, actual, Math.ulp(expected) * 2);
    }
    @Test void nonsquareRootsUseTheResultRangeInsteadOfTheInputRange() {
        double root = StrictMath.sqrt(2.0);
        closeTo(root * 1e200, evaluate("(sqrt (* 2 (expt 10 400)))"));
        closeTo(root * 1e-200, evaluate("(sqrt (/ 2 (expt 10 400)))"));
    }
    @Test void scaledRationalRootsAgreeWithAnIndependentDecimalOracle() {
        MathContext precision = new MathContext(80);
        for (int exponent : new int[]{-2200, -2149, -2148, -2047, -1075, -1, 0, 1, 1023, 2045, 2046, 2047, 2200}) {
            BigInteger numerator = BigInteger.valueOf(7), denominator = BigInteger.valueOf(3);
            if (exponent < 0) denominator = denominator.shiftLeft(-exponent);
            else numerator = numerator.shiftLeft(exponent);
            double expected = new BigDecimal(numerator).divide(new BigDecimal(denominator), precision).sqrt(precision).doubleValue();
            Value value = evaluate("(sqrt " + numerator + "/" + denominator + ")");
            if (Double.isInfinite(expected)) assertEquals(expected, Primitives.real(value));
            else closeTo(expected, value);
        }
    }
    @Test void negativeExactRootsKeepThePrincipalImaginaryPart() {
        for (String input : new String[]{"(* -2 (expt 10 400))", "(/ -2 (expt 10 400))"}) {
            Value result = evaluate("(sqrt " + input + ")");
            assertInstanceOf(Value.Cpx.class, result);
            assertTrue(ComplexNumbers.zero(ComplexNumbers.realPart(result)));
            assertTrue(Primitives.real(ComplexNumbers.imaginaryPart(result)) > 0);
            double scale = input.startsWith("(*") ? 1e200 : 1e-200;
            closeTo(StrictMath.sqrt(2.0) * scale, ComplexNumbers.imaginaryPart(result));
        }
    }
    @Test void exactPerfectSquaresRemainExactAtEveryScale() {
        assertEquals("#t", evaluate("(let ((big (expt 10 1000))) (and (exact? (sqrt big)) (= (sqrt big) (expt 10 500)) "
            + "(exact? (sqrt (/ 1 big))) (= (sqrt (/ 1 big)) (/ 1 (expt 10 500))) "
            + "(exact? (sqrt (- big))) (= (imag-part (sqrt (- big))) (expt 10 500))))").toString());
    }
    @Test void logarithmsOfHugeAndTinyExactNumbersStayFinite() {
        double expected = 1000 * StrictMath.log(10.0);
        closeTo(expected, evaluate("(log (expt 10 1000))"));
        closeTo(-expected, evaluate("(log (/ 1 (expt 10 1000)))"));
        closeTo(.5, evaluate("(let ((big (expt 10 1000))) (log big (* big big)))"));
    }
    @Test void exactDifferencesNearOneAreNotLostBeforeTakingTheLogarithm() {
        closeTo(1e-100, evaluate("(let ((scale (expt 10 100))) (log (/ (+ scale 1) scale)))"));
        closeTo(-1e-100, evaluate("(let ((scale (expt 10 100))) (log (/ (- scale 1) scale)))"));
        closeTo(StrictMath.log(.5), evaluate("(log 1/2)"));
        closeTo(StrictMath.log(2), evaluate("(log 2)"));
    }
    @Test void complexLogarithmBranchesAndBasesShareTheExactRealRange() {
        Value result = evaluate("(log (- (expt 10 1000)))");
        closeTo(1000 * StrictMath.log(10.0), ComplexNumbers.realPart(result));
        closeTo(Math.PI, ComplexNumbers.imaginaryPart(result));
        assertEquals("#t", evaluate("(let ((big (expt 10 1000))) "
            + "(and (< (abs (- (real-part (log (- big) big)) 1.0)) 1e-14) "
            + "(< (magnitude (- (log (- big) (- big)) 1.0)) 1e-14) "
            + "(< (magnitude (- (log 1+i big) (/ (log 1+i) (* 1000 (log 10.0))))) 1e-14)))").toString());
    }
    @Test void ordinaryInexactSpecialValuesAndArgumentChecksRemainIntact() {
        assertEquals("(#t #t #t #t #t #t)", evaluate("(list (eqv? (sqrt -0.0) -0.0) "
            + "(infinite? (sqrt +inf.0)) (nan? (sqrt +nan.0)) "
            + "(eqv? (log 0.0) -inf.0) (nan? (log +nan.0)) "
            + "(guard (c ((assertion-violation? c) #t)) (log 'bad)))").toString());
    }
}
