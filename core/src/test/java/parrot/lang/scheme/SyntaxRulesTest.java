package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SyntaxRulesTest {
    private String eval(String source) { return new Engine().evaluate("macros.ss", source).value.toString(); }
    private void error(String code, String source) { assertEquals(code, assertThrows(Source.Error.class, () -> eval(source)).code); }
    @Test void introducedBindingsCannotCaptureUseSiteVariables() {
        assertEquals("(2 1 99)", eval("(define-syntax swap! (syntax-rules () ((_ a b) (let ((temp a)) (set! a b) (set! b temp))))) "
            + "(let ((x 1) (y 2) (temp 99)) (swap! x y) (list x y temp))"));
    }
    @Test void introducedFreeReferencesUseTheirDefiningBindings() {
        assertEquals("(1 2)", eval("(define-syntax pair (syntax-rules () ((_ x y) (cons x (cons y '()))))) "
            + "(let ((cons #f)) (pair 1 2))"));
        assertEquals("10", eval("(let ((x 10)) (let-syntax ((read-x (syntax-rules () ((_) x)))) (let ((x 20)) (read-x))))"));
        assertEquals("3", eval("(let-syntax ((choose (syntax-rules () ((_ test a b) (if test a b))))) "
            + "(let ((if +)) (choose #t 3 unbound)))"));
    }
    @Test void literalIdentifiersCompareBindings() {
        assertEquals("(literal variable)", eval("(define-syntax classify (syntax-rules (else) ((_ else) 'literal) ((_ x) 'variable))) "
            + "(list (classify else) (let ((else 4)) (classify else)))"));
        assertEquals("different", eval("(let ((tag 1)) (let-syntax ((m (syntax-rules (tag) ((_ tag) 'same) ((_ x) 'different)))) (let ((tag 2)) (m tag))))"));
    }
    @Test void nestedAndEmptyRepetitionsPreserveDimensions() {
        assertEquals("((1 2) () (3))", eval("(define-syntax rows (syntax-rules () ((_ ((x ...) ...)) (list (list x ...) ...)))) "
            + "(rows ((1 2) () (3)))"));
        assertEquals("()", eval("(define-syntax rows (syntax-rules () ((_ ((x ...) ...)) (list (list x ...) ...)))) (rows ())"));
        assertEquals("(1 2 3)", eval("(define-syntax collect (syntax-rules () ((_ x ... last) (list x ... last)))) (collect 1 2 3)"));
        error("syntax", "(define-syntax bad (syntax-rules () ((_ (x ...) (y ...)) (list (cons x y) ...)))) (bad (1 2) (3))");
        error("syntax", "(define-syntax bad (syntax-rules () ((_ x ...) x))) (bad 1 2)");
    }
    @Test void vectorDottedPatternsAndQuotedTemplatesWork() {
        assertEquals("(1 (2 3))", eval("(define-syntax split (syntax-rules () ((_ (x . rest)) (list x 'rest)))) (split (1 2 3))"));
        assertEquals("(1 2)", eval("(define-syntax v (syntax-rules () ((_ #(x ...)) (list x ...)))) (v #(1 2))"));
        assertEquals("(hello world)", eval("(define-syntax q (syntax-rules () ((_ x) '(hello x)))) (q world)"));
    }
    @Test void consecutiveEllipsesFlattenRaggedDimensions() {
        assertEquals("(1 2 3 4 5)", eval("(define-syntax flatten (syntax-rules () "
            + "((_ ((x ...) ...)) (list x ... ...)))) (flatten ((1 2) () (3) (4 5)))"));
        assertEquals("()", eval("(define-syntax flatten (syntax-rules () "
            + "((_ ((x ...) ...)) (list x ... ...)))) (flatten ())"));
        String zip = "(define-syntax flatten (syntax-rules () "
            + "((_ ((y x ...) ...)) (list (list x 'y) ... ...)))) ";
        assertEquals("((1 a) (2 b) (3 a) (4 b))", eval(zip + "(flatten ((a 1 2) (b 3 4)))"));
        error("syntax", zip + "(flatten ((a 1 2) (b 3)))");
        assertEquals("((1 a) (2 a) (3 b))", eval("(define-syntax flatten (syntax-rules () "
            + "((_ ((y x ...) ...)) (append (let ((tag 'y)) (list (list x tag) ...)) ...)))) "
            + "(flatten ((a 1 2) (b 3)))"));
        error("syntax", "(define-syntax bad (syntax-rules () ((_ x ...) (list x ... ...)))) (bad 1 2)");
    }
    @Test void escapedEllipsesGenerateOtherTransformers() {
        assertEquals("(1 2 3)", eval("(define-syntax define-list (syntax-rules () "
            + "((_ name) (define-syntax name (syntax-rules () ((_ x (... ...)) (list x (... ...)))))))) "
            + "(define-list gather) (gather 1 2 3)"));
        assertEquals("(a ... (... x))", eval("(define-syntax escaped (syntax-rules () "
            + "((_) (... '(a ... (... x)))))) (escaped)"));
        assertEquals("(1 2)", eval("(define-syntax escaped (syntax-rules () "
            + "((_ x) (... 'x)))) (escaped (1 2))"));
        error("syntax", "(define-syntax bad (syntax-rules () ((_) (... x y)))) (bad)");
    }
    @Test void localAndRecursiveTransformersRespectSyntaxScope() {
        assertEquals("(1 2 3)", eval("(letrec-syntax ((collect (syntax-rules () ((_ () acc) acc) "
            + "((_ (x rest ...) acc) (collect (rest ...) (append acc (list x))))))) (collect (1 2 3) '()))"));
        assertEquals("9", eval("((lambda () (define-syntax nine (syntax-rules () ((_) 9))) (nine)))"));
        assertEquals("4", eval("(define-syntax def (syntax-rules () ((_ name value) (define name value)))) "
            + "((lambda () (def x 4) x))"));
        error("unbound", "(let-syntax ((m (syntax-rules () ((_) 1)))) (m)) (m)");
    }
    @Test void maliciousTransformersAndMalformedRulesAreBounded() {
        error("restriction", "(define-syntax forever (syntax-rules () ((_ x) (forever x)))) (forever 1)");
        error("restriction", "(define-syntax forever (syntax-rules () ((_) (if #t (forever) 1)))) (forever)");
        error("syntax", "(define-syntax dup (syntax-rules () ((_ x x) x)))");
        error("syntax", "(define-syntax one (syntax-rules () ((_ x) x))) (one)");
    }
    @Test void internalDefinitionsShadowOuterLiteralBindingsBeforeExpansion() {
        assertEquals("different", eval("(let ((tag 1)) ((lambda () "
            + "(define-syntax m (syntax-rules (tag) ((_ tag) 'same) ((_ x) 'different))) "
            + "(define tag 2) (let ((tag 3)) (m tag)))))"));
    }
    @Test void importedTransformerAndAuxiliaryNamesCanBeRenamed() {
        assertEquals("(1 2 3)",eval("(import (rnrs base) (prefix (rnrs base) s:)) "
            + "(s:define-syntax collect (s:syntax-rules () ((s:_ x s:...) (s:list x s:...)))) (collect 1 2 3)"));
        assertEquals("(1 2)",eval("(import (except (rnrs base) _) (rename (only (rnrs base) _) (_ ignore))) "
            + "(define-syntax pick (syntax-rules () ((name ignore x ...) (list x ...)))) (pick unused 1 2)"));
        assertEquals("4",eval("(let ((_ 1)) (let-syntax ((m (syntax-rules () ((_ _) _)))) (m 4)))"));
    }
}
