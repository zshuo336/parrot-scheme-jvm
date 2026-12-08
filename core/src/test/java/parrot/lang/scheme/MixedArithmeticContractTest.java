package parrot.lang.scheme;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MixedArithmeticContractTest {
    private static final Source.Span HERE=new Source.Span("mixed-arithmetic.ss",0,0,1,1);
    private static String evaluate(String text) {
        try(Engine e=new Engine()) { return e.evaluate("mixed-arithmetic.ss","(import (rnrs)) "+text).value.toString(); }
    }
    private static double calculate(Value x,Value y,char op) { return ((Value.Real)Primitives.calculate(x,y,op,HERE)).value; }
    private static void same(double expected,double actual) {
        if(Double.isNaN(expected))assertTrue(Double.isNaN(actual));
        else assertEquals(Double.doubleToRawLongBits(expected),Double.doubleToRawLongBits(actual));
    }
    @Test void trueInfinitiesRemainDifferentFromEveryFiniteExactOperand() {
        assertEquals("(#t #t #t #t #t #t #t #t)",evaluate("(define h (expt 10 400)) (define t (/ 1 h)) "
            +"(list (= (+ +inf.0 (- h)) +inf.0) (= (+ -inf.0 h) -inf.0) (= (- +inf.0 h) +inf.0) "
            +"(= (* t +inf.0) +inf.0) (= (* (- t) +inf.0) -inf.0) (= (/ h +inf.0) 0.0) "
            +"(= (/ +inf.0 t) +inf.0) (= (/ t 0.0) +inf.0))"));
    }
    @Test void finiteMixedOperationsRoundTheResultAfterExactScaling() {
        assertEquals("(#t #t #t #t)",evaluate("(define h (expt 10 400)) (define t (/ 1 h)) "
            +"(list (< 0.9e-100 (* t 1e300) 1.1e-100) (< 0.9e100 (* h 1e-300) 1.1e100) "
            +"(< 0.9e100 (/ h 1e300) 1.1e100) (< 0.9e-100 (/ 1e300 h) 1.1e-100))"));
        same(1.0,calculate(Value.rational(BigInteger.ONE.shiftLeft(54).add(BigInteger.ONE),BigInteger.ONE.shiftLeft(54)),new Value.Real(-0.0),'+'));
    }
    @Test void mixedHalfwayResultsUseNearestEvenAfterTheWholeOperation() {
        Value half=Value.rational(BigInteger.ONE,BigInteger.ONE.shiftLeft(53));
        same(1.0,calculate(new Value.Real(1.0),half,'+'));
        same(Math.nextUp(Math.nextUp(1.0)),calculate(new Value.Real(Math.nextUp(1.0)),half,'+'));
        Value over=Value.rational(BigInteger.valueOf(3).shiftLeft(54).add(BigInteger.ONE),BigInteger.ONE.shiftLeft(1129));
        same(Double.longBitsToDouble(2),calculate(over,new Value.Real(1.0),'*'));
    }
    @Test void mixedZerosKeepIeeeSignsWithoutCreatingNaNFromExactOverflow() {
        Value huge=new Value.Int(BigInteger.TEN.pow(400)),tiny=Value.rational(BigInteger.ONE,BigInteger.TEN.pow(400));
        for(Value exact:List.of(huge,tiny))for(int sign:List.of(-1,1)) {
            Value x=sign<0?Value.rational(Primitives.numerator(exact).negate(),Primitives.denominator(exact)):exact;
            for(double z:new double[]{0.0,-0.0}) {
                same(sign*z,calculate(x,new Value.Real(z),'*'));same(z/sign,calculate(new Value.Real(z),x,'/'));
                same(sign/z,calculate(x,new Value.Real(z),'/'));
            }
            same(sign/Double.POSITIVE_INFINITY,calculate(x,new Value.Real(Double.POSITIVE_INFINITY),'/'));
        }
        same(-0.0,calculate(new Value.Real(-0.0),new Value.Int(0),'-'));
        same(0.0,calculate(new Value.Int(0),new Value.Real(-0.0),'-'));
    }
    @Test void sampledMixedResultsMatchIndependentHighPrecisionDecimalArithmetic() {
        Random random=new Random(898254);MathContext precision=new MathContext(1800,RoundingMode.HALF_EVEN);
        for(int i=0;i<180;i++) {
            BigInteger n=new BigInteger(300,random).add(BigInteger.ONE),d=new BigInteger(300,random).add(BigInteger.ONE);
            int shift=random.nextInt(2801)-1400;if(shift>=0)n=n.shiftLeft(shift);else d=d.shiftLeft(-shift);
            if(random.nextBoolean())n=n.negate();
            Value precise=Value.rational(n,d);double floating=Math.scalb(0.5+random.nextDouble()/2,random.nextInt(2001)-1000);
            if(random.nextBoolean())floating=-floating;
            BigDecimal a=new BigDecimal(n).divide(new BigDecimal(d),precision),b=new BigDecimal(floating);
            for(char op:new char[]{'+','-','*','/'}) {
                BigDecimal expected=op=='+'?a.add(b,precision):op=='-'?a.subtract(b,precision):op=='*'?a.multiply(b,precision):a.divide(b,precision);
                same(expected.doubleValue(),calculate(precise,new Value.Real(floating),op));
                BigDecimal reversed=op=='+'?b.add(a,precision):op=='-'?b.subtract(a,precision):op=='*'?b.multiply(a,precision):b.divide(a,precision);
                same(reversed.doubleValue(),calculate(new Value.Real(floating),precise,op));
            }
        }
    }
    @Test void twoFlonumsKeepTheirOriginalIeeeArithmetic() {
        double[] values={0.0,-0.0,Double.MIN_VALUE,-Double.MIN_NORMAL,0.1,-3.0,Double.MAX_VALUE,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NaN};
        for(double a:values)for(double b:values)for(char op:new char[]{'+','-','*','/'})
            same(op=='+'?a+b:op=='-'?a-b:op=='*'?a*b:a/b,calculate(new Value.Real(a),new Value.Real(b),op));
    }
    @Test void mixedComplexProductsAndQuotientsKeepFiniteScaledComponents() {
        assertEquals("(#t #t)",evaluate("(define z (make-rectangular (expt 10 400) (expt 10 400))) "
            +"(list (= (* z 0.0) 0) (= (* 0.0 z) 0))"));
        assertEquals("(#t #t #t #t #t #t)",evaluate("(define h (expt 10 400)) "
            +"(define z (make-rectangular h h)) (define t (make-rectangular (/ 1 h) (/ 1 h))) "
            +"(define a (* z 1e-300)) (define b (/ z 1e300)) (define c (* t 1e300)) "
            +"(list (< 0.9e100 (real-part a) 1.1e100) (< 0.9e100 (imag-part a) 1.1e100) "
            +"(< 0.9e100 (real-part b) 1.1e100) (< 0.9e100 (imag-part b) 1.1e100) "
            +"(< 0.9e-100 (real-part c) 1.1e-100) (< 0.9e-100 (imag-part c) 1.1e-100))"));
    }
    @Test void exactComplexDivisionBoundsThePublicResultAfterIntermediateCancellation() {
        assertEquals("(#t #t)",evaluate("(define h (expt 2 40000)) (define z (make-rectangular h h)) "
            +"(list (= (/ z z) 1) (= (/ z (make-rectangular h (- h))) +i))"));
        assertEquals("#t",evaluate("(let* ((h (expt 2 40000)) (z (* (make-rectangular h 1) h))) "
            +"(and (= (real-part z) (bitwise-arithmetic-shift-left 1 80000)) (= (imag-part z) h)))"));
    }

    @Test void finiteComplexProductsRoundAfterCombiningRangeLimitedTerms() {
        // BigDecimal(double) gives the full binary64 value as an exact decimal.
        for (int[] powers : new int[][]{{800,800}, {512,512}, {-537,-538}, {-538,-538}, {-511,-513}}) {
            double a = Math.scalb(1.0, powers[0]), c = Math.scalb(1.0, powers[1]);
            for (double b : new double[]{a,-a}) for (double d : new double[]{c,-c,Math.nextUp(c)}) {
                BigDecimal ac = new BigDecimal(a).multiply(new BigDecimal(c));
                BigDecimal bd = new BigDecimal(b).multiply(new BigDecimal(d));
                BigDecimal ad = new BigDecimal(a).multiply(new BigDecimal(d));
                BigDecimal bc = new BigDecimal(b).multiply(new BigDecimal(c));
                Value z = Value.rectangular(new Value.Real(a),new Value.Real(b));
                Value w = Value.rectangular(new Value.Real(c),new Value.Real(d));
                for (Value left : List.of(z, ComplexNumbers.convert(z,true,HERE))) {
                    for (Value result : List.of(Primitives.calculate(left,w,'*',HERE),
                                                Primitives.calculate(w,left,'*',HERE))) {
                        assertTrue(result instanceof Value.Cpx);
                        same(ac.subtract(bd).doubleValue(), Primitives.real(ComplexNumbers.realPart(result)));
                        same(ad.add(bc).doubleValue(), Primitives.real(ComplexNumbers.imaginaryPart(result)));
                    }
                }
            }
        }
    }

    @Test void finiteComplexQuotientsRetainSmallComponentsAcrossScales() {
        double huge = Math.scalb(1.0,1023);
        double high = Math.scalb(1.0,500);
        double low = Math.scalb(1.0,-600);
        MathContext precision = new MathContext(1800, RoundingMode.HALF_EVEN);
        for (double[] pair : new double[][]{{high,low},{low,high},{high,-low},{-low,high}}) {
            BigDecimal c = new BigDecimal(pair[0]), d = new BigDecimal(pair[1]);
            BigDecimal norm = c.multiply(c).add(d.multiply(d));
            Value denominator = Value.rectangular(new Value.Real(pair[0]),new Value.Real(pair[1]));
            for (double[] parts : new double[][]{{huge,0},{0,-huge},{huge,Double.MIN_VALUE}}) {
                BigDecimal a = new BigDecimal(parts[0]), b = new BigDecimal(parts[1]);
                double re = a.multiply(c).add(b.multiply(d)).divide(norm,precision).doubleValue();
                double im = b.multiply(c).subtract(a.multiply(d)).divide(norm,precision).doubleValue();
                Value numerator = Value.rectangular(new Value.Real(parts[0]),new Value.Real(parts[1]));
                for (Value result : List.of(Primitives.calculate(numerator,denominator,'/',HERE),
                        Primitives.calculate(ComplexNumbers.convert(numerator,true,HERE),denominator,'/',HERE),
                        Primitives.calculate(numerator,ComplexNumbers.convert(denominator,true,HERE),'/',HERE))) {
                    same(re, Primitives.real(ComplexNumbers.realPart(result)));
                    same(im, Primitives.real(ComplexNumbers.imaginaryPart(result)));
                }
            }
        }
    }

    @Test void complexQuotientsPreserveSignedZerosAndNonfiniteInputs() {
        assertEquals("(#t #t #t #t)", evaluate("(define h (inexact (expt 2 1023))) "
            + "(define z (/ (make-rectangular h -0.0) (make-rectangular h 0.0))) "
            + "(list (= (real-part z) 1.0) (eqv? (imag-part z) -0.0) "
            + "(nan? (real-part (/ (make-rectangular h 0.0) +nan.0))) "
            + "(infinite? (real-part (/ (make-rectangular h h) 0.0))))"));
    }

    @Test void complexProductsPreserveSignedZerosAndNonfiniteInputBehavior() {
        assertEquals("(#t #t #t #t)", evaluate("(define h (inexact (expt 2 800))) "
            + "(define z (* (make-rectangular h -0.0) (make-rectangular h -0.0))) "
            + "(define w (* (make-rectangular +inf.0 0.0) (make-rectangular 1.0 0.0))) "
            + "(list (= (real-part z) +inf.0) (eqv? (imag-part z) -0.0) "
            + "(= (real-part w) +inf.0) (nan? (imag-part w)))"));
    }
}
