package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EnumerationContractTest {
    private static final String IMPORTS="(import (rnrs) (rnrs eval) (rnrs mutable-pairs)) ";
    private String eval(String source) { return new Engine().evaluate("enum-contract.ss",IMPORTS+source).value.toString(); }
    private static String symbols(int mask) {
        List<String> names=new ArrayList<>();
        for(int i=0;i<3;i++)if((mask&(1<<i))!=0)names.add("s"+i);
        return "("+String.join(" ",names)+")";
    }
    @Test void everySubsetPairMatchesAnIndependentFiniteSetOracle() {
        StringBuilder source=new StringBuilder("(define u (make-enumeration '(s0 s1 s2))) (define c (enum-set-constructor u)) (list ");
        StringBuilder expected=new StringBuilder("(");
        for(int x=0;x<8;x++)for(int y=0;y<8;y++) {
            source.append("(let ((x (c '").append(symbols(x)).append(")) (y (c '").append(symbols(y)).append("))) ")
                .append("(list (enum-set->list (enum-set-union x y)) (enum-set->list (enum-set-intersection x y)) ")
                .append("(enum-set->list (enum-set-difference x y)) (enum-set->list (enum-set-complement x)) ")
                .append("(enum-set-subset? x y) (enum-set=? x y) (enum-set->list x) (enum-set->list y))) ");
            if(x!=0||y!=0)expected.append(' ');
            expected.append('(').append(symbols(x|y)).append(' ').append(symbols(x&y)).append(' ')
                .append(symbols(x&~y)).append(' ').append(symbols(7^x)).append(' ')
                .append((x&~y)==0?"#t":"#f").append(' ').append(x==y?"#t":"#f").append(' ')
                .append(symbols(x)).append(' ').append(symbols(y)).append(')');
        }
        assertEquals(expected.append(')').toString(),eval(source.append(')').toString()));
    }
    @Test void crossTypeProjectionUsesTheTargetUniverseAndPreservesItsType() {
        assertEquals("((c a) (c a) #t #t #f #f)",eval("(define a (make-enumeration '(a b c))) "
            +"(define b (make-enumeration '(d c a))) (define ca (enum-set-constructor a)) "
            +"(define cb (enum-set-constructor b)) (define p (enum-set-projection (ca '(a c)) (cb '()))) "
            +"(list (enum-set->list p) (enum-set->list (enum-set-union p (cb '(c)))) "
            +"(enum-set=? p (cb '(a c))) (enum-set=? (enum-set-universe p) b) "
            +"(enum-set-subset? (ca '()) (cb '())) (enum-set=? (ca '()) (cb '())))"));
        assertEquals("(#t #t)",eval("(define a (make-enumeration '(a b))) (define b (make-enumeration '(b a))) "
            +"(list (enum-set=? a b) (enum-set-subset? a b))"));
    }
    @Test void indexersAndConstructorsUseTheWholeUniverseAndCanonicalFirstOccurrenceOrder() {
        assertEquals("((c a b) 0 1 2 #f (c b))",eval("(define u (make-enumeration '(c a c b a))) "
            +"(define c (enum-set-constructor ((enum-set-constructor u) '()))) "
            +"(define i (enum-set-indexer (c '(b)))) "
            +"(list (enum-set->list (enum-set-universe (c '()))) (i 'c) (i 'a) (i 'b) "
            +"(i 'missing) (enum-set->list (c '(b c b))))"));
    }
    @Test void indexerRequiresSymbolsEvenForTheEmptyUniverse() {
        assertEquals("(#f assertion assertion assertion assertion assertion assertion)",eval(
            "(define index (enum-set-indexer (make-enumeration '()))) "
            + "(map (lambda (v) (guard (c ((assertion-violation? c) 'assertion)) (index v))) "
            + "(list 'unknown 42 #f \"red\" '(red) '#(red) (lambda () 'red)))"));
    }
    @Test void everyProcedureRejectsWrongArityAndNonSetArguments() {
        for(String entry:new String[]{"make-enumeration:1","enum-set-universe:1","enum-set-indexer:1", "enum-set-constructor:1",
                "enum-set->list:1","enum-set-member?:2","enum-set-subset?:2","enum-set=?:2", "enum-set-union:2",
                "enum-set-intersection:2","enum-set-difference:2","enum-set-complement:1","enum-set-projection:2"}) {
            String[] parts=entry.split(":"); int arity=Integer.parseInt(parts[1]);
            for(int count:new int[]{arity-1,arity+1})
                assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) ("+parts[0]+" #f".repeat(count)+") #f)"),entry+"/"+count);
            if(!parts[0].equals("make-enumeration"))
                assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) ("+parts[0]+" #f".repeat(arity)+") #f)"),entry);
        }
        assertEquals("(#t #t #t #t)",eval("(define u (make-enumeration '(a))) (define c (enum-set-constructor u)) "
            +"(define i (enum-set-indexer u)) (list "
            +"(guard (x ((assertion-violation? x) #t)) (c) #f) "
            +"(guard (x ((assertion-violation? x) #t)) (c '() '()) #f) "
            +"(guard (x ((assertion-violation? x) #t)) (i) #f) "
            +"(guard (x ((assertion-violation? x) #t)) (i 'a 'a) #f))"));
    }
    @Test void invalidSymbolListsAndDifferentTypeAlgebraRaiseAssertions() {
        for(String form:new String[]{"(make-enumeration #f)","(make-enumeration '(a . b))", "(make-enumeration '(a 1))",
                "((enum-set-constructor (make-enumeration '(a))) '(b))", "((enum-set-constructor (make-enumeration '(a))) '(a . b))",
                "((enum-set-constructor (make-enumeration '(a))) '(1))", "(enum-set-member? 1 (make-enumeration '(a)))"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+form+" #f)"),form);
        for(String op:new String[]{"union","intersection","difference"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (enum-set-"+op
                +" (make-enumeration '(a)) (make-enumeration '(a))) #f)"),op);
        assertEquals("#t",eval("(define xs (list 'a)) (set-cdr! xs xs) "
            +"(guard (c ((assertion-violation? c) #t)) (make-enumeration xs) #f)"));
    }
    @Test void emptyUniversesAreFreshTypesButEqualAsSetsAndProjectionKeepsTheTargetType() {
        assertEquals("(() () () () #t #t #t #t)",eval("(define a (make-enumeration '())) "
            +"(define b (make-enumeration '())) (define p (enum-set-projection a b)) "
            +"(list (enum-set->list (enum-set-complement a)) (enum-set->list (enum-set-universe a)) "
            +"(enum-set->list (enum-set-union p b)) (enum-set->list (enum-set-intersection a a)) "
            +"(enum-set=? a b) (enum-set-subset? a b) (enum-set-subset? b a) "
            +"(guard (c ((assertion-violation? c) #t)) (enum-set-union a b) #f))"));
    }
    @Test void enumerationMacrosCheckUnusedBranchesAndUncalledBodiesAtExpansion() {
        for(String form:new String[]{"(if #f (colors missing) 42)","(lambda () (color missing))",
                "(lambda () (colors red 1))","(color)","(color red blue)","(colors . red)","color","colors"}) {
            Source.Error error=assertThrows(Source.Error.class,()->eval("(define-enumeration color (red blue) colors) "+form),form);
            assertEquals(form.equals("color")||form.equals("colors")?"compile":"syntax",error.code,form);
        }
        for(String form:new String[]{"(colors bad)","color","colors"})
            assertEquals("#t",eval("(guard (c ((syntax-violation? c) #t)) "
                +"(eval '(let () (define-enumeration color (red) colors) "+form+") (environment '(rnrs))) #f)"));
    }
    @Test void enumerationDefinitionsAreHygienicInNestedBodiesAndUseSymbolNamesOnly() {
        assertEquals("(red (red blue) (green) (red))",eval("(define-enumeration color (red blue red) colors) "
            +"(list (let ((red #f)) (color red)) (let ((blue 1)) (enum-set->list (colors blue red))) "
            +"(let () (define-enumeration color (green) colors) (enum-set->list (colors green))) "
            +"(enum-set->list (colors red)))"));
        assertEquals("(red blue)",eval("(define-syntax define-colors (syntax-rules () ((_ name) "
            +"(define-enumeration member (red blue) name)))) (define-colors colors) (enum-set->list (colors blue red))"));
    }
    @Test void allSmallUniversesAndSubsetsRespectCrossTypeEqualityAndProjection() {
        StringBuilder source=new StringBuilder("(list ");
        List<String> expected=new ArrayList<>();
        for(int ux=0;ux<8;ux++)for(int uy=0;uy<8;uy++)
            for(int x=0;x<8;x++)if((x&~ux)==0)for(int y=0;y<8;y++)if((y&~uy)==0) {
                source.append("(let* ((u (make-enumeration '").append(symbols(ux)).append(")) ")
                    .append("(v (make-enumeration '").append(symbols(uy)).append(")) ")
                    .append("(x ((enum-set-constructor u) '").append(symbols(x)).append(")) ")
                    .append("(y ((enum-set-constructor v) '").append(symbols(y)).append(")) ")
                    .append("(p (enum-set-projection x y))) (list (enum-set-subset? x y) (enum-set=? x y) ")
                    .append("(enum-set->list p) (enum-set->list (enum-set-union p y)))) ");
                expected.add("("+(((ux&~uy)==0&&(x&~y)==0)?"#t":"#f")+" "+((ux==uy&&x==y)?"#t":"#f")
                    +" "+symbols(x&uy)+" "+symbols((x&uy)|y)+")");
            }
        assertEquals("("+String.join(" ",expected)+")",eval(source.append(')').toString()));
    }
}
