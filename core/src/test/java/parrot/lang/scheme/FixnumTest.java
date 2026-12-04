package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FixnumTest {
    private String eval(String text) { return new Engine().evaluate("fixnums.ss","(import (rnrs)) "+text).value.toString(); }
    @Test void rangeAndPredicatesAreExactAndFixedAcrossHosts() {
        assertEquals("(61 -1152921504606846976 1152921504606846975 #t #t #f #f #f)",eval("(list (fixnum-width) "
            + "(least-fixnum) (greatest-fixnum) (fixnum? (least-fixnum)) (fixnum? (greatest-fixnum)) "
            + "(fixnum? (+ (greatest-fixnum) 1)) (fixnum? (- (least-fixnum) 1)) (fixnum? 1.0))"));
        assertEquals("(#t #t #t #t #t #t #t #t #t #t -3 9)",eval("(list (fx=? 1 1 1) (fx<? 1 2 3) "
            + "(fx>? 3 2 1) (fx<=? 1 1 2) (fx>=? 2 1 1) (fxzero? 0) (fxpositive? 1) (fxnegative? -1) "
            + "(fxodd? -3) (fxeven? -4) (fxmin 8 -3 9) (fxmax 8 -3 9))"));
    }
    @Test void arithmeticNeverSilentlyWrapsAndUsesTheSpecifiedConditionTypes() {
        assertEquals("(8 15 -2 -3 #t #t #t #t #t)",eval("(list (fx+ 3 5) (fx* 3 5) (fx- 3 5) (fx- 3) "
            + "(guard (c ((implementation-restriction-violation? c) #t)) (fx+ (greatest-fixnum) 1)) "
            + "(guard (c ((implementation-restriction-violation? c) #t)) (fx* (least-fixnum) -1)) "
            + "(guard (c ((implementation-restriction-violation? c) #t)) (fx- (least-fixnum))) "
            + "(guard (c ((implementation-restriction-violation? c) #t)) (fx- (least-fixnum) 1)) "
            + "(guard (c ((assertion-violation? c) #t)) (fxdiv 1 0)))"));
    }
    @Test void signedDivisionAndBalancedTiesPreserveTheEquation() {
        assertEquals("((-4 3) (4 3) (-3 -1) (3 -1) (2 -2) (-2 -2))",eval("(list "
            + "(call-with-values (lambda () (fxdiv-and-mod -13 4)) list) "
            + "(call-with-values (lambda () (fxdiv-and-mod -13 -4)) list) "
            + "(call-with-values (lambda () (fxdiv0-and-mod0 -13 4)) list) "
            + "(call-with-values (lambda () (fxdiv0-and-mod0 -13 -4)) list) "
            + "(call-with-values (lambda () (fxdiv0-and-mod0 6 4)) list) "
            + "(call-with-values (lambda () (fxdiv0-and-mod0 6 -4)) list))"));
        assertEquals("(-4 3 -3 -1)",eval("(list (fxdiv -13 4) (fxmod -13 4) (fxdiv0 -13 4) (fxmod0 -13 4))"));
        assertEquals("(0 0 #t)",eval("(list (fxmod (least-fixnum) -1) (fxmod0 (least-fixnum) -1) "
            + "(guard (c ((implementation-restriction-violation? c) #t)) (fxdiv (least-fixnum) -1)))"));
    }
    @Test void carryResultsReconstructArbitraryPrecisionTotals() {
        assertEquals("((-1152921504606846976 1) (1152921504606846975 -1) (0 0))",eval("(list "
            + "(call-with-values (lambda () (fx+/carry (greatest-fixnum) 1 0)) list) "
            + "(call-with-values (lambda () (fx-/carry (least-fixnum) 1 0)) list) "
            + "(call-with-values (lambda () (fx*/carry 3 4 -12)) list))"));
        assertEquals("#t",eval("(define modulus (expt 2 (fixnum-width))) "
            + "(define (check a b c) (let-values (((lo hi) (fx*/carry a b c))) "
            + "(and (fixnum? lo) (fixnum? hi) (= (+ lo (* hi modulus)) (+ (* a b) c))))) "
            + "(and (check (greatest-fixnum) (greatest-fixnum) (greatest-fixnum)) "
            + "(check (least-fixnum) (least-fixnum) (least-fixnum)) "
            + "(check (least-fixnum) (greatest-fixnum) (least-fixnum)))"));
    }
    @Test void bitwiseOperationsIncludeSignBitAndEmptyIdentities() {
        assertEquals("(-1 0 0 -4 3 7 4 5 3 -3 3 2 #t 576460752303423488 -576460752303423489)",eval("(list "
            + "(fxand) (fxior) (fxxor) (fxnot 3) (fxand 7 3) (fxior 3 4) (fxxor 7 3) (fxif 3 5 6) "
            + "(fxbit-count 7) (fxbit-count -4) (fxlength -8) (fxfirst-bit-set -4) (fxbit-set? -1 60) "
            + "(fxcopy-bit 0 59 1) (fxcopy-bit -1 59 0))"));
    }
    @Test void fieldsAndShiftsCheckAllWidthRestrictions() {
        assertEquals("(1 88 5 10 -3 -3)",eval("(list (fxbit-field #b1010010 1 4) "
            + "(fxreverse-bit-field #b1010010 1 4) (fxrotate-bit-field #b1010 0 4 1) "
            + "(fxcopy-bit-field 0 1 4 5) (fxarithmetic-shift -5 -1) (fxarithmetic-shift-right -5 1))"));
        for (String source : new String[]{"(fxcopy-bit 1 60 0)","(fxcopy-bit 0 1 2)","(fxbit-field 1 0 61)",
                "(fxbit-field 1 3 2)","(fxarithmetic-shift 1 61)","(fxarithmetic-shift-left 1 -1)",
                "(fxrotate-bit-field 1 0 4 5)","(fxrotate-bit-field 1 0 0 1)","(fx+ 1 2.0)","(fx<? 3 2 1.0)"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+source+")"),source);
        assertEquals("#t",eval("(guard (c ((implementation-restriction-violation? c) #t)) (fxarithmetic-shift-left 1 60))"));
    }
    @Test void randomArithmeticAgreesWithExactIntegerOperations() {
        Random random = new Random(0x706172726f74L); StringBuilder checks = new StringBuilder("(and ");
        for (int i=0;i<100;i++) {
            long a = random.nextInt(1_000_000)-500_000, b = random.nextInt(1_000_000)-500_000;
            checks.append("(= (fx+ ").append(a).append(' ').append(b).append(") ").append(a+b).append(") ");
            checks.append("(= (fx* ").append(a).append(' ').append(b).append(") ").append(BigInteger.valueOf(a).multiply(BigInteger.valueOf(b))).append(") ");
        }
        assertEquals("#t",eval(checks.append(')').toString()));
    }
}
