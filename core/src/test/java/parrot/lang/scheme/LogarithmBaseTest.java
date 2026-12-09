package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LogarithmBaseTest {
    private Value evaluate(String source) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("logarithm-base.ss", "(import (rnrs)) " + source).value;
        }
    }
    private void closeTo(double real, double imaginary, Value actual) {
        assertEquals(real, Primitives.real(ComplexNumbers.realPart(actual)), Math.ulp(real) * 8);
        assertEquals(imaginary, Primitives.real(ComplexNumbers.imaginaryPart(actual)), Math.ulp(imaginary) * 8);
    }
    private void positiveNumerator(double numeratorLog, double baseLog, Value actual) {
        double denominator = baseLog * baseLog + Math.PI * Math.PI;
        closeTo(numeratorLog * baseLog / denominator, -numeratorLog * Math.PI / denominator, actual);
    }
    @Test void negativeExactBasesKeepTheirSignAcrossTheDoubleRange() {
        for (int power : new int[]{-500, -400, -324, -323, -2, 0, 2, 400, 500}) {
            for (String numerator : new String[]{"1", "2", "1/2", "1.0", "2.0", "0.5"}) {
                double logarithm = numerator.startsWith("1/2") || numerator.equals("0.5") ? -StrictMath.log(2)
                    : numerator.startsWith("2") ? StrictMath.log(2) : 0;
                positiveNumerator(logarithm, power * StrictMath.log(10),
                    evaluate("(log " + numerator + " (- (expt 10 " + power + ")))"));
            }
        }
    }
    @Test void rationalBasesAndExtremeNumeratorsUseFinitePrincipalLogarithms() {
        double baseLog = StrictMath.log(3.0 / 7.0) - 400 * StrictMath.log(10);
        for (int power : new int[]{-400, 400}) {
            positiveNumerator(power * StrictMath.log(10), baseLog,
                evaluate("(log (expt 10 " + power + ") (/ -3 (* 7 (expt 10 400))))"));
        }
    }
    @Test void negativeNumeratorsContinueToUseBothPrincipalArguments() {
        double baseLog = -400 * StrictMath.log(10);
        double denominator = baseLog * baseLog + Math.PI * Math.PI;
        for (int power : new int[]{-400, 0, 400}) {
            double numeratorLog = power * StrictMath.log(10);
            closeTo((numeratorLog * baseLog + Math.PI * Math.PI) / denominator,
                Math.PI * (baseLog - numeratorLog) / denominator,
                evaluate("(log (- (expt 10 " + power + ")) (/ -1 (expt 10 400)))"));
        }
    }
    @Test void explicitComplexBasesRetainTheDirectionOfTheirSignedZero() {
        double real = StrictMath.log(2);
        double denominator = real * real + Math.PI * Math.PI;
        closeTo(real * real / denominator, -real * Math.PI / denominator, evaluate("(log 2 -2.0+0.0i)"));
        closeTo(real * real / denominator, real * Math.PI / denominator, evaluate("(log 2 -2.0-0.0i)"));
    }
    @Test void positiveBasesNanAndArgumentChecksRemainIntact() {
        assertEquals("(#t #t #t #t #t #t)", evaluate("(list (= (log 4 2) 2) (= (log 4.0 2.0) 2) "
            + "(nan? (log 2 +nan.0)) "
            + "(guard (c ((assertion-violation? c) #t)) (log 2 'bad)) "
            + "(guard (c ((assertion-violation? c) #t)) (log 'bad 2)) "
            + "(guard (c ((assertion-violation? c) #t)) (log 2 3 4)))").toString());
    }
    @Test void changeOfBasePreservesExactOffsetsBelowBinary64Range() {
        assertEquals("(0.5 2.0 -0.5 -2.0 1.0 1.0)", evaluate(
            "(let* ((d (/ (expt 10 400))) (x (+ 1 d)) (y (+ 1 (* 2 d))) (z (- 1 (* 2 d)))) "
            + "(list (log x y) (log y x) (log x z) (log z x) (log x x) (log z z)))").toString());
        assertEquals("(#t #t #t #t #t #t)", evaluate(
            "(let ((x (+ 1 (/ (expt 2 1075)))) (y (+ 1 (/ (expt 2 1074)))) "
            + "(z (- 1 (/ (expt 2 1075))))) "
            + "(list (= (log x y) 0.5) (= (log y x) 2.0) "
            + "(eqv? (log 1 z) -0.0) (= (log x 1) +inf.0) "
            + "(= (log z 1) -inf.0) (nan? (log 1 1))))").toString());
    }
    @Test void complexLogarithmsOfNearbyPointsCanBeDividedBeforeRounding() {
        assertEquals("(#t #t #t #t #t #t)", evaluate(
            "(let* ((d (expt 10 -400)) (x (make-rectangular 1 d)) (y (make-rectangular 1 (* 2 d)))"
            + " (z (make-rectangular 1 (- d))) (r (+ 1 d)))"
            + " (list (= (log x x) 1) (= (log x y) 1/2) (= (log y x) 2)"
            + " (= (log x r) +i) (= (log r x) -i) (= (log z x) -1)))").toString());
    }
    @Test void divisionRecoversTheSmallComponentAndTheSideOfTheBranchCut() {
        assertEquals("(#t #t #t #t)", evaluate(
            "(let* ((d (expt 10 -200)) (x (make-rectangular 1 d)) (r (+ 1 d))"
            + " (tiny (expt 10 -400)) (base (+ 1 tiny)))"
            + " (list (< 0.49999999999999 (/ (real-part (log x r)) d) 0.50000000000001)"
            + " (= (imag-part (log (make-rectangular 2 tiny) base)) 0.5)"
            + " (= (imag-part (log -2.0+0.0i base)) +inf.0)"
            + " (= (imag-part (log -2.0-0.0i base)) -inf.0)))").toString());
    }
}
