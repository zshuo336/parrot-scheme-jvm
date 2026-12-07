package parrot.lang.scheme;

import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SchemeExecutorTest {
    private static final Duration TIMEOUT=Duration.ofSeconds(10);
    private static final String IMPORT="(import (rnrs) (parrot wait)) ";
    private final BlockingQueue<PendingToken> pending=new LinkedBlockingQueue<>();
    private final AtomicInteger cancels=new AtomicInteger(),closes=new AtomicInteger();
    private final AtomicReference<Thread> calling=new AtomicReference<>(),closing=new AtomicReference<>();

    private NativeLibrary library(Duration timeout) {
        return library(timeout, new CountDownLatch(0));
    }
    private NativeLibrary library(Duration timeout, CountDownLatch allowReturn) {
        return new NativeLibrary("parrot wait",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                calling.set(Thread.currentThread());
                PendingToken token=context.pending(timeout,cancels::incrementAndGet,()-> {
                    closing.set(Thread.currentThread()); closes.incrementAndGet();
                });
                pending.add(token);
                if (!allowReturn.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Host return stalled");
                return HostOutcome.pending(token);
            })));
    }
    private SchemeExecutor executor(int capacity,int parallelism) {
        return new SchemeExecutor(text->{},Map.of(),List.of(library(TIMEOUT)),capacity,parallelism,128);
    }
    private PendingToken token() throws Exception {
        PendingToken token=pending.poll(10,TimeUnit.SECONDS); assertNotNull(token,"Host was never invoked"); return token;
    }
    private void stop(SchemeExecutor executor) throws Exception {
        executor.close(); assertTrue(executor.awaitTermination(TIMEOUT),"Owner did not terminate");
    }
    private String result(SchemeExecutor.Execution execution) throws Exception {
        return Engine.write(execution.await(TIMEOUT).value);
    }

    @Test void queuedPauseSkipsAdmissionAndStaleReceiptCannotResumeTheNextPause() throws Exception {
        SchemeExecutor executor=executor(4,1);
        try {
            var holding=executor.submit("holding.ss",IMPORT+"(await)");
            var gate=token();
            AtomicInteger setups=new AtomicInteger();
            var queued=executor.submit("queued.ss","(+ 20 22)",f->{setups.incrementAndGet(); return ()->{};});
            var first=queued.requestPause();
            assertSame(first,queued.requestPause());
            assertTrue(first.awaitPaused(Duration.ZERO));
            assertTrue(first.resume());
            var second=queued.requestPause();
            assertFalse(first.resume());
            assertFalse(first.awaitPaused(Duration.ZERO));
            var sibling=executor.submit("sibling.ss","7");
            assertTrue(gate.succeed(List.of(Value.TRUE)));
            assertEquals("#t",result(holding));
            assertEquals("7",result(sibling));
            assertEquals(0,setups.get());
            assertTrue(second.awaitPaused(Duration.ZERO));
            assertTrue(second.resume());
            assertEquals("42",result(queued));
            assertEquals(1,setups.get());
            assertThrows(IllegalStateException.class,queued::requestPause);
        } finally { stop(executor); }
    }

    @Test void pendingPauseWaitsForRetirementAndResumeContinuesTheSameComputation() throws Exception {
        CountDownLatch allowReturn = new CountDownLatch(1);
        SchemeExecutor executor = new SchemeExecutor(text -> {}, Map.of(), List.of(library(TIMEOUT, allowReturn)), 4, 2, 4096);
        try {
            var execution=executor.submit("sum.ss",IMPORT+"(+ (await) (await))");
            var first=token();
            var receipt=execution.requestPause();
            assertFalse(receipt.awaitPaused(Duration.ZERO));
            assertTrue(first.succeed(List.of(new Value.Int(17))));
            // The callback returns an already-completed token after the pause request.
            allowReturn.countDown();
            assertTrue(receipt.awaitPaused(TIMEOUT));
            assertEquals(1,closes.get());
            assertSame(calling.get(),closing.get());
            assertEquals("9",result(executor.submit("sibling.ss","9")));
            assertNull(pending.poll());
            assertTrue(receipt.resume());
            assertTrue(token().succeed(List.of(new Value.Int(25))));
            assertEquals("42",result(execution));
            assertEquals(2,closes.get());
        } finally { allowReturn.countDown(); stop(executor); }
    }

    @Test void pauseDuringSetupAndCancellationRetireTheAcquiredScopeWithoutRunningTheProgram() throws Exception {
        SchemeExecutor executor=executor(3,2);
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        AtomicInteger retired=new AtomicInteger();
        try {
            var execution=executor.submit("setup.ss",IMPORT+"(await)",f->{
                entered.countDown();
                if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("setup stalled");
                return retired::incrementAndGet;
            });
            assertTrue(entered.await(10,TimeUnit.SECONDS));
            var receipt=execution.requestPause();
            assertFalse(receipt.awaitPaused(Duration.ZERO));
            release.countDown();
            assertTrue(receipt.awaitPaused(TIMEOUT));
            assertTrue(execution.cancel());
            assertFalse(receipt.resume());
            assertThrows(ExecutionException.class,()->execution.await(TIMEOUT));
            assertEquals(1,retired.get());
            assertNull(pending.poll());
        } finally { release.countDown(); stop(executor); }
    }

    @Test void pendingDeadlineRemainsLiveDuringPauseRequest() throws Exception {
        var executor=new SchemeExecutor(s->{},Map.of(),List.of(library(Duration.ofMillis(400))));
        try {
            var execution=executor.submit("deadline.ss",IMPORT+"(await)");
            token();
            var receipt=execution.requestPause();
            assertFalse(receipt.awaitPaused(TIMEOUT));
            var problem=assertThrows(ExecutionException.class,()->execution.await(TIMEOUT));
            assertEquals("host-timeout",((Source.Error)problem.getCause()).code);
            assertEquals(1,cancels.get());
            assertEquals(1,closes.get());
            assertFalse(receipt.resume());
        } finally { stop(executor); }
    }

    @Test void shutdownWakesAnOutstandingPauseAndRetiresPendingOperations() throws Exception {
        SchemeExecutor executor=executor(3,1);
        try {
            var execution=executor.submit("pending.ss",IMPORT+"(await)");
            token();
            var receipt=execution.requestPause();
            var queued=executor.submit("later.ss","(");
            var queuedReceipt=queued.requestPause();
            assertTrue(queuedReceipt.awaitPaused(Duration.ZERO));
            executor.close();
            assertFalse(receipt.awaitPaused(TIMEOUT));
            assertFalse(queuedReceipt.resume());
            assertTrue(executor.awaitTermination(TIMEOUT));
            assertTrue(execution.isFinished() && queued.isFinished());
            assertEquals(1,closes.get());
            assertEquals(1,cancels.get());
        } finally { stop(executor); }
    }

    @Test void concurrentSubmissionsUseOneOwnerAndKeepTheirGlobalsIndependent() throws Exception {
        SchemeExecutor executor=executor(8,4);
        try {
            SchemeExecutor.Execution first=executor.submit("a.ss",IMPORT+"(define x 40) (+ x (await))");
            SchemeExecutor.Execution second=executor.submit("b.ss",IMPORT+"(define x 90) (+ x (await))");
            PendingToken a=token(),b=token();
            assertEquals(a.engineId,b.engineId); assertNotEquals(a.fiberId,b.fiberId);
            assertNotSame(Thread.currentThread(),calling.get());
            assertTrue(b.succeed(List.of(new Value.Int(2)))); assertEquals("92",result(second));
            assertFalse(first.isFinished()); assertTrue(a.succeed(List.of(new Value.Int(2))));
            assertEquals("42",result(first)); assertSame(calling.get(),closing.get()); assertEquals(2,closes.get());
        } finally { stop(executor); }
    }

    @Test void admissionCountsWaitingAndQueuedExecutionsAndReleasesSlotsAfterCleanup() throws Exception {
        SchemeExecutor executor=executor(2,1);
        try {
            SchemeExecutor.Execution first=executor.submit("first.ss",IMPORT+"(await)"); PendingToken a=token();
            SchemeExecutor.Execution second=executor.submit("second.ss","(+ 20 22)");
            assertThrows(RejectedExecutionException.class,()->executor.submit("overflow.ss","0"));
            assertTrue(a.succeed(List.of(new Value.Int(1)))); assertEquals("1",result(first));
            assertEquals("42",result(second)); assertEquals(1,closes.get());
            assertEquals("3",result(executor.submit("replacement.ss","(+ 1 2)")));
        } finally { stop(executor); }
    }

    @Test void cancellingQueuedCodeSkipsCompilationAndDoesNotWaitForActiveCapacity() throws Exception {
        SchemeExecutor executor=executor(2,1);
        try {
            SchemeExecutor.Execution active=executor.submit("active.ss",IMPORT+"(await)"); PendingToken a=token();
            SchemeExecutor.Execution queued=executor.submit("invalid.ss","(");
            assertTrue(queued.cancel()); assertFalse(queued.cancel());
            assertThrows(CancellationException.class,()->queued.await(TIMEOUT));
            assertFalse(active.isFinished()); assertEquals(0,closes.get());
            assertTrue(a.succeed(List.of(Value.TRUE))); assertEquals("#t",result(active));
        } finally { stop(executor); }
    }

    @Test void cancellingSuspendedCodePreventsTheNextEffectAndCompletesAfterRetirement() throws Exception {
        SchemeExecutor executor=executor(2,1);
        try {
            SchemeExecutor.Execution execution=executor.submit("cancel.ss",IMPORT+"(await) (await)"); PendingToken a=token();
            assertTrue(execution.cancel());
            ExecutionException error=assertThrows(ExecutionException.class,()->execution.await(TIMEOUT));
            assertEquals("cancelled",((Source.Error)error.getCause()).code);
            assertEquals(1,cancels.get()); assertEquals(1,closes.get()); assertTrue(pending.isEmpty());
            assertTrue(a.isRetired()); assertFalse(a.succeed(List.of(Value.TRUE)));
            assertFalse(execution.cancel());
        } finally { stop(executor); }
    }

    @Test void timeoutWakesTheOwnerWithoutAnotherSubmissionAndStillRunsSchemeHandlers() throws Exception {
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library(Duration.ofMillis(30))));
        try {
            SchemeExecutor.Execution execution=executor.submit("timeout.ss",IMPORT
                +"(guard (e ((assertion-violation? e) 'expired)) (await))");
            PendingToken a=token(); assertEquals("expired",result(execution));
            assertEquals(PendingToken.State.TIMED_OUT,a.state()); assertEquals(1,cancels.get()); assertEquals(1,closes.get());
        } finally { stop(executor); }
    }

    @Test void compilationAndRuntimeFailuresDoNotPoisonOtherExecutions() throws Exception {
        SchemeExecutor executor=executor(4,2);
        try {
            SchemeExecutor.Execution invalid=executor.submit("invalid.ss","(");
            SchemeExecutor.Execution failed=executor.submit("failed.ss","(car 1)");
            assertInstanceOf(Source.Error.class,assertThrows(ExecutionException.class,()->invalid.await(TIMEOUT)).getCause());
            assertInstanceOf(Source.Error.class,assertThrows(ExecutionException.class,()->failed.await(TIMEOUT)).getCause());
            assertEquals("42",result(executor.submit("valid.ss","(+ 40 2)")));
        } finally { stop(executor); }
        assertNull(executor.terminationFailure());
    }

    @Test void aRunnableFiberDoesNotStarveAnAlreadyWaitingFiber() throws Exception {
        SchemeExecutor executor=executor(4,2);
        try {
            SchemeExecutor.Execution infinite=executor.submit("loop.ss","(let loop () (loop))",Long.MAX_VALUE,List.of("loop.ss"));
            SchemeExecutor.Execution waiting=executor.submit("waiting.ss",IMPORT+"(await)"); PendingToken a=token();
            assertTrue(a.succeed(List.of(new Value.Int(42)))); assertEquals("42",result(waiting));
            assertFalse(infinite.isFinished()); assertTrue(infinite.cancel());
            assertThrows(ExecutionException.class,()->infinite.await(TIMEOUT));
        } finally { stop(executor); }
    }

    @Test void closeRejectsNewWorkAndRetiresAllActiveAndQueuedWorkOnTheOwner() throws Exception {
        SchemeExecutor executor=executor(4,2);
        try {
            SchemeExecutor.Execution first=executor.submit("a.ss",IMPORT+"(await)"); token();
            SchemeExecutor.Execution second=executor.submit("b.ss",IMPORT+"(await)"); token();
            SchemeExecutor.Execution queued=executor.submit("queued.ss","(");
            executor.close();
            assertThrows(RejectedExecutionException.class,()->executor.submit("new.ss","1"));
            assertTrue(executor.awaitTermination(TIMEOUT));
            assertThrows(ExecutionException.class,()->first.await(TIMEOUT));
            assertThrows(ExecutionException.class,()->second.await(TIMEOUT));
            assertThrows(CancellationException.class,()->queued.await(TIMEOUT));
            assertEquals(2,cancels.get()); assertEquals(2,closes.get()); assertSame(calling.get(),closing.get());
            assertNull(executor.terminationFailure());
        } finally { stop(executor); }
    }

    @Test void completionIsNotPublishedBeforeAnActiveResourceFinishesClosing() throws Exception {
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        NativeLibrary library=new NativeLibrary("parrot wait",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken a=context.pending(TIMEOUT,()->{},()-> {
                    entered.countDown(); if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Test cleanup stalled");
                }); pending.add(a); return HostOutcome.pending(a);
            })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library));
        try {
            SchemeExecutor.Execution execution=executor.submit("closing.ss",IMPORT+"(await)");
            assertTrue(token().succeed(List.of(Value.TRUE))); assertTrue(entered.await(10,TimeUnit.SECONDS));
            assertFalse(execution.isFinished());
            assertThrows(TimeoutException.class,()->execution.await(Duration.ZERO));
            release.countDown(); assertEquals("#t",result(execution));
        } finally { release.countDown(); stop(executor); }
    }

    @Test void ordinaryCleanupFailureIsReportedAndOtherWorkRemainsUsable() throws Exception {
        NativeLibrary library=new NativeLibrary("parrot wait",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken a=context.pending(TIMEOUT,()->{},()-> { throw new java.io.IOException("cleanup failed"); });
                pending.add(a); return HostOutcome.pending(a);
            })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library));
        try {
            SchemeExecutor.Execution execution=executor.submit("cleanup.ss",IMPORT+"(await)");
            token().succeed(List.of(Value.TRUE));
            Source.Error error=(Source.Error)assertThrows(ExecutionException.class,()->execution.await(TIMEOUT)).getCause();
            assertEquals("host",error.code); assertEquals(1,error.getSuppressed().length);
            assertEquals("42",result(executor.submit("ok.ss","42")));
        } finally { stop(executor); }
    }

    @Test void severeHostFailureStopsAdmissionAndReleasesOtherPendingOperations() throws Exception {
        AssertionError fatal=new AssertionError("synthetic fatal host failure");
        NativeLibrary library=new NativeLibrary("parrot fatal",List.of(BigInteger.ONE),Map.of("fail",
            new NativeLibrary.Function(0,0,(args,source)-> { throw fatal; })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library(TIMEOUT),library),4,2,128);
        try {
            SchemeExecutor.Execution waiting=executor.submit("wait.ss",IMPORT+"(await)"); PendingToken a=token();
            SchemeExecutor.Execution failed=executor.submit("fatal.ss","(import (rnrs) (parrot fatal)) (fail)");
            assertSame(fatal,assertThrows(ExecutionException.class,()->failed.await(TIMEOUT)).getCause());
            assertTrue(executor.awaitTermination(TIMEOUT)); assertSame(fatal,executor.terminationFailure());
            assertTrue(waiting.isFinished()); assertTrue(a.isRetired()); assertEquals(1,cancels.get()); assertEquals(1,closes.get());
            assertThrows(RejectedExecutionException.class,()->executor.submit("new.ss","0"));
        } finally { stop(executor); }
    }

    @Test void ownerCallbacksCannotWaitOnTheirOwnExecutor() throws Exception {
        AtomicReference<SchemeExecutor> reference=new AtomicReference<>();
        AtomicInteger checked=new AtomicInteger();
        SchemeExecutor executor=new SchemeExecutor(text-> {
            SchemeExecutor current=reference.get();
            assertThrows(IllegalStateException.class,()->current.awaitTermination(Duration.ZERO));
            SchemeExecutor.Execution submitted=current.submit("child.ss","42");
            assertThrows(IllegalStateException.class,()->submitted.await(Duration.ZERO)); checked.incrementAndGet();
        },Map.of(),List.of()); reference.set(executor);
        try {
            assertEquals("#<unspecified>",result(executor.submit("output.ss","(display 1)")));
            assertEquals(1,checked.get());
        } finally { stop(executor); }
    }

    @Test void commandLineIsSnapshottedAndMultipleValuesAndExitStatusArePreserved() throws Exception {
        SchemeExecutor executor=executor(4,2);
        try {
            java.util.ArrayList<String> arguments=new java.util.ArrayList<>(List.of("argv.ss","original"));
            SchemeExecutor.Execution argv=executor.submit("argv.ss","(import (rnrs)) (command-line)",100000,arguments);
            arguments.set(1,"changed"); assertEquals("(\"argv.ss\" \"original\")",result(argv));
            Engine.Result multiple=executor.submit("multi.ss","(values 2 3)").await(TIMEOUT);
            assertEquals(2,multiple.values.size());
            assertEquals(7,executor.submit("exit.ss","(import (rnrs)) (exit 7)").await(TIMEOUT).exitStatus);
        } finally { stop(executor); }
    }

    @Test void repeatedIdleSubmissionAndEarlyCompletionDoNotLoseWakeups() throws Exception {
        NativeLibrary library=new NativeLibrary("parrot wait",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken a=context.pending(TIMEOUT,()->{},closes::incrementAndGet);
                assertTrue(a.succeed(List.of(new Value.Int(42)))); return HostOutcome.pending(a);
            })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library));
        try {
            for(int i=0;i<40;i++)assertEquals("42",result(executor.submit("early.ss",IMPORT+"(await)")));
            assertEquals(40,closes.get());
        } finally { stop(executor); }
    }

    @Test void invalidConfigurationAndWaitBoundsAreRejectedAndIdleCloseIsIdempotent() throws Exception {
        assertThrows(IllegalArgumentException.class,()->new SchemeExecutor(text->{},Map.of(),List.of(),0,1,128));
        assertThrows(IllegalArgumentException.class,()->new SchemeExecutor(text->{},Map.of(),List.of(),1,2,128));
        SchemeExecutor executor=executor(1,1);
        try {
            assertThrows(IllegalArgumentException.class,()->executor.submit("invalid.ss","1",0,List.of("invalid.ss")));
            assertThrows(IllegalArgumentException.class,()->executor.awaitTermination(Duration.ofNanos(-1)));
            assertFalse(executor.awaitTermination(Duration.ZERO));
        } finally { stop(executor); }
        stop(executor);
    }

    @Test void simultaneousSubmittersCannotExceedCapacity() throws Exception {
        SchemeExecutor executor=executor(4,4);
        java.util.concurrent.ExecutorService submitters=java.util.concurrent.Executors.newFixedThreadPool(8);
        CountDownLatch start=new CountDownLatch(1);
        try {
            List<java.util.concurrent.Future<SchemeExecutor.Execution>> requests=new java.util.ArrayList<>();
            for(int i=0;i<8;i++)requests.add(submitters.submit(()-> {
                start.await();
                try { return executor.submit("race.ss",IMPORT+"(await)"); }
                catch(RejectedExecutionException full) { return null; }
            }));
            start.countDown();
            List<SchemeExecutor.Execution> accepted=new java.util.ArrayList<>();
            for(java.util.concurrent.Future<SchemeExecutor.Execution> request:requests) {
                SchemeExecutor.Execution execution=request.get(10,TimeUnit.SECONDS);
                if(execution!=null)accepted.add(execution);
            }
            assertEquals(4,accepted.size());
            for(int i=0;i<4;i++)assertTrue(token().succeed(List.of(Value.TRUE)));
            for(SchemeExecutor.Execution execution:accepted)assertEquals("#t",result(execution));
            assertEquals(4,closes.get());
        } finally {
            start.countDown(); submitters.shutdownNow(); assertTrue(submitters.awaitTermination(10,TimeUnit.SECONDS)); stop(executor);
        }
    }

    @Test void cancellationAndCallbackRacesAlwaysReachOneCleanedTerminalResult() throws Exception {
        SchemeExecutor executor=executor(2,1);
        java.util.concurrent.ExecutorService racers=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for(int i=0;i<30;i++) {
                SchemeExecutor.Execution execution=executor.submit("race.ss",IMPORT+"(await)"); PendingToken a=token();
                CountDownLatch start=new CountDownLatch(1);
                java.util.concurrent.Future<?> cancellation=racers.submit(()-> { start.await(); return execution.cancel(); });
                java.util.concurrent.Future<?> callback=racers.submit(()-> { start.await(); return a.succeed(List.of(new Value.Int(42))); });
                start.countDown(); cancellation.get(10,TimeUnit.SECONDS); callback.get(10,TimeUnit.SECONDS);
                try { assertEquals("42",result(execution)); }
                catch(ExecutionException error) { assertEquals("cancelled",((Source.Error)error.getCause()).code); }
                assertTrue(execution.isFinished()); assertTrue(a.isRetired()); assertEquals(i+1,closes.get());
            }
        } finally {
            racers.shutdownNow(); assertTrue(racers.awaitTermination(10,TimeUnit.SECONDS)); stop(executor);
        }
    }

    @Test void closeReturnsWhileCleanupIsPendingAndTerminationWaitsForIt() throws Exception {
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        NativeLibrary library=new NativeLibrary("parrot wait",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken a=context.pending(TIMEOUT,()->{},()-> {
                    entered.countDown(); if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Test cleanup stalled");
                }); pending.add(a); return HostOutcome.pending(a);
            })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library));
        try {
            SchemeExecutor.Execution execution=executor.submit("shutdown.ss",IMPORT+"(await)"); token();
            executor.close(); assertTrue(entered.await(10,TimeUnit.SECONDS));
            assertFalse(executor.awaitTermination(Duration.ZERO)); assertFalse(execution.isFinished());
            release.countDown(); assertTrue(executor.awaitTermination(TIMEOUT)); assertTrue(execution.isFinished());
        } finally { release.countDown(); stop(executor); }
    }

    @Test void fatalCleanupStillRetiresOtherFibersBeforeTermination() throws Exception {
        AssertionError fatal=new AssertionError("synthetic fatal close"); AtomicInteger count=new AtomicInteger();
        NativeLibrary library=new NativeLibrary("parrot wait",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                int index=count.incrementAndGet();
                PendingToken a=context.pending(TIMEOUT,cancels::incrementAndGet,()-> {
                    closes.incrementAndGet(); if(index==1)throw fatal;
                }); pending.add(a); return HostOutcome.pending(a);
            })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library));
        try {
            SchemeExecutor.Execution first=executor.submit("a.ss",IMPORT+"(await)"); PendingToken a=token();
            SchemeExecutor.Execution second=executor.submit("b.ss",IMPORT+"(await)"); PendingToken b=token();
            a.succeed(List.of(Value.TRUE)); assertTrue(executor.awaitTermination(TIMEOUT));
            assertSame(fatal,executor.terminationFailure()); assertTrue(a.isRetired()); assertTrue(b.isRetired());
            assertTrue(first.isFinished()); assertTrue(second.isFinished()); assertEquals(2,closes.get()); assertEquals(1,cancels.get());
        } finally { stop(executor); }
    }
}
