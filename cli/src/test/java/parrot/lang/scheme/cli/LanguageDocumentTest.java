package parrot.lang.scheme.cli;

import parrot.lang.scheme.Source;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LanguageDocumentTest {
    private LanguageDocument doc(String text) { return new LanguageDocument("file:///test.ss", 7, text); }
    private void target(String source, String use, String declaration) {
        LanguageDocument document = doc(source); assertEquals(0, document.diagnostics.size());
        int at = source.indexOf(use); assertTrue(at >= 0);
        LanguageDocument.Reference reference = document.reference(at);
        assertNotNull(reference, use); assertNotNull(reference.target, use);
        assertEquals(source.indexOf(declaration), document.utf16(reference.target.declaration.span.startByte), use);
    }
    @Test void lambdaShadowingAndForwardInternalDefinitionsResolveLexically() {
        String source = "(define x 1) (lambda (x) (define (f) x) (f)) x";
        target(source, "x) (f)", "x) (define"); target(source, "f)) x", "f) x");
        LanguageDocument document = doc(source);
        assertEquals(source.indexOf("x 1"), document.utf16(document.reference(source.length() - 1).target.declaration.span.startByte));
    }
    @Test void parallelLetInitializersUseOuterBindingsAndBodyUsesInnerBindings() {
        String source = "(define x 1) (let ((x x) (y x)) (+ x y))";
        target(source, "x) (y", "x 1"); target(source, "x)) (+", "x 1"); target(source, "x y))", "x x");
    }
    @Test void sequentialLetShadowsOneBindingAtATime() {
        String source = "(define x 1) (let* ((x x) (x (+ x 1))) x)";
        target(source, "x) (x", "x 1"); target(source, "x 1)))", "x x");
        LanguageDocument document = doc(source);
        assertEquals(source.indexOf("x (+"), document.utf16(document.reference(source.length() - 2).target.declaration.span.startByte));
    }
    @Test void recursiveBindingsSeeThemselvesDuringInitialization() {
        target("(letrec ((f (lambda () (f)))) (f))", "f))))", "f (lambda");
        target("(letrec* ((f (lambda () (g))) (g (lambda () (f)))) (g))", "g)))", "g (lambda");
    }
    @Test void multipleValueFormalsAndRestParametersAreBindings() {
        target("(let-values (((x . rest) (values 1 2))) rest)", "rest)", "rest) (values");
        target("(lambda (x . rest) (car rest))", "rest))", "rest) (car");
        target("(case-lambda ((x) x) ((x y) y))", "y))", "y) y");
    }
    @Test void namedLetAndDoUseCorrectInitializerScopes() {
        target("(define x 1) (let loop ((x x)) (loop x))", "x)) (loop", "x 1");
        target("(let loop ((x 1)) (loop x))", "loop x", "loop ((");
        target("(define x 1) (do ((x x (+ x 1))) ((= x 4) x))", "x (+", "x 1");
        target("(do ((x 1 (+ x 1))) ((= x 4) x))", "x 1)))", "x 1 (+");
    }
    @Test void quotedDataAndMacroOperandsAreNotMisindexedAsRuntimeBindings() {
        String source = "(define x 1) '(define y x) (define-syntax m (syntax-rules () ((_ x) x))) (m x)";
        LanguageDocument document = doc(source);
        assertNull(document.reference(source.indexOf("x) (define-syntax")));
        assertNull(document.reference(source.length() - 2));
        assertFalse(document.declarations.stream().anyMatch(b -> b.name.equals("y")));
    }
    @Test void quasiquoteIndexesOnlyActiveUnquotesIncludingVectors() {
        String source = "(define x 1) `#(x ,x `(,x ,,x))";
        LanguageDocument document = doc(source);
        assertNull(document.reference(source.indexOf("x ,")));
        assertNotNull(document.reference(source.indexOf("x `")));
        assertNull(document.reference(source.indexOf("x ,,")));
        assertNotNull(document.reference(source.lastIndexOf('x')));
    }
    @Test void libraryBodiesHaveSeparateLexicalScopes() {
        target("(library (x) (export f) (import (rnrs)) (define f 42) (+ f 0))", "f 0)", "f 42");
    }
    @Test void utf8SpansBecomeUtf16PositionsWithoutConfusingUnicodeLineSeparators() {
        String source = ";\uD83D\uDE00\r\n(define 中文 42) 中文\u2028中文";
        LanguageDocument document = doc(source); assertEquals(0, document.diagnostics.size());
        int at = source.lastIndexOf("中文"); LanguageDocument.Reference ref = document.reference(at);
        assertNotNull(ref.target);
        assertEquals(1, document.position(at).get("line").getAsInt());
        assertEquals(at - source.indexOf('('), document.position(at).get("character").getAsInt());
        assertEquals(Source.Identity.text(document.uri, source).sha256, document.sha256);
    }
    @Test void readerDiagnosticsBindExactSourceRevisionAndPosition() {
        String source = ";\uD83D\uDE00\n(define 中文 1]\n"; LanguageDocument document = doc(source);
        assertEquals(1, document.diagnostics.size());
        assertEquals(document.sha256, document.diagnostics.get(0).getAsJsonObject().getAsJsonObject("data").get("sourceSha256").getAsString());
        assertEquals(7, document.diagnostics.get(0).getAsJsonObject().getAsJsonObject("data").get("version").getAsInt());
    }
    @Test void invalidSurrogatesDoNotReceiveAReplacementEncodedSourceHash() {
        LanguageDocument document = doc("\uD800"); assertNull(document.sha256); assertEquals(1, document.diagnostics.size());
        assertTrue(document.diagnostics.get(0).getAsJsonObject().getAsJsonObject("data").get("sourceEncodingInvalid").getAsBoolean());
        assertThrows(IllegalArgumentException.class, () -> doc(";\uD83D\uDE00").offset(0, 2));
    }
    @Test void completionVisibilityRespectsLetInitializerAndShadowing() {
        String source = "(define outer 1) (let ((inner outer)) inner)"; LanguageDocument document = doc(source);
        assertFalse(document.visible(source.indexOf("outer))")).stream().anyMatch(b -> b.name.equals("inner")));
        assertTrue(document.visible(source.lastIndexOf("inner")).stream().anyMatch(b -> b.name.equals("inner")));
    }
    @Test void caseKeysAreLiteralAndGuardConditionIsVisibleOnlyInClauses() {
        String source = "(define x 1) (case x ((x) x))"; LanguageDocument document = doc(source);
        assertNull(document.reference(source.indexOf("x) x")));
        assertNotNull(document.reference(source.lastIndexOf('x')).target);
        target("(guard (c ((condition? c) c)) (+ 40 2))", "c) c", "c ((");
    }
    @Test void indexBudgetProducesVersionedDiagnosticAndNoPartialStaleReferences() {
        LanguageDocument document = new LanguageDocument("file:///limited", 8, "(define x 42) x", 2);
        assertEquals(0, document.indexedNodes); assertTrue(document.references.isEmpty());
        assertEquals("tool-index-limit", document.diagnostics.get(0).getAsJsonObject().get("code").getAsString());
        assertEquals(document.sha256, document.diagnostics.get(0).getAsJsonObject().getAsJsonObject("data").get("sourceSha256").getAsString());
    }
}
