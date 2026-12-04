package parrot.lang.scheme;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SyntaxBodyTest {
    private String eval(String source) {
        try(Engine engine=new Engine()) { return Engine.write(engine.evaluate("syntax-body.ss","(import (rnrs)) "+source).value); }
    }
    @Test void officialLocalSyntaxDefinitionSplicesIntoItsContainingBody() {
        assertEquals("42",eval("(let () (let-syntax ((def (syntax-rules () ((_ stuff ...) (define stuff ...))))) (def foo 42)) foo)"));
        assertEquals("5",eval("(let () (let-syntax ()) 5)"));
    }
    @Test void splicedDefinitionsShareTheCompleteBodyRegionAndInitializeInOrder() {
        assertEquals("(42 43)",eval("(let () (define (read) x) "
            +"(let-syntax ((def (syntax-rules () ((_ name value) (define name value))))) (def x 42)) "
            +"(define y (+ (read) 1)) (list (read) y))"));
    }
    @Test void aLocalMacroBindingDoesNotEscapeTheSplicedBody() {
        assertEquals("(42 outer)",eval("(define-syntax m (syntax-rules () ((_) 'outer))) "
            +"(let () (let-syntax ((m (syntax-rules () ((_) 42)))) (define x (m))) (list x (m)))"));
    }
    @Test void aSplicedSyntaxDefinitionCanRetainItsPrivateLocalMacro() {
        assertEquals("42",eval("(let () (let-syntax ((private (syntax-rules () ((_) 42)))) "
            +"(define-syntax public (syntax-rules () ((_) (private))))) (public))"));
    }
    @Test void officialRecursiveAndNonrecursiveTemplatesUseDifferentEnvironments() {
        assertEquals("((1 2) (1 1))",eval("(list "
            +"(let ((f (lambda (x) (+ x 1)))) (let-syntax ((f (syntax-rules () ((_ x) x))) "
            +"(g (syntax-rules () ((_ x) (f x))))) (list (f 1) (g 1)))) "
            +"(let ((f (lambda (x) (+ x 1)))) (letrec-syntax ((f (syntax-rules () ((_ x) x))) "
            +"(g (syntax-rules () ((_ x) (f x))))) (list (f 1) (g 1)))))"));
        assertEquals("42",eval("(letrec-syntax ((g (syntax-rules () ((_ x) (f x)))) "
            +"(f (syntax-rules () ((_ x) x)))) (g 42))"));
    }
    @Test void permissiveCrossPhaseLocalMacroReferencesRemainAnExplicitProjectPolicy() {
        String source="(define-syntax choose (syntax-rules () ((_ datum) #'11))) "
            +"(list (let () (let-syntax ((choose (syntax-rules () ((_ datum) #'22))) "
            +"(result (lambda (stx) (choose ignored)))) (define answer (result))) answer) "
            +"(let () (letrec-syntax ((choose (syntax-rules () ((_ datum) #'22))) "
            +"(result (lambda (stx) (choose ignored)))) (define answer (result))) answer))";
        assertEquals("(11 22)",eval(source));
    }
    @Test void nestedLexicalSyntaxSubstitutionsStillAllowRuntimeShadowing() {
        assertEquals("(3 20 10 outer)",eval("(define-syntax m (syntax-rules () ((_) 'outer))) "
            +"(let () (let-syntax ((m (syntax-rules () ((_) 10)))) "
            +"(define a (let ((m +)) (m 1 2))) "
            +"(let-syntax ((m (syntax-rules () ((_) 20)))) (define b (m))) (define c (m))) "
            +"(list a b c (m)))"));
    }
    @Test void datumToSyntaxInheritsLocalSyntaxBindingsFromAnUnrelatedTemplateIdentifier() {
        assertEquals("42",eval("(let () (let-syntax ((answer (syntax-rules () ((_) 42)))) "
            +"(define-syntax use (lambda (stx) (datum->syntax #'anchor '(answer)))) "
            +"(define x (use))) x)"));
    }
    @Test void introducedKeywordsCanBeSplicedWithoutCapturingUserNames() {
        assertEquals("(42 99)",eval("(define-syntax block (syntax-rules () ((_ name) "
            +"(let-syntax ((private (syntax-rules () ((_) 42)))) (define name (private)))))) "
            +"(let ((private 99)) (block result) (list result private))"));
    }
    @Test void localSyntaxWorksInExpressionContextWithoutAcceptingDefinitions() {
        assertEquals("(3 4)",eval("(list (if #t (let-syntax ((m (syntax-rules () ((_) (values 1 2))))) "
            +"(call-with-values (lambda () (m)) +)) 0) "
            +"(begin 0 (let-syntax ((m (syntax-rules () ((_) 4)))) (m))))"));
        Source.Error error=assertThrows(Source.Error.class,()->eval("(if #t (let-syntax () (define x 1) x) 0)"));
        assertEquals("compile",error.code);
    }
    @Test void emptyDefinitionSplicesAndEmptyExpressionsHaveDistinctRules() {
        assertEquals("7",eval("(let () (begin) (letrec-syntax ()) 7)"));
        for(String expression:java.util.List.of("(if #t (begin) 0)","(if #t (let-syntax ()) 0)",
                "(let () 1 (begin))","(let () 1 (let-syntax ()))"))
            assertEquals("compile",assertThrows(Source.Error.class,()->eval(expression)).code,expression);
        for(String expression:java.util.List.of("(when #t)","(unless #f)"))
            assertEquals("compile",assertThrows(Source.Error.class,()->eval(expression)).code,expression);
        assertEquals("#<unspecified>",eval("(do ((n 0 (+ n 1))) ((= n 1)))"));
    }
    @Test void topLevelAndLibrarySplicesSupportExportedValuesAndTransformers() {
        String library="(library (local syntax) (export answer get) (import (rnrs)) "
            +"(let-syntax ((private (syntax-rules () ((_) 42)))) "
            +"(define answer (private)) (define-syntax get (syntax-rules () ((_) (private))))))";
        try(Engine engine=new Engine(text->{},Map.of("local.sls",library))) {
            assertEquals("(42 42)",Engine.write(engine.evaluate("main.ss","(import (rnrs) (local syntax)) (list answer (get))").value));
        }
        assertEquals("42",eval("(let-syntax ((def (syntax-rules () ((_ name) (define name 42))))) (def answer)) answer"));
    }
    @Test void localDefinitionGeneratorsCanExportPortableMacroBodies() {
        String library="(library (generated syntax) (export answer get) (import (rnrs)) "
            +"(let-syntax ((def (syntax-rules () ((_ name value) (define name value)))) "
            +"(defmacro (syntax-rules () ((_ name value) (define-syntax name (syntax-rules () ((_) value))))))) "
            +"(def answer 42) (defmacro get 43)))";
        try(Engine engine=new Engine(text->{},Map.of("generated.sls",library))) {
            assertEquals("(42 43)",Engine.write(engine.evaluate("main.ss","(import (rnrs) (generated syntax)) (list answer (get))").value));
        }
    }
    @Test void contextualIdentifiersRetainNestedRuntimeBindingsAndMacroIntroductionMarks() {
        assertEquals("42",eval("(let-syntax ((answer (syntax-rules () ((_) 1)))) "
            +"(let ((answer 42)) (define-syntax get (lambda (stx) (datum->syntax #'anchor 'answer))) (get)))"));
        assertEquals("42",eval("(define-syntax block (syntax-rules () ((_ output) "
            +"(begin (let-syntax ((answer (syntax-rules () ((_) 42)))) "
            +"(define-syntax get (lambda (input) (datum->syntax #'anchor '(answer))))) "
            +"(define output (get)))))) (let () (block result) result)"));
    }
    @Test void syntaxOnlyScopesDoNotCreateExtraRuntimeFramesOrConsumeMultipleValues() {
        try(Engine engine=new Engine()) {
            Engine.Result result=engine.evaluate("tail.ss","(import (rnrs)) (let loop ((n 10000)) "
                +"(let-syntax ((again (syntax-rules () ((_ n) (loop n))))) (if (= n 0) (values 1 2) (again (- n 1)))))");
            assertEquals("(1 2)",Value.list(result.values,false).toString()); assertTrue(result.maxFrames<=2);
        }
    }
    @Test void splicesRejectDuplicateBindingsAndDefinitionsAfterExpressions() {
        for(String expression:java.util.List.of("(let-syntax ((m (syntax-rules () ((_) 1))) (m (syntax-rules () ((_) 2)))) (m))",
                "(let () (let-syntax () (define x 1)) (define x 2) x)",
                "(let () 0 (let-syntax () (define x 1)) x)",
                "(let () (let-syntax ((m (syntax-rules () ((_) 1)))) (define m 2)) m)"))
            assertEquals("compile",assertThrows(Source.Error.class,()->eval(expression)).code,expression);
    }
}
