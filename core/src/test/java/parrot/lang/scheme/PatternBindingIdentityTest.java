package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PatternBindingIdentityTest {
    private String eval(String source) {
        try (Engine engine=new Engine()) {
            return engine.evaluate("pattern-binding.ss","(import (rnrs) (rnrs eval)) "+source).value.toString();
        }
    }
    private String generated(String expression) {
        return "(let () (define-syntax build (lambda (stx) "
            +"(let-syntax ((x (identifier-syntax 1))) (let ((a #'x)) "
            +"(let-syntax ((x (identifier-syntax 2))) (with-syntax ((p a) (q #'x)) #'(... "
            +expression+"))))))) (build))";
    }
    private void syntax(String expression) {
        assertEquals("#t",eval("(guard (c ((syntax-violation? c) #t) (else #f)) "
            +"(eval '"+generated(expression)+" (environment '(rnrs))) #f)"));
    }
    @Test void bindingKeysIgnoreSubstitutionsButRetainEveryIntroductionMark() {
        Datum.Symbol raw=new Datum.Symbol("x");
        Datum.Symbol scoped=Datum.Symbol.scoped(raw,new Datum.Symbol.LexicalScope(Map.of(raw.key,new Object())));
        assertNotEquals(raw.key,scoped.key); assertEquals(raw.boundKey,scoped.boundKey);
        Datum.Symbol.Introduction mark=new Datum.Symbol.Introduction();
        Datum.Symbol a=Datum.Symbol.introduced(raw,new Compiler.Code(List.of()),mark);
        Datum.Symbol b=Datum.Symbol.introduced(scoped,new Compiler.Code(List.of()),mark);
        assertNotEquals(a.key,b.key); assertEquals(a.boundKey,b.boundKey);
        assertNotEquals(a.boundKey,Datum.Symbol.introduced(raw,new Compiler.Code(List.of())).boundKey);
        assertNotEquals(a.boundKey,Datum.Symbol.contextual(a,"y").boundKey);
        Datum.Symbol c=Datum.Symbol.introduced(a,new Compiler.Code(List.of()),mark);
        assertNotEquals(a.boundKey,c.boundKey);
    }
    @Test void duplicatePatternVariablesAreRejectedAcrossLexicalSyntaxSubstitutions() {
        syntax("(syntax-case '(1 2) () ((p q) 'wrong))");
        syntax("(with-syntax ((p #'1) (q #'2)) 'wrong)");
        for(String wrapper:List.of("%s","(let () %s)"))
            syntax("(let-syntax ((test "+String.format(wrapper,"(syntax-rules () ((_ p q) 'wrong))")+")) (test 1 2))");
    }
    @Test void patternBindingsCaptureEquivalentTemplateReferencesInEveryTransformerPath() {
        assertEquals("42",eval(generated("(syntax-case '42 () (p (syntax->datum #'q)))")));
        assertEquals("42",eval(generated("(with-syntax ((p #'42)) (syntax->datum #'q))")));
        for(String wrapper:List.of("%s","(let () %s)"))
            assertEquals("42",eval(generated("(let-syntax ((test "+String.format(wrapper,"(syntax-rules () ((_ p) q))")+")) (test 42))")));
    }
    @Test void repeatedEquivalentReferencesRetainEmptyAndNestedDimensions() {
        assertEquals("#(1 2 3)",eval(generated("(syntax-case #'(1 2 3) () ((p ...) (syntax->datum #'#(q ...))))")));
        assertEquals("(() ((1 2) () (3)))",eval(generated("(list "
            +"(syntax-case #'() () ((p ...) (syntax->datum #'(q ...)))) "
            +"(syntax-case #'((1 2) () (3)) () (((p ...) ...) (syntax->datum #'((q ...) ...)))))")));
        for(String wrapper:List.of("%s","(let () %s)"))
            assertEquals("(() ((1 2) () (3)))",eval(generated("(let-syntax ((test "
                +String.format(wrapper,"(syntax-rules () ((_ ((p ...) ...)) '((q ...) ...)))")
                +")) (list (test ()) (test ((1 2) () (3)))))")));
    }
    @Test void ordinaryAndSyntaxBindingsCanShadowThePatternRegion() {
        assertEquals("(7 x)",eval(generated("(syntax-case '42 () (p (list "
            +"(let ((q 7)) q) (let-syntax ((q (identifier-syntax 8))) (syntax->datum #'q)))))")));
        assertEquals("(x 8)",eval(generated("(syntax-case '42 () (p "
            +"(let-syntax ((q (identifier-syntax 8))) (list (syntax->datum #'q) q))))")));
    }
    @Test void equivalentPatternReferencesCannotBeUsedAsOrdinaryVariables() {
        Source.Error error=assertThrows(Source.Error.class,
            ()->eval(generated("(syntax-case '42 () (p q))")));
        assertEquals("compile",error.code);
        assertTrue(error.getMessage().contains("Pattern variable outside a syntax template"));
    }
    @Test void sameNamedVariablesWithDifferentMarksRemainIndependent() {
        assertEquals("(1 2)",eval("(let-syntax ((build (syntax-rules () "
            +"((_ p) (syntax-case '(1 2) () ((p x) (list #'p #'x))))))) (build x))"));
        for(String wrapper:List.of("%s","(let () %s)"))
            assertEquals("(1 2)",eval("(let-syntax ((build (syntax-rules () ((_ p) "
                +"(let-syntax ((test "+String.format(wrapper,"(syntax-rules () ((_ p x) (list p x)))")
                +")) (test 1 2)))))) (build x))"));
    }
    @Test void aliasBindingsAndNestedPatternsKeepTheirOwnDepths() {
        syntax("(syntax-case '(1 (2)) () ((p (q ...)) 'wrong))");
        syntax("(syntax-case '#(1 2) () (#(p q) 'wrong))");
        assertEquals("(#t #f)",eval("(let-syntax ((x (identifier-syntax 1))) (let ((a #'x)) "
            +"(let-syntax ((x (identifier-syntax 2))) (list (bound-identifier=? a #'x) (free-identifier=? a #'x)))))"));
    }
}
