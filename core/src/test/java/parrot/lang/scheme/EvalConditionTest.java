package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EvalConditionTest {
    private static final String IMPORTS="(import (rnrs) (rnrs eval)) ";
    private String classify(String expression,String environment) {
        return new Engine().evaluate("eval-conditions",IMPORTS
            +"(guard (c (else (list (assertion-violation? c) (syntax-violation? c)))) "
            +"(eval '"+expression+" "+environment+"))").value.toString();
    }
    private String classify(String expression) { return classify(expression,"(environment '(rnrs))"); }
    @Test void immutableEnvironmentAssignmentIsASyntaxViolationEvenInUncalledCode() {
        for(String expression:new String[]{"(set! + 2)","(lambda () (set! + 2))",
                "(lambda () (lambda () (set! + 2)))","(if #f (set! + 2) 42)","(begin 42 (set! + 2))"})
            assertEquals("(#f #t)",classify(expression),expression);
    }
    @Test void importTransformationsPreserveAssignmentSyntaxChecks() {
        assertEquals("(#f #t)",classify("(set! sum 2)","(environment '(rename (rnrs) (+ sum)))"));
        assertEquals("(#f #t)",classify("(r:set! r:+ 2)","(environment '(prefix (rnrs) r:))"));
        assertEquals("(#f #t)",classify("(set! + 2)","(environment '(only (rnrs) set! +))"));
    }
    @Test void macroExpansionAndIdentifierSettersCannotChangeTheConditionType() {
        for(String expression:new String[]{
                "(let-syntax ((m (syntax-rules () ((_ x) (set! x 2))))) (m +))",
                "(let-syntax ((m (lambda (stx) (syntax-case stx () ((_ x) #'(set! x 2)))))) (m +))",
                "(let-syntax ((x (identifier-syntax (id +) ((set! id value) (set! + value))))) (set! x 2))"})
            assertEquals("(#f #t)",classify(expression),expression);
    }
    @Test void exportedVariablesAndMacrosAreCheckedInTheEvalContext() {
        String library="(library (eval check) (export n assign) (import (rnrs)) (define n 1) "
            +"(define-syntax assign (syntax-rules () ((_ target) (set! target 42))))) ";
        assertEquals("((#f #t) (#f #t) (#f #t))",new Engine().evaluate("eval-library",library+IMPORTS
            +"(define env (environment '(rnrs) '(eval check))) "
            +"(define (check form) (guard (c (else (list (assertion-violation? c) (syntax-violation? c)))) (eval form env))) "
            +"(list (check '(set! n 2)) (check '(assign n)) (check '(assign +)))").value.toString());
    }
    @Test void localAssignmentsAndMutationThroughImportedObjectsRemainLegal() {
        assertEquals("42",classify("(let ((+ 1)) ((lambda () (set! + 42))) +)"));
        assertEquals("42",classify("((lambda () (define x 1) (set! x 42) x))"));
        assertEquals("(set! + 2)",classify("'(set! + 2)"));
        assertEquals("42",classify("(let ((x 1)) (let-syntax ((m (syntax-rules () ((_ t) (set! t 42))))) (m x)) x)"));
        String library="(library (eval mutable) (export cell bump!) (import (rnrs)) "
            +"(define cell (vector 1)) (define n 1) (define (bump!) (set! n (+ n 1)) n)) ";
        assertEquals("(42 2)",new Engine().evaluate("eval-library",library+IMPORTS
            +"(eval '(begin (vector-set! cell 0 42) (list (vector-ref cell 0) (bump!))) "
            +"(environment '(rnrs) '(eval mutable)))").value.toString());
    }
    @Test void syntaxErrorsKeepSyntaxConditionsAndOriginalForms() {
        for(String expression:new String[]{"(define x 1)","(begin (define x 1) x)","(set! missing 1)","(set! +)","(if #t)"})
            assertEquals("(#f #t)",classify(expression),expression);
        assertEquals("(if #t)",new Engine().evaluate("form",IMPORTS
            +"(guard (c ((syntax-violation? c) (syntax-violation-form c))) "
            +"(eval '(if #t) (environment '(rnrs))))").value.toString());
    }
    @Test void transformerCompilationHasItsOwnSyntaxContext() {
        assertEquals("(#f #t)",classify("(let-syntax ((m (begin (set! + 2) (syntax-rules () ((_) 42))))) (m))"));
        Source.Error failure=assertThrows(Source.Error.class,()->new Engine().evaluate("program","(import (rnrs)) (set! + 2)"));
        assertEquals("compile",failure.code);
    }
    @Test void evalPreservesExplicitTransformerConditionsAndTheOffendingIdentifier() {
        String program = IMPORTS
            + "(define env (environment '(for (rnrs) run expand))) "
            + "(define (inspect expr) (guard (c ((syntax-violation? c) "
            + "(list (condition-who c) (condition-message c) (syntax->datum (syntax-violation-form c)) "
            + "(identifier? (syntax-violation-subform c)) (syntax->datum (syntax-violation-subform c))))) "
            + "(eval expr env))) "
            + "(define expr '(let-syntax ((m (lambda (s) (syntax-case s () "
            + "[(_ item) (syntax-violation 'custom \"bad item\" s #'item)])))) (m bad))) "
            + "(list (inspect expr) (eval '(+ 40 2) env))";
        try (Engine engine = new Engine()) {
            assertEquals("((custom \"bad item\" (m bad) #t bad) 42)",
                engine.evaluate("eval-transformer.ss", program).value.toString());
        }
    }
    @Test void nestedEvalAndReportEnvironmentsRemainReusableAfterSyntaxErrors() {
        assertEquals("(#f #t)",classify("(eval '(set! + 2) (environment '(rnrs)))","(environment '(rnrs) '(rnrs eval))"));
        assertEquals("(#f #t)",new Engine().evaluate("report","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            +"(guard (c (else (list (assertion-violation? c) (syntax-violation? c)))) "
            +"(eval '(set! car #f) (scheme-report-environment 5)))").value.toString());
        assertEquals("(#t 42)",new Engine().evaluate("reuse",IMPORTS
            +"(define env (environment '(rnrs))) (define rejected (guard (c ((syntax-violation? c) #t)) (eval '(set! + 2) env))) "
            +"(list rejected (eval '(+ 40 2) env))").value.toString());
    }
}
