package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StandardListTest {
    private String eval(String source) { return new Engine().evaluate("lists.ss", source).value.toString(); }
    @Test void mapAndForEachUseTheSchemeCallPath() {
        assertEquals("(11 22 33)", eval("(map + '(1 2 3) '(10 20 30))"));
        assertEquals("(3 2 1)", eval("(define log '()) (for-each (lambda (x) (set! log (cons x log)) (values)) '(1 2 3)) log"));
        assertEquals("escaped", eval("(call/cc (lambda (escape) (map (lambda (x) (if (= x 2) (escape 'escaped) x)) '(1 2 3))))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (map + '(1) '(1 2)))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (map #f '()))"));
    }
    @Test void predicateTraversalsShortCircuitAndReturnLastValuesInTailPosition() {
        assertEquals("(#t #f 3 2)", eval("(list (for-all values '()) (exists values '()) "
            + "(for-all values '(1 2 3)) (exists (lambda (x) (and (= x 2) x)) '(1 2 3)))"));
        assertEquals(2, new Engine().evaluate("multi", "(for-all (lambda (x) (values 1 2)) '(1))").values.size());
        assertEquals(0, new Engine().evaluate("multi", "(exists (lambda (x) (values)) '(1))").values.size());
        assertEquals("(2 4)", eval("(filter even? '(1 2 3 4))"));
        assertEquals("((2 4) (1 3))", eval("(call-with-values (lambda () (partition even? '(1 2 3 4))) list)"));
        assertEquals("3", eval("(find odd? '(2 4 3 5))"));
    }
    @Test void foldsRespectAccumulatorOrder() {
        assertEquals("(((0 1 4) 2 5) 3 6)", eval("(fold-left list 0 '(1 2 3) '(4 5 6))"));
        assertEquals("(1 4 (2 5 (3 6 0)))", eval("(fold-right list 0 '(1 2 3) '(4 5 6))"));
        assertEquals("50005000", eval("(fold-left + 0 (do ((n 10000 (- n 1)) (xs '() (cons n xs))) ((= n 0) xs)))"));
    }
    @Test void searchingRetainsOriginalIdentityAndRemovalPreservesOrder() {
        assertEquals("#t", eval("(define xs (list 1 2 3)) (eq? (memp even? xs) (cdr xs))"));
        assertEquals("(b . 2)", eval("(assp (lambda (key) (eq? key 'b)) '((a . 1) (b . 2)))"));
        assertEquals("(1 3 1)", eval("(remove 2 '(1 2 3 2 1))"));
        assertEquals("(1 2 . 3)", eval("(cons* 1 2 3)"));
        assertEquals("3", eval("(cons* 3)"));
    }
    @Test void vectorAndStringTraversalsUseScalarCharacters() {
        assertEquals("#(11 22)", eval("(vector-map + '#(1 2) '#(10 20))"));
        assertEquals("(66 128512 65)", eval("(define xs '()) (string-for-each (lambda (c) (set! xs (cons (char->integer c) xs))) \"A\\x1f600;B\") xs"));
        assertEquals("3", eval("(define n 0) (vector-for-each (lambda (x) (set! n (+ n x))) '#(1 2)) n"));
    }
    @Test void sortingIsStableAndDoesNotMutateTheSource() {
        assertEquals("((1 b) (1 d) (2 a) (2 c))", eval("(list-sort (lambda (a b) (< (car a) (car b))) '((2 a) (1 b) (2 c) (1 d)))"));
        assertEquals("(#(1 2 3) #(3 1 2))", eval("(define xs (vector 3 1 2)) (list (vector-sort < xs) xs)"));
        assertEquals("#(1 2 3)", eval("(define xs (vector 3 1 2)) (vector-sort! < xs) xs"));
        assertEquals("stop", eval("(call/cc (lambda (escape) (list-sort (lambda (a b) (escape 'stop)) '(3 2 1))))"));
    }
    @Test void privateStandardLibraryBindingsCannotBeChangedFromUserCode() {
        assertEquals("(1 2 3)", eval("(define car #f) (define cdr #f) (define reverse #f) (map (lambda (x) x) '(1 2 3))"));
        assertEquals("unbound", assertThrows(Source.Error.class, () -> eval("%heads")).code);
        assertEquals("(1 2)", eval("(list-sort < '(2 1))"));
    }
}
