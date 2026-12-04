package parrot.lang.scheme;

import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkBudgetTest {
    private static final Source.Span HERE = new Source.Span("work.ss", 0, 0, 1, 1);
    private ResourceLimits limits(long work) { return new ResourceLimits(32L << 20, 1L << 20, 1L << 20, work); }
    private Engine engine(ResourceLimits limits, List<NativeLibrary> libraries) {
        return new Engine(text -> {}, Map.of(), libraries, limits);
    }
    private Source.Error exhausted(Runnable operation) {
        Source.Error caughtProblem = assertThrows(Source.Error.class, operation::run);
        assertEquals("resource", caughtProblem.code); assertTrue(caughtProblem.detail.contains("Work"), caughtProblem.detail); return caughtProblem;
    }
    @Test void policyPreservesTheOldConstructorAndRejectsInvalidWorkLimits() {
        assertEquals(ResourceLimits.DEFAULT_WORK_UNITS, new ResourceLimits(100, 0, 0).workUnits);
        assertThrows(IllegalArgumentException.class, () -> new ResourceLimits(100, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new ResourceLimits(100, 0, 0, -1));
    }
    @Test void workReservationsAreOverflowSafeAtomicAndIndependentOfAllocation() {
        ResourceBudget ledger = new ResourceBudget(new ResourceLimits(100, 0, 0, Long.MAX_VALUE), HERE);
        try (ResourceBudget.Scope scope = ResourceBudget.enter(ledger, () -> HERE)) {
            ResourceBudget.work(Long.MAX_VALUE - 1);
            exhausted(() -> ResourceBudget.work(2));
            assertEquals(Long.MAX_VALUE - 1, ledger.usage().workUnits);
            ResourceBudget.work(1); exhausted(() -> ResourceBudget.work(1));
            assertEquals(0, ledger.usage().allocationBytes);
            assertThrows(IllegalArgumentException.class, () -> ResourceBudget.work(-1));
        }
    }
    @Test void workScopesNestSuspendAndStayOnTheirOwnerThread() throws Exception {
        ResourceBudget outer = new ResourceBudget(limits(100), HERE), inner = new ResourceBudget(limits(100), HERE);
        try (ResourceBudget.Scope a = ResourceBudget.enter(outer, () -> HERE)) {
            RuntimeChecks.check();
            try (ResourceBudget.Scope b = ResourceBudget.enter(inner, () -> HERE)) { RuntimeChecks.work(7); }
            try (ResourceBudget.Scope suspended = ResourceBudget.suspend()) { RuntimeChecks.work(Long.MAX_VALUE); }
            FutureTask<Void> task = new FutureTask<>(() -> { assertNull(ResourceBudget.current()); RuntimeChecks.work(Long.MAX_VALUE); return null; });
            Thread worker = new Thread(task); worker.start();
            try { task.get(5, TimeUnit.SECONDS); } finally { worker.interrupt(); worker.join(5000); assertFalse(worker.isAlive()); }
            assertEquals(1, outer.usage().workUnits); assertEquals(7, inner.usage().workUnits);
        }
        assertNull(ResourceBudget.current());
    }
    @Test void cancellationTakesPrecedenceOverAnExhaustedPrimitiveWorkLedger() {
        ResourceBudget ledger = new ResourceBudget(limits(1), HERE);
        try (ResourceBudget.Scope a = ResourceBudget.enter(ledger, () -> HERE);
                RuntimeChecks.Scope b = RuntimeChecks.enter(() -> true, () -> HERE)) {
            ResourceBudget.work(1);
            assertEquals("cancelled", assertThrows(Source.Error.class, RuntimeChecks::check).code);
        }
    }
    @Test void aSingleNativeCallCannotHideItsInternalLoopFromTheWorkBudget() {
        AtomicInteger iterations = new AtomicInteger();
        NativeLibrary library = new NativeLibrary("work probe", List.of(BigInteger.ONE), Map.of("spin",
            new NativeLibrary.Function(0, 0, (args, span) -> {
                for (int i = 0; i < 1000000; i++) { RuntimeChecks.check(); iterations.incrementAndGet(); }
                return List.of(Value.TRUE);
            })));
        try (Engine engine = engine(limits(20000), List.of(library))) {
            exhausted(() -> engine.evaluate("native-work.ss", "(import (rnrs) (work probe)) (spin)"));
            assertTrue(iterations.get() > 0 && iterations.get() < 20000);
            assertEquals("42", engine.evaluate("next.ss", "42").value.toString());
        }
    }
    @Test void compilationAndSourceProcessingShareTheSameWorkLedger() {
        try (Engine engine = engine(limits(100), List.of())) {
            exhausted(() -> engine.evaluate("large-source.ss", ";" + "x".repeat(1000) + "\n42"));
        }
        try (Engine engine = engine(limits(100000), List.of())) {
            Engine.Result result = engine.evaluate("small.ss", "(+ 40 2)");
            assertTrue(result.resources.workUnits > result.instructions);
            assertEquals("42", result.value.toString());
        }
    }
    @Test void slicesAndRuntimeEvalCannotResetTheWorkBudget() {
        ResourceLimits policy = limits(20000);
        try (Engine engine = engine(policy, List.of()); Engine.Fiber fiber = engine.start("slices.ss",
                "(import (rnrs) (rnrs eval)) (let loop () (eval '(+ 1 2) (environment '(rnrs))) (loop))")) {
            while (!fiber.isTerminal()) fiber.runSlice(17);
            exhausted(fiber::result);
            assertTrue(fiber.resources().workUnits <= policy.workUnits);
            assertTrue(fiber.instructions() < 20000);
            assertNull(ResourceBudget.current());
            assertTrue(fiber.cleanupFailures().isEmpty());
        }
    }
    @Test void persistentInteractionsAccumulateWorkAndCanBeClosedAfterExhaustion() {
        ResourceLimits policy = limits(20000);
        try (Engine engine = engine(policy, List.of()); Engine.Interaction repl = engine.interaction()) {
            long previous = repl.resources().workUnits; boolean failed = false;
            for (int i = 0; i < 10000; i++) {
                try { repl.evaluate("work-repl.ss", "(+ 1 2)"); }
                catch (Source.Error caughtProblem) { assertEquals("resource", caughtProblem.code); assertTrue(caughtProblem.detail.contains("Work")); failed = true; break; }
                assertTrue(repl.resources().workUnits > previous); previous = repl.resources().workUnits;
            }
            assertTrue(failed); assertTrue(repl.resources().workUnits <= policy.workUnits);
        }
        assertNull(ResourceBudget.current());
    }
    @Test void workExhaustionCannotBeConvertedToSuccessBySchemeGuard() {
        try (Engine engine = engine(limits(20000), List.of())) {
            exhausted(() -> engine.evaluate("guard-work.ss", "(import (rnrs)) (guard (c (else 'caught)) (let loop () (loop)))"));
            assertEquals("42", engine.evaluate("next.ss", "42").value.toString());
        }
    }
    @Test void integerWorkspaceIsReservedBeforeCallingTheJdkArithmetic() {
        AtomicInteger multiplications = new AtomicInteger();
        BigInteger spy = new BigInteger("1".repeat(10000), 2) {
            @Override public BigInteger multiply(BigInteger other) { multiplications.incrementAndGet(); return super.multiply(other); }
        };
        Value.Int value = new Value.Int(spy);
        ResourceBudget ledger = new ResourceBudget(new ResourceLimits(2000, 0, 0), HERE);
        try (ResourceBudget.Scope scope = ResourceBudget.enter(ledger, () -> HERE)) {
            Source.Error caughtProblem = assertThrows(Source.Error.class, () -> Primitives.calculate(value, value, '*', HERE));
            assertEquals("resource", caughtProblem.code); assertTrue(caughtProblem.detail.contains("Allocation"));
            assertEquals(0, multiplications.get());
        }
    }
    @Test void integerWorkIsReservedBeforeCallingTheJdkArithmetic() {
        AtomicInteger multiplications = new AtomicInteger();
        BigInteger spy = new BigInteger("1".repeat(10000), 2) {
            @Override public BigInteger multiply(BigInteger other) { multiplications.incrementAndGet(); return super.multiply(other); }
        };
        Value.Int value = new Value.Int(spy);
        ResourceBudget ledger = new ResourceBudget(limits(100), HERE);
        try (ResourceBudget.Scope scope = ResourceBudget.enter(ledger, () -> HERE)) {
            exhausted(() -> Primitives.calculate(value, value, '*', HERE)); assertEquals(0, multiplications.get());
        }
    }
    @Test void unicodeWorkspaceIsReservedBeforeEnteringTheForeignOperation() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Map<String, Value.Procedure> procedures = new HashMap<>();
        Method install = UnicodeLibrary.class.getDeclaredMethod("stringMap", Map.class, String.class, UnaryOperator.class);
        install.setAccessible(true);
        install.invoke(null, procedures, "probe", (UnaryOperator<String>) text -> { calls.incrementAndGet(); return text; });
        Value.Str input = new Value.Str("x".repeat(100), true);
        ResourceBudget ledger = new ResourceBudget(new ResourceLimits(2000, 0, 0), HERE);
        try (ResourceBudget.Scope scope = ResourceBudget.enter(ledger, () -> HERE)) {
            Source.Error caughtProblem = assertThrows(Source.Error.class, () -> ((Primitives.Native)procedures.get("probe")).call(List.of(input), HERE));
            assertEquals("resource", caughtProblem.code); assertTrue(caughtProblem.detail.contains("Allocation")); assertEquals(0, calls.get());
        }
    }
    @Test void unicodeExpansionAndCaseFoldingPreserveLanguageResultsWithinBudget() {
        try (Engine engine = engine(limits(1000000), List.of())) {
            assertEquals("(\"STRASSE\" \"strasse\" \"ä\")", engine.evaluate("unicode-work.ss",
                "(import (rnrs)) (list (string-upcase \"Straße\") (string-foldcase \"Straße\") (string-normalize-nfd \"ä\"))").value.toString());
        }
    }
}
