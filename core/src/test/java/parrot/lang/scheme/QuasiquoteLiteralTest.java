package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QuasiquoteLiteralTest {
    private Value eval(String source) { return new Engine().evaluate("qq-literal.ss",source).value; }
    private Value.Pair pair(Value value) { return assertInstanceOf(Value.Pair.class,value); }
    private void literalPair(Value value) {
        Value.Pair p = pair(value);
        assertFalse(p.mutable);
        assertThrows(IllegalArgumentException.class,() -> p.setCar(Value.FALSE));
        assertThrows(IllegalArgumentException.class,() -> p.setCdr(Value.NIL));
    }
    @Test void whollyStaticListsAndDottedTailsAreLiteral() {
        Value.Pair p = pair(eval("`((1 2) 3 . 4)"));
        literalPair(p); literalPair(p.car()); literalPair(p.cdr());
        assertEquals("((1 2) 3 . 4)",p.toString());
    }
    @Test void staticSubstructuresAndSuffixesRemainLiteralInDynamicLists() {
        Value.Pair p = pair(eval("(let ((x 3)) `((1 2) ,x 4 5))"));
        literalPair(p.car()); literalPair(pair(p.cdr()).cdr());
        assertEquals("((1 2) 3 4 5)",p.toString());
    }
    @Test void staticVectorsAndTheirChildrenAreLiteral() {
        Value.Vec v = assertInstanceOf(Value.Vec.class,eval("`#((1 2) #(3 4))"));
        assertFalse(v.mutable); literalPair(v.ref(0));
        assertFalse(assertInstanceOf(Value.Vec.class,v.ref(1)).mutable);
        assertThrows(IllegalArgumentException.class,() -> v.set(0,Value.FALSE));
    }
    @Test void dynamicVectorsKeepStaticElementsLiteral() {
        Value.Vec v = assertInstanceOf(Value.Vec.class,eval("(let ((x 3)) `#((1 2) ,x #(4 5)))"));
        literalPair(v.ref(0));
        assertFalse(assertInstanceOf(Value.Vec.class,v.ref(2)).mutable);
        assertEquals("#((1 2) 3 #(4 5))",v.toString());
    }
    @Test void inactiveNestedMarkersAndTheirOperandsAreLiteral() {
        Value.Pair p = pair(eval("`(quasiquote ((unquote x) (unquote-splicing y)))"));
        literalPair(p); literalPair(p.cdr());
        Value.Pair operands = pair(pair(p.cdr()).car());
        literalPair(operands); literalPair(operands.car()); literalPair(pair(operands.cdr()).car());
        assertEquals("(quasiquote ((unquote x) (unquote-splicing y)))",p.toString());
    }
    @Test void nestedActiveUnquotesStillExecuteAndProtectStaticSiblings() {
        Value.Pair p = pair(eval("(let ((x 7)) ``((a b) ,,x))"));
        Value.Pair body = pair(pair(p.cdr()).car());
        literalPair(body.car());
        assertEquals("(quasiquote ((a b) (unquote 7)))",p.toString());
    }
    @Test void markerResolutionHonorsRenamingAndLexicalShadowing() {
        literalPair(eval("(import (prefix (rnrs base) s:)) (s:quasiquote ((s:unquote) 1 2))"));
        Value.Pair p = pair(eval("(let ((unquote #f)) `((unquote 1 2)))"));
        literalPair(p); literalPair(p.car());
        assertEquals("((unquote 1 2))",p.toString());
    }
    @Test void macroIntroducedMarkersKeepDefinitionSiteBindings() {
        Value.Pair p = pair(eval("(define-syntax q (syntax-rules () ((_ x) `((a b) ,x)))) "
            + "(let ((quasiquote #f) (unquote #f) (cons #f)) (q 9))"));
        literalPair(p.car()); assertEquals("((a b) 9)",p.toString());
    }
    @Test void insertedMutableObjectsRetainIdentityAndMutability() {
        assertEquals("(#t #t (9 2) #(8 4))",eval("(import (rnrs) (rnrs mutable-pairs)) "
            + "(let* ((p (list 1 2)) (v (vector 3 4)) (q `(,p ,v)) (r `#(,p ,v))) "
            + "(set-car! p 9) (vector-set! v 0 8) "
            + "(list (eq? p (car q)) (eq? v (vector-ref r 1)) (car q) (vector-ref r 1)))").toString());
    }
    @Test void repeatedEvaluationKeepsDynamicValuesFreshAndStaticValuesProtected() {
        Value.Pair results = pair(eval("(define (f n) `((1 2) ,n 4)) (list (f 5) (f 6))"));
        Value.Pair first = pair(results.car());
        Value.Pair second = pair(pair(results.cdr()).car());
        literalPair(first.car()); literalPair(second.car());
        literalPair(pair(first.cdr()).cdr()); literalPair(pair(second.cdr()).cdr());
        assertEquals("((1 2) 5 4)",first.toString());
        assertEquals("((1 2) 6 4)",second.toString());
    }
    @Test void literalFoldingDoesNotHideMalformedMarkersOrMultipleValues() {
        for (String source : new String[] {"`(a (unquote 1 . 2))","`#(quasiquote)","`(a . (unquote 1 2))"})
            assertEquals("compile",assertThrows(Source.Error.class,() -> eval(source)).code);
        assertEquals("values",assertThrows(Source.Error.class,() -> eval("`(1 ,(values 2 3) 4)")).code);
    }
}
