package parrot.lang.scheme;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EvalTest {
    private static final String IMPORTS="(import (rnrs) (rnrs eval) (rnrs mutable-pairs)) ";
    private String eval(String code) { return new Engine().evaluate("eval.ss",IMPORTS+code).value.toString(); }
    @Test void evalUsesOnlyExplicitImportsAndRespectsImportTransformations() {
        assertEquals("3",eval("(eval '(+ 1 2) (environment '(rnrs base)))"));
        assertEquals("7",eval("(eval '(sum 3 4) (environment '(rename (only (rnrs base) +) (+ sum))))"));
        assertEquals("#t",eval("(define secret 99) (guard (c ((syntax-violation? c) #t)) "
            + "(eval 'secret (environment '(rnrs base))))"));
        assertEquals("#t",eval("(guard (c ((syntax-violation? c) #t)) (eval '(display 1) (environment '(rnrs base))))"));
        assertEquals("2",eval("(eval 2 (environment))"));
    }
    @Test void evalCompilesExpressionsAndRejectsDefinitionsAndAssignmentsToImports() {
        assertEquals("#t",eval("(guard (c ((syntax-violation? c) #t)) (eval '(define x 1) (environment '(rnrs))))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) (not (syntax-violation? c)))) (eval '(set! + 2) (environment '(rnrs))))"));
        assertEquals("3",eval("(eval '((lambda () (define x 1) (set! x 3) x)) (environment '(rnrs)))"));
        assertEquals("#t",eval("(guard (c ((syntax-violation? c) #t)) (eval '(if #t) (environment '(rnrs))))"));
        assertEquals("#t",eval("(define expr '(if #t)) (guard (c ((syntax-violation? c) (eq? expr (syntax-violation-form c)))) "
            + "(eval expr (environment '(rnrs))))"));
    }
    @Test void evalPropagatesMultipleValuesAndExceptionsThroughTheCallingVm() {
        assertEquals("(7 8)",eval("(let-values (((a b) (eval '(values 7 8) (environment '(rnrs))))) (list a b))"));
        assertEquals("caught",eval("(guard (c ((eq? c 'sentinel) 'caught)) (eval '(raise 'sentinel) (environment '(rnrs))))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (eval '(car 1) (environment '(rnrs))))"));
        assertEquals("#t",eval("(eval '(eval '(+ 1 2) (environment '(rnrs base))) (environment '(rnrs) '(rnrs eval))) "
            + "(eval '(procedure? eval) (environment '(rnrs) '(rnrs eval)))"));
    }
    @Test void evalInitializesNewDependenciesOnceAndSharesExistingLibraryCells() {
        Map<String,String> sources=Map.of("state.sls","(library (state) (export next) (import (rnrs)) "
            + "(define n 0) (define (next) (set! n (+ n 1)) n) (display 'init))");
        StringBuilder output=new StringBuilder(); Engine engine=new Engine(output::append,sources);
        assertEquals("(1 2 3)",engine.evaluate("program",IMPORTS+"(define a (environment '(rnrs) '(state))) "
            + "(define b (environment '(rnrs) '(state))) (list (eval '(next) a) (eval '(next) b) (eval '(next) a))").value.toString());
        assertEquals("init",output.toString());
        output.setLength(0);
        assertEquals("(1 2)",engine.evaluate("program","(import (rnrs) (rnrs eval) (state)) "
            + "(list (next) (eval '(next) (environment '(state))))").value.toString());
        assertEquals("init",output.toString());
    }
    @Test void exportedMacrosWorkInDynamicEnvironmentsWithPrivateState() {
        String code="(library (macros) (export plus-secret) (import (rnrs)) (define n 11) "
            + "(define-syntax plus-secret (syntax-rules () ((_ x) (+ n x))))) ";
        assertEquals("13",new Engine().evaluate("program",code+IMPORTS
            + "(eval '(let ((n 999) (+ #f)) (plus-secret 2)) (environment '(rnrs) '(macros)))").value.toString());
    }
    @Test void continuationsCapturedInsideEvalReenterTheCallingFramesAndWindChain() {
        String code="(library (state) (export save! get) (import (rnrs)) (define saved #f) "
            + "(define (save! k) (set! saved k)) (define (get) saved)) ";
        assertEquals("(9 (in out in out))",new Engine().evaluate("program",code
            + "(import (rnrs) (rnrs eval) (state)) (define phase 0) (define trace '()) "
            + "(let ((answer (dynamic-wind (lambda () (set! trace (cons 'in trace))) "
            + "(lambda () (eval '(call/cc (lambda (k) (save! k) 7)) (environment '(rnrs) '(state)))) "
            + "(lambda () (set! trace (cons 'out trace)))))) "
            + "(if (= phase 0) (begin (set! phase 1) ((get) 9)) (list answer (reverse trace))))").value.toString());
    }
    @Test void evalCannotEscapeTheInstructionBudgetOrCancellation() {
        Engine engine=new Engine();
        assertEquals("resource",assertThrows(Source.Error.class,()->engine.evaluate("loop",IMPORTS
            + "(eval '(let loop () (loop)) (environment '(rnrs)))",5000,new AtomicBoolean())).code);
        Engine.Result result=engine.evaluate("tail",IMPORTS+"(eval '(let loop ((n 100000)) (if (= n 0) n (loop (- n 1)))) (environment '(rnrs)))");
        assertEquals("0",result.value.toString()); assertTrue(result.maxFrames<10);
        assertEquals("cancelled",assertThrows(Source.Error.class,()->engine.evaluate("cancel",IMPORTS
            + "(eval 1 (environment))",10000,new AtomicBoolean(true))).code);
    }
    @Test void cyclicDatumsAndRuntimeObjectsAreRejectedWithoutJavaRecursion() {
        assertEquals("#t",eval("(define expression (list '+ 1)) (set-cdr! (cdr expression) expression) "
            + "(guard (c ((syntax-violation? c) #t)) (eval expression (environment '(rnrs))))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (eval (current-output-port) (environment '(rnrs))))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (eval 1 'not-an-environment))"));
    }
    @Test void repeatedCompilationDoesNotMutateEnvironmentBindings() {
        assertEquals("(3 7 #t)",eval("(define env (environment '(rnrs))) "
            + "(list (eval '(+ 1 2) env) (eval '((lambda () (define private 7) private)) env) "
            + "(guard (c ((syntax-violation? c) #t)) (eval 'private env)))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (environment '(missing)))"));
    }
    @Test void nullEnvironmentContainsSyntaxButNoProcedures() {
        assertEquals("7",new Engine().evaluate("null","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "((eval '(lambda (x) x) (null-environment 5)) 7)").value.toString());
        assertEquals("(a b)",new Engine().evaluate("null","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(eval '(quote (a b)) (null-environment 5))").value.toString());
        assertEquals("#t",new Engine().evaluate("null","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(guard (c ((syntax-violation? c) #t)) (eval '(+ 1 2) (null-environment 5)))").value.toString());
    }
    @Test void reportEnvironmentContainsCompatibilityProceduresAndDelay() {
        assertEquals("(5 2.0)",new Engine().evaluate("report","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(eval '(list (force (delay (+ 2 3))) (exact->inexact 2)) (scheme-report-environment 5))").value.toString());
        assertEquals("3",new Engine().evaluate("report","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(eval '(eval '(+ 1 2) (scheme-report-environment 5)) (scheme-report-environment 5))").value.toString());
    }
    @Test void reportEnvironmentDoesNotExposeNewOrRemovedInterfaces() {
        for(String name:new String[]{"environment","raise","vector-map","load","interaction-environment","transcript-on","char-ready?"})
            assertEquals("#t",new Engine().evaluate("report","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
                + "(guard (c ((syntax-violation? c) #t)) (eval '"+name+" (scheme-report-environment 5)))").value.toString(),name);
    }
    @Test void reportVersionsMustBeExactlyFiveAndArityIsChecked() {
        for(String value:new String[]{"4","6","5.0","#t","'five"})
            assertEquals("#t",new Engine().evaluate("report","(import (rnrs) (rnrs r5rs)) "
                + "(guard (c ((assertion-violation? c) #t)) (scheme-report-environment "+value+"))").value.toString());
        assertEquals("arity",assertThrows(Source.Error.class,()->new Engine().evaluate("report","(import (rnrs r5rs)) (null-environment)")).code);
    }
    @Test void compatibilityMutatorsWorkAndImportedProcedureBindingsStayReadOnly() {
        assertEquals("(9)",new Engine().evaluate("report","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(eval '(let ((p (list 1))) (set-car! p 9) p) (scheme-report-environment 5))").value.toString());
        assertEquals("#t",new Engine().evaluate("report","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(guard (c ((assertion-violation? c) (not (syntax-violation? c)))) (eval '(set! car #f) (scheme-report-environment 5)))").value.toString());
    }
    @Test void compatibilityEvaluationSharesCurrentPortsAndTheVmBudget() {
        StringBuilder output=new StringBuilder();
        new Engine(output::append).evaluate("report","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(eval '(display \"ok\") (scheme-report-environment 5))"); assertEquals("ok",output.toString());
        assertEquals("resource",assertThrows(Source.Error.class,()->new Engine().evaluate("report", "(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(eval '(let loop () (loop)) (scheme-report-environment 5))",5000,new AtomicBoolean())).code);
    }
}
