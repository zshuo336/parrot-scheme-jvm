package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProceduralTransformerTest {
    private static final String IMPORTS="(import (for (rnrs) run expand) (rnrs mutable-pairs)) ";
    private String eval(String source) {
        try(Engine engine=new Engine()) { return engine.evaluate("transformers.ss",IMPORTS+source).value.toString(); }
    }
    private void error(String code,String source) {
        assertEquals(code,assertThrows(Source.Error.class,()->eval(source)).code);
    }
    @Test void lambdaTransformersUseSyntaxCaseAndTheFullVm() {
        assertEquals("42",eval("(define-syntax twice (lambda (s) (syntax-case s () ((_ e) #'(+ e e))))) (twice 21)"));
        assertEquals("42",eval("(define-syntax constant (lambda (s) (call/cc (lambda (k) (k #'42))))) constant"));
    }
    @Test void introducedBindingsAndFreeReferencesRemainHygienic() {
        assertEquals("(2 100 3)",eval("(define x 3) (define-syntax swap (lambda (s) "
            +"(syntax-case s () ((_ v) #'(let ((temporary 2)) (set! v temporary)))))) "
            +"(define-syntax get-x (lambda (s) #'x)) (let ((temporary 100) (x 1)) "
            +"(swap x) (list x temporary (get-x)))"));
        assertEquals("11",eval("(let ((x 11)) (let-syntax ((get (lambda (s) #'x))) (let ((x 99)) (get))))"));
    }
    @Test void transformerClosuresPreserveMutableStateAcrossApplications() {
        assertEquals("(1 2 3)",eval("(define-syntax serial (let ((n 0)) (lambda (s) (set! n (+ n 1)) "
            +"(syntax-case s () ((k) (datum->syntax #'k n)))))) (list (serial) (serial) (serial))"));
    }
    @Test void variableTransformersExpandReadCallAndAssignmentUses() {
        assertEquals("(9 9)",eval("(define cell (cons 1 2)) (define-syntax v (make-variable-transformer "
            +"(lambda (s) (syntax-case s (set!) ((set! _ e) #'(set-car! cell e)) "
            +"(id (identifier? #'id) #'(car cell)) ((_ e) #'(+ (car cell) e)))))) "
            +"(set! v 9) (list v (v 0))"));
        error("compile","(define-syntax v (lambda (s) #'1)) (set! v 2)");
    }
    @Test void datumToSyntaxCanIntroduceAnIntentionalCapturingBinding() {
        assertEquals("17",eval("(define-syntax loop (lambda (s) (syntax-case s () ((k body ...) "
            +"(with-syntax ((break (datum->syntax #'k 'break))) #'(call/cc (lambda (break) body ...))))))) "
            +"(loop (break 17))"));
    }
    @Test void temporariesBindOnceAndDoNotCaptureUserVariables() {
        assertEquals("(2 100 1)",eval("(define-syntax once (lambda (s) (syntax-case s () ((_ e) "
            +"(with-syntax (((t) (generate-temporaries #'(e)))) #'(let ((t e)) (+ t t))))))) "
            +"(let ((temporary 100) (n 0)) (list (once (begin (set! n (+ n 1)) n)) temporary n))"));
    }
    @Test void boundAndFreeIdentityDistinguishInputFromIntroducedIdentifiers() {
        assertEquals("(#t #f)",eval("(let ((fred 17)) (define-syntax a (lambda (s) "
            +"(syntax-case s () ((_ id) #'(b id fred))))) (define-syntax b (lambda (s) "
            +"(syntax-case s () ((_ id1 id2) #`(list #,(free-identifier=? #'id1 #'id2) "
            +"#,(bound-identifier=? #'id1 #'id2)))))) (a fred))"));
        assertEquals("#f",eval("(define-syntax same (lambda (s) (syntax-case s () ((_ x) "
            +"(datum->syntax #'x (bound-identifier=? #'x #'a)))))) (same a)"));
    }
    @Test void retainedOriginalInputsHaveTheSameAntimarkAcrossApplications() {
        assertEquals("(#f #t #f #t)",eval("(define-syntax same (let ((saved #f)) (lambda (s) "
            +"(syntax-case s () ((_ id) (let ((result (and saved (bound-identifier=? saved #'id)))) "
            +"(set! saved #'id) (datum->syntax #'id result))))))) "
            +"(list (same x) (same x) (same y) (same y))"));
    }
    @Test void retainedInputsIgnoreLexicalSubstitutionsOnlyForBoundComparison() {
        assertEquals("#t",eval("(define-syntax compare (let ((saved #f)) (lambda (s) "
            +"(syntax-case s () ((_ id) (let ((result (and saved (list "
            +"(bound-identifier=? saved #'id) (free-identifier=? saved #'id))))) "
            +"(set! saved #'id) (datum->syntax #'id (list 'quote result)))))))) "
            +"(let ((x 1)) (let ((results (list (compare x) (let ((x 2)) (compare x))))) "
            +"(or (equal? results '(#f (#t #f))) (equal? results '((#t #f) #f)))))"));
    }
    @Test void retainedIntroductionsMatchWithinOneApplicationAndDifferAcrossApplications() {
        assertEquals("((#f #t) (#f #t))",eval("(define-syntax same (let ((saved #f)) (lambda (s) "
            +"(syntax-case s () ((_ id) (let ((result (and saved (bound-identifier=? saved #'id)))) "
            +"(set! saved #'id) (datum->syntax #'id result))))))) "
            +"(define-syntax introduce (syntax-rules () ((_) (list (same x) (same x))))) "
            +"(list (introduce) (introduce))"));
    }
    @Test void datumToSyntaxRetainsTheAntimarkOfAPreviousApplication() {
        assertEquals("(#f #t)",eval("(define-syntax compare (let ((saved #f)) (lambda (s) "
            +"(syntax-case s () ((_ id) (let ((result (and saved "
            +"(bound-identifier=? (datum->syntax saved 'y) #'id)))) "
            +"(set! saved #'id) (datum->syntax #'id result))))))) (list (compare x) (compare y))"));
    }
    @Test void exportedProceduralTransformersRetainPrivateBindingsAcrossImportRenaming() {
        Map<String,String> sources=Map.of("private.sls","(library (private) (export get) (import (for (rnrs) run expand)) "
            +"(define secret 41) (define-syntax get (lambda (s) #'(+ secret 1))))");
        try(Engine engine=new Engine(text->{},sources)) {
            assertEquals("42",engine.evaluate("client.ss","(import (rnrs) (rename (private) (get answer))) "
                +"(let ((secret 100) (+ #f)) (answer))").value.toString());
        }
    }
    @Test void returnedSyntaxCanIntroduceDefinitionsAndInvokeOtherMacros() {
        assertEquals("42",eval("(define-syntax declaration (lambda (s) (syntax-case s () "
            +"((_ name value) #'(begin (define name value)))))) (declaration answer 42) answer"));
        assertEquals("42",eval("(letrec-syntax ((a (lambda (s) #'(b))) (b (lambda (s) #'42))) (a))"));
    }
    @Test void malformedTransformersAndUnwrappedSymbolsAreRejected() {
        error("syntax","(define-syntax m 1) (m)");
        error("syntax","(define-syntax m (lambda (s) 'x)) (m)");
        error("syntax","(define-syntax m (lambda (s) (values #'1 #'2))) (m)");
        error("syntax","(define-syntax m (lambda (s) (syntax-violation 'm \"bad input\" s))) (m)");
        error("syntax","(define-syntax m (lambda (s) (exit 0))) (m)");
        error("resource","(define-syntax m (lambda (s) (let loop () (loop)))) (m)");
    }
    @Test void quasiSyntaxEvaluatesUnsyntaxAndSplicesIntoListsVectorsAndDottedTails() {
        assertEquals("((a b c d) #(a b c d) (a . tail) (a b c))",eval("(let ((b #'b) (cs (list #'c #'d))) "
            +"(list (syntax->datum #`(a #,b #,@cs)) (syntax->datum #`#(a #,b #,@cs)) "
            +"(syntax->datum #`(a . #, #'tail)) "
            +"(syntax->datum (quasisyntax (a (unsyntax #'b #'c) (unsyntax-splicing))))))"));
    }
    @Test void nestedQuasiSyntaxOnlyEvaluatesAtTheCorrespondingDepth() {
        assertEquals("(a (quasisyntax (b (unsyntax x) (unsyntax name))))",eval("(let ((x #'name)) "
            +"(syntax->datum #`(a #`(b #,x #,#,x))))"));
        for(String source:List.of("#,1","#,@'(1)","#`#,@'(1)","(quasisyntax (unsyntax))",
            "(quasisyntax (unsyntax 1 2))","#`(a . #,@'(1))"))error("compile",source);
        error("syntax","#`(a #,@#'not-a-list)");
    }
    @Test void derivedTransformersCanBeReturnedByArbitraryExpressions() {
        assertEquals("(1 2 3)",eval("(define-syntax items (let ((ignored 1)) (syntax-rules () ((_ x ...) (list x ...))))) (items 1 2 3)"));
        assertEquals("42",eval("(define-syntax v (let () (identifier-syntax 42))) v"));
        assertEquals("9",eval("(define p (cons 1 2)) (define-syntax v (let () "
            +"(identifier-syntax (name (car p)) ((set! target value) (set-car! p value))))) (set! v 9) v"));
        error("syntax","(define-syntax m (syntax-rules ())) (m)");
        error("syntax","(define-syntax m (let () (syntax-rules ()))) (m)");
    }
    @Test void expansionOutputPrecedesRuntimeOutputOnTheConfiguredHostStreams() {
        StringBuilder output=new StringBuilder();
        try(Engine engine=new Engine(output::append)) {
            assertEquals("42",engine.evaluate("output.ss",IMPORTS+"(define-syntax m (begin (display \"init;\") "
                +"(lambda (s) (display \"expand;\") #'42))) (display \"runtime;\") (m)").value.toString());
        }
        assertEquals("init;expand;runtime;",output.toString());
        java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream(),err=new java.io.ByteArrayOutputStream();
        HostIO io=new HostIO(java.io.InputStream.nullInputStream(),out,err);
        try(Engine engine=new Engine(io,Map.of())) {
            engine.evaluate("streams.ss",IMPORTS+"(define-syntax m (lambda (s) "
                +"(display \"macro-error\" (current-error-port)) #'42)) (display \"runtime\") (m)");
        }
        assertEquals("runtime",out.toString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("macro-error",err.toString(java.nio.charset.StandardCharsets.UTF_8));
    }
    @Test void failedLibraryExportsDoNotScheduleTheirBodiesDuringLaterEnvironmentCreation() {
        Map<String,String> libraries=Map.of("invalid.sls","(library (invalid) (export missing) (import (for (rnrs) run expand)) "
            +"(define-syntax m (lambda (s) #'42)) (display \"invalid-body\"))");
        StringBuilder output=new StringBuilder();
        try(Engine engine=new Engine(output::append,libraries)) {
            assertEquals("rejected",engine.evaluate("client.ss","(import (rnrs) (rnrs eval)) "
                +"(let ((result (guard (c (else 'rejected)) (environment '(invalid))))) "
                +"(environment '(rnrs)) result)").value.toString());
        }
        assertEquals("",output.toString());
    }
}
