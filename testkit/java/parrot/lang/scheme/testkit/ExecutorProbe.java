package parrot.lang.scheme.testkit;

import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostOutcome;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.PendingToken;
import parrot.lang.scheme.SchemeExecutor;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;
import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Public API probe shared by independent JVM and ART processes. */
public final class ExecutorProbe {
    private static final Duration TIMEOUT=Duration.ofSeconds(5);
    private static final String IMPORT="(import (rnrs) (parrot probe)) ";
    private static void require(boolean condition,String message) {
        if(!condition)throw new IllegalStateException(message);
    }
    private static PendingToken token(BlockingQueue<PendingToken> queue) throws Exception {
        PendingToken token=queue.poll(5,TimeUnit.SECONDS); require(token!=null,"Operation was never submitted"); return token;
    }
    private static void stop(SchemeExecutor executor) throws Exception {
        executor.close(); require(executor.awaitTermination(TIMEOUT),"Owner thread did not terminate");
        require(executor.terminationFailure()==null,"Owner thread failed");
    }
    private static void handoffAndFairness() throws Exception {
        BlockingQueue<PendingToken> queue=new ArrayBlockingQueue<>(4);
        AtomicReference<Thread> caller=new AtomicReference<>(),closer=new AtomicReference<>();
        AtomicInteger closes=new AtomicInteger();
        NativeLibrary library=new NativeLibrary("parrot probe",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                caller.set(Thread.currentThread());
                PendingToken token=context.pending(TIMEOUT,()->{},()-> { closer.set(Thread.currentThread()); closes.incrementAndGet(); });
                queue.add(token); return HostOutcome.pending(token);
            })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library),4,2,128);
        try {
            SchemeExecutor.Execution busy=executor.submit("busy.ss","(let loop () (loop))",Long.MAX_VALUE,List.of("busy.ss"));
            SchemeExecutor.Execution waiting=executor.submit("waiting.ss",IMPORT+"(+ 1 (await))"); PendingToken a=token(queue);
            require(caller.get()!=Thread.currentThread(),"VM ran on the submitting thread");
            require(a.succeed(List.of(new Value.Int(41))),"Completion rejected");
            require("42".equals(Engine.write(waiting.await(TIMEOUT).value)),"Callback did not resume fairly");
            require(closes.get()==1&&caller.get()==closer.get(),"Cleanup did not run on the owner exactly once");
            require(!busy.isFinished(),"Busy Fiber unexpectedly completed"); busy.cancel();
            try { busy.await(TIMEOUT); throw new IllegalStateException("Cancelled loop succeeded"); }
            catch(ExecutionException error) { require(error.getCause() instanceof Source.Error,"Wrong cancellation diagnostic"); }
        } finally { stop(executor); }
    }
    private static void admissionAndCancellation() throws Exception {
        BlockingQueue<PendingToken> queue=new ArrayBlockingQueue<>(4); AtomicInteger closes=new AtomicInteger();
        NativeLibrary library=new NativeLibrary("parrot probe",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken a=context.pending(TIMEOUT,()->{},closes::incrementAndGet); queue.add(a); return HostOutcome.pending(a);
            })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library),2,1,128);
        try {
            SchemeExecutor.Execution active=executor.submit("active.ss",IMPORT+"(await) (await)"); PendingToken a=token(queue);
            SchemeExecutor.Execution queued=executor.submit("invalid.ss","(");
            try { executor.submit("overflow.ss","0"); throw new IllegalStateException("Unbounded admission"); }
            catch(RejectedExecutionException expected) { }
            queued.cancel();
            try { queued.await(TIMEOUT); throw new IllegalStateException("Cancelled queued code ran"); }
            catch(CancellationException expected) { }
            active.cancel();
            try { active.await(TIMEOUT); throw new IllegalStateException("Cancelled pending code succeeded"); }
            catch(ExecutionException error) { require("cancelled".equals(((Source.Error)error.getCause()).code),"Wrong cancellation code"); }
            require(closes.get()==1&&a.isRetired()&&queue.isEmpty(),"Cancellation leaked or repeated an effect");
            require(!a.succeed(List.of(Value.TRUE)),"Late callback was accepted");
        } finally { stop(executor); }
    }
    private static void timeout() throws Exception {
        AtomicInteger cancels=new AtomicInteger(),closes=new AtomicInteger();
        NativeLibrary library=new NativeLibrary("parrot probe",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)->HostOutcome.pending(
                context.pending(Duration.ofMillis(20),cancels::incrementAndGet,closes::incrementAndGet)))));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library));
        try {
            Engine.Result value=executor.submit("timeout.ss",IMPORT+"(guard (c ((assertion-violation? c) 'expired)) (await))").await(TIMEOUT);
            require("expired".equals(Engine.write(value.value))&&cancels.get()==1&&closes.get()==1,"Deadline wakeup failed");
        } finally { stop(executor); }
    }
    private static void shutdown() throws Exception {
        BlockingQueue<PendingToken> queue=new ArrayBlockingQueue<>(4); AtomicInteger closes=new AtomicInteger();
        NativeLibrary library=new NativeLibrary("parrot probe",List.of(BigInteger.ONE),Map.of("await",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken a=context.pending(TIMEOUT,()->{},closes::incrementAndGet); queue.add(a); return HostOutcome.pending(a);
            })));
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(library));
        try {
            SchemeExecutor.Execution work=executor.submit("close.ss",IMPORT+"(await)"); PendingToken a=token(queue);
            stop(executor); require(work.isFinished()&&a.isRetired()&&closes.get()==1,"Shutdown did not retire work");
            try { executor.submit("closed.ss","0"); throw new IllegalStateException("Closed executor admitted work"); }
            catch(RejectedExecutionException expected) { }
        } finally { stop(executor); }
    }
    private static void reuse() throws Exception {
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of());
        try {
            for(int i=0;i<10;i++)require("42".equals(Engine.write(executor.submit("idle.ss","(+ 40 2)").await(TIMEOUT).value)),"Idle wakeup lost");
            try { executor.submit("invalid.ss","(").await(TIMEOUT); throw new IllegalStateException("Invalid source succeeded"); }
            catch(ExecutionException expected) { require(expected.getCause() instanceof Source.Error,"Wrong source error"); }
            require(executor.submit("multi.ss","(values 2 3)").await(TIMEOUT).values.size()==2,"Lost multiple values");
        } finally { stop(executor); }
    }
    public static String run() throws Exception {
        handoffAndFairness(); admissionAndCancellation(); timeout(); shutdown(); reuse();
        return "executor-probe: 5 passed\n";
    }
    public static void main(String[] arguments) throws Exception { System.out.print(run()); }
}
