package parrot.lang.scheme;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TopLevelProgramTest {
    private String eval(String source) {
        try (Engine engine = new Engine()) {
            return Engine.write(engine.evaluate("top-level.ss", "(import (rnrs)) " + source).value);
        }
    }
    @Test void variableDefinitionsAndExpressionsMayBeInterleavedInSourceOrder() {
        StringBuilder output = new StringBuilder();
        try (Engine engine = new Engine(output::append)) {
            Engine.Result result = engine.evaluate("top-level.ss", "(import (rnrs)) "
                + "(display 'a) (define x (begin (display 'b) 41)) "
                + "(display x) (define y (begin (display 'c) (+ x 1))) (list x y)");
            assertEquals("(41 42)", Engine.write(result.value));
            assertEquals("ab41c", output.toString());
        }
    }
    @Test void forwardReferencesKeepTheWholeProgramRegionAndUninitializedChecks() {
        assertEquals("42", eval("(define (get) later) 0 (define later 42) (get)"));
        assertEquals("uninitialized", assertThrows(Source.Error.class,
            () -> eval("later (define later 42) later")).code);
    }
    @Test void prematureAssignmentRaisesAtTheWriteAndLeavesTheVariableUninitialized() {
        String definitions = "(define events '()) "
            + "(define (write-early!) (set! later (begin (set! events (cons 'rhs events)) 9)) "
            + "  (set! events (cons 'leaked events))) "
            + "(define status (guard (c ((assertion-violation? c) 'caught)) (write-early!) 'accepted)) "
            + "(define later 42) "
            + "(define (observe) (set! later (+ 1 later)) (list status later events)) ";
        assertEquals("(caught 43 (rhs))", eval(definitions + "(observe)"));
        String library = "(library (sample) (export observe) (import (rnrs)) " + definitions + ")";
        try (Engine engine = new Engine(text -> {}, Map.of("sample.sls", library))) {
            assertEquals("(caught 43 (rhs))", Engine.write(engine.evaluate(
                "use.ss", "(import (rnrs) (sample)) (observe)").value));
        }
    }
    @Test void syntaxDefinitionsAndMacroGeneratedDefinitionsCanFollowExpressions() {
        assertEquals("(41 42 43)", eval("0 "
            + "(define-syntax def (syntax-rules () ((_ name value) (define name value)))) "
            + "(def x 41) x (begin (def y 42) y) "
            + "(let-syntax ((local (syntax-rules () ((_ name) (define name 43))))) (local z)) "
            + "(list x y z)"));
    }
    @Test void recordsConditionsAndEnumerationsCanFollowExpressions() {
        assertEquals("(42 red 43)", eval("0 (define-record-type item (fields value)) "
            + "(item-value (make-item 1)) (define-enumeration color (red blue) colors) "
            + "0 (define-condition-type &sample &condition make-sample sample? (value sample-value)) "
            + "(list (item-value (make-item 42)) (color red) (sample-value (make-sample 43)))"));
    }
    @Test void nonfinalExpressionsDiscardAnyValueCountAndFinalExpressionsPreserveIt() {
        try (Engine engine = new Engine()) {
            Engine.Result result = engine.evaluate("values.ss", "(import (rnrs)) "
                + "(values 1 2) (define answer 42) (values) (values answer 43)");
            assertEquals("(42 43)", Engine.write(Value.list(result.values, false)));
        }
        assertEquals("42", eval("0 (begin) (let-syntax ()) (letrec-syntax ()) 42"));
    }
    @Test void topLevelFlexibilityDoesNotPermitDuplicateOrImportedBindings() {
        for (String source : java.util.List.of("0 (define x 1) x (define x 2)",
                "0 (define + 1)", "0 (define-syntax + (syntax-rules () ((_) 42)))",
                "0 (define-syntax m (syntax-rules () ((_) 42))) 0 (define m 1)",
                "0 (+ 1 (define x 2))"))
            assertEquals("compile", assertThrows(Source.Error.class, () -> eval(source)).code, source);
    }
    @Test void libraryAndInternalBodiesStillRequireDefinitionsBeforeExpressions() {
        for (String body : java.util.List.of("0 (define x 42) x", "0 (begin (define x 42)) x",
                "0 (define-syntax m (syntax-rules () ((_) 42))) (m)",
                "0 (define-record-type item (fields value)) 42")) {
            assertEquals("compile", assertThrows(Source.Error.class, () -> eval("(let () " + body + ")")).code);
            String library = "(library (bad body) (export) (import (rnrs)) " + body + ")";
            try (Engine engine = new Engine(text -> {}, Map.of("bad.sls", library))) {
                assertEquals("compile", assertThrows(Source.Error.class,
                    () -> engine.evaluate("use.ss", "(import (bad body))")).code);
            }
        }
    }
    @Test void syntacticBindingsDefinedLaterRemainVisibleInEarlierProcedureBodies() {
        assertEquals("42", eval("(define (get) (answer)) 0 "
            + "(define-syntax answer (syntax-rules () ((_) 42))) (get)"));
    }
}
