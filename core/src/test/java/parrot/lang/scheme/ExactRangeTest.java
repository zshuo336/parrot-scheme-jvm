package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExactRangeTest {
    private static String run(Engine engine, String expression) {
        return Engine.write(engine.evaluate("exact-range.sps", "(import (rnrs) (rnrs eval)) " + expression).value);
    }

    @Test void sourceStringPortAndEvalReadTheSameWideBinaryInteger() {
        String literal = "#b1" + "0".repeat(69_999) + "1";
        BigInteger expected = BigInteger.ONE.shiftLeft(70_000).add(BigInteger.ONE);
        try (Engine engine = new Engine()) {
            assertEquals(expected, ((Value.Int)engine.evaluate("wide.sps", literal).value).value);
            String size = "(define text (string-append \"#b1\" (make-string 69999 #\\0) \"1\")) ";
            assertEquals("(#t #t #t)", run(engine, size
                + "(define (valid? n) (and (= 70001 (bitwise-length n)) (= 2 (bitwise-bit-count n)))) "
                + "(list (valid? (string->number text)) (valid? (read (open-string-input-port text))) "
                + "(valid? (eval (string->number text) (environment '(rnrs)))))"));
        }
    }

    @Test void widePowerAndItsReciprocalKeepTheMathematicalValue() {
        try (Engine engine = new Engine()) {
            String checks = "(let ((z (expt 2 75000)) (q (expt 2 -75000))) "
                + "(list (exact? q) (= (numerator q) 1) (= z (denominator q)) "
                + "(= z (bitwise-arithmetic-shift-left 1 75000)) (= (* z q) 1)))";
            assertEquals("(#t #t #t #t #t)", run(engine, checks));
        }
    }

    @Test void shiftStorageIsChargedBeforeMaterializationAndTheNextEvaluationCanRun() {
        ResourceLimits limits = new ResourceLimits(4L << 20, 1L << 20, 0);
        try (Engine small = new Engine(text -> {}, Map.of(), List.of(), limits);
             Engine ordinary = new Engine()) {
            String code = "(guard (c (else 'caught)) (bitwise-length (bitwise-arithmetic-shift-left 1 16000000)))";
            assertEquals("resource", assertThrows(Source.Error.class, () -> run(small, code)).code);
            assertEquals("16000001", run(ordinary, code));
            assertEquals("42", run(small, "(+ 40 2)"));
        }
    }
}
