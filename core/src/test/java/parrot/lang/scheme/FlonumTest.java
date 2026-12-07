package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlonumTest {
    private String eval(String text) { return new Engine().evaluate("flonums.ss","(import (rnrs)) "+text).value.toString(); }
    @Test void conversionsRoundExactlyAtHalfwayValuesAndSubnormalBoundaries() {
        assertEquals("(#f #t 0.5 3.0)",eval("(list (flonum? 1) (flonum? 1.0) (real->flonum 1/2) (fixnum->flonum 3))"));
        BigInteger two53 = BigInteger.ONE.shiftLeft(53), scale = BigInteger.ONE.shiftLeft(400);
        Value midpoint = Value.rational(two53.add(BigInteger.ONE),two53);
        Value above = Value.rational(two53.add(BigInteger.ONE).multiply(scale).add(BigInteger.ONE),two53.multiply(scale));
        Value below = Value.rational(two53.add(BigInteger.ONE).multiply(scale).subtract(BigInteger.ONE),two53.multiply(scale));
        assertEquals(1.0,Primitives.real(midpoint));
        assertEquals(Math.nextUp(1.0),Primitives.real(above));
        assertEquals(1.0,Primitives.real(below));
        assertEquals(0.0,Primitives.real(Value.rational(BigInteger.ONE,BigInteger.ONE.shiftLeft(1075))));
        assertEquals(Double.MIN_VALUE,Primitives.real(Value.rational(BigInteger.valueOf(3),BigInteger.ONE.shiftLeft(1076))));
        assertEquals(-0.0,Primitives.real(Value.rational(BigInteger.valueOf(-1),BigInteger.ONE.shiftLeft(1076))));
        assertEquals(Double.POSITIVE_INFINITY,Primitives.real(new Value.Int(BigInteger.ONE.shiftLeft(1024))));
    }
    @Test void exactBinaryConversionsRoundTripRandomFiniteDoubleValues() {
        Random random = new Random(0x666c6f6e756dL);
        for (int i=0;i<10000;i++) {
            double original = Double.longBitsToDouble(random.nextLong());
            if (Double.isFinite(original) && original!=0)
                assertEquals(Double.doubleToRawLongBits(original),Double.doubleToRawLongBits(Primitives.real(Primitives.exactReal(original))));
        }
    }
    @Test void ieeePredicatesHandleSignedZeroNaNAndAllArguments() {
        assertEquals("(#t #f #f #f #t #t #f #f #t #t #t #t)",eval("(list (fl=? 0.0 -0.0) (fl<? 0.0 -0.0) "
            + "(fl=? +nan.0 +nan.0) (fl>=? +nan.0 1.0) (flinteger? 3.0) (flzero? -0.0) "
            + "(flnegative? -0.0) (flpositive? +nan.0) (flodd? -3.0) (fleven? 1e20) "
            + "(flinfinite? +inf.0) (flnan? +nan.0))"));
        assertEquals("(#t #t #t #f)",eval("(list (fl>? 3.0 2.0 1.0) (fl<=? 1.0 1.0 2.0) (flfinite? 1.0) (flinteger? +inf.0))"));
        for (String source : new String[]{"(fl+ 1.0 2)","(flodd? 1.5)","(fleven? +inf.0)","(fl<? 3.0 2.0 1)","(flmax +nan.0 1)","(fixnum->flonum (expt 2 100))"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+source+")"),source);
    }
    @Test void arithmeticPreservesIeeeValuesAndValidatesAllInputs() {
        assertEquals("(0.0 1.0 6.0 24.0 -3.0 -4.0 0.5 2.0 +inf.0 -inf.0 #t -0.0 0.0)",eval("(list "
            + "(fl+) (fl*) (fl+ 1.0 2.0 3.0) (fl* 2.0 3.0 4.0) (fl- 3.0) (fl- 1.0 2.0 3.0) "
            + "(fl/ 2.0) (fl/ 12.0 3.0 2.0) (fl/ 1.0 0.0) (fl/ -1.0 0.0) (flnan? (fl/ 0.0 0.0)) (fl+ -0.0) (flabs -0.0))"));
        assertEquals("(+nan.0 -0.0 0.0)",eval("(list (flmin 1.0 +nan.0) (flmin 0.0 -0.0) (flmax 0.0 -0.0))"));
    }
    @Test void divisionUsesExactOperandsBeforeRoundingAndReturnsMultipleValues() {
        assertEquals("((-4.0 3.0) (3.0 -1.0) (2.0 -2.0) -4.0 3.0 -3.0 -1.0 +nan.0)",eval("(list "
            + "(call-with-values (lambda () (fldiv-and-mod -13.0 4.0)) list) "
            + "(call-with-values (lambda () (fldiv0-and-mod0 -13.0 -4.0)) list) "
            + "(call-with-values (lambda () (fldiv0-and-mod0 6.0 4.0)) list) "
            + "(fldiv -13.0 4.0) (flmod -13.0 4.0) (fldiv0 -13.0 4.0) (flmod0 -13.0 4.0) (fldiv 1.0 0.0))"));
    }
    @Test void rationalPartsAndRoundingIncludeInfinitiesAndNegativeZero() {
        assertEquals("(3.0 4.0 -0.0 1.0 +inf.0 1.0 -4.0 -3.0 -3.0 2.0 4.0 +inf.0 +nan.0)",eval("(list "
            + "(flnumerator 0.75) (fldenominator 0.75) (flnumerator -0.0) (fldenominator -0.0) "
            + "(flnumerator +inf.0) (fldenominator -inf.0) (flfloor -3.2) (flceiling -3.2) (fltruncate -3.2) "
            + "(flround 2.5) (flround 3.5) (flfloor +inf.0) (fltruncate +nan.0))"));
    }
    @Test void elementaryFunctionsAndConditionTypesAreAvailable() {
        assertEquals("(1.0 -inf.0 0.0 1.0 0.0 0.0 0.0 0.0 2.0 -0.0 8.0 #t)",eval("(list "
            + "(flexp 0.0) (fllog 0.0) (flsin 0.0) (flcos 0.0) (fltan 0.0) (flasin 0.0) (flacos 1.0) "
            + "(flatan 0.0) (fllog 4.0 2.0) (flsqrt -0.0) (flexpt 2.0 3.0) (flnan? (flsqrt -1.0)))"));
        assertEquals("#t",eval("(fl<? 1.5 (flatan 1.0 0.0) 1.6)"));
        assertEquals("(#t #t #t)",eval("(define c (make-no-infinities-violation)) "
            + "(list (no-infinities-violation? c) (implementation-restriction-violation? c) (no-nans-violation? (make-no-nans-violation)))"));
    }
}
