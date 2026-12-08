package parrot.lang.scheme;

import java.io.InputStream;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WideAngleTest {
    private static final String SHIFT = "(bitwise-arithmetic-shift-left 1 140000)";
    private static final String PROGRAM = "(import (rnrs)) (sin " + SHIFT + ")";

    @Test void exactIntegerBeyondTableIsReducedBeforeRounding() {
        try (Engine engine = new Engine()) {
            double actual = Primitives.real(engine.evaluate("wide-angle.ss", PROGRAM).value);
            double expected = -0x1.fea3d3ebe09ecp-1;
            assertEquals(expected, actual, 2 * Math.ulp(expected));
        }
    }

    @Test void bothSidesOfQuarterTurnFitDefaultBudget() throws Exception {
        // The lower endpoint from MPFR is the bundled prefix followed by these 921 bits.
        String suffix = "10e1dc63b951c705ccc124fbcd97d41dc400342714acdd3371365793b1b5e6497869266f"
            + "1299c7352d74cea89e67b7194c47e30ee84ef357f0db3483c5653cd548c9a962eb061cfe"
            + "0bb242f2b4b07d64a25814925b674ffad2adfeb635dd35cc9af510e642c60da37169475c"
            + "9f7dc6f53d4d552";
        try (InputStream in = ReducedAngle.class.getResourceAsStream("half-pi.bin");
             Engine engine = new Engine()) {
            BigInteger lower = new BigInteger(1, in.readAllBytes()).shiftLeft(921).add(new BigInteger(suffix, 16));
            double[] expected = {0x1.ec83402f05d3fp-1, -0x1.37cbfd0fa2c0ap-5};
            for (int side = 0; side < expected.length; side++) {
                String literal = lower.add(BigInteger.valueOf(side)).toString(16);
                String program = "(import (rnrs)) (let ((r (bitwise-arithmetic-shift-left 1 134041))) "
                    + "(real-part (make-polar r (/ #x" + literal + " r))))";
                double actual = Primitives.real(engine.evaluate("near-pole.ss", program).value);
                assertEquals(expected[side], actual, Math.ulp(expected[side]) * 2);
            }
        }
    }

    @Test void hostBudgetCanStopRefinementAndReuseTheEngine() {
        ResourceLimits limits = new ResourceLimits(64L << 20, 1L << 20, 0, 10_000_000);
        try (Engine engine = new Engine(text -> {}, Map.of(), List.of(), limits)) {
            Source.Error failure = assertThrows(Source.Error.class, () -> engine.evaluate("wide-angle.ss", PROGRAM));
            assertEquals("resource", failure.code);
            assertTrue(failure.detail.contains("Work"));
            assertEquals("42", Engine.write(engine.evaluate("next.ss", "(+ 40 2)").value));
        }
    }

    @Test void dynamicSeriesPollsHostCancellation() {
        AtomicInteger polls = new AtomicInteger();
        Source.Span span = new Source.Span("wide-angle.ss", 0, 0, 1, 1);
        try (RuntimeChecks.Scope scope = RuntimeChecks.enter(() -> polls.incrementAndGet() >= 64, () -> span)) {
            Source.Error failure = assertThrows(Source.Error.class, () -> HalfPiPrecision.floor(140096, span));
            assertEquals("cancelled", failure.code);
            assertEquals(64, polls.get());
        }
    }
}
