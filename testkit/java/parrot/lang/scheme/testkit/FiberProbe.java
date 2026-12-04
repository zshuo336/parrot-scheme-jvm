package parrot.lang.scheme.testkit;

import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostOutcome;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.PendingToken;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Same public embedding contract runs against the packaged JVM jar and on Android ART. */
public final class FiberProbe {
    private static final String IMPORT="(import (rnrs) (parrot probe)) ";
    private FiberProbe() {}

    private static void require(boolean condition,String message) {
        if(!condition)throw new IllegalStateException(message);
    }
    private static Engine engine(NativeLibrary.AsyncBody body) {
        NativeLibrary library=new NativeLibrary("parrot probe",List.of(BigInteger.ONE),Map.of(
            "await",NativeLibrary.Function.asynchronous(0,0,body)));
        return new Engine(text->{},Map.of(),List.of(library));
    }
    private static void waiting(Engine.Fiber fiber) {
        for(int i=0;i<10000;i++) {
            if(fiber.runSlice(64)==Engine.FiberState.WAITING)return;
            require(!fiber.isTerminal(),"Operation terminated before suspension");
        }
        throw new IllegalStateException("Suspension budget exhausted");
    }
    private static String finish(Engine.Fiber fiber) {
        for(int i=0;i<10000&&!fiber.isTerminal();i++)
            require(fiber.runSlice(128)!=Engine.FiberState.WAITING,"Unexpected pending operation");
        require(fiber.isTerminal(),"Completion budget exhausted");
        return fiber.result().value.toString();
    }

    private static void slices() {
        try(Engine engine=new Engine();
            Engine.Fiber a=engine.start("a.ss","(let loop ((n 1000) (s 0)) (if (= n 0) s (loop (- n 1) (+ s n))))");
            Engine.Fiber b=engine.start("b.ss","(+ 40 2)")) {
            for(int turn=0;turn<10000&&(!a.isTerminal()||!b.isTerminal());turn++) {
                for(Engine.Fiber fiber:List.of(a,b))if(!fiber.isTerminal()) {
                    long previous=fiber.instructions(); fiber.runSlice(13);
                    require(fiber.instructions()-previous<=13,"Slice exceeded its instruction limit");
                }
            }
            require("500500".equals(finish(a))&&"42".equals(finish(b)),"Interleaved evaluations changed results");
            require(a.result().maxFrames<=2,"Tail recursion retained call frames");
        }
    }

