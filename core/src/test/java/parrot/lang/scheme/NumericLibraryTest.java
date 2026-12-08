package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NumericLibraryTest {
    private String eval(String source) { return new Engine().evaluate("numbers.ss", source).value.toString(); }
    @Test void exactComparisonDoesNotRoundToDoubleOrLoseTinySigns() {
        assertEquals("(#f #t #f)", eval("(list (= 9007199254740993 9007199254740992.0) (> 9007199254740993 9007199254740992.0) (= +nan.0 +nan.0))"));
        assertEquals("(#t #f #t #f)", eval("(define x (/ 1 (expt 10 1000))) (list (positive? x) (zero? x) (< x (* x 2)) (= x (* x 2)))"));
        assertEquals("1.0", eval("(inexact (/ (+ (expt 10 1000) 1) (expt 10 1000)))"));
        assertEquals("#t", eval("(= -0.0 0.0)"));
        assertEquals("#f", eval("(eqv? -0.0 0.0)"));
    }
    @Test void signedZeroOrdinateDistinguishesAllThreeOrigins() {
        String program = "(define (row y) (map (lambda (x) (atan y x)) '(0 +0.0 -0.0))) ";
        assertEquals("((1.5707963267948966 0.0 3.141592653589793) "
                + "(-1.5707963267948966 -0.0 -3.141592653589793))",
                eval(program + "(map row '(+0.0 -0.0))"));
        assertEquals("#t", eval("(for-all (lambda (y) (for-all (lambda (x) "
                + "(eqv? (angle (make-rectangular x y)) (atan y x))) '(0 +0.0 -0.0 1 -1))) "
                + "'(+0.0 -0.0))"));
    }
    @Test void signedImaginaryOriginsSurviveConversionsAndText() {
        String test = "(define (preserved y) (let ((z (make-rectangular 0 y))) "
                + "(and (inexact? z) (eqv? (inexact z) z) (eqv? (exact z) 0) "
                + "(eqv? (real-part z) 0) (eqv? (imag-part z) y) "
                + "(for-all (lambda (r) (eqv? z (string->number (number->string z r) r))) '(2 8 10 16)) "
                + "(eqv? z (string->number (number->string z 10 17))) "
                + "(eqv? z (read (open-string-input-port "
                + " (call-with-string-output-port (lambda (p) (write z p))))))))) ";
        assertEquals("#t", eval(test + "(for-all preserved '(+0.0 -0.0))"));
    }
    @Test void conversionUsesExactBinaryRepresentation() {
        assertEquals("3602879701896397/36028797018963968", eval("(exact 0.1)"));
        assertEquals("(1/8 0.125)", eval("(list (exact 0.125) (inexact 1/8))"));
        assertEquals("(#t #t)", eval("(list (odd? 3.0) (even? 4.0))"));
        assertEquals("#t", eval("(guard (c ((implementation-restriction-violation? c) #t)) (exact +inf.0))"));
    }
    @Test void rationalizeFindsTheSimplestRationalInTheExactInterval() {
        assertEquals("(1/3 -1/3 3/10 0 0.3333333333333333 0.0)",eval("(list (rationalize 3/10 1/10) "
            + "(rationalize -3/10 -1/10) (rationalize 3/10 0) (rationalize 1/10 1/5) "
            + "(rationalize 0.3 1/10) (rationalize 3 +inf.0))"));
        assertEquals("#t",eval("(= (rationalize (/ 1 (expt 10 1000)) 0) (/ 1 (expt 10 1000)))"));
        assertEquals("355/113",eval("(rationalize 3141592653589793/1000000000000000 1/1000000)"));
    }
    @Test void rationalizeKeepsWideIntervalEndpointsPrivate() {
        String setup = "(define big (bitwise-arithmetic-shift-left 1 65535)) ";
        assertEquals("0", eval(setup + "(rationalize big big)"));
        assertEquals("1/3", eval(setup + "(rationalize 1/3 (/ 1 big))"));
        assertEquals("-1/3", eval(setup + "(rationalize -1/3 (/ -1 big))"));
        assertEquals("0.25", eval(setup + "(rationalize 0.25 (/ 1 (- big 1)))"));
    }
    @Test void roundingUsesExactRationalsAndTiesToEven() {
        assertEquals("(-2 -1 -1 -2 2 -2 4)", eval("(list (floor -3/2) (ceiling -3/2) (truncate -3/2) (round -3/2) (round 5/2) (round -5/2) (round 7/2))"));
        assertEquals("(2.0 1/9 4/9)", eval("(list (max 1 2.0) (min 1/9 1/8) (sqrt 16/81))"));
    }
    @Test void euclideanAndBalancedDivisionHaveCorrectRemainderRanges() {
        assertEquals("(-3 2 3 2 -2 -1 2 -1)", eval("(list (div -7 3) (mod -7 3) (div -7 -3) (mod -7 -3) (div0 -7 3) (mod0 -7 3) (div0 -7 -3) (mod0 -7 -3))"));
        assertEquals("(1 -2)", eval("(call-with-values (lambda () (div0-and-mod0 2 4)) list)"));
        assertEquals("(0 2)", eval("(call-with-values (lambda () (div-and-mod 1 3)) (lambda (q r) (list q (+ r 1))))"));
        assertEquals("(3 1)", eval("(call-with-values (lambda () (exact-integer-sqrt 10)) list)"));
        assertEquals("1/1024", eval("(expt 2 -10)"));
    }
    @Test void exactDivisionLimitsOnlyRequestedResults() {
        String inputs = "(define n (bitwise-arithmetic-shift-left 1 33000)) "
            + "(define s (/ 1 n)) (define t (/ 1 (+ n 1))) ";
        assertEquals("(0 0 1 -1)", eval(inputs + "(list (mod n s) (mod0 (- n) (- s)) (div s t) (div0 (- s) t))"));
        for (String mode : new String[]{"div-and-mod", "div0-and-mod0"})
            assertEquals("#t", eval(inputs + "(call-with-values (lambda () (" + mode + " s (+ n 1))) "
                + "(lambda (q r) (and (= q 0) (= r s))))"));
        String checks = "(let ((square (* n n)) (r (/ 1 (* n (+ n 1))))) "
            + "(list (= (div n s) square) (= (div0 n s) square) (= (mod s t) r) (= (mod0 s t) r) "
            + "(equal? (call-with-values (lambda () (div-and-mod n s)) list) (list square 0)) "
            + "(equal? (call-with-values (lambda () (div0-and-mod0 s t)) list) (list 1 r))))";
        assertEquals("(#t #t #t #t #t #t)", eval(inputs + checks));
    }
    @Test void arbitraryPrecisionBitFieldsFollowTwosComplementSemantics() {
        assertEquals("(-1 0 7 3 -4 4 -1)", eval("(list (bitwise-and) (bitwise-ior) (bitwise-ior 3 4) (bitwise-if 3 3 0) (bitwise-bit-count -8) (bitwise-length -9) (bitwise-first-bit-set 0))"));
        assertEquals("(6 5 3 12 -2)", eval("(list (bitwise-bit-field #b11010 2 5) (bitwise-copy-bit-field 0 0 3 5) (bitwise-rotate-bit-field #b1001 0 4 1) (bitwise-reverse-bit-field #b0011 0 4) (bitwise-arithmetic-shift -8 -2))"));
        assertEquals("#t", eval("(bitwise-bit-set? -1 1000)"));
    }
    @Test void complexResultsUsePrincipalValuesAndKeepExactSquareRoots() {
        assertEquals("0+1i",eval("(sqrt -1)"));
        assertEquals("#t",eval("(< 3.14 (imag-part (log -1)) 3.15)"));
        assertEquals("#t",eval("(= (expt (sqrt (/ -1 (expt 10 1000))) 2) (/ -1 (expt 10 1000)))"));
        assertEquals("#t",eval("(< (magnitude (- (expt -1 1/2) +i)) 1e-12)"));
        assertEquals("(4.0 36.0 3.0 4.0)", eval("(list (gcd 32.0 -36) (lcm 4.0 9) (numerator 0.75) (denominator 0.75))"));
    }
}
