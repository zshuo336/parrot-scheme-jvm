package parrot.lang.scheme;

import java.math.BigInteger;

/** Enclose pi/2 using consecutive partial sums of the alternating Chudnovsky series. */
final class HalfPiPrecision {
    private static final BigInteger A = BigInteger.valueOf(13591409);
    private static final BigInteger B = BigInteger.valueOf(545140134);
    private static final BigInteger C = BigInteger.valueOf(10939058860032000L); // 640320^3 / 24
    private static final BigInteger K = BigInteger.valueOf(213440);
    private HalfPiPrecision() {}

    static int checkedPrecision(long bits, Source.Span span) {
        // Computing sqrt(10005 * 2^(2*bits)) requires an int-indexed BigInteger.
        if (bits > (Integer.MAX_VALUE - 16L) / 2)
            throw new Source.Error("restriction", "Exact angle exceeds integer index range", span);
        return (int) bits;
    }

    static BigInteger floor(int bits, Source.Span span) {
        int guard = 32;
        while (true) {
            int working = checkedPrecision((long) bits + guard, span);
            RuntimeCosts.integerBits(working + 16L);
            BigInteger root = BigInteger.valueOf(10005).shiftLeft(2 * working).sqrt();
            // Each term adds about 47 bits. Agreement of the bounds certifies the result.
            int count = 2 * (working / 92 + 2);
            Sum even = sum(0, count);
            Sum odd = even.append(term(count));
            BigInteger lower = scaledRatio(root, odd, guard);
            BigInteger upper = scaledRatio(root.add(BigInteger.ONE), even, guard);
            if (lower.equals(upper)) return lower;
            guard = checkedPrecision(2L * guard, span);
        }
    }

    private static BigInteger scaledRatio(BigInteger root, Sum partial, int guard) {
        BigInteger numerator = product(product(K, root), partial.q);
        divisionCost(numerator, partial.t);
        return numerator.divide(partial.t).shiftRight(guard);
    }

    /** Allocate and charge before entering large non-interruptible JDK algorithms. */
    static BigInteger product(BigInteger a, BigInteger b) {
        long left = a.bitLength(), right = b.bitLength();
        RuntimeChecks.work((left / 32 + 1) * (right / 32 + 1));
        RuntimeCosts.bitStorage(left + right + 2);
        return a.multiply(b);
    }

    static void divisionCost(BigInteger dividend, BigInteger divisor) {
        long quotientBits = Math.max(0L, (long) dividend.bitLength() - divisor.bitLength());
        RuntimeChecks.work((quotientBits / 32 + 1) * (divisor.bitLength() / 32L + 1));
        RuntimeCosts.bitStorage((long) dividend.bitLength() + divisor.bitLength());
    }

    private static final class Sum {
        final BigInteger p, q, t;
        Sum(BigInteger p, BigInteger q, BigInteger t) {
            this.p = p;
            this.q = q;
            this.t = t;
        }
        // Concatenating adjacent segments composes the hypergeometric ratios.
        Sum append(Sum right) {
            BigInteger total = product(t, right.q).add(product(p, right.t));
            return new Sum(product(p, right.p), product(q, right.q), total);
        }
    }

    private static Sum sum(int start, int end) {
        if (end - start == 1) return term(start);
        int middle = start + (end - start) / 2;
        return sum(start, middle).append(sum(middle, end));
    }

    private static Sum term(int index) {
        RuntimeChecks.check();
        ResourceBudget.allocate(512);
        if (index == 0) return new Sum(BigInteger.ONE, BigInteger.ONE, A);
        BigInteger k = BigInteger.valueOf(index);
        BigInteger p = BigInteger.valueOf(6L * index - 5).multiply(BigInteger.valueOf(2L * index - 1))
            .multiply(BigInteger.valueOf(6L * index - 1));
        BigInteger q = k.pow(3).multiply(C);
        BigInteger t = p.multiply(A.add(B.multiply(k)));
        return new Sum(p, q, (index & 1) == 0 ? t : t.negate());
    }
}
