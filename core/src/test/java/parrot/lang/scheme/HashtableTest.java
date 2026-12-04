package parrot.lang.scheme;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HashtableTest {
    private static final String IMPORT = "(import (rnrs) (rnrs mutable-pairs)) ";
    private String eval(String source) { return new Engine().evaluate("hashtable.ss",IMPORT+source).value.toString(); }

    @Test void identityTablesPreserveKeysAndDistinguishFreshObjects() {
        assertEquals("(#t 2 first second missing #t #f)",eval("(define h (make-eq-hashtable 8)) "
            + "(define a (list 1)) (define b (list 1)) (hashtable-set! h a 'first) (hashtable-set! h b 'second) "
            + "(list (hashtable? h) (hashtable-size h) (hashtable-ref h a #f) (hashtable-ref h b #f) "
            + "(hashtable-ref h (list 1) 'missing) (eq? eq? (hashtable-equivalence-function h)) (hashtable-hash-function h))"));
        assertEquals("(symbol character)",eval("(define h (make-eq-hashtable)) "
            + "(hashtable-set! h (string->symbol \"a\") 'symbol) (hashtable-set! h (integer->char 65) 'character) "
            + "(list (hashtable-ref h 'a #f) (hashtable-ref h #\\A #f))"));
    }
    @Test void eqvTablesHandleNumbersAndInexactSignedZero() {
        assertEquals("(exact inexact positive negative #t #f)",eval("(define h (make-eqv-hashtable)) "
            + "(hashtable-set! h (+ 1 1) 'exact) (hashtable-set! h 2.0 'inexact) "
            + "(hashtable-set! h 0.0 'positive) (hashtable-set! h -0.0 'negative) "
            + "(list (hashtable-ref h 2 #f) (hashtable-ref h 2.0 #f) "
            + "(hashtable-ref h 0.0 #f) (hashtable-ref h -0.0 #f) "
            + "(eq? eqv? (hashtable-equivalence-function h)) (hashtable-hash-function h))"));
    }
    @Test void customCallbacksHandleCollisionsReplacementAndDeletion() {
        assertEquals("(3 20 #t #f 2 missing #t)",eval("(define hash (lambda (key) 0)) "
            + "(define h (make-hashtable hash string=? 1)) "
            + "(define n (begin (hashtable-set! h \"a\" 1) (hashtable-set! h \"b\" 2) (hashtable-set! h \"c\" 3) "
            + "(hashtable-set! h (string #\\b) 20) (hashtable-size h))) (define b (hashtable-ref h \"b\" #f)) "
            + "(define yes (hashtable-contains? h \"c\")) (define no (hashtable-contains? h \"d\")) "
            + "(hashtable-delete! h \"a\") (hashtable-delete! h \"d\") "
            + "(list n b yes no (hashtable-size h) (hashtable-ref h \"a\" 'missing) "
            + "(eq? hash (hashtable-hash-function h)))"));
    }
    @Test void updateRunsOnceAndMissingDefaultIsAValue() {
        assertEquals("(2 11 5 #t)",eval("(define h (make-eqv-hashtable)) (define calls 0) "
            + "(define default (lambda () (raise 'must-not-call))) "
            + "(hashtable-set! h 0 default) "
            + "(hashtable-update! h 1 (lambda (n) (set! calls (+ calls 1)) (+ n 1)) 10) "
            + "(hashtable-update! h 1 (lambda (n) (set! calls (+ calls 1)) (- n 6)) 10) "
            + "(list calls 11 (hashtable-ref h 1 #f) (eq? default (hashtable-ref h 0 #f)))"));
    }
    @Test void copyIsShallowIndependentAndImmutableByDefault() {
        assertEquals("(#f #t #t #t #t #t 2 9 0)",eval("(define h (make-eq-hashtable)) "
            + "(define v (vector 1)) "
            + "(define copy (begin (hashtable-set! h 'a v) (hashtable-copy h))) (define writable (hashtable-copy copy #t)) "
            + "(define (rejected thunk) (guard (c ((assertion-violation? c) #t)) (thunk) #f)) "
            + "(define failures (list (rejected (lambda () (hashtable-set! copy 'a 2))) "
            + "(rejected (lambda () (hashtable-delete! copy 'absent))) "
            + "(rejected (lambda () (hashtable-clear! copy))) "
            + "(rejected (lambda () (hashtable-update! copy 'a (lambda (x) 2) 0))))) "
            + "(vector-set! v 0 9) (hashtable-set! writable 'a 2) (hashtable-clear! h 10) "
            + "(append (list (hashtable-mutable? copy) (hashtable-mutable? writable)) failures "
            + "(list (hashtable-ref writable 'a #f) (vector-ref (hashtable-ref copy 'a #f) 0) (hashtable-size h)))"));
    }
    @Test void entriesAndKeysAreSnapshotsWithCorrespondingPositions() {
        assertEquals("(#t #t 3 3)",eval("(define h (make-eqv-hashtable)) "
            + "(define keys (begin (for-each (lambda (n) (hashtable-set! h n (* n 10))) '(1 2 3)) (hashtable-keys h))) "
            + "(let-values (((ks vs) (hashtable-entries h))) "
            + "(let ((correct (for-all (lambda (k v) (= (* k 10) v)) (vector->list ks) (vector->list vs)))) "
            + "(hashtable-clear! h) "
            + "(list correct (equal? (list-sort < (vector->list keys)) '(1 2 3)) (vector-length ks) (vector-length vs))))"));
    }
    @Test void structuralHashIgnoresSharingAndTerminatesForBisimilarCycles() {
        assertEquals("(#t #t cycle shared)",eval("(define a (cons 'x '())) "
            + "(define b (list 'x 'x)) "
            + "(define h (make-hashtable equal-hash equal?)) "
            + "(define part (list 1 2)) (define shared (list part part)) "
            + "(define fresh (list (list 1 2) (list 1 2))) "
            + "(set-cdr! a a) (set-cdr! (cdr b) b) (hashtable-set! h a 'cycle) (hashtable-set! h shared 'shared) "
            + "(list (= (equal-hash a) (equal-hash b)) (= (equal-hash shared) (equal-hash fresh)) "
            + "(hashtable-ref h b #f) (hashtable-ref h fresh #f))"));
        assertEquals("#t",eval("(= (equal-hash (vector #vu8(1 2) \"x\" 1/2)) "
            + "(equal-hash (vector #vu8(1 2) (string #\\x) (/ 1 2))))"));
    }
    @Test void invalidHashResultsAndCallbackArityBecomeSchemeConditions() {
        for (String result : new String[]{"-1","1.0","'symbol","(values)","(values 1 2)"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "
                + "(hashtable-ref (make-hashtable (lambda (x) "+result+") eq?) 'x #f))"),result);
        assertEquals("#t",eval("(define h (make-hashtable (lambda (x) 0) (lambda () #t))) "
            + "(hashtable-set! h 'a 1) (guard (c ((assertion-violation? c) #t)) (hashtable-ref h 'b #f))"));
    }
    @Test void exceptionsAndEscapingCallbacksDoNotPartiallyCommitTheOperation() {
        assertEquals("(caught 1 1 8 1)",eval("(define fail? #f) "
            + "(define h (make-hashtable (lambda (x) (if fail? (raise 'failure) 0)) eq?)) "
            + "(define caught (begin (hashtable-set! h 'a 1) (set! fail? #t) "
            + "(guard (c (else 'caught)) (hashtable-set! h 'b 2)))) "
            + "(define escape (begin (set! fail? #f) (call/cc (lambda (leave) (hashtable-update! h 'a (lambda (x) (leave 8)) 0))))) "
            + "(list caught (hashtable-ref h 'a #f) (hashtable-size h) escape (hashtable-ref h 'a #f))"));
    }
    @Test void modifyingTheTableInAnyCallbackIsDetected() {
        assertEquals("(#t #t #t 1)",eval("(define mutate #f) "
            + "(define h (make-hashtable (lambda (x) (when mutate (hashtable-clear! h)) 0) "
            + "(lambda (a b) (when mutate (hashtable-clear! h)) (eq? a b)))) "
            + "(define hash-failure (begin (hashtable-set! h 'a 1) (set! mutate #t) "
            + "(guard (c ((assertion-violation? c) #t)) (hashtable-ref h 'a #f)))) "
            + "(define eqh (make-hashtable (lambda (x) 0) (lambda (a b) (hashtable-clear! eqh) #t))) "
            + "(define eq-failure (begin (hashtable-set! eqh 'a 1) "
            + "(guard (c ((assertion-violation? c) #t)) (hashtable-ref eqh 'a #f)))) "
            + "(define update-failure (begin (set! mutate #f) (hashtable-set! h 'a 1) "
            + "(guard (c ((assertion-violation? c) #t)) "
            + "(hashtable-update! h 'a (lambda (x) (hashtable-clear! h) 7) 0)))) "
            + "(list hash-failure eq-failure update-failure (+ 1 (hashtable-size h)))"));
    }
    @Test void continuationReentryCannotUseStaleEntryAfterAWrite() {
        assertEquals("(#t 7)",eval("(define h (make-eq-hashtable)) (define saved #f) (define phase 0) "
            + "(let ((answer (guard (c ((assertion-violation? c) #t)) "
            + "(hashtable-update! h 'a (lambda (x) (call/cc (lambda (k) (set! saved k) 7))) 0) #f))) "
            + "(if (= phase 0) (begin (set! phase 1) (saved 99)) (list answer (hashtable-ref h 'a #f))))"));
        assertEquals("(#t 0)",eval("(define saved #f) (define phase 0) "
            + "(define h (make-hashtable (lambda (key) (call/cc (lambda (k) (set! saved k) 0))) eq?)) "
            + "(let ((answer (guard (c ((assertion-violation? c) #t)) (hashtable-set! h 'a 1) #f))) "
            + "(if (= phase 0) (begin (set! phase 1) (hashtable-clear! h) (saved 0)) (list answer (hashtable-size h))))"));
    }
    @Test void callbackLoopUsesTheInstructionBudgetAndPrivateHelpersAreNotExported() {
        Source.Error failure = assertThrows(Source.Error.class,() -> new Engine().evaluate("budget.ss",IMPORT
            + "(hashtable-ref (make-hashtable (lambda (key) (let loop () (loop))) eq?) 'x #f)",50000,new AtomicBoolean()));
        assertEquals("resource",failure.code);
        assertEquals("compile",assertThrows(Source.Error.class,() -> new Engine().evaluate("private.ss",IMPORT+"(%table-info 1)")).code);
    }
}
