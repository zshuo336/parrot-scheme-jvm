package parrot.lang.scheme;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShortestDecimalTest {
    private static final Source.Span SPAN = new Source.Span("shortest-decimal.ss", 0, 0, 1, 1);

    private static String format(double value) { return NumberSyntax.format(new Value.Real(value), 10); }

    @Test void decimalConversionUsesTheFewestSignificantDigitsEvenAtSubnormalBoundaries() {
        assertEquals("1.0E23", format(1e23));
        assertEquals("5.0E-324|1", format(Double.MIN_VALUE));
        assertEquals("1.0E-323|2", format(2 * Double.MIN_VALUE));
        assertEquals("1.7976931348623157E308", format(Double.MAX_VALUE));
        assertEquals("2.2250738585072014E-308", format(Double.MIN_NORMAL));
        assertEquals("-5.0E-324|1", format(-Double.MIN_VALUE));
    }

    @Test void defaultSubnormalWidthsDescribeTheActualBinary64GridIncludingTrailingZeroBits() {
        for (int bit = 0; bit < 52; bit++) {
            for (long fraction : new long[]{1L << bit, (1L << bit) + 1, (1L << (bit + 1)) - 1}) {
                int width = BigInteger.valueOf(fraction).bitLength();
                for (long sign : new long[]{0, Long.MIN_VALUE}) {
                    double number = Double.longBitsToDouble(fraction | sign);
                    String text = format(number);
                    assertTrue(text.endsWith("|" + width), text);
                    verifyShortest(number);
                }
            }
        }
        for (double number : new double[]{0.0, -0.0, Double.MIN_NORMAL, -Double.MIN_NORMAL,
                1.0, Double.MAX_VALUE, Double.POSITIVE_INFINITY, Double.NaN})
            assertFalse(format(number).contains("|"), () -> format(number));
        assertEquals("5.0E-324|53", NumberSyntax.format(new Value.Real(Double.MIN_VALUE), 10, 53));
        assertEquals("1.0E-323|1", NumberSyntax.format(new Value.Real(2 * Double.MIN_VALUE), 10, 1));
    }

    @Test void subnormalShortestDecimalsFollowAnIndependentExactRoundingOracle() {
        SplittableRandom random = new SplittableRandom(0x7375626e6f726dL);
        for (int i = 0; i < 512; i++) {
            long fraction = random.nextLong(1, 1L << 52);
            double number = Double.longBitsToDouble(fraction);
            verifyShortest(number);
            verifyShortest(-number);
            for (int width : new int[]{1, 2, 3, 51, 52}) {
                String text = NumberSyntax.format(new Value.Real(number), 10, width);
                int bar = text.indexOf('|');
                int actualWidth = Integer.parseInt(text.substring(bar + 1));
                verifySubnormalShortest(number, new BigDecimal(text.substring(0, bar)), actualWidth);
            }
        }
    }

    @Test void everySchemePrintingEntryPreservesDefaultSubnormalWidthsAndSignedComponents() {
        try (Engine engine = new Engine()) {
            assertSame(Value.TRUE, engine.evaluate("subnormal-format.ss", "(import (rnrs)) "
                + "(for-all (lambda (n expected) (let* ((text (number->string n)) "
                + "(outputs (map (lambda (printer) (call-with-string-output-port (lambda (p) (printer n p)))) "
                + "(list write display (lambda (n p) (put-datum p n)))))) "
                + "(and (string=? text expected) (eqv? n (string->number text)) "
                + "(for-all (lambda (s) (string=? text s)) outputs)))) "
                + "'(5e-324 -5e-324 1e-323 1e-323-5e-324i 5e-324+inf.0i) "
                + "'(\"5.0E-324|1\" \"-5.0E-324|1\" \"1.0E-323|2\" "
                + "\"1.0E-323|2-5.0E-324|1i\" \"5.0E-324|1+inf.0i\"))").value);
        }
    }

    @Test void zerosAndNonFiniteNumbersKeepTheirSchemeRepresentations() {
        assertEquals("0.0", format(0.0));
        assertEquals("-0.0", format(-0.0));
        assertEquals("+inf.0", format(Double.POSITIVE_INFINITY));
        assertEquals("-inf.0", format(Double.NEGATIVE_INFINITY));
        assertEquals("+nan.0", format(Double.NaN));
    }

    @Test void explicitWidthsMinimizeDecimalDigitsUnderTheSpecifiedBinaryRounding() {
        assertEquals("100.0|1", NumberSyntax.format(new Value.Real(128.0), 10, 1));
        assertEquals("60.0|1", NumberSyntax.format(new Value.Real(64.0), 10, 1));
        assertEquals("20.0|1", NumberSyntax.format(new Value.Real(16.0), 10, 1));
        assertEquals("128.0|53", NumberSyntax.format(new Value.Real(128.0), 10, 53));
        assertEquals("-100.0|1", NumberSyntax.format(new Value.Real(-128.0), 10, 1));
    }

    @Test void writeDisplayAndNumberToStringUseOneDecimalContract() {
        try (Engine engine = new Engine()) {
            assertEquals("(\"1.0E23\" \"1.0E23\" \"1.0E23\" \"100.0|1\")",
                engine.evaluate("format.ss", "(import (rnrs)) (list (number->string 1e23) "
                    + "(call-with-string-output-port (lambda (p) (write 1e23 p))) "
                    + "(call-with-string-output-port (lambda (p) (display 1e23 p))) "
                    + "(number->string 128.0 10 1))").value.toString());
        }
    }

    @Test void binary64ExponentAndNeighbourSamplesHaveNoShorterDecimalInsideTheirRoundingIntervals() {
        for (int exponent = -1074; exponent <= 1023; exponent++) {
            double value = Math.scalb(1.0, exponent);
            verifyShortest(value);
            if (value > Double.MIN_VALUE) verifyShortest(Math.nextDown(value));
            if (value < Double.MAX_VALUE) verifyShortest(Math.nextUp(value));
        }
        SplittableRandom random = new SplittableRandom(0x73686f7274657374L);
        for (int i = 0; i < 2048; i++) {
            double value = Double.longBitsToDouble(random.nextLong());
            if (Double.isFinite(value) && value != 0.0) verifyShortest(value);
        }
    }

    @Test void explicitWidthDecimalsStayInsideTheirBinaryPrecisionIntervalsAndHaveNoShorterCandidate() {
        for (int exponent = -1074; exponent <= 1023; exponent++) {
            double value = Math.scalb(1.0, exponent);
            for (int width : new int[]{1, 2, 3, 52, 53, 54}) {
                String text = NumberSyntax.format(new Value.Real(value), 10, width);
                Value parsed = NumberSyntax.parse(text, 10, SPAN);
                assertEquals(Double.doubleToRawLongBits(value), Double.doubleToRawLongBits(((Value.Real)parsed).value), text);
                // Subnormals undergo another rounding into the binary64 subnormal grid.
                if (width >= 53 || exponent < -1022) continue;
                BigDecimal exact = new BigDecimal(value);
                int quantumExponent = exponent - width + 1;
                BigDecimal quantum = quantumExponent >= 0
                    ? new BigDecimal(java.math.BigInteger.ONE.shiftLeft(quantumExponent))
                    : BigDecimal.ONE.divide(new BigDecimal(java.math.BigInteger.ONE.shiftLeft(-quantumExponent)));
                BigDecimal lower = exact.subtract(quantum.divide(BigDecimal.valueOf(4)));
                BigDecimal upper = exact.add(quantum.divide(BigDecimal.valueOf(2)));
                BigDecimal output = new BigDecimal(text.substring(0, text.indexOf('|'))).stripTrailingZeros();
                boolean upperInclusive = width > 1;
                assertTrue(inside(output, lower, upper, true, upperInclusive), text);
                if (output.precision() == 1) continue;
                for (RoundingMode mode : new RoundingMode[]{RoundingMode.DOWN, RoundingMode.UP}) {
                    BigDecimal shorter = exact.round(new MathContext(output.precision() - 1, mode));
                    assertFalse(inside(shorter, lower, upper, true, upperInclusive), () -> shorter + " is shorter than " + text);
                }
            }
        }
    }

    private static boolean inside(BigDecimal value, BigDecimal lower, BigDecimal upper, boolean lowerInclusive, boolean upperInclusive) {
        int low = value.compareTo(lower), high = value.compareTo(upper);
        return (low > 0 || lowerInclusive && low == 0) && (high < 0 || upperInclusive && high == 0);
    }

    private static void verifyShortest(double number) {
        String text = format(number);
        assertTrue(text.contains("."), text);
        Value parsed = NumberSyntax.parse(text, 10, SPAN);
        assertEquals(Double.doubleToRawLongBits(number), Double.doubleToRawLongBits(((Value.Real) parsed).value), text);
        int bar = text.indexOf('|');
        if (bar >= 0) {
            assertTrue(Math.abs(number) < Double.MIN_NORMAL && number != 0.0, text);
            int width = Integer.parseInt(text.substring(bar + 1));
            long fraction = Double.doubleToRawLongBits(number) & ((1L << 52) - 1);
            assertEquals(BigInteger.valueOf(fraction).bitLength(), width, text);
            verifySubnormalShortest(number, new BigDecimal(text.substring(0, bar)).abs(), width);
            return;
        }
        BigDecimal output = new BigDecimal(text).abs().stripTrailingZeros();
        if (output.precision() == 1) return;
        BigDecimal exact = new BigDecimal(Math.abs(number));
        BigDecimal previous = new BigDecimal(Math.nextDown(Math.abs(number)));
        BigDecimal following = number == Double.MAX_VALUE || number == -Double.MAX_VALUE
            ? exact.add(exact.subtract(previous)) : new BigDecimal(Math.nextUp(Math.abs(number)));
        BigDecimal lower = exact.add(previous).divide(BigDecimal.valueOf(2));
        BigDecimal upper = exact.add(following).divide(BigDecimal.valueOf(2));
        boolean even = (Double.doubleToRawLongBits(number) & 1) == 0;
        for (RoundingMode mode : new RoundingMode[]{RoundingMode.DOWN, RoundingMode.UP}) {
            BigDecimal candidate = exact.round(new MathContext(output.precision() - 1, mode));
            int low = candidate.compareTo(lower), high = candidate.compareTo(upper);
            assertFalse((low > 0 || even && low == 0) && (high < 0 || even && high == 0),
                () -> "Shorter decimal " + candidate + " exists for " + text);
        }
    }

    private static BigDecimal powerOfTwo(int exponent) {
        return exponent >= 0 ? new BigDecimal(BigInteger.ONE.shiftLeft(exponent))
            : BigDecimal.ONE.divide(new BigDecimal(BigInteger.ONE.shiftLeft(-exponent)));
    }

    private static boolean subnormalOracleMatches(BigDecimal decimal, double number, int width) {
        BigDecimal units = decimal.abs().multiply(powerOfTwo(1074));
        if (units.signum() == 0) return false;
        int exponent = units.toBigInteger().bitLength() - 1;
        while (units.compareTo(powerOfTwo(exponent)) < 0) exponent--;
        while (units.compareTo(powerOfTwo(exponent + 1)) >= 0) exponent++;
        BigDecimal quantum = powerOfTwo(exponent - width + 1);
        // First round the decimal to p binary bits, then to the binary64 subnormal grid.
        BigDecimal rounded = units.divide(quantum, 0, RoundingMode.HALF_EVEN).multiply(quantum);
        BigInteger grid = rounded.setScale(0, RoundingMode.HALF_EVEN).toBigIntegerExact();
        long expected = Double.doubleToRawLongBits(number) & ((1L << 52) - 1);
        return grid.equals(BigInteger.valueOf(expected));
    }

    private static void verifySubnormalShortest(double number, BigDecimal output, int width) {
        assertTrue(subnormalOracleMatches(output, number, width), () -> output + "|" + width);
        BigDecimal normalized = output.abs().stripTrailingZeros();
        if (normalized.precision() == 1) return;
        BigDecimal exact = new BigDecimal(Math.abs(number));
        for (RoundingMode mode : new RoundingMode[]{RoundingMode.DOWN, RoundingMode.UP}) {
            BigDecimal shorter = exact.round(new MathContext(normalized.precision() - 1, mode));
            assertFalse(subnormalOracleMatches(shorter, number, width),
                () -> "Shorter subnormal decimal " + shorter + " exists at width " + width);
        }
    }
}
