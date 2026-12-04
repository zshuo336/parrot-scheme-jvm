package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MacroLiteralIdentityTest {
    private String eval(String source) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("macro-literal-identity.ss", "(import (rnrs)) " + source).value.toString();
        }
    }
    @Test void repeatedLiteralEntriesAreLegalInBothRulesPaths() {
        for (String wrapper : new String[]{"%s", "(let () %s)"}) {
            assertEquals("(yes no)", eval("(define-syntax m " + String.format(wrapper,
                "(syntax-rules (tag tag) ((_ tag) 'yes) ((_ x) 'no))")
                + ") (list (m tag) (m other))"));
        }
    }
    @Test void repeatedLiteralEntriesAreLegalInSyntaxCaseAndEmptyClauses() {
        assertEquals("(yes no)", eval("(list (syntax-case #'tag (tag tag) (tag 'yes) (_ 'no)) "
            + "(syntax-case #'other (tag tag) (tag 'yes) (_ 'no)))"));
        assertEquals("#t", eval("(guard (c ((syntax-violation? c) #t)) (syntax-case #'tag (tag tag)))"));
    }
    @Test void generatedRulesDistinguishPatternVariablesFromSameNamedLiterals() {
        for (String wrapper : new String[]{"%s", "(let () %s)"}) {
            String inner = String.format(wrapper, "(syntax-rules (x) ((_ p) 'variable) ((_ x) 'literal))");
            assertEquals("(variable variable)", eval("(let ((x 1)) (let-syntax ((make (syntax-rules () "
                + "((_ p) (let-syntax ((m " + inner + ")) (list (m 9) (m x))))))) "
                + "(let ((x 2)) (make x))))"));
        }
    }
    @Test void generatedSyntaxCaseUsesMarksToRecognizeLiteralMembership() {
        assertEquals("variable", eval("(let ((x 1)) (let-syntax ((make (syntax-rules () "
            + "((_ p) (syntax-case #'9 (x) (p 'variable) (_ 'other)))))) (let ((x 2)) (make x))))"));
    }
    @Test void sameNamedLiteralsWithDifferentMarksCanCoexist() {
        assertEquals("other", eval("(let ((x 1)) (let-syntax ((make (syntax-rules () "
            + "((_ p) (syntax-case #'9 (x p) (p 'variable) (_ 'other)))))) (let ((x 2)) (make x))))"));
        for (String wrapper : new String[]{"%s", "(let () %s)"}) {
            String inner = String.format(wrapper, "(syntax-rules (x p) ((_ p) 'input) ((_ x) 'introduced) ((_ y) 'other))");
            assertEquals("(input introduced other)", eval("(let ((x 1)) (let-syntax ((make (syntax-rules () "
                + "((_ p) (let-syntax ((m " + inner + ")) (list (m p) (m x) (m 9))))))) "
                + "(let ((x 2)) (make x))))"));
        }
    }
    @Test void literalMembershipDoesNotUseImportAliasBindingEquality() {
        try (Engine engine = new Engine()) {
            assertEquals("variable", engine.evaluate("alias-literal.ss", "(import (rnrs) "
                + "(rename (only (rnrs) car) (car first))) "
                + "(syntax-case #'unknown (first) (car 'variable) (_ 'literal))").value.toString());
        }
    }
    @Test void matchedLiteralsStillCompareTheUseSiteLexicalBinding() {
        assertEquals("(yes no)", eval("(let ((tag 1)) (let-syntax ((m (syntax-rules (tag tag) "
            + "((_ tag) 'yes) ((_ x) 'no)))) (list (m tag) (let ((tag 2)) (m tag)))))"));
        assertEquals("(yes no)", eval("(let ((tag 1)) (let ((original #'tag)) "
            + "(list (syntax-case original (tag tag) (tag 'yes) (_ 'no)) "
            + "(let ((tag 2)) (syntax-case original (tag tag) (tag 'yes) (_ 'no))))))"));
    }
    @Test void auxiliaryAndNonIdentifierLiteralsRemainSyntaxViolations() {
        for (String literals : new String[]{"(_)", "(...)", "(1)"}) {
            assertEquals("syntax", assertThrows(Source.Error.class,
                () -> eval("(define-syntax m (syntax-rules " + literals + " ((_ x) x))) (m 1)")).code);
            assertEquals("syntax", assertThrows(Source.Error.class,
                () -> eval("(syntax-case #'x " + literals + " (_ 1))")).code);
        }
    }
}
