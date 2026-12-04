package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CompilationInspectorTest {
    private CompilationInspector.Result inspect(String source) {
        return CompilationInspector.inspect("inspect.ss", source, Map.of(), ResourceLimits.DEFAULT, 100000, new AtomicBoolean());
    }
    @Test void recordsRealNestedExpansionsWithoutRunningProgramBody() {
        CompilationInspector.Result result = inspect("(import (rnrs)) "
            + "(define-syntax a (syntax-rules () ((_ x) (b x)))) "
            + "(define-syntax b (syntax-rules () ((_ x) (+ x 1)))) "
            + "(display \"must-not-run\") (a 41)");
        assertEquals(List.of("a", "b"), result.steps.stream().map(s -> s.keyword).collect(java.util.stream.Collectors.toList()));
        assertEquals("(a 41)", result.steps.get(0).input);
        assertEquals("(+ 41 1)", result.steps.get(1).output);
        assertEquals("", result.transformerOutput);
        assertFalse(result.truncated);
        assertEquals(Source.Identity.text("inspect.ss", "(import (rnrs)) "
            + "(define-syntax a (syntax-rules () ((_ x) (b x)))) "
            + "(define-syntax b (syntax-rules () ((_ x) (+ x 1)))) "
            + "(display \"must-not-run\") (a 41)").sha256, result.sourceSha256);
    }
    @Test void preservesIntroductionIdentityAndSourceRevision() {
        CompilationInspector.Result result = inspect("(define-syntax m (syntax-rules () ((_ x) (let ((tmp x)) tmp)))) (m 1) (m 2)");
        CompilationInspector.Step one = result.steps.get(0), two = result.steps.get(1);
        int first = one.identifiers.stream().filter(i -> i.name.equals("tmp")).findFirst().orElseThrow().bindingIdentity;
        int second = two.identifiers.stream().filter(i -> i.name.equals("tmp")).findFirst().orElseThrow().bindingIdentity;
        assertNotEquals(first, second);
        assertTrue(one.identifiers.stream().filter(i -> i.name.equals("tmp")).allMatch(i -> i.bindingIdentity == first));
        assertEquals(result.sourceSha256, one.invocation.source.orElseThrow().sha256);
        assertEquals("inspect.ss", one.definition.name);
    }
    @Test void procedureTransformersAreExecutedOnlyInExplicitCompilation() {
        CompilationInspector.Result result = inspect("(import (rnrs)) "
            + "(define-syntax m (lambda (stx) (display \"compile-time\") #'42)) (m)");
        assertEquals("compile-time", result.transformerOutput);
        assertEquals("42", result.steps.get(0).output);
    }
    @Test void explicitLibrariesAndIdentifierAssignmentUseTheSameExpander() {
        CompilationInspector.Result result = CompilationInspector.inspect("main.ss", "(import (rnrs) (x)) "
            + "(define state 0) (define-syntax m (identifier-syntax (_ state) ((set! _ x) (set! state x)))) "
            + "(set! m (inc 41)) m",
            Map.of("x.sls", "(library (x) (export inc) (import (rnrs)) "
                + "(define-syntax inc (syntax-rules () ((_ x) (+ x 1)))))"),
            ResourceLimits.DEFAULT, 100000, new AtomicBoolean());
        assertTrue(result.steps.stream().anyMatch(s -> s.input.equals("(set! m (inc 41))")));
        assertTrue(result.steps.stream().anyMatch(s -> s.keyword.equals("inc")));
    }
    @Test void malformedAndCancelledCompilationDoNotPoisonFollowingInspections() {
        assertThrows(Source.Error.class, () -> inspect("(define-syntax x (syntax-rules () ((_ a) (a ...))))"));
        Source.Error cancelled = assertThrows(Source.Error.class, () -> CompilationInspector.inspect("x", "42", Map.of(),
            ResourceLimits.DEFAULT, 100000, new AtomicBoolean(true)));
        assertEquals("cancelled", cancelled.code);
        assertEquals(0, inspect("42").steps.size());
        try (Engine engine = new Engine()) { assertEquals("42", engine.evaluate("normal.ss", "(+ 40 2)").value.toString()); }
    }
    @Test void immutableResultDoesNotExposeCompilerOrMutableDatumObjects() {
        CompilationInspector.Result result = inspect("(define-syntax m (syntax-rules () ((_ x) (list x)))) (m 1)");
        assertThrows(UnsupportedOperationException.class, () -> result.steps.clear());
        assertThrows(UnsupportedOperationException.class, () -> result.steps.get(0).identifiers.clear());
    }
    @Test void truncatedTransformerOutputIsBoundedWithoutRunningTheProgramBody() {
        CompilationInspector.Result result = inspect("(import (rnrs)) (define-syntax m (lambda (x) "
            + "(do ((i 0 (+ i 1))) ((= i 3)) (display (make-string 500000 #\\a))) #'42)) (m)");
        assertTrue(result.truncated); assertEquals(1_048_576, result.transformerOutput.length());
        assertEquals(0, result.steps.size());
    }
    @Test void resourceFailureDuringInspectionIsNotSwallowedAndTheThreadIsReusable() {
        Source.Error failure = assertThrows(Source.Error.class, () -> CompilationInspector.inspect("x", "42", Map.of(),
            new ResourceLimits(1024, 1024, 0), 10000, new AtomicBoolean()));
        assertEquals("resource", failure.code); assertNotNull(inspect("42"));
    }
    @Test void disassemblyVisitsNestedClosuresAndLibrariesWithoutRunningInitializers() {
        CompilationInspector.Result result = CompilationInspector.disassemble("main.ss", "(import (rnrs) (x)) "
            + "(define (outer x) (lambda (y) (+ x y))) (display \"body-must-not-run\") (f 2)",
            Map.of("x.sls", "(library (x) (export f) (import (rnrs)) (define (f x) x) (display \"init-must-not-run\"))"),
            ResourceLimits.DEFAULT, 100000, new AtomicBoolean());
        assertEquals("", result.transformerOutput); assertFalse(result.truncated);
        assertTrue(result.bytecode.stream().anyMatch(s -> s.contains("depth=1")));
        assertTrue(result.bytecode.stream().anyMatch(s -> s.contains("x.sls") && s.contains("@sha256:")));
        assertTrue(result.bytecode.stream().anyMatch(s -> s.contains("main.ss") && s.contains(result.sourceSha256)));
        assertThrows(UnsupportedOperationException.class, () -> result.bytecode.clear());
        assertTrue(inspect("42").bytecode.isEmpty());
    }
}
