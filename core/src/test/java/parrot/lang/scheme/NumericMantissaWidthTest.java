package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NumericMantissaWidthTest {
    private static void result(String text, String expected) {
        Value value = new Reader("mantissa.ss", text).readNext().orElseThrow().toValue(true);
        assertEquals(expected, value.toString(), text);
        try (Engine engine = new Engine()) {
            assertEquals(expected, engine.evaluate("mantissa-number.ss", "(import (rnrs)) (string->number "
                + new Value.Str(text, false) + ")").value.toString(), text);
            for (boolean custom : List.of(false, true)) {
                String p = "(open-string-input-port " + new Value.Str(text, false) + ")";
                if (custom) p = "(let ((source " + p + ")) (make-custom-textual-input-port \"mantissa\" "
                    + "(lambda (b s n) (let ((k (get-string-n! source b s n))) (if (eof-object? k) 0 k))) #f #f #f))";
                assertEquals(expected, engine.evaluate("mantissa-port.ss", "(import (rnrs)) (read " + p + ")").value.toString(), text);
            }
        }
    }
    @Test void requestedBitsRoundToNearestWithEvenMidpoints() {
        for (String[] entry : new String[][]{{"1.1|1", "1.0"}, {"1.1|2", "1.0"}, {"1.25|2", "1.0"},
                {"1.75|2", "2.0"}, {"7|2", "8.0"}, {"3|2", "3.0"}, {"0.75|1", "1.0"},
                {"-1.25|2", "-1.0"}, {"-1.75|2", "-2.0"}, {"#i1.1|1", "1.0"}, {"1.1S0|2", "1.0"}})
            result(entry[0], entry[1]);
    }
    @Test void decimalInputIsNotRoundedToDoubleBeforeTheRequestedWidth() {
        result("1.25000000000000001|2", "1.5");
        result("1.24999999999999999|2", "1.0");
        result("-1.25000000000000001|2", "-1.5");
        result("-1.24999999999999999|2", "-1.0");
    }
    @Test void exactPrefixAppliesToTheRoundedBinaryValue() {
        result("#e1.1|1", "1");
        result("#e1.1|2", "1");
        result("#e1.1|53", "2476979795053773/2251799813685248");
        result("#e1.1|54", "9907919180215091/9007199254740992");
        result("#e1.25000000000000001|2", "3/2");
        result("#e1.1", "11/10");
    }
    @Test void zeroWidthAndUnderflowPreserveTheSignOfInexactZero() {
        result("1.0|0", "0.0");
        result("-1.0|0", "-0.0");
        result("-0.0|1", "-0.0");
        result("#e1.1|0", "0");
        result("3e-324|1", "0.0");
        result("-3e-324|1", "-0.0");
        result("1e999999|0", "0.0");
    }
    @Test void exactRoundingDoesNotOverflowOrUnderflowThroughDouble() {
        BigInteger scale = BigInteger.ONE.shiftLeft(1329);
        result("#e1e400|1", scale.toString());
        result("#e1e-400|1", "1/" + scale);
        result("#e-1e-400|1", "-1/" + scale);
        result("#e1.5|1000", "3/2");
    }
    @Test void exponentExtremesAndLargestAvailableInexactPrecisionRemainUsable() {
        result("1e308|1", Double.toString(Math.scalb(1.0, 1023)));
        result("1e999999|1", "+inf.0");
        result("-1e-999999|1", "-0.0");
        result("1.1|54", "1.1");
        result("1.1|1000", "1.1");
    }
    @Test void complexComponentsEachHonorTheirWidthAndShareExactness() {
        result("1.1|1+1.75|2i", "1.0+2.0i");
        result("#e1.1|1+1.75|2i", "1+2i");
        result("#e+1.1|2i", "0+1i");
        result("1.5|2+0.0|0i", "1.5+0.0i");
    }
    @Test void widthAndExactExponentStillHaveResourceLimits() {
        for (String text : List.of("#e1.1|18446744073709551616", "#e1e3000000000|1"))
            assertEquals("restriction", assertThrows(Source.Error.class,
                () -> new Reader("mantissa-limit.ss", text).readAll()).code, text);
    }
}
