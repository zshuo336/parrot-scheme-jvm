package parrot.lang.scheme;

import java.util.Map;
import java.util.List;
import java.math.BigInteger;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExpansionReentryTest {
    private String eval(String source) {
        try(Engine engine=new Engine()) { return engine.evaluate("nested-expansion.ss",source).value.toString(); }
    }
    @Test void nestedEvalCanVisitANewLibraryAndApplyItsProceduralMacro() {
        String source="(library (helper) (export inner) (import (rnrs)) (define-syntax inner (lambda (stx) #'42))) "
            +"(import (rnrs) (for (rnrs eval) expand)) "
            +"(define-syntax outer (let ((e (environment '(rnrs) '(helper)))) "
            +"(lambda (stx) (datum->syntax #'outer (eval '(inner) e))))) (list (outer) (outer))";
        assertEquals("(42 42)",eval(source));
    }
    @Test void nestedActivationsShareTheSameLibraryCellsWithoutLosingTheOuterLexicalFrame() {
        String source="(library (shared) (export next) (import (rnrs)) "
            +"(define n 0) (define (next) (set! n (+ n 1)) n)) "
            +"(library (inner) (export inner) (import (rnrs) (for (shared) expand)) "
            +"(define-syntax inner (lambda (stx) (datum->syntax #'inner (next))))) "
            +"(import (rnrs) (for (rnrs eval) expand) (for (shared) expand)) "
            +"(define-syntax outer (lambda (stx) (let* ((a (next)) (b (eval '(inner) (environment '(rnrs) '(inner)))) "
            +"(c (next))) (datum->syntax #'outer (list 'quote (list a b c)))))) (list (outer) (outer))";
        assertEquals("((1 2 3) (4 5 6))",eval(source));
    }
    @Test void nestedMacroCanEscapeToAnActiveOuterExpansionContinuation() {
        String source="(library (shared) (export box) (import (rnrs)) (define box (vector #f))) "
            +"(library (inner) (export inner) (import (rnrs) (for (shared) expand)) "
            +"(define-syntax inner (lambda (stx) ((vector-ref box 0) #'42)))) "
            +"(import (rnrs) (for (rnrs eval) expand) (for (shared) expand)) "
            +"(define-syntax outer (lambda (stx) (call/cc (lambda (leave) (vector-set! box 0 leave) "
            +"(eval '(inner) (environment '(rnrs) '(inner))) #'0)))) (outer)";
        assertEquals("42",eval(source));
    }
    @Test void crossActivationEscapeRunsInnerAndOuterDynamicWindAfterProceduresOnce() {
        String source="(library (shared) (export box add events) (import (rnrs)) "
            +"(define box (vector #f)) (define entries '()) (define (add e) (set! entries (append entries (list e)))) (define (events) entries)) "
            +"(library (inner) (export inner) (import (rnrs) (for (shared) expand)) "
            +"(define-syntax inner (lambda (stx) (dynamic-wind (lambda () (add 'inner-in)) "
            +"(lambda () ((vector-ref box 0) #'42)) (lambda () (add 'inner-out)))))) "
            +"(import (rnrs) (for (rnrs eval) expand) (for (shared) expand)) "
            +"(define-syntax outer (lambda (stx) (let ((value (call/cc (lambda (leave) (vector-set! box 0 leave) "
            +"(dynamic-wind (lambda () (add 'outer-in)) (lambda () (eval '(inner) (environment '(rnrs) '(inner)))) "
            +"(lambda () (add 'outer-out))))))) "
            +"(datum->syntax #'outer (list 'quote (list (syntax->datum value) (events))))))) (outer)";
        assertEquals("(42 (outer-in inner-in inner-out outer-out))",eval(source));
    }
    @Test void outerHandlersCatchNestedMacroSyntaxConditionsAndTheRealmRemainsUsable() {
        String source="(library (inner) (export bad good) (import (rnrs)) "
            +"(define-syntax bad (lambda (stx) (syntax-violation 'bad \"nested\" stx))) "
            +"(define-syntax good (lambda (stx) #'42))) "
            +"(import (rnrs) (for (rnrs eval) expand)) "
            +"(define-syntax outer (lambda (stx) (let ((e (environment '(rnrs) '(inner)))) "
            +"(let ((caught (guard (c ((syntax-violation? c) (condition-message c))) (eval '(bad) e)))) "
            +"(datum->syntax #'outer (list 'quote (list caught (eval '(good) e)))))))) (outer)";
        assertEquals("(\"nested\" 42)",eval(source));
    }
    @Test void completedLibraryInitializationContinuationCannotReturnASecondTime() {
        String source="(library (init) (export resume) (import (rnrs)) "
            +"(define saved #f) (define (resume) (saved 7)) (call/cc (lambda (k) (set! saved k) 1))) "
            +"(import (rnrs) (init)) (resume)";
        Source.Error failure=assertThrows(Source.Error.class,()->eval(source));
        assertEquals("assertion",failure.code);
        assertTrue(failure.getMessage().contains("initialization continuation reentered"));
    }
    @Test void failuresDuringNestedLibraryVisitsDoNotInvalidateOtherCompletedLibraries() {
        Map<String,String> libraries=Map.of(
            "bad.sls","(library (bad) (export missing) (import (rnrs)) (define-syntax m (lambda (stx) #'1)))",
            "good.sls","(library (good) (export m) (import (rnrs)) (define-syntax m (lambda (stx) #'42)))");
        String source="(import (rnrs) (for (rnrs eval) expand)) "
            +"(define-syntax outer (lambda (stx) (guard (c (else #f)) (environment '(bad))) "
            +"(datum->syntax #'outer (eval '(m) (environment '(rnrs) '(good)))))) (outer)";
        try(Engine engine=new Engine(text->{},libraries)) {
            assertEquals("42",engine.evaluate("failure.ss",source).value.toString());
        }
    }
    @Test void expansionEscapeUnwindsMultipleSuspendedCompilerActivations() {
        String source="(library (shared) (export box) (import (rnrs)) (define box (vector #f))) "
            +"(library (last) (export last) (import (rnrs) (for (shared) expand)) "
            +"(define-syntax last (lambda (stx) ((vector-ref box 0) #'42)))) "
            +"(library (middle) (export middle) (import (rnrs) (for (rnrs eval) expand)) "
            +"(define-syntax middle (lambda (stx) (eval '(last) (environment '(rnrs) '(last))) #'0))) "
            +"(import (rnrs) (for (rnrs eval) expand) (for (shared) expand)) "
            +"(define-syntax outer (lambda (stx) (call/cc (lambda (leave) (vector-set! box 0 leave) "
            +"(eval '(middle) (environment '(rnrs) '(middle))) #'0)))) (outer)";
        assertEquals("42",eval(source));
    }
    @Test void recursiveDynamicExpansionHasABoundedDepthInsteadOfOverflowingTheJavaStack() {
        Map<String,String> libraries=Map.of("recursive.sls","(library (recursive) (export again) "
            +"(import (rnrs) (for (rnrs eval) expand)) (define-syntax again (lambda (stx) "
            +"(eval '(again) (environment '(rnrs) '(recursive))) #'0)))");
        try(Engine engine=new Engine(text->{},libraries)) {
            Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("depth.ss","(import (recursive)) (again)"));
            assertEquals("restriction",failure.code);
            assertTrue(failure.getMessage().contains("activation depth limit"));
            assertEquals("42",engine.evaluate("after.ss","(+ 40 2)").value.toString());
        }
    }
    @Test void nestedPendingHostCallsAreRetiredWithoutCorruptingTheOuterExpansionState() {
        AtomicInteger cancelled=new AtomicInteger(),closed=new AtomicInteger();
        AtomicReference<PendingToken> pending=new AtomicReference<>();
        NativeLibrary library=new NativeLibrary("parrot wait",List.of(BigInteger.ONE),Map.of("wait-value",
            NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
                PendingToken token=context.pending(Duration.ofSeconds(20),cancelled::incrementAndGet,closed::incrementAndGet);
                pending.set(token); return HostOutcome.pending(token);
            })));
        Map<String,String> sources=Map.of("inner.sls","(library (inner) (export inner) "
            +"(import (rnrs) (for (parrot wait) expand)) (define-syntax inner (lambda (stx) (wait-value) #'0)))");
        String source="(import (rnrs) (for (rnrs eval) expand)) "
            +"(define-syntax outer (lambda (stx) "
            +"(let ((caught (guard (c ((implementation-restriction-violation? c) #t)) "
            +"(eval '(inner) (environment '(rnrs) '(inner)))))) (datum->syntax #'outer caught)))) (outer)";
        try(Engine engine=new Engine(text->{},sources,List.of(library))) {
            assertEquals("#t",engine.evaluate("pending.ss",source).value.toString());
        }
        assertEquals(1,cancelled.get()); assertEquals(1,closed.get());
        assertNotNull(pending.get()); assertFalse(pending.get().succeed(List.of(new Value.Int(99))));
    }
}