    private static void callbackHandoff() throws Exception {
        AtomicReference<PendingToken> operation=new AtomicReference<>();
        AtomicReference<Thread> closer=new AtomicReference<>(); AtomicInteger closes=new AtomicInteger();
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofSeconds(5),()->{},()-> {
                closer.set(Thread.currentThread()); closes.incrementAndGet();
            });
            operation.set(token); return HostOutcome.pending(token);
        }); Engine.Fiber fiber=engine.start("handoff.ss",IMPORT+"(+ 1 (await))")) {
            waiting(fiber); long before=fiber.instructions();
            for(int i=0;i<10;i++)require(fiber.runSlice(1)==Engine.FiberState.WAITING,"Waiting state changed");
            require(fiber.instructions()==before,"Waiting polls consumed instructions");
            FutureTask<Boolean> completed=new FutureTask<>(()->operation.get().succeed(List.of(new Value.Int(41))));
            Thread callback=new Thread(completed,"parrot-fiber-probe"); callback.start();
            try {
                require(engine.awaitWork(Duration.ofSeconds(5)),"Owner did not wake for a callback");
                require(completed.get(5,TimeUnit.SECONDS),"Callback was rejected");
            }
            finally { callback.interrupt(); callback.join(5000); require(!callback.isAlive(),"Callback thread leaked"); }
            require(closer.get()==null&&fiber.state()==Engine.FiberState.WAITING,"Callback executed VM or cleanup");
            require("42".equals(finish(fiber)),"Callback value was not resumed");
            require(closer.get()==Thread.currentThread()&&closes.get()==1,"Resource did not close on the owner exactly once");
            require(!operation.get().succeed(List.of(Value.FALSE)),"Duplicate completion was accepted");
        }
    }

    private static void immediateMultipleValues() {
        AtomicInteger closes=new AtomicInteger();
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofSeconds(5),()->{},closes::incrementAndGet);
            require(token.succeed(List.of(new Value.Int(2),new Value.Int(3))),"Immediate callback rejected");
            return HostOutcome.pending(token);
        }); Engine.Fiber fiber=engine.start("multiple.ss",IMPORT+"(call-with-values await list)")) {
            require("(2 3)".equals(finish(fiber)),"Suspension lost multiple values");
            require(closes.get()==1,"Immediate completion did not close exactly once");
        }
    }

    private static void timeout() {
        AtomicInteger cancels=new AtomicInteger(), closes=new AtomicInteger();
        try(Engine engine=engine((context,args)->HostOutcome.pending(
                context.pending(Duration.ZERO,cancels::incrementAndGet,closes::incrementAndGet)));
            Engine.Fiber fiber=engine.start("timeout.ss",IMPORT+"(await)")) {
            try { finish(fiber); throw new IllegalStateException("Expired operation succeeded"); }
            catch(Source.Error error) { require("host-timeout".equals(error.code),"Wrong timeout condition"); }
            require(cancels.get()==1&&closes.get()==1,"Timeout did not cancel and close exactly once");
        }
    }

    private static void cancellation() {
        AtomicReference<PendingToken> operation=new AtomicReference<>();
        AtomicInteger calls=new AtomicInteger(), cancels=new AtomicInteger(), closes=new AtomicInteger();
        try(Engine engine=engine((context,args)-> {
            calls.incrementAndGet(); PendingToken token=context.pending(Duration.ofSeconds(5),cancels::incrementAndGet,closes::incrementAndGet);
            operation.set(token); return HostOutcome.pending(token);
        }); Engine.Fiber fiber=engine.start("cancel.ss",IMPORT+"(guard (e (else 'caught)) (await) (await))")) {
            waiting(fiber); fiber.cancel();
            try { finish(fiber); throw new IllegalStateException("Cancellation was caught by Scheme"); }
            catch(Source.Error error) { require("cancelled".equals(error.code),"Wrong cancellation condition"); }
            require(fiber.state()==Engine.FiberState.CANCELLED,"Wrong terminal state after cancellation");
            require(calls.get()==1&&cancels.get()==1&&closes.get()==1,"Cancellation repeated an effect or leaked a resource");
            require(!operation.get().succeed(List.of(Value.TRUE)),"Late callback revived cancelled evaluation");
        }
    }

    private static void failureRecovery() {
        AtomicReference<PendingToken> operation=new AtomicReference<>(); AtomicReference<Source.Error> failure=new AtomicReference<>();
        AtomicInteger closes=new AtomicInteger();
        try(Engine engine=engine((context,args)-> {
            PendingToken token=context.pending(Duration.ofSeconds(5),()->{},closes::incrementAndGet);
            operation.set(token); failure.set(context.failure("expected probe failure")); return HostOutcome.pending(token);
        }); Engine.Fiber fiber=engine.start("failure.ss",IMPORT
                +"(define events '()) (define (add x) (set! events (cons x events))) "
                +"(let ((value (guard (e ((assertion-violation? e) 'caught)) "
                +"(dynamic-wind (lambda () (add 'before)) await (lambda () (add 'after)))))) (list value events))")) {
            waiting(fiber); require(operation.get().fail(failure.get()),"Failure callback rejected");
            require("(caught (after before))".equals(finish(fiber)),"Failure lost handler or wind ordering");
            require(closes.get()==1,"Failed operation leaked its resource");
        }
    }

    public static String run() throws Exception {
        slices(); callbackHandoff(); immediateMultipleValues(); timeout(); cancellation(); failureRecovery();
        return "fiber-probe: 6 passed\n";
    }
    public static void main(String[] arguments) throws Exception { System.out.print(run()); }
}
