package parrot.lang.scheme.testkit;

import java.util.List;
import java.util.Map;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.Source;

/** Public embedding contracts, independent of JUnit and suitable for a small ART heap. */
public final class DiagnosticsProbe {
    private static void require(boolean condition,String message) {
        if(!condition)throw new AssertionError(message);
    }
    private static Source.Error failure(Runnable action) {
        try { action.run(); } catch(Source.Error caughtProblem) { return caughtProblem; }
        throw new AssertionError("Expected a Scheme error");
    }
    public static String[] verify() {
        try(Engine engine=new Engine()) {
            Source.Error caughtProblem=failure(()->engine.evaluate("calls.ss",
                "(define (leaf) (car 1)) (define (outer) (+ 1 (leaf))) (outer)"));
            require(caughtProblem.callTrace().frames.size()==2,"Missing retained calls");
            require(caughtProblem.callTrace().frames.get(0).procedure.startsWith("leaf"),"Wrong active procedure");
            require(caughtProblem.callTrace().frames.get(1).span.text().orElseThrow().equals("(leaf)"),"Wrong caller site");
            try { caughtProblem.callTrace().frames.clear(); throw new AssertionError("Mutable trace"); }
            catch(UnsupportedOperationException expected) { }
            caughtProblem=failure(()->engine.evaluate("tail.ss",
                "(let loop ((n 10000)) (if (zero? n) (car 1) (loop (- n 1))))"));
            require(caughtProblem.callTrace().frames.size()==1 && !caughtProblem.callTrace().truncated,"Tail history was retained");
            caughtProblem=failure(()->engine.evaluate("deep.ss",
                "(let loop ((n 1000)) (if (zero? n) (car 1) (+ 1 (loop (- n 1)))))"));
            require(caughtProblem.callTrace().frames.size()==64 && caughtProblem.callTrace().truncated,"Unbounded or silent truncation");
        }
        Source.Error retained;
        String old="(define (f) (car 1)) (define old f)";
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            session.evaluate("same.ss",old); session.evaluate("same.ss","(define (f) 42)");
            retained=failure(()->session.evaluate("same.ss","(+ 1 (old))"));
            require(session.evaluate("next.ss","(f)").value.toString().equals("42"),"Session did not recover");
        }
        require(retained.callTrace().frames.get(0).span.source.orElseThrow().content().equals(old),"Revision was lost");
        ResourceLimits defaults=ResourceLimits.DEFAULT;
        ResourceLimits policy=new ResourceLimits(defaults.allocationBytes,defaults.sourceBytes,defaults.snapshotBytes,20000);
        try(Engine engine=new Engine(text->{},Map.of(),List.of(),policy)) {
            Source.Error caughtProblem=failure(()->engine.evaluate("budget.ss","(let loop () (loop))"));
            require(caughtProblem.code.equals("resource") && caughtProblem.detail.contains("Work"),"Quota was swallowed");
            require(caughtProblem.callTrace().frames.size()==1,"Emergency trace was lost");
            try(Engine.Interaction session=engine.interaction()) {
                require(session.inspectInput("preview.ss","(")==Engine.InputStatus.INCOMPLETE,"Missing incomplete status");
                caughtProblem=failure(()->session.inspectInput("preview.ss",";"+"x".repeat(25000)));
                require(caughtProblem.code.equals("resource"),"Inspection bypassed the budget");
            }
            try(Engine.Interaction session=engine.interaction()) {
                require(session.inspectInput("preview.ss",";comment")==Engine.InputStatus.EMPTY,"Missing empty status");
                require(session.evaluate("next.ss","42").value.toString().equals("42"),"Reset did not restore the ledger");
            }
        }
        StringBuilder output=new StringBuilder();
        try(Engine engine=new Engine(output::append); Engine.Fiber fiber=engine.start("cancel.ss",
                "(display \"ready\") (let loop () (loop))")) {
            for(int i=0;i<16 && output.length()==0;i++)fiber.runSlice(4096);
            require(output.toString().equals("ready"),"User program did not start");
            fiber.cancel(); while(!fiber.isTerminal())fiber.runSlice(100);
            Source.Error caughtProblem=failure(fiber::result);
            require(caughtProblem.code.equals("cancelled") && !caughtProblem.callTrace().frames.isEmpty(),"Cancellation trace was lost");
            require(fiber.cleanupFailures().isEmpty(),"Cancellation leaked resources");
        }
        return new String[]{"retained-calls-and-immutability", "tail-call-elimination", "bounded-truncation",
            "persistent-source-revisions", "quota-error-diagnostics", "metered-input-and-reset", "cancelled-fiber-diagnostics"};
    }
    public static void main(String[] args) { System.out.println("diagnostics-probe: "+verify().length+" passed"); }
}
