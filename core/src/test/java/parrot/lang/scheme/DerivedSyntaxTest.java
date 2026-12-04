package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DerivedSyntaxTest {
    @Test void definitionsWithoutInitializersCreateAnAssignableLocation() {
        assertEquals("3",new Engine().evaluate("define.ss","(import (rnrs)) (define x) (set! x 3) x").value.toString());
        assertEquals("4",new Engine().evaluate("define.ss","((lambda () (define x) (set! x 4) x))").value.toString());
        assertTrue(Engine.isUnspecified(new Engine().evaluate("define.ss","(define x) x").value));
    }
    private String eval(String source) { return new Engine().evaluate("derived.ss", source).value.toString(); }
    private void error(String code, String source) {
        assertEquals(code, assertThrows(Source.Error.class, () -> eval(source)).code);
    }
    @Test void logicalFormsShortCircuitPreserveValuesAndTailCalls() {
        assertEquals("(#t #f 3 () 9)", eval("(list (and) (or) (and 1 3) (or #f '()) (or 9 unbound))"));
        assertEquals("#f", eval("(and #f unbound)"));
        assertEquals("(1 2)", Value.list(new Engine().evaluate("multi", "(and #t (values 1 2))").values, false).toString());
        Engine.Result result = new Engine().evaluate("tail", "(let loop ((n 10000)) (or (= n 0) (loop (- n 1))))");
        assertSame(Value.TRUE, result.value); assertEquals(2, result.maxFrames);
        error("values", "(or (values) #t)");
    }
    @Test void condEvaluatesTestOnceAndSupportsReceiverAndMultipleValues() {
        assertEquals("(4 1)", eval("(define n 0) (list (cond ((begin (set! n (+ n 1)) 4)) (else 0)) n)"));
        assertEquals("2", eval("(cond ((memv 2 '(1 2 3)) => length) (else 0))"));
        assertEquals("2", eval("(cond (#f unbound) (else 2))"));
        assertEquals(2, new Engine().evaluate("multi", "(cond (#t (values 1 2)))").values.size());
        error("compile", "(cond (else 1) (#t 2))");
        error("compile", "(cond (#t => car 1))");
    }
    @Test void namedLetDoesNotExposeLoopNameToInitializers() {
        assertEquals("10", eval("(let ((loop 10)) (let loop ((x loop)) x))"));
        assertEquals("50005000", eval("(let sum ((n 10000) (a 0)) (if (= n 0) a (sum (- n 1) (+ a n))))"));
        error("compile", "(let loop ((x 1) (x 2)) x)");
    }
    @Test void recursiveInitializationDistinguishesParallelAndSequential() {
        assertEquals("3", eval("(letrec* ((x 1) (y (+ x 2))) y)"));
        error("uninitialized", "(letrec ((x 1) (y x)) y)");
        error("uninitialized", "(letrec ((x (begin (set! x 1) 2))) x)");
        assertEquals("#t", eval("(letrec ((a (lambda (n) (if (= n 0) #t (b (- n 1))))) "
            + "(b (lambda (n) (if (= n 0) #f (a (- n 1)))))) (a 10000))"));
    }
    @Test void multipleValueBindingsRespectScopeAndRestArity() {
        assertEquals("(1 9)", eval("(let ((a 9)) (let-values (((a) 1) ((b) a)) (list a b)))"));
        assertEquals("(1 1)", eval("(let ((a 9)) (let*-values (((a) 1) ((b) a)) (list a b)))"));
        assertEquals("(1 (2 3))", eval("(let-values (((a . rest) (values 1 2 3))) (list a rest))"));
        assertEquals("(1 2)", eval("(let-values ((all (values 1 2))) all)"));
        assertEquals("4", eval("(let-values ((() (values))) 4)"));
        assertEquals("2", eval("(let*-values (((x) 1) ((x) 2)) x)"));
        error("arity", "(let-values (((a b) (values 1))) a)");
        error("compile", "(let-values (((a) 1) ((a) 2)) a)");
    }
    @Test void caseUsesEqvAndEvaluatesKeyOnce() {
        assertEquals("(ok 1)", eval("(define n 0) (list (case (begin (set! n (+ n 1)) 'b) ((a) 'bad) ((b c) 'ok) (else 'bad)) n)"));
        assertEquals("#<unspecified>", eval("(case 3 ((4) 9))"));
        assertEquals("1", eval("(let ((memv #f)) (case 2 ((2) 1) (else 0)))"));
    }
    @Test void whenUnlessAndDoPreserveSimultaneousUpdates() {
        assertEquals("(2 1)", eval("(let ((x 0)) (when #t (set! x 2)) (list x (unless #f 1)))"));
        assertEquals("(5 3)", eval("(do ((a 0 b) (b 1 (+ a b)) (n 0 (+ n 1))) ((= n 4) (list b a)))"));
        assertEquals("50005000", eval("(do ((n 10000 (- n 1)) (a 0 (+ a n))) ((= n 0) a))"));
    }
    @Test void quasiquoteHandlesNestedMarkersDottedTailsSplicesAndVectors() {
        assertEquals("(a 3 4 5 . 6)", eval("`(a ,(+ 1 2) ,@(list 4 5) . ,6)"));
        assertEquals("#(1 2 3)", eval("`#(1 ,@(list 2 3))"));
        assertEquals("(a (quasiquote (b (unquote (+ 1 2)))))", eval("`(a `(b ,(+ 1 2)))"));
        assertEquals("(1 2)", eval("(let ((cons #f) (append #f) (list #f)) `(1 ,2))"));
        error("compile", "`,@(list 1 2)");
        error("compile", ",(list 1)");
    }
    @Test void lexicalKeywordsCanBeUsedAsProcedureNames() {
        assertEquals("3", eval("(let ((if +)) (if 1 2))"));
        assertEquals("3", eval("(let ((lambda +)) (let ((x 1)) (lambda x 2)))"));
        assertEquals("3", eval("(let ((let +)) (let 1 2))"));
        error("compile", "(let ((a 1) . bad) a)");
        assertEquals("3", eval("((lambda (begin) (begin 1 2)) +)"));
        error("compile", "(+ 1 (define x 2))");
        error("compile", "(if #t (define x 2) 0)");
    }
    @Test void caseLambdaSelectsTheFirstMatchingClauseAndCapturesLexicalCells() {
        assertEquals("(zero 4 (1 2 3))", eval("(define f (case-lambda (() 'zero) ((x) x) (all all))) "
            + "(list (f) (f 4) (f 1 2 3))"));
        assertEquals("first", eval("((case-lambda (all 'first) ((a) 'second)) 1)"));
        assertEquals("3", eval("(let ((x 1)) (define f (case-lambda (() x) ((v) (set! x v)))) (f 3) (f))"));
        error("arity", "((case-lambda))");
        error("arity", "((case-lambda ((x) x)) 1 2)");
        assertEquals("0", eval("(letrec ((f (case-lambda (() 0) ((n) (if (= n 0) (f) (f (- n 1))))))) (f 10000))"));
    }
    @Test void dottedProperSyntaxHasTheSameMeaningAsListSyntax() {
        assertEquals("3", eval("(+ . (1 2))"));
        assertEquals("3", eval("((lambda (x . (y)) (+ x y)) 1 2)"));
        assertEquals("(a . 3)", eval("(let ((x 3)) `(a . ,x))"));
        error("compile", "(lambda () (define x 1))");
    }
    @Test void auxiliaryCondKeywordsRespectLexicalBindings() {
        assertEquals("4", eval("(let ((else #f)) (cond (else 1) (#t 4)))"));
        assertEquals("7", eval("(let ((=> 3)) (cond (#t => 7)))"));
    }
}
