package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExactComplexRangeTest {
    private Value evaluate(String source) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("exact-complex-range.ss", "(import (rnrs)) " + source).value;
        }
    }
    private void closeTo(double expected, Value result) {
        double actual = Primitives.real(result);
        if (Double.isInfinite(expected)) assertEquals(expected, actual);
        else assertEquals(expected, actual, Math.ulp(expected) * 3);
    }
    @Test void hugeAndTinyComplexRootsKeepBothFiniteComponents() {
        double real = StrictMath.sqrt((StrictMath.sqrt(2) + 1) / 2);
        double imaginary = 1 / (2 * real);
        for (int power : new int[]{-400, 400}) {
            Value result = evaluate("(let ((scale (expt 10 " + power + "))) (sqrt (make-rectangular scale scale)))");
            double scale = power < 0 ? 1e-200 : 1e200;
            closeTo(real * scale, ComplexNumbers.realPart(result));
            closeTo(imaginary * scale, ComplexNumbers.imaginaryPart(result));
        }
    }
    @Test void exactOffsetsFromInverseCircularBranchPointsSurviveRounding() {
        for (int power : new int[]{-80, -1200, -2149}) {
            String delta = "(expt 2 " + power + ")";
            double expected = (power & 1) == 0 ? Math.scalb(Math.sqrt(2), power / 2)
                                              : Math.scalb(1.0, (power + 1) / 2);
            // Equality at the subnormal limit must distinguish the minimum value from zero.
            for (String expression : new String[]{"(acos (- 1 " + delta + "))",
                    "(imag-part (acos (+ 1 " + delta + ")))", "(- (imag-part (asin (+ 1 " + delta + "))))",
                    "(imag-part (asin (- -1 " + delta + ")))", "(- (imag-part (acos (- -1 " + delta + "))))"}) {
                double actual = Primitives.real(evaluate(expression));
                assertEquals(expected, actual, expected == Double.MIN_VALUE ? 0.0 : Math.ulp(expected) * 2, expression);
            }
        }
    }
    @Test void realInverseCircularCutsAndExplicitImaginaryZeroKeepTheirOwnSides() {
        assertEquals("#t", evaluate("(and (for-all (lambda (x) (and (< (imag-part (asin x)) 0) "
            + "(> (imag-part (acos x)) 0) (> (imag-part (asin (- x))) 0) (< (imag-part (acos (- x))) 0))) "
            + "'(2 2.0 1.5 +inf.0)) (> (imag-part (asin 2.0+0.0i)) 0) (< (imag-part (asin 2.0-0.0i)) 0) "
            + "(< (imag-part (acos 2.0+0.0i)) 0) (> (imag-part (acos 2.0-0.0i)) 0) "
            + "(eqv? (asin -0.0) -0.0) (nan? (acos +nan.0)))").toString());
        closeTo(400 * Math.log(10) + Math.log(2), evaluate("(imag-part (acos (expt 10 400)))"));
        closeTo(Math.log(2 + Math.sqrt(3)), evaluate("(imag-part (acos 2))"));
    }
    @Test void rootsAcrossBinaryBoundariesPreserveQuadrantsAndOutputRange() {
        for (int power : new int[]{-2200, -2148, -2046, -1024, -2, 0, 2, 1024, 2044, 2046, 2200}) {
            for (int sign : new int[]{-1, 1}) {
                Value result = evaluate("(let ((scale (expt 2 " + power + "))) "
                    + "(sqrt (make-rectangular (* 3 scale) (* " + (sign * 4) + " scale))))");
                closeTo(Math.scalb(2.0, power / 2), ComplexNumbers.realPart(result));
                closeTo(sign * Math.scalb(1.0, power / 2), ComplexNumbers.imaginaryPart(result));
            }
        }
    }
    @Test void smallerRootComponentIsRecoveredFromOriginalExactInput() {
        for (int realSign : new int[]{-1, 1}) {
            for (int imaginarySign : new int[]{-1, 1}) {
                Value result = evaluate("(sqrt (make-rectangular (* " + realSign + " (expt 10 400)) " + imaginarySign + "))");
                closeTo(realSign > 0 ? 1e200 : 5e-201, ComplexNumbers.realPart(result));
                closeTo(imaginarySign * (realSign > 0 ? 5e-201 : 1e200), ComplexNumbers.imaginaryPart(result));
            }
        }
    }
    @Test void oneRootComponentMayOverflowWithoutDestroyingTheOther() {
        Value result = evaluate("(sqrt (make-rectangular (expt 10 1000) (expt 10 400)))");
        closeTo(Double.POSITIVE_INFINITY, ComplexNumbers.realPart(result));
        closeTo(5e-101, ComplexNumbers.imaginaryPart(result));
        result = evaluate("(sqrt (make-rectangular (- (expt 10 1000)) (- (expt 10 400))))");
        closeTo(5e-101, ComplexNumbers.realPart(result));
        closeTo(Double.NEGATIVE_INFINITY, ComplexNumbers.imaginaryPart(result));
    }
    @Test void logarithmsUseTheExactNormAndPrincipalArgument() {
        for (int power : new int[]{-400, 400}) {
            Value result = evaluate("(let ((scale (expt 10 " + power + "))) (log (make-rectangular scale (- scale))))");
            closeTo(power * StrictMath.log(10) + StrictMath.log(2) / 2, ComplexNumbers.realPart(result));
            closeTo(-Math.PI / 4, ComplexNumbers.imaginaryPart(result));
        }
        closeTo(0.0, ComplexNumbers.realPart(evaluate("(log 3/5+4/5i)")));
        Value result = evaluate("(let ((scale (expt 10 100))) (log (make-rectangular (/ (+ scale 1) scale) (/ 1 scale))))");
        closeTo(1e-100, ComplexNumbers.realPart(result));
        closeTo(1e-100, ComplexNumbers.imaginaryPart(result));
    }
    @Test void exactAngleAndTwoArgumentAtanRetainAllQuadrants() {
        for (int power : new int[]{-400, 400}) {
            for (int x : new int[]{-2, 2}) for (int y : new int[]{-1, 1}) {
                String body = "(let ((scale (expt 10 " + power + "))) ";
                closeTo(StrictMath.atan2(y, x), evaluate(body + "(angle (make-rectangular (* " + x + " scale) (* " + y + " scale))))"));
                closeTo(StrictMath.atan2(y, x), evaluate(body + "(atan (* " + y + " scale) (* " + x + " scale)))"));
            }
        }
    }
    @Test void exactComplexAtanKeepsTheDistanceToBothPoles() {
        for (int y : new int[]{-1, 1}) for (int side : new int[]{-1, 1}) {
            Value result = evaluate("(atan (make-rectangular (/ " + side + " (expt 2 1200)) " + y + "))");
            closeTo(side * Math.PI / 4, ComplexNumbers.realPart(result));
            closeTo(y * 600.5 * StrictMath.log(2), ComplexNumbers.imaginaryPart(result));
        }
        for (int side : new int[]{-1, 1}) {
            Value result = evaluate("(let ((u (/ 1 (expt 2 1200)))) "
                + "(atan (make-rectangular u (+ 1 (* " + side + " u)))))");
            closeTo((side < 0 ? 1 : 3) * Math.PI / 8, ComplexNumbers.realPart(result));
            closeTo(600.25 * StrictMath.log(2), ComplexNumbers.imaginaryPart(result));
        }
    }
    @Test void exactImaginaryAxisAtanAgreesWithThePrincipalLogFormula() {
        for (int sign : new int[]{-1, 1}) {
            Value result = evaluate("(atan (make-rectangular 0 " + (2 * sign) + "))");
            closeTo(sign * Math.PI / 2, ComplexNumbers.realPart(result));
            closeTo(sign * StrictMath.log(3) / 2, ComplexNumbers.imaginaryPart(result));
        }
    }
    @Test void mixedExactAndFiniteInexactAtanArgumentsKeepRelativeScale() {
        closeTo(1e-92, evaluate("(atan 1e308 (expt 10 400))"));
        closeTo(1e-92, evaluate("(atan (/ 1 (expt 10 400)) 1e-308)"));
        closeTo(Math.PI / 2, evaluate("(atan (expt 10 400) 1e308)"));
    }
    @Test void trueInfinitiesDoNotTurnFiniteExactArgumentsIntoInfinities() {
        closeTo(Math.PI / 2, evaluate("(atan +inf.0 (expt 10 400))"));
        closeTo(0.0, evaluate("(atan (expt 10 400) +inf.0)"));
        closeTo(Math.PI, evaluate("(atan (expt 10 400) -inf.0)"));
        closeTo(-Math.PI / 2, evaluate("(atan -inf.0 (- (expt 10 400)))"));
    }
    @Test void inexactBranchCutsAndSignedZeroKeepTheirOriginalDirection() {
        assertEquals("(#t #t #t #t #t #t #t)", evaluate("(list "
            + "(eqv? (imag-part (sqrt -4.0-0.0i)) -2.0) (eqv? (imag-part (sqrt -4.0+0.0i)) 2.0) "
            + "(< (imag-part (log -1.0-0.0i)) -3.14) (> (imag-part (log -1.0+0.0i)) 3.14) "
            + "(eqv? (atan -0.0 (expt 10 400)) -0.0) "
            + "(< (atan -0.0 (- (expt 10 400))) -3.14) "
            + "(nan? (atan +nan.0 (expt 10 400))))").toString());
    }
    @Test void intermediateNormMayExceedThePublicExactResultLimit() {
        assertEquals("#t", evaluate("(let ((scale (bitwise-arithmetic-shift 1 40000))) "
            + "(= (magnitude (make-rectangular (* 3 scale) (* 4 scale))) (* 5 scale)))").toString());
        closeTo(60000 * StrictMath.log(2) + StrictMath.log(2) / 2,
            ComplexNumbers.realPart(evaluate("(let ((scale (bitwise-arithmetic-shift 1 60000))) (log (make-rectangular scale scale)))")));
    }
    @Test void invalidArgumentsAndThePublicExactMagnitudeLimitRemainChecked() {
        assertEquals("#t", evaluate("(guard (c ((assertion-violation? c) #t)) (atan 1+i 2))").toString());
        assertEquals("#t", evaluate("(guard (c ((assertion-violation? c) #t)) (angle 'bad))").toString());
        assertEquals("restriction", assertThrows(Source.Error.class, () -> evaluate(
            "(let ((scale (- (bitwise-arithmetic-shift 1 65534) 1))) "
            + "(magnitude (make-rectangular (* 3 scale) (* 4 scale))))")).code);
    }
}
