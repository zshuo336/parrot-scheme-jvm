package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NumericRepresentationTest {
    private static Value evaluate(String expression) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("numeric-representation.ss", "(import (rnrs)) " + expression).value;
        }
    }
    private static String text(String expression) { return ((Value.Str) evaluate(expression)).text(); }
    @Test void precisionIsExplicitAndIsTheLeastWidthThatPreservesTheValue() {
        assertEquals("1.0|1", text("(number->string 1.0 10 1)"));
        assertEquals("1.5|2", text("(number->string 1.5 10 1)"));
        assertEquals("1.1|52", text("(number->string 1.1 10 1)"));
        assertEquals("1.5|54", text("(number->string 1.5 10 54)"));
        assertEquals("-0.0|1", text("(number->string -0.0 10 1)"));
        assertEquals("1.0|1+1.5|2i", text("(number->string 1.0+1.5i 10 1)"));
        assertEquals("1.0|1+inf.0i", text("(number->string 1.0+inf.0i 10 1)"));
        assertEquals("+inf.0", text("(number->string +inf.0 10 1)"));
        assertEquals("+nan.0", text("(number->string +nan.0 10 1)"));
    }
    @Test void precisionRequiresAnInexactNumberADecimalRadixAndAPositiveExactInteger() {
        for (String expression : List.of("(number->string 1 10 1)", "(number->string 1/2 10 1)",
                "(number->string 1+2i 10 1)", "(number->string 1.0 16 1)", "(number->string 1.0 10 0)",
                "(number->string 1.0 10 -1)", "(number->string 1.0 10 1.0)"))
            assertSame(Value.TRUE, evaluate("(guard (c ((assertion-violation? c) #t)) " + expression + " #f)"), expression);
    }
    @Test void allRadicesRoundTripFiniteInexactRealsAndComplexNumbers() {
        assertSame(Value.TRUE, evaluate("(for-all (lambda (radix) (for-all (lambda (n) "
            + "(eqv? n (string->number (number->string n radix) radix))) "
            + "'(0.0 -0.0 0.5 -1.25 1.1 1e23 1e308 4.9e-324 -4.9e-324 1.5-0.0i -0.0+2.25i 1e200+1e-200i))) '(2 8 10 16))"));
        assertEquals("#i1/2", text("(number->string 0.5 16)"));
        assertEquals("#i-0", text("(number->string -0.0 2)"));
        assertEquals("#i3/2-0i", text("(number->string 1.5-0.0i 16)"));
    }
    @Test void allRadicesRoundTripNonFiniteComponentsWithoutANaNIdentityAssumption() {
        assertSame(Value.TRUE, evaluate("(define (same a b) (if (nan? a) (nan? b) (eqv? a b))) "
            + "(for-all (lambda (radix) (for-all (lambda (n) "
            + "(let ((back (string->number (number->string n radix) radix))) "
            + "(and (same (real-part n) (real-part back)) (same (imag-part n) (imag-part back))))) "
            + "'(+inf.0 -inf.0 +nan.0 1.5+inf.0i +inf.0-0.0i -0.0+nan.0i))) '(2 8 10 16))"));
    }
    @Test void numberToStringPreservesNanSignAndReportsUnrepresentablePayloads() {
        String setup = "(define (from-bits bits) (let ((bytes (make-bytevector 8))) "
            + "(bytevector-u64-set! bytes 0 bits (endianness big)) "
            + "(bytevector-ieee-double-ref bytes 0 (endianness big)))) "
            + "(define (check bits expected) (let ((n (from-bits bits))) "
            + "(for-all (lambda (value) (for-all (lambda (args) "
            + "(eq? expected (guard (c ((implementation-restriction-violation? c) 'restriction)) "
            + "(eqv? value (string->number (apply number->string value args) (if (null? args) 10 (car args))))))) "
            + "'(() (2) (8) (10) (16) (10 9)))) "
            + "(list n (make-rectangular n -2.5) (make-rectangular 1.5 n))))) ";
        assertSame(Value.TRUE, evaluate(setup
            + "(and (check #x7ff8000000000000 #t) (check #xfff8000000000000 #t) "
            + "(check #x7ff8000000000001 'restriction) (check #xfff8000000000007 'restriction) "
            + "(check #x7ff0000000000001 'restriction))"));
    }
    @Test void requestedPrecisionPreservesValuesAtBothDoubleExponentBoundaries() {
        assertSame(Value.TRUE, evaluate("(for-all (lambda (p) (for-all (lambda (n) "
            + "(eqv? n (string->number (number->string n 10 p)))) "
            + "'(0.0 -0.0 1.1 1.5 1e308 4.9e-324 1.5e-323 -1.5e-323 2.2250738585072014e-308))) '(1 2 3 52 53 54 1000))"));
    }
    @Test void inexactIntegerAndFractionSyntaxRetainsNegativeZero() {
        for (String prefix : List.of("#i", "#i#b", "#i#o", "#i#d", "#i#x")) {
            for (String zero : List.of("-0", "-00", "-0/1")) {
                String number = prefix + zero;
                assertEquals("-0.0", new Reader("zero.ss", number).readNext().orElseThrow().toValue(true).toString(), number);
                assertEquals("-0.0", evaluate("(string->number " + new Value.Str(number, false) + ")").toString(), number);
            }
        }
    }
    @Test void exactPolarSyntaxNeverSilentlyProducesAnInexactResult() {
        for (String number : List.of("#e1@1", "#e1.0@1", "#e1@1.1|2")) {
            assertEquals("reader", assertThrows(Source.Error.class, () -> new Reader("polar.ss", number).readAll()).code, number);
            assertSame(Value.FALSE, evaluate("(string->number " + new Value.Str(number, false) + ")"), number);
        }
        for (String number : List.of("#e0@1", "#e0.0@-1"))
            assertEquals("0", evaluate("(string->number " + new Value.Str(number, false) + ")").toString(), number);
        assertEquals("3/2", evaluate("(string->number \"#e1.5@0\")").toString());
    }
    @Test void zeroDenominatorsRemainInvalidEvenWithAnInexactPrefix() {
        for (String number : List.of("1/0", "#i1/0", "#i0/0", "#i#x-f/0", "#i1/0+1i")) {
            assertEquals("reader", assertThrows(Source.Error.class, () -> new Reader("denominator.ss", number).readAll()).code, number);
            assertSame(Value.FALSE, evaluate("(string->number " + new Value.Str(number, false) + ")"), number);
        }
    }
    @Test void seededBinary64ValuesRoundTripAcrossRadicesAndExplicitWidths() {
        java.util.SplittableRandom random = new java.util.SplittableRandom(0x726e7273L);
        Source.Span span = new Source.Span("generated-number.ss", 0, 0, 1, 1);
        for (int i = 0; i < 256; i++) {
            double number = Double.longBitsToDouble(random.nextLong());
            if (!Double.isFinite(number)) continue;
            Value value = new Value.Real(number);
            for (int radix : new int[]{2, 8, 10, 16}) {
                String text = NumberSyntax.format(value, radix);
                Value parsed = NumberSyntax.parse(text, radix, span);
                assertInstanceOf(Value.Real.class, parsed, text);
                assertEquals(Double.doubleToRawLongBits(number), Double.doubleToRawLongBits(((Value.Real) parsed).value), text);
            }
            for (int width : new int[]{1, 2, 52, 53, 54}) {
                String text = NumberSyntax.format(value, 10, width);
                Value parsed = NumberSyntax.parse(text, 10, span);
                assertEquals(Double.doubleToRawLongBits(number), Double.doubleToRawLongBits(((Value.Real) parsed).value), text);
            }
        }
    }
}
