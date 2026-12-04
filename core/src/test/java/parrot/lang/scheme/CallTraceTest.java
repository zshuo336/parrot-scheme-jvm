package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CallTraceTest {
    @Test void capturesRealCallsAndConsumedCallSitesWithoutADebugger() {
        String source="(define (leaf x) (car 1))\n(define (middle) (+ 1 (leaf 7)))\n(middle)";
        try(Engine engine=new Engine()) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("calls.ss",source));
            List<Source.CallFrame> frames=caughtProblem.callTrace().frames;
            assertEquals(2,frames.size());
            assertTrue(frames.get(0).procedure.startsWith("leaf"));
            assertEquals("(car 1)",frames.get(0).span.text().orElseThrow());
            assertTrue(frames.get(1).procedure.startsWith("middle"));
            assertEquals("(leaf 7)",frames.get(1).span.text().orElseThrow());
            assertFalse(caughtProblem.callTrace().truncated);
            assertThrows(UnsupportedOperationException.class,frames::clear);
        }
    }
    @Test void tailRecursionDoesNotInventDiscardedCallHistory() {
        try(Engine engine=new Engine()) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("tail.ss",
                "(let recur ((n 100000)) (if (zero? n) (car 1) (recur (- n 1))))"));
            assertEquals(1,caughtProblem.callTrace().frames.size());
            assertFalse(caughtProblem.callTrace().truncated);
        }
    }
    @Test void nonTailRecursionIsBoundedAndExplicitlyTruncated() {
        try(Engine engine=new Engine()) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("deep.ss",
                "(let recur ((n 1000)) (if (zero? n) (car 1) (+ 1 (recur (- n 1)))))"));
            assertEquals(Source.CallTrace.LIMIT,caughtProblem.callTrace().frames.size());
            assertTrue(caughtProblem.callTrace().truncated);
        }
    }
    @Test void sourceVersionsSurviveRedefinitionAndEngineClose() {
        Source.Error failure;
        String original="(define (f) (car 1)) (define old f)";
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            session.evaluate("same.ss",original);
            session.evaluate("same.ss","(define (f) 42)");
            failure=assertThrows(Source.Error.class,()->session.evaluate("same.ss","(+ 1 (old))"));
            assertEquals(original,failure.callTrace().frames.get(0).span.source.orElseThrow().content());
            assertEquals("(+ 1 (old))",failure.callTrace().frames.get(1).span.source.orElseThrow().content());
            assertEquals("42",session.evaluate("same.ss","(f)").value.toString());
        }
        assertEquals(original,failure.callTrace().frames.get(0).span.source.orElseThrow().content());
    }
    @Test void instructionExhaustionStillProducesDiagnosticFrames() {
        try(Engine engine=new Engine()) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("budget.ss",
                "(let recur () (+ 1 (recur)))",1000,new java.util.concurrent.atomic.AtomicBoolean()));
            assertEquals("resource",caughtProblem.code);
            assertFalse(caughtProblem.callTrace().frames.isEmpty());
            assertTrue(caughtProblem.callTrace().frames.size()<=Source.CallTrace.LIMIT);
            assertNull(ResourceBudget.current());
            assertEquals("42",engine.evaluate("next.ss","42").value.toString());
        }
    }
    @Test void workExhaustionDoesNotChargeTheEmergencyDiagnostic() {
        ResourceLimits defaults=ResourceLimits.DEFAULT;
        ResourceLimits limits=new ResourceLimits(defaults.allocationBytes,defaults.sourceBytes,defaults.snapshotBytes,20000);
        try(Engine engine=new Engine(text->{},java.util.Map.of(),List.of(),limits)) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("work.ss","(let recur () (recur))"));
            assertEquals("resource",caughtProblem.code);
            assertTrue(caughtProblem.detail.contains("Work"));
            assertEquals(1,caughtProblem.callTrace().frames.size());
            assertNull(ResourceBudget.current());
        }
    }
    @Test void cancelledFibersRetainLocationsAndReleaseTheLedger() {
        StringBuilder output=new StringBuilder();
        try(Engine engine=new Engine(output::append); Engine.Fiber fiber=engine.start("cancel.ss","(display \"ready\") (let recur () (recur))")) {
            for(int slice=0;slice<16 && output.length()==0;slice++)fiber.runSlice(4096);
            assertEquals("ready",output.toString()); fiber.cancel();
            while(!fiber.isTerminal())fiber.runSlice(100);
            Source.Error caughtProblem=assertThrows(Source.Error.class,fiber::result);
            assertEquals("cancelled",caughtProblem.code);
            assertFalse(caughtProblem.callTrace().frames.isEmpty());
            assertEquals("cancel.ss",caughtProblem.callTrace().frames.get(0).span.name);
            assertNull(ResourceBudget.current());
            assertTrue(fiber.cleanupFailures().isEmpty());
        }
    }
    @Test void lexicalAndStaticErrorsHaveNoInventedRuntimeFrames() {
        try(Engine engine=new Engine()) {
            for(String source:List.of("(","(if)")) {
                Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("static.ss",source));
                assertTrue(caughtProblem.callTrace().frames.isEmpty());
                assertFalse(caughtProblem.callTrace().truncated);
                assertEquals(source,caughtProblem.span.source.orElseThrow().content());
            }
        }
    }
}
