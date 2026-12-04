package parrot.lang.scheme;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RetainedInputHygieneTest {
    private static String macro(String output) {
        return "(define-syntax m (let ((saved #f)) (lambda (stx) (syntax-case stx () "
            + "((_ id) (if saved (with-syntax ((old saved)) #'" + output + ") "
            + "(begin (set! saved #'id) #'0))))))) ";
    }
    private static String eval(String source) {
        try (Engine engine = new Engine()) {
            return Engine.write(engine.evaluate("retained-input.ss", "(import (rnrs)) " + source).value);
        }
    }
    private static String twice(String output) {
        return "(let ((x 99)) " + macro(output) + "(m x) (m x))";
    }
    @Test void savedBindingCapturesCurrentInputAfterAntimarkCancellation() {
        assertEquals("42", eval(twice("(let ((old 42)) id)")));
    }
    @Test void savedReferenceIsCapturedByCurrentInputBinding() {
        assertEquals("42", eval(twice("(let ((id 42)) old)")));
    }
    @Test void retainedFreeReferenceKeepsItsEarlierLexicalSubstitution() {
        assertEquals("42", eval("(let ((x 42)) " + macro("old")
            + "(m x) (let ((x 99)) (m x)))"));
    }
    @Test void newlyInsertedBindingOverridesBothEarlierLexicalSubstitutions() {
        assertEquals("42", eval("(let ((x 10)) " + macro("(let ((id 42)) old)")
            + "(m x) (let ((x 99)) (m x)))"));
    }
    @Test void retainedBindingsAlsoCaptureSyntaxDefinitions() {
        assertEquals("42", eval(twice("(let-syntax ((old (identifier-syntax 42))) id)")));
        assertEquals("42", eval(twice("(let () (define-syntax old (identifier-syntax 42)) id)")));
    }
    @Test void retainedBindingsAlsoCapturePatternVariables() {
        assertEquals("42", eval("(syntax->datum " + twice("(with-syntax ((old #'42)) #'id)") + ")"));
    }
    @Test void retainedContextsRemainAvailableToDatumToSyntaxWithAnotherName() {
        String source = "(define-syntax m (let ((saved #f)) (lambda (stx) (syntax-case stx () "
            + "((_ id) (if saved (with-syntax ((old (datum->syntax saved 'y))) "
            + "(with-syntax ((current (datum->syntax #'id 'y))) #'(let ((old 42)) current))) "
            + "(begin (set! saved #'id) #'0))))))) ";
        assertEquals("42", eval("(let ((y 99)) " + source + "(m x) (m x))"));
    }
    @Test void distinctIntroductionMarksAreNeverMerged() {
        assertEquals("99", eval("(let ((x 99)) " + macro("(let ((old 42)) id)")
            + "(define-syntax introduce (syntax-rules () ((_) (m x)))) (m x) (introduce))"));
    }
    @Test void retainedInputsKeepExistingMarksWhenTheirOuterMacroIntroducesThem() {
        assertEquals("42", eval("(define-syntax introduce (syntax-rules () ((_) "
            + "(let ((x 99)) " + macro("(let ((old 42)) id)") + "(m x) (m x))))) (introduce)"));
    }
    @Test void savedFreeSyntaxKeepsItsEarlierSubstitution() {
        assertEquals("42", eval("(let-syntax ((x (identifier-syntax 42))) (let () " + macro("old")
            + "(m x) (let-syntax ((x (identifier-syntax 99))) (m x))))"));
    }
    @Test void savedRecordNamesKeepTheirEarlierDescriptor() {
        assertEquals("#t", eval("(let () (define-record-type (x make-x x?) (fields)) "
            + macro("(record-type-descriptor old)") + "(m x) "
            + "(let ((original (record-type-descriptor x))) "
            + "(let () (define-record-type (x make-y y?) (fields)) (eq? original (m x)))))"));
    }
    @Test void insertedRecordDefinitionCapturesTheEquivalentCurrentName() {
        assertEquals("#t", eval(twice("(let () (define-record-type (old make-r r?) (fields)) "
            + "(eq? (record-type-descriptor old) (record-type-descriptor id)))")));
    }
    @Test void savedAssignmentModifiesItsEarlierCellOnly() {
        assertEquals("(42 99)", eval("(let ((x 1)) " + macro("(set! old 42)") + "(m x) "
            + "(let ((get (lambda () x))) (let ((x 99)) (m x) (list (get) x))))"));
    }
    @Test void aLaterMacroCanRenameThePreservedContextWithoutLosingItsSubstitutions() {
        assertEquals("42", eval("(let ((y 42)) " + macro("(rename old)")
            + "(define-syntax rename (lambda (stx) (syntax-case stx () "
            + "((_ template) (datum->syntax #'template 'y))))) (m x) (let ((y 99)) (m x)))"));
        assertEquals("1", eval("(let ((y 1)) " + macro("(let-syntax ((y (identifier-syntax 42))) (rename old))")
            + "(define-syntax rename (lambda (stx) (syntax-case stx () "
            + "((_ template) (datum->syntax #'template 'y))))) (m x) (let ((y 99)) (m x)))"));
    }
    @Test void libraryTransformerAndEvalShareRetainedInputState() {
        String library = "(library (retained inputs) (export m) (import (rnrs)) "
            + macro("(let ((old 42)) id)") + ")";
        try (Engine engine = new Engine(text -> {}, Map.of("retained.sls", library))) {
            assertEquals("42", Engine.write(engine.evaluate("retained-client.ss",
                "(import (rnrs) (rnrs eval) (retained inputs)) (m x) "
                + "(eval '(m x) (environment '(rnrs) '(retained inputs)))").value));
        }
    }
    @Test void retainedNamesCannotRedefineImportedBindingsInAnyDeclarationShape() {
        for (String declaration : new String[]{"(define old 42)", "(define (old) 42)",
                "(define-syntax old (identifier-syntax 42))",
                "(define-record-type (old make-r r?) (fields))",
                "(define-enumeration old (red) colors)"}) {
            Source.Error error=assertThrows(Source.Error.class,
                () -> eval(macro("(begin " + declaration + ")") + "(m list) (m list)"),declaration);
            assertTrue(error.code.equals("compile") || error.code.equals("syntax"),declaration);
        }
    }
}
