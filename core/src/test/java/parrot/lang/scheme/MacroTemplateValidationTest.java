package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MacroTemplateValidationTest {
    private String eval(String text) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("template-validation.ss", "(import (rnrs)) " + text).value.toString();
        }
    }
    @Test void unusedRuleTemplatesAreCheckedInDirectAndProceduralTransformers() {
        for (String wrapper : new String[]{"%s", "(let () %s)"}) {
            for (String rule : new String[]{"((_ (x ...)) x)", "((_ x) '(fixed ...))",
                    "((_ x) ...)", "((_ x) (... x x))", "((_ (x ...)) '(x ... ...))"}) {
                String transformer = String.format(wrapper, "(syntax-rules () " + rule + ")");
                Source.Error failure = assertThrows(Source.Error.class,
                    () -> eval("(define-syntax m " + transformer + ") 'not-rejected"), transformer);
                assertEquals("syntax", failure.code);
                assertEquals("template-validation.ss", failure.span.name);
            }
        }
    }
    @Test void unselectedAndEmptyClausesCannotHideInvalidTemplateDimensions() {
        assertEquals("syntax", assertThrows(Source.Error.class, () -> eval("(define-syntax m (syntax-rules () "
            + "((_ (x ...)) x) ((_ x) 'ok))) (m 1)")).code);
        assertEquals("syntax", assertThrows(Source.Error.class, () -> eval("(define-syntax m (syntax-rules () "
            + "((_ (x ...)) '(x ... ...)))) (m ())")).code);
        assertEquals("syntax", assertThrows(Source.Error.class, () -> eval("(define-syntax m (syntax-rules () "
            + "((_ ((x ...) ...)) '((x ...) ... ...)))) (m ())")).code);
    }
    @Test void malformedTemplatesPreventAnyTopLevelOrLibraryExecution() {
        for (String source : new String[]{
                "(import (rnrs)) (display 'wrong) (define-syntax m (syntax-rules () ((_ (x ...)) x)))",
                "(library (bad-template) (export) (import (rnrs)) (define-syntax m "
                    + "(syntax-rules () ((_ (x ...)) x))) (display 'wrong)) (import (rnrs) (bad-template))"}) {
            StringBuilder output = new StringBuilder();
            try (Engine engine = new Engine(output::append)) {
                assertEquals("syntax", assertThrows(Source.Error.class,
                    () -> engine.evaluate("template-validation.ss", source)).code);
                assertEquals("", output.toString());
            }
        }
    }
    @Test void evalConvertsDefinitionTimeErrorsToCatchableSyntaxConditions() {
        try (Engine engine = new Engine()) {
            assertEquals("#t", engine.evaluate("template-eval.ss", "(import (rnrs) (rnrs eval)) "
                + "(guard (c ((syntax-violation? c) #t) (else #f)) "
                + "(eval '(let () (define-syntax m (syntax-rules () ((_ (x ...)) x))) 'wrong) "
                + "(environment '(rnrs))) #f)").value.toString());
        }
    }
    @Test void validNestedAndEmptyRepetitionsRemainLegal() {
        assertEquals("(() (1 2 3) (((1) (2 3)) ()))", eval("(define-syntax flatten "
            + "(syntax-rules () ((_ ((x ...) ...)) '(x ... ...)))) "
            + "(define-syntax nested (syntax-rules () ((_ ((x ...) ...)) '((x ...) ...)))) "
            + "(list (flatten ()) (flatten (() (1 2) () (3))) (list (nested ((1) (2 3))) (nested ())))"));
    }
    @Test void dottedRepetitionCannotMoveTheSuffixBeforeTheFinalCdr() {
        assertEquals("(miss 2 miss 2)", eval("(define-syntax m (syntax-rules (mark) "
            + "((_ (x ... mark . tail)) 'tail) ((_ other) 'miss))) "
            + "(define (match stx) (syntax-case stx (mark) "
            + "((x ... mark . tail) (syntax->datum #'tail)) (_ 'miss))) "
            + "(list (m (1 mark 2)) (m (1 mark . 2)) (match #'(1 mark 2)) (match #'(1 mark . 2)))"));
    }
    @Test void emptyRepeatedPrefixReturnsTheOriginalDottedTemplateTail() {
        for (String wrapper : new String[]{"%s", "(let () %s)"}) {
            String transformer = String.format(wrapper, "(syntax-rules () ((_ (x ...) tail) (x ... . tail)))");
            String program = "(define-syntax emit " + transformer + ") "
                + "(let ((v 42)) (list (emit () v) (emit () 7) (emit (+ 40) (2)) (emit () (+ 3 5))))";
            assertEquals("(42 7 42 8)", eval(program));
        }
    }
    @Test void proceduralTemplatesCanRenderHundredsOfCapturesPerDimension() {
        assertEquals("#t", eval("(define xs (do ((i 600 (- i 1)) (s '() (cons i s))) ((zero? i) s))) "
            + "(define groups (list xs '() (reverse xs))) "
            + "(syntax-case groups () (((x ...) ...) (equal? groups (syntax->datum #'((x ...) ...)))))"));
    }
    @Test void lowerRankVariablesCanBroadcastUnderControllingEllipses() {
        assertEquals("(((a 1) (a 2)) ())", eval("(define-syntax m "
            + "(syntax-rules () ((_ fixed (x ...)) '((fixed x) ...)))) (list (m a (1 2)) (m a ()))"));
        assertEquals("((a 1 9) (a 2 9))", eval("(define-syntax m (syntax-rules () "
            + "((_ fixed ((x ...) ...) tail) '((fixed x tail) ... ...)))) (m a ((1) () (2)) 9)"));
    }
    @Test void lowerRankRepetitionsConsumeInnerCoordinates() {
        String pattern = "((_ (x ...) ((y ...) ...)) '(((x y) ...) ...))";
        for (String format : new String[]{"%s", "(let () %s)"}) {
            String transformer = String.format(format, "(syntax-rules () " + pattern + ")");
            String definition = "(define-syntax zip " + transformer + ") ";
            assertEquals("(((a 1) (b 2)) ((a 3) (b 4)))",
                eval(definition + "(zip (a b) ((1 2) (3 4)))"));
            assertEquals("syntax", assertThrows(Source.Error.class,
                () -> eval(definition + "(zip (a b) ((1 2) (3)))")).code);
        }
    }
    @Test void innerSplicesAndEmptySequencesCanRepeatInEachOuterRow() {
        assertEquals("((a 1 2) (b 1 2))", eval(
            "(syntax-case #'(a b) () ((x ...) (syntax->datum #`((x #,@(list 1 2)) ...))))"));
        assertEquals("((a ()) (b ()))", eval(
            "(syntax-case #'((a b) ()) () (((x ...) (y ...)) (syntax->datum #'((x (y ...)) ...))))"));
    }
    @Test void ellipsisEscapesAndShadowedAuxiliariesRemainLegal() {
        assertEquals("(a ... ...)", eval("(define-syntax m (syntax-rules () "
            + "((_ x) '(... (x ... ...))))) (m a)"));
        assertEquals("7", eval("(let ((... 1)) (let-syntax ((m (syntax-rules () ((_ ...) ...)))) (m 7)))"));
    }
    @Test void inconsistentInputLengthsAreStillCheckedAtMacroUse() {
        assertEquals("unused", eval("(define-syntax m (syntax-rules () "
            + "((_ (x ...) (y ...)) '((x y) ...)))) 'unused"));
        assertEquals("syntax", assertThrows(Source.Error.class, () -> eval("(define-syntax m (syntax-rules () "
            + "((_ (x ...) (y ...)) '((x y) ...)))) (m (1 2) (3))")).code);
    }
}
