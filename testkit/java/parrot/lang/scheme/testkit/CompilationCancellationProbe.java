package parrot.lang.scheme.testkit;

import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostOutcome;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.Reader;
import parrot.lang.scheme.SchemeExecutor;
import parrot.lang.scheme.Source;

/** Public-API probe shared by packaged JVM, ART and the AutoX application UID. */
public final class CompilationCancellationProbe {
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final String IMPORT = "(import (for (rnrs) run expand)) ";
    private static void require(boolean value) { if (!value) throw new AssertionError("Compilation cancellation probe failed"); }
    private static void cancelled(Runnable operation) {
        try { operation.run(); throw new AssertionError("Cancelled compilation succeeded"); }
        catch (Source.Error failure) { require(failure.code.equals("cancelled")); }
    }

    public static List<String> run() throws Exception {
        AtomicBoolean token = new AtomicBoolean(true);
        try (Engine engine = new Engine()) {
            cancelled(() -> engine.start("pre.ss", "(", 1000, token, List.of("pre.ss")));
            require(engine.evaluate("valid.ss", "42").value.toString().equals("42"));
        }
        cancelled(() -> new Reader("empty.ss", "", token));
        for (boolean initializing : List.of(true, false)) {
            AtomicBoolean request = new AtomicBoolean();
            try (Engine engine = new Engine(text -> request.set(true))) {
                String transformer = initializing
                    ? "(begin (display \"init\") (let loop () (loop)))"
                    : "(lambda (input) (display \"apply\") (let loop () (loop)))";
                cancelled(() -> engine.start("macro.ss", IMPORT + "(define-syntax m " + transformer + ") (m)", 1000, request, List.of("macro.ss")));
                require(engine.evaluate("valid.ss", "42").value.toString().equals("42"));
            }
        }
        AtomicBoolean late = new AtomicBoolean(); StringBuilder output = new StringBuilder();
        String library = "(library (late) (export m) (import (rnrs)) (define-syntax m "
            + "(begin (display \"ready\") (display \"unexpected\") (lambda (s) #'42))))";
        try (Engine engine = new Engine(text -> { output.append(text); if (output.toString().equals("ready")) late.set(true); }, Map.of("late.sls", library))) {
            cancelled(() -> engine.evaluate("late.ss", "(import (rnrs) (rnrs eval)) (environment '(late))", 10000, late));
            require(output.toString().equals("ready"));
        }
        AtomicBoolean parent = new AtomicBoolean(); AtomicInteger cancels = new AtomicInteger(), closes = new AtomicInteger();
        NativeLibrary pending = new NativeLibrary("parrot cancel probe", List.of(BigInteger.ONE), Map.of("wait",
            NativeLibrary.Function.asynchronous(0, 0, (context, args) -> HostOutcome.pending(
                context.pending(WAIT, cancels::incrementAndGet, closes::incrementAndGet)))));
        try (Engine engine = new Engine(text -> {}, Map.of(), List.of(pending))) {
            try {
                engine.start("pending.ss", "(import (rnrs) (parrot cancel probe)) (define-syntax m (lambda (s) (wait))) (m)",
                    1000, parent, List.of("pending.ss"));
                throw new AssertionError("Asynchronous expansion succeeded");
            } catch (Source.Error failure) { require(failure.code.equals("unsupported")); }
            require(!parent.get() && cancels.get() == 1 && closes.get() == 1);
        }
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger authority = new AtomicInteger();
        SchemeExecutor executor = new SchemeExecutor(text -> {
            entered.countDown();
            try { require(release.await(5, TimeUnit.SECONDS)); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
        }, Map.of(), List.of());
        try {
            SchemeExecutor.Execution execution = executor.submit("executor.ss", IMPORT
                + "(define-syntax m (lambda (s) (display \"ready\") (let loop () (loop)))) (m)",
                fiber -> { authority.incrementAndGet(); return () -> {}; });
            require(entered.await(5, TimeUnit.SECONDS)); require(execution.cancel()); release.countDown();
            try { execution.await(WAIT); throw new AssertionError("Cancelled executor succeeded"); }
            catch (ExecutionException failure) { require(failure.getCause() instanceof Source.Error
                && ((Source.Error) failure.getCause()).code.equals("cancelled")); }
            require(authority.get() == 0);
            require(executor.submit("valid.ss", "42").await(WAIT).value.toString().equals("42"));
        } finally { release.countDown(); executor.close(); require(executor.awaitTermination(WAIT)); }
        require(executor.terminationFailure() == null);
        return List.of("pre-cancelled-input", "reader-cancellation", "transformer-initialization", "transformer-application",
            "late-library-compilation", "pending-retirement-without-parent-cancellation", "executor-compilation-cancellation-and-reuse");
    }

    public static void main(String[] args) throws Exception {
        System.out.println("compilation-cancellation-probe: " + run().size() + " passed");
    }
}
