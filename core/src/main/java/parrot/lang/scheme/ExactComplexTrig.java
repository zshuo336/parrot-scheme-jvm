package parrot.lang.scheme;


/** Circular functions of exact complex operands, with independent component scaling. */
final class ExactComplexTrig {
    private static final Value.Int ZERO = new Value.Int(0);
    // floor(ln(2) * 2^128) / 2^128 for cancellation-free exponential reduction.

    private ExactComplexTrig() {}

    static Value evaluate(String op, Value.Cpx z, Source.Span span) {
        boolean exp = op.equals("exp");
        ReducedAngle phase = ReducedAngle.of(exp ? z.imaginary : z.real, span);
        if (exp) return exponential(z.real, phase);
        Value sin = coefficient(phase, false), cos = coefficient(phase, true);

        Value y = z.imaginary;
        int sign = Primitives.numerator(y).signum();
        Value absY = sign < 0 ? negate(y) : y;
        double magnitude = Primitives.real(absY);
        boolean cosine = op.equals("cos");
        if (op.equals("tan")) return tangent(sin, cos, y, absY);

        Value realFactor = cosine ? cos : sin;
        Value imaginaryFactor = cosine ? sin : cos;
        double real, imaginary;
        if (magnitude <= 1.0) {
            real = NumericLibrary.multiplyApproximation(StrictMath.cosh(magnitude), realFactor);
            imaginary = Primitives.real(product(sinhSmall(absY), imaginaryFactor));
        } else {
            // exp(t)/2 * (1 +/- exp(-2t)) keeps finite components even when exp(t) overflows.
            double correction = StrictMath.exp(-2 * magnitude);
            real = expTimes(absY, product(realFactor, Primitives.exactReal(1 + correction)), -1);
            imaginary = expTimes(absY, product(imaginaryFactor, Primitives.exactReal(1 - correction)), -1);
        }
        return pair(real, (sign < 0) != cosine ? -imaginary : imaginary);
    }

    private static Value tangent(Value sin, Value cos, Value y, Value absY) {
        double t = Primitives.real(absY);
        Value sc = product(sin, cos);
        if (t > 1) {
            // Multiply the numerator and denominator by 4 exp(-2|y|).
            // Keep the exact exponent through reduction, even when q itself underflows.
            Value decay = NumericLibrary.scaleExact(negate(absY), 1);
            double q = StrictMath.exp(-2 * t);
            double c = Primitives.real(cos);
            double denominator = (1 - q) * (1 - q) + 4 * q * c * c;
            Value factor = Primitives.exactCalculation(sc, Primitives.exactReal(denominator), '/');
            double imaginary = (1 - q * q) / denominator;
            return pair(expTimes(decay, factor, 2), Math.copySign(imaginary, Primitives.numerator(y).signum()));
        }
        Value sh = sinhSmall(y);
        Value denominator = Primitives.exactCalculation(product(cos, cos), product(sh, sh), '+');
        // tan(x+iy) = (sin(x)cos(x) + i sinh(y)cosh(y)) / (cos(x)^2 + sinh(y)^2).
        // Exact temporaries avoid both a vanishing denominator and an overflowing reciprocal near a pole.
        Value im = product(sh, Primitives.exactReal(StrictMath.cosh(t)));
        return pair(Primitives.real(Primitives.exactCalculation(sc, denominator, '/')),
                Primitives.real(Primitives.exactCalculation(im, denominator, '/')));
    }

    private static Value sinhSmall(Value y) {
        double rounded = Primitives.real(y);
        return Math.abs(rounded) < 0x1.0p-30 ? y : Primitives.exactReal(StrictMath.sinh(rounded));
    }

    private static Value coefficient(ReducedAngle phase, boolean cosine) {
        Value tiny = phase.tinySine(cosine);
        return tiny == null ? Primitives.exactReal(phase.component(cosine)) : tiny;
    }

    static Value exponential(Value growth, ReducedAngle phase) {
        return pair(expTimes(growth, coefficient(phase, true), 0),
                expTimes(growth, coefficient(phase, false), 0));
    }

    private static double expTimes(Value growth, Value factor, int binaryShift) {
        int sign = Primitives.numerator(factor).signum();
        if (sign == 0) return 0.0;
        double x = Primitives.real(growth);
        double estimate = x + (NumericLibrary.scaleExponent(factor) + binaryShift) * StrictMath.log(2);
        if (estimate > 800) return Math.copySign(Double.POSITIVE_INFINITY, sign);
        if (estimate < -800) return Math.copySign(0.0, sign);
        int k = (int) StrictMath.rint(x / StrictMath.log(2));
        Value residual = Primitives.exactCalculation(growth, product(new Value.Int(k), NumericLibrary.LN2), '-');
        Value scaled = NumericLibrary.scaleExact(factor, k + binaryShift);
        return NumericLibrary.multiplyApproximation(StrictMath.exp(Primitives.real(residual)), scaled);
    }

    private static Value negate(Value v) { return Primitives.exactCalculation(ZERO, v, '-'); }
    private static Value product(Value a, Value b) { return NumericLibrary.multiplyExact(a, b); }
    private static Value pair(double re, double im) {
        return Value.rectangular(new Value.Real(re), new Value.Real(im));
    }
}
