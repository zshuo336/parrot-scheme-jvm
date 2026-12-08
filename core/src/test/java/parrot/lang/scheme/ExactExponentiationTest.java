package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExactExponentiationTest {
    private Value evaluate(String source) {
        try (Engine engine=new Engine()) {
            return engine.evaluate("exact-expt.ss","(import (rnrs)) "+source).value;
        }
    }
    private void closeTo(double expected, Value result) {
        double actual=Primitives.real(result);
        if (expected==0 || !Double.isFinite(expected)) assertEquals(expected,actual);
        else assertEquals(1.0,actual/expected,4e-13);
    }
    private void complex(double radius,double angle,Value result) {
        closeTo(radius*StrictMath.cos(angle),ComplexNumbers.realPart(result));
        closeTo(radius*StrictMath.sin(angle),ComplexNumbers.imaginaryPart(result));
    }
    @Test void hugeAndTinyPositiveBasesSupportGeneralFractionalExponents() {
        for (int sign:new int[]{-1,1}) {
            closeTo(StrictMath.sqrt(2)*StrictMath.pow(10,sign*200),evaluate("(expt (* 2 (expt 10 "+(sign*400)+")) 0.5)"));
            closeTo(1e200,evaluate("(expt (expt 10 "+(sign*800)+") "+(sign>0 ? "1/4" : "-1/4")+")"));
            closeTo(1e-200,evaluate("(expt (expt 10 "+(sign*800)+") "+(sign>0 ? "-1/4" : "1/4")+")"));
        }
    }
    @Test void binaryBoundaryPowersDoNotLoseTheInputRange() {
        for (int scale:new int[]{-4000,-2200,-2048,-1100,1100,2048,2200,4000})
            closeTo(Math.scalb(1.0,scale/4),evaluate("(expt (expt 2 "+scale+") 1/4)"));
    }
    @Test void negativeExactRealBasesUsePrincipalAxesAndFractionalAngles() {
        for (int scale:new int[]{-400,400}) {
            double root=StrictMath.pow(10,scale/2);
            Value half=evaluate("(expt (- (expt 10 "+scale+")) 0.5)");
            closeTo(0,ComplexNumbers.realPart(half));closeTo(root,ComplexNumbers.imaginaryPart(half));
            complex(StrictMath.pow(10,scale/4),Math.PI/4,evaluate("(expt (- (expt 10 "+scale+")) 1/4)"));
        }
        assertEquals("(-8.0 16.0 0.25)",evaluate("(list (expt -2 3.0) (expt -2 4.0) (expt -2 -2.0))").toString());
        closeTo(Double.POSITIVE_INFINITY,evaluate("(expt (- (expt 10 400)) 2.0)"));
    }
    @Test void exactComplexBasesKeepTheirQuadrantsAndMagnitude() {
        for (int scale:new int[]{-400,400}) for (int x:new int[]{-1,1}) for (int y:new int[]{-1,1}) {
            double radius=StrictMath.pow(2,.125)*StrictMath.pow(10,scale/4);
            complex(radius,StrictMath.atan2(y,x)/4,evaluate("(let ((n (expt 10 "+scale+"))) "
                +"(expt (make-rectangular (* "+x+" n) (* "+y+" n)) 1/4))"));
        }
    }
    @Test void complexExponentsRetainFiniteRadiusAndPhase() {
        for (int scale:new int[]{-400,400}) {
            double log=scale*StrictMath.log(10);
            complex(StrictMath.pow(10,scale/2),.001*log,evaluate("(expt (expt 10 "+scale+") 0.5+0.001i)"));
            complex(1,log,evaluate("(expt (expt 10 "+scale+") +i)"));
            complex(StrictMath.pow(10,scale/2)*StrictMath.exp(-.25*Math.PI),.25*log+Math.PI/2,
                evaluate("(expt (- (expt 10 "+scale+")) 0.5+0.25i)"));
        }
    }
    @Test void nearUnityOffsetsSurviveMultiplicationByHugeExactRationals() {
        for (int sign:new int[]{-1,1}) {
            closeTo(StrictMath.exp(sign/3.0),evaluate("(let ((n (expt 10 400))) "
                +"(expt (/ (+ n "+sign+") n) (/ n 3)))"));
            closeTo(StrictMath.exp(sign),ComplexNumbers.realPart(evaluate("(let ((n (expt 10 400))) "
                +"(expt (/ (+ n "+sign+") n) (make-rectangular n 1)))")));
        }
        closeTo(1,evaluate("(expt 1 (/ (expt 10 400) 3))"));
    }
    @Test void nearPositiveAxisArgumentsSurviveHugeExactMultipliers() {
        for (int sign:new int[]{-1,1})
            complex(1,sign/3.0,evaluate("(let ((n (expt 10 400))) "
                +"(expt (make-rectangular 1 (/ "+sign+" n)) (/ n 3)))"));
    }
    @Test void negativeRealPhaseReducesTheExactExponentBeforeRounding() {
        complex(1,4*Math.PI/3,evaluate("(expt -1 (/ (expt 10 400) 3))"));
        closeTo(Double.NEGATIVE_INFINITY,evaluate("(expt (- (expt 10 400)) 3.0)"));
    }
    @Test void exactIntegerFastPathsAndPublicBudgetsRemainChecked() {
        assertEquals("(125 1/125 1 0+2i)",evaluate("(list (expt 5 3) (expt 5 -3) (expt 5 0) (expt 1+i 2))").toString());
        assertEquals("restriction",assertThrows(Source.Error.class,()->evaluate("(expt 2 18446744073709551616)")).code);
        assertEquals("restriction",assertThrows(Source.Error.class,()->evaluate("(expt 1+i 18446744073709551616)")).code);
        assertEquals("restriction",assertThrows(Source.Error.class,()->evaluate("(expt 2 -18446744073709551616)")).code);
        assertEquals("1", evaluate("(expt -1 (/ (expt 10 400) 2))").toString());
    }
    @Test void exactComplexIntegerPowersUseTheRepresentableComponents() {
        String scale = "(expt 2 32768)";
        assertEquals("#t", evaluate("(let ((n " + scale + ")) "
            + "(= (expt 1+i 65537) (make-rectangular n n)))").toString());
        assertEquals("#t", evaluate("(let ((n (/ 1 (* 2 " + scale + ")))) "
            + "(= (expt 1+i -65537) (make-rectangular n (- n))))").toString());
        assertEquals("#t", evaluate("(let ((n " + scale + ")) "
            + "(= (expt 1/2+1/2i -65537) (make-rectangular n (- n))))").toString());
    }
    @Test void inexactBranchCutsAndTrueNonfiniteArgumentsKeepTheirPath() {
        assertEquals("#t",evaluate("(and (< (imag-part (expt -4.0-0.0i 0.5)) -1.99) "
            +"(> (imag-part (expt -4.0+0.0i 0.5)) 1.99) (infinite? (expt +inf.0 0.5)) "
            +"(nan? (expt 2 +nan.0)))").toString());
    }
    @Test void renamedImportsAndDynamicEvalUseTheSameRangePreservingPath() {
        try (Engine engine=new Engine()) {
            assertEquals("#t",engine.evaluate("renamed-expt.ss","(import (rnrs) "
                +"(rename (only (rnrs base) expt) (expt power))) "
                +"(< (abs (- (/ (power (expt 10 800) 1/4) 1e200) 1)) 1e-12)").value.toString());
            assertEquals("#t",engine.evaluate("eval-expt.ss","(import (rnrs) (rnrs eval)) "
                +"(< (abs (- (/ (eval '(expt (expt 10 -800) -1/4) (environment '(rnrs))) 1e200) 1)) 1e-12)").value.toString());
        }
    }
    @Test void invalidInputsRetainSourceAndEngineReuse() {
        try (Engine engine=new Engine()) {
            for (String expression:new String[]{"(expt 'bad 1/4)","(expt 2 'bad)"}) {
                Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("bad-expt.ss","(import (rnrs))\n"+expression));
                assertEquals("assertion",failure.code);assertEquals("bad-expt.ss",failure.span.name);assertEquals(2,failure.span.line);
                assertEquals("42",engine.evaluate("reuse.ss","(import (rnrs)) (+ 40 2)").value.toString());
            }
        }
    }
}
