package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExceptionTest {
    private String eval(String text) { return new Engine().evaluate("exception.ss", text).value.toString(); }
    @Test void continuableHandlerReturnsMultipleValuesAndIsReinstalled() {
        assertEquals("(2 3)", eval("(with-exception-handler (lambda (x) (+ x 1)) "
            + "(lambda () (list (raise-continuable 1) (raise-continuable 2))))"));
        assertEquals(2, new Engine().evaluate("values", "(with-exception-handler (lambda (x) (values 1 2)) (lambda () (raise-continuable 'x)))").values.size());
    }
    @Test void nonContinuableHandlerCannotReturnNormally() {
        assertEquals("#t", eval("(call/cc (lambda (escape) (with-exception-handler "
            + "(lambda (c) (escape (non-continuable-violation? c))) "
            + "(lambda () (with-exception-handler (lambda (x) 1) (lambda () (raise 'x)))))))"));
    }
    @Test void returningFromWithHandlerRestoresTheOuterHandler() {
        assertEquals("outer", eval("(with-exception-handler (lambda (c) 'outer) "
            + "(lambda () (with-exception-handler (lambda (c) 'inner) (lambda () 1)) (raise-continuable 'x)))"));
    }
    @Test void compositeConditionAccessorsFindFirstMatchingComponent() {
        assertEquals("(#t #t \"first\" (3))", eval("(define c (condition (make-error) (make-message-condition \"first\") "
            + "(make-message-condition \"second\") (make-irritants-condition '(3)))) "
            + "(list (error? c) (serious-condition? c) (condition-message c) (condition-irritants c))"));
        assertEquals("#f", eval("(error? 'something)"));
        assertEquals("()", eval("(simple-conditions (condition))"));
    }
    @Test void guardSupportsDispatchReceiversAndUncaughtPropagation() {
        assertEquals("4", eval("(guard (c ((pair? c) => (lambda (p) 4)) (else 2)) (raise '(x)))"));
        assertEquals("0", eval("(guard (outer (else outer)) (guard (inner ((number? inner) 0)) (raise 9)))"));
        assertEquals("9", eval("(guard (outer (else outer)) (guard (inner ((pair? inner) 0)) (raise 9)))"));
        assertEquals("(#t \"bad\" test (1 2))", eval("(guard (c (else (list (error? c) (condition-message c) (condition-who c) (condition-irritants c)))) (error 'test \"bad\" 1 2))"));
    }
    @Test void guardClassifiesTheLastClauseInsideTheConditionBinding() {
        String program = "(import (rnrs) (rename (only (rnrs) else) (else otherwise))) "
            + "(define (attempt v) (guard (outer (otherwise (list 'outer outer))) "
            + "  (guard (else (else 'matched)) (raise v)))) "
            + "(define (resume v) (with-exception-handler (lambda (c) (values 'resumed c)) "
            + "  (lambda () (guard (else (else 'matched)) "
            + "    (call-with-values (lambda () (raise-continuable v)) list))))) "
            + "(list (attempt #f) (attempt 12) (resume #f) (resume 12) "
            + "  (guard (else (else 'wrong) (otherwise 'fallback)) (raise #f)))";
        assertEquals("((outer #f) matched (resumed #f) matched fallback)", eval(program));
    }
    @Test void guardNormalReturnPreservesMultipleValuesAndInternalDefinitions() {
        assertEquals(2, new Engine().evaluate("guard", "(guard (c (else 0)) (define x 1) (values x 2))").values.size());
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (car 1))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (assert #f))"));
    }
    @Test void unhandledGuardResumesOriginalDynamicEnvironmentBeforeReraising() {
        assertEquals("(caught (before after before after))", eval("(define log '()) "
            + "(define (push x) (set! log (cons x log))) "
            + "(define answer (guard (c (else 'caught)) "
            + "(guard (c ((pair? c) 1)) (dynamic-wind (lambda () (push 'before)) "
            + "(lambda () (raise 'x)) (lambda () (push 'after)))))) (list answer (reverse log))"));
    }
    @Test void handlerFailureUsesPreviousHandlerAndWindCleanup() {
        assertEquals("(type-error (after))", eval("(define log '()) "
            + "(define answer (call/cc (lambda (escape) "
            + "(with-exception-handler (lambda (c) (escape 'type-error)) "
            + "(lambda () (dynamic-wind (lambda () #f) "
            + "(lambda () (with-exception-handler (lambda (c) (car 1)) (lambda () (raise 'x)))) "
            + "(lambda () (set! log (cons 'after log))))))))) (list answer log)"));
    }
    @Test void embeddingRetainsTheUnhandledSchemeObject() {
        Source.Error failure = assertThrows(Source.Error.class, () -> eval("(raise '(message 42))"));
        assertEquals("uncaught", failure.code);
        assertEquals("(message 42)", failure.raised.orElseThrow().toString());
    }
    @Test void uninitializedLocationsAndRepeatedInitializerReturnsAreAssertionViolations() {
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (letrec ((x x)) x))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) "
            + "(let ((saved #f)) (letrec ((x (call/cc (lambda (k) (set! saved k) 1)))) (saved 2))))"));
    }
    @Test void simpleConditionsUseTheStandardRecordHierarchy() {
        assertEquals("(#t #t #t #f #t)",eval("(import (rnrs)) "
            + "(define c (make-message-condition \"text\")) "
            + "(list (record? c) (eq? (record-rtd c) (record-type-descriptor &message)) "
            + "((record-predicate (record-type-descriptor &condition)) c) "
            + "(record? (condition c (make-error))) "
            + "(eq? (car (simple-conditions c)) c))"));
        assertEquals("#t",eval("(import (rnrs)) "
            + "(guard (c ((assertion-violation? c) #t)) (condition-predicate (make-record-type-descriptor 'bad #f #f #f #f '#())))"));
    }
    @Test void customConditionsInheritFieldsAndInspectTheFirstMatchingComponent() {
        assertEquals("(#t #t 1 2 8 1)",eval("(import (rnrs)) "
            + "(define-condition-type &base &condition make-base base? (x base-x)) "
            + "(define-condition-type &child &base make-child child? (y child-y)) "
            + "(define c (condition (make-message-condition \"message\") (make-child 1 2) (make-base 8))) "
            + "(list (base? c) (child? c) (base-x c) (child-y c) (base-x (make-base 8)) "
            + "((record-accessor (record-type-descriptor &base) 0) (car (cdr (simple-conditions c)))))"));
        assertEquals("#t",eval("(import (rnrs)) (define-condition-type &custom &error make-custom custom?) "
            + "(guard (c ((custom? c) (error? c))) (raise (make-custom)))"));
    }
    @Test void conditionAccessorsRunArbitraryCallbacksThroughTheVm() {
        assertEquals("(1 2)",eval("(import (rnrs)) "
            + "(define get (condition-accessor (record-type-descriptor &message) (lambda (c) (values 1 2)))) "
            + "(call-with-values (lambda () (get (condition (make-error) (make-message-condition \"x\")))) list)"));
        assertEquals("escaped",eval("(import (rnrs)) (call/cc (lambda (escape) "
            + "((condition-accessor (record-type-descriptor &message) (lambda (c) (escape 'escaped))) (make-message-condition \"x\"))))"));
        assertEquals("#t",eval("(import (rnrs)) "
            + "(guard (c ((assertion-violation? c) #t)) ((condition-accessor (record-type-descriptor &message) values) (make-error)))"));
    }
    @Test void customConditionTypesCanBeExportedAsRecordNames() {
        assertEquals("(#t 42 #t)",eval("(library (errors) (export &broken make-broken broken? broken-code) "
            + "(import (rnrs conditions)) (define-condition-type &broken &error make-broken broken? (code broken-code))) "
            + "(import (rnrs) (errors)) (define c (condition (make-broken 42) (make-message-condition \"bad\"))) "
            + "(list (broken? c) (broken-code c) (eq? (record-type-parent (record-type-descriptor &broken)) (record-type-descriptor &error)))"));
    }
    @Test void ioConditionsRetainInheritedFieldsAndStandardAccessorNames() {
        assertEquals("(#t #t 12 file port 65)",eval("(import (rnrs)) "
            + "(define c (condition (make-i/o-invalid-position-error 12) "
            + "(make-i/o-file-is-read-only-error 'file) (make-i/o-encoding-error 'port 65))) "
            + "(list (i/o-error? c) (i/o-filename-error? c) (i/o-error-position c) "
            + "(i/o-error-filename c) (i/o-error-port c) (i/o-encoding-error-char c))"));
    }
}
