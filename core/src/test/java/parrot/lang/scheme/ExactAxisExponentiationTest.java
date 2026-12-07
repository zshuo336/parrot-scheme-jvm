package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExactAxisExponentiationTest {
    private Value evaluate(String source) {
        try (Engine engine=new Engine()) {
            return engine.evaluate("axis-expt.ss","(import (rnrs)) "+source).value;
        }
    }
    private void closeTo(double expected,Value value) {
        double actual=Primitives.real(value);
        if (expected==0 || !Double.isFinite(expected)) assertEquals(expected,actual);
        else assertEquals(1,actual/expected,4e-13);
    }
    private void components(double re,double im,Value value) {
        closeTo(re,ComplexNumbers.realPart(value));closeTo(im,ComplexNumbers.imaginaryPart(value));
    }
    @Test void largeIntegerPowersPreserveExactCyclesAndSignedAxisZeros() {
        String setup = "(define h (expt 2 1100)) ";
        assertEquals("(1 -1 0-1i 0+1i)", evaluate(setup
            + "(map (lambda (z) (expt z (- (+ h 1)))) '(1 -1 +i -i))").toString());
        assertEquals("(1.0+0.0i 1.0-0.0i 1.0-0.0i 1.0+0.0i)", evaluate(setup
            + "(list (expt 1.0+0.0i h) (expt 1.0-0.0i h)"
            + " (expt 1.0+0.0i (- h)) (expt 1.0-0.0i (- h)))").toString());
        assertEquals("restriction", assertThrows(Source.Error.class,
            () -> evaluate(setup + "(expt 3/5+4/5i h)")).code);
    }
    @Test void hugeRationalPhasesRetainTheirPeriodOnBothImaginaryAxes() {
        for (int sign:new int[]{-1,1}) for (int power:new int[]{-1,1})
            components(-.5,sign*power*StrictMath.sqrt(3)/2,
                evaluate("(expt (make-rectangular 0 "+sign+") (/ (* "+power+" (expt 10 400)) 3))"));
    }
    @Test void exactOffsetsSurviveLargePhaseReduction() {
        components(-StrictMath.sqrt(3)/2,.5,evaluate("(expt +i (/ (+ (expt 10 400) 1) 3))"));
        components(.5,-StrictMath.sqrt(3)/2,evaluate("(expt +i (/ (- (expt 10 400) 6) 3))"));
        for (int sign:new int[]{-1,1})
            components(-1,sign*StrictMath.PI*1e-200,
                evaluate("(expt -1 (+ 1 (/ "+(-sign)+" (expt 10 200))))"));
    }
    @Test void inexactAxesRetainExactExponentPhaseAndTheSideOfTheCut() {
        String half = "(+ (expt 2 54) 1/2)";
        components(0, 1, evaluate("(expt -1.0 " + half + ")"));
        components(0, -1, evaluate("(expt -1.0 (- " + half + "))"));
        components(0, -1, evaluate("(expt -1.0-0.0i " + half + ")"));
        components(0, 1, evaluate("(expt -1.0+0.0i " + half + ")"));
        components(0, -1, evaluate("(expt 0.0-1.0i (+ (expt 2 54) 1))"));
        components(0, 1, evaluate("(expt 0.0+1.0i (+ (expt 2 54) 1))"));
        components(0, StrictMath.exp(-Math.PI), evaluate(
            "(expt -1.0 (make-rectangular " + half + " 1))"));
    }
    @Test void imaginaryAxesWithComplexExponentsKeepPrincipalRadiiAndExactPhases() {
        for (int sign:new int[]{-1,1}) {
            double radius=StrictMath.exp(-sign*Math.PI/2);
            components(-radius/2,sign*radius*StrictMath.sqrt(3)/2,
                evaluate("(expt (make-rectangular 0 "+sign+") (make-rectangular (/ (expt 10 400) 3) 1))"));
        }
        components(-StrictMath.exp(-Math.PI),0,
            evaluate("(expt -1 (make-rectangular (/ (+ (expt 10 400) 2) 2) 1))"));
    }
    @Test void scaledImaginaryBasesKeepFiniteFractionalResults() {
        for (int scale:new int[]{-800,800}) for (int sign:new int[]{-1,1}) {
            double radius=StrictMath.pow(10,scale/4);
            components(radius*StrictMath.cos(Math.PI/8),sign*radius*StrictMath.sin(Math.PI/8),
                evaluate("(expt (make-rectangular 0 (* "+sign+" (expt 10 "+scale+"))) 1/4)"));
        }
        double logarithm=400*StrictMath.log(10),radius=1e200*StrictMath.exp(-Math.PI/8),phase=logarithm/4+Math.PI/4;
        components(radius*StrictMath.cos(phase),radius*StrictMath.sin(phase),
            evaluate("(expt (make-rectangular 0 (expt 10 400)) 0.5+0.25i)"));
    }
    @Test void infiniteRadiusRetainsFiniteOffAxisComponents() {
        components(-Math.PI,Double.POSITIVE_INFINITY,
            evaluate("(let ((n (expt 10 400))) (expt (- (* n n)) (+ 1/2 (/ 1 n))))"));
        components(Math.PI,Double.NEGATIVE_INFINITY,
            evaluate("(let ((n (expt 10 400))) (expt (/ -1 (* n n)) (+ -1/2 (/ 1 n))))"));
        components(Double.NEGATIVE_INFINITY,-Math.PI,
            evaluate("(let ((n (expt 10 800))) (expt (- n) (+ 1 (/ 1 n))))"));
        components(-Math.PI/2,Double.POSITIVE_INFINITY,
            evaluate("(let ((n (expt 10 400))) (expt (make-rectangular 0 n) (+ 1 (/ 1 n))))"));
    }
    @Test void smallLogarithmicRotationsKeepBothComponents() {
        double projection=StrictMath.sqrt(2)*StrictMath.log(2)*1e-20;
        components(-projection,StrictMath.sqrt(2),evaluate("(expt -2 (make-rectangular 1/2 (expt 10 -20)))"));
        components(projection,StrictMath.sqrt(2),evaluate("(expt -2 (make-rectangular 1/2 (- (expt 10 -20))))"));
        components(projection,-StrictMath.sqrt(2),evaluate("(expt -2.0-0.0i (make-rectangular 1/2 (expt 10 -20)))"));
        components(2*StrictMath.log(2)*1e-20,-2,evaluate("(expt 0-2i (make-rectangular 1 (expt 10 -20)))"));
    }
    @Test void underflowedLogarithmicRotationSurvivesAnOverflowedRadius() {
        components(-800*StrictMath.log(10),Double.POSITIVE_INFINITY,evaluate(
            "(let ((n (expt 10 400))) (expt (- (* n n)) (make-rectangular 1/2 (/ 1 n))))"));
    }
    @Test void overflowedRadiusCanStillProduceTwoFiniteComponents() {
        double component=Math.scalb(StrictMath.pow(2,.75),1023);
        components(component,component,evaluate("(expt (- (expt 2 4097)) 1/4)"));
    }
    @Test void subnormalPhaseDistancesRetainPrecisionAfterScaling() {
        for (int scale:new int[]{309,310,320,323,324,325,400})
            components(-Math.PI*StrictMath.pow(10,200-scale),1e200,
                evaluate("(expt (- (expt 10 400)) (+ 1/2 (expt 10 "+(-scale)+")))"));
    }
    @Test void exactAxisZerosRemainZerosWhenTheOtherComponentOverflows() {
        components(0,Double.POSITIVE_INFINITY,evaluate("(expt (- (expt 10 800)) 1/2)"));
        components(0,Double.POSITIVE_INFINITY,evaluate("(expt (make-rectangular 0 (expt 10 800)) 1.0)"));
        components(Double.NEGATIVE_INFINITY,0,evaluate("(expt (make-rectangular 0 (expt 10 400)) 2.0)"));
        components(0,Double.NEGATIVE_INFINITY,evaluate("(expt (make-rectangular 0 (expt 10 400)) 3.0)"));
    }
    @Test void exactIntegerBudgetsAndInexactBranchCutsKeepTheirContracts() {
        assertEquals("(0+1i 0-1i -1)",evaluate("(list (expt +i 1) (expt +i -1) (expt +i 2))").toString());
        assertEquals("0+1i", evaluate("(expt +i 65537)").toString());
        assertEquals("#t",evaluate("(and (< (imag-part (expt -4.0-0.0i 0.5)) 0) "
            +"(> (imag-part (expt -4.0+0.0i 0.5)) 0))").toString());
    }
}
