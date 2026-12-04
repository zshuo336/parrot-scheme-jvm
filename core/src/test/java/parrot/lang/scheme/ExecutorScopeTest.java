package parrot.lang.scheme;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExecutorScopeTest {
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final String IMPORT = "(import (rnrs) (parrot scope wait)) ";
    private final BlockingQueue<PendingToken> tokens = new ArrayBlockingQueue<>(4);
    private final AtomicInteger resources = new AtomicInteger();
    private SchemeExecutor executor() {
        NativeLibrary library = new NativeLibrary("parrot scope wait", List.of(BigInteger.ONE), Map.of("await",
                NativeLibrary.Function.asynchronous(0, 0, (call, args) -> {
                    PendingToken token = call.pending(WAIT, () -> {}, resources::incrementAndGet);
                    tokens.add(token); return HostOutcome.pending(token);
                })));
        return new SchemeExecutor(text -> {}, Map.of(), List.of(library), 4, 2, 128);
    }
    private PendingToken token() throws Exception {
        PendingToken token = tokens.poll(5, TimeUnit.SECONDS); assertNotNull(token); return token;
    }
    private void stop(SchemeExecutor executor) throws Exception {
        executor.close(); assertTrue(executor.awaitTermination(WAIT));
    }

    @Test void scopeOpensBeforeUserCodeAndClosesOnTheSameOwnerAfterTheFiber() throws Exception {
        AtomicReference<Thread> owner = new AtomicReference<>();
        AtomicInteger stage = new AtomicInteger();
        Thread caller = Thread.currentThread();
        SchemeExecutor executor = new SchemeExecutor(text -> { assertEquals(1, stage.get()); assertSame(owner.get(), Thread.currentThread()); }, Map.of(), List.of());
        try {
            Engine.Result result = executor.submit("scope.ss", "(display 1) 42", fiber -> {
                assertEquals(Engine.FiberState.READY, fiber.state());
                assertNotSame(caller, Thread.currentThread());
                owner.set(Thread.currentThread()); assertEquals(0, stage.getAndIncrement());
                return () -> { assertSame(owner.get(), Thread.currentThread()); assertTrue(fiber.isTerminal()); assertEquals(1, stage.getAndIncrement()); };
            }).await(WAIT);
            assertEquals("42", Engine.write(result.value)); assertEquals(2, stage.get());
            assertNotSame(Thread.currentThread(), owner.get());
        } finally { stop(executor); }
    }

    @Test void failedCompilationDoesNotEnrollAndRuntimeFailureStillRetiresTheScope() throws Exception {
        AtomicInteger opens = new AtomicInteger(), closes = new AtomicInteger();
        SchemeExecutor executor = executor();
        try {
            for (String source : List.of("(", "(car 1)")) {
                SchemeExecutor.Execution execution = executor.submit("failed.ss", source, fiber -> {
                    opens.incrementAndGet();
                    return () -> { assertTrue(fiber.isTerminal()); closes.incrementAndGet(); };
                });
                assertInstanceOf(Source.Error.class, assertThrows(ExecutionException.class, () -> execution.await(WAIT)).getCause());
            }
            assertEquals(1, opens.get()); assertEquals(1, closes.get());
        } finally { stop(executor); }
    }

    @Test void setupFailuresAndNullScopesReleaseTheUnstartedFiberCapacity() throws Exception {
        IOException denied = new IOException("enrollment failed");
        SchemeExecutor executor = executor();
        try {
            for (int i = 0; i < 8; i++) {
                SchemeExecutor.Execution execution = executor.submit("denied.ss", "(error 'unreachable)", fiber -> { throw denied; });
                assertSame(denied, assertThrows(ExecutionException.class, () -> execution.await(WAIT)).getCause());
            }
            SchemeExecutor.Execution missing = executor.submit("null.ss", "42", fiber -> null);
            assertInstanceOf(NullPointerException.class, assertThrows(ExecutionException.class, () -> missing.await(WAIT)).getCause());
            assertEquals("42", Engine.write(executor.submit("valid.ss", "42").await(WAIT).value));
        } finally { stop(executor); }
        assertNull(executor.terminationFailure());
    }

    @Test void queuedCancellationDoesNotCreateAnEnrollmentScope() throws Exception {
        AtomicInteger opens = new AtomicInteger();
        SchemeExecutor executor = executor();
        try {
            SchemeExecutor.Execution a = executor.submit("a.ss", IMPORT + "(await)"); token();
            SchemeExecutor.Execution b = executor.submit("b.ss", IMPORT + "(await)"); token();
            SchemeExecutor.Execution queued = executor.submit("queued.ss", "(", fiber -> { opens.incrementAndGet(); return () -> {}; });
            queued.cancel(); assertThrows(CancellationException.class, () -> queued.await(WAIT));
            assertEquals(0, opens.get()); a.cancel(); b.cancel();
        } finally { stop(executor); }
    }

    @Test void scopeRetirementPrecedesCompletionAndDoesNotHoldTheAdmissionMonitor() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        SchemeExecutor executor = new SchemeExecutor(text -> {}, Map.of(), List.of(), 1, 1, 128);
        try {
            SchemeExecutor.Execution execution = executor.submit("scope.ss", "42", fiber -> () -> {
                entered.countDown(); if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("test retirement stalled");
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS)); assertFalse(execution.isFinished());
            assertThrows(RejectedExecutionException.class, () -> executor.submit("overflow.ss", "1"));
            release.countDown(); assertEquals("42", Engine.write(execution.await(WAIT).value));
        } finally { release.countDown(); stop(executor); }
    }

    @Test void cancellationRetiresPendingResourcesBeforeTheExecutionScope() throws Exception {
        AtomicInteger closes = new AtomicInteger();
        SchemeExecutor executor = executor();
        try {
            SchemeExecutor.Execution execution = executor.submit("cancel.ss", IMPORT + "(await) (await)", fiber -> () -> {
                assertTrue(fiber.isTerminal()); assertEquals(1, resources.get()); closes.incrementAndGet();
            });
            PendingToken pending = token(); execution.cancel();
            assertEquals("cancelled", ((Source.Error) assertThrows(ExecutionException.class, () -> execution.await(WAIT)).getCause()).code);
            assertEquals(1, closes.get()); assertFalse(pending.succeed(List.of(Value.TRUE))); assertTrue(tokens.isEmpty());
        } finally { stop(executor); }
    }

    @Test void ordinaryScopeCloseFailureFailsTheExecutionButKeepsTheExecutorUsable() throws Exception {
        IOException cleanup = new IOException("scope cleanup failed");
        SchemeExecutor executor = executor();
        try {
            SchemeExecutor.Execution execution = executor.submit("cleanup.ss", "42", fiber -> () -> { throw cleanup; });
            assertSame(cleanup, assertThrows(ExecutionException.class, () -> execution.await(WAIT)).getCause());
            assertEquals("42", Engine.write(executor.submit("valid.ss", "42").await(WAIT).value));
        } finally { stop(executor); }
        assertNull(executor.terminationFailure());
    }

    @Test void fatalScopeFailureStopsAdmissionAndRetiresOtherScopesAndPendingResources() throws Exception {
        AssertionError fatal = new AssertionError("fatal scope cleanup");
        AtomicInteger closes = new AtomicInteger();
        SchemeExecutor executor = executor();
        try {
            SchemeExecutor.Execution waiting = executor.submit("waiting.ss", IMPORT + "(await)", fiber -> closes::incrementAndGet);
            PendingToken pending = token();
            SchemeExecutor.Execution failing = executor.submit("fatal.ss", "42", fiber -> () -> { throw fatal; });
            assertSame(fatal, assertThrows(ExecutionException.class, () -> failing.await(WAIT)).getCause());
            assertTrue(executor.awaitTermination(WAIT)); assertSame(fatal, executor.terminationFailure());
            assertThrows(ExecutionException.class, () -> waiting.await(WAIT));
            assertThrows(RejectedExecutionException.class, () -> executor.submit("closed.ss", "1"));
            assertEquals(1, resources.get()); assertEquals(1, closes.get()); assertFalse(pending.succeed(List.of(Value.TRUE)));
        } finally { stop(executor); }
    }

    @Test void shutdownDuringTrustedSetupClosesTheReturnedScopeAndSkipsUserEffects() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger effects = new AtomicInteger(), closes = new AtomicInteger();
        SchemeExecutor executor = new SchemeExecutor(text -> effects.incrementAndGet(), Map.of(), List.of());
        try {
            SchemeExecutor.Execution execution = executor.submit("closing.ss", "(display 1)", fiber -> {
                entered.countDown(); if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("test setup stalled");
                return () -> { assertTrue(fiber.isTerminal()); closes.incrementAndGet(); };
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS)); executor.close(); release.countDown();
            assertTrue(executor.awaitTermination(WAIT)); assertThrows(ExecutionException.class, () -> execution.await(WAIT));
            assertEquals(0, effects.get()); assertEquals(1, closes.get());
        } finally { release.countDown(); stop(executor); }
    }

    @Test void fatalScopeCloseErrorTakesPriorityOverAnExistingLanguageFailure() throws Exception {
        AssertionError fatal = new AssertionError("fatal close after language failure");
        SchemeExecutor executor = executor();
        try {
            SchemeExecutor.Execution execution = executor.submit("failure.ss", "(car 1)", fiber -> () -> { throw fatal; });
            assertSame(fatal, assertThrows(ExecutionException.class, () -> execution.await(WAIT)).getCause());
            assertTrue(executor.awaitTermination(WAIT)); assertSame(fatal, executor.terminationFailure());
            assertTrue(java.util.Arrays.stream(fatal.getSuppressed()).anyMatch(Source.Error.class::isInstance));
            assertThrows(RejectedExecutionException.class, () -> executor.submit("late.ss", "1"));
        } finally { stop(executor); }
    }

    @Test void fatalShutdownScopeCleanupStillCompletesAllOtherExecutions() throws Exception {
        AssertionError fatal = new AssertionError("fatal shutdown scope");
        AtomicInteger closes = new AtomicInteger();
        SchemeExecutor executor = executor();
        try {
            SchemeExecutor.Execution a = executor.submit("a.ss", IMPORT + "(await)", fiber -> () -> { throw fatal; }); token();
            SchemeExecutor.Execution b = executor.submit("b.ss", IMPORT + "(await)", fiber -> closes::incrementAndGet); token();
            SchemeExecutor.Execution queued = executor.submit("queued.ss", "(");
            executor.close(); assertTrue(executor.awaitTermination(WAIT));
            assertSame(fatal, executor.terminationFailure()); assertEquals(1, closes.get()); assertEquals(2, resources.get());
            assertThrows(ExecutionException.class, () -> a.await(WAIT));
            assertThrows(ExecutionException.class, () -> b.await(WAIT));
            assertThrows(ExecutionException.class, () -> queued.await(WAIT));
            assertTrue(a.isFinished() && b.isFinished() && queued.isFinished());
        } finally { stop(executor); }
    }
}
