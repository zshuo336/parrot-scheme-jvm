package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IdentifierSyntaxTest {
    private static final String IMPORTS="(import (rnrs) (rnrs mutable-pairs)) ";
    private String eval(String code) { return new Engine().evaluate("identifiers.ss",IMPORTS+code).value.toString(); }
    private void error(String code,String source) {
        assertEquals(code,assertThrows(Source.Error.class,()->eval(source)).code);
    }
    @Test void simpleIdentifierTemplatesReadTheDefiningVariableAndRejectAssignments() {
        assertEquals("4",eval("(define p (cons 4 5)) (define-syntax p.car (identifier-syntax (car p))) p.car"));
        error("compile","(define p (cons 4 5)) (define-syntax p.car (identifier-syntax (car p))) (set! p.car 15)");
    }
    @Test void variableTemplatesProvideReadAndAssignmentExpansion() {
        assertEquals("(15 (15 . 5))",eval("(define p (cons 4 5)) (define-syntax p.car "
            + "(identifier-syntax (_ (car p)) ((set! _ e) (set-car! p e)))) (set! p.car 15) (list p.car p)"));
    }
    @Test void operatorUsesExpandIntoCallsAndKeepTheOriginalArguments() {
        assertEquals("((1 2 3) () 42)",eval("(define-syntax f (identifier-syntax list)) "
            + "(define-syntax g (identifier-syntax (lambda (x) (+ x 1)))) (list (f 1 2 3) (f) (g 41))"));
    }
    @Test void getterAndSetterReferencesRemainHygienicUnderLexicalShadowing() {
        assertEquals("(9 100)",eval("(let ((p (cons 4 5))) (let-syntax ((v "
            + "(identifier-syntax (_ (car p)) ((set! _ e) (set-car! p e))))) "
            + "(let ((p 100) (car #f) (set-car! #f)) (set! v 9) (list v p))))"));
    }
    @Test void assignmentPatternsDestructureSyntaxAndHandleRepeatedElements() {
        assertEquals("((10 20 30) ())",eval("(define-syntax items (identifier-syntax (_ 'unused) "
            + "((set! _ (a ...)) (list a ...)))) (list (set! items (10 20 30)) (set! items ()))"));
    }
    @Test void setterKeepsUseSiteExpressionsAndEvaluatesThemOnce() {
        assertEquals("(7 1)",eval("(define p (cons 0 0)) (define count 0) (define-syntax v "
            + "(identifier-syntax (_ (car p)) ((set! _ e) (let ((temporary e)) (set-car! p temporary))))) "
            + "(let ((temporary 7)) (set! v (begin (set! count (+ count 1)) temporary))) (list v count)"));
    }
    @Test void lexicalVariablesShadowBothIdentifierAndAssignmentMacroUses() {
        assertEquals("(20 5)",eval("(define-syntax v (identifier-syntax 5)) "
            + "(list (let ((v 10)) (set! v 20) v) v)"));
    }
    @Test void renamedStandardKeywordsKeepTheirBindingIdentity() {
        assertEquals("9",new Engine().evaluate("rename.ss","(import (rename (rnrs) (identifier-syntax id-syntax) (set! assign!))) "
            + "(define cell (vector 0)) (define-syntax v (id-syntax (_ (vector-ref cell 0)) "
            + "((assign! _ e) (vector-set! cell 0 e)))) (assign! v 9) v").value.toString());
    }
    @Test void aliasesAndRecursivelyBoundIdentifierTemplatesComposeWithPatternMacros() {
        assertEquals("42",eval("(letrec-syntax ((a (identifier-syntax b)) (b (identifier-syntax 42))) "
            + "(let-syntax ((get (syntax-rules () ((_ ) a)))) (get)))"));
        error("restriction","(define-syntax loop (identifier-syntax loop)) loop");
    }
    @Test void exportedTemplatesRetainPrivateBindingsAndWorkThroughImportRenaming() {
        Map<String,String> sources=Map.of("cell.sls","(library (cell) (export view) (import (rnrs)) "
            + "(define cell (vector 1)) (define-syntax view (identifier-syntax (_ (vector-ref cell 0)) "
            + "((set! _ e) (vector-set! cell 0 e)))))");
        assertEquals("12",new Engine(text->{},sources).evaluate("client.ss","(import (rnrs) (rename (cell) (view v))) "
            + "(set! v 12) (let ((cell #f) (vector-ref #f)) v)").value.toString());
    }
    @Test void identifierTemplatesPreserveMultipleValuesAndTailCalls() {
        Engine.Result values=new Engine().evaluate("values.ss",IMPORTS+"(define-syntax v (identifier-syntax (values 1 2))) v");
        assertEquals(List.of("1","2"),values.values.stream().map(Object::toString).collect(java.util.stream.Collectors.toList()));
        Engine.Result tail=new Engine().evaluate("tail.ss",IMPORTS+"(define-syntax recur (identifier-syntax loop)) "
            + "(define (loop n) (if (= n 0) n (recur (- n 1)))) (loop 100000)");
        assertEquals("0",tail.value.toString()); assertTrue(tail.maxFrames<20);
    }
    @Test void malformedClausesPatternsAndNonvariableSyntaxAssignmentFailAtCompileTime() {
        for(String form:List.of("(identifier-syntax)","(identifier-syntax (1 2) ((set! _ e) e))",
                "(identifier-syntax (_ 1) ((other _ e) e))","(identifier-syntax (_ 1) ((set! 1 e) e))",
                "(identifier-syntax (_ 1) ((set! _ e extra) e))"))
            error("compile","(define-syntax v "+form+") v");
        error("syntax","(define-syntax v (identifier-syntax (_ 1) ((set! _ (a a)) a))) v");
        error("compile","(define-syntax v (syntax-rules () ((_ ) 1))) (set! v 2)");
        error("syntax","(define-syntax v (identifier-syntax (_ 1) ((set! _ (a b)) a))) (set! v 2)");
    }
}
