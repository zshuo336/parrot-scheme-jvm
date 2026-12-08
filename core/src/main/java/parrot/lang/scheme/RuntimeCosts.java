package parrot.lang.scheme;

import java.math.BigInteger;

/** Reserve bounded foreign-algorithm workspace before entering non-preemptible JDK/ICU calls. */
final class RuntimeCosts {
    private RuntimeCosts() {}
    static void integers(BigInteger... operands) {
        long words = 1;
        for (BigInteger operand : operands) words = Math.max(words, 1L + operand.bitLength() / 32);
        integerWords(words);
    }
    static void bitStorage(long bits) {
        long words = 1 + bits / 32;
        // Masks, shifts and field copies can coexist with their result in the JDK.
        RuntimeChecks.work(4 * words);
        ResourceBudget.allocate(64 + 16 * words);
    }
    static void integerBits(long bits) {
        if (bits < 0 || bits > 4L * Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid integer size");
        integerWords(1L + bits / 32);
    }
    private static void integerWords(long words) {
        RuntimeChecks.work(4L * words * words);
        ResourceBudget.allocate(words <= 2 ? 32 : 256L + 128L * words);
    }
    static void unicode(int scalars, boolean normalization) {
        RuntimeChecks.work(1L + (normalization ? 64L : 8L) * scalars);
        // Unicode 15.1 compatibility decomposition expands by at most 18 scalars.
        ResourceBudget.allocate(256L + (normalization ? 256L : 64L) * scalars);
    }
}
