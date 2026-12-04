package parrot.lang.scheme;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InteractionTest {
    @Test void rejectedSubmissionReleasesNewDeclarationsAndTheirCachedImports() {
        String existing = "(library (bridge) (export price) (import (prices)))";
        String declaration = "(library (prices) (export price) (import (rnrs)) (define price 1))";
        try (Engine engine = new Engine(text -> {}, Map.of("bridge.sls", existing));
             Engine.Interaction session = engine.interaction()) {
            assertThrows(Source.Error.class, () -> value(session, declaration + "(import (bridge)) (if #t)"));
            assertThrows(Source.Error.class, () -> value(session, "(import (bridge)) price"));
            assertThrows(Source.Error.class, () -> value(session, "(import (prices)) price"));
            assertEquals("42", value(session, declaration.replace("price 1", "price 42") + "(import (bridge)) price"));
            assertThrows(Source.Error.class, () -> value(session, declaration));
            assertEquals("42", value(session, "(import (prices)) price"));
        }
    }

    @Test void rejectedDeclarationBatchPreservesPreviouslyLoadedVersionAndLiveState() {
        String prefix = "(library (counter (1)) (export next) (import (rnrs)) "
                + "(define n 0) (define (next) (set! n (+ 1 n)) n))";
        String newer = "(library (counter (2)) (export next) (import (rnrs)) (define (next) 42))";
        try (Engine engine = new Engine(); Engine.Interaction session = engine.interaction()) {
            assertEquals("1", value(session, prefix + "(import (counter)) (next)"));
            assertThrows(Source.Error.class, () -> value(session, newer + prefix));
            assertEquals("2", value(session, "(import (counter)) (next)"));
            assertEquals("42", value(session, newer + "(import (prefix (counter (2)) new:)) (new:next)"));
        }
    }

    @Test void preflightRejectsNewLibrariesAfterAnEarlierInitializerFailed() {
        String failing = "(library (bad) (export) (import (rnrs)) (assert #f))";
        String fresh = "(library (fresh) (export answer) (import (rnrs)) (define answer 42))";
        try (Engine engine = new Engine(); Engine.Interaction session = engine.interaction()) {
            assertThrows(Source.Error.class, () -> value(session, failing + "(import (bad))"));
            assertThrows(Source.Error.class, () -> value(session, fresh + "(import (fresh) (bad)) answer"));
            assertThrows(Source.Error.class, () -> value(session, "(import (fresh)) answer"));
            assertEquals("42", value(session, fresh + "(import (fresh)) answer"));
            assertThrows(Source.Error.class, () -> value(session, failing));
        }
    }

    @Test void independentEnvironmentsDoNotExhaustLaterImportsOrDeclarations() {
        String lib = "(library (lifetime one) (export answer) (import (rnrs base)) (define answer 42))";
        try (Engine engine = new Engine(text -> {}, Map.of("one.sls", lib));
             Engine.Interaction session = engine.interaction()) {
            String program = "(let loop ((n 10001)) (let ((e (environment '(lifetime one)))) "
                + "(if (= n 1) (eval 'answer e) (loop (- n 1)))))";
            assertEquals("42", value(session, program));
            value(session, "(library (lifetime two) (export answer) (import (lifetime one)))");
            assertEquals("42", value(session, "(import (lifetime two)) answer"));
        }
    }

    @Test void temporaryEvalCodeDoesNotExhaustTheInteractionUnitLimit() {
        try (Engine engine = new Engine(); Engine.Interaction session = engine.interaction()) {
            assertEquals("42", value(session, "(define saved (eval '(lambda () 42) "
                + "(environment '(only (rnrs) lambda)))) (saved)"));
            int retained = session.snapshot().units;
            assertEquals("10001", value(session, "(let ((env (environment))) (let loop ((n 0)) "
                + "(if (= n 10001) n (loop (+ n (eval 1 env))))))"));
            assertEquals(retained + 1, session.snapshot().units);
            assertEquals("42", value(session, "(saved)"));
        }
    }

    @Test void transitiveImportsShareOneLimitAndFailureAllowsIndependentRetry() {
        String leaf = "(library (leaf) (export) (import))";
        String repeated = "(leaf) ".repeat(5000);
        String first = "(library (first) (export) (import " + repeated + "))";
        String second = "(library (second) (export) (import " + repeated + "))";
        try (Engine engine = new Engine(text -> {}, Map.of("leaf", leaf, "first", first, "second", second));
             Engine.Interaction session = engine.interaction()) {
            Source.Error error = assertThrows(Source.Error.class, () -> value(session, "(import (first) (second))"));
            assertEquals("restriction", error.code);
            assertTrue(error.getMessage().contains("Library resolution work limit"));
            assertEquals("42", value(session, "(import (second)) 42"));
        }
    }

    private String value(Engine.Interaction session,String source) {
        return Engine.write(session.evaluate("test.ss",source).value);
    }
    private void advance(Engine.Interaction session) {
        for(int i=0;i<10000 && !session.isTerminal() && !session.debugger().paused();i++)session.pump(128);
        assertTrue(session.isTerminal() || session.debugger().paused(),"Evaluation did not settle");
    }
    @Test void cellsClosuresMutableObjectsAndMacrosPersistWithoutReplay() {
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        try(Engine engine=new Engine(new HostIO(new ByteArrayInputStream(new byte[0]),output,output),Map.of());
            Engine.Interaction session=engine.interaction()) {
            value(session,"(define n 1) (define box (vector 0)) (define (get x) (+ n x)) (display \"once\")");
            assertEquals("3",value(session,"(get 2)"));
            value(session,"(set! n 10) (vector-set! box 0 7)");
            assertEquals("(12 7)",value(session,"(list (get 2) (vector-ref box 0))"));
            value(session,"(define n 20)");
            assertEquals("22",value(session,"(get 2)"));
            value(session,"(define-syntax inc (syntax-rules () ((_ x) (+ x 1))))");
            assertEquals("21",value(session,"(inc n)"));
            assertTrue(session.syntaxBindings().contains("inc"));
            assertEquals("once",output.toString(StandardCharsets.UTF_8));
        }
    }
    @Test void importedLibraryInitializesOnceAndExportsKeepTheirIdentity() {
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        String library="(library (counter) (export next) (import (rnrs)) "
            +"(define n 0) (define (next) (set! n (+ n 1)) n) (display \"init\"))";
        try(Engine engine=new Engine(new HostIO(new ByteArrayInputStream(new byte[0]),output,output),Map.of("counter.sls",library));
            Engine.Interaction session=engine.interaction()) {
            value(session,"(import (counter))"); assertEquals("1",value(session,"(next)"));
            value(session,"(import (counter))"); assertEquals("2",value(session,"(next)"));
            assertEquals("init",output.toString(StandardCharsets.UTF_8));
        }
    }
    @Test void errorsBudgetsAndCancellationPermitNewExpressionsAndKeepEarlierEffects() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(define n 0)");
            assertThrows(Source.Error.class,()->value(session,"(set! n 9) (car 42)"));
            assertFalse(session.snapshot().frames.isEmpty());
            assertTrue(session.snapshot().failure.contains("Expected pair"));
            assertEquals("9",value(session,"n"));
            assertThrows(Source.Error.class,()->value(session,"(broken"));
            session.budget(100);
            assertEquals("resource",assertThrows(Source.Error.class,()->value(session,"(let loop () (loop))")).code);
            assertEquals("42",value(session,"42"));
            session.start("cancel.ss","(let loop () (loop))"); session.cancel(); advance(session);
            assertEquals(Engine.FiberState.CANCELLED,session.state());
            assertThrows(Source.Error.class,session::result);
            assertEquals("43",value(session,"43"));
        }
    }
    @Test void continuationAndPortRemainLiveAcrossSubmissions() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(define saved #f) (define p #f) (define extract #f) "
                +"(let-values (((out get) (open-string-output-port))) (set! p out) (set! extract get))");
            assertEquals("1",value(session,"(call/cc (lambda (k) (set! saved k) 1))"));
            assertEquals("99",value(session,"(saved 99)"));
            value(session,"(display \"a\" p)"); value(session,"(display \"b\" p)");
            assertEquals("\"ab\"",value(session,"(extract)"));
        }
    }
    @Test void sessionsAreIsolatedAndClosedWithTheirEngine() {
        Engine engine=new Engine(); Engine.Interaction first=engine.interaction(), second=engine.interaction();
        value(first,"(define private 1)");
        assertThrows(Source.Error.class,()->value(second,"private"));
        engine.close(); engine.close(); first.close();
        assertThrows(IllegalStateException.class,first::snapshot);
    }
    @Test void readerClassifiesIncompleteInputWithoutGuessingErrorText() {
        for(String input:List.of("(","'","#| comment","\"abc","(a .", "#;", "#\\"))
            assertTrue(assertThrows(Source.Error.class,()->new Reader("read.ss",input).readAll()).incomplete,input);
        for(String input:List.of(")","(a]","\\z","\"\\q\""))
            assertFalse(assertThrows(Source.Error.class,()->new Reader("read.ss",input).readAll()).incomplete,input);
    }
    @Test void procedureBreakpointAndInstructionStepPreserveLocalsAndSideEffects() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(define count 0) (define (add x) (set! count (+ count 1)) (+ x 3))");
            session.debugger().breakProcedure("add");
            session.start("call.ss","(add 7)"); advance(session);
            assertTrue(session.debugger().paused()); assertEquals("CALL add",session.event().operation);
            long before=session.event().instructions;
            session.debugger().resume(Debugger.Mode.INSTRUCTION,session.event()); advance(session);
            assertEquals(before+1,session.event().instructions);
            assertEquals("7",session.snapshot().frames.get(0).environments.get(0).get("x"));
            assertEquals("none",session.snapshot().scheduledProcedure); assertTrue(session.snapshot().arguments.isEmpty());
            assertTrue(session.inspect("x",0).contains("7"));
            assertTrue(session.disassemble("add").stream().anyMatch(line->line.contains("SET")));
            session.debugger().resume(Debugger.Mode.CONTINUE,session.event()); advance(session);
            assertTrue(session.isTerminal()); assertEquals("10",Engine.write(session.result().value));
            assertEquals("1",value(session,"count"));
        }
    }
    @Test void sourceBreakpointsNextFinishAndTraceAreBounded() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(define (f x)\n (+ x 1))");
            int breakpoint=session.debugger().breakAt("call.ss",2);
            session.start("call.ss","(+ 2\n (f 3))"); advance(session);
            assertTrue(session.debugger().paused()); assertEquals(2,session.event().source.line);
            assertTrue(session.debugger().delete(breakpoint));
            session.debugger().resume(Debugger.Mode.NEXT,session.event()); advance(session);
            assertTrue(session.isTerminal() || session.event().depth<=1);
            if(!session.isTerminal()) { session.debugger().resume(Debugger.Mode.CONTINUE,session.event()); advance(session); }
            assertEquals("6",Engine.write(session.result().value));
            session.debugger().trace(Debugger.Trace.INSTRUCTIONS);
            value(session,"(let loop ((n 200)) (if (= n 0) n (loop (- n 1))))");
            assertEquals(1024,session.debugger().history().size());
            assertTrue(session.disassemble("").stream().anyMatch(line->line.contains("test.ss")));
            session.debugger().clearHistory(); assertTrue(session.debugger().history().isEmpty());
        }
    }
    @Test void cyclicInspectionDoesNotCallUserCodeOrLoop() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(define p (cons 1 '())) (set-cdr! p p)");
            assertTrue(session.inspect("p",0).contains("#ref"));
            assertFalse(session.snapshot().globals.isEmpty());
        }
    }
    @Test void interactiveRedefinitionAndMixedTopLevelFormsDoNotRelaxFileBodies() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            assertEquals("2",value(session,"(+ 1 2) (define x 2) x"));
            value(session,"(define-syntax m (syntax-rules () ((_) 10)))");
            assertEquals("10",value(session,"(m)"));
            value(session,"(define-syntax m (syntax-rules () ((_) 20)))");
            assertEquals("20",value(session,"(m)"));
            assertThrows(Source.Error.class,()->value(session,"(let () 1 (define y 2) y)"));
            assertThrows(Source.Error.class,()->engine.evaluate("file.ss","1 (define y 2) y"));
        }
    }
    @Test void aliasBreakpointsArgumentsCapturedClosuresAndHashtableEntriesAreInspectable() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(define (f x) (+ x 1)) (define alias f) "
                +"(define adder ((lambda (captured) (lambda (x) (+ captured x))) 9)) "
                +"(define h (make-eq-hashtable)) (hashtable-set! h 'answer 42)");
            assertTrue(session.inspect("adder",0).contains("captured = 9"));
            assertTrue(session.inspect("h",0).contains("key[0]"));
            assertTrue(session.inspect("h",0).contains("42"));
            session.debugger().breakProcedure("alias"); session.start("alias.ss","(alias 5)"); advance(session);
            assertTrue(session.debugger().paused()); assertEquals(List.of("5"),session.snapshot().arguments);
            session.debugger().resume(Debugger.Mode.CONTINUE,session.event()); advance(session);
            assertEquals("6",Engine.write(session.result().value));
        }
    }
    @Test void importedRenamesAreVisibleInSnapshotsAndInspection() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(import (rename (only (rnrs base) +) (+ plus)))");
            assertTrue(session.snapshot().globals.containsKey("plus"));
            assertTrue(session.inspect("plus",0).contains("procedure"));
            assertEquals("3",value(session,"(plus 1 2)"));
        }
    }
    @Test void previewsBoundHugeAndCyclicValuesBeforeTraversingThem() {
        Value.Vec vector=new Value.Vec(java.util.Collections.nCopies(100_000,new Value.Int(7)),true);
        vector.set(0,vector);
        assertTrue(Debugger.render(vector).contains("#<ref:"));
        assertTrue(Debugger.render(vector).length()<=512);
        assertTrue(Debugger.render(new Value.Str("a".repeat(100_000),true)).length()<=512);
        assertTrue(Debugger.render(new Value.Int(java.math.BigInteger.ONE.shiftLeft(1_000_000))).contains("bits="));
    }
    @Test void nextSkipsTheCalleeAndFinishReturnsToItsCallerWithoutDuplicateFrames() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(define (f x) (+ x 1))");
            session.debugger().breakProcedure("f");
            session.start("next.ss","(+ 2 (f 3))"); advance(session);
            assertEquals(1,session.snapshot().frames.size()); assertEquals(1,session.event().depth);
            session.debugger().clearBreakpoints();
            session.debugger().resume(Debugger.Mode.NEXT,session.event()); advance(session);
            assertTrue(session.isTerminal() || session.snapshot().frames.stream().noneMatch(frame->frame.procedure.equals("f")));
            if(!session.isTerminal()) { session.debugger().resume(Debugger.Mode.CONTINUE,session.event()); advance(session); }
            assertEquals("6",Engine.write(session.result().value));
            session.debugger().breakProcedure("f"); session.start("finish.ss","(+ 2 (f 3))"); advance(session);
            session.debugger().clearBreakpoints();
            session.debugger().resume(Debugger.Mode.INSTRUCTION,session.event()); advance(session);
            assertEquals("f",session.snapshot().frames.get(0).procedure); assertEquals(2,session.event().depth);
            session.debugger().resume(Debugger.Mode.FINISH,session.event()); advance(session);
            assertEquals(1,session.event().depth);
            assertFalse(session.snapshot().frames.stream().anyMatch(frame->frame.procedure.equals("f")));
            session.debugger().resume(Debugger.Mode.CONTINUE,session.event()); advance(session);
            assertEquals("6",Engine.write(session.result().value));
        }
    }
    @Test void recursiveBreakpointsStopOncePerCallAndTailNextDoesNotEnterTheReplacementFrame() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            value(session,"(define (f n) (if (= n 0) 0 (f (- n 1))))");
            session.debugger().breakProcedure("f"); session.start("recursive.ss","(f 3)");
            int stops=0;
            while(!session.isTerminal()) {
                advance(session);
                if(session.debugger().paused()) { stops++; session.debugger().resume(Debugger.Mode.CONTINUE,session.event()); }
                assertTrue(stops<=4,"Breakpoint repeated on an unchanged instruction");
            }
            assertEquals(4,stops); session.debugger().clearBreakpoints();
            session.debugger().breakProcedure("f"); session.start("tail-next.ss","(f 3)"); advance(session);
            assertTrue(session.event().tailCall); session.debugger().clearBreakpoints();
            session.debugger().resume(Debugger.Mode.NEXT,session.event()); advance(session);
            assertTrue(session.isTerminal()); assertEquals("0",Engine.write(session.result().value));
        }
    }
    @Test void pendingHostOperationIsRetiredOnceWhenTheReplIsClosed() {
        java.util.concurrent.atomic.AtomicInteger cancels=new java.util.concurrent.atomic.AtomicInteger(), closes=new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<PendingToken> reference=new java.util.concurrent.atomic.AtomicReference<>();
        NativeLibrary library=new NativeLibrary("repl pending",List.of(java.math.BigInteger.ONE),Map.of(
            "wait-value",NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken token=context.pending(java.time.Duration.ofSeconds(10),cancels::incrementAndGet,closes::incrementAndGet);
                reference.set(token); return HostOutcome.pending(token);
            })));
        try(Engine engine=new Engine(text->{},Map.of(),List.of(library))) {
            Engine.Interaction session=engine.interaction(); session.start("pending.ss","(import (repl pending)) (wait-value)");
            for(int i=0;i<100 && session.state()!=Engine.FiberState.WAITING;i++)session.pump(128);
            assertEquals(Engine.FiberState.WAITING,session.state());
            assertTrue(session.snapshot().pending.startsWith("remaining-nanos="));
            session.close(); session.close();
            assertEquals(1,cancels.get()); assertEquals(1,closes.get());
            assertFalse(reference.get().succeed(List.of(new Value.Int(99))));
            assertThrows(IllegalStateException.class,()->session.start("closed.ss","42"));
        }
    }
}
