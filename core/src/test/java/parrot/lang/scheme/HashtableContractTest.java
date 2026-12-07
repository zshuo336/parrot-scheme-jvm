package parrot.lang.scheme;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HashtableContractTest {
    private String eval(String body) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("hashtable-contract.ss", "(import (rnrs) (rnrs mutable-pairs)) " + body).value.toString();
        }
    }
    @Test void everyCapacityAndMutabilityCallShapeHasTheSpecifiedMetadata() {
        for (String constructor : new String[]{"(make-eq-hashtable)", "(make-eq-hashtable 0)",
            "(make-eqv-hashtable)", "(make-eqv-hashtable 17)",
            "(make-hashtable symbol-hash eq?)", "(make-hashtable symbol-hash eq? 0)"}) {
            assertEquals("(#t 0 #t #f #f #t #t 0)", eval("(define h " + constructor + ") "
                + "(define a (hashtable-copy h)) (define b (hashtable-copy h #f)) "
                + "(define c (hashtable-copy h #t)) (define d (hashtable-copy h 'true)) "
                + "(hashtable-set! c 'x 42) (hashtable-clear! c) (hashtable-clear! c 0) "
                + "(list (hashtable? h) (hashtable-size h) (hashtable-mutable? h) "
                + "(hashtable-mutable? a) (hashtable-mutable? b) (hashtable-mutable? c) "
                + "(hashtable-mutable? d) (hashtable-size c))"), constructor);
        }
        assertEquals("(#t #f #t #f #t #t)", eval("(define h (make-hashtable symbol-hash eq?)) "
            + "(list (eq? eq? (hashtable-equivalence-function (make-eq-hashtable))) "
            + "(hashtable-hash-function (make-eq-hashtable)) "
            + "(eq? eqv? (hashtable-equivalence-function (make-eqv-hashtable))) "
            + "(hashtable-hash-function (make-eqv-hashtable)) "
            + "(eq? symbol-hash (hashtable-hash-function (hashtable-copy h))) "
            + "(eq? eq? (hashtable-equivalence-function (hashtable-copy h))))"));
    }
    @Test void capacityHintsCanExceedTheEntryLimitAndInvalidClearPreservesContents() {
        assertEquals("((1 42 #f 7) (1 42 #f 7) (1 42 #f 7))", eval(
            "(define hint (expt 2 100)) "
            + "(define (check h) (hashtable-set! h 'old 42) "
            + "(let ((snapshot (hashtable-copy h))) (hashtable-clear! h hint) "
            + "(hashtable-set! h 'new 7) "
            + "(guard (c ((assertion-violation? c) "
            + "(list (hashtable-size h) (hashtable-ref snapshot 'old #f) "
            + "(hashtable-ref h 'old #f) (hashtable-ref h 'new #f)))) "
            + "(hashtable-clear! h -1) 'unexpected))) "
            + "(map check (list (make-eq-hashtable hint) (make-eqv-hashtable hint) "
            + "(make-hashtable symbol-hash eq? hint)))"));
    }
    @Test void clearWithAnUnaffordableReservationKeepsTheExistingEntry() {
        ResourceLimits limits = new ResourceLimits(512 * 1024, 65536, 65536);
        try (Engine engine = new Engine(text -> {}, Map.of(), List.of(), limits);
             Engine.Interaction repl = engine.interaction()) {
            repl.evaluate("setup.ss", "(define h (make-eq-hashtable)) (hashtable-set! h 'key 42)");
            Source.Error error = assertThrows(Source.Error.class,
                () -> repl.evaluate("clear.ss", "(hashtable-clear! h 1048576)"));
            assertEquals("resource", error.code);
            assertEquals("(1 42)", Engine.write(repl.evaluate("read.ss",
                "(list (hashtable-size h) (hashtable-ref h 'key #f))").value));
        }
    }
    @Test void allMutationShapesRejectImmutableTablesWithoutChangingTheOriginal() {
        for (String operation : new String[]{"(hashtable-set! c 'new 1)", "(hashtable-set! c 'key 1)",
            "(hashtable-delete! c 'missing)", "(hashtable-delete! c 'key)",
            "(hashtable-clear! c)", "(hashtable-clear! c 0)",
            "(hashtable-update! c 'key (lambda (x) 1) 0)",
            "(hashtable-update! c 'missing (lambda (x) 1) 0)"}) {
            assertEquals("(#t 1 42 1 42)", eval("(define h (make-eq-hashtable)) "
                + "(hashtable-set! h 'key 42) (define c (hashtable-copy h)) "
                + "(list (guard (x ((assertion-violation? x) #t)) " + operation + " #f) "
                + "(hashtable-size c) (hashtable-ref c 'key #f) (hashtable-size h) (hashtable-ref h 'key #f))"), operation);
        }
    }
    @Test void tableParametersConstructorsAndHashFunctionDomainsAreChecked() {
        String[] forms = {"(make-hashtable 1 eq?)", "(make-hashtable symbol-hash #f)",
            "(make-eq-hashtable -1)", "(make-eqv-hashtable 1.0)", "(make-hashtable symbol-hash eq? 1/2)",
            "(hashtable-size #f)", "(hashtable-ref #f 'x 0)", "(hashtable-set! #f 'x 0)",
            "(hashtable-delete! #f 'x)", "(hashtable-contains? #f 'x)",
            "(hashtable-update! #f 'x values 0)", "(hashtable-copy #f)", "(hashtable-copy #f #t)",
            "(hashtable-clear! #f)", "(hashtable-clear! (make-eq-hashtable) -1)",
            "(hashtable-keys #f)", "(hashtable-entries #f)",
            "(hashtable-equivalence-function #f)", "(hashtable-hash-function #f)", "(hashtable-mutable? #f)",
            "(hashtable-update! (make-eq-hashtable) 'x 1 0)",
            "(string-hash 'x)", "(string-ci-hash #f)", "(symbol-hash \"x\")"};
        for (String form : forms)
            assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) " + form + " #f)"), form);
        assertEquals("(#f #f #f #t)", eval("(list (hashtable? #f) (hashtable? '()) "
            + "(hashtable? '#()) (hashtable? (make-eq-hashtable)))"));
    }
    @Test void collisionsAndUpdatesAgreeWithAnIndependentAssociationModel() {
        Map<Integer,Integer> expected = new LinkedHashMap<>();
        StringBuilder source = new StringBuilder("(define h (make-hashtable (lambda (x) 0) =)) ");
        for (int step = 0; step < 180; step++) {
            int key = (step * 7 + step / 11) % 17;
            switch (step % 5) {
                case 0:
                    source.append("(hashtable-delete! h ").append(key).append(") ");
                    expected.remove(key);
                    break;
                case 1:
                case 2:
                    source.append("(hashtable-update! h ").append(key).append(" (lambda (n) (+ n 3)) -9) ");
                    expected.put(key, expected.getOrDefault(key, -9) + 3);
                    break;
                default:
                    source.append("(hashtable-set! h ").append(key).append(' ').append(step).append(") ");
                    expected.put(key, step);
            }
        }
        StringBuilder answer = new StringBuilder("(").append(expected.size()).append(" (");
        for (int key = 0; key < 17; key++) {
            if (key > 0) answer.append(' ');
            answer.append(expected.containsKey(key) ? expected.get(key) : "missing");
        }
        answer.append(") (");
        for (int key = 0; key < 17; key++) {
            if (key > 0) answer.append(' ');
            answer.append(expected.containsKey(key) ? "#t" : "#f");
        }
        answer.append("))");
        source.append("(list (hashtable-size h) (map (lambda (k) (hashtable-ref h k 'missing)) "
            + "'(0 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16)) "
            + "(map (lambda (k) (hashtable-contains? h k)) '(0 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16)))");
        assertEquals(answer.toString(), eval(source.toString()));
    }
    @Test void unboundedHashValuesTruthResultsAndFalseDefaultsDoNotLoseEntries() {
        assertEquals("(2 #t #f #t #t 42)", eval("(define hash (lambda (x) 999999999999999999999999999999999999)) "
            + "(define same (lambda (a b) (if (eq? a b) 'yes #f))) "
            + "(define h (make-hashtable hash same)) (define default (lambda () (raise 'called))) "
            + "(hashtable-set! h 'false #f) (hashtable-set! h 'other 40) "
            + "(hashtable-update! h 'other (lambda (x) (+ x 2)) default) "
            + "(list (hashtable-size h) (hashtable-contains? h 'false) (hashtable-ref h 'false default) "
            + "(eq? default (hashtable-ref h 'missing default)) "
            + "(eq? hash (hashtable-hash-function h)) (hashtable-ref h 'other 0))"));
    }
    @Test void entriesKeysAndShallowCopiesKeepCorrespondenceWithoutStorageAliasing() {
        assertEquals("(#t #t #t 3 0 99)", eval("(define h (make-eqv-hashtable)) "
            + "(define shared (vector 42)) (hashtable-set! h 1 shared) "
            + "(hashtable-set! h 2 20) (hashtable-set! h 3 30) "
            + "(define copy (hashtable-copy h #t)) (define keys (hashtable-keys h)) "
            + "(let-values (((ks vs) (hashtable-entries h))) "
            + "(let ((ok (for-all (lambda (k v) (eqv? v (hashtable-ref h k #f))) "
            + "(vector->list ks) (vector->list vs)))) "
            + "(vector-set! ks 0 'changed) (vector-set! vs 0 #f) (vector-set! keys 0 'changed) "
            + "(hashtable-clear! h) (vector-set! shared 0 99) "
            + "(list ok (hashtable-contains? copy 1) (eq? shared (hashtable-ref copy 1 #f)) "
            + "(hashtable-size copy) (hashtable-size h) (vector-ref (hashtable-ref copy 1 #f) 0))))"));
    }
    @Test void standardHashesAgreeWithTheirEquivalencePredicatesAndTerminateOnCycles() {
        String[] texts = {"\"\"", "\"abc\"", "\"A\\xDF;\\x3A3;\"", "\"\\x1F600;\\x10400;\""};
        for (String text : texts)
            assertEquals("(#t #t #t)", eval("(define s " + text + ") (define t (string-copy s)) "
                + "(list (= (string-hash s) (string-hash t)) "
                + "(= (string-ci-hash s) (string-ci-hash (string-foldcase s))) "
                + "(= (symbol-hash (string->symbol s)) (symbol-hash (string->symbol t))))"), text);
        assertEquals("(#t #t #t)", eval("(define a (cons (vector 1 \"x\") '())) "
            + "(define b (list (vector 1 (string #\\x)) (vector 1 (string #\\x)))) "
            + "(set-cdr! a a) (set-cdr! (cdr b) b) "
            + "(list (equal? a b) (= (equal-hash a) (equal-hash b)) "
            + "(let ((n (equal-hash a))) (and (integer? n) (exact? n) (>= n 0))))"));
    }
    @Test void wideEqualKeysCanBeInsertedUpdatedAndRetrievedUsingSeparateAllocations() {
        assertEquals("((#t 2 17 23) (#t 2 17 23))", eval(
            "(define (exercise make change) "
            + "(let ((a (make)) (b (make)) (other (make)) (h (make-hashtable equal-hash equal?))) "
            + "(change other) (hashtable-set! h a 16) (hashtable-update! h b (lambda (n) (+ n 1)) 0) "
            + "(hashtable-set! h other 23) (list (= (equal-hash a) (equal-hash b)) "
            + "(hashtable-size h) (hashtable-ref h b #f) (hashtable-ref h other #f)))) "
            + "(list (exercise (lambda () (make-bytevector 262144 37)) (lambda (v) (bytevector-u8-set! v 1 42))) "
            + "(exercise (lambda () (make-vector 262144 #t)) (lambda (v) (vector-set! v 1 #f))))"));
    }
    @Test void sharingAndCycleLengthDoNotAffectKeysWhoseUnfoldingExceedsTheHashBudget() {
        assertEquals("(#t #t found)", eval(
            "(define (cycle n) (let ((v (make-vector 16 #f))) "
            + "(let loop ((i n) (x v)) (let ((next (if (= i 1) v (make-vector 16 #f)))) "
            + "(vector-fill! x next) (unless (= i 1) (loop (- i 1) next)))) v)) "
            + "(define a (cycle 1)) (define b (cycle 3)) (define h (make-hashtable equal-hash equal?)) "
            + "(hashtable-set! h a 'found) (list (equal? a b) (= (equal-hash a) (equal-hash b)) "
            + "(hashtable-ref h b 'missing))"));
    }
    @Test void hashEquivalenceAndUpdateCallbacksResumeThroughContinuableExceptions() {
        assertEquals("(42 42 1)", eval("(define h (make-hashtable "
            + "(lambda (x) (raise-continuable 'hash)) (lambda (a b) (raise-continuable 'equal)))) "
            + "(with-exception-handler (lambda (c) (case c ((hash) 0) ((equal) 'yes) ((update) 42) (else (raise c)))) "
            + "(lambda () (hashtable-set! h 'a 1) "
            + "(hashtable-update! h 'b (lambda (n) (raise-continuable 'update)) 0) "
            + "(list (hashtable-ref h 'a #f) (hashtable-ref h 'b #f) (hashtable-size h))))"));
    }
    @Test void everyStandardProcedureRejectsInvalidArity() {
        String[][] rows = {{"make-eq-hashtable", "0 0"}, {"make-eqv-hashtable", "0 0"},
            {"make-hashtable", "symbol-hash"}, {"hashtable?", ""}, {"hashtable-size", "h h"},
            {"hashtable-ref", "h 'x"}, {"hashtable-set!", "h 'x"}, {"hashtable-delete!", "h"},
            {"hashtable-contains?", "h"}, {"hashtable-update!", "h 'x values"},
            {"hashtable-copy", "h #t #t"}, {"hashtable-clear!", "h 0 0"},
            {"hashtable-keys", ""}, {"hashtable-entries", "h h"}, {"hashtable-equivalence-function", ""},
            {"hashtable-hash-function", ""}, {"hashtable-mutable?", ""}, {"equal-hash", ""},
            {"string-hash", "\"a\" \"b\""}, {"string-ci-hash", ""}, {"symbol-hash", ""}};
        for (String[] row : rows)
            assertEquals("#t", eval("(define h (make-eq-hashtable)) "
                + "(guard (c ((assertion-violation? c) #t)) (" + row[0] + " " + row[1] + ") #f)"), row[0]);
    }
}
