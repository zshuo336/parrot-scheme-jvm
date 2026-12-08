package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoreSyntaxControlContractTest {
    private static final String IMPORTS = "(import (for (rnrs) run expand) (rnrs eval)) ";
    private Engine.Result run(String body) {
        try (Engine engine = new Engine()) { return engine.evaluate("core-control.ss", IMPORTS + body); }
    }
    private String eval(String body) { return run(body).value.toString(); }
    private void yes(String body) { assertEquals("#t", eval(body), body); }
    private void rejected(String body) {
        yes("(guard (c ((assertion-violation? c) #t) (else #f)) " + body + " #f)");
    }
    private void syntaxError(String body) {
        yes("(guard (c ((syntax-violation? c) #t) (else #f)) (eval '" + body + " (environment '(rnrs))) #f)");
    }
    private static final List<String> TAIL_CONTEXTS = List.of(
        "%s", "(if #t %s 0)", "(if #f 0 %s)", "(if #t %s)", "(begin (values 1 2) %s)",
        "((lambda () (values) %s))", "(let ((x 1)) %s)", "(let* ((x 1) (x 2)) %s)",
        "(letrec ((x (lambda () 1))) %s)", "(letrec* ((x 1) (y x)) %s)",
        "(let-values (((x y) (values 1 2))) %s)", "(let*-values (((x) 1) ((x) x)) %s)",
        "(let named () %s)", "(cond (#f 0) (#t %s))", "(cond (#f 0) (else %s))",
        "(cond (42 => (lambda (x) %s)))", "(case 'x ((y) 0) ((x) %s))", "(case 'x (else %s))",
        "(and #t %s)", "(or #f %s)", "(when #t %s)", "(unless #f %s)",
        "(do ((x 1)) (#t %s))", "((case-lambda (() %s)))",
        "(apply (lambda () %s) '())", "(call-with-values (lambda () (values)) (lambda () %s))",
        "(call/cc (lambda (k) %s))", "(call-with-current-continuation (lambda (k) %s))",
        "(let-syntax ((m (syntax-rules () ((_ x) x)))) (m %s))",
        "(letrec-syntax ((m (syntax-rules () ((_ x) x)))) (m %s))",
        "(syntax-case #'x () (_ %s))", "(with-syntax ((x #'1)) %s)",
        "(guard (c (else %s)) (raise #f))");

    @Test void allStandardTailContextsPropagateZeroOneAndManyValues() {
        for (String context : TAIL_CONTEXTS) for (String values : List.of("(values)", "(values 7)", "(values 7 8 9)")) {
            String expected = values.equals("(values)") ? "()" : values.equals("(values 7)") ? "(7)" : "(7 8 9)";
            assertEquals(expected, eval("(call-with-values (lambda () " + String.format(context, values) + ") list)"), context);
        }
    }
    @Test void everyRequiredTailCallContextUsesABoundedNumberOfFrames() {
        for (String context : TAIL_CONTEXTS) {
            Engine.Result result = run("(define (loop n) (if (= n 0) 42 "
                + String.format(context, "(loop (- n 1))") + ")) (loop 3000)");
            assertEquals("42", result.value.toString(), context);
            assertTrue(result.maxFrames < 12, context + " frames=" + result.maxFrames);
        }
    }
    @Test void nonfinalSequenceExpressionsDiscardAnyNumberOfValues() {
        for (String context : List.of("((lambda () %s 42))", "(let () %s 42)", "(let* () %s 42)",
                "(letrec () %s 42)", "(letrec* () %s 42)", "(let-values () %s 42)", "(let*-values () %s 42)",
                "(begin %s 42)", "(cond (#t %s 42))", "(case 'x ((x) %s 42))", "(when #t %s 42)",
                "(unless #f %s 42)", "(do () (#t %s 42))", "((case-lambda (() %s 42)))"))
            for (String expression : List.of("(values)", "(values 1 2 3)"))
                assertEquals("42", eval(String.format(context, expression)), context);
    }
    @Test void dynamicWindDoesNotInspectThunkOrAfterWhenBeforeEscapes() {
        for (String thunk : List.of("#f", "(lambda (x) x)", "values"))
            for (String after : List.of("#f", "(lambda (x) x)", "values"))
                assertEquals("42", eval("(call/cc (lambda (escape) (dynamic-wind (lambda () (escape 42)) "
                    + thunk + " " + after + ")))"));
    }
    @Test void dynamicWindChecksDelayedCallsAndDoesNotEnterANonexistentThunk() {
        assertEquals("(before)", eval("(define events '()) (guard (c ((assertion-violation? c) (reverse events))) "
            + "(dynamic-wind (lambda () (set! events (cons 'before events))) #f "
            + "(lambda () (set! events (cons 'after events)))))"));
        assertEquals("(before body)", eval("(define events '()) (guard (c ((assertion-violation? c) (reverse events))) "
            + "(dynamic-wind (lambda () (set! events (cons 'before events))) "
            + "(lambda () (set! events (cons 'body events))) #f))"));
        for (String hook : List.of("(lambda () (values))", "(lambda () (values 1 2 3))"))
            assertEquals("()", eval("(call-with-values (lambda () (dynamic-wind " + hook + " values " + hook + ")) list)"));
    }
    @Test void siblingContinuationTransfersLeaveTheCommonWindExtentInPlace() {
        assertEquals("(outer-in a-in a-body a-out b-in b-body b-out a-in a-body a-out b-in b-body b-out outer-out)",
            eval("(let ((events '()) (saved #f) (phase 0)) (define (note x) (set! events (cons x events))) "
            + "(dynamic-wind (lambda () (note 'outer-in)) (lambda () "
            + "(dynamic-wind (lambda () (note 'a-in)) (lambda () (call/cc (lambda (k) (set! saved k))) (note 'a-body)) "
            + "(lambda () (note 'a-out))) (dynamic-wind (lambda () (note 'b-in)) "
            + "(lambda () (note 'b-body) (when (= phase 0) (set! phase 1) (saved 42))) (lambda () (note 'b-out)))) "
            + "(lambda () (note 'outer-out))) (reverse events))"));
    }
    @Test void beforeCanAbandonAReentryWithoutActivatingThatWind() {
        assertEquals("(before body after before)", eval("(let ((events '()) (saved #f) (phase 0)) "
            + "(define (note x) (set! events (cons x events))) (call/cc (lambda (escape) "
            + "(dynamic-wind (lambda () (note 'before) (when (= phase 1) (escape 'blocked))) "
            + "(lambda () (call/cc (lambda (k) (set! saved k))) (note 'body)) (lambda () (note 'after))) "
            + "(set! phase 1) (saved 42))) (reverse events))"));
        assertEquals("7", eval("(let ((n 0)) (call/cc (lambda (k) (dynamic-wind values (lambda () "
            + "(dynamic-wind values (lambda () (set! n (+ n 1)) (k)) (lambda () (set! n (+ n 2)) (k)))) "
            + "(lambda () (set! n (+ n 4)))))) n)"));
    }
    @Test void controlProceduresCheckPublicArityAndActualCallbackRestrictions() {
        yes("(eq? call/cc call-with-current-continuation)");
        for (String row : List.of("call/cc:1", "call-with-current-continuation:1", "call-with-values:2", "dynamic-wind:3")) {
            String[] p = row.split(":"); int n = Integer.parseInt(p[1]);
            rejected("(" + p[0] + " #f".repeat(n - 1) + ")"); rejected("(" + p[0] + " #f".repeat(n + 1) + ")");
        }
        for (String form : List.of("(apply)", "(apply values)", "(apply #f '())", "(apply values '(1 . 2))",
                "(call/cc #f)", "(call/cc (lambda () 1))", "(call-with-values #f list)", "(call-with-values values #f)",
                "(call-with-values (lambda (x) x) list)", "(call-with-values (lambda () (values 1 2)) (lambda (x) x))",
                "(dynamic-wind #f values values)", "(dynamic-wind values #f values)", "(dynamic-wind values values #f)")) rejected(form);
        assertEquals("42", eval("(call/cc (lambda (escape) (call-with-values (lambda () (escape 42)) (lambda (x y) 0))))"));
    }
    @Test void derivedConditionalsRequireAClauseEvenInUncalledCode() {
        for (String form : List.of("(cond)", "(case)", "(case 1)", "(lambda () (cond))",
                "(lambda () (case 1))", "(if #t 42 (cond))", "(if #t 42 (case 1))")) {
            syntaxError(form);
        }
        yes("(and (cond (#t)) (= 42 (case 1 (else 42))) "
            + "(begin (case 1 (() 7)) (cond (#f)) #t))");
        assertEquals("42", eval("(guard (outer (else outer)) (guard (inner) (raise 42)))"));
    }
    @Test void missingBodiesAndMalformedCoreFormsAreSyntaxConditions() {
        for (String form : List.of("(when #t)", "(unless #f)", "(when)", "(unless)", "(lambda ())",
                "(lambda (x x) x)", "(lambda (x . x) x)", "(if #t)", "(if #t 1 2 3)", "(quote)", "(quote a b)",
                "(set! 1 2)", "(set! x)", "(let ((x 1) (x 2)) x)", "(let ((x 1)))", "(letrec ((x 1)))",
                "(let-values (((x x) (values 1 2))) x)", "(let-values (((x) 1) ((x) 2)) x)",
                "(cond (else 1) (#t 2))", "(cond (#t => values 1))", "(case 1 (else 1) ((1) 2))",
                "(do ((x 1) (x 2)) (#t x))", "(do ((x 1 2 3)) (#t x))", "(case-lambda ((x)))",
                "(assert)", "(assert #t #t)")) syntaxError(form);
    }
    @Test void assertionsEvaluateOnceAndRetainTheFailedExpressionAsAnIrritant() {
        yes("(let ((count 0)) (assert (begin (set! count (+ count 1)) '())) (= count 1))");
        assertEquals("(#t ((= 1 2)))", eval("(guard (c ((assertion-violation? c) "
            + "(list (message-condition? c) (condition-irritants c)))) (assert (= 1 2)))"));
    }
    @Test void assertionsReturnTheOriginalTrueValue() {
        for (String value : List.of("42", "0", "#t", "'()", "'ok", "\"value\""))
            assertEquals(eval(value), eval("(assert " + value + ")"), value);
        yes("(let ((object (vector 42))) (eq? object (assert object)))");
        assertEquals("43", eval("(+ 1 (assert 42))"));
        assertEquals("42", eval("((lambda () (assert 42)))"));
    }
    @Test void assertionsReturnTheOnceEvaluatedValueAndDoNotCaptureBindings() {
        assertEquals("(42 1)", eval("(let ((count 0)) (let ((result "
            + "(assert (begin (set! count (+ count 1)) 42)))) (list result count)))"));
        assertEquals("1", eval("(let ((count 0)) (guard (c ((assertion-violation? c) count)) "
            + "(assert (begin (set! count (+ count 1)) #f))))"));
        assertEquals("42", eval("(let ((if #f) (or #f) (temporary #f) (assertion-violation #f)) (assert 42))"));
        yes("(let ((if #f) (or #f) (assertion-violation #f)) "
            + "(guard (c ((assertion-violation? c) (message-condition? c))) (assert #f)))");
        assertEquals("42", eval("(define-syntax checked (syntax-rules () ((_ x) (assert x)))) (checked 42)"));
        assertEquals("42", eval("(eval '(assert 42) (environment '(rnrs)))"));
    }
    @Test void syntaxObjectProceduresCheckAllAritiesAndIdentifierDomains() {
        for (String row : List.of("identifier?:1:1", "bound-identifier=?:2:2", "free-identifier=?:2:2", "syntax->datum:1:1",
                "datum->syntax:2:2", "generate-temporaries:1:1", "make-variable-transformer:1:1", "syntax-violation:3:4")) {
            String[] p = row.split(":"); int min = Integer.parseInt(p[1]), max = Integer.parseInt(p[2]);
            rejected("(" + p[0] + " #f".repeat(min - 1) + ")"); rejected("(" + p[0] + " #f".repeat(max + 1) + ")");
        }
        for (String name : List.of("bound-identifier=?", "free-identifier=?")) {
            rejected("(" + name + " #'x 'x)"); rejected("(" + name + " 'x #'x)");
        }
        for (String form : List.of("(datum->syntax #f 'x)", "(datum->syntax #'(x) 'x)", "(generate-temporaries #f)",
                "(generate-temporaries '(a . b))", "(make-variable-transformer #f)", "(syntax-violation 1 \"x\" #f)",
                "(syntax-violation #f 1 #f)")) rejected(form);
        yes("(for-all (lambda (v) (not (identifier? v))) (list #f 1 'x '#() #'(x) #'42))");
    }
    @Test void generatedTemporariesArePairwiseDistinctAcrossCallsAndKeepRequestedLength() {
        yes("(define ids (append (generate-temporaries '(1 1 1 1 1 1 1 1)) "
            + "(generate-temporaries #'(x x x x x x x x)))) (define (distinct xs) "
            + "(or (null? xs) (and (identifier? (car xs)) "
            + "(for-all (lambda (y) (and (not (bound-identifier=? (car xs) y)) "
            + "(not (free-identifier=? (car xs) y)))) (cdr xs)) (distinct (cdr xs))))) "
            + "(and (= (length ids) 16) (null? (generate-temporaries '())) (distinct ids))");
    }
    @Test void standardAuxiliarySyntaxCannotBeUsedIndependently() {
        for (String keyword : List.of("else", "=>", "unquote", "unquote-splicing", "_", "...", "unsyntax", "unsyntax-splicing"))
            for (String form : List.of(keyword, "(" + keyword + ")")) syntaxError(form);
    }
}
