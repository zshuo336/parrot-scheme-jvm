package parrot.lang.scheme;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ListPrefixTraversalTest {
    private static final String IMPORTS="(import (rnrs) (rnrs mutable-pairs) (rnrs eval)) ";
    private String eval(String expression) { return new Engine().evaluate("list-prefix",IMPORTS+expression).value.toString(); }
    @Test void officialForAllExampleAndExistsDoNotInspectUnusedDottedSuffixes() {
        assertEquals("#f",eval("(for-all even? '(3 1 4 1 5 9 . 2))"));
        assertEquals("2",eval("(exists (lambda (n) (and (even? n) n)) '(1 2 . bad))"));
        assertEquals("#f",eval("(for-all (lambda (x y) #f) '(1) '(2 3 . bad))"));
        assertEquals("42",eval("(exists (lambda (x y) 42) '(1 2 . bad) '(3))"));
    }
    @Test void searchingStopsAtTheFoundElementAndRetainsOriginalIdentity() {
        assertEquals("4",eval("(find even? '(1 4 . bad))"));
        assertEquals("(4 . bad)",eval("(memp even? '(1 4 . bad))"));
        assertEquals("(2 . b)",eval("(assp even? '((1 . a) (2 . b) . bad))"));
        assertEquals("#t",eval("(let ((xs (cons 1 (cons 4 'bad)))) (eq? (memp even? xs) (cdr xs)))"));
        assertEquals("#t",eval("(let* ((entry (cons 2 42)) (xs (cons entry 'bad))) (eq? entry (assp even? xs)))"));
    }
    @Test void circularUnvisitedSuffixesDoNotPreventSuccessfulSearches() {
        assertEquals("(2 #t (2 . 42) #f #t)",eval("(define xs (list 2)) (set-cdr! xs xs) "
            +"(define ys (list (cons 2 42))) (set-cdr! ys ys) "
            +"(list (find even? xs) (eq? xs (memp even? xs)) (assp even? ys) "
            +"(for-all odd? xs) (exists even? xs))"));
    }
    @Test void reachedMalformedTailsAndEntriesRaiseAssertions() {
        for(String expression:new String[]{"(find even? '(1 3 . bad))","(memp even? '(1 3 . bad))",
                "(assp even? '((1 . a) (3 . b) . bad))","(assp even? '(bad))",
                "(for-all even? '(2 4 . bad))","(exists even? '(1 3 . bad))",
                "(for-all (lambda (x y) #t) '(1) '(2 3))","(exists (lambda (x y) #f) '(1 2) '(3))"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+expression+" #f)"),expression);
    }
    @Test void emptyListsAndArgumentChecksRemainConsistent() {
        assertEquals("(#t #f #f #f #f)",eval("(list (for-all values '() '()) (exists values '() '()) "
            +"(find values '()) (memp values '()) (assp values '()))"));
        for(String expression:new String[]{"(for-all values)","(exists values)","(for-all #f '())", "(exists #f '())",
                "(find #f '())","(memp #f '())","(assp #f '())"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+expression+" #f)"),expression);
    }
    @Test void finalPredicateCallsRemainProperTailCallsAndPropagateValues() {
        Engine.Result result=new Engine().evaluate("tail-prefix",IMPORTS
            +"(let loop ((n 10000)) (if (= n 0) 42 "
            +"(for-all (lambda (x y) (exists (lambda (z) (loop (- n 1))) (list (+ x y)))) '(1) '(2))))");
        assertEquals("42",result.value.toString()); assertTrue(result.maxFrames<20,"predicate traversal retained caller frames");
        assertEquals(2,new Engine().evaluate("multiple",IMPORTS+"(for-all (lambda (x) (values 1 2)) '(1))").values.size());
        assertEquals(0,new Engine().evaluate("zero",IMPORTS+"(exists (lambda (x) (values)) '(1))").values.size());
    }
    @Test void handlersAndContinuationEscapesAreInTheOriginalDynamicEnvironment() {
        assertEquals("42",eval("(guard (c ((eq? c 'sentinel) 42)) (find (lambda (x) (raise 'sentinel)) '(1 . bad)))"));
        assertEquals("42",eval("(call/cc (lambda (escape) (assp (lambda (x) (escape 42)) '((1 . 2) . bad))))"));
        assertEquals("4",eval("(eval '(choose even? '(1 4 . bad)) (environment '(rename (rnrs) (find choose))))"));
    }
    @Test void unsuccessfulCircularSearchesStillObeyTheInstructionBudget() {
        Source.Error failure=assertThrows(Source.Error.class,()->new Engine().evaluate("cyclic-search",IMPORTS
            +"(define xs (list 1)) (set-cdr! xs xs) (find even? xs)",10000,new AtomicBoolean()));
        assertEquals("resource",failure.code);
        assertEquals("42",eval("(+ 40 2)"));
    }
}
