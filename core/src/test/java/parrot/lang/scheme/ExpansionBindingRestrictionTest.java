package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExpansionBindingRestrictionTest {
    private String eval(String source) {
        try (Engine engine = new Engine()) {
            return Engine.write(engine.evaluate("expansion-bindings.ss", "(import (rnrs)) " + source).value);
        }
    }
    private void violation(String source, String name) {
        Source.Error error = assertThrows(Source.Error.class, () -> eval(source), source);
        assertEquals("syntax", error.code, source);
        assertTrue(error.getMessage().contains("already used during expansion: " + name), error.getMessage());
    }
    @Test void definitionCannotRebindItsOwnUndeferredKeyword() {
        violation("(let () (define define 17) (list define))", "define");
        violation("(let () (define-syntax define-syntax (syntax-rules () ((_) 42))) 42)", "define-syntax");
    }
    @Test void laterDefinitionCannotRebindAUsedDefinitionMacro() {
        violation("(let-syntax ((def0 (syntax-rules () ((_ x) (define x 0))))) "
            + "(let ((z 3)) (def0 z) (define def0 list) (list z)))", "def0");
    }
    @Test void transformerFreeReferencesProtectTheDefinitionRegion() {
        violation("(let () (define-syntax foo (lambda (e) (+ 1 2))) (define + 2) (foo))", "+");
        violation("(let () (define-syntax m (lambda (e) (syntax 42))) (define lambda list) (m))", "lambda");
    }
    @Test void deferredVariableInitializersMayUseNewBindings() {
        assertEquals("(5 5)", eval("(let ((x 5)) (define lambda list) (lambda x x))"));
        assertEquals("42", eval("(let () (define (get) (later)) "
            + "(define-syntax later (syntax-rules () ((_) 42))) (get))"));
    }
    @Test void shadowingBeforeMacroUseIsLegal() {
        assertEquals("(3)", eval("(let-syntax ((def0 (syntax-rules () ((_ x) (define x 0))))) "
            + "(let ((z 3)) (define def0 list) (def0 z) (list z)))"));
    }
    @Test void transformerLocalShadowDoesNotProtectTheOuterName() {
        assertEquals("-1", eval("(let () (define-syntax foo (lambda (e) (let ((+ -)) (+ 1 2)))) "
            + "(define + 2) (foo))"));
    }
    @Test void templatesKeepReferencesDeferredUntilTheirUse() {
        for (String transformer : java.util.List.of("(syntax-rules () ((_) (later)))",
                "(lambda (e) (syntax (later)))", "(identifier-syntax (later))"))
            assertEquals("42", eval("(let () (define-syntax m " + transformer + ") "
                + "(define (later) 42) " + (transformer.startsWith("(identifier") ? "m" : "(m)") + ")"));
    }
    @Test void hygienicIntroductionsDoNotCollideBySpelling() {
        assertEquals("42", eval("(let-syntax ((def (syntax-rules () ((_ name) "
            + "(begin (define hidden 1) (define name 42)))))) "
            + "(let () (def x) (define hidden 2) x))"));
        assertEquals("(0 42)", eval("(let-syntax ((def (syntax-rules () ((_ name) (define name 0))))) "
            + "(let () (def x) (define-syntax local (syntax-rules () ((_ def) "
            + "(let () (define def 42) def)))) (list x (local def))))"));
    }
    @Test void splicedDefinitionSyntaxAlsoKeepsBindingDependencies() {
        violation("(let () (begin (define x 1)) (define begin list) x)", "begin");
        violation("(let () (define-syntax m (syntax-rules () ((_) 42))) "
            + "(define syntax-rules list) (m))", "syntax-rules");
    }
    @Test void freeIdentifierComparisonUsesTheNearestVariableOrKeywordBinding() {
        assertEquals("(#t #f)", eval("(let-syntax ((same? (lambda (stx) (syntax-case stx () "
            + "((_ id) (if (free-identifier=? #'id #'lambda) #'#t #'#f)))))) "
            + "(list (same? lambda) (let () (define-syntax lambda "
            + "(syntax-rules () ((_ x) x))) (same? lambda))))"));
        assertEquals("#f", eval("(let ((x 1)) (let-syntax ((same? (lambda (stx) "
            + "(syntax-case stx () ((_ id) (if (free-identifier=? #'id #'x) #'#t #'#f)))))) "
            + "(let () (define-syntax x (syntax-rules () ((_) 42))) (same? x))))"));
    }
    @Test void rejectedCompilationDoesNotPolluteLaterEvaluations() {
        try (Engine engine = new Engine()) {
            assertThrows(Source.Error.class, () -> engine.evaluate("bad.ss", "(import (rnrs)) "
                + "(let () (define define 17) (list define))"));
            assertEquals("42", Engine.write(engine.evaluate("good.ss", "(import (rnrs)) (+ 40 2)").value));
        }
    }
    @Test void bindingComparisonsDuringDefinitionExpansionAreUndeferred() {
        violation("(let () (define-syntax def (syntax-rules (lit) "
            + "((_ lit) (define x 1)) ((_ other) (define x 2)))) "
            + "(def lit) (define lit 42) 0)", "lit");
        violation("(let () (define-syntax def (lambda (stx) (syntax-case stx () "
            + "((_ name) (if (free-identifier=? #'name #'+) #'(define x 1) #'(define x 2)))))) "
            + "(def +) (define + 42) 0)", "+");
    }
    @Test void recordAndEnumerationBindingsCannotReplaceUsedKeywords() {
        violation("(let-syntax ((def (syntax-rules () ((_ x) (define x 1))))) "
            + "(let () (def x) (define-record-type def (fields)) x))", "def");
        violation("(let-syntax ((def (syntax-rules () ((_ x) (define x 1))))) "
            + "(let () (def x) (define-enumeration def (red) colors) x))", "def");
        violation("(let () (define-record-type item (fields)) (define fields list) 42)", "fields");
    }
}
