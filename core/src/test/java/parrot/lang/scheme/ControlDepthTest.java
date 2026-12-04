package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ControlDepthTest {
    private Engine.Result run(Engine engine,String source) {
        return engine.evaluate("depth.ss","(import (rnrs)) "+source);
    }
    @Test void nonTailCallsCanExceedTheFormerFixedControlLimit() {
        try(Engine engine=new Engine()) {
            Engine.Result result=run(engine,"(let loop ((n 12000)) (if (zero? n) 0 (+ 1 (loop (- n 1)))))");
            assertEquals("12000",result.value.toString()); assertTrue(result.maxFrames>=12000);
        }
    }
    @Test void deeplyNestedHandlersRestoreTheirParentsAndPermitContinuableReturn() {
        try(Engine engine=new Engine()) {
            assertEquals("42",run(engine,"(let loop ((n 5000)) (if (zero? n) (raise-continuable 42) "
                +"(with-exception-handler (lambda (c) c) (lambda () (loop (- n 1))))))").value.toString());
        }
    }
    @Test void deepWindScopesExecuteEveryBeforeAndAfterExactlyOnce() {
        try(Engine engine=new Engine()) {
            assertEquals("(5000 5000)",run(engine,"(let ((entered 0) (left 0)) (let loop ((n 5000)) "
                +"(unless (zero? n) (dynamic-wind (lambda () (set! entered (+ entered 1))) "
                +"(lambda () (loop (- n 1))) (lambda () (set! left (+ left 1)))))) (list entered left))").value.toString());
        }
    }
    @Test void deepValueReceiversKeepBothValues() {
        try(Engine engine=new Engine()) {
            assertEquals("42",run(engine,"(call-with-values (lambda () (let loop ((n 5000)) "
                +"(if (zero? n) (values 20 22) (call-with-values (lambda () (loop (- n 1))) values)))) +)").value.toString());
        }
    }
    @Test void aDeepContinuationCanRestoreAllSavedCallers() {
        try(Engine engine=new Engine()) {
            assertEquals("5042",run(engine,"(let ((saved #f) (again #t)) (let ((answer (let loop ((n 5000)) "
                +"(if (zero? n) (call/cc (lambda (k) (set! saved k) 0)) (+ 1 (loop (- n 1))))))) "
                +"(if again (begin (set! again #f) (saved 42)) answer)))").value.toString());
        }
    }
    @Test void aLanguageFailureAtDepthStillReachesTheInstalledHandler() {
        try(Engine engine=new Engine()) {
            assertEquals("42",run(engine,"(guard (c ((assertion-violation? c) 42)) "
                +"(let loop ((n 5000)) (if (zero? n) (car 1) (+ 1 (loop (- n 1))))))").value.toString());
        }
    }
    @Test void unboundedControlGrowthStopsAtTheConfiguredAllocationBudget() {
        ResourceLimits limits=new ResourceLimits(16L<<20,1L<<20,1L<<20);
        try(Engine engine=new Engine(text->{},Map.of(),List.of(),limits)) {
            Source.Error failure=assertThrows(Source.Error.class,()->run(engine,
                "(guard (c (else 'swallowed)) (let loop () (+ 1 (loop))))"));
            assertEquals("resource",failure.code); assertTrue(failure.detail.contains("Allocation"));
            assertTrue(failure.callTrace().truncated); assertEquals("42",run(engine,"42").value.toString());
        }
    }
    @Test void deepCaptureStillHonorsItsIndependentSnapshotBudget() {
        try(Engine engine=new Engine(text->{},Map.of(),List.of(),new ResourceLimits(16L<<20,1L<<20,65536))) {
            Source.Error failure=assertThrows(Source.Error.class,()->run(engine,
                "(let loop ((n 5000)) (if (zero? n) (call/cc (lambda (k) 42)) (+ 1 (loop (- n 1)))))"));
            assertEquals("resource",failure.code); assertTrue(failure.detail.contains("snapshot"));
            assertEquals("42",run(engine,"42").value.toString());
        }
    }
    @Test void properTailCallsKeepConstantActiveCallerDepth() {
        try(Engine engine=new Engine()) {
            Engine.Result result=run(engine,"(let loop ((n 100000) (sum 0)) (if (zero? n) sum (loop (- n 1) (+ sum n))))");
            assertEquals("5000050000",result.value.toString()); assertTrue(result.maxFrames<=4);
        }
    }
}
