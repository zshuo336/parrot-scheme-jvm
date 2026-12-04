package parrot.lang.scheme;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LibraryTest {
    private Engine engine(Map<String,String> sources) { return new Engine(text -> {}, sources); }
    private String eval(String source) { return new Engine().evaluate("program.ss", source).value.toString(); }
    private void error(String code, String source) {
        assertEquals(code, assertThrows(Source.Error.class, () -> eval(source)).code);
    }
    private static final String COUNTER = "(library (demo counter (1 2)) "
        + "(export next get (rename (get alias))) (import (rnrs base (6))) "
        + "(define n 0) (define (get) n) (define (next) (set! n (+ n 1)) n))";

    @Test void standardLibrariesHaveRealExportBoundaries() {
        assertEquals("3", eval("(import (rnrs base (6))) (+ 1 2)"));
        assertEquals("(2 4)", eval("(import (rnrs (6))) (filter even? '(1 2 3 4))"));
        error("compile", "(import (rnrs (6))) (set-car! (cons 1 2) 3)");
        error("compile", "(import (rnrs base (6))) (display 1)");
        error("compile", "(import (rnrs base (6))) (filter even? '(1 2))");
        assertEquals("(2 . 3)", eval("(import (rnrs base) (rnrs mutable-pairs)) (define p (cons 1 3)) (set-car! p 2) p"));
        assertEquals("1/3", eval("(import (rnrs base)) (rationalize 1/3 1/10)"));
        assertEquals("#t",eval("(import (rnrs io ports)) (binary-port? (standard-input-port))"));
        assertInstanceOf(Value.Procedure.class,new Engine().evaluate("custom.ss","(import (rnrs io ports)) make-custom-binary-input-port").value);
        error("library", "(import (only (rnrs base) nonexistent)) 1");
    }
    @Test void importTransformationsComposeAndPreserveIdentity() {
        assertEquals("3", eval("(import (prefix (only (rnrs base) +) math:)) (math:+ 1 2)"));
        assertEquals("3", eval("(import (rename (only (rnrs base) +) (+ sum))) (sum 1 2)"));
        assertEquals("1", eval("(import (rename (only (rnrs base) + -) (+ -) (- +))) (+ 4 3)"));
        assertEquals("3", eval("(import (prefix (except (only (rnrs base) + -) -) p:)) (p:+ 1 2)"));
        assertEquals("#t", eval("(import (rnrs base) (prefix (only (rnrs base) +) x:)) (eq? + x:+)"));
        assertEquals("3", eval("(import (rename (only (rnrs base) if) (if choose))) (choose #t 3 4)"));
        error("library", "(import (rename (rnrs base) (+ -))) 1");
        assertEquals("3",eval("(import (only (rnrs base) + +)) (+ 1 2)"));
        error("library", "(import (except (rnrs base) missing)) 1");
        error("compile", "(import (only (rnrs base) +)) (if #t 1 2)");
    }
    @Test void importedBindingsAreReadOnlyButMutableObjectsCanBeChanged() {
        error("compile", "(import (rnrs base)) (set! + (lambda (x) x))");
        error("compile", "(import (rnrs base)) (define + 3) +");
        error("compile", "(import (rnrs base)) (define-syntax + (syntax-rules () ((_ x) x)))");
        assertEquals("3", eval("(import (rnrs base)) (define n 1) (set! n 3) n"));
        assertEquals("#(3)", eval("(library (objects) (export item) (import (rnrs base)) (define item (vector 1))) "
            + "(import (rnrs base) (objects)) (vector-set! item 0 3) item"));
    }
    @Test void aliasesAndReexportsShareOneLibraryInstance() {
        Engine engine = engine(Map.of("counter.sls", COUNTER,
            "relay.sls", "(library (relay) (export next get) (import (demo counter)))"));
        String source = "(import (rnrs base) (demo counter) (prefix (relay) relay:)) "
            + "(list (next) (relay:next) (get) (alias) (eq? get relay:get))";
        assertEquals("(1 2 2 2 #t)", engine.evaluate("program", source).value.toString());
        assertEquals("(1 2 2 2 #t)", engine.evaluate("program", source).value.toString());
    }
    @Test void exportedVariablesAreImmutableEvenInsideTheDefiningLibrary() {
        error("compile", "(library (bad) (export n) (import (rnrs base)) (define n 1) (set! n 2)) (import (bad)) n");
        error("compile", "(library (bad) (export (rename (n count))) (import (rnrs base)) "
            + "(define n 1) (define (unused) (set! n 2))) (import (bad)) count");
        error("compile", "(library (bad) (export change) (import (rnrs base)) "
            + "(define n 1) (define-syntax change (syntax-rules () ((_ x) (set! n x))))) "
            + "(import (bad)) (change 2)");
        error("compile", "(library (bad) (export get) (import (rnrs base)) "
            + "(define n 1) (define-syntax get (syntax-rules () ((_) n))) (set! n 2)) "
            + "(import (bad)) (get)");
        assertEquals("2", eval("(library (good) (export get) (import (rnrs base)) "
            + "(define n 1) (define (private) (set! n (+ n 1)) n) "
            + "(define-syntax get (syntax-rules () ((_) (private))))) (import (good)) (get)"));
    }
    @Test void exportedMacrosRetainPrivateVariablesAndTransformers() {
        Engine engine = engine(Map.of("macros.sls", "(library (demo macros) (export make add-secret) (import (rnrs base)) "
            + "(define secret 7) (define (helper x) (+ x secret)) "
            + "(define-syntax hidden (syntax-rules () ((_ x) (helper x)))) "
            + "(define-syntax make (syntax-rules () ((_ x) (let ((temp x)) (cons temp (list secret)))))) "
            + "(define-syntax add-secret (syntax-rules () ((_ x) (hidden x)))))"));
        assertEquals("((3 7) 10)", engine.evaluate("program", "(import (rnrs base) (demo macros)) "
            + "(let ((secret 100) (helper #f) (hidden #f) (cons #f) (temp 200)) (list (make 3) (add-secret 3)))").value.toString());
        assertEquals("compile", assertThrows(Source.Error.class, () -> engine.evaluate("program", "(import (demo macros)) secret")).code);
    }
    @Test void dependencyInitializersRunOnceInDependencyOrderAndSkipUnimportedLibraries() {
        StringBuilder output = new StringBuilder();
        Engine engine = new Engine(output::append, Map.of(
            "a", "(library (a) (export value) (import (rnrs base) (rnrs io simple)) (define value (begin (display 'a) 1)))",
            "b", "(library (b) (export value) (import (a) (only (rnrs base) quote) (rnrs io simple)) (display 'b))",
            "c", "(library (c) (export value) (import (a) (only (rnrs base) quote) (rnrs io simple)) (display 'c))",
            "unused", "(library (unused) (export) (import (rnrs base)) (error #f \"Must not run\"))"));
        assertEquals("2", engine.evaluate("program", "(import (rnrs base) (b) (c)) (+ value value)").value.toString());
        assertEquals("abc", output.toString());
    }
    @Test void versionReferencesSelectTheNewestCompatibleVersion() {
        Engine engine = engine(Map.of("v1", "(library (versions (1 2)) (export n) (import (rnrs base)) (define n 12))",
            "v2", "(library (versions (2 0)) (export n) (import (rnrs base)) (define n 20))"));
        assertEquals("20", engine.evaluate("version", "(import (versions)) n").value.toString());
        assertEquals("12", engine.evaluate("version", "(import (versions (1))) n").value.toString());
        assertEquals("12", engine.evaluate("version", "(import (versions ((<= 1) (>= 2)))) n").value.toString());
        assertEquals("20", engine.evaluate("version", "(import (versions (and (not (1)) (or (2) (3))))) n").value.toString());
        error("library", "(import (rnrs base (7))) 1");
        error("library", "(import (rnrs base ((>= 7)))) 1");
        error("library", "(import (rnrs base ((what 6)))) 1");
    }
    @Test void explicitLibraryWrapperDisambiguatesImportSetNames() {
        assertEquals("4", eval("(library (only) (export n) (import (rnrs base)) (define n 4)) (import (library (only))) n"));
        assertEquals("3", eval("(import (for (rnrs base) run expand)) (+ 1 2)"));
        assertEquals("3", eval("(import (for (rnrs base) (meta 0))) (+ 1 2)"));
        assertEquals("1",eval("(import (for (rnrs base) (meta 2))) 1"));
    }
    @Test void malformedExportsCyclesAndImportConflictsAreRejectedBeforeExecution() {
        error("library", "(library (bad) (export missing) (import (rnrs base))) (import (bad)) 1");
        error("library", "(library (bad) (export (rename (n v) (m v))) (import (rnrs base)) (define n 1) (define m 2)) (import (bad)) v");
        error("library", "(library (a) (export) (import (b))) (library (b) (export) (import (a))) (import (a)) 1");
        error("library", "(library (a) (export n) (import (rnrs base)) (define n 1)) "
            + "(library (b) (export n) (import (rnrs base)) (define n 2)) (import (a) (b)) n");
        error("library", "(library (rnrs fake) (export) (import)) (import (rnrs fake)) 1");
        error("library", "(library (a) (export) (import)) (library (a) (export) (import)) (import (a)) 1");
        error("library", "(import (missing)) 1");
    }
    @Test void libraryClosuresUseSeparateGlobalCellsAndAllowMutualRecursion() {
        assertEquals("(1 #t)", eval("(library (private) (export get even) (import (rnrs base)) "
            + "(define x 1) (define (get) x) (define (even n) (if (= n 0) #t (odd (- n 1)))) "
            + "(define (odd n) (if (= n 0) #f (even (- n 1))))) "
            + "(import (rnrs base) (private)) (define x 99) (list (get) (even 10000))"));
    }
    @Test void quasiquoteMarkersFollowImportedIdentityAndRetainTheirSourceSpelling() {
        assertEquals("(1 2 3 4)",eval("(import (prefix (rnrs base) s:)) "
            + "(s:quasiquote (1 (s:unquote (s:+ 1 1)) (s:unquote-splicing (s:list 3 4))))"));
        assertEquals("(s:quasiquote (s:unquote x))",eval("(import (prefix (rnrs base) s:)) "
            + "(s:quasiquote (s:quasiquote (s:unquote x)))"));
        assertEquals("(unquote x)",eval("(import (rnrs base)) (let ((unquote 3)) (quasiquote (unquote x)))"));
    }
}
