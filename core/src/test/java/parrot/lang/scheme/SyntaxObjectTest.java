package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SyntaxObjectTest {
    private String eval(String source) {
        try(Engine engine=new Engine()) {
            return engine.evaluate("syntax-objects.ss","(import (rnrs) (rnrs mutable-pairs)) "+source).value.toString();
        }
    }
    private void error(String code,String source) {
        assertEquals(code,assertThrows(Source.Error.class,()->eval(source)).code);
    }
    @Test void identifiersAreWrappedSymbolsAndNotRawSymbolsOrOtherWrappedObjects() {
        assertEquals("(#t #f #f #f #f)",eval("(list (identifier? #'x) (identifier? 'x) "
            +"(identifier? #'(x)) (identifier? #'1) (identifier? 1))"));
        assertEquals("#<syntax>",eval("#'x"));
    }
    @Test void syntaxConversionsTraverseListsVectorsDottedTailsAndUnicode() {
        assertEquals("((a #(b \"中文\") . c) (x y . z) #(x (y)))",eval("(list "
            +"(syntax->datum #'(a #(b \"中文\") . c)) "
            +"(syntax->datum (cons #'x (cons #'y #'z))) "
            +"(syntax->datum (vector #'x (list #'y))))"));
        assertEquals("(a #((b . c)))",eval("(syntax->datum (datum->syntax #'here '(a #((b . c)))))"));
    }
    @Test void freeIdentityFollowsLexicalBindingsWhileBoundIdentityFollowsMarks() {
        assertEquals("(#f #t #t #t #f)",eval("(let ((x 1)) (let ((outer #'x)) (let ((x 2)) "
            +"(list (free-identifier=? outer #'x) (bound-identifier=? outer #'x) "
            +"(free-identifier=? #'x #'x) (free-identifier=? #'unbound #'unbound) "
            +"(free-identifier=? #'unbound #'other)))))"));
        assertEquals("(#t #f)",new Engine().evaluate("aliases.ss","(import (rnrs) (rename (only (rnrs) car) (car first))) "
            +"(list (free-identifier=? #'car #'first) (bound-identifier=? #'car #'first))").value.toString());
    }
    @Test void datumToSyntaxUsesTheTemplateContextAndPreservesEmbeddedContexts() {
        assertEquals("(#t #f)",eval("(let ((x 1)) (let ((outer #'x)) (let ((x 2)) "
            +"(list (free-identifier=? outer (datum->syntax outer 'x)) "
            +"(free-identifier=? #'x (datum->syntax outer 'x))))))"));
        Compiler.Code outer=new Compiler.Code(List.of());
        Compiler.Code scope=new Compiler.Code(List.of("x"),outer);
        Source.Span span=new Source.Span("mixed.ss",0,1,1,1);
        SyntaxObjects.Wrapped embedded=new SyntaxObjects.Wrapped(new Datum(new Datum.Symbol("x"),span),scope);
        java.util.Map<String,Value.Procedure> primitives=new java.util.HashMap<>(); SyntaxObjects.install(primitives);
        Value template=new SyntaxObjects.Wrapped(new Datum(new Datum.Symbol("k"),span),outer);
        Value mixed=((Primitives.Native)primitives.get("datum->syntax")).call(List.of(template,Value.list(List.of(embedded),true)),span);
        Value first=new SyntaxObjects(span).listElements(mixed).get(0);
        assertSame(embedded,first);
        assertEquals("(x)",((Primitives.Native)primitives.get("syntax->datum")).call(List.of(mixed),span).toString());
    }
    @Test void temporariesAreIdentifiersWithDistinctBindingsAndAcceptBothListRepresentations() {
        assertEquals("(#t #t #f #f 0 2)",eval("(let* ((ids (generate-temporaries #'(a a))) (x (car ids)) (y (cadr ids))) "
            +"(list (identifier? x) (identifier? y) (bound-identifier=? x y) "
            +"(free-identifier=? x y) (length (generate-temporaries '())) "
            +"(length (generate-temporaries (list #'a #'b)))))"));
    }
    @Test void syntaxViolationPreservesOriginalObjectsAndInferredWho() {
        assertEquals("(#t sample \"bad\" #t #t)",eval("(let ((form #'(sample x)) (sub #'x)) "
            +"(guard (c ((syntax-violation? c) (list (syntax-violation? c) (condition-who c) "
            +"(condition-message c) (eq? form (syntax-violation-form c)) (eq? sub (syntax-violation-subform c))))) "
            +"(syntax-violation #f \"bad\" form sub)))"));
        assertEquals("(sample #f #f)",eval("(list "
            +"(guard (c (else (condition-who c))) (syntax-violation #f \"x\" #'sample)) "
            +"(guard (c (else (who-condition? c))) (syntax-violation #f \"x\" '(sample))) "
            +"(guard (c (else (syntax-violation-subform c))) (syntax-violation 'sample \"x\" #'sample)))"));
    }
    @Test void introducedIdentifiersShareAnExpansionMarkAndDifferAcrossExpansions() {
        assertEquals("(#t #f)",eval("(define-syntax ids (syntax-rules () ((_ ) (list #'x #'x)))) "
            +"(let ((a (ids)) (b (ids))) (list (bound-identifier=? (car a) (cadr a)) "
            +"(bound-identifier=? (car a) (car b))))"));
    }
    @Test void invalidTypesAritiesAndCyclicStructuresFailWithinTheBoundary() {
        for(String source:List.of("(datum->syntax #f 'x)","(bound-identifier=? #'x 'x)","(free-identifier=? 1 #'x)",
            "(generate-temporaries '(x . y))","(generate-temporaries #'(x . y))",
            "(syntax-violation 1 \"x\" #'x)","(syntax-violation #f 1 #'x)"))error("assertion",source);
        error("arity","(identifier?)");
        error("type","(make-variable-transformer 1)");
        error("assertion","(let ((p (list #'x))) (set-cdr! p p) (syntax->datum p))");
        error("assertion","(let ((p (list #'x))) (set-cdr! p p) (generate-temporaries p))");
        error("assertion","(let ((p (list 'x))) (set-cdr! p p) (datum->syntax #'x p))");
        error("assertion","(let ((v (vector #f))) (vector-set! v 0 v) (syntax->datum v))");
    }
    @Test void variableTransformerConstructorHasAnOpaqueRuntimeRepresentation() {
        assertEquals("(#f #<variable-transformer>)",eval("(let ((t (make-variable-transformer (lambda (x) x)))) (list (procedure? t) t))"));
    }
}
