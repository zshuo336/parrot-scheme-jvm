package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecordTest {
    private static final String IMPORT = "(import (rnrs)) ";
    private String eval(String source) { return new Engine().evaluate("records.ss",IMPORT+source).value.toString(); }
    private void error(String code, String source) { assertEquals(code,assertThrows(Source.Error.class,() -> eval(source)).code); }
    private static final String TYPES = "(define point (make-record-type-descriptor 'point #f #f #f #f '#((mutable x) (immutable y)))) "
        + "(define color (make-record-type-descriptor 'color point #f #f #f '#((immutable c)))) ";
    @Test void defaultConstructorsInitializeInheritedFieldsInOrder() {
        assertEquals("(1 2 red #t #t #f)",eval(TYPES
            + "(define new (record-constructor (make-record-constructor-descriptor color #f #f))) "
            + "(define p (new 1 2 'red)) (list ((record-accessor point 0) p) ((record-accessor point 1) p) "
            + "((record-accessor color 0) p) ((record-predicate point) p) ((record-predicate color) p) "
            + "((record-predicate color) ((record-constructor (make-record-constructor-descriptor point #f #f)) 1 2)))"));
        error("assertion",TYPES+"((record-constructor (make-record-constructor-descriptor color #f #f)) 1 2)");
    }
    @Test void mutatorsRespectTypeAndFieldOffsets() {
        assertEquals("9",eval(TYPES+"(define p ((record-constructor (make-record-constructor-descriptor color #f #f)) 1 2 'red)) "
            + "((record-mutator point 0) p 9) ((record-accessor point 0) p)"));
        error("assertion",TYPES+"(record-mutator point 1)");
        error("assertion",TYPES+"(record-accessor point 2)");
        error("assertion",TYPES+"((record-accessor point 0) 1)");
    }
    @Test void nongenerativeIdentitiesAreCompatibleOrRejected() {
        assertEquals("(#t #f #t stable #(x))",eval(
            "(define a (make-record-type-descriptor 'a #f 'stable #f #f '#((mutable x)))) "
            + "(define b (make-record-type-descriptor 'another-name #f 'stable #f #f '#((mutable x)))) "
            + "(list (eq? a b) (record-type-generative? a) (record-type-generative? "
            + "(make-record-type-descriptor 'a #f #f #f #f '#())) (record-type-uid a) (record-type-field-names a))"));
        error("assertion","(make-record-type-descriptor 'a #f 'same #f #f '#((mutable x))) "
            + "(make-record-type-descriptor 'a #f 'same #f #f '#((immutable x)))");
        assertEquals("#f",eval("(eq? (make-record-type-descriptor 'a #f #f #f #f '#()) "
            + "(make-record-type-descriptor 'a #f #f #f #f '#()))"));
    }
    @Test void opacityIsInheritedButPredicatesAndAccessorsRemainUsable() {
        assertEquals("(#f #t 7 #t)",eval("(define base (make-record-type-descriptor 'base #f #f #f #t '#((immutable x)))) "
            + "(define child (make-record-type-descriptor 'child base #f #f #f '#())) "
            + "(define p ((record-constructor (make-record-constructor-descriptor child #f #f)) 7)) "
            + "(list (record? p) ((record-predicate base) p) ((record-accessor base 0) p) (record-type-opaque? child))"));
        error("assertion","(define t (make-record-type-descriptor 'hidden #f #f #f #t '#())) "
            + "(record-rtd ((record-constructor (make-record-constructor-descriptor t #f #f))))");
        error("assertion","(define t (make-record-type-descriptor 'sealed #f #f #t #f '#())) "
            + "(make-record-type-descriptor 'child t #f #f #f '#())");
    }
    @Test void customProtocolChainsTransformArgumentsAtEveryLevel() {
        assertEquals("(3 6 BLUE)",eval(TYPES
            + "(define pc (make-record-constructor-descriptor point #f (lambda (p) (lambda (x) (p x (* x 2)))))) "
            + "(define cc (make-record-constructor-descriptor color pc "
            + "(lambda (n) (lambda (x c) ((n (+ x 1)) (if c 'BLUE 'RED)))))) "
            + "(define p ((record-constructor cc) 2 #t)) "
            + "(list ((record-accessor point 0) p) ((record-accessor point 1) p) ((record-accessor color 0) p))"));
        assertEquals("(10 20 red)",eval(TYPES
            +"(define cc (make-record-constructor-descriptor color #f "
            +"(lambda (n) (lambda (v) ((n v (* v 2)) 'red))))) "
            +"(define r ((record-constructor cc) 10)) "
            +"(list ((record-accessor point 0) r) ((record-accessor point 1) r) ((record-accessor color 0) r))"));
        error("assertion",TYPES+"(define pc (make-record-constructor-descriptor point #f (lambda (p) p))) "
            + "(make-record-constructor-descriptor color pc #f)");
        assertEquals("#t",eval(TYPES+"(guard (c ((assertion-violation? c) #t)) "
            + "(record-constructor (make-record-constructor-descriptor point #f (lambda (p) 3))))"));
    }
    @Test void protocolCallbacksRetainContinuationAndExceptionSemantics() {
        assertEquals("(7 #t (in out))",eval(
            "(define t (make-record-type-descriptor 't #f #f #f #f '#((immutable x)))) "
            + "(define events '()) (define p "
            + "(call/cc (lambda (escape) (record-constructor (make-record-constructor-descriptor t #f "
            + "(lambda (p) (dynamic-wind (lambda () (set! events (cons 'in events))) "
            + "(lambda () (escape (p 7))) (lambda () (set! events (cons 'out events)))))))))) "
            + "(list ((record-accessor t 0) p) "
            + "(guard (c ((assertion-violation? c) #t)) (record-mutator t 0)) (reverse events))"));
    }
    @Test void syntacticRecordsProvideDefaultAndExplicitNames() {
        assertEquals("(#t #t 9 2 #(x y) #t)",eval(
            "(define-record-type point (fields (mutable x) y)) "
            + "(define-record-type (colored new-colored colored?) (parent point) (fields (immutable color get-color))) "
            + "(define p (new-colored 1 2 'red)) (point-x-set! p 9) "
            + "(list (point? p) (colored? p) (point-x p) (point-y p) "
            + "(record-type-field-names (record-type-descriptor point)) "
            + "(eq? (record-rtd p) (record-type-descriptor colored)))"));
        assertEquals("3",eval("(define-record-type point (fields x y)) "
            + "(define-record-type color (parent point) (fields c) "
            + "(protocol (lambda (n) (lambda (x) ((n x x) 'red))))) (point-y (make-color 3))"));
        error("syntax","(define-record-type bad (sealed #t) (sealed #f))");
        error("syntax","(define-record-type bad (fields (mutable x get)))");
        error("syntax","(define-record-type bad (fields x) (parent bad))");
        error("syntax","(define-record-type bad (fields) (unknown #t))");
    }
    @Test void localSyntacticRecordsAreGenerativeAndRespectScope() {
        assertEquals("(#f #t 4)",eval(
            "(define (fresh predicate?) (define-record-type item (fields x)) (if predicate? item? (make-item 4))) "
            + "(define (shared predicate?) (define-record-type item (nongenerative) (fields x)) "
            + "(if predicate? item? (make-item 4))) "
            + "(list ((fresh #t) (fresh #f)) ((shared #t) (shared #f)) "
            + "(let () (define-record-type item (fields x)) (item-x (make-item 4))))"));
        error("compile","(let () (define-record-type item (fields x)) (make-item 1)) (make-item 2)");
        error("compile","(define-record-type item) (let ((item 1)) (record-type-descriptor item))");
    }
    @Test void recordNamesAndDescriptorsSurviveLibraryExportsAndRenaming() {
        String source = "(library (shapes) (export point make-point point-x) "
            + "(import (rnrs base) (rnrs records syntactic)) (define-record-type point (fields x))) "
            + "(import (rnrs base) (rnrs records syntactic) (rnrs records inspection) "
            + "(rename (shapes) (point imported-point))) "
            + "(define-record-type child (parent imported-point) (fields y)) "
            + "(list (point-x (make-child 7 8)) (record-type-name (record-type-descriptor imported-point)))";
        assertEquals("(7 point)",new Engine().evaluate("record-library.ss",source).value.toString());
        String renamed = "(import (rnrs base) (prefix (rnrs records syntactic) rec:)) "
            + "(rec:define-record-type point (rec:fields (rec:mutable x))) "
            + "(define p (make-point 1)) (point-x-set! p 3) (point-x p)";
        assertEquals("3",new Engine().evaluate("renamed-record.ss",renamed).value.toString());
    }
    @Test void syntacticDescriptorsUseAnIndependentRegistryForEveryEvaluation() {
        Engine engine = new Engine();
        String source = IMPORT+"(define-record-type item (nongenerative same-id) (fields x)) "
            + "(record-type-descriptor item)";
        Value first = engine.evaluate("first",source).value, second = engine.evaluate("second",source).value;
        assertNotSame(first,second);
        assertEquals("#<record-type>",first.toString());
    }
    @Test void parentRtdAndThreeLevelProtocolsComposeThroughTheVm() {
        assertEquals("(1 2 3)",eval("(define-record-type base (fields a)) "
            + "(define-record-type middle (parent-rtd (record-type-descriptor base) (record-constructor-descriptor base)) (fields b)) "
            + "(define-record-type leaf (parent middle) (fields c)) "
            + "(define item (make-leaf 1 2 3)) (list (base-a item) (middle-b item) (leaf-c item))"));
        assertEquals("(3 4 5)",eval("(define-record-type base (fields a) (protocol (lambda (p) (lambda (a) (p (+ a 1)))))) "
            + "(define-record-type middle (parent base) (fields b) (protocol (lambda (n) (lambda (a b) ((n a) (+ b 1)))))) "
            + "(define-record-type leaf (parent middle) (fields c) (protocol (lambda (n) (lambda (a b c) ((n a b) (+ c 1)))))) "
            + "(define item (make-leaf 2 3 4)) (list (base-a item) (middle-b item) (leaf-c item))"));
    }
    @Test void recordNamesAreNotRecursivelyVisibleInTheirOwnInitializers() {
        error("compile","(define-record-type item (fields x) "
            + "(protocol (lambda (p) (lambda () (p (record-type-descriptor item)))))) (make-item)");
        assertEquals("(#t #f)",eval("(define-record-type item (sealed #t)) "
            + "(let () (define-record-type item (fields x) "
            + "(protocol (lambda (p) (lambda () (p (record-type-sealed? (record-type-descriptor item))))))) "
            + "(list (item-x (make-item)) (record-type-sealed? (record-type-descriptor item))))"));
        assertEquals("(#f #t #t)",eval("(define-record-type hidden (opaque #t) (sealed #t)) "
            + "(list (record? (make-hidden)) (hidden? (make-hidden)) (record-type-sealed? (record-type-descriptor hidden)))"));
    }
}
