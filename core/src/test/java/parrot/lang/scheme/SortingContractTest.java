package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SortingContractTest {
    private String eval(String source) {
        return new Engine().evaluate("sorting-contract.ss","(import (rnrs) (rnrs eval)) "+source).value.toString();
    }
    @Test void allShortSequencesMatchAnIndependentStableOrderingOracle() {
        StringBuilder source=new StringBuilder("(define (less? x y) (< (car x) (car y))) (list ");
        List<String> expected=new ArrayList<>();
        for(int code=0;code<81;code++) {
            int encoded=code; List<int[]> input=new ArrayList<>();
            StringBuilder sequence=new StringBuilder("(");
            for(int i=0;i<4;i++) { int key=encoded%3; encoded/=3; input.add(new int[]{key,i});
                if(i>0)sequence.append(' '); sequence.append('(').append(key).append(' ').append(i).append(')'); }
            sequence.append(')'); input.sort(Comparator.comparingInt(row->row[0]));
            List<String> pairs=new ArrayList<>(); for(int[] row:input)pairs.add("("+row[0]+" "+row[1]+")");
            String sorted="("+String.join(" ",pairs)+")";
            source.append("(let* ((xs '").append(sequence).append(") (v (list->vector xs)) (w (list->vector xs)) ")
                .append("(a (list-sort less? xs)) (b (vector-sort less? v))) (vector-sort! less? w) ")
                .append("(list a (vector->list b) (vector->list w) xs (vector->list v))) ");
            expected.add("("+sorted+" "+sorted+" "+sorted+" "+sequence+" "+sequence+")");
        }
        assertEquals("("+String.join(" ",expected)+")",eval(source.append(')').toString()));
    }
    @Test void emptySingletonAndAlreadySortedInputsPreserveElementsAndInput() {
        assertEquals("(() #() #() (1) #(1) (1 2 3) #(1 2 3) #t #t)",eval("(define v (vector)) "
            +"(define x (cons 1 2)) (define xs (list x)) (define vx (vector x)) (vector-sort! < v) "
            +"(list (list-sort < '()) (vector-sort < '#()) v (list-sort < '(1)) (vector-sort < '#(1)) "
            +"(list-sort < '(1 2 3)) (vector-sort < '#(1 2 3)) "
            +"(eq? x (car (list-sort (lambda (a b) #f) xs))) "
            +"(eq? x (vector-ref (vector-sort (lambda (a b) #f) vx) 0)))"));
    }
    @Test void comparisonCountsStayWithinTheRequiredAsymptoticBounds() {
        for(int n:new int[]{8,32,128,512}) {
            int levels=Integer.numberOfTrailingZeros(n);
            String source="(define count 0) (define (less? a b) (set! count (+ count 1)) (< a b)) "
                +"(define xs (let loop ((n "+n+") (out '())) (if (= n 0) out (loop (- n 1) (cons (mod (* n 17) "+n+") out))))) ";
            for(String form:new String[]{"(list-sort less? xs)","(vector-sort less? (list->vector xs))", "(vector-sort! less? (list->vector xs))"})
                assertEquals("#t",eval(source+form+" (<= count "+(n*levels)+")"),form+" n="+n);
        }
    }
    @Test void invalidCallsRaiseAssertionsWithoutSkippingLateArgumentChecks() {
        for(String form:new String[]{"(list-sort)","(list-sort <)","(list-sort < '() '())", "(vector-sort <)",
                "(vector-sort! <)","(vector-sort! < '#() #f)","(list-sort #f '())", "(vector-sort #f '#())",
                "(vector-sort! #f (vector))","(list-sort < '(1 . 2))", "(vector-sort < '())", "(vector-sort! < '())",
                "(list-sort (lambda (x) #t) '(2 1))", "(vector-sort (lambda (x y) (values)) '#(2 1))",
                "(vector-sort! < '#(2 1))"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+form+" #f)"),form);
    }
    @Test void resultVectorsAreMutableAndDoNotAliasUnsortedInputs() {
        assertEquals("(#(2 1) #(99 2) #(3 2 1) #(1 2 3))",eval("(define original (vector 2 1)) "
            +"(define sorted (vector-sort < original)) (vector-set! sorted 0 99) "
            +"(list original sorted (vector-sort > '#(1 3 2)) (vector-sort < '#(3 1 2)))"));
    }
    @Test void comparatorFailuresAndEscapesUseTheCallersDynamicEnvironment() {
        for(String operation:new String[]{"(list-sort cmp '(2 1))","(vector-sort cmp '#(2 1))", "(vector-sort! cmp (vector 2 1))"}) {
            assertEquals("42",eval("(define (cmp x y) (raise 'sentinel)) (guard (c ((eq? c 'sentinel) 42)) "+operation+")"));
            assertEquals("42",eval("(call/cc (lambda (escape) (let ((cmp (lambda (x y) (escape 42)))) "+operation+")))"));
        }
    }
    @Test void continuationReentryDoesNotMutateAnEarlierNonDestructiveResult() {
        for(boolean vector:new boolean[]{false,true}) {
            String operation=vector?"(vector-sort less? '#(3 1 2))":"(list-sort less? '(3 1 2))";
            String mutate=vector?"(vector-set! first 0 99)":"(set-car! first 99)";
            String imports=vector?"(import (rnrs)) ":"(import (rnrs) (rnrs mutable-pairs)) ";
            assertEquals(vector?"#(99 2 3)":"(99 2 3)",
                new Engine().evaluate("sort-reentry.ss",imports
                +"(define saved #f) (define first #f) (define again #f) "
                +"(define (less? x y) (if saved (< x y) (call/cc (lambda (k) (set! saved k) (< x y))))) "
                +"(let ((result "+operation+")) (if again first "
                +"(begin (set! first result) "+mutate+" (set! again #t) (saved #f))))").value.toString());
        }
    }
}
