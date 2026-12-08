package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LibraryPhaseTest {
    @TempDir Path directory;
    private static String eval(String source) { return new Engine().evaluate("phase.ss",source).value.toString(); }
    private static final String COUNTER="(library (counter) (export next get) (import (rnrs)) "
        +"(define n 0) (define (next) (set! n (+ n 1)) n) (define (get) n)) ";
    private static ImportScope environment(String libraries,String imports) {
        Libraries.Program program=Libraries.compile("levels.ss",libraries+"(import (rnrs)) 0",Map.of());
        try { return (ImportScope)program.resolver.environment(new Reader("imports.ss",imports).readAll()); }
        finally { program.code.closeExpansions(); program.resolver.closeExpansions(); }
    }
    @Test void standardExceptionsAndAliasLevelsDoNotChangeBindingIdentity() {
        ImportScope scope=environment("","(rnrs base) (prefix (only (rnrs) +) all:) "
            +"(for (rename (only (rnrs base) +) (+ sum)) expand (meta -3)) (only (rnrs) +)");
        assertEquals(Set.of(BigInteger.ZERO,BigInteger.ONE),scope.levels("+"));
        assertEquals(Set.of(BigInteger.ZERO,BigInteger.ONE),scope.levels("all:+"));
        assertEquals(Set.of(BigInteger.ONE,BigInteger.valueOf(-3)),scope.levels("sum"));
        assertEquals(Set.of(BigInteger.ONE),scope.levels("syntax-rules"));
        assertEquals(Set.of(BigInteger.ZERO,BigInteger.ONE),scope.levels("set!"));
        assertSame(scope.get("+"),scope.get("sum"));
        assertSame(scope.get("sum"),scope.get("all:+"));
    }
    @Test void compositeExportsExactlyTheComponentBindingsAtRunAndExpand() {
        ImportScope composite = environment("", "(rnrs (6))");
        Set<Object> expected = new HashSet<>();
        Set<BigInteger> phases = Set.of(BigInteger.ZERO, BigInteger.ONE);
        for (String library : List.of("base", "unicode", "bytevectors", "lists", "sorting", "control",
                "records syntactic", "records procedural", "records inspection", "exceptions", "conditions",
                "io ports", "io simple", "files", "programs", "arithmetic fixnums", "arithmetic flonums",
                "arithmetic bitwise", "syntax-case", "hashtables", "enums")) {
            ImportScope component = environment("", "(rnrs " + library + " (6))");
            assertFalse(component.isEmpty(), library);
            component.forEach((name, binding) -> {
                assertSame(binding, composite.get(name), library + " " + name);
                assertEquals(phases, composite.levels(name), name.toString());
            });
            expected.addAll(component.keySet());
        }
        assertEquals(expected, composite.keySet());
        for (String excluded : List.of("eval", "set-car!", "string-set!", "scheme-report-environment"))
            assertFalse(composite.containsKey(excluded), excluded);
        assertEquals("(#t #t)", eval("(import (rnrs (6))) "
            + "(define-syntax file-error (lambda (form) (syntax-case form () ((k) "
            + "(datum->syntax #'k (i/o-error? (make-i/o-read-error))))))) "
            + "(list (file-error) (i/o-error? (make-i/o-write-error)))"));
    }

    @Test void reexportsAddAllExactIntegerLevelsThroughNestedImportTransforms() {
        String libraries="(library (source) (export n) (import (rnrs)) (define n 7)) "
            +"(library (relay) (export (rename (x public))) "
            +"(import (for (rename (only (source) n) (n x)) (meta -2) expand))) ";
        BigInteger huge=new BigInteger("999999999999999999999999999999");
        ImportScope scope=environment(libraries,"(for (prefix (except (relay)) p:) (meta 3) (meta "+huge+"))");
        assertEquals(Set.of(BigInteger.ONE,BigInteger.valueOf(4),huge.subtract(BigInteger.TWO),huge.add(BigInteger.ONE)),scope.levels("p:public"));
    }
    @Test void explicitExpandImportsInitializeRealSchemeHelpersWithoutRunningThemAgainAtRuntime() {
        StringBuilder output=new StringBuilder();
        Engine engine=new Engine(output::append);
        String source="(library (helper) (export twice) (import (rnrs)) "
            +"(define secret 21) (define (twice n) (+ n secret)) (display 'helper)) "
            +"(import (rnrs) (for (helper) expand)) "
            +"(define-syntax answer (lambda (stx) (datum->syntax #'answer (twice 21)))) (answer)";
        assertEquals("42",engine.evaluate("helper.ss",source).value.toString());
        assertEquals("helper",output.toString());
    }
    @Test void separateTransformerInitializationsAndApplicationsShareOneHelperInstance() {
        assertEquals("(1 2 3 4)",eval(COUNTER+"(import (rnrs) (for (counter) expand)) "
            +"(define-syntax a (let ((initial (next))) "
            +"(lambda (stx) (datum->syntax #'a (if (identifier? stx) initial (next)))))) "
            +"(define-syntax b (let ((initial (next))) "
            +"(lambda (stx) (datum->syntax #'b (if (identifier? stx) initial (next)))))) (list a b (a) (b))"));
    }
    @Test void runtimeAndExpansionHaveSeparateCellsAndBothReuseAliases() {
        assertEquals("(1 1 2 2)",eval(COUNTER+"(import (rnrs) (for (counter) run expand) (prefix (counter) c:)) "
            +"(define-syntax initial (let ((n (next))) (lambda (stx) (datum->syntax #'initial n)))) "
            +"(list (initial) (next) (c:next) (get))"));
    }
    @Test void helperDependencyBodiesExecuteInOrderOnceEvenWhenReexported() {
        StringBuilder output=new StringBuilder();
        String source="(library (a) (export value) (import (rnrs)) (define value 40) (display 'a)) "
            +"(library (b) (export add) (import (rnrs) (a)) (define (add n) (+ n value)) (display 'b)) "
            +"(library (relay) (export add) (import (for (b) expand))) "
            +"(import (rnrs) (relay) (for (prefix (b) b:) expand)) "
            +"(define-syntax result (lambda (stx) (datum->syntax #'result (+ (add 1) (b:add 2))))) (result)";
        assertEquals("83",new Engine(output::append).evaluate("deps.ss",source).value.toString());
        assertEquals("ab",output.toString());
    }
    @Test void nestedTransformerRhsCanUseMetaTwoImports() {
        assertEquals("42",eval("(library (helper) (export result) (import (rnrs)) (define (result) 42)) "
            +"(import (rnrs) (for (helper) (meta 2))) "
            +"(define-syntax outer (let-syntax ((inner (lambda (stx) "
            +"(with-syntax ((n (datum->syntax #'inner (result)))) #'(lambda (input) #'n))))) (inner))) (outer)"));
    }
    @Test void negativeLevelsCanSupplyIdentifiersIntroducedByExpansionHelpers() {
        assertEquals("42",eval("(library (introducer) (export make-add) "
            +"(import (except (rnrs base) +) (for (only (rnrs base) +) (meta -1)) (rnrs syntax-case)) "
            +"(define (make-add stx) (syntax-case stx () ((_ n) #'(+ n 2))))) "
            +"(import (rnrs) (for (introducer) expand)) (define-syntax add-two make-add) (add-two 40)"));
    }
    @Test void expansionClosuresKeepPrivateLibraryVariablesAndControlOperators() {
        assertEquals("42",eval("(library (helper) (export compute) (import (rnrs)) "
            +"(define hidden 40) (define (compute) (call/cc (lambda (return) (return (+ hidden 2)))))) "
            +"(import (rnrs) (for (helper) expand)) "
            +"(define-syntax result (lambda (stx) (datum->syntax #'result (compute)))) (result)"));
    }
    @Test void phaseSyntaxRejectsInexactAndMalformedLevels() {
        for(String imports:List.of("(for (rnrs) (meta 1.0))","(for (rnrs) (meta 1/2))", "(for (rnrs) (meta))",
                "(for (rnrs) (meta 1 2))","(for (rnrs) unknown)","(for)")) {
            Source.Error error=assertThrows(Source.Error.class,()->eval("(import "+imports+") 1"));
            assertEquals("library",error.code);
        }
    }
    @Test void zeroImportLevelsAreValidAndHaveAnEmptyEffectiveLevelSet() {
        assertEquals(Set.of(),environment("","(for (rnrs))").levels("+"));
        assertEquals("1",eval("(import (for (rnrs))) 1"));
    }
    @Test void officialMvletAndLetDivExamplesUseTheExpansionHelperLibrary() {
        String source="(library (my-helpers id-stuff) (export find-dup) (import (rnrs)) "
            +"(define (find-dup l) (and (pair? l) (let loop ((rest (cdr l))) "
            +"(cond ((null? rest) (find-dup (cdr l))) ((bound-identifier=? (car l) (car rest)) (car rest)) "
            +"(else (loop (cdr rest)))))))) "
            +"(library (my-helpers values-stuff) (export mvlet) (import (rnrs) (for (my-helpers id-stuff) expand)) "
            +"(define-syntax mvlet (lambda (stx) (syntax-case stx () "
            +"((_ ((id ...) expr) body0 body ...) (not (find-dup #'(id ...))) "
            +"#'(call-with-values (lambda () expr) (lambda (id ...) body0 body ...))))))) "
            +"(library (let-div) (export let-div) (import (rnrs) (my-helpers values-stuff) (rnrs r5rs)) "
            +"(define (quotient+remainder n d) (let ((q (quotient n d))) (values q (- n (* q d))))) "
            +"(define-syntax let-div (syntax-rules () ((_ n d (q r) body0 body ...) "
            +"(mvlet ((q r) (quotient+remainder n d)) body0 body ...))))) "
            +"(import (rnrs) (let-div)) (let-div 17 5 (q r) (list q r))";
        assertEquals("(3 2)",eval(source));
        assertEquals("syntax",assertThrows(Source.Error.class,()->eval(source.replace("(q r) (list q r)","(q q) (list q q)"))).code);
    }
    @Test void dynamicEvaluationInitializesLibraryReferencesIntroducedByAnExpandOnlyMacro() {
        Engine engine=new Engine(text->{},Map.of("helper.sls","(library (helper) (export answer) (import (rnrs)) "
            +"(define secret 42) (define-syntax answer (lambda (stx) #'secret)))"));
        String source="(import (rnrs) (rnrs eval)) (define e (environment '(rnrs) '(for (helper) expand))) "
            +"(list (eval '(answer) e) (eval '(answer) e))";
        assertEquals("(42 42)",engine.evaluate("dynamic.ss",source).value.toString());
    }
    @Test void independentEvaluationsHaveIndependentExpansionLibraryState() {
        Engine engine=new Engine();
        String source=COUNTER+"(import (rnrs) (for (counter) expand)) "
            +"(define-syntax initial (lambda (stx) (datum->syntax #'initial (next)))) (initial)";
        assertEquals("1",engine.evaluate("one.ss",source).value.toString());
        assertEquals("1",engine.evaluate("two.ss",source).value.toString());
    }
    @Test void incompleteDynamicLibraryInitializationCannotBeMistakenForSuccessOrRunDependents() {
        StringBuilder output=new StringBuilder();
        Engine engine=new Engine(output::append,Map.of(
            "bad","(library (bad) (export value) (import (rnrs)) (define value 42) (display 'bad) (error #f \"failure\"))",
            "after","(library (after) (export value) (import (rnrs) (bad)) (display 'after))",
            "good","(library (good) (export n) (import (rnrs)) (define n 7))"));
        String source="(import (rnrs) (rnrs eval)) "
            +"(list (guard (c (else 'failed)) (environment '(after))) "
            +"(guard (c ((assertion-violation? c) 'incomplete)) (environment '(bad))) "
            +"(eval 'n (environment '(good))))";
        assertEquals("(failed incomplete 7)",engine.evaluate("recovery.ss",source).value.toString());
        assertEquals("bad",output.toString());
    }
    @Test void nestedEvalDuringExpansionResolvesExplicitLibrarySources() {
        String source="(library (helper) (export n) (import (rnrs)) (define n 42)) "
            +"(import (rnrs) (for (rnrs eval) expand)) "
            +"(define-syntax answer (let ((e (environment '(helper)))) "
            +"(lambda (stx) (datum->syntax #'answer (eval 'n e))))) (answer)";
        assertEquals("42",eval(source));
    }
    @Test void sharedExpansionRealmClosesHelperFileHandlesOnSuccessAndCompilationFailure() throws Exception {
        Path file=directory.resolve("input.txt"); Files.writeString(file,"AB");
        AtomicReference<Ports.Port> observed=new AtomicReference<>();
        NativeLibrary monitor=new NativeLibrary("parrot monitor",List.of(BigInteger.ONE),Map.of("observe",
            new NativeLibrary.Function(1,1,(args,span)-> { observed.set((Ports.Port)args.get(0)); return List.of(Value.UNSPECIFIED); })));
        String helper="(library (helper) (export read-next) (import (rnrs) (parrot monitor)) "
            +"(define p (open-file-input-port \""+file+"\")) (define (read-next) (get-u8 p)) (observe p)) ";
        String source=helper+"(import (rnrs) (for (helper) expand)) "
            +"(define-syntax a (lambda (stx) (datum->syntax #'a (read-next)))) "
            +"(define-syntax b (lambda (stx) (datum->syntax #'b (read-next)))) ";
        Engine engine=new Engine(text->{},Map.of(),List.of(monitor));
        assertEquals("(65 66)",engine.evaluate("ports.ss",source+"(list (a) (b))").value.toString());
        Source.Span span=new Source.Span("check.ss",0,0,1,1);
        assertNotNull(observed.get());
        assertEquals("i/o",assertThrows(Source.Error.class,()->observed.get().take(span)).code);
        observed.set(null);
        assertThrows(Source.Error.class,()->engine.evaluate("bad.ss",source+"(define-syntax bad (begin (a) 1)) 0"));
        assertNotNull(observed.get());
        assertEquals("i/o",assertThrows(Source.Error.class,()->observed.get().take(span)).code);
    }
}
