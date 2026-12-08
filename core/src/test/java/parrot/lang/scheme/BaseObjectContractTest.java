package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BaseObjectContractTest {
    private String eval(String source) {
        return new Engine().evaluate("objects.ss", "(import (rnrs) (rnrs mutable-pairs) (rnrs mutable-strings)) "+source).value.toString();
    }
    private void yes(String source) { assertEquals("#t",eval(source),source); }
    private void rejected(String source) { yes("(guard (c ((assertion-violation? c) #t) (else #f)) "+source+" #f)"); }
    @Test void longProperListHasExactLengthWithoutMaterializingItsElements() {
        assertEquals("(#t 1048577)", eval("(let ((xs (cons 'a (cons 'b (vector->list (make-vector 1048575 #f)))))) "
            + "(list (list? xs) (length xs)))"));
    }
    @Test void listShapeTracksChangesToTheTailAndIgnoresCyclesThroughCar() {
        assertEquals("((#t 0) (#t 5) (#f bad) (#f bad) (#t 5))", eval(
            "(define xs (list 1 2 3 4 5)) (define last (list-tail xs 4)) (set-car! xs xs) "
            + "(define (shape x) (list (list? x) (guard (c ((assertion-violation? c) 'bad)) (length x)))) "
            + "(let* ((empty (shape '())) (proper (shape xs)) "
            + "(cycle (begin (set-cdr! last (cdr xs)) (shape xs))) "
            + "(dotted (begin (set-cdr! last 'end) (shape xs)))) "
            + "(set-cdr! last '()) (list empty proper cycle dotted (shape xs)))"));
    }
    @Test void everyBaseObjectProcedureChecksItsPublicArity() {
        String[] rows={"eq?:2:2","eqv?:2:2","equal?:2:2","not:1:1","boolean?:1:1","boolean=?:2:9",
            "pair?:1:1","cons:2:2","car:1:1","cdr:1:1","set-car!:2:2","set-cdr!:2:2","null?:1:1","list?:1:1",
            "length:1:1","reverse:1:1","list-tail:2:2","list-ref:2:2","symbol?:1:1","symbol->string:1:1",
            "symbol=?:2:9","string->symbol:1:1","char?:1:1","char->integer:1:1","integer->char:1:1",
            "char=?:2:9","char<?:2:9","char>?:2:9","char<=?:2:9","char>=?:2:9","string?:1:1",
            "make-string:1:2","string-length:1:1","string-ref:2:2","string-set!:3:3","string-fill!:2:2",
            "string-copy:1:1","substring:3:3","string->list:1:1","list->string:1:1","string=?:2:9","string<?:2:9",
            "string>?:2:9","string<=?:2:9","string>=?:2:9","vector?:1:1","make-vector:1:2","vector-length:1:1",
            "vector-ref:2:2","vector-set!:3:3","vector-fill!:2:2","vector->list:1:1","list->vector:1:1","procedure?:1:1"};
        for(String row:rows) {
            String[] parts=row.split(":"); int min=Integer.parseInt(parts[1]),max=Integer.parseInt(parts[2]);
            rejected("("+parts[0]+" "+String.join(" ",java.util.Collections.nCopies(min-1,"#f"))+")");
            if(max!=9)rejected("("+parts[0]+" "+String.join(" ",java.util.Collections.nCopies(max+1,"#f"))+")");
        }
    }
    @Test void predicatesAreTotalAndOnlyFalseIsFalse() {
        yes("(and (boolean=? #t #t #t) (boolean=? #f #f) (not (boolean=? #t #f)) "
            +"(symbol=? 'a 'a 'a) (not (symbol=? 'a 'b)) (procedure? (lambda () 1)) (not (procedure? 'car)))");
        yes("(let ((xs (list #f #t 0 '() 'nil #\\a \"x\" (cons 1 2) '#() #vu8() (lambda () 1)))) "
            +"(and (equal? (map not xs) '(#t #f #f #f #f #f #f #f #f #f #f)) "
            +"(equal? (map boolean? xs) '(#t #t #f #f #f #f #f #f #f #f #f)) "
            +"(for-all (lambda (p) (for-all (lambda (v) (boolean? (p v))) xs)) "
            +"(list pair? null? list? symbol? char? string? vector? bytevector? procedure?))))");
        for(String call:new String[]{"(boolean=? #f #t 1)","(symbol=? 'a 'b 1)","(char<? #\\z #\\a #f)","(string<? \"z\" \"a\" #f)"})rejected(call);
    }
    @Test void basePredicatesIdentifyDisjointTypesAndPermitOtherKindsOfObject() {
        String program = "(define predicates (list boolean? pair? symbol? number? char? string? vector? procedure? null?)) "
                + "(define (classify x) (map (lambda (p) (p x)) predicates)) "
                + "(define examples (list #f '(a . b) 'a 1+2i #\\x \"x\" '#(x) list '())) "
                + "(and (for-all (lambda (p x) (and (p x) (= 1 (length (filter values (classify x)))))) "
                + "              predicates examples) "
                + "     (for-all (lambda (x) (not (exists values (classify x)))) "
                + "              (list #vu8() (current-output-port) (make-eq-hashtable))))";
        yes(program);
    }
    @Test void quotePreservesNestedDataAndProtectsEachMutableStorageKind() {
        String constants = "(define root '(#(a \"xy\" #vu8(7)) . z)) "
                + "(define v (car root)) ";
        for (String change : new String[]{"(set-cdr! root 0)", "(vector-set! v 0 0)",
                "(string-set! (vector-ref v 1) 0 #\\z)", "(bytevector-u8-set! (vector-ref v 2) 0 8)"}) {
            yes(constants + "(and (guard (c ((assertion-violation? c) #t) (else #f)) " + change + " #f) "
                    + "(equal? root (quote (#(a \"xy\" #vu8(7)) . z))))");
        }
        yes("(let ((x 42)) (and (eq? 'x (quote x)) (equal? ''x (list 'quote 'x)) "
                + "(equal? '(+ 1 2) (list '+ 1 2)) (null? '())))");
    }
    @Test void everyTypedObjectProcedureChecksItsArgumentDomain() {
        for(String call:new String[]{"(cons 1)","(car #f)","(cdr #f)","(set-car! #f 1)","(set-cdr! #f 1)",
                "(length #f)","(reverse #f)","(list-tail #f 1)","(list-ref #f 0)","(char->integer #f)",
                "(string-length #f)","(string-ref #f 0)","(string-set! #f 0 #\\a)","(string-fill! #f #\\a)",
                "(string-copy #f)","(substring #f 0 0)","(string->list #f)","(list->string #f)",
                "(vector-length #f)","(vector-ref #f 0)","(vector-set! #f 0 1)","(vector-fill! #f 1)",
                "(vector->list #f)","(list->vector #f)","(make-string 1 #f)","(string-set! (make-string 1) 0 #f)"})rejected(call);
    }
    @Test void equivalenceDistinguishesStoreLocationsAndComparesInfiniteUnfoldings() {
        yes("(let* ((a (list 1)) (b (list 1)) (x (vector a)) (y (vector b))) "
            +"(set-cdr! a a) (set-cdr! b b) (and (not (eq? a b)) (not (eqv? x y)) "
            +"(equal? a b) (equal? x y) (begin (set-car! b 2) (not (equal? a b)))))");
        yes("(let ((x (vector 7 #f)) (y (vector 7 #f)) (z (vector 7 #f))) "
            +"(vector-set! x 1 x) (vector-set! y 1 z) (vector-set! z 1 y) "
            +"(and (equal? x y) (equal? y x) (not (equal? x (vector 8 x)))))");
        yes("(and (eqv? 2 2/1) (not (eqv? 2 2.0)) (not (eqv? 0.0 -0.0)) "
            +"(equal? #vu8(0 255) (u8-list->bytevector '(0 255))) (not (equal? \"x\" '#(#\\x))))");
    }
    @Test void equalComparesDifferentPeriodsAndObservesMutationsAcrossCalls() {
        assertEquals("(#t #f #t found)", eval(
            "(define (ring n) (let ((xs (vector->list (make-vector n 'entry)))) "
            + "(set-cdr! (list-tail xs (- n 1)) xs) xs)) "
            + "(let* ((x (ring 1009)) (y (ring 1013)) (same (equal? x y)) (end (list-tail y 1012))) "
            + "(set-car! end 'changed) (let ((different (equal? x y))) (set-car! end 'entry) "
            + "(let ((table (make-hashtable equal-hash equal?))) (hashtable-set! table x 'found) "
            + "(list same different (equal? y x) (hashtable-ref table y #f)))))"));
    }
    @Test void allTwentyEightComposedAccessorsMatchAnIndependentPairTree() {
        Value tree=tree(0,5);
        for(int depth=2;depth<=4;depth++)for(int bits=0;bits<(1<<depth);bits++) {
            StringBuilder path=new StringBuilder();for(int i=0;i<depth;i++)path.append((bits&(1<<i))==0?'a':'d');
            Value expected=tree;
            for(int i=path.length()-1;i>=0;i--)expected=path.charAt(i)=='a'?((Value.Pair)expected).car():((Value.Pair)expected).cdr();
            assertEquals(expected.toString(),eval("(c"+path+"r '"+tree+")"));
            rejected("(c"+path+"r '())");
        }
    }
    private Value tree(int n,int depth) {
        return depth==0?new Value.Int(n):new Value.Pair(tree(2*n+1,depth-1),tree(2*n+2,depth-1),false);
    }
    @Test void listConstructionCopiesSpinesButRetainsElementAndTailIdentity() {
        yes("(let* ((item (vector 1)) (xs (list item 2)) (tail (cons 3 'end)) (out (append xs tail)) "
            +"(back (reverse xs))) (and (not (eq? xs out)) (eq? (car out) item) (eq? (cddr out) tail) "
            +"(not (eq? back xs)) (eq? (cadr back) item) (eq? (append '() tail) tail) "
            +"(eq? (append tail) tail) (null? (append)) (null? (list)) "
            +"(begin (set-car! out 'new) (eq? (car xs) item))))");
        yes("(let ((x (list 1 2))) (and (list? x) (begin (set-cdr! (cdr x) x) (not (list? x)))))");
        for(String call:new String[]{"(length '(1 . 2))","(reverse '(1 . 2))","(append '(1 . 2) '())","(car '())","(cdr 0)"})rejected(call);
    }
    @Test void listIndexesInspectOnlyTheNecessaryPrefix() {
        yes("(and (eq? (list-tail 'tail 0) 'tail) (= (list-tail '(1 . 2) 1) 2) "
            +"(= (list-ref '(1 . 2) 0) 1) (let ((x (list 7))) (set-cdr! x x) "
            +"(and (eq? (list-tail x 41) x) (= (list-ref x 41) 7))))");
        for(String n:new String[]{"-1","1.0","1/2","#f","(expt 2 100)"}) {
            rejected("(list-tail '(1) "+n+")");rejected("(list-ref '(1) "+n+")");
        }
        rejected("(list-ref '(1 . 2) 1)");rejected("(list-tail '(1 . 2) 2)");
    }
    @Test void cyclicListIndexesUseTheExactIntegerAndReturnTheOriginalPair() {
        yes("(define xs (list 'x 'y 'a 'b 'c)) (define ring (cddr xs)) "
            + "(set-cdr! (cddr ring) ring) "
            + "(define (matches? k) (let ((expected (list-tail ring (mod (- k 2) 3)))) "
            + "(and (eq? (list-tail xs k) expected) (eq? (list-ref xs k) (car expected))))) "
            + "(and (for-all matches? (list 2 3 4 31 2147483647 2147483648 "
            + "(- (expt 2 63) 1) (expt 2 63) (+ (expt 2 256) 1))) "
            + "(begin (set-cdr! ring ring) (eq? ring (list-tail xs (expt 2 256)))) "
            + "(begin (set-cdr! ring 'end) (guard (c ((assertion-violation? c) #t)) "
            + "(list-ref xs (expt 2 256)) #f)))");
    }
    @Test void symbolNamesAreCaseSensitiveUnnormalizedAndDetachedFromMutableInput() {
        yes("(let* ((s (string #\\A #\\x1F600)) (a (string->symbol s)) (name (symbol->string a))) "
            +"(string-set! s 0 #\\B) (and (eq? a (string->symbol \"A\\x1F600;\")) "
            +"(symbol=? a (string->symbol name)) (not (symbol=? 'A 'a)) "
            +"(not (symbol=? (string->symbol \"\\xE9;\") (string->symbol \"e\\x301;\"))) "
            +"(string=? name \"A\\x1F600;\")))");
        rejected("(symbol->string \"x\")");rejected("(string->symbol 'x)");
        rejected("(string-set! (symbol->string 'abc) 0 #\\z)");
    }
    @Test void characterConversionChecksTheEntireScalarDomainAndAllComparands() {
        for(int cp:new int[]{0,1,0x7f,0x80,0xd7ff,0xe000,0xffff,0x10000,0x1f600,0x10ffff})
            assertEquals(Integer.toString(cp),eval("(char->integer (integer->char "+cp+"))"));
        for(String n:new String[]{"-1","55296","57343","1114112","(expt 2 100)","1.0","1/2","#f"})rejected("(integer->char "+n+")");
        yes("(and (char<? #\\xE000 #\\x10000 #\\x10FFFF) (char>? #\\z #\\b #\\a) "
            +"(char<=? #\\a #\\a #\\b) (char>=? #\\b #\\a #\\a) (char=? #\\a #\\a #\\a))");
        for(String op:new String[]{"=?","<?",">?","<=?",">=?"})rejected("(char"+op+" #\\z #\\a 0)");
    }
    @Test void everySubstringMatchesAnIndependentScalarSliceAndIsMutable() {
        int[] cp={65,0,0x1f600,0x301,0x10ffff};String text=new Value.Str(new String(cp,0,cp.length),false).toString();
        for(int lo=0;lo<=cp.length;lo++)for(int hi=lo;hi<=cp.length;hi++) {
            assertEquals(new Value.Str(new String(cp,lo,hi-lo),false).toString(),eval("(substring "+text+" "+lo+" "+hi+")"));
        }
        yes("(let* ((s (string #\\a #\\x1F600 #\\c)) (copy (string-copy s)) (part (substring s 1 3))) "
            +"(string-set! s 0 #\\x10000) (string-set! copy 1 #\\b) (string-set! part 0 #\\z) "
            +"(and (= (string-length s) 3) (= (char->integer (string-ref s 0)) 65536) "
            +"(string=? copy \"abc\") (string=? part \"zc\")))");
        for(String call:new String[]{"(substring \"abc\" 2 1)","(substring \"abc\" 0 4)","(string-ref \"abc\" 3)","(string-set! (string #\\a) -1 #\\z)","(list->string '(#\\a 1))","(list->string '(#\\a . b))"})rejected(call);
    }
    @Test void stringAppendLimitCountsScalarsIndependentlyOfUtf16Width() {
        yes("(let* ((wide (make-string 524288 #\\x1F600)) (joined (string-append wide \"\" wide))) "
            + "(string-set! joined 0 #\\a) "
            + "(and (= (string-length joined) 1048576) (char=? (string-ref wide 0) #\\x1F600) "
            + "(char=? (string-ref joined 1048575) #\\x1F600) "
            + "(guard (c ((implementation-restriction-violation? c) #t)) "
            + "(string-append joined \"a\") #f)))");
    }
    @Test void stringConstructionConversionFillAndComparisonPreserveScalars() {
        yes("(let* ((s (make-string 3 #\\x1F600)) (xs (string->list s)) (v (list->string xs)) "
            +"(joined (string-append \"\" s \"x\"))) (string-fill! s #\\x10000) "
            +"(and (= (string-length joined) 4) (= (string-length s) 3) "
            +"(equal? (map char->integer xs) '(128512 128512 128512)) "
            +"(= (char->integer (string-ref v 0)) 128512) (string=? (string) (string-append)) "
            +"(string<? \"\\xE000;\" \"\\x10000;\") (string<? \"a\" \"aa\") "
            +"(string>? \"z\" \"b\" \"a\") (string<=? \"a\" \"a\" \"b\") "
            +"(string>=? \"b\" \"a\" \"a\") (not (string=? \"\\xE9;\" \"e\\x301;\"))))");
        for(String call:new String[]{"(make-string -1)","(make-string 1.0)","(make-string 0 1)","(string #\\a 1)","(string-append \"\" 1)","(string-fill! (make-string 0) 1)"})rejected(call);
        for(String op:new String[]{"=?","<?",">?","<=?",">=?"})rejected("(string"+op+" \"z\" \"a\" 0)");
    }
    @Test void vectorConstructionAndConversionsCopySpinesAndRetainElementAliases() {
        yes("(let* ((item (list 1)) (v (make-vector 3 item)) (xs (vector->list v)) (back (list->vector xs))) "
            +"(set-car! item 7) (vector-set! v 1 'changed) (set-car! xs 'new) "
            +"(and (= (vector-length v) 3) (eq? (vector-ref back 0) item) (eq? (vector-ref back 1) item) "
            +"(eq? (vector-ref v 0) item) (equal? (vector-ref back 2) '(7)) "
            +"(begin (vector-fill! v back) (eq? (vector-ref v 2) back)) "
            +"(= (vector-length (make-vector 2)) 2) (= (vector-length (vector)) 0)))");
        for(String call:new String[]{"(make-vector -1)","(make-vector 1.0)","(vector-ref '#(1) 1)","(vector-set! (vector 1) -1 7)","(vector-length 1)","(list->vector '(1 . 2))","(vector->list '(1))"})rejected(call);
    }
    @Test void pairAndVectorMutationsRejectImmutableObjectsAndPreserveAliases() {
        yes("(let* ((p (cons 1 2)) (v (vector p p))) (set-car! p 7) (set-cdr! p 8) "
            +"(and (eq? (vector-ref v 0) (vector-ref v 1)) (= (car (vector-ref v 1)) 7) "
            +"(= (cdr (vector-ref v 1)) 8)))");
        for(String call:new String[]{"(set-car! '(1) 2)","(set-cdr! '(1) 2)","(vector-set! '#(1) 0 2)","(vector-fill! '#(1) 2)","(string-fill! \"a\" #\\z)"})rejected(call);
    }
}
