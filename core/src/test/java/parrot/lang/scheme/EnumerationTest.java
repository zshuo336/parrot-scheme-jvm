package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EnumerationTest {
    private String eval(String text) { return new Engine().evaluate("enums.ss","(import (rnrs)) "+text).value.toString(); }
    @Test void constructorsRemoveDuplicatesAndKeepUniverseOrder() {
        assertEquals("((red green blue) (red blue) 2 #f #f)",eval(
            "(define e (make-enumeration '(red green red blue))) (define new (enum-set-constructor e)) "
            + "(define index (enum-set-indexer e)) (list (enum-set->list e) (enum-set->list (new '(blue red red))) "
            + "(index 'blue) (index 'unknown) (index 3))"));
        assertEquals("(#t #f)",eval("(define e (make-enumeration '(a b))) (list (enum-set-member? 'a e) (enum-set-member? 'x e))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) ((enum-set-constructor (make-enumeration '(a))) '(b)))"));
    }
    @Test void setAlgebraIsImmutableAndRequiresOneEnumerationType() {
        assertEquals("((a b c) (b) (a) (c) (a b))",eval(
            "(define e (make-enumeration '(a b c))) (define new (enum-set-constructor e)) "
            + "(define x (new '(a b))) (define y (new '(b c))) "
            + "(map enum-set->list (list (enum-set-union x y) (enum-set-intersection x y) "
            + "(enum-set-difference x y) (enum-set-complement x) x))"));
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "
            + "(enum-set-union (make-enumeration '(a)) (make-enumeration '(a))))"));
    }
    @Test void crossTypeSubsetAndEqualityIncludeTheUniverses() {
        assertEquals("(#t #f #f #t (b a))",eval(
            "(define a (make-enumeration '(a b))) (define b (make-enumeration '(b a c))) "
            + "(define c (make-enumeration '(b a))) "
            + "(list (enum-set-subset? a b) (enum-set-subset? b a) "
            + "(enum-set=? ((enum-set-constructor a) '()) ((enum-set-constructor b) '())) "
            + "(enum-set=? a c) (enum-set->list (enum-set-projection a b)))"));
    }
    @Test void enumerationSyntaxChecksNamesAtExpansionAndIgnoresLexicalValueBindings() {
        assertEquals("(red (red blue) () red)",eval(
            "(define-enumeration color (red green blue) colors) "
            + "(list (color red) (enum-set->list (colors blue red blue)) "
            + "(enum-set->list (colors)) (let ((red 3)) (color red)))"));
        Source.Error error = assertThrows(Source.Error.class,() -> eval("(define-enumeration color (red blue) colors) (colors red missing)"));
        assertEquals("syntax",error.code);
        assertEquals("syntax",assertThrows(Source.Error.class,() -> eval("(define-enumeration color (red) colors) (color)")).code);
    }
    @Test void localEnumsHaveFreshIdentitiesAndLibraryMacrosKeepTheDefiningUniverse() {
        assertEquals("#t",eval("(define (fresh) (define-enumeration e (a b) items) (items a)) "
            + "(define x (fresh)) (define y (fresh)) (guard (c ((assertion-violation? c) #t)) (enum-set-union x y))"));
        String source = "(library (colors) (export color colors) (import (rnrs enums)) "
            + "(define-enumeration color (red green blue) colors)) "
            + "(import (rnrs) (colors) (prefix (colors) c:)) "
            + "(list (c:color red) (enum-set->list (enum-set-union (colors red) (c:colors blue))))";
        assertEquals("(red (red blue))",new Engine().evaluate("enums-library.ss",source).value.toString());
    }
    @Test void emptyEnumerationsSupportAllSetOperations() {
        assertEquals("(() () () #t #t)",eval("(define-enumeration empty () empty-set) (define e (empty-set)) "
            + "(list (enum-set->list e) (enum-set->list (enum-set-complement e)) (enum-set->list (enum-set-universe e)) "
            + "(enum-set-subset? e e) (enum-set=? e e))"));
    }
}
