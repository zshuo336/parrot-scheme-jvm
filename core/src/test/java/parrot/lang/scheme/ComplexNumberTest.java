package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ComplexNumberTest {
    private String eval(String text) { return new Engine().evaluate("complex.ss","(import (rnrs)) "+text).value.toString(); }
    @Test void polarProjectionScalesBeforeRoundingExtremeExactInputs() {
        String setup="(define h (expt 2 1100)) (define t (/ 1 h)) "
            +"(define (im radius theta) (imag-part (make-polar radius theta))) ";
        assertEquals("(1.0 -1.0 -1.0 1.0 0.0 -0.0 -0.0 0.0)",eval(setup
            +"(list (im h t) (im h (- t)) (im (- h) t) (im (- h) (- t)) "
            +"(im h 0.0) (im h -0.0) (im (- h) 0.0) (im (- h) -0.0))"));
        assertEquals("(#t #t #t #t #t)",eval(setup
            +"(define literal (string-append (number->string h) \"@1/\" (number->string h))) "
            +"(list (= (im h (inexact (/ 1 (expt 2 1050)))) (expt 2 50)) "
            +"(= (im (inexact (expt 2 100)) t) (expt 2 -1000)) "
            +"(= (im (expt 2 1024) 0.25) (* (expt 2 1023) (* 2.0 (sin 0.25)))) "
            +"(= (imag-part (string->number literal)) 1.0) (= (imag-part (read (open-string-input-port literal))) 1.0))"));
    }
    @Test void readerAcceptsRectangularImaginaryPolarAndPrecisionForms() {
        assertEquals("(0+1i 0-1i 1+1i 1-1i 1/2+3/4i 100.0-0.003i 10+11i 1.25 1/2 2)",eval("(list "
            + "+i -i 1+i 1-i 1/2+3/4i 1e+2-3e-3i #xA+Bi 1.25|53 #e0.5|53 2@0)"));
        assertEquals("(1.0+2.0i 1+2i 1 3.0+0.0i)",eval("(list #i1+2i #e1.0+2.0i #e1.0+0i 3.0+0.0i)"));
        assertEquals("#t",eval("(< (magnitude (- 1@1 (make-polar 1 1))) 1e-14)"));
        for (String token : new String[]{"2i","1+-2i","1+2ii","1@2@3","#e+inf.0i","1.0|","1|abc","#b2+1i","1/0+2i"})
            assertEquals("reader",assertThrows(Source.Error.class,() -> eval(token)).code,token);
    }
    @Test void predicatesSeparateRealObjectsFromRealValuedComplexNumbers() {
        assertEquals("(#t #t #f #t #f #t #f #t #t #f #t #t #f)",eval("(list (number? 1+2i) "
            + "(complex? 3) (real? 3.0+0.0i) (real-valued? 3.0+0.0i) (rational? 3.0+0.0i) "
            + "(rational-valued? 3.0+0.0i) (integer? 3.0+0.0i) (integer-valued? 3.0+0.0i) "
            + "(exact? 1+2i) (exact? 1.0+2.0i) (inexact? 1.0+2.0i) (zero? 0.0-0.0i) (zero? 1+i))"));
        assertEquals("(#f #f #f)",eval("(list (number? 'x) (real-valued? 'x) (integer-valued? 'x))"));
    }
    @Test void exactArithmeticAndPowersPreserveRationalComponents() {
        assertEquals("(4+6i -2-2i -5+10i 11/25+2/25i -1 0-2i -1/4)",eval("(list "
            + "(+ 1+2i 3+4i) (- 1+2i 3+4i) (* 1+2i 3+4i) (/ 1+2i 3+4i) "
            + "(* +i +i) (* 2 (expt +i 3)) (expt 0+2i -2))"));
        assertEquals("(1+2i 1.0+2.0i 1/2+1/4i 0.5+0.25i)",eval("(list "
            + "(exact 1.0+2.0i) (inexact 1+2i) (exact 0.5+0.25i) (inexact 1/2+1/4i))"));
        assertEquals("#t",eval("(= (expt 1+i 10) (* (expt 1+i 5) (expt 1+i 5)))"));
    }
    @Test void inexactRealPowersUseTheParityOfTheExactIntegerExponent() {
        assertEquals("(-1.0 1.0 -1.0 -1.0 1.0 -inf.0 -0.0 -inf.0 0.0)",
            eval("(define odd (+ (expt 2 53) 1)) "
                + "(list (expt -1.0 (- odd 2)) (expt -1.0 (- odd 1)) (expt -1.0 odd) "
                + "(expt -1.0 (- odd)) (expt -1.0 (+ odd 1)) (expt -2.0 odd) "
                + "(expt -0.5 odd) (expt -0.5 (- odd)) (expt -0.5 (+ odd 1)))"));
    }
    @Test void finiteComplexPowersKeepExactExponentsOutsideBinary64() {
        String setup = "(define n (expt 2 1050)) (define z (make-rectangular 1.0 (inexact (/ n)))) ";
        assertEquals("(#t #t #t #t)", eval(setup
            + "(define (near? x y) (< (magnitude (- x y)) 1e-14)) "
            + "(list (near? (expt z n) (exp +i)) (near? (expt z (- n)) (exp -i)) "
            + "(near? (expt z (make-rectangular 0 n)) (exp -1)) "
            + "(near? (expt z (make-rectangular n n)) (exp -1+i)))"));
    }
    @Test void pureImaginaryPowersPreserveTheSignOfTheZeroPhaseOnTheUnitAxes() {
        assertEquals("(#t #t #t #t)", eval("(define (neg? z p) (eqv? (imag-part (expt z p)) -0.0)) "
            + "(list (neg? -1.0i 0.0+2.0i) (neg? +1.0i -0.0+2.0i) "
            + "(not (neg? -1.0i -0.0+2.0i)) (not (neg? +1.0i 0.0+2.0i)))"));
    }
    @Test void floatingExponentKeepsTheSmallImaginaryComponentNearOne() {
        String setup = "(define n (expt 2 900)) (define d (inexact (/ n))) "
            + "(define z (make-rectangular 1.0 d)) (define exponent (make-rectangular 0.0 (inexact n))) ";
        assertEquals("#t", eval(setup
            + "(< 0.1839397205857211 (/ (imag-part (expt z exponent)) d) 0.1839397205857213)"));
    }
    @Test void imaginaryPowersScaleThePhaseBeforeSubnormalRounding() {
        String setup = "(define n (expt 2 1074)) (define d (inexact (/ n))) "
            + "(define z (make-rectangular 1.0 (- d))) ";
        assertEquals("(#t #t)", eval(setup
            + "(list (eqv? (imag-part (expt z (make-rectangular 0 n))) d) "
            + "(eqv? (imag-part (expt z (make-rectangular 0 (- n)))) -0.0))"));
    }
    @Test void unitMagnitudePowersSurviveExponentsOutsideBinary64() {
        assertEquals("(1.0 1.0 -1.0 -1.0 1.0 -0.0)",
            eval("(define huge (expt 2 1100)) "
                + "(list (expt 1.0 huge) (expt -1.0 huge) (expt -1.0 (+ huge 1)) "
                + "(expt -1.0 (- -1 huge)) (expt 1.0 (- huge)) (expt -2.0 (- -1 huge)))"));
    }
    @Test void equalityAndHashesUseBothComponentsAndNumericExactness() {
        assertEquals("(#t #t #f #t #f equal exact inexact)",eval("(define h (make-hashtable equal-hash equal?)) "
            + "(define v (make-eqv-hashtable)) "
            + "(hashtable-set! h 1+2i 'equal) (hashtable-set! v 1+2i 'exact) (hashtable-set! v 1.0+2.0i 'inexact) "
            + "(list (= 1+2i 1.0+2.0i) (= 3 3.0+0.0i) (= 1+nan.0i 1+nan.0i) "
            + "(eqv? 1+2i (make-rectangular 1 2)) (eqv? 1+2i 1.0+2.0i) "
            + "(hashtable-ref h (make-rectangular 1 2) #f) (hashtable-ref v 1+2i #f) (hashtable-ref v 1.0+2.0i #f))"));
    }
    @Test void constructorsPartsAndMagnitudePreserveExactness() {
        assertEquals("(1/2+3/4i 5 0+2i 1 2 #t)",eval("(list (make-rectangular 1/2 3/4) (magnitude 3+4i) "
            + "(sqrt -4) (real-part 1+2i) (imag-part 1+2i) (< 3.14 (angle -1) 3.15))"));
        assertEquals("#t",eval("(= (make-polar 2 0) 2)"));
    }
    @Test void inexactComplexDivisionAvoidsOverflowOfIntermediateSquares() {
        assertEquals("#t",eval("(< (magnitude (- (/ 1e308+1e308i 1e308+1e308i) 1)) 1e-14)"));
        assertEquals("#t",eval("(< (magnitude (- (/ 1e-308+1e-308i 1e-308+1e-308i) 1)) 1e-14)"));
    }
    @Test void elementaryFunctionsUsePrincipalBranchesAndStableLibraryAlgorithms() {
        assertEquals("#t",eval("(and (< (magnitude (- (exp (log 1+2i)) 1+2i)) 1e-12) "
            + "(< (magnitude (- (* (sqrt 1+2i) (sqrt 1+2i)) 1+2i)) 1e-12) "
            + "(< (magnitude (- (sin (asin 0.3+0.2i)) 0.3+0.2i)) 1e-12) "
            + "(< (magnitude (- (cos (acos 0.3+0.2i)) 0.3+0.2i)) 1e-12) "
            + "(< (magnitude (- (tan (atan 0.3+0.2i)) 0.3+0.2i)) 1e-12))"));
        assertEquals("#t",eval("(and (< (magnitude (- (log -1) (make-rectangular 0 (angle -1)))) 1e-12) "
            + "(< (magnitude (- (expt -1 0.5) +i)) 1e-12) (< (magnitude (- (log -4 -2) 2)) 2))"));
    }
    @Test void stringConversionsRoundTripNumbersAndRejectNonNumericInput() {
        assertEquals("(#t #t #t #t #t \"-ff\" \"1/10+11/100i\" 255)",eval("(list "
            + "(= (string->number (number->string 1/2+3/4i)) 1/2+3/4i) "
            + "(eqv? (string->number (number->string -0.0-0.0i)) -0.0-0.0i) "
            + "(= (string->number (number->string 1e200+1e-200i 10 53)) 1e200+1e-200i) "
            + "(= (string->number (number->string 1/2+3/4i 2) 2) 1/2+3/4i) "
            + "(not (string->number \"(1 2)\")) (number->string -255 16) (number->string 1/2+3/4i 2) (string->number \"ff\" 16))"));
        for (String text : new String[]{"x","2i","1/0","1 2"," 1","1#e","#e#e1","1+-2i","1/","1|x",""})
            assertEquals("#f",eval("(string->number \""+text+"\")"),text);
    }
    @Test void nonRealArgumentsAreRejectedAtRealOnlyBoundaries() {
        for (String expression : new String[]{"(< 1+i 2)","(positive? 1+i)","(abs 1+i)","(round 1+i)",
                "(real->flonum 1+i)","(make-rectangular 1+i 2)","(make-polar 1 1+i)","(atan 1+i 2)",
                "(number->string 1.0 16 1)","(string->number \"10\" 3)"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+expression+")"),expression);
    }
}
