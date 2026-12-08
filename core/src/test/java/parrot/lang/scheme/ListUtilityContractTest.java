package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ListUtilityContractTest {
    private String eval(String source) { return new Engine().evaluate("list-contract.ss","(import (rnrs) (rnrs mutable-pairs)) "+source).value.toString(); }
    private void yes(String source) { assertEquals("#t",eval(source),source); }
    private void rejected(String source) { yes("(guard (c ((assertion-violation? c) #t) (else #f)) "+source+" #f)"); }
    @Test void everyListUtilityChecksArityAndTraversedArgumentTypes() {
        for(String name:new String[]{"find","filter","partition","remp","remove","remv","remq","memp","member","memv","memq","assp","assoc","assv","assq"}) {
            rejected("("+name+" #f)");rejected("("+name+" #f '() '())");
            rejected("("+name+" (lambda (x) #f) 1)");
        }
        rejected("(cons*)");
        for(String name:new String[]{"map","for-each","for-all","exists","vector-map","vector-for-each","string-for-each"})rejected("("+name+" values)");
        for(String name:new String[]{"fold-left","fold-right"}) {rejected("("+name+" +)");rejected("("+name+" + 0)");rejected("("+name+" #f 0 '())");}
    }
    @Test void callbackArityAndSingleValueContextsAreCheckedOnInvocation() {
        for(String name:new String[]{"map","find","filter","partition","remp","memp","assp"}) {
            String xs=name.equals("assp")?"'((a . 1))":"'(1)";
            rejected("("+name+" (lambda () 1) "+xs+")");
            rejected("("+name+" (lambda args (values 1 2)) "+xs+")");
        }
        rejected("(fold-left (lambda args (values 1 2)) 0 '(1))");
        rejected("(vector-map (lambda args (values 1 2)) '#(1))");
        for(String name:new String[]{"for-each","vector-for-each","string-for-each"})
            yes("(begin ("+name+" (lambda args (values 1 2)) "+(name.startsWith("vector")?"'#(1)":name.startsWith("string")?"\"a\"":"'(1)")+") #t)");
    }
    @Test void traversalOrderAccumulatorSlotsAndMultipleInputListsMatchIndependentModel() {
        assertEquals("((21 10) (10 6 3 5 2 4 1))",eval("(list "
            +"(fold-left (lambda (a x y) (list (+ (car a) x y) (+ (cadr a) 1))) '(0 7) '(1 2 3) '(4 5 6)) "
            +"(fold-right (lambda (x y a) (append a (list y x))) '(10) '(1 2 3) '(4 5 6)))"));
        assertEquals("((3 2 1) (10 20 30))",eval("(define left '()) (define right '()) "
            +"(fold-left (lambda (a x) (set! left (cons x left)) a) 0 '(1 2 3)) "
            +"(fold-right (lambda (x a) (set! right (cons x right)) a) 0 '(10 20 30)) (list left right)"));
        yes("(and (equal? (map + '(1 2 3) '(10 20 30)) '(11 22 33)) "
            +"(let ((xs '())) (for-each (lambda (x y) (set! xs (cons (+ x y) xs))) '(1 2) '(10 20)) (equal? xs '(22 11))))");
        for(String name:new String[]{"map","for-each","fold-left","fold-right"})
            rejected("("+name+" + "+(name.startsWith("fold")?"0 ":"")+"'(1) '(1 2))");
    }
    @Test void selectionPartitionAndRemovalRetainOrderAndElementIdentity() {
        yes("(let* ((a (list 'a)) (b (list 'b)) (xs (list a b a)) "
            +"(keep (filter (lambda (x) (eq? x a)) xs))) "
            +"(let-values (((yes no) (partition (lambda (x) (eq? x a)) xs))) "
            +"(and (eq? (car keep) a) (eq? (cadr keep) a) (equal? keep yes) (eq? (car no) b) "
            +"(equal? (remp (lambda (x) (eq? x a)) xs) (list b)) (equal? (remq a xs) (list b)) "
            +"(equal? (remv a xs) (list b)) (null? (remove '(a) (list a a))) (equal? xs (list a b a)))))");
        yes("(and (null? (filter values '())) (equal? (call-with-values (lambda () (partition values '())) list) '(() ())))");
    }
    @Test void membershipAndAssociationsUseTheirSpecifiedEqualityAndReturnOriginalCells() {
        yes("(let* ((key (list 'a)) (different (list 'a)) (tail (list key 2)) (xs (cons 0 tail)) "
            +"(entry (cons key 'value)) (entries (list (cons 0 'zero) entry))) "
            +"(and (eq? (member different xs) tail) (not (memq different xs)) (eq? (memq key xs) tail) "
            +"(eq? (memv key xs) tail) (eq? (memp pair? xs) tail) (eq? (assoc different entries) entry) "
            +"(not (assq different entries)) (eq? (assq key entries) entry) (eq? (assv key entries) entry) "
            +"(eq? (assp pair? entries) entry) (not (member 'missing xs)) (not (assoc 'missing entries))))");
        for(String name:new String[]{"member","memv","memq"})yes("(equal? ("+name+" 'a '(a . ignored)) '(a . ignored))");
        for(String name:new String[]{"assoc","assv","assq"}) {
            assertEquals("(a . 1)",eval("("+name+" 'a '((a . 1) bad . ignored))"));
            rejected("("+name+" 'missing '((a . 1) bad))");
        }
    }
    @Test void searchesFindTheLastEntryOfACycleAndRejectAnAbsentKey() {
        String setup = "(define entry (cons 'needle 42)) "
            + "(define ring (list '(a) '(b) entry)) "
            + "(define last (cddr ring)) "
            + "(define chain (cons '(before) ring)) "
            + "(set-cdr! last ring) ";
        for (String name : new String[]{"memq", "memv", "member"}) {
            yes(setup + "(eq? (" + name + " entry chain) last)");
            rejected("(let () " + setup + "(" + name + " 'missing chain))");
        }
        for (String name : new String[]{"assq", "assv", "assoc"}) {
            yes(setup + "(eq? (" + name + " 'needle chain) entry)");
            rejected("(let () " + setup + "(" + name + " 'missing chain))");
        }
    }
    @Test void orderedCallbacksReadEachPositionWhenTheyReachIt() {
        yes("(let ((v (vector 1 2)) (seen '())) "
            + "(vector-for-each (lambda (x y) (set! seen (cons (list x y) seen)) "
            + "(vector-set! v 1 7)) v v) (equal? seen '((7 7) (1 1))))");
        String program = "(import (rnrs) (rnrs mutable-strings)) "
            + "(let ((s (string #\\a #\\b)) (seen '())) "
            + "(string-for-each (lambda (c) (set! seen (cons (char->integer c) seen)) "
            + "(string-set! s 1 (integer->char #x1f600))) s) (reverse seen))";
        assertEquals("(97 128512)", new Engine().evaluate("traversal.ss", program).value.toString());
    }
    @Test void reenteringOrderedTraversalReadsSubsequentPositionsAgain() {
        yes("(let ((v (vector 1 2)) (resume #f) (seen '())) "
            + "(vector-for-each (lambda (x) (set! seen (cons x seen)) "
            + "(when (= x 1) (call/cc (lambda (k) (set! resume k))))) v) "
            + "(when resume (let ((k resume)) (set! resume #f) (vector-set! v 1 7) (k #t))) "
            + "(equal? seen '(7 2 1)))");
    }
    @Test void vectorAndStringTraversalsRespectOrderScalarLengthAndCallbackDynamicContext() {
        yes("(and (equal? (vector-map + '#(1 2) '#(10 20)) '#(11 22)) "
            +"(let ((xs '())) (vector-for-each (lambda (x y) (set! xs (cons (+ x y) xs))) '#(1 2) '#(10 20)) "
            +"(equal? xs '(22 11))) (let ((xs '())) (string-for-each "
            +"(lambda (a b) (set! xs (cons (list (char->integer a) (char->integer b)) xs))) \"A\\x1F600;\" \"BC\") "
            +"(equal? xs '((128512 67) (65 66)))) "
            +"(with-exception-handler (lambda (c) 42) (lambda () (equal? (map (lambda (x) (raise-continuable x)) '(1 2)) '(42 42)))))");
        rejected("(vector-map + '#(1) '#(1 2))");rejected("(string-for-each values \"a\" \"ab\")");
    }
    @Test void capturedCallbacksDoNotMutatePreviouslyReturnedMapFilterPartitionOrRemovalResults() {
        for(String form:new String[]{"(map proc '(1 2))","(vector-map proc '#(1 2))","(filter proc '(1 2))","(remp proc '(1 2))",
                "(call-with-values (lambda () (partition proc '(1 2))) list)"}) {
            String program="(define saved #f) (define first #f) (define phase 0) "
                +"(define (proc x) (if (= x 1) (call/cc (lambda (k) (set! saved k) #t)) #t)) "
                +"(define result #f) (set! result "+form+") (if (= phase 0) (begin (set! first result) (set! phase 1) (saved #f)) "
                +"(list first result))";
            String expected=form.startsWith("(map")?"((#t #t) (#f #t))":form.startsWith("(vector-map")?"(#(#t #t) #(#f #t))":form.startsWith("(filter")?"((1 2) (2))":form.startsWith("(remp")?"(() (1))":"(((1 2) ()) ((2) (1)))";
            assertEquals(expected,eval(program),form);
        }
    }
    @Test void consStarAllocatesOnlyTheRequiredPrefixAndPreservesTheFinalTail() {
        yes("(let* ((tail (list 3 4)) (a (cons* 1 2 tail)) (b (cons* 1 2 tail))) "
            +"(and (eq? (cons* tail) tail) (eq? (cddr a) tail) (not (eq? a b)) "
            +"(begin (set-car! a 'changed) (equal? b '(1 2 3 4))) (equal? (cons* 1 2 3) '(1 2 . 3))))");
    }

    @Test void consStarHandlesLongApplyWithoutChangingTheArgumentList() {
        yes("(let ((tail (list 'end))) "
            + "(let build ((n 4096) (args (list tail))) "
            + "(if (zero? n) "
            + "    (let ((result (apply cons* args))) "
            + "      (and (= (length result) 4097) (= (car result) 1) "
            + "           (= (list-ref result 4095) 4096) (eq? (list-tail result 4096) tail) "
            + "           (begin (set-car! (cdr result) 'changed) (= (cadr args) 2)) "
            + "           (eq? (list-ref args 4096) tail))) "
            + "    (build (- n 1) (cons n args)))))");
    }
}
