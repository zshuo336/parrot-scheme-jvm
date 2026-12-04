package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExpansionSourceTest {
    private Source.Error failure(String source) {
        try(Engine engine=new Engine()) {
            return assertThrows(Source.Error.class,()->engine.evaluate("client.ss",source));
        }
    }
    private List<Source.Expansion> trace(Source.Error error) { return Source.expansionTrace(error.span,64); }
    @Test void nestedRulesRetainCallAndDefinitionTextWithoutReplacingTheErrorLocation() {
        String text="(import (rnrs))\n"
            +"(define-syntax inner (syntax-rules () ((_ x) (car x))))\n"
            +"(define-syntax outer (syntax-rules () ((_ x) (inner x))))\n(outer 1)";
        Source.Error error=failure(text);
        assertEquals("(car x)",error.span.text().orElseThrow());
        List<Source.Expansion> trace=trace(error);
        assertEquals(List.of("inner","outer"),trace.stream().map(event->event.keyword).collect(java.util.stream.Collectors.toList()));
        assertEquals("(inner x)",trace.get(0).invocation.text().orElseThrow());
        assertEquals("(outer 1)",trace.get(1).invocation.text().orElseThrow());
        assertEquals("(syntax-rules () ((_ x) (car x)))",trace.get(0).definition.text().orElseThrow());
        assertEquals(Source.Identity.text("client.ss",text),trace.get(1).invocation.source.orElseThrow());
        assertTrue(error.span.origin.isPresent());
        assertThrows(UnsupportedOperationException.class,()->trace.clear());
        assertEquals(1,Source.expansionTrace(error.span,1).size());
        assertThrows(IllegalArgumentException.class,()->Source.expansionTrace(error.span,0));
    }
    @Test void syntaxAndCompileFailuresIncludeTheCurrentlyFailingTransformer() {
        Source.Error unmatched=failure("(import (rnrs)) (define-syntax only (syntax-rules () ((_ x) x))) (only)");
        assertEquals("syntax",unmatched.code); assertEquals("only",trace(unmatched).get(0).keyword);
        assertEquals("(only)",trace(unmatched).get(0).invocation.text().orElseThrow());
        assertInstanceOf(Source.Error.class,unmatched.getCause());
        assertEquals(((Source.Error)unmatched.getCause()).detail,unmatched.detail);
        Source.Error unbound=failure("(import (rnrs)) (define-syntax bad (syntax-rules () ((_) missing))) (bad)");
        assertEquals("compile",unbound.code); assertEquals("bad",trace(unbound).get(0).keyword);
        assertEquals("missing",unbound.span.text().orElseThrow());
    }
    @Test void proceduralTransformersRetainTemplateCallsAndRaisedSyntaxConditions() {
        Source.Error runtime=failure("(import (rnrs)) (define-syntax bad (lambda (stx) #'(car 1))) (bad)");
        assertEquals("bad",trace(runtime).get(0).keyword);
        assertEquals("(car 1)",runtime.span.text().orElseThrow());
        Source.Error rejected=failure("(import (rnrs)) (define-syntax reject "
            +"(lambda (stx) (syntax-violation 'reject \"invalid\" stx))) (reject)");
        assertEquals("reject",trace(rejected).get(0).keyword);
        assertTrue(rejected.raised.isPresent()); assertTrue(rejected.detail.contains("invalid"));
    }
    @Test void identifierReferencesAndVariableAssignmentsAreNamedByTheirSyntaxBinding() {
        Source.Error reference=failure("(import (rnrs)) (define-syntax ref (identifier-syntax (car 1))) ref");
        assertEquals("ref",trace(reference).get(0).keyword);
        assertEquals("ref",trace(reference).get(0).invocation.text().orElseThrow());
        Source.Error assignment=failure("(import (rnrs)) (define-syntax slot "
            +"(identifier-syntax (id 1) ((set! id value) (car value)))) (set! slot 2)");
        assertEquals("slot",trace(assignment).get(0).keyword);
        assertEquals("(set! slot 2)",trace(assignment).get(0).invocation.text().orElseThrow());
        Source.Error readonly=failure("(import (rnrs)) (define-syntax ref (identifier-syntax 1)) (set! ref 2)");
        assertEquals("ref",trace(readonly).get(0).keyword); assertEquals("compile",readonly.code);
    }
    @Test void generatedTransformerDefinitionsKeepTheirOwnExpansionHistory() {
        String text="(import (rnrs)) (define-syntax make "
            +"(syntax-rules () ((_ name) (define-syntax name (syntax-rules () ((_) (car 1))))))) "
            +"(make generated) (generated)";
        List<Source.Expansion> trace=trace(failure(text));
        assertEquals(List.of("generated","make"),trace.stream().map(event->event.keyword).collect(java.util.stream.Collectors.toList()));
        assertEquals("(make generated)",trace.get(1).invocation.text().orElseThrow());
        assertTrue(trace.get(0).definition.expansion.isPresent());
    }
    @Test void importedMacrosIdentifyTheUseSiteAndTheOriginalLibraryRevision() {
        String library="(library (origin) (export fail) (import (rnrs)) "
            +"(define-syntax fail (syntax-rules () ((_) (car 1)))))";
        try(Engine engine=new Engine(text->{},Map.of("origin.sls",library))) {
            Source.Error error=assertThrows(Source.Error.class,()->engine.evaluate("client.ss","(import (rnrs) (origin)) (fail)"));
            Source.Expansion event=trace(error).get(0);
            assertEquals("client.ss",event.invocation.name); assertEquals("origin.sls",event.definition.name);
            assertEquals(library,event.definition.source.orElseThrow().content());
            assertEquals("(fail)",event.invocation.text().orElseThrow());
        }
    }
    @Test void failedInteractionKeepsOldMacroRevisionAfterRedefinitionAndCanRecover() {
        String first="(define-syntax bad (syntax-rules () ((_) (car 1))))";
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            session.evaluate("same.ss",first);
            session.evaluate("close.ss","(define (old) (bad))");
            session.evaluate("same.ss","(define-syntax bad (syntax-rules () ((_) 42)))");
            Source.Error error=assertThrows(Source.Error.class,()->session.evaluate("call.ss","(old)"));
            Source.Expansion event=trace(error).get(0);
            assertEquals(first,event.definition.source.orElseThrow().content());
            assertEquals("close.ss",event.invocation.name);
            assertEquals("42",session.evaluate("call.ss","(bad)").value.toString());
        }
    }
    @Test void plainExpressionsHaveNoInventedExpansionHistory() {
        Source.Error error=failure("(car 1)");
        assertTrue(trace(error).isEmpty()); assertTrue(error.span.expansion.isEmpty()); assertTrue(error.span.origin.isEmpty());
    }
    @Test void enumerationMacrosRetainTheirDeclarationAndFailingMemberSources() {
        Source.Error error=failure("(import (rnrs)) (define-enumeration color (red green) colors) (colors red blue)");
        Source.Expansion event=trace(error).get(0);
        assertEquals("colors",event.keyword);
        assertEquals("(define-enumeration color (red green) colors)",event.definition.text().orElseThrow());
        assertEquals("blue",error.span.text().orElseThrow());
    }
    @Test void longExpansionHistoriesRemainIterableAndRespectDiagnosticLimits() {
        Source.Error error=failure("(import (rnrs)) (define-syntax again (syntax-rules () ((_) (again)))) (again)");
        assertEquals("restriction",error.code);
        assertEquals(64,Source.expansionTrace(error.span,64).size());
        assertEquals(4096,Source.expansionTrace(error.span,4096).size());
        assertThrows(IllegalArgumentException.class,()->Source.expansionTrace(error.span,4097));
    }
}
