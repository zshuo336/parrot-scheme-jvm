package parrot.lang.scheme.testkit;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostIO;
import parrot.lang.scheme.HostOutcome;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.PendingToken;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.SchemeExecutor;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Public resource contracts run unchanged in a small JVM, ART and the AutoX application UID. */
public final class ResourceBudgetProbe {
    private static final String ALLOCATE="(import (rnrs)) (let loop ((i 0) (kept '())) (if (= i 10000) i "
        +"(loop (+ i 1) (cons (make-bytevector 262144) kept))))";
    private static void require(boolean condition) { if(!condition)throw new AssertionError("Resource budget probe failed"); }
    private static ResourceLimits limits() { return new ResourceLimits(2L<<20,1L<<20,1L<<20); }
    private static Engine engine(ResourceLimits limits) { return new Engine(text->{},Map.of(),List.of(),limits); }
    private static void resource(Runnable operation,String detail) {
        try { operation.run(); throw new AssertionError("Quota did not stop evaluation"); }
        catch(Source.Error failure) { require(failure.code.equals("resource") && failure.detail.contains(detail)); }
    }
    public static String[] verify() throws Exception {
        try(Engine engine=engine(limits()); Engine.Fiber fiber=engine.start("retained.ss",ALLOCATE)) {
            while(!fiber.isTerminal())fiber.runSlice(256);
            resource(fiber::result,"Allocation"); require(fiber.state()==Engine.FiberState.FAILED);
            require(fiber.resources().allocationBytes<=limits().allocationBytes && fiber.instructions()<100000);
            require(engine.evaluate("next","42").value.toString().equals("42"));
        }
        String library="(library (l) (export value) (import (rnrs)) (define value \"中文😀\"))";
        String program="(import (rnrs) (l)) value";
        long bytes=(library+program).getBytes(StandardCharsets.UTF_8).length;
        try(Engine engine=new Engine(text->{},Map.of("l.sls",library),List.of(),new ResourceLimits(2L<<20,bytes,1000))) {
            require(engine.evaluate("utf8.ss",program).resources.sourceBytes==bytes);
        }
        try(Engine engine=new Engine(text->{},Map.of("l.sls",library),List.of(),new ResourceLimits(2L<<20,bytes-1,1000))) {
            resource(()->engine.evaluate("utf8.ss",program),"Source");
        }
        try(Engine engine=engine(limits())) {
            resource(()->engine.evaluate("macro.ss","(import (for (rnrs) run expand)) "
                +"(define-syntax m (begin (let loop () (make-bytevector 65536) (loop)) (lambda (s) #'42))) (m)"),"Allocation");
            require(engine.evaluate("next","42").value.toString().equals("42"));
        }
        try(Engine engine=engine(limits())) {
            resource(()->engine.evaluate("eval.ss","(import (rnrs) (rnrs eval)) (define env (environment '(rnrs))) "
                +"(do ((i 0 (+ i 1))) ((= i 1000) 42) (eval '(make-bytevector 65536) env))"),"Allocation");
        }
        for(String source:List.of(
                "(let loop ((i 0) (kept '())) (if (= i 10000) i (loop (+ i 1) (cons (call/cc (lambda (k) k)) kept))))",
                "(let ((k #f) (n 0)) (call/cc (lambda (c) (set! k c))) (set! n (+ n 1)) (if (< n 10000) (k #f) n))")) {
            try(Engine engine=engine(new ResourceLimits(2L<<20,1L<<20,4096))) {
                resource(()->engine.evaluate("continuation.ss","(import (rnrs)) "+source),"snapshot");
            }
        }
        try(Engine engine=engine(new ResourceLimits(2L<<20,100,1L<<20)); Engine.Interaction repl=engine.interaction()) {
            long initial=repl.resources().sourceBytes; int accepted=0;
            while(accepted<100) {
                try { repl.evaluate("repl","42"); accepted++; }
                catch(Source.Error failure) { require(failure.code.equals("resource") && failure.detail.contains("Source")); break; }
            }
            require(accepted==(100-initial)/2 && repl.resources().sourceBytes==100);
        }
        AtomicReference<PendingToken> token=new AtomicReference<>(); AtomicInteger closed=new AtomicInteger();
        NativeLibrary pending=new NativeLibrary("resource pending",List.of(BigInteger.ONE),Map.of("wait",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken next=context.pending(Duration.ofSeconds(5),()->{},()-> {
                    new Value.Bytes(new byte[3<<20],true); closed.incrementAndGet();
                }); token.set(next); return HostOutcome.pending(next);
            })));
        try(Engine engine=new Engine(text->{},Map.of(),List.of(pending),limits());
                Engine.Fiber fiber=engine.start("pending.ss","(import (rnrs) (resource pending)) (wait) 42")) {
            while(fiber.state()==Engine.FiberState.READY)fiber.runSlice(128);
            require(fiber.state()==Engine.FiberState.WAITING && token.get().succeed(List.of(Value.TRUE)));
            while(!fiber.isTerminal())fiber.runSlice(128);
            require(fiber.result().value.toString().equals("42") && closed.get()==1);
        }
        NativeLibrary drain=new NativeLibrary("resource drain",List.of(BigInteger.ONE),Map.of("drain",
            new NativeLibrary.Function(0,0,(args,span)-> {
                for(int i=0;i<1000000;i++)new Value.Int(0); return List.of(Value.TRUE);
            })));
        try(Engine engine=new Engine(text->{},Map.of(),List.of(drain),limits()); Engine.Interaction repl=engine.interaction()) {
            repl.evaluate("define","(import (rnrs) (resource drain)) (define marker (list 1 2 3))");
            resource(()->repl.evaluate("debug.ss","(drain)"),"Allocation");
            require(repl.state()==Engine.FiberState.FAILED && repl.snapshot()!=null);
        }
        AtomicInteger flushed=new AtomicInteger();
        ByteArrayOutputStream sink=new ByteArrayOutputStream() {
            public void flush() { new Value.Str("a".repeat(1000),true); flushed.incrementAndGet(); }
        };
        try(Engine engine=new Engine(new HostIO(new ByteArrayInputStream(new byte[0]),sink,sink),Map.of(),List.of(),limits())) {
            resource(()->engine.evaluate("cleanup.ss",ALLOCATE),"Allocation"); require(flushed.get()==1);
        }
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(),new ResourceLimits(2L<<20,1L<<20,0));
        try {
            try { executor.submit("denied","(call/cc (lambda (k) 42))").await(Duration.ofSeconds(5)); throw new AssertionError("Quota bypassed"); }
            catch(ExecutionException failure) { require(failure.getCause() instanceof Source.Error && ((Source.Error)failure.getCause()).code.equals("resource")); }
            Engine.Result result=executor.submit("next","42").await(Duration.ofSeconds(5));
            require(result.value.toString().equals("42") && result.resources.allocationBytes>0);
        } finally { executor.close(); require(executor.awaitTermination(Duration.ofSeconds(5))); }
        require(executor.terminationFailure()==null);
        return new String[] {"small-heap-retained-allocation", "cumulative-utf8-source", "macro-ledger", "eval-ledger",
            "continuation-capture-and-restore", "persistent-repl-ledger", "pending-retirement", "debugger-after-exhaustion",
            "host-finalization", "executor-isolation-and-reuse"};
    }
    public static void main(String[] args) throws Exception {
        System.out.println("resource-budget-probe: "+verify().length+" passed");
    }
}
