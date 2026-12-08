package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SyntaxCaseTest {
    private String eval(String source) {
        try(Engine engine=new Engine()) { return engine.evaluate("syntax-case.ss","(import (rnrs)) "+source).value.toString(); }
    }
    private void error(String code,String source) {
        assertEquals(code,assertThrows(Source.Error.class,()->eval(source)).code);
    }
    @Test void patternsCaptureWrappedValuesAndTemplatesSubstituteThem() {
        assertEquals("(b a)",eval("(syntax-case #'(a b) () ((x y) (syntax->datum #'(y x))))"));
        assertEquals("#t",eval("(let ((x #'name)) (syntax-case x () (y (eq? #'y x))))"));
        assertEquals("(1 2)",eval("(syntax-case '(1 2) () ((a b) (list #'a #'b)))"));
        assertEquals("(#f #f (b c))",eval("(syntax-case (cons #'a #'(b c)) () "
            +"((x . rest) (syntax-case #'rest () ((y . end) "
            +"(list (pair? #'rest) (pair? #'end) (syntax->datum #'rest))))))"));
    }
    @Test void literalsCompareBindingsAndSupportRenaming() {
        assertEquals("(yes no)",eval("(list (syntax-case #'else (else) (else 'yes) (_ 'no)) "
            +"(let ((outer #'else)) (let ((else 1)) (syntax-case outer (else) (else 'yes) (_ 'no)))))"));
        assertEquals("yes",new Engine().evaluate("aliases.ss","(import (rnrs) (rename (only (rnrs) car) (car first))) "
            +"(syntax-case #'first (car) (car 'yes) (_ 'no))").value.toString());
    }
    @Test void patternsHandleConstantsVectorsDottedTailsAndWildcardRepetition() {
        assertEquals("(c (b c) (1 2) yes)",eval("(list "
            +"(syntax-case #'(a b . c) () ((x y . z) (syntax->datum #'z))) "
            +"(syntax-case #'(a b c) () ((x . y) (syntax->datum #'y))) "
            +"(syntax-case #'#(head 1 2 tail) (head tail) (#(head n ... tail) (syntax->datum #'(n ...)))) "
            +"(syntax-case #'(1 \"x\" #t) () ((1 \"x\" #t) 'yes)))"));
        assertEquals("yes",eval("(syntax-case #'(1 2 3) () ((_ ...) 'yes))"));
    }
    @Test void nestedRepeatedCapturesRetainEmptyDimensionsAndFlattening() {
        assertEquals("(((1 2) () (3)) (1 2 3))",eval("(syntax-case #'((1 2) () (3)) () "
            +"(((x ...) ...) (list (syntax->datum #'((x ...) ...)) (syntax->datum #'(x ... ...)))))"));
    }
    @Test void repeatedPatternsCanHaveSuffixesAndDottedRemainders() {
        assertEquals("((1 2) 3 tail)",eval("(syntax-case #'(1 2 3 . tail) () "
            +"((a ... b . c) (list (syntax->datum #'(a ...)) (syntax->datum #'b) (syntax->datum #'c))))"));
    }
    @Test void fendersTryTheNextClauseWithoutRepeatingTheInputExpression() {
        assertEquals("(ok 1 2)",eval("(let ((inputs 0) (fenders 0)) "
            +"(let ((result (syntax-case (begin (set! inputs (+ inputs 1)) #'x) () "
            +"(x (begin (set! fenders (+ fenders 1)) #f) 'bad) "
            +"(x (begin (set! fenders (+ fenders 1)) (identifier? #'x)) 'ok)))) "
            +"(list result inputs fenders)))"));
    }
    @Test void templatesDistinguishWrappedConstantPartsAndOrdinaryAggregateParts() {
        assertEquals("(#f #t #t #f #t)",eval("(syntax-case #'name () (x "
            +"(list (pair? #'(literal)) (pair? #'(x literal)) "
            +"(identifier? (car #'(x literal))) (vector? #'#(literal)) (vector? #'#(x literal)))))"));
    }
    @Test void withSyntaxBindsParallelPatternsAndAllowsInternalDefinitions() {
        assertEquals("(b a 3)",eval("(with-syntax (((x y) #'(a b)) (n 3)) "
            +"(define result #'(y x n)) (syntax->datum result))"));
        assertEquals("(inner outer)",eval("(with-syntax ((x #'outer)) (list "
            +"(with-syntax ((x #'inner)) (syntax->datum #'x)) (syntax->datum #'x)))"));
    }
    @Test void literalListSuffixUsesTheSameWrapAsAStandaloneConstantTemplate() {
        assertEquals("(#f #f (a b) (a . b) #t #t)", eval(
            "(with-syntax ((x #'name)) (let ((tail (cdr #'(x a b))) (dotted (cdr #'(x a . b)))) "
            + "(list (pair? tail) (pair? dotted) (syntax->datum tail) (syntax->datum dotted) "
            + "(eq? (car #'(x a)) #'x) (null? (cdr #'(x))))))"));
        assertEquals("((#f (a b)) (#f (u v a b)))", eval(
            "(define (build stx n) (syntax-case stx () ((x ...) (let ((result #'(x ... a b))) "
            + "(list (pair? (list-tail result n)) (syntax->datum result)))))) "
            + "(list (build #'() 0) (build #'(u v) 2))"));
    }
    @Test void partialListSyntaxPreservesCapturedTailIdentityAndLiteralScope() {
        assertEquals("(#t #t (name a 1 2))", eval(
            "(with-syntax ((x #'name) (tail (list 1 2))) (let ((result #'(x a . tail))) "
            + "(list (pair? (cdr result)) (eq? (cddr result) #'tail) (syntax->datum result))))"));
        try (Engine engine = new Engine()) {
            assertEquals("42", engine.evaluate("tail.ss", "(import (for (rnrs) run expand)) "
                + "(define-syntax call-tail (lambda (s) (syntax-case s () ((_ arg) (cdr #'(arg + 20 22)))))) "
                + "(let ((+ list)) (call-tail ignored))").value.toString());
        }
    }
    @Test void patternBindingsAreLexicallyScopedAndOrdinaryBindingsCanShadowThem() {
        assertEquals("(2 name)",eval("(syntax-case #'name () (x (list (let ((x 2)) x) (syntax->datum #'x))))"));
        error("compile","(syntax-case #'name () (x x))");
        error("compile","(syntax-case #'name () (x (set! x 1)))");
    }
    @Test void ellipsisEscapesCanGenerateOtherPatternMacros() {
        assertEquals("(syntax-rules () ((_ x ...) (list x ...)))",eval("(syntax->datum "
            +"#'(... (syntax-rules () ((_ x ...) (list x ...)))))"));
    }
    @Test void emptyAndFailedMatchesRaiseSyntaxConditionsContainingTheOriginalInput() {
        assertEquals("(#t #f)",eval("(let ((form #'(a b))) (guard (c ((syntax-violation? c) "
            +"(list (eq? form (syntax-violation-form c)) (syntax-violation-subform c)))) "
            +"(syntax-case form () ((x) #'x))))"));
        error("syntax","(syntax-case #'x ())");
    }
    @Test void malformedPatternsAndTemplatesFailBeforeRuntime() {
        for(String source:List.of("(syntax-case #'x (1) (_ 1))","(syntax-case #'x (_) (_ 1))",
            "(syntax-case #'x (...) (_ 1))","(syntax-case #'(1 2) () ((x x) 1))",
            "(syntax-case #'(1) () ((x ...) #'x))","(syntax-case #'(1) () ((x ...) #'(x ... ...)))",
            "#'(x ...)","#'(... x y)","(with-syntax ((x #'a) (x #'b)) #'x)"))error("syntax",source);
        error("syntax","(with-syntax (((x ...) #'(1 2)) ((y ...) #'(3))) #'((x y) ...))");
    }
    @Test void multipleValuesAndTailPositionUseTheExistingVmControlModel() {
        Engine.Result values=new Engine().evaluate("values.ss","(import (rnrs)) (syntax-case #'x () (_ (values 1 2)))");
        assertEquals(List.of("1","2"),values.values.stream().map(Object::toString).collect(java.util.stream.Collectors.toList()));
        Engine.Result tail=new Engine().evaluate("tail.ss","(import (rnrs)) (define (loop n) "
            +"(syntax-case n () (x (if (= n 0) n (loop (- n 1)))))) (loop 10000)");
        assertEquals("0",tail.value.toString()); assertTrue(tail.maxFrames<20);
    }
}
