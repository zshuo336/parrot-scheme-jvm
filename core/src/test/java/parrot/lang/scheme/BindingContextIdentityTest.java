package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BindingContextIdentityTest {
    private String maker(String expression) {
        return "(define-syntax build (lambda (stx) (let-syntax ((x (identifier-syntax 1))) "
            +"(let ((outer #'x)) (let-syntax ((x (identifier-syntax 2))) "
            +"(with-syntax ((p outer) (q #'x)) #'(... "+expression+"))))))) ";
    }
    private String generated(String expression) { return "(let () "+maker(expression)+"(build))"; }
    private Engine.Result run(String source) {
        try(Engine engine=new Engine()) {
            return engine.evaluate("binding-context.ss","(import (rnrs) (rnrs eval)) "+source);
        }
    }
    private String eval(String source) { return run(source).value.toString(); }
    private void invalid(String expression) {
        assertEquals("#t",eval("(guard (c ((syntax-violation? c) #t) (else #f)) "
            +"(eval '"+generated(expression)+" (environment '(rnrs))) #f)"),expression);
    }
    @Test void lambdaFixedRestAndCaseLambdaFormalsCaptureEquivalentReferences() {
        for(String expression:List.of("((lambda (p) q) 42)","((lambda p (car q)) 42)",
                "((lambda (first . p) (car q)) 0 42)","((case-lambda ((p) q)) 42)"))
            assertEquals("42",eval(generated(expression)),expression);
    }
    @Test void allOrdinaryBindingFormsAndNamedLetUseTheNewRegion() {
        for(String kind:List.of("let","let*","letrec","letrec*"))
            assertEquals("42",eval(generated("("+kind+" ((p 42)) q)")),kind);
        assertEquals("42",eval(generated("(let loop ((p 42)) q)")));
        assertEquals("42",eval(generated("(do ((p 42)) (#t q))")));
    }
    @Test void multipleValueBindingsCaptureFixedAndRestReferences() {
        for(String kind:List.of("let-values","let*-values")) {
            assertEquals("42",eval(generated("("+kind+" (((p) (values 42))) q)")),kind);
            assertEquals("(42 43)",eval(generated("("+kind+" ((p (values 42 43))) q)")),kind);
        }
    }
    @Test void referencesAssignmentAndFreeIdentityUseOneActualCell() {
        assertEquals("(42 42 #t 42)",eval(generated("(let ((p 40)) (let ((get (lambda () q))) "
            +"(set! q 42) (list p q (free-identifier=? #'p #'q) (get))))")));
        assertEquals("(40 42)",eval(generated("(let ((p 40)) (let ((outer (lambda () q))) "
            +"(let ((p 41)) (set! q 42) (list (outer) q))))")));
    }
    @Test void internalVariableProcedureAndSyntaxDefinitionsCaptureEquivalentReferences() {
        for(String expression:List.of("(let () (define p 42) q)",
                "(let () (define (p n) (+ n 2)) (q 40))",
                "(let () (define-syntax p (identifier-syntax 42)) q)",
                "(let ((p 1)) (define p 42) q)"))
            assertEquals("42",eval(generated(expression)),expression);
    }
    @Test void topLevelVariableAndSyntaxDefinitionsUseTheWholeProgramRegion() {
        assertEquals("42",eval(maker("(begin (define p 42) q)")+"(build)"));
        assertEquals("42",eval(maker("(begin (define-syntax p (identifier-syntax 42)) q)")+"(build)"));
    }
    @Test void localSyntaxUsesBoundIdentityAndDoesNotLeakToSiblingForms() {
        assertEquals("(42 43)",eval(generated("(list (let-syntax ((p (identifier-syntax 42))) q) "
            +"(let-syntax ((q (identifier-syntax 43))) p))")));
        assertEquals("42",eval(generated("(letrec-syntax ((p (syntax-rules () "
            +"((_ 0) 42) ((_ n) (q 0))))) (q 1))")));
        assertEquals("(42 7)",eval(generated("(let ((p 7)) "
            +"(list (let-syntax ((p (identifier-syntax 42))) q) q))")));
        assertEquals("42",eval(generated("(let-syntax ((p (identifier-syntax 7))) (let ((q 42)) p))")));
    }
    @Test void duplicateDeclarationsUseNamesAndMarksAcrossAllBindingShapes() {
        for(String expression:List.of("(lambda (p q) 0)","(lambda (p . q) 0)",
                "(case-lambda ((p q) 0))","(let ((p 1) (q 2)) 0)",
                "(letrec ((p 1) (q 2)) 0)","(letrec* ((p 1) (q 2)) 0)",
                "(do ((p 1) (q 2)) (#t 0))","(let-values (((p) 1) ((q) 2)) 0)",
                "(let*-values (((p q) (values 1 2))) 0)",
                "(let-syntax ((p (identifier-syntax 1)) (q (identifier-syntax 2))) 0)",
                "(letrec-syntax ((p (identifier-syntax 1)) (q (identifier-syntax 2))) 0)",
                "(let () (define p 1) (define q 2) 0)",
                "(let () (define-syntax p (identifier-syntax 1)) (define q 2) 0)",
                "(let () (define p 1) (define-syntax q (identifier-syntax 2)) 0)"))invalid(expression);
        assertEquals("42",eval(generated("(let* ((p 1) (q 42)) p)")));
        assertEquals("42",eval(generated("(let*-values (((p) 1) ((q) 42)) p)")));
    }
    @Test void differentIntroductionMarksRetainIndependentBindingsAndHygiene() {
        assertEquals("(1 2)",eval("(let-syntax ((make (syntax-rules () "
            +"((_ p) ((lambda (p x) (list p x)) 1 2))))) (make x))"));
        assertEquals("(40 42)",eval("(let ((x 40)) (let-syntax ((make (syntax-rules () "
            +"((_ p) (let ((x 42)) (list p x)))))) (make x)))"));
    }
    @Test void recordsAndEnumerationNamesUseTheSameDefinitionRegion() {
        assertEquals("#t",eval(generated("(let () (define-record-type (p make-p p?) (fields)) "
            +"(eq? (record-type-descriptor p) (record-type-descriptor q)))")));
        assertEquals("red",eval(generated("(let () (define-enumeration p (red blue) colors) (q red))")));
        invalid("(let () (define-record-type (p q p?) (fields)) 0)");
        invalid("(let () (define-enumeration p (red blue) q) 0)");
        invalid("(let () (define p 1) (define-enumeration q (red blue) colors) 0)");
    }
    @Test void libraryMacrosAndEvalKeepBindingMetadataAcrossPhases() {
        String library="(library (binding maker) (export build run) (import (rnrs)) "
            +maker("(let ((p 42)) q)")+"(define (run) (build)))";
        try(Engine engine=new Engine(text->{},Map.of("maker.sls",library))) {
            assertEquals("(42 42 42)",engine.evaluate("library-binding.ss",
                "(import (rnrs) (rnrs eval) (binding maker)) "
                +"(list (run) (build) (eval '(build) (environment '(rnrs) '(binding maker))))").value.toString());
        }
    }
    @Test void newRegionPreservesMultipleValuesAndProperTailCalls() {
        Engine.Result result=run(generated("(let loop ((p 10000)) "
            +"(if (= q 0) (values 42 43) (loop (- q 1))))"));
        assertEquals(List.of("42","43"),result.values.stream().map(Object::toString).collect(java.util.stream.Collectors.toList()));
        assertTrue(result.maxFrames<=2);
    }
}
