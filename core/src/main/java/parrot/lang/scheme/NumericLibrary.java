package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class NumericLibrary {
    // ln(2) 的 128 位二进制定点近似用于缩放前的对数和指数运算。
    static final Value LN2 = Value.rational(new BigInteger("b17217f7d1cf79abc9e3b39803f2f6af", 16),
            BigInteger.ONE.shiftLeft(128));
    // floor(atan(1/2) * 2^128) / 2^128，按反正切差角公式缩小余项。
    private static final Value ATAN_HALF = Value.rational(new BigInteger("76b19c1586ed3da2b7f222f65e1d4681", 16),
            BigInteger.ONE.shiftLeft(128));
    private NumericLibrary() {}
    private static Value real(Value value, Source.Span span) {
        if (!Primitives.number(value)) throw new Source.Error("type", "Expected real number", span);
        return value;
    }
    private static Value exact(Value value, Source.Span span) {
        real(value, span);
        return Primitives.exact(value) ? value : Primitives.exactReal(Primitives.real(value));
    }
    private static Value round(Value value, String mode, Source.Span span) {
        real(value, span);
        if (value instanceof Value.Real) {
            double n = ((Value.Real) value).value;
            return new Value.Real(mode.equals("floor") ? Math.floor(n) : mode.equals("ceiling") ? Math.ceil(n)
                : mode.equals("round") ? Math.rint(n) : n < 0 ? Math.ceil(n) : Math.floor(n));
        }
        BigInteger n = Primitives.numerator(value), d = Primitives.denominator(value);
        BigInteger[] qr = n.divideAndRemainder(d); BigInteger q = qr[0], r = qr[1];
        if (mode.equals("floor") && r.signum() < 0) q = q.subtract(BigInteger.ONE);
        if (mode.equals("ceiling") && r.signum() > 0) q = q.add(BigInteger.ONE);
        if (mode.equals("round")) {
            int c = r.abs().shiftLeft(1).compareTo(d);
            if (c > 0 || c == 0 && q.testBit(0)) q = q.add(BigInteger.valueOf(n.signum()));
        }
        return new Value.Int(q);
    }
    static List<Value> division(Value x, Value y, boolean balanced, Source.Span span) {
        real(x,span); real(y,span);
        boolean zeroDivisor = ComplexNumbers.zero(y);
        if (zeroDivisor && Primitives.exact(x) && Primitives.exact(y))
            throw new Source.Error("assertion","Exact integer division requires a nonzero divisor",span);
        if (zeroDivisor || x instanceof Value.Real && !Double.isFinite(Primitives.real(x))
                || y instanceof Value.Real && !Double.isFinite(Primitives.real(y)))
            return List.of(new Value.Real(Double.NaN),new Value.Real(Double.NaN));
        Value a = exact(x, span), b = exact(y, span);
        // Lift both inputs to a common denominator. Only returned Scheme values have the public size limit.
        BigInteger left = Primitives.numerator(a), right = Primitives.numerator(b);
        BigInteger leftDen = Primitives.denominator(a), rightDen = Primitives.denominator(b);
        RuntimeCosts.integers(left, right, leftDen, rightDen);
        BigInteger gcd = leftDen.gcd(rightDen);
        BigInteger leftScale = rightDen.divide(gcd);
        BigInteger dividend = left.multiply(leftScale);
        BigInteger divisor = right.abs().multiply(leftDen.divide(gcd));
        RuntimeCosts.integers(dividend, divisor);
        BigInteger[] qr = dividend.divideAndRemainder(divisor);
        BigInteger quotient = qr[0], remainder = qr[1];
        if (remainder.signum() < 0) {
            quotient = quotient.subtract(BigInteger.ONE);
            remainder = remainder.add(divisor);
        }
        if (balanced && remainder.shiftLeft(1).compareTo(divisor) >= 0) {
            quotient = quotient.add(BigInteger.ONE);
            remainder = remainder.subtract(divisor);
        }
        Value q = new Value.Int(right.signum() < 0 ? quotient.negate() : quotient);
        Value r = remainder.signum() == 0 ? new Value.Int(0) : Value.rational(remainder, leftDen.multiply(leftScale));
        if (!Primitives.exact(x) || !Primitives.exact(y)) return List.of(new Value.Real(Primitives.real(q)), new Value.Real(Primitives.real(r)));
        return List.of(q, r);
    }
    static void install(Map<String, Value.Procedure> bindings) {
        bindings.put("rationalize",new Primitives.Native(2,2,(a,s) -> rationalize(a.get(0),a.get(1),s)));
        for (String mode : List.of("floor", "ceiling", "truncate", "round"))
            bindings.put(mode, new Primitives.Native(1, 1, (a,s) -> round(a.get(0), mode, s)));
        for (String mode : List.of("div", "mod", "div0", "mod0"))
            bindings.put(mode, new Primitives.Native(2, 2, (a,s) -> Primitives.bounded(
                division(a.get(0), a.get(1), mode.endsWith("0"), s).get(mode.startsWith("div") ? 0 : 1), s)));
        for (String mode : List.of("div-and-mod", "div0-and-mod0"))
            bindings.put(mode, new Primitives.Multiple(2, (a,s) -> {
                List<Value> results = division(a.get(0), a.get(1), mode.startsWith("div0"), s);
                for (Value result : results) Primitives.bounded(result,s);
                return results;
            }));
        bindings.put("exact-integer-sqrt", new Primitives.Multiple(1, (a,s) -> {
            BigInteger n = Primitives.integer(a.get(0), s);
            if (n.signum() < 0) throw new Source.Error("assertion", "Expected nonnegative exact integer", s);
            RuntimeCosts.integers(n);
            BigInteger root = n.sqrt(); return List.of(new Value.Int(root), new Value.Int(n.subtract(root.multiply(root))));
        }));
        for (String mode : List.of("min", "max")) bindings.put(mode, new Primitives.Native(1, Integer.MAX_VALUE, (a,s) -> {
            // A NaN result does not waive the type checks on later arguments.
            for (Value value : a) real(value,s);
            Value selected = a.get(0); boolean inexact = false;
            for (Value value : a) {
                inexact |= !Primitives.exact(value);
                if (value instanceof Value.Real && Double.isNaN(((Value.Real) value).value)) return value;
                int c = Primitives.compare(value, selected);
                if (mode.equals("min") ? c < 0 : c > 0) selected = value;
            }
            return inexact ? new Value.Real(Primitives.real(selected)) : selected;
        }));
        bindings.put("expt", new Primitives.Native(2, 2, (a,s) -> {
            Value base = real(a.get(0), s), power = real(a.get(1), s);
            if (Primitives.exact(base) && power instanceof Value.Int)
                return exactIntegerPower(base, ((Value.Int) power).value, s);
            if (base instanceof Value.Real && power instanceof Value.Int) {
                double x = ((Value.Real)base).value;
                double magnitude = Math.abs(x);
                if (magnitude != 1.0) magnitude = Math.pow(magnitude, Primitives.real(power));
                // The sign depends on the exact exponent, including bits that binary64 cannot represent.
                boolean negate = x < 0.0 && ((Value.Int)power).value.testBit(0);
                return new Value.Real(negate ? -magnitude : magnitude);
            }
            if (Primitives.compare(base, new Value.Int(0)) < 0 && Math.rint(Primitives.real(power)) != Primitives.real(power))
                throw new Source.Error("unsupported", "Complex exponentiation is not implemented yet", s);
            return new Value.Real(Math.pow(Primitives.real(base), Primitives.real(power)));
        }));
        for (String mode : List.of("exp", "log", "sin", "cos", "tan", "asin", "acos", "atan", "sqrt"))
            bindings.put(mode, new Primitives.Native(1, mode.equals("atan") || mode.equals("log") ? 2 : 1, (a,s) -> {
                Value input = real(a.get(0), s);
                if (Primitives.exact(input) && (mode.equals("sin") || mode.equals("cos") || mode.equals("tan"))) {
                    ReducedAngle angle = ReducedAngle.of(input, s);
                    return new Value.Real(mode.equals("tan") ? angle.tangent() : angle.component(mode.equals("cos")));
                }
                double x = Primitives.real(input);
                if (mode.equals("asin") || mode.equals("acos")) return inverseCircular(input, x, mode.equals("acos"));
                int sign = Primitives.exact(a.get(0)) ? Primitives.numerator(a.get(0)).signum() : Double.compare(x, 0);
                if ((mode.equals("sqrt") || mode.equals("log")) && sign < 0 && (Primitives.exact(a.get(0)) || x != 0))
                    throw new Source.Error("unsupported", "Complex transcendental result is not implemented yet", s);
                if (a.size() == 2) {
                    Value second = real(a.get(1), s);
                    if (mode.equals("atan")) return new Value.Real(atan2(input, second));
                    Value top = logForDivision(input), bottom = logForDivision(second);
                    if (Primitives.exact(top) && Primitives.exact(bottom))
                        return new Value.Real(Primitives.real(Primitives.exactCalculation(top, bottom, '/')));
                    return Primitives.calculate(top, bottom, '/', s);
                }
                if (mode.equals("sqrt") && Primitives.exact(a.get(0)) && x >= 0) {
                    BigInteger n = Primitives.numerator(a.get(0)), d = Primitives.denominator(a.get(0));
                    RuntimeCosts.integers(n, d);
                    BigInteger rn = n.sqrt(), rd = d.sqrt();
                    if (rn.multiply(rn).equals(n) && rd.multiply(rd).equals(d)) return Value.rational(rn, rd);
                    // Keep the input near unity until after sqrt; its result may fit even when the input does not.
                    return new Value.Real(scaledSqrt(input));
                }
                return new Value.Real(mode.equals("exp") ? Math.exp(x) : mode.equals("log") ? logPositive(a.get(0))
                    : mode.equals("sin") ? Math.sin(x) : mode.equals("cos") ? Math.cos(x) : mode.equals("tan") ? Math.tan(x)
                    : mode.equals("atan") ? Math.atan(x) : Math.sqrt(x));
            }));
        bitwise(bindings);
    }
    static Value exactIntegerPower(Value base, BigInteger power, Source.Span span) {
        BigInteger magnitude = power.abs();
        // For a reduced Gaussian fraction A/B let H=max(norm(A),norm(B)).
        // H(z^k)=H(z)^|k|, including reciprocals. Two rational coordinates
        // of at most b bits yield H <= 2^(4b+1) by clearing their denominators.
        // Each reduced coordinate of an intermediate power has numerator and
        // denominator at most H: multiply A by conjugate(B) over norm(B).
        int resultBits = Primitives.exactBitLimit();
        long exponentLimit = base instanceof Value.Cpx ? 4L * resultBits + 1 : resultBits;
        if (magnitude.compareTo(BigInteger.valueOf(exponentLimit)) > 0) {
            Value axis = base;
            if (base instanceof Value.Cpx && ComplexNumbers.zero(ComplexNumbers.realPart(base)))
                axis = ComplexNumbers.imaginaryPart(base);
            if (!(axis instanceof Value.Int) || !((Value.Int) axis).value.abs().equals(BigInteger.ONE))
                throw new Source.Error("restriction", "Exact power exceeds the supported result size", span);
            magnitude = magnitude.and(BigInteger.valueOf(3));
        }
        Value one = new Value.Int(1);
        if (magnitude.signum() == 0) return one;
        Value result = one;
        Value factor = power.signum() < 0 ? ComplexNumbers.exactCartesian(one, base, '/') : base;
        for (int bit = 0; bit < magnitude.bitLength(); bit++) {
            RuntimeChecks.check();
            if (magnitude.testBit(bit))
                result = result == one ? factor
                    : Primitives.bounded(ComplexNumbers.exactCartesian(result, factor, '*'), span, exponentLimit + 1);
            if (bit + 1 < magnitude.bitLength())
                factor = Primitives.bounded(ComplexNumbers.exactCartesian(factor, factor, '*'), span, exponentLimit + 1);
        }
        return Primitives.bounded(result, span);
    }

    private static double scaledSqrt(Value positive) {
        int shift = (Primitives.numerator(positive).bitLength() - Primitives.denominator(positive).bitLength()) & ~1;
        double scaled = Primitives.real(scaleExact(positive, -shift));
        return Math.scalb(StrictMath.sqrt(scaled), shift / 2);
    }

    private static Value inverseCircular(Value input, double x, boolean cosine) {
        double abs = Math.abs(x);
        double height;
        if (Primitives.exact(input) && abs >= 0.5 && abs <= 2.0) {
            BigInteger n = Primitives.numerator(input).abs(), d = Primitives.denominator(input);
            RuntimeCosts.integers(n, d);
            BigInteger offset = n.subtract(d);
            if (offset.signum() == 0) return new Value.Real(cosine ? StrictMath.acos(x) : StrictMath.asin(x));
            Value delta = Value.rational(offset.abs(), d);
            double distance = Primitives.real(delta);
            // Retain the distance from the branch point even if x rounds to +/-1.
            double root = scaledSqrt(scaleExact(delta, 1));
            if (offset.signum() < 0) {
                double theta = StrictMath.atan2(root * StrictMath.sqrt(1.0 - distance / 2), abs);
                return new Value.Real(cosine ? (x > 0 ? theta : Math.PI - theta) : Math.copySign(Math.PI / 2 - theta, x));
            }
            height = StrictMath.log1p(distance + root * StrictMath.sqrt(1.0 + distance / 2));
        } else if (abs > 1.0) {
            double inv = 1 / abs;
            double log = Primitives.exact(input)
                ? logPositive(Value.rational(Primitives.numerator(input).abs(), Primitives.denominator(input)))
                : StrictMath.log(abs);
            if (abs < 2.0) {
                double delta = abs - 1;
                height = StrictMath.log1p(delta + StrictMath.sqrt(delta * (abs + 1)));
            } else {
                height = log + StrictMath.log1p(StrictMath.sqrt((1 - inv) * (1 + inv)));
            }
        } else {
            return new Value.Real(cosine ? StrictMath.acos(x) : StrictMath.asin(x));
        }
        // R6RS 11.7.3.2 uses the principal sqrt of 1-x^2 for a real argument.
        double real = cosine ? (x > 0 ? 0.0 : Math.PI) : Math.copySign(Math.PI / 2, x);
        return Value.rectangular(new Value.Real(real), new Value.Real(Math.copySign(height, cosine ? x : -x)));
    }

    private static Value logForDivision(Value value) {
        double logarithm = logPositive(value);
        if (Primitives.exact(value) && Math.abs(logarithm) < Double.MIN_NORMAL) {
            BigInteger d = Primitives.denominator(value);
            BigInteger difference = Primitives.numerator(value).subtract(d);
            // For subnormal x, the relative correction in log(1+x)/x is below binary64
            // precision. Keep x as a ratio so that division precedes subnormal rounding.
            if (difference.signum() != 0) return Value.rational(difference, d);
        }
        return new Value.Real(logarithm);
    }
    static double logPositive(Value value) {
        if (!Primitives.exact(value) || Primitives.numerator(value).signum() == 0) return StrictMath.log(Primitives.real(value));
        BigInteger n = Primitives.numerator(value), d = Primitives.denominator(value);
        if (n.signum() < 0) return Double.NaN;
        // Subtract exactly before rounding so ratios close to one retain their significant difference.
        if (n.shiftLeft(1).compareTo(d) >= 0 && n.compareTo(d.shiftLeft(1)) <= 0)
            return StrictMath.log1p(Primitives.real(Value.rational(n.subtract(d), d)));
        int shift = n.bitLength() - d.bitLength();
        Value scaled = scaleExact(value, -shift);
        return StrictMath.log(Primitives.real(scaled)) + shift * StrictMath.log(2.0);
    }
    static Value multiplyExact(Value left, Value right) {
        RuntimeCosts.integers(Primitives.numerator(left), Primitives.denominator(left),
            Primitives.numerator(right), Primitives.denominator(right));
        return Value.rational(Primitives.numerator(left).multiply(Primitives.numerator(right)),
            Primitives.denominator(left).multiply(Primitives.denominator(right)));
    }
    static double multiplyApproximation(double approximation, Value exactMultiplier) {
        return Primitives.real(multiplyExact(Primitives.exactReal(approximation), exactMultiplier));
    }
    static double logProduct(Value positive, Value exactMultiplier) {
        return Primitives.real(unroundedLogProduct(positive,exactMultiplier));
    }
    static Value unroundedLogProduct(Value positive, Value exactMultiplier) {
        BigInteger n=Primitives.numerator(positive), d=Primitives.denominator(positive);
        if (n.shiftLeft(1).compareTo(d)>=0 && n.compareTo(d.shiftLeft(1))<=0) {
            Value offset=Value.rational(n.subtract(d),d);
            double x=Primitives.real(offset);
            // Retain log(1+x) as x times a finite correction until after the large multiplier.
            return multiplyExact(Primitives.exactReal(x==0 ? 1 : StrictMath.log1p(x)/x), multiplyExact(offset,exactMultiplier));
        }
        int shift = scaleExponent(positive);
        Value scaled = scaleExact(positive, -shift);
        Value offset = Primitives.exactCalculation(scaled, new Value.Int(1), '-');
        Value mantissaLog = Primitives.exactReal(StrictMath.log1p(Primitives.real(offset)));
        Value logarithm = Primitives.exactCalculation(mantissaLog, multiplyExact(new Value.Int(shift), LN2), '+');
        return multiplyExact(logarithm, exactMultiplier);
    }
    static double atan2Product(Value y, Value x, Value exactMultiplier) {
        return Primitives.real(unroundedAtan2Product(y, x, exactMultiplier));
    }
    static Value unroundedAtan2Product(Value y, Value x, Value exactMultiplier) {
        if (Primitives.numerator(x).signum()>0 && Primitives.compare(
                Value.rational(Primitives.numerator(y).abs(),Primitives.denominator(y)),x)<=0) {
            Value ratio=Value.rational(Primitives.numerator(y).multiply(Primitives.denominator(x)),
                Primitives.denominator(y).multiply(Primitives.numerator(x)));
            double t=Primitives.real(ratio);
            if (Math.abs(t) >= 0.25) {
                BigInteger n = Primitives.numerator(ratio), d = Primitives.denominator(ratio);
                Value residual = Value.rational(n.abs().shiftLeft(1).subtract(d), d.shiftLeft(1).add(n.abs()));
                Value angle = Primitives.exactCalculation(ATAN_HALF,
                    Primitives.exactReal(StrictMath.atan(Primitives.real(residual))), '+');
                if (n.signum() < 0) angle = Primitives.exactCalculation(new Value.Int(0), angle, '-');
                return multiplyExact(angle, exactMultiplier);
            }
            return multiplyExact(Primitives.exactReal(t==0 ? 1 : StrictMath.atan(t)/t),multiplyExact(ratio,exactMultiplier));
        }
        return multiplyExact(Primitives.exactReal(atan2(y,x)),exactMultiplier);
    }
    static Value scaleExact(Value value, int power) {
        BigInteger n = Primitives.numerator(value), d = Primitives.denominator(value);
        return power >= 0 ? Value.rational(n.shiftLeft(power), d) : Value.rational(n, d.shiftLeft(-power));
    }
    static int scaleExponent(Value value) {
        BigInteger n = Primitives.numerator(value).abs();
        return n.signum() == 0 ? Integer.MIN_VALUE : n.bitLength() - Primitives.denominator(value).bitLength();
    }
    static double atan2(Value y, Value x) {
        boolean specialY = y instanceof Value.Real && !Double.isFinite(Primitives.real(y));
        boolean specialX = x instanceof Value.Real && !Double.isFinite(Primitives.real(x));
        if (specialY || specialX) {
            double a = Primitives.exact(y) ? Primitives.numerator(y).signum() : Primitives.real(y);
            double b = Primitives.exact(x) ? Primitives.numerator(x).signum() : Primitives.real(x);
            return StrictMath.atan2(a, b);
        }
        Value a = Primitives.exact(y) ? y : Primitives.exactReal(Primitives.real(y));
        Value b = Primitives.exact(x) ? x : Primitives.exactReal(Primitives.real(x));
        int shift = Math.max(scaleExponent(a), scaleExponent(b));
        if (shift == Integer.MIN_VALUE) {
            double ordinate = Primitives.real(y);
            if (y instanceof Value.Real && Primitives.exact(x))
                return Math.copySign(Math.PI / 2, ordinate);
            return StrictMath.atan2(ordinate, Primitives.real(x));
        }
        double scaledY = Primitives.numerator(a).signum() == 0 ? Primitives.real(y) : Primitives.real(scaleExact(a, -shift));
        double scaledX = Primitives.numerator(b).signum() == 0 ? Primitives.real(x) : Primitives.real(scaleExact(b, -shift));
        return StrictMath.atan2(scaledY, scaledX);
    }
    private static Value rationalize(Value x,Value tolerance,Source.Span span) {
        real(x,span); real(tolerance,span); boolean inexact = !Primitives.exact(x) || !Primitives.exact(tolerance);
        boolean specialX = x instanceof Value.Real && !Double.isFinite(Primitives.real(x));
        boolean specialTolerance = tolerance instanceof Value.Real && !Double.isFinite(Primitives.real(tolerance));
        if (specialX || specialTolerance) {
            // Classify the original objects: a finite exact value can overflow binary64.
            boolean nanX = specialX && Double.isNaN(Primitives.real(x));
            boolean nanTolerance = specialTolerance && Double.isNaN(Primitives.real(tolerance));
            return new Value.Real(nanX || nanTolerance || specialX && specialTolerance ? Double.NaN
                : specialTolerance ? 0.0 : Primitives.real(x));
        }
        x = exact(x,span); tolerance = exact(tolerance,span);
        if (Primitives.numerator(tolerance).signum() == 0)
            return inexact ? new Value.Real(Primitives.real(x)) : Primitives.bounded(x, span);

        BigInteger n = Primitives.numerator(x), d = Primitives.denominator(x);
        BigInteger t = Primitives.numerator(tolerance).abs(), td = Primitives.denominator(tolerance);
        RuntimeCosts.integers(n, d, t, td);
        BigInteger common = d.gcd(td), scale = td.divide(common);
        BigInteger center = n.abs().multiply(scale), radius = t.multiply(d.divide(common));
        if (center.compareTo(radius) <= 0) return inexact ? new Value.Real(0) : new Value.Int(0);
        Value result = simplestPositive(center.subtract(radius), center.add(radius), d.multiply(scale), n.signum(), span);
        return inexact ? new Value.Real(Primitives.real(result)) : Primitives.bounded(result, span);
    }

    private static Value simplestPositive(BigInteger lower, BigInteger upper, BigInteger denominator,
                                          int sign, Source.Span span) {
        BigInteger lowerDen = denominator, upperDen = denominator, numerator;
        List<BigInteger> prefix = new ArrayList<>();
        while (true) {
            RuntimeCosts.integers(lower, lowerDen, upper, upperDen);
            if (prefix.size() > 16384)
                throw new Source.Error("restriction", "Rationalize continued fraction limit exceeded", span);
            BigInteger[] left = lower.divideAndRemainder(lowerDen);
            if (left[1].signum() == 0) { numerator = left[0]; break; }
            BigInteger[] right = upper.divideAndRemainder(upperDen);
            if (!left[0].equals(right[0])) { numerator = left[0].add(BigInteger.ONE); break; }
            prefix.add(left[0]);
            // Reciprocating the fractional parts reverses the interval.
            lower = upperDen;
            upper = lowerDen;
            lowerDen = right[1];
            upperDen = left[1];
        }
        BigInteger den = BigInteger.ONE;
        for (int i = prefix.size() - 1; i >= 0; i--) {
            BigInteger term = prefix.get(i);
            RuntimeCosts.integers(term, numerator, den);
            BigInteger next = term.multiply(numerator).add(den);
            den = numerator;
            numerator = next;
        }
        return Value.rational(sign < 0 ? numerator.negate() : numerator, den);
    }
    private static BigInteger mask(int width) { return BigInteger.ONE.shiftLeft(width).subtract(BigInteger.ONE); }
    private static BigInteger bitIndex(Value value, Source.Span span) {
        BigInteger n = Primitives.integer(value, span);
        if (n.signum()<0) throw new Source.Error("assertion", "Expected nonnegative bit index or count", span);
        return n;
    }
    private static int boundedBitIndex(BigInteger index, Source.Span span) {
        if (index.compareTo(BigInteger.valueOf(Primitives.exactBitLimit())) > 0)
            throw new Source.Error("restriction", "Bit operation exceeds exact number limit", span);
        int bits = index.intValue();
        RuntimeCosts.bitStorage(bits);
        return bits;
    }
    private static BigInteger[] field(List<Value> args, Source.Span span) {
        BigInteger start = bitIndex(args.get(1), span), end = bitIndex(args.get(2), span);
        if (start.compareTo(end)>0) throw new Source.Error("assertion", "Invalid bit field", span);
        return new BigInteger[]{start, end.subtract(start)};
    }
    private static BigInteger highBits(BigInteger n,BigInteger start) {
        return start.compareTo(BigInteger.valueOf(n.bitLength()))>=0
            ? BigInteger.valueOf(n.signum()<0 ? -1 : 0) : n.shiftRight(start.intValue());
    }
    private static BigInteger lowBits(BigInteger n,BigInteger width,Source.Span span) {
        if(n.signum()>=0 && width.compareTo(BigInteger.valueOf(n.bitLength()))>=0)return n;
        return n.and(mask(boundedBitIndex(width,span)));
    }
    private static Value copyField(BigInteger n,BigInteger start,BigInteger width,BigInteger from,Source.Span span) {
        // Only changed bits need storage; wide sign extensions can leave the result small.
        BigInteger changed=lowBits(highBits(n,start).xor(from),width,span);
        if(changed.signum()==0)return new Value.Int(n);
        return Primitives.bounded(new Value.Int(n.xor(changed.shiftLeft(boundedBitIndex(start,span)))),span);
    }
    private static BigInteger rotateField(BigInteger bits, BigInteger width, BigInteger count, Source.Span span) {
        BigInteger distance = count.mod(width);
        BigInteger split = width.subtract(distance);
        BigInteger wrapped = highBits(bits, split);
        BigInteger unwrapped = lowBits(bits, split, span);
        if (unwrapped.signum() == 0) return wrapped;
        return wrapped.or(unwrapped.shiftLeft(boundedBitIndex(distance, span)));
    }

    private static BigInteger reverseField(BigInteger bits, BigInteger width, Source.Span span) {
        int first = bits.getLowestSetBit();
        int length = boundedBitIndex(width.subtract(BigInteger.valueOf(first)), span);
        byte[] reversed = new byte[(length + 7) / 8];
        for (int offset = 0; offset < length; offset++) {
            RuntimeChecks.check();
            if (bits.testBit(first + offset)) {
                int dest = length - 1 - offset;
                reversed[reversed.length - 1 - dest / 8] |= 1 << (dest % 8);
            }
        }
        return new BigInteger(1, reversed);
    }
    private static void bitwise(Map<String, Value.Procedure> bindings) {
        bindings.put("bitwise-not", new Primitives.Native(1, 1, (a,s) -> new Value.Int(Primitives.integer(a.get(0), s).not())));
        for (String mode : List.of("and", "ior", "xor")) bindings.put("bitwise-" + mode, new Primitives.Native(0, Integer.MAX_VALUE, (a,s) -> {
            BigInteger result = mode.equals("and") ? BigInteger.valueOf(-1) : BigInteger.ZERO;
            for (Value value : a) {
                BigInteger n = Primitives.integer(value, s);
                result = mode.equals("and") ? result.and(n) : mode.equals("ior") ? result.or(n) : result.xor(n);
            }
            return new Value.Int(result);
        }));
        bindings.put("bitwise-if", new Primitives.Native(3, 3, (a,s) -> {
            BigInteger test = Primitives.integer(a.get(0), s);
            return new Value.Int(test.and(Primitives.integer(a.get(1), s)).or(test.not().and(Primitives.integer(a.get(2), s))));
        }));
        for (String mode : List.of("bit-count", "length", "first-bit-set")) bindings.put("bitwise-" + mode, new Primitives.Native(1, 1, (a,s) -> {
            BigInteger n = Primitives.integer(a.get(0), s);
            return new Value.Int(mode.equals("length") ? n.bitLength() : mode.equals("first-bit-set") ? n.getLowestSetBit()
                : n.signum() >= 0 ? n.bitCount() : -1 - n.bitCount());
        }));
        bindings.put("bitwise-bit-set?", new Primitives.Native(2, 2, (a,s) -> {
            BigInteger n=Primitives.integer(a.get(0),s), index=bitIndex(a.get(1),s);
            return Value.bool(index.compareTo(BigInteger.valueOf(n.bitLength()))>=0 ? n.signum()<0 : n.testBit(index.intValue()));
        }));
        bindings.put("bitwise-copy-bit", new Primitives.Native(3, 3, (a,s) -> {
            BigInteger n = Primitives.integer(a.get(0), s), bit = Primitives.integer(a.get(2), s);
            if (!bit.equals(BigInteger.ZERO) && !bit.equals(BigInteger.ONE)) throw new Source.Error("assertion", "Expected bit 0 or 1", s);
            BigInteger index=bitIndex(a.get(1),s);
            boolean previous=index.compareTo(BigInteger.valueOf(n.bitLength()))>=0 ? n.signum()<0 : n.testBit(index.intValue());
            if(previous==(bit.signum()!=0))return new Value.Int(n);
            int position=boundedBitIndex(index,s);
            return Primitives.bounded(new Value.Int(bit.signum() == 0 ? n.clearBit(position) : n.setBit(position)), s);
        }));
        bindings.put("bitwise-bit-field", new Primitives.Native(3, 3, (a,s) -> {
            BigInteger n=Primitives.integer(a.get(0),s); BigInteger[] f=field(a,s);
            return new Value.Int(lowBits(highBits(n,f[0]),f[1],s));
        }));
        bindings.put("bitwise-copy-bit-field", new Primitives.Native(4, 4, (a,s) -> {
            BigInteger n=Primitives.integer(a.get(0),s), from=Primitives.integer(a.get(3),s); BigInteger[] f=field(a,s);
            return copyField(n,f[0],f[1],from,s);
        }));
        for (String mode : List.of("bitwise-arithmetic-shift", "bitwise-arithmetic-shift-left", "bitwise-arithmetic-shift-right"))
            bindings.put(mode, new Primitives.Native(2, 2, (a,s) -> {
                BigInteger n = Primitives.integer(a.get(0),s), count = Primitives.integer(a.get(1),s);
                if (!mode.equals("bitwise-arithmetic-shift") && count.signum() < 0)
                    throw new Source.Error("assertion", "Expected nonnegative shift", s);
                BigInteger shift = mode.endsWith("right") ? count.negate() : count;
                if (shift.signum() < 0 && shift.negate().compareTo(BigInteger.valueOf(n.bitLength())) >= 0)
                    return new Value.Int(n.signum() < 0 ? -1 : 0);
                if (n.signum() == 0) return new Value.Int(0);
                BigInteger resultBits = shift.add(BigInteger.valueOf(n.bitLength()));
                if (resultBits.compareTo(BigInteger.valueOf(Primitives.exactBitLimit())) > 0)
                    throw new Source.Error("restriction", "Shift exceeds exact number range", s);
                RuntimeCosts.bitStorage(resultBits.longValueExact());
                return Primitives.bounded(new Value.Int(n.shiftLeft(shift.intValueExact())), s);
            }));
        for (String mode : List.of("rotate", "reverse")) bindings.put("bitwise-" + mode + "-bit-field", new Primitives.Native(mode.equals("rotate") ? 4 : 3, mode.equals("rotate") ? 4 : 3, (a,s) -> {
            BigInteger n=Primitives.integer(a.get(0),s); BigInteger[] f=field(a,s);
            BigInteger count=mode.equals("rotate") ? bitIndex(a.get(3),s) : BigInteger.ZERO;
            if(f[1].signum()==0)return new Value.Int(n);
            // A bit permutation commutes with complement. Store only differences from the sign bit.
            boolean negative = n.signum() < 0;
            BigInteger magnitude = negative ? n.not() : n;
            BigInteger bits = lowBits(highBits(magnitude, f[0]), f[1], s);
            if (bits.signum() == 0) return new Value.Int(n);
            BigInteger permuted = mode.equals("rotate")
                ? rotateField(bits, f[1], count, s) : reverseField(bits, f[1], s);
            return copyField(n, f[0], f[1], negative ? permuted.not() : permuted, s);
        }));
    }
}
