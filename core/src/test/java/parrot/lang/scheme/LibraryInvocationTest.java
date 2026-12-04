package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LibraryInvocationTest {
    private String eval(String source) {
        try (Engine engine=new Engine()) { return engine.evaluate("invocation.ss",source).value.toString(); }
    }
    @Test void definitionRightHandSidesAndBodyExpressionsRunLeftToRight() {
        assertEquals("(a b body-1 body-2)",eval("(library (order) (export result) (import (rnrs)) "
            +"(define entries '()) (define (note x) (set! entries (append entries (list x))) x) "
            +"(define a (note 'a)) (define b (note 'b)) (define (result) entries) "
            +"(note 'body-1) (note 'body-2)) (import (rnrs) (order)) (result)"));
    }
    @Test void referencedDiamondLibrariesShareOneRootInstanceAndRunEachRequiredBodyOnce() {
        assertEquals("(#t 2 #t #t)",eval("(library (root) (export cell bump!) (import (rnrs)) "
            +"(define cell (vector 0)) (define (bump!) (vector-set! cell 0 (+ 1 (vector-ref cell 0))))) "
            +"(library (left) (export cell left-ready) (import (rnrs) (root)) (define left-ready #t) (bump!)) "
            +"(library (right) (export cell right-ready) (import (rnrs) (root)) (define right-ready #t) (bump!)) "
            +"(library (top) (export cell left-ready right-ready) (import (left) (right))) "
            +"(import (rnrs) (root) (prefix (top) t:)) "
            +"(list (eq? cell t:cell) (vector-ref cell 0) t:left-ready t:right-ready)"));
    }
    @Test void dynamicallyInvokedLibraryInitializersUseTheCurrentContinuableHandler() {
        assertEquals("42",eval("(library (need) (export value) (import (rnrs)) "
            +"(define value (raise-continuable 'need))) (import (rnrs) (rnrs eval)) "
            +"(with-exception-handler (lambda (x) (if (eq? x 'need) 42 (raise x))) "
            +"(lambda () (eval 'value (environment '(need)))))"));
    }
    @Test void anEscapedIncompleteInitializerCanResumeAndBecomeComplete() {
        assertEquals("((escaped incomplete) 42 42)",eval(
            "(library (shared) (export slots) (import (rnrs)) (define slots (vector #f #f))) "
            +"(library (suspended) (export value) (import (rnrs) (shared)) "
            +"(define value (call/cc (lambda (k) (vector-set! slots 1 k) ((vector-ref slots 0) 'escaped))))) "
            +"(import (rnrs) (rnrs eval) (shared)) "
            +"(let ((phase 0) (events '())) (let ((answer (call/cc (lambda (escape) "
            +"(vector-set! slots 0 escape) (environment '(suspended)))))) "
            +"(if (= phase 0) (begin (set! phase 1) (set! events (list answer "
            +"(guard (c ((assertion-violation? c) 'incomplete)) (environment '(suspended))))) "
            +"((vector-ref slots 1) 42)) "
            +"(list events (eval 'value answer) (eval 'value (environment '(suspended)))))))"));
    }
    @Test void repeatedDefinitionInitializationIsRejectedWithTheCapturedHandlerEnvironment() {
        assertEquals("rejected",eval("(library (saved) (export value resume) (import (rnrs)) "
            +"(define slot (vector #f)) (define value (call/cc (lambda (k) (vector-set! slot 0 k) 42))) "
            +"(define (resume x) ((vector-ref slot 0) x))) (import (rnrs) (rnrs eval)) "
            +"(let ((attempts 0)) (call/cc (lambda (done) (with-exception-handler "
            +"(lambda (c) (done (if (assertion-violation? c) 'rejected 'other))) "
            +"(lambda () (let ((env (environment '(saved)))) (set! attempts (+ attempts 1)) "
            +"(if (= attempts 1) ((eval 'resume env) 99) (done 'unchecked))))))))"));
    }
    @Test void initializerValueCountFailureDoesNotExposePartialExportsOrPoisonOtherLibraries() {
        assertEquals("(bad incomplete 42)",eval(
            "(library (bad) (export first second) (import (rnrs)) (define first 1) (define second (values 2 3))) "
            +"(library (good) (export value) (import (rnrs)) (define value 42)) "
            +"(import (rnrs) (rnrs eval)) "
            +"(list (guard (c ((assertion-violation? c) 'bad)) (environment '(bad))) "
            +"(guard (c ((assertion-violation? c) 'incomplete)) (environment '(bad))) "
            +"(eval 'value (environment '(good))))"));
    }
    @Test void environmentAliasesAndReexportsRetainTheSameRuntimeLocations() {
        assertEquals("(1 2 2 #t)",eval("(library (counter) (export next get) (import (rnrs)) "
            +"(define n 0) (define (next) (set! n (+ n 1)) n) (define (get) n)) "
            +"(library (relay) (export next get) (import (counter))) "
            +"(import (rnrs) (rnrs eval)) "
            +"(define a (environment '(rnrs) '(counter))) (define b (environment '(rnrs) '(prefix (relay) r:))) "
            +"(let* ((one (eval '(next) a)) (two (eval '(r:next) b))) "
            +"(list one two (eval '(get) a) (eq? (eval 'next a) (eval 'r:next b))))"));
    }
    @Test void macrosIntroducePrivateTransitiveRuntimeDependenciesFromExpandOnlyImports() {
        assertEquals("(42 42)",eval("(library (private) (export value) (import (rnrs)) (define value 40)) "
            +"(library (syntax maker) (export result) (import (rnrs) (private)) "
            +"(define-syntax result (lambda (stx) #'(+ value 2)))) "
            +"(import (rnrs) (rnrs eval) (for (syntax maker) expand)) "
            +"(list (result) (eval '(result) (environment '(rnrs) '(for (syntax maker) expand))))"));
    }
    @Test void thirdPhaseTransformersUseExplicitPureHelpers() {
        assertEquals("42",eval("(library (helper) (export number) (import (rnrs)) (define (number) 42)) "
            +"(import (rnrs) (for (helper) (meta 3))) "
            +"(define-syntax outer (let-syntax ((middle (let-syntax ((inner (lambda (stx) "
            +"(with-syntax ((n (datum->syntax #'inner (number)))) #'(lambda (stx) #'(lambda (stx) #'n)))))) "
            +"(inner)))) (middle))) (outer)"));
    }
    @Test void negativeReexportLevelsShiftBackToAnExpansionHelperReference() {
        assertEquals("42",eval("(library (introducer) (export make) "
            +"(import (except (rnrs) +) (for (only (rnrs) +) (meta -1))) "
            +"(define (make stx) (syntax-case stx () ((_ x) #'(+ x 2))))) "
            +"(library (relay) (export make) (import (for (introducer) (meta -1)))) "
            +"(import (rnrs) (for (relay) (meta 2))) (define-syntax result make) (result 40)"));
    }
    @Test void nestedReexportLevelSumsRetainAllPairsAndOriginalBindingIdentity() {
        String source="(library (source) (export n) (import (rnrs)) (define n 42)) "
            +"(library (first) (export n) (import (for (source) (meta -2) expand))) "
            +"(library (second) (export n) (import (for (first) (meta 3) (meta 7)))) "
            +"(import (rnrs)) 0";
        Libraries.Program program=Libraries.compile("sum-levels.ss",source,Map.of());
        try {
            BigInteger huge=new BigInteger("999999999999999999999999999999");
            ImportScope scope=(ImportScope)program.resolver.environment(new Reader("import-levels.ss",
                "(source) (for (prefix (second) p:) (meta -10) (meta "+huge+"))").readAll());
            assertEquals(Set.of(BigInteger.valueOf(-9),BigInteger.valueOf(-6),BigInteger.valueOf(-5),BigInteger.valueOf(-2),
                huge.add(BigInteger.ONE),huge.add(BigInteger.valueOf(4)),huge.add(BigInteger.valueOf(5)),huge.add(BigInteger.valueOf(8))),scope.levels("p:n"));
            assertSame(scope.get("n"),scope.get("p:n"));
        } finally { program.code.closeExpansions(); program.resolver.closeExpansions(); }
    }
    @Test void versionMatchingCoversEveryGrammarShapeAndEmptyBooleanCombination() {
        String[][] rows={{"()","yes"},{"(1)","yes"},{"(1 2)","yes"},{"(1 2 3)","yes"},
            {"(1 2 3 4)","no"},{"(2)","no"},{"((>= 1) (<= 2) (not 4))","yes"},
            {"((and (>= 0) (<= 1)) (or 0 2) (not (or 0 1 2)))","yes"},
            {"(and (1) ((>= 1) (<= 2)))","yes"},{"(or (2) (1 2))","yes"},
            {"(not (2))","yes"},{"(and)","yes"},{"(or)","no"},{"(not ())","no"},
            {"((or))","no"},{"((and))","yes"},{"((not (and)))","no"},{"((not (or)))","yes"},
            {"(not (not (1)))","yes"},{"(and (1) (or))","no"},
            {"((and 1 (not 2)) 2 (<= 3))","yes"},{"((not 1))","no"}};
        for (String[] row:rows) {
            String source="(library (contract versions (1 2 3)) (export value) (import (rnrs)) (define value 42)) "
                +"(import (contract versions "+row[0]+")) value";
            if (row[1].equals("yes")) assertEquals("42",eval(source),row[0]);
            else {
                Source.Error failure=assertThrows(Source.Error.class,()->eval(source),row[0]);
                assertEquals("library",failure.code,row[0]);
                assertTrue(failure.getMessage().contains("No matching library"),row[0]);
            }
        }
    }
    @Test void versionIntegersAreUnboundedAndEmptyVersionsShareOneIdentity() {
        assertEquals("(42 absent 42)",eval(
            "(library (contract huge (999999999999999999999999999999 2)) (export value) (import (rnrs)) (define value 42)) "
            +"(import (rnrs) (rnrs eval)) (list "
            +"(eval 'value (environment '(contract huge ((>= 999999999999999999999999999998) 2)))) "
            +"(guard (c (else 'absent)) (environment '(contract huge ((<= 999999999999999999999999999998))))) "
            +"(eval 'value (environment '(contract huge ((not (<= 999999999999999999999999999998)))))))"));
        assertEquals("#t",eval("(library (contract empty) (export value) (import (rnrs)) (define value (vector 42))) "
            +"(import (rnrs) (rnrs eval)) (eq? (eval 'value (environment '(contract empty))) "
            +"(eval 'value (environment '(contract empty ()))))"));
        Source.Error duplicate=assertThrows(Source.Error.class,()->eval(
            "(library (same) (export) (import)) (library (same ()) (export) (import)) (import) 1"));
        assertEquals("library",duplicate.code);
        assertTrue(duplicate.getMessage().contains("Duplicate library identity"));
    }
    @Test void invalidVersionConstraintsAreRejectedEvenInBranchesThatCannotMatch() {
        for (String version:List.of("(-1)","(1.0)","(1/2)","((>=))","((<= 1 2))","((not))",
                "((not 1 2))","((unknown 1))","(not)","(not () ())",
                "(and (9) ((unknown 1)))","(or () ((>= -1)))","((and 9 (>= -1)))",
                "(and () (not (1.0)))")) {
            Source.Error failure=assertThrows(Source.Error.class,()->eval(
                "(library (contract version (1 2 3)) (export n) (import (rnrs)) (define n 42)) "
                +"(import (contract version "+version+")) n"),version);
            assertEquals("library",failure.code,version);
        }
    }
    @Test void aFailedLibraryVisitCanBeRetriedForDiagnosticsWithoutPoisoningOtherVisits() {
        Map<String,String> libraries=Map.of(
            "bad.sls","(library (bad) (export missing) (import (rnrs)) (define-syntax x (syntax-rules () ((_) 1))))",
            "good.sls","(library (good) (export value) (import (rnrs)) (define value 42))");
        try (Engine engine=new Engine(t->{},libraries)) {
            assertEquals("(bad bad 42)",engine.evaluate("retry-visits.ss",
                "(import (rnrs) (rnrs eval)) (let* ((a (guard (c (else 'bad)) (environment '(bad)))) "
                +"(b (guard (c (else 'bad)) (environment '(bad))))) "
                +"(list a b (eval 'value (environment '(good)))))").value.toString());
        }
    }
}
