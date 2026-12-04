package parrot.lang.scheme;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;

/** Retain the quadrant and the low bits of exact rational angles before binary64 evaluation. */
final class ReducedAngle {
    private static final int BITS = 133120;
    private final double radians;
    private final int quadrant;
    private final Value tiny;

    private ReducedAngle(double radians, int quadrant, Value tiny) {
        this.radians = radians;
        this.quadrant = quadrant;
        this.tiny = tiny;
    }

    private static final class HalfPi {
        static final BigInteger FIXED = load();

        private static BigInteger load() {
            try (InputStream resource = ReducedAngle.class.getResourceAsStream("half-pi.bin")) {
                if (resource == null) throw new IllegalStateException("Missing half-pi.bin");
                byte[] bytes = new byte[BITS / 8 + 1];
                new DataInputStream(resource).readFully(bytes);
                if (bytes[0] != 1 || resource.read() != -1) throw new IOException("Invalid half-pi.bin");
                return new BigInteger(1, bytes);
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot load half-pi.bin", failure);
            }
        }
    }

    static ReducedAngle of(Value angle, Source.Span span) {
        double x = Primitives.real(angle);
        if (!Primitives.exact(angle)) return new ReducedAngle(x, 0, null);
        BigInteger n = Primitives.numerator(angle), d = Primitives.denominator(angle);
        if (Math.abs(x) <= 0.5 || (d.equals(BigInteger.ONE) && n.abs().bitLength() <= 53))
            return new ReducedAngle(x, 0, Math.abs(x) < Double.MIN_NORMAL ? angle : null);

        int bits = Math.max(128, n.abs().bitLength() - d.bitLength() + 96);
        while (bits <= BITS) {
            RuntimeCosts.integerBits((long) Math.max(n.bitLength(), d.bitLength()) + bits + 2);
            BigInteger unit = d.multiply(HalfPi.FIXED.shiftRight(BITS - bits));
            BigInteger[] qr = n.abs().shiftLeft(bits).divideAndRemainder(unit);
            BigInteger q = qr[0], upper = qr[1];
            if (upper.shiftLeft(1).compareTo(unit) > 0) {
                q = q.add(BigInteger.ONE);
                upper = upper.subtract(unit);
            }
            // H <= (pi/2)*2^bits < H+1. The true remainder, scaled by d*2^bits,
            // therefore lies between upper-q*d and upper, including near a pole.
            BigInteger error = q.multiply(d);
            if (error.signum() == 0 || upper.abs().bitLength() > error.bitLength() + 72) {
                BigInteger center = upper.shiftLeft(1).subtract(error);
                if (n.signum() < 0) center = center.negate();
                Value remainder = Value.rational(center, d.shiftLeft(bits + 1));
                double rounded = Primitives.real(remainder);
                int quadrant = (n.signum() < 0 ? -q.intValue() : q.intValue()) & 3;
                return new ReducedAngle(rounded, quadrant, Math.abs(rounded) < Double.MIN_NORMAL ? remainder : null);
            }
            if (bits == BITS) break;
            bits = Math.min(BITS, 2 * bits);
        }
        throw new Source.Error("restriction", "Exact angle reduction precision exceeded", span);
    }

    double component(boolean cosine) {
        int direction = (quadrant + (cosine ? 1 : 0)) & 3;
        double value = (direction & 1) == 0 ? StrictMath.sin(radians) : StrictMath.cos(radians);
        return direction >= 2 ? -value : value;
    }

    // A radius can magnify a reduced sine below the binary64 subnormal range.
    Value tinySine(boolean cosine) {
        int direction = (quadrant + (cosine ? 1 : 0)) & 3;
        if (tiny == null || (direction & 1) != 0) return null;
        return direction == 0 ? tiny : Value.rational(Primitives.numerator(tiny).negate(), Primitives.denominator(tiny));
    }

    double tangent() {
        double value = StrictMath.tan(radians);
        return (quadrant & 1) == 0 ? value : -1.0 / value;
    }
}
