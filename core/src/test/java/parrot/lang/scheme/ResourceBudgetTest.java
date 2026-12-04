package parrot.lang.scheme;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResourceBudgetTest {
    private static final Source.Span HERE=new Source.Span("resource-test.ss",0,0,1,1);
    private static final String ALLOCATE="(import (rnrs)) (let loop ((i 0) (kept '())) (if (= i 10000) i "
        +"(loop (+ i 1) (cons (make-bytevector 262144) kept))))";
    private Engine engine(ResourceLimits limits) { return new Engine(text->{},Map.of(),List.of(),limits); }
    private ResourceLimits limits(long bytes) { return new ResourceLimits(bytes,Math.min(bytes,1<<20),Math.min(bytes,1<<20)); }
    private Source.Error resource(Runnable operation,String message) {
        Source.Error failure=assertThrows(Source.Error.class,operation::run);
        assertEquals("resource",failure.code); assertTrue(failure.detail.contains(message),failure.detail); return failure;
    }
    private void bounded(ResourceLimits.Usage usage,ResourceLimits limits) {
        assertTrue(usage.allocationBytes<=limits.allocationBytes); assertTrue(usage.sourceBytes<=limits.sourceBytes);
        assertTrue(usage.snapshotBytes<=limits.snapshotBytes);
    }
    @Test void policyRejectsInvalidDomainsAndAllowsExplicitlyDisablingSnapshots() {
        assertThrows(IllegalArgumentException.class,()->new ResourceLimits(0,0,0));
        assertThrows(IllegalArgumentException.class,()->new ResourceLimits(10,-1,0));
        assertThrows(IllegalArgumentException.class,()->new ResourceLimits(10,11,0));
        assertThrows(IllegalArgumentException.class,()->new ResourceLimits(10,0,11));
        assertEquals(0,new ResourceLimits(10,0,0).snapshotBytes);
    }
    @Test void reservationsAreOverflowSafeAndFailedReservationsDoNotConsumeTheLedger() {
        ResourceBudget budget=new ResourceBudget(new ResourceLimits(Long.MAX_VALUE,100,100),HERE);
        try(ResourceBudget.Scope ignored=ResourceBudget.enter(budget,()->HERE)) {
            ResourceBudget.allocate(Long.MAX_VALUE-10);
            assertSame(HERE,resource(()->ResourceBudget.allocate(11),"Allocation").span);
            assertEquals(Long.MAX_VALUE-10,budget.usage().allocationBytes);
            ResourceBudget.allocate(10); assertEquals(Long.MAX_VALUE,budget.usage().allocationBytes);
        }
    }
    @Test void sourceAndSnapshotDomainsAreAtomicAndAlsoConsumeTheAllocationDomain() {
        ResourceBudget budget=new ResourceBudget(new ResourceLimits(1000,4,40),HERE);
        try(ResourceBudget.Scope ignored=ResourceBudget.enter(budget,()->HERE)) {
            Source.Identity.text("x","😀"); assertEquals(4,budget.usage().sourceBytes);
            long used=budget.usage().allocationBytes;
            resource(()->Source.Identity.text("x","a"),"Source"); assertEquals(used,budget.usage().allocationBytes);
            ResourceBudget.snapshot(40); assertEquals(used+40,budget.usage().allocationBytes);
            resource(()->ResourceBudget.snapshot(1),"snapshot"); assertEquals(40,budget.usage().snapshotBytes);
        }
    }
    @Test void ownerScopesNestRestoreAndDoNotPropagateToCallbackThreads() throws Exception {
        ResourceBudget outer=new ResourceBudget(limits(1000),HERE), inner=new ResourceBudget(limits(1000),HERE);
        try(ResourceBudget.Scope a=ResourceBudget.enter(outer,()->HERE)) {
            try(ResourceBudget.Scope b=ResourceBudget.enter(inner,()->HERE)) {
                ResourceBudget.allocate(5); assertThrows(IllegalStateException.class,a::close);
                FutureTask<Void> task=new FutureTask<>(()-> {
                    assertNull(ResourceBudget.current()); ResourceBudget.allocate(Long.MAX_VALUE);
                    assertThrows(IllegalStateException.class,inner::usage);
                    assertThrows(IllegalStateException.class,b::close); return null;
                });
                Thread worker=new Thread(task); worker.start();
                try { task.get(5,TimeUnit.SECONDS); }
                finally { worker.interrupt(); worker.join(5000); assertFalse(worker.isAlive()); }
            }
            ResourceBudget.allocate(7);
            try(ResourceBudget.Scope ignored=ResourceBudget.suspend()) { ResourceBudget.allocate(Long.MAX_VALUE); }
            assertSame(outer,ResourceBudget.current()); assertEquals(7,outer.usage().allocationBytes);
        }
        assertEquals(5,inner.usage().allocationBytes); assertNull(ResourceBudget.current());
    }
    @Test void commandLineIsFrozenAndValidatedOnlyOnceBeforeCompilation() {
        AtomicInteger reads=new AtomicInteger();
        List<String> arguments=new AbstractList<>() {
            public int size() { return 1; }
            public String get(int index) { return reads.incrementAndGet()==1 ? "original" : "changed"; }
        };
        try(Engine engine=engine(limits(2L<<20))) {
            assertEquals("(\"original\")",engine.evaluate("arguments.ss","(command-line)",arguments).value.toString());
            assertEquals(1,reads.get());
        }
    }
    @Test void vectorQuotaIsCheckedBeforeCallingTheLargeArrayAllocator() {
        AtomicInteger allocations=new AtomicInteger();
        List<Value> data=new AbstractList<>() {
            public int size() { return 100000; }
            public Value get(int index) { return Value.TRUE; }
            public <T> T[] toArray(T[] array) { allocations.incrementAndGet(); throw new AssertionError("Allocation reached"); }
        };
        ResourceBudget budget=new ResourceBudget(limits(1000),HERE);
        try(ResourceBudget.Scope ignored=ResourceBudget.enter(budget,()->HERE)) {
            resource(()->new Value.Vec(data,true),"Allocation"); assertEquals(0,allocations.get());
        }
    }
    @Test void valuesContainersAndConversionsConsumeTheCurrentBudget() {
        for(Runnable operation:List.<Runnable>of(()->new Value.Str("a".repeat(1000),true),
                ()->new Value.Bytes(new byte[1000],true),()->new Value.Sym("a".repeat(1000)),
                ()->Value.list(java.util.Collections.nCopies(1000,Value.TRUE),true))) {
            ResourceBudget budget=new ResourceBudget(limits(500),HERE);
            try(ResourceBudget.Scope ignored=ResourceBudget.enter(budget,()->HERE)) { resource(operation,"Allocation"); }
            bounded(budget.usage(),budget.limits);
        }
    }
    @Test void retainedBytevectorsFailAsAResourceBeforeExhaustingTheHostHeapAndTheEngineRemainsUsable() {
        ResourceLimits limits=limits(8L<<20);
        try(Engine engine=engine(limits); Engine.Fiber fiber=engine.start("retained.ss",ALLOCATE)) {
            while(!fiber.isTerminal())fiber.runSlice(256);
            assertEquals(Engine.FiberState.FAILED,fiber.state());
            assertEquals("retained.ss",resource(fiber::result,"Allocation").span.name);
            bounded(fiber.resources(),limits); assertTrue(fiber.instructions()<100000);
            assertEquals("42",engine.evaluate("next.ss","42").value.toString());
            assertTrue(fiber.cleanupFailures().isEmpty());
        }
        assertNull(ResourceBudget.current());
    }
    @Test void discardedAllocationsAreCumulativeRatherThanDependentOnGarbageCollection() {
        try(Engine engine=engine(limits(2L<<20))) {
            resource(()->engine.evaluate("discarded.ss","(import (rnrs)) (do ((i 0 (+ i 1))) ((= i 1000) 42) (make-bytevector 65536))"),"Allocation");
            assertEquals("42",engine.evaluate("next","42").value.toString());
        }
    }
    @Test void resourceFailureCannotBeSwallowedBySchemeGuard() {
        StringBuilder output=new StringBuilder();
        try(Engine engine=new Engine(output::append,Map.of(),List.of(),limits(2L<<20))) {
            resource(()->engine.evaluate("guard.ss","(import (rnrs)) (guard (c (else (display 'caught))) "
                +"(let loop () (make-bytevector 65536) (loop))) (display 'unexpected)"),"Allocation");
            assertEquals("",output.toString());
        }
    }
    @Test void sourceQuotaUsesUtf8AndIncludesAllExplicitLibrarySources() {
        String library="(library (l) (export value) (import (rnrs)) (define value \"中文😀\"))";
        String program="(import (rnrs) (l)) value";
        int bytes=(library+program).getBytes(StandardCharsets.UTF_8).length;
        try(Engine engine=new Engine(text->{},Map.of("l.sls",library),List.of(),new ResourceLimits(8L<<20,bytes,1000))) {
            Engine.Result result=engine.evaluate("utf8.ss",program); assertEquals(bytes,result.resources.sourceBytes);
            assertEquals("\"中文😀\"",result.value.toString());
        }
        try(Engine engine=new Engine(text->{},Map.of("l.sls",library),List.of(),new ResourceLimits(8L<<20,bytes-1,1000))) {
            resource(()->engine.evaluate("utf8.ss",program),"Source");
        }
    }
    @Test void compilationAndRuntimeUseTheSameCountersAcrossFreshEvaluations() {
        try(Engine engine=engine(limits(8L<<20))) {
            Engine.Result first=engine.evaluate("same.ss","(+ 40 2)"),second=engine.evaluate("same.ss","(+ 40 2)");
            assertTrue(first.resources.allocationBytes>1000); assertEquals(8,first.resources.sourceBytes);
            assertEquals(first.resources.allocationBytes,second.resources.allocationBytes);
            assertEquals(first.resources.sourceBytes,second.resources.sourceBytes);
        }
    }
    @Test void proceduralMacroAndRuntimeShareTheSameEvaluationLedger() {
        List<ResourceBudget> observed=new ArrayList<>();
        NativeLibrary probe=new NativeLibrary("resource probe",List.of(BigInteger.ONE),Map.of("observe",
            new NativeLibrary.Function(0,0,(a,s)-> { observed.add(ResourceBudget.current()); return List.of(new Value.Int(42)); })));
        try(Engine engine=new Engine(text->{},Map.of(),List.of(probe),limits(8L<<20))) {
            assertEquals("42",engine.evaluate("macro.ss","(import (for (rnrs) run expand) (for (resource probe) run expand)) "
                +"(define-syntax m (lambda (s) (observe) #'(observe))) (m)").value.toString());
            assertEquals(2,observed.size()); assertNotNull(observed.get(0)); assertSame(observed.get(0),observed.get(1));
        }
    }
    @Test void macroInitializerAllocationIsBudgetedAndDoesNotPoisonLaterCompilation() {
        try(Engine engine=engine(limits(2L<<20))) {
            resource(()->engine.evaluate("macro-allocation.ss","(import (for (rnrs) run expand)) "
                +"(define-syntax m (begin (let loop () (make-bytevector 65536) (loop)) (lambda (s) #'42))) (m)"),"Allocation");
            assertEquals("42",engine.evaluate("next","42").value.toString());
        }
    }
    @Test void runtimeEvalCannotObtainAFreshLedgerForEachNestedEvaluation() {
        try(Engine engine=engine(limits(2L<<20))) {
            resource(()->engine.evaluate("eval.ss","(import (rnrs) (rnrs eval)) (define env (environment '(rnrs))) "
                +"(do ((i 0 (+ i 1))) ((= i 1000) 42) (eval '(make-bytevector 65536) env))"),"Allocation");
            assertEquals("42",engine.evaluate("next","42").value.toString());
        }
    }
    @Test void repeatedContinuationCaptureExhaustsTheSnapshotDomainBeforeGeneralAllocation() {
        ResourceLimits limits=new ResourceLimits(8L<<20,1L<<20,4096);
        try(Engine engine=engine(limits); Engine.Fiber fiber=engine.start("capture.ss","(import (rnrs)) "
                +"(let loop ((i 0) (kept '())) (if (= i 10000) i (loop (+ i 1) (cons (call/cc (lambda (k) k)) kept))))")) {
            while(!fiber.isTerminal())fiber.runSlice(128);
            resource(fiber::result,"snapshot"); bounded(fiber.resources(),limits);
            assertTrue(fiber.resources().snapshotBytes>0); assertTrue(fiber.resources().allocationBytes<limits.allocationBytes);
        }
    }
    @Test void continuationRestorationAlsoConsumesTheSharedSnapshotQuota() {
        try(Engine engine=engine(new ResourceLimits(8L<<20,1L<<20,4096))) {
            resource(()->engine.evaluate("restore.ss","(import (rnrs)) (let ((k #f) (n 0)) "
                +"(call/cc (lambda (c) (set! k c))) (set! n (+ n 1)) (if (< n 10000) (k #f) n))"),"snapshot");
        }
    }
    @Test void persistentInteractionDoesNotResetSourceOrAllocationUsageOnEachInput() {
        ResourceLimits limits=new ResourceLimits(8L<<20,100,1L<<20);
        try(Engine engine=engine(limits); Engine.Interaction repl=engine.interaction()) {
            long initial=repl.resources().sourceBytes,previous=repl.resources().allocationBytes;
            int accepted=0;
            while(true) {
                try { repl.evaluate("repl","42"); accepted++; }
                catch(Source.Error failure) { assertEquals("resource",failure.code); assertTrue(failure.detail.contains("Source")); break; }
                assertTrue(repl.resources().allocationBytes>previous); previous=repl.resources().allocationBytes;
            }
            assertEquals((100-initial)/2,accepted); bounded(repl.resources(),limits);
        }
    }
    @Test void activeFibersHaveIndependentLedgersAndScopeDoesNotLeakBetweenSlices() {
        try(Engine engine=engine(new ResourceLimits(8L<<20,1L<<20,0));
                Engine.Fiber first=engine.start("denied.ss","(call/cc (lambda (k) 42))");
                Engine.Fiber second=engine.start("allowed.ss","42")) {
            while(!first.isTerminal())first.runSlice(16);
            resource(first::result,"snapshot"); assertNull(ResourceBudget.current());
            while(!second.isTerminal())second.runSlice(16);
            assertEquals("42",second.result().value.toString()); assertEquals(0,second.resources().snapshotBytes);
        }
    }
    @Test void allocationFailureStillRunsHostFinalizationWithoutAnExhaustedBudget() {
        AtomicInteger flushed=new AtomicInteger();
        ByteArrayOutputStream sink=new ByteArrayOutputStream() {
            public void flush() { assertNull(ResourceBudget.current()); new Value.Str("a".repeat(1000),true); flushed.incrementAndGet(); }
        };
        HostIO io=new HostIO(new ByteArrayInputStream(new byte[0]),sink,sink);
        try(Engine engine=new Engine(io,Map.of(),List.of(),limits(2L<<20))) {
            resource(()->engine.evaluate("cleanup.ss",ALLOCATE),"Allocation"); assertEquals(1,flushed.get());
        }
    }
    @Test void executorRetiresAnOverBudgetTaskAndRunsTheNextTaskWithItsOwnBudget() throws Exception {
        SchemeExecutor executor=new SchemeExecutor(text->{},Map.of(),List.of(),new ResourceLimits(8L<<20,1L<<20,0));
        try {
            SchemeExecutor.Execution denied=executor.submit("denied","(call/cc (lambda (k) 42))");
            ExecutionException failure=assertThrows(ExecutionException.class,()->denied.await(Duration.ofSeconds(5)));
            assertInstanceOf(Source.Error.class,failure.getCause()); assertEquals("resource",((Source.Error)failure.getCause()).code);
            assertEquals("42",executor.submit("next","42").await(Duration.ofSeconds(5)).value.toString());
        } finally { executor.close(); assertTrue(executor.awaitTermination(Duration.ofSeconds(5))); }
        assertNull(executor.terminationFailure());
    }
    @Test void pendingRetirementRunsWithoutTheEvaluationAllocationBudget() {
        java.util.concurrent.atomic.AtomicReference<PendingToken> token=new java.util.concurrent.atomic.AtomicReference<>();
        AtomicInteger closed=new AtomicInteger();
        NativeLibrary library=new NativeLibrary("resource pending",List.of(BigInteger.ONE),Map.of("wait",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken next=context.pending(Duration.ofSeconds(5),()->{},()-> {
                    assertNull(ResourceBudget.current()); new Value.Bytes(new byte[1000],true); closed.incrementAndGet();
                }); token.set(next); return HostOutcome.pending(next);
            })));
        try(Engine engine=new Engine(text->{},Map.of(),List.of(library),limits(2L<<20));
                Engine.Fiber fiber=engine.start("pending","(import (rnrs) (resource pending)) (wait) 42")) {
            while(fiber.state()==Engine.FiberState.READY)fiber.runSlice(128);
            assertEquals(Engine.FiberState.WAITING,fiber.state()); assertTrue(token.get().succeed(List.of(Value.TRUE)));
            while(!fiber.isTerminal())fiber.runSlice(128);
            assertEquals("42",fiber.result().value.toString()); assertEquals(1,closed.get());
        }
    }
    @Test void exhaustedBudgetCannotInterruptDebuggerFailureCaptureOrLeaveTheInteractionRunning() {
        NativeLibrary library=new NativeLibrary("resource drain",List.of(BigInteger.ONE),Map.of("drain",
            new NativeLibrary.Function(0,0,(args,span)-> {
                ResourceBudget budget=ResourceBudget.current(); ResourceBudget.allocate(budget.limits.allocationBytes-budget.usage().allocationBytes);
                return List.of(Value.TRUE);
            })));
        try(Engine engine=new Engine(text->{},Map.of(),List.of(library),limits(2L<<20)); Engine.Interaction repl=engine.interaction()) {
            repl.evaluate("define","(import (rnrs) (resource drain)) (define marker (list 1 2 3))");
            resource(()->repl.evaluate("debug-resource","(drain)"),"Allocation");
            assertEquals(Engine.FiberState.FAILED,repl.state()); assertNotNull(repl.snapshot());
            assertNull(ResourceBudget.current());
        }
    }
}
