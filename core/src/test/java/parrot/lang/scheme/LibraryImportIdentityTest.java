package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LibraryImportIdentityTest {
    private String eval(String source) {
        try(Engine engine=new Engine()) { return engine.evaluate("library-identity.ss",source).value.toString(); }
    }
    private void rejected(String source) {
        assertEquals("library",assertThrows(Source.Error.class,()->eval(source)).code);
    }
    private String library(String name,int value) {
        return "(library ("+name+") (export n) (import (rnrs)) (define n "+value+")) ";
    }
    @Test void componentBoundariesArePartOfLibraryIdentity() {
        String source=library("a b c",0)+library("a\\x20;b c",1)+library("a b\\x20;c",2)+library("a\\x20;b\\x20;c",3);
        assertEquals("(0 1 2 3)",eval(source+"(import (rnrs) (prefix (a b c) x:) (prefix (a\\x20;b c) y:) "
            +"(prefix (a b\\x20;c) z:) (prefix (a\\x20;b\\x20;c) w:)) (list x:n y:n z:n w:n)"));
    }
    @Test void escapedWhitespaceAndUnicodeComponentsRemainDistinct() {
        String source=library("a\\x20; b",1)+library("a \\x20;b",2)+library("a\\x20;\\x20;b",3)
            +library("测试 名称",4)+library("测试\\x20;名称",5);
        assertEquals("(1 2 3 4 5)",eval(source+"(import (rnrs) (prefix (a\\x20; b) a:) (prefix (a \\x20;b) b:) "
            +"(prefix (a\\x20;\\x20;b) c:) (prefix (测试 名称) d:) (prefix (测试\\x20;名称) e:)) "
            +"(list a:n b:n c:n d:n e:n)"));
    }
    @Test void standardLibraryLookupRequiresTheExactComponentSequence() {
        assertEquals("(42 3)",eval(library("rnrs\\x20;base",42)
            +"(import (rnrs) (rnrs\\x20;base)) (list n (+ 1 2))"));
        rejected("(import (rnrs\\x20;base)) (+ 1 2)");
        rejected(library("rnrs base",42)+"(import (rnrs)) 1");
    }
    @Test void nativeLibraryLookupCannotBeConfusedWithAnEscapedSingleComponent() {
        AtomicInteger calls=new AtomicInteger();
        NativeLibrary nativeLibrary=new NativeLibrary("parrot device",List.of(BigInteger.ONE),Map.of("n",
            new NativeLibrary.Function(0,0,(args,span)-> { calls.incrementAndGet(); return List.of(new Value.Int(9)); })));
        try(Engine engine=new Engine(text->{},Map.of(),List.of(nativeLibrary))) {
            assertEquals("(42 9)",engine.evaluate("native.ss",library("parrot\\x20;device",42)
                +"(import (rnrs) (prefix (parrot\\x20;device) s:) (prefix (parrot device) n:)) (list s:n (n:n))").value.toString());
            assertEquals(1,calls.get());
            assertEquals("library",assertThrows(Source.Error.class,()->engine.evaluate("missing.ss",
                "(import (parrot\\x20;device)) (n)")).code);
            assertEquals(1,calls.get());
        }
    }
    @Test void versionSelectionIsIndependentForEachComponentSequence() {
        try(Engine engine=new Engine(text->{},Map.of("one.sls",library("a\\x20;b (1)",11)+library("a\\x20;b (2)",12),
                "two.sls",library("a b (1)",21)+library("a b (2)",22)))) {
            assertEquals("(11 22)",engine.evaluate("versions.ss","(import (rnrs) (prefix (a\\x20;b (1)) x:) "
                +"(prefix (a b (2)) y:)) (list x:n y:n)").value.toString());
        }
        rejected(library("a",1)+library("a ()",2)+"(import (a)) n");
    }
    @Test void onlyAndExceptAreSetOperationsWithRepeatedSourceNames() {
        assertEquals("(42 #t 42)",eval("(import (rnrs) (prefix (only (rnrs base) + + +) a:) "
            +"(prefix (except (only (rnrs base) + -) - - -) b:)) (list (a:+ 40 2) (eq? + a:+) (b:+ 21 21))"));
        rejected("(import (only (rnrs base) missing missing)) 1");
        rejected("(import (except (rnrs base) missing missing)) 1");
    }
    @Test void simultaneousRenameCanSplitOneSourceIntoTwoDifferentAliases() {
        assertEquals("(42 42 #t)",eval("(import (rnrs) (rename (only (rnrs base) +) (+ add) (+ sum))) "
            +"(list (add 20 22) (sum 40 2) (eq? add sum))"));
        assertEquals("(1 2)",eval("(import (rnrs) (rename (only (rnrs base) if) (if choose) (if branch))) "
            +"(list (choose #t 1 (error #f \"wrong branch\")) (branch #f (error #f \"wrong branch\") 2))"));
    }
    @Test void renameStillRejectsDuplicateTargetsAndIntermediateNameConflicts() {
        rejected("(import (rename (only (rnrs base) +) (+ add) (+ add))) 1");
        rejected("(import (rename (only (rnrs base) + -) (+ add) (- add))) 1");
        rejected("(import (rename (only (rnrs base) + -) (+ -))) 1");
        rejected("(import (rename (only (rnrs base) +) (missing add))) 1");
        assertEquals("1",eval("(import (rename (only (rnrs base) + -) (+ -) (- +))) (+ 4 3)"));
    }
    @Test void repeatedExportsOfTheSameBindingAreIdempotentAndRemainImmutable() {
        assertEquals("(42 #t)",eval("(library (repeat) (export n n (rename (n value) (n value))) "
            +"(import (rnrs)) (define n (vector 42))) (import (rnrs) (repeat)) (list (vector-ref n 0) (eq? n value))"));
        assertEquals("compile",assertThrows(Source.Error.class,()->eval("(library (repeat) (export n n) "
            +"(import (rnrs)) (define n 42)) (import (rnrs) (repeat)) (set! n 1)")).code);
        rejected("(library (repeat) (export (rename (a v) (b v))) (import (rnrs)) "
            +"(define a 1) (define b 2)) (import (repeat)) v");
    }
    @Test void repeatedReexportsCombineEffectiveLevelsWithoutChangingBindingIdentity() {
        String source="(library (repeat) (export (rename (a value) (b value))) "
            +"(import (for (rename (only (rnrs base) +) (+ a)) (meta -2)) "
            +"(for (rename (only (rnrs base) +) (+ b)) expand))) (import (repeat)) 1";
        Libraries.Program program=Libraries.compile("levels.ss",source,Map.of());
        try {
            ImportScope scope=(ImportScope)program.resolver.environment(new Reader("reference.ss","(repeat)").readAll());
            assertEquals(Set.of(BigInteger.valueOf(-2),BigInteger.ONE),scope.levels("value"));
            assertSame(StandardLibraries.find("rnrs base").get("+"),scope.get("value"));
        } finally { program.code.closeExpansions();program.resolver.closeExpansions(); }
    }
    @Test void explicitEvalAndExportedMacrosUseStructuralLibraryIdentity() {
        String source=library("a b",11)+"(library (a\\x20;b) (export result) (import (rnrs)) "
            +"(define n 42) (define-syntax result (syntax-rules () ((_) n)))) ";
        assertEquals("(11 42)",eval(source+"(import (rnrs) (rnrs eval)) "
            +"(let ((e (environment '(rnrs) '(a b) '(a\\x20;b)))) (list (eval 'n e) (eval '(result) e)))"));
    }
    @Test void wrappersContinueToDisambiguateLibrariesWhoseNamesAreImportSyntax() {
        assertEquals("(1 2 3 4 5 6)",eval(library("for",1)+library("library",2)+library("only",3)
            +library("except",4)+library("prefix",5)+library("rename",6)
            +"(import (rnrs) (prefix (library (for)) a:) (prefix (library (library)) b:) "
            +"(prefix (library (only)) c:) (prefix (library (except)) d:) "
            +"(prefix (library (prefix)) e:) (prefix (library (rename)) f:)) (list a:n b:n c:n d:n e:n f:n)"));
    }
    @Test void wrappedForLibrarySupportsValueAndMacroImportsAtRunLevel() {
        String source="(library (for helpers) (export n get-n) (import (rnrs)) "
            +"(define n 42) (define-syntax get-n (syntax-rules () ((_) n)))) ";
        assertEquals("(42 42 42 42)",eval(source+"(import (rnrs) (rnrs eval) "
            +"(for (prefix (library (for helpers)) x:) run)) "
            +"(let ((e (environment '(library (for helpers))))) "
            +"(list x:n (x:get-n) (eval 'n e) (eval '(get-n) e)))"));
    }
    @Test void implicitForLibraryIsRejectedInEveryNestedImportSetPosition() {
        String source=library("for helpers",42);
        for(String spec : List.of("(prefix (for helpers) x:)", "(only (for helpers) n)",
                "(except (for helpers) n)", "(rename (for helpers) (n x))", "(for (for helpers) run)")) {
            rejected(source+"(import (rnrs) "+spec+") 1");
            assertEquals("#t",eval(source+"(import (rnrs) (rnrs eval)) "
                +"(guard (c (else (assertion-violation? c))) (environment '"+spec+") #f)"),spec);
        }
    }
}
