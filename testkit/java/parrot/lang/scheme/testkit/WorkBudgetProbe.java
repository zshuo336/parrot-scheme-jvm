package parrot.lang.scheme.testkit;

import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.SchemeExecutor;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Public work contracts execute unchanged on the JVM, ART and the AutoX application UID. */
public final class WorkBudgetProbe {
    private static void require(boolean condition) { if (!condition) throw new AssertionError("Work budget probe failed"); }
    private static ResourceLimits limits(long work) { return new ResourceLimits(32L << 20, 1L << 20, 1L << 20, work); }
    private static Engine engine(long work) { return new Engine(text -> {}, Map.of(), List.of(), limits(work)); }
    private static void resource(Runnable operation) {
        try { operation.run(); throw new AssertionError("Work budget was bypassed"); }
        catch (Source.Error caughtProblem) {
            if (!caughtProblem.code.equals("resource") || !caughtProblem.detail.contains("Work"))
                throw new AssertionError("Unexpected quota: " + caughtProblem.code + ": " + caughtProblem.detail, caughtProblem);
        }
    }
    public static String[] verify() throws Exception {
        try (Engine engine = engine(20000)) {
            resource(() -> engine.evaluate("work-loop.ss", "(let loop () (loop))"));
            Engine.Result next = engine.evaluate("next.ss", "(+ 40 2)");
            require(next.value.toString().equals("42") && next.resources.workUnits > next.instructions);
        }
        try (Engine engine = engine(100)) {
            resource(() -> engine.evaluate("work-source.ss", ";" + "x".repeat(1000) + "\n42"));
        }
        Value.Str input = new Value.Str("x".repeat(10000), true);
        Value.Int number = new Value.Int(BigInteger.ONE.shiftLeft(10000));
        NativeLibrary library = new NativeLibrary("work input", List.of(BigInteger.ONE), Map.of(
            "text", new NativeLibrary.Function(0, 0, (a, s) -> List.of(input)),
            "number", new NativeLibrary.Function(0, 0, (a, s) -> List.of(number))));
        for (String expression : List.of("(string-upcase (text))", "(* (number) (number))")) {
            try (Engine engine = new Engine(text -> {}, Map.of(), List.of(library), limits(20000))) {
                resource(() -> engine.evaluate("foreign-work.ss", "(import (rnrs) (work input)) " + expression));
                require(engine.evaluate("after.ss", "42").value.toString().equals("42"));
            }
        }
        try (Engine engine = engine(20000)) {
            resource(() -> engine.evaluate("work-macro.ss", "(import (for (rnrs) run expand)) "
                + "(define-syntax m (begin (let loop () (loop)) (lambda (s) #'42))) (m)"));
        }
        try (Engine engine = engine(20000); Engine.Fiber fiber = engine.start("work-eval.ss",
                "(import (rnrs) (rnrs eval)) (let loop () (eval '(+ 1 2) (environment '(rnrs))) (loop))")) {
            while (!fiber.isTerminal()) fiber.runSlice(17);
            resource(fiber::result); require(fiber.resources().workUnits <= 20000 && fiber.cleanupFailures().isEmpty());
        }
        try (Engine engine = engine(20000); Engine.Interaction repl = engine.interaction()) {
            boolean stopped = false; long previous = repl.resources().workUnits;
            for (int i = 0; i < 10000; i++) {
                try { repl.evaluate("work-repl.ss", "(+ 1 2)"); }
                catch (Source.Error caughtProblem) { require(caughtProblem.code.equals("resource") && caughtProblem.detail.contains("Work")); stopped = true; break; }
                require(repl.resources().workUnits > previous); previous = repl.resources().workUnits;
            }
            require(stopped && repl.resources().workUnits <= 20000);
        }
        try (Engine engine = engine(20000)) {
            resource(() -> engine.evaluate("work-guard.ss", "(import (rnrs)) (guard (c (else 'caught)) (let loop () (loop)))"));
        }
        SchemeExecutor executor = new SchemeExecutor(text -> {}, Map.of(), List.of(), limits(20000));
        try {
            try { executor.submit("work-task.ss", "(let loop () (loop))").await(Duration.ofSeconds(5)); throw new AssertionError("Work budget was bypassed"); }
            catch (ExecutionException caughtProblem) { require(caughtProblem.getCause() instanceof Source.Error && ((Source.Error) caughtProblem.getCause()).detail.contains("Work")); }
            require(executor.submit("next.ss", "42").await(Duration.ofSeconds(5)).value.toString().equals("42"));
        } finally { executor.close(); require(executor.awaitTermination(Duration.ofSeconds(5))); }
        require(executor.terminationFailure() == null);
        return new String[]{"vm-work-and-reuse", "source-preflight", "unicode-preflight", "integer-preflight",
            "macro-shared-ledger", "eval-and-slice-ledger", "persistent-repl", "guard-cannot-swallow", "executor-isolation"};
    }
    public static void main(String[] args) throws Exception { System.out.println("work-budget-probe: " + verify().length + " passed"); }
}
