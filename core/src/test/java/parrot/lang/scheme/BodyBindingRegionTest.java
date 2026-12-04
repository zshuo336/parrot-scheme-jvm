package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BodyBindingRegionTest {
    private Engine.Result run(String source) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("body-region.ss", "(import (rnrs)) " + source);
        }
    }
    private String eval(String source) { return Engine.write(run(source).value); }

    @Test void internalVariablesAndProceduresShadowFixedAndRestFormals() {
        assertEquals("(42 43 44 45)", eval("(list "
            + "((lambda (x) (define x 42) x) 1) "
            + "((lambda x (define x 43) x) 1 2) "
            + "((lambda (a . x) (define x 44) x) 1 2) "
            + "(let ((x 1)) (define (x) 45) (x)))"));
    }
    @Test void internalSyntaxShadowsFormalsAndRetainsTheOuterTransformerEnvironment() {
        assertEquals("(42 43 44)", eval("(list "
            + "(let ((x 1)) (define-syntax x (syntax-rules () ((_) 42))) (x)) "
            + "(let ((x 1)) (let-syntax ((def (syntax-rules () ((_ name) (define name 43))))) "
            + "(def x)) x) "
            + "(let ((x 1)) (define-syntax x (lambda (stx) #'44)) x))"));
    }
    @Test void bodyDefinitionsHaveTheWholeBodyRegionAndSequentialInitialization() {
        assertEquals("(42 43)", eval("((lambda (x y) (define (get) x) "
            + "(define x 42) (define y (+ (get) 1)) (list (get) y)) 1 2)"));
        Source.Error failure = assertThrows(Source.Error.class,
            () -> run("((lambda (x) (define x x) x) 7)"));
        assertEquals("uninitialized", failure.code);
    }
    @Test void assigningAnInternalBindingDoesNotModifyACapturedFormal() {
        assertEquals("(7 42)", eval("((lambda (x) ((lambda (outer) "
            + "(define x 1) (set! x 42) (list (outer) x)) (lambda () x))) 7)"));
    }
    @Test void caseLambdaAndMultipleValueBodiesHaveIndependentDefinitionRegions() {
        assertEquals("(41 42 43)", eval("(list "
            + "((case-lambda ((x) (define x 41) x)) 1) "
            + "(let-values (((x y) (values 1 2))) (define x 42) x) "
            + "(let*-values (((x) 1)) (define x 43) x))"));
    }
    @Test void allSevenStandardBodyFormsHaveRegionsInsideTheirBindings() {
        for (String bindings : java.util.List.of("let", "let*", "letrec", "letrec*")) {
            assertEquals("42", eval("(" + bindings + " ((x 7)) (define x 42) x)"), bindings);
            assertEquals("(7 42)", eval("(" + bindings + " ((x 7) (outer (lambda () 7))) "
                + "(define x 42) (list (outer) x))"), bindings);
        }
        assertEquals("(42 43)", eval("(list (let-values (((x) 7)) (define x 42) x) "
            + "(let*-values (((x) 7)) (define x 43) x))"));
    }
    @Test void syntacticRecordAndEnumerationDefinitionsCanShadowFormals() {
        assertEquals("(42 red)", eval("(list (let ((item #f)) (define-record-type item (fields value)) "
            + "(item-value (make-item 42))) (let ((color #f)) "
            + "(define-enumeration color (red blue) colors) (color red)))"));
    }
    @Test void newBodyRegionPreservesTailCallsAndAllReturnedValues() {
        Engine.Result result = run("(let loop ((n 10000) (remaining 10000)) (define n (- remaining 1)) "
            + "(if (= n 0) (values 42 43) (loop n n)))");
        assertEquals("(42 43)", Engine.write(Value.list(result.values, false)));
        assertTrue(result.maxFrames <= 2, "Body scope must not accumulate return frames");
    }
    @Test void duplicatesWithinEachRegionStillFail() {
        for (String source : java.util.List.of(
                "(lambda (x x) x)", "(lambda (x . x) x)",
                "(lambda (x) (define x 1) (define x 2) x)",
                "(lambda (x) (define-syntax x (syntax-rules () ((_) 1))) (define x 2) x)",
                "(lambda (x) 1 (define x 2) x)")) {
            assertEquals("compile", assertThrows(Source.Error.class, () -> run(source)).code, source);
        }
    }
}
