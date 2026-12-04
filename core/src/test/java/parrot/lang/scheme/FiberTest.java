package parrot.lang.scheme;

import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class FiberTest {
    private static final String IMPORT="(import (rnrs) (parrot async)) ";
    private final AtomicLong clock=new AtomicLong(100);
    private final List<PendingToken> tokens=new ArrayList<>();
    private final AtomicInteger cancels=new AtomicInteger(), closes=new AtomicInteger();

    private Engine engine(NativeLibrary.AsyncBody body) {
        NativeLibrary library=new NativeLibrary("parrot async",List.of(BigInteger.ONE),Map.of(
            "wait-value",NativeLibrary.Function.asynchronous(0,0,body)));
        return new Engine(text->{},Map.of(),List.of(library));
    }
    private Engine engine() {
        return engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofNanos(10),cancels::incrementAndGet,closes::incrementAndGet);
            tokens.add(token); return HostOutcome.pending(token);
        });
    }
    private Engine.Fiber start(Engine engine,String source) {
        return engine.start("fiber.ss",source,1_000_000,new AtomicBoolean(),List.of("fiber.ss"),clock::get);
    }
    private void waiting(Engine.Fiber fiber) {
        for(int i=0;i<10000;i++) {
            if(fiber.runSlice(128)==Engine.FiberState.WAITING)return;
            if(fiber.isTerminal())fail("Expected waiting, got "+fiber.state()+": "+fiber.result().value);
        }
        fail("Fiber did not suspend");
    }
    private Engine.Result finish(Engine.Fiber fiber) {
        for(int i=0;i<10000&&!fiber.isTerminal();i++)
            assertNotEquals(Engine.FiberState.WAITING,fiber.runSlice(256),"Unexpected pending operation");
        assertTrue(fiber.isTerminal()); return fiber.result();
    }
    private <T> T worker(java.util.concurrent.Callable<T> action) throws Exception {
        FutureTask<T> task=new FutureTask<>(action); Thread thread=new Thread(task,"fiber-test-callback");
        thread.start();
        try { return task.get(5,TimeUnit.SECONDS); }
        finally { thread.interrupt(); thread.join(5000); assertFalse(thread.isAlive()); }
    }

    @Test void boundedSlicesPreserveTailRecursionAndIndependentMutableGlobals() {
        try(Engine engine=new Engine()) {
            Engine.Fiber a=start(engine,"(define n 0) (let loop ((i 1000)) (if (= i 0) n (begin (set! n (+ n 1)) (loop (- i 1)))))");
            Engine.Fiber b=start(engine,"(define n 90) (let loop ((i 1000)) (if (= i 0) n (begin (set! n (+ n 2)) (loop (- i 1)))))");
            int turns=0;
            while(!a.isTerminal()||!b.isTerminal()) {
                for(Engine.Fiber fiber:List.of(a,b))if(!fiber.isTerminal()) {
                    long previous=fiber.instructions(); fiber.runSlice(17);
                    assertTrue(fiber.instructions()-previous<=17);
                }
                assertTrue(++turns<10000);
            }
            assertEquals("1000",a.result().value.toString()); assertEquals("2090",b.result().value.toString());
            assertTrue(a.result().maxFrames<=2); assertTrue(b.result().maxFrames<=2);
        }
    }

    @Test void waitingPollsDoNotChargeInstructionsOrRepeatTheHostOperation() {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); long instructions=fiber.instructions();
            for(int i=0;i<1000;i++)assertEquals(Engine.FiberState.WAITING,fiber.runSlice(1));
            assertEquals(instructions,fiber.instructions()); assertEquals(1,tokens.size());
            assertEquals(10,fiber.pendingNanos());
            assertTrue(tokens.get(0).succeed(List.of(new Value.Int(42))));
            assertEquals("42",finish(fiber).value.toString()); assertEquals(0,cancels.get()); assertEquals(1,closes.get());
        }
    }

    @Test void callbackThreadsOnlyPublishAndTheDispatcherAloneRunsSchemeAndClosesResources() throws Exception {
        Thread owner=Thread.currentThread(); AtomicReference<Thread> closer=new AtomicReference<>();
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofNanos(10),()->{},()->closer.set(Thread.currentThread()));
            tokens.add(token); return HostOutcome.pending(token);
        }); Engine.Fiber fiber=start(engine,IMPORT+"(+ 1 (wait-value))")) {
            waiting(fiber); long previous=fiber.instructions();
            assertTrue(worker(()->tokens.get(0).succeed(List.of(new Value.Int(41)))));
            assertEquals(Engine.FiberState.WAITING,fiber.state()); assertEquals(previous,fiber.instructions()); assertNull(closer.get());
            assertEquals("42",finish(fiber).value.toString()); assertSame(owner,closer.get());
        }
    }

    @Test void immediateCompletionBeforePendingHandoffIsNotLost() {
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofNanos(10),cancels::incrementAndGet,closes::incrementAndGet);
            tokens.add(token); assertTrue(token.succeed(List.of(new Value.Int(42))));
            return HostOutcome.pending(token);
        }); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            assertEquals("42",finish(fiber).value.toString()); assertEquals(1,closes.get()); assertEquals(0,cancels.get());
        }
    }
    @Test void repeatedImmediateCompletionsKeepOneShotResultsAndRetirement() {
        AtomicInteger operations = new AtomicInteger();
        try (Engine engine = engine((context,args) -> {
            int number = operations.incrementAndGet();
            PendingToken token = context.pending(Duration.ofSeconds(2), cancels::incrementAndGet, closes::incrementAndGet);
            assertTrue(token.succeed(List.of(new Value.Int(number))));
            assertFalse(token.succeed(List.of(new Value.Int(-1))));
            return HostOutcome.pending(token);
        }); Engine.Fiber fiber = start(engine, IMPORT + "(let loop ((n 1000) (sum 0)) "
            + "(if (= n 0) sum (loop (- n 1) (+ sum (wait-value)))))")) {
            assertEquals("500500", finish(fiber).value.toString());
            assertEquals(1000, operations.get()); assertEquals(1000, closes.get()); assertEquals(0, cancels.get());
        }
    }

    @Test void doneFailedAndThrownHostExceptionsUseTheExistingValueAndConditionPaths() {
        try(Engine engine=engine((context,args)->HostOutcome.done(List.of(new Value.Int(2),new Value.Int(3))));
            Engine.Fiber fiber=start(engine,IMPORT+"(call-with-values wait-value list)")) {
            assertEquals("(2 3)",finish(fiber).value.toString());
        }
        try(Engine engine=engine((context,args)->HostOutcome.failed(context.failure("expected")));
            Engine.Fiber fiber=start(engine,IMPORT+"(guard (e ((assertion-violation? e) 'caught)) (wait-value))")) {
            assertEquals("caught",finish(fiber).value.toString());
        }
        try(Engine engine=engine((context,args)-> { throw new java.io.IOException("private details"); });
            Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            Source.Error error=assertThrows(Source.Error.class,()->finish(fiber));
            assertEquals("host",error.code); assertFalse(error.getMessage().contains("private details"));
            assertInstanceOf(java.io.IOException.class,error.getCause());
        }
    }

    @Test void resumedFailuresKeepSchemeHandlersAndDynamicWindOrdering() {
        String source=IMPORT+"(define events '()) (define (add x) (set! events (append events (list x)))) "
            +"(define result (guard (e ((assertion-violation? e) (add 'caught) 7)) "
            +"(dynamic-wind (lambda () (add 'before)) (lambda () (wait-value)) (lambda () (add 'after))))) (list result events)";
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,source)) {
            waiting(fiber); PendingToken token=tokens.get(0);
            assertTrue(token.fail(new Source.Error("host","expected",token.source)));
            assertEquals("(7 (before after caught))",finish(fiber).value.toString()); assertEquals(1,closes.get());
        }
    }

    @Test void continuationsAcrossSuspensionDoNotCloneTheUnderlyingOperation() {
        String source=IMPORT+"(let ((resume #f) (rounds 0)) (let ((value "
            +"(call/cc (lambda (k) (set! resume k) (wait-value))))) "
            +"(set! rounds (+ rounds 1)) (if (= rounds 1) (resume (+ value 1)) (list value rounds))))";
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,source)) {
            waiting(fiber); assertTrue(tokens.get(0).succeed(List.of(new Value.Int(41))));
            assertEquals("(42 2)",finish(fiber).value.toString()); assertEquals(1,tokens.size()); assertEquals(1,closes.get());
        }
    }

    @Test void repeatedAndLateCompletionsNeverResumeASecondOperation() {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(let* ((a (wait-value)) (b (wait-value))) (+ a b))")) {
            waiting(fiber); PendingToken first=tokens.get(0);
            assertTrue(first.succeed(List.of(new Value.Int(20)))); waiting(fiber);
            PendingToken second=tokens.get(1);
            assertEquals(first.engineId,second.engineId); assertEquals(first.fiberId,second.fiberId);
            assertEquals(first.generation,second.generation); assertTrue(second.operationId>first.operationId);
            assertFalse(first.succeed(List.of(new Value.Int(999))));
            assertFalse(first.fail(new Source.Error("host","late",first.source)));
            assertEquals(2,first.rejectedCompletions()); assertEquals(Engine.FiberState.WAITING,fiber.state());
            assertTrue(second.succeed(List.of(new Value.Int(22)))); assertEquals("42",finish(fiber).value.toString());
            assertEquals(2,closes.get()); assertEquals(0,cancels.get());
        }
    }

    @Test void completionSnapshotsProtectTheBundleFromLaterListMutation() {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(call-with-values wait-value list)")) {
            waiting(fiber); List<Value> values=new ArrayList<>(List.of(new Value.Int(42)));
            assertTrue(tokens.get(0).succeed(values)); values.clear();
            assertEquals("(42)",finish(fiber).value.toString());
        }
    }

    @Test void invalidResultsDoNotConsumeThePendingSlotAndZeroValuesArePreserved() {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(call-with-values wait-value list)")) {
            waiting(fiber); PendingToken token=tokens.get(0);
            assertThrows(IllegalArgumentException.class,()->token.succeed(java.util.Collections.nCopies(4097,Value.TRUE)));
            assertThrows(NullPointerException.class,()->token.succeed(java.util.Arrays.asList(Value.TRUE,null)));
            assertEquals(PendingToken.State.PENDING,token.state()); assertTrue(token.succeed(List.of()));
            assertEquals("()",finish(fiber).value.toString());
        }
    }

    @Test void deadlineExpiresOnTheOwnerAndCancelsAndClosesExactlyOnce() {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); PendingToken token=tokens.get(0); clock.set(110);
            Source.Error error=assertThrows(Source.Error.class,()->finish(fiber));
            assertEquals("host-timeout",error.code); assertEquals(PendingToken.State.TIMED_OUT,token.state());
            assertEquals(1,cancels.get()); assertEquals(1,closes.get()); assertTrue(token.isRetired());
            assertFalse(token.succeed(List.of(Value.TRUE))); fiber.close();
            assertEquals(1,cancels.get()); assertEquals(1,closes.get());
        }
    }

    @Test void aLateCallbackTriggersTimeoutEvenBeforeTheOwnerHasPolled() throws Exception {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(guard (e ((assertion-violation? e) 'timeout)) (wait-value))")) {
            waiting(fiber); clock.set(110); PendingToken token=tokens.get(0);
            assertFalse(worker(()->token.succeed(List.of(Value.TRUE))));
            assertEquals(PendingToken.State.TIMED_OUT,token.state()); assertEquals(0,cancels.get());
            assertEquals("timeout",finish(fiber).value.toString()); assertEquals(1,cancels.get()); assertEquals(1,closes.get());
        }
    }

    @Test void completionBeforeDeadlineWinsEvenWhenResumedAfterDeadline() {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); clock.set(109); assertTrue(tokens.get(0).succeed(List.of(new Value.Int(42))));
            clock.set(200); assertEquals("42",finish(fiber).value.toString()); assertEquals(0,cancels.get());
        }
    }

    @Test void cancellationCannotBeCaughtAndPreventsAnyFollowingHostSubmission() throws Exception {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(guard (e (else 'caught)) (wait-value) (wait-value))")) {
            waiting(fiber); worker(()-> { fiber.cancel(); return true; });
            Source.Error error=assertThrows(Source.Error.class,()->finish(fiber));
            assertEquals("cancelled",error.code); assertEquals(Engine.FiberState.CANCELLED,fiber.state());
            assertEquals(1,tokens.size()); assertEquals(1,cancels.get()); assertEquals(1,closes.get());
            assertFalse(tokens.get(0).succeed(List.of(Value.TRUE)));
        }
    }

    @Test void cancellationAfterPublicationDiscardsTheResultAndStillClosesOnce() {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value) (wait-value)")) {
            waiting(fiber); assertTrue(tokens.get(0).succeed(List.of(Value.TRUE))); fiber.cancel();
            assertEquals("cancelled",assertThrows(Source.Error.class,()->finish(fiber)).code);
            assertEquals(1,tokens.size()); assertEquals(1,closes.get()); assertEquals(0,cancels.get());
        }
    }

    @Test void duplicateCallbacksRaceForOneTerminalStateAndOneResourceClose() throws Exception {
        for(int iteration=0;iteration<32;iteration++) {
            try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
                waiting(fiber); PendingToken token=tokens.get(tokens.size()-1);
                CountDownLatch start=new CountDownLatch(1); AtomicInteger winners=new AtomicInteger();
                List<Thread> callbacks=new ArrayList<>();
                for(int n=1;n<=2;n++) {
                    final int value=n;
                    Thread callback=new Thread(()-> {
                        try { assertTrue(start.await(5,TimeUnit.SECONDS)); if(token.succeed(List.of(new Value.Int(value))))winners.incrementAndGet(); }
                        catch(InterruptedException error) { Thread.currentThread().interrupt(); }
                    },"fiber-test-race"); callbacks.add(callback); callback.start();
                }
                try { start.countDown(); for(Thread callback:callbacks)callback.join(5000); }
                finally { for(Thread callback:callbacks)if(callback.isAlive()) { callback.interrupt(); callback.join(5000); } }
                assertTrue(callbacks.stream().noneMatch(Thread::isAlive)); assertEquals(1,winners.get());
                assertTrue(List.of("1","2").contains(finish(fiber).value.toString())); assertTrue(token.isRetired());
            }
        }
        assertEquals(32,closes.get()); assertEquals(0,cancels.get());
    }

    @Test void returningAnotherFibersTokenFailsWithoutTouchingItsOperation() {
        AtomicReference<PendingToken> first=new AtomicReference<>();
        try(Engine engine=engine((context,args)-> {
            if(first.get()!=null)return HostOutcome.pending(first.get());
            PendingToken token=context.pending(Duration.ofNanos(10),cancels::incrementAndGet,closes::incrementAndGet);
            first.set(token); return HostOutcome.pending(token);
        }); Engine.Fiber a=start(engine,IMPORT+"(wait-value)")) {
            waiting(a);
            try(Engine.Fiber b=start(engine,IMPORT+"(wait-value)")) {
                assertEquals("host",assertThrows(Source.Error.class,()->finish(b)).code);
                assertEquals(PendingToken.State.PENDING,first.get().state()); assertEquals(0,closes.get());
                assertTrue(first.get().succeed(List.of(new Value.Int(42)))); assertEquals("42",finish(a).value.toString());
            }
        }
    }

    @Test void abandonedPendingRegistrationsAreCancelledOnDoneNullFailureAndDoubleRegistration() {
        for(int mode=0;mode<4;mode++) {
            final int behavior=mode;
            try(Engine engine=engine((context,args)-> {
                PendingToken token=context.pending(Duration.ofNanos(10),cancels::incrementAndGet,closes::incrementAndGet);
                tokens.add(token);
                if(behavior==0)return HostOutcome.done(List.of(Value.TRUE));
                if(behavior==1)return null;
                if(behavior==2)throw new java.io.IOException("failure");
                context.pending(Duration.ofNanos(10),()->{},()->{}); return HostOutcome.pending(token);
            }); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
                assertEquals("host",assertThrows(Source.Error.class,()->finish(fiber)).code);
                assertEquals(PendingToken.State.ABANDONED,tokens.get(tokens.size()-1).state());
            }
        }
        assertEquals(4,cancels.get()); assertEquals(4,closes.get());
    }

    @Test void invocationContextsCannotRegisterOperationsAfterReturning() throws Exception {
        AtomicReference<HostCallContext> invocation=new AtomicReference<>();
        try(Engine engine=engine((context,args)-> { invocation.set(context); return HostOutcome.done(List.of(Value.TRUE)); });
            Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            assertEquals("#t",finish(fiber).value.toString());
            assertThrows(IllegalStateException.class,()->invocation.get().pending(Duration.ofSeconds(1),()->{},()->{}));
            assertTrue(worker(()-> {
                assertThrows(IllegalStateException.class,()->invocation.get().pending(Duration.ofSeconds(1),()->{},()->{})); return true;
            }));
        }
    }

    @Test void engineOwnershipFiberLimitAndTerminalReleaseAreEnforced() throws Exception {
        try(Engine engine=new Engine()) {
            List<Engine.Fiber> live=new ArrayList<>();
            for(int i=0;i<4;i++)live.add(start(engine,"42"));
            assertThrows(IllegalStateException.class,()->start(engine,"42"));
            Engine.Fiber first=live.get(0);
            assertTrue(worker(()-> {
                assertThrows(IllegalStateException.class,()->engine.start("wrong.ss","42"));
                assertThrows(IllegalStateException.class,()->first.runSlice(1));
                assertThrows(IllegalStateException.class,first::close); return true;
            }));
            assertEquals("42",finish(first).value.toString());
            try(Engine.Fiber replacement=start(engine,"43")) { assertEquals("43",finish(replacement).value.toString()); }
        }
    }

    @Test void closeReleasesPendingAndFileResourcesAndTheEngineCannotBeReused(@TempDir Path directory) {
        AtomicReference<Ports.Port> port=new AtomicReference<>();
        NativeLibrary library=new NativeLibrary("parrot async",List.of(BigInteger.ONE),Map.of(
            "wait-value",NativeLibrary.Function.asynchronous(1,1,(context,args)-> {
                port.set((Ports.Port)args.get(0));
                PendingToken token=context.pending(Duration.ofNanos(10),cancels::incrementAndGet,closes::incrementAndGet);
                tokens.add(token); return HostOutcome.pending(token);
            })));
        Engine engine=new Engine(text->{},Map.of(),List.of(library));
        String path=Engine.write(new Value.Str(directory.resolve("owned.bin").toString(),false));
        Engine.Fiber fiber=start(engine,IMPORT+"(define p (open-file-output-port "+path+")) (put-u8 p 7) (wait-value p)");
        waiting(fiber); engine.close(); engine.close();
        assertEquals(Engine.FiberState.CANCELLED,fiber.state()); assertEquals(1,cancels.get()); assertEquals(1,closes.get());
        assertThrows(Source.Error.class,()->port.get().put(8,tokens.get(0).source));
        assertThrows(IllegalStateException.class,()->engine.start("closed.ss","42"));
    }

    @Test void cancelAndCloseHookFailuresAreReportedAndDoNotSkipOtherCleanup() {
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofNanos(10),()-> { cancels.incrementAndGet(); throw new IllegalStateException("cancel failed"); },
                ()-> { closes.incrementAndGet(); throw new java.io.IOException("close failed"); });
            tokens.add(token); return HostOutcome.pending(token);
        }); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); fiber.cancel();
            Source.Error error=assertThrows(Source.Error.class,()->finish(fiber));
            assertEquals("cancelled",error.code); assertEquals(2,fiber.cleanupFailures().size());
            assertEquals(1,error.getSuppressed().length); assertEquals(1,cancels.get()); assertEquals(1,closes.get());
            fiber.close(); assertEquals(1,closes.get());
        }
    }

    @Test void failedCloseAfterSuccessfulCompletionCannotBecomeSilentSuccess() {
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofNanos(10),()->{},()-> { throw new java.io.IOException("close failed"); });
            tokens.add(token); return HostOutcome.pending(token);
        }); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); assertTrue(tokens.get(0).succeed(List.of(new Value.Int(42))));
            assertEquals("host",assertThrows(Source.Error.class,()->finish(fiber)).code); assertEquals(1,fiber.cleanupFailures().size());
        }
    }

    @Test void asyncHostBodiesAndCleanupHooksCannotRecursivelyEnterTheVm() {
        for(boolean hook:List.of(false,true)) {
            try(Engine engine=engine((context,args)-> {
                if(!hook) { new Engine().evaluate("recursive.ss","42"); return HostOutcome.done(List.of()); }
                PendingToken token=context.pending(Duration.ofNanos(10),()->{},()->new Engine().evaluate("recursive.ss","42"));
                tokens.add(token); token.succeed(List.of(Value.TRUE)); return HostOutcome.pending(token);
            }); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
                assertEquals("host",assertThrows(Source.Error.class,()->finish(fiber)).code);
            }
        }
        assertEquals("42",new Engine().evaluate("after.ss","42").value.toString());
    }

    @Test void monotonicDeadlinesHandleLongWraparoundAndRejectNegativeOrExcessiveDurations() {
        clock.set(Long.MAX_VALUE-5);
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); assertEquals(10,fiber.pendingNanos()); clock.addAndGet(9);
            assertEquals(1,fiber.pendingNanos()); assertTrue(tokens.get(0).succeed(List.of(Value.TRUE)));
            assertEquals("#t",finish(fiber).value.toString());
        }
        for(Duration duration:List.of(Duration.ofNanos(-1),Duration.ofSeconds(Long.MAX_VALUE))) {
            try(Engine engine=engine((context,args)->HostOutcome.pending(context.pending(duration,()->{},()->{})));
                Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
                assertEquals("host",assertThrows(Source.Error.class,()->finish(fiber)).code);
            }
        }
    }

    @Test void invalidSlicesDoNotAlterStateAndTerminalFibersNeverExecuteAgain() {
        try(Engine engine=new Engine(); Engine.Fiber fiber=start(engine,"42")) {
            assertThrows(IllegalArgumentException.class,()->fiber.runSlice(0)); assertEquals(Engine.FiberState.READY,fiber.state());
            assertThrows(IllegalStateException.class,fiber::result);
            assertEquals("42",finish(fiber).value.toString()); long steps=fiber.instructions();
            assertEquals(Engine.FiberState.SUCCEEDED,fiber.runSlice(100)); fiber.close(); assertEquals(steps,fiber.instructions());
        }
    }

    @Test void customPortSchemeCallbacksMaySuspendWithoutReturningThroughTheJavaStack() {
        String source="(import (rnrs) (rnrs mutable-strings) (parrot async)) (define p (make-custom-textual-input-port \"async\" "
            +"(lambda (b s n) (string-set! b s (wait-value)) 1) #f #f #f)) (char->integer (get-char p))";
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,source)) {
            waiting(fiber); assertTrue(tokens.get(0).succeed(List.of(new Value.Chr(65))));
            assertEquals("65",finish(fiber).value.toString()); assertEquals(1,closes.get());
        }
    }

    @Test void aBlockingEmbeddingCallWaitsForARealScheduledCallbackAndReapsItsScheduler() throws Exception {
        java.util.concurrent.ScheduledThreadPoolExecutor scheduler=new java.util.concurrent.ScheduledThreadPoolExecutor(1);
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofSeconds(2),cancels::incrementAndGet,closes::incrementAndGet);
            scheduler.schedule(()->token.succeed(List.of(new Value.Int(41))),20,TimeUnit.MILLISECONDS);
            return HostOutcome.pending(token);
        })) {
            assertEquals("42",engine.evaluate("blocking.ss",IMPORT+"(+ 1 (wait-value))").value.toString());
            assertEquals(1,closes.get()); assertEquals(0,cancels.get());
        } finally { scheduler.shutdownNow(); assertTrue(scheduler.awaitTermination(5,TimeUnit.SECONDS)); }
    }

    @Test void interruptingABlockingEmbeddingCallCancelsAndClosesThePendingOperation() throws Exception {
        CountDownLatch entered=new CountDownLatch(1); AtomicReference<PendingToken> operation=new AtomicReference<>();
        FutureTask<Source.Error> task=new FutureTask<>(()-> {
            try(Engine engine=engine((context,args)-> {
                PendingToken token=context.pending(Duration.ofSeconds(30),cancels::incrementAndGet,closes::incrementAndGet);
                operation.set(token); entered.countDown(); return HostOutcome.pending(token);
            })) {
                return assertThrows(Source.Error.class,()->engine.evaluate("blocking.ss",IMPORT+"(wait-value)"));
            }
        });
        Thread owner=new Thread(task,"fiber-test-interrupted-owner"); owner.start();
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS)); owner.interrupt();
            assertEquals("cancelled",task.get(5,TimeUnit.SECONDS).code);
            assertEquals(1,cancels.get()); assertEquals(1,closes.get());
            assertFalse(operation.get().succeed(List.of(Value.TRUE)));
        } finally { owner.interrupt(); owner.join(5000); assertFalse(owner.isAlive()); }
    }

    @Test void exhaustingTheBudgetImmediatelyAfterSubmissionRetiresThePendingOperation() {
        long submissionSteps;
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); submissionSteps=fiber.instructions();
        }
        int previousCancels=cancels.get(), previousCloses=closes.get();
        try(Engine engine=engine(); Engine.Fiber fiber=engine.start("budget.ss",IMPORT+"(wait-value)",
                submissionSteps,new AtomicBoolean(),List.of("budget.ss"),clock::get)) {
            assertEquals("resource",assertThrows(Source.Error.class,()->finish(fiber)).code);
            assertEquals(submissionSteps,fiber.instructions());
            assertEquals(previousCancels+1,cancels.get()); assertEquals(previousCloses+1,closes.get());
            assertTrue(tokens.get(tokens.size()-1).isRetired());
        }
    }

    @Test void asyncArityErrorsNeverSubmitAnOperation() {
        AtomicInteger calls=new AtomicInteger();
        try(Engine engine=engine((context,args)-> { calls.incrementAndGet(); return HostOutcome.done(List.of()); });
            Engine.Fiber fiber=start(engine,IMPORT+"(wait-value 1)")) {
            assertEquals("arity",assertThrows(Source.Error.class,()->finish(fiber)).code);
            assertEquals(0,calls.get());
        }
    }

    @Test void cancellationRacingWithCompletionAlwaysDiscardsTheResultAndReleasesExactlyOnce() throws Exception {
        for(int iteration=0;iteration<32;iteration++) {
            try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value) (wait-value)")) {
                waiting(fiber); PendingToken token=tokens.get(tokens.size()-1);
                CountDownLatch go=new CountDownLatch(1);
                FutureTask<Boolean> callback=new FutureTask<>(()-> {
                    assertTrue(go.await(5,TimeUnit.SECONDS)); return token.succeed(List.of(Value.TRUE));
                });
                Thread thread=new Thread(callback,"fiber-test-cancel-race"); thread.start();
                int previousCloses=closes.get();
                try {
                    go.countDown(); fiber.cancel();
                    assertEquals("cancelled",assertThrows(Source.Error.class,()->finish(fiber)).code);
                    callback.get(5,TimeUnit.SECONDS);
                } finally { thread.interrupt(); thread.join(5000); assertFalse(thread.isAlive()); }
                assertTrue(token.isRetired()); assertEquals(previousCloses+1,closes.get());
                assertEquals(iteration+1,tokens.size());
                assertFalse(token.succeed(List.of(Value.TRUE)));
            }
        }
    }

    @Test void fatalCleanupEscapesSchemeHandlersAndStillClosesTheOwnedFile(@TempDir Path directory) {
        AtomicReference<Ports.Port> port=new AtomicReference<>(); AssertionError fatal=new AssertionError("fatal cleanup");
        NativeLibrary library=new NativeLibrary("parrot async",List.of(BigInteger.ONE),Map.of(
            "wait-value",NativeLibrary.Function.asynchronous(1,1,(context,args)-> {
                port.set((Ports.Port)args.get(0));
                PendingToken token=context.pending(Duration.ofNanos(10),()->{},()-> { throw fatal; });
                tokens.add(token); return HostOutcome.pending(token);
            })));
        String path=Engine.write(new Value.Str(directory.resolve("fatal.bin").toString(),false));
        try(Engine engine=new Engine(text->{},Map.of(),List.of(library)); Engine.Fiber fiber=start(engine,
                IMPORT+"(define p (open-file-output-port "+path+")) (guard (e (else 'caught)) (wait-value p))")) {
            waiting(fiber); assertTrue(tokens.get(0).succeed(List.of(Value.TRUE)));
            assertSame(fatal,assertThrows(AssertionError.class,()->fiber.runSlice(10000)));
            assertEquals(Engine.FiberState.FAILED,fiber.state()); assertSame(fatal,assertThrows(AssertionError.class,fiber::result));
            assertEquals(List.of(fatal),fiber.cleanupFailures());
            assertThrows(Source.Error.class,()->port.get().put(1,tokens.get(0).source));
        }
    }

    @Test void fatalAbandonedCleanupTakesPrecedenceOverTheRecoverableHostFailure() {
        AssertionError fatal=new AssertionError("fatal abandoned close");
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofNanos(10),cancels::incrementAndGet,()-> { closes.incrementAndGet(); throw fatal; });
            tokens.add(token); throw new java.io.IOException("recoverable body failure");
        }); Engine.Fiber fiber=start(engine,IMPORT+"(guard (e (else 'caught)) (wait-value))")) {
            assertSame(fatal,assertThrows(AssertionError.class,()->finish(fiber)));
            assertEquals(1,cancels.get()); assertEquals(1,closes.get());
            assertEquals(1,fatal.getSuppressed().length); assertInstanceOf(Source.Error.class,fatal.getSuppressed()[0]);
            assertTrue(tokens.get(0).isRetired());
        }
    }

    @Test void closingAnEngineContinuesThroughEveryFiberAfterFatalCancelAndCloseHooks() {
        Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofNanos(10),()-> { cancels.incrementAndGet(); throw new AssertionError("cancel"); },
                ()-> { closes.incrementAndGet(); throw new AssertionError("close"); });
            tokens.add(token); return HostOutcome.pending(token);
        });
        Engine.Fiber first=start(engine,IMPORT+"(wait-value)"), second=start(engine,IMPORT+"(wait-value)");
        waiting(first); waiting(second);
        assertThrows(AssertionError.class,engine::close);
        assertEquals(2,cancels.get()); assertEquals(2,closes.get());
        assertEquals(Engine.FiberState.FAILED,first.state()); assertEquals(Engine.FiberState.FAILED,second.state());
        assertEquals(2,first.cleanupFailures().size()); assertEquals(2,second.cleanupFailures().size());
        assertTrue(tokens.stream().allMatch(PendingToken::isRetired)); engine.close();
    }

    @Test void ownerWaitObservesReadyCompletedCancelledAndExpiredWorkWithoutDispatching() throws Exception {
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            assertTrue(engine.awaitWork(Duration.ZERO)); waiting(fiber);
            assertFalse(engine.awaitWork(Duration.ZERO));
            assertTrue(tokens.get(0).succeed(List.of(Value.TRUE)));
            long before=fiber.instructions(); assertTrue(engine.awaitWork(Duration.ZERO));
            assertEquals(before,fiber.instructions()); assertEquals(0,closes.get());
            assertEquals("#t",finish(fiber).value.toString()); assertFalse(engine.awaitWork(Duration.ofSeconds(1)));
        }
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); clock.addAndGet(10);
            assertTrue(engine.awaitWork(Duration.ZERO)); assertEquals(0,cancels.get());
            assertEquals("host-timeout",assertThrows(Source.Error.class,()->finish(fiber)).code);
        }
        try(Engine engine=engine(); Engine.Fiber fiber=start(engine,IMPORT+"(wait-value)")) {
            waiting(fiber); fiber.cancel(); assertTrue(engine.awaitWork(Duration.ZERO));
            assertEquals("cancelled",assertThrows(Source.Error.class,()->finish(fiber)).code);
        }
    }

    @Test void anyFibersCompletionWakesTheOwnerAndCannotBeLostBeforeOrDuringTheWait() throws Exception {
        for(boolean completeBeforeWait:List.of(true,false)) {
            try(Engine engine=engine(); Engine.Fiber a=start(engine,IMPORT+"(wait-value)");
                Engine.Fiber b=start(engine,IMPORT+"(wait-value)")) {
                waiting(a); waiting(b); PendingToken token=tokens.get(tokens.size()-1);
                FutureTask<Boolean> callback=new FutureTask<>(()->token.succeed(List.of(new Value.Int(42))));
                Thread thread=new Thread(callback,"fiber-test-owner-wakeup");
                if(completeBeforeWait)assertTrue(token.succeed(List.of(new Value.Int(42))));
                else thread.start();
                try {
                    assertTrue(engine.awaitWork(Duration.ofSeconds(2)));
                    if(!completeBeforeWait)assertTrue(callback.get(5,TimeUnit.SECONDS));
                    assertEquals(Engine.FiberState.WAITING,a.state()); assertEquals(Engine.FiberState.WAITING,b.state());
                    assertEquals("42",finish(b).value.toString());
                    assertFalse(engine.awaitWork(Duration.ZERO));
                } finally { thread.interrupt(); thread.join(5000); assertFalse(thread.isAlive()); }
            }
        }
    }

    @Test void ownerWaitUsesTheNearestRealDeadlineAndDoesNotRetireOnTheWaitingThread() throws Exception {
        try(Engine engine=engine((context,args)->HostOutcome.pending(
                context.pending(Duration.ofMillis(20),cancels::incrementAndGet,closes::incrementAndGet)));
            Engine.Fiber fiber=engine.start("deadline.ss",IMPORT+"(wait-value)")) {
            waiting(fiber);
            assertTrue(engine.awaitWork(Duration.ofSeconds(2))); assertEquals(0,closes.get());
            assertEquals("host-timeout",assertThrows(Source.Error.class,()->finish(fiber)).code);
            assertEquals(1,cancels.get()); assertEquals(1,closes.get());
        }
    }

    @Test void ownerWaitRejectsInvalidDurationWrongOwnerAndClosedEngine() throws Exception {
        Engine engine=new Engine();
        assertThrows(IllegalArgumentException.class,()->engine.awaitWork(Duration.ofNanos(-1)));
        assertThrows(ArithmeticException.class,()->engine.awaitWork(Duration.ofSeconds(Long.MAX_VALUE)));
        assertThrows(IllegalArgumentException.class,()->engine.awaitWork(Duration.ofNanos(Long.MAX_VALUE/4+1)));
        assertTrue(worker(()-> {
            assertThrows(IllegalStateException.class,()->engine.awaitWork(Duration.ZERO)); return true;
        }));
        engine.close(); assertThrows(IllegalStateException.class,()->engine.awaitWork(Duration.ZERO));
    }

    @Test void ownerWaitWakesOnCancellationAndInterruptionDoesNotImplicitlyCancelOtherFibers() throws Exception {
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofSeconds(5),cancels::incrementAndGet,closes::incrementAndGet);
            tokens.add(token); return HostOutcome.pending(token);
        }); Engine.Fiber fiber=engine.start("wait.ss",IMPORT+"(wait-value)")) {
            waiting(fiber);
            try {
                Thread.currentThread().interrupt();
                assertThrows(InterruptedException.class,()->engine.awaitWork(Duration.ofSeconds(2)));
                assertFalse(Thread.currentThread().isInterrupted());
            } finally { Thread.interrupted(); }
            assertEquals(PendingToken.State.PENDING,tokens.get(0).state()); assertEquals(0,closes.get());
            FutureTask<Boolean> cancellation=new FutureTask<>(()-> { fiber.cancel(); return true; });
            Thread thread=new Thread(cancellation,"fiber-test-wait-cancel"); thread.start();
            try { assertTrue(engine.awaitWork(Duration.ofSeconds(2))); assertTrue(cancellation.get(5,TimeUnit.SECONDS)); }
            finally { thread.interrupt(); thread.join(5000); assertFalse(thread.isAlive()); }
            assertEquals("cancelled",assertThrows(Source.Error.class,()->finish(fiber)).code);
            assertEquals(1,cancels.get()); assertEquals(1,closes.get());
        }
    }
}
