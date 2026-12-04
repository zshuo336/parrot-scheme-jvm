package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConditionContractTest {
    private String eval(String body) {
        try (Engine engine=new Engine()) {
            return engine.evaluate("condition-contract.ss","(import (rnrs) (rnrs eval)) "+body).value.toString();
        }
    }
    @Test void componentsFlattenWithoutCopyingOrReorderingSimpleConditions() {
        assertEquals("(#t #t #t #t #f)",eval("(define a (make-message-condition \"a\")) "
            +"(define b (make-error)) (define c (condition (condition) (condition a b) a)) "
            +"(define parts (simple-conditions c)) (list (eq? a (car parts)) (eq? b (cadr parts)) "
            +"(eq? a (caddr parts)) (condition? (condition)) "
            +"((condition-predicate (record-type-descriptor &condition)) (condition)))"));
        assertEquals("(#t #f #f #f)",eval("(define c (condition)) "
            +"(list (null? (simple-conditions c)) (record? c) (record? (condition (make-error) (make-warning))) "
            +"(condition? 'not-a-condition))"));
    }
    @Test void opaqueConditionSubtypesRemainConditionsAndCanBeInspectedByTheirOwnOperations() {
        assertEquals("(#f #t #t 42 #t)",eval("(define-record-type (&hidden make-hidden hidden?) "
            +"(parent &condition) (opaque #t) (fields (immutable x hidden-x))) "
            +"(define r (make-hidden 42)) (define c (condition (make-warning) r)) "
            +"(list (record? r) (condition? r) ((condition-predicate (record-type-descriptor &hidden)) c) "
            +"((condition-accessor (record-type-descriptor &hidden) hidden-x) c) "
            +"(eq? r (car (simple-conditions r))))"));
    }
    @Test void inheritedDuplicateFieldsRemainImmutableAndSelectTheFirstMatchingComponent() {
        assertEquals("(1 2 5 #f #f #f)",eval("(define-condition-type &a &condition make-a a? (x a-x)) "
            +"(define-condition-type &b &a make-b b? (x b-x)) "
            +"(define-condition-type &c &b make-c c? (x c-x)) "
            +"(define c (condition (make-b 1 2) (make-c 3 4 5))) "
            +"(list (a-x c) (b-x c) (c-x c) (record-field-mutable? (record-type-descriptor &c) 0) "
            +"(record-type-sealed? (record-type-descriptor &c)) (record-type-opaque? (record-type-descriptor &c)))"));
    }
    @Test void standardConditionHierarchyMatchesIndependentParentChains() {
        String[][] types={
            {"message","condition","make-message-condition 'message","message-condition?"},
            {"warning","condition","make-warning","warning?"},
            {"serious","condition","make-serious-condition","serious-condition?"},
            {"error","serious","make-error","error?"},
            {"violation","serious","make-violation","violation?"},
            {"assertion","violation","make-assertion-violation","assertion-violation?"},
            {"irritants","condition","make-irritants-condition '(1 2)","irritants-condition?"},
            {"who","condition","make-who-condition 'source","who-condition?"},
            {"non-continuable","violation","make-non-continuable-violation","non-continuable-violation?"},
            {"implementation-restriction","violation","make-implementation-restriction-violation","implementation-restriction-violation?"},
            {"lexical","violation","make-lexical-violation","lexical-violation?"},
            {"no-infinities","implementation-restriction","make-no-infinities-violation","no-infinities-violation?"},
            {"no-nans","implementation-restriction","make-no-nans-violation","no-nans-violation?"},
            {"syntax","violation","make-syntax-violation 'form 'subform","syntax-violation?"},
            {"undefined","violation","make-undefined-violation","undefined-violation?"},
            {"i/o","error","make-i/o-error","i/o-error?"},
            {"i/o-read","i/o","make-i/o-read-error","i/o-read-error?"},
            {"i/o-write","i/o","make-i/o-write-error","i/o-write-error?"},
            {"i/o-invalid-position","i/o","make-i/o-invalid-position-error 12","i/o-invalid-position-error?"},
            {"i/o-filename","i/o","make-i/o-filename-error \"file\"","i/o-filename-error?"},
            {"i/o-file-protection","i/o-filename","make-i/o-file-protection-error \"file\"","i/o-file-protection-error?"},
            {"i/o-file-is-read-only","i/o-file-protection","make-i/o-file-is-read-only-error \"file\"","i/o-file-is-read-only-error?"},
            {"i/o-file-already-exists","i/o-filename","make-i/o-file-already-exists-error \"file\"","i/o-file-already-exists-error?"},
            {"i/o-file-does-not-exist","i/o-filename","make-i/o-file-does-not-exist-error \"file\"","i/o-file-does-not-exist-error?"},
            {"i/o-port","i/o","make-i/o-port-error (current-output-port)","i/o-port-error?"},
            {"i/o-decoding","i/o-port","make-i/o-decoding-error (current-input-port)","i/o-decoding-error?"},
            {"i/o-encoding","i/o-port","make-i/o-encoding-error (current-output-port) #\\x","i/o-encoding-error?"}
        };
        Map<String,String> parents=new java.util.HashMap<>();
        for (String[] type:types) parents.put(type[0],type[1]);
        StringBuilder body=new StringBuilder("(define vals (list ");
        for (String[] type:types) body.append('(').append(type[2]).append(") ");
        body.append(")) (define predicates (list ");
        for (String[] type:types) body.append(type[3]).append(' ');
        body.append(")) (list ");
        StringBuilder expected=new StringBuilder("(");
        for (int i=0;i<types.length;i++) {
            if (i>0) expected.append(' ');
            expected.append('(');
            body.append("(map (lambda (p) (p (list-ref vals ").append(i).append("))) predicates) ");
            for (int j=0;j<types.length;j++) {
                boolean match=false;
                for (String ancestor=types[i][0];ancestor!=null;ancestor=parents.get(ancestor))
                    if (ancestor.equals(types[j][0])) match=true;
                if (j>0) expected.append(' ');
                expected.append(match?"#t":"#f");
            }
            expected.append(')');
        }
        body.append(')'); expected.append(')');
        assertEquals(expected.toString(),eval(body.toString()));
    }
    @Test void conditionOperationDomainsRaiseAssertionsWithoutCallingAnAccessorOnMissingComponents() {
        for (String expression:List.of("(condition 1)","(condition (make-error) #f)","(simple-conditions 'x)",
                "(condition-predicate 1)","(condition-predicate (make-record-type-descriptor 'x #f #f #f #f '#()))",
                "(condition-accessor 1 values)","(condition-accessor (record-type-descriptor &message) 0)",
                "((condition-accessor (record-type-descriptor &message) values) (make-error))",
                "(condition-message (condition))","((condition-predicate (record-type-descriptor &message)))")) {
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t) (else #f)) "+expression+" #f)"),expression);
        }
        assertEquals("(#t 0)",eval("(define calls 0) (define access (condition-accessor (record-type-descriptor &message) "
            +"(lambda (r) (set! calls (+ calls 1)) 1))) "
            +"(list (guard (c ((assertion-violation? c) #t)) (access (make-error))) calls)"));
    }
    @Test void conditionSyntaxRequiresIdentifiersAndDistinctGeneratedBindings() {
        for (String form:List.of("(define-condition-type 1 &condition make-t t?)",
                "(define-condition-type &t 1 make-t t?)","(define-condition-type &t &condition 1 t?)",
                "(define-condition-type &t &condition make-t 1)",
                "(define-condition-type &t &condition make-t t? (1 get))",
                "(define-condition-type &t &condition make-t t? (x 1))",
                "(define-condition-type &t &condition make-t t? (x get extra))",
                "(define-condition-type &t &condition make-t t? (x . get))",
                "(define-condition-type &t &condition same same)",
                "(define-condition-type &t &condition make-t t? (x get) (y get))"))
            assertEquals("#t",eval("(guard (c ((syntax-violation? c) #t) (else #f)) "
                +"(eval '(let () "+form+" #t) (environment '(rnrs))) #f)"),form);
        assertEquals("(1 2)",eval("(define-condition-type &t &condition make-t t? (same first) (same second)) "
            +"(define c (make-t 1 2)) (list (first c) (second c))"));
    }
    @Test void standardConditionConstructorsCheckAllRequiredFieldCounts() {
        assertEquals("#t",eval("(define groups (list "
            +"(cons 0 (list make-warning make-serious-condition make-error make-violation "
            +"make-assertion-violation make-non-continuable-violation make-implementation-restriction-violation "
            +"make-lexical-violation make-no-infinities-violation make-no-nans-violation make-undefined-violation "
            +"make-i/o-error make-i/o-read-error make-i/o-write-error)) "
            +"(cons 1 (list make-message-condition make-irritants-condition make-who-condition "
            +"make-i/o-invalid-position-error make-i/o-filename-error make-i/o-file-protection-error "
            +"make-i/o-file-is-read-only-error make-i/o-file-already-exists-error "
            +"make-i/o-file-does-not-exist-error make-i/o-port-error make-i/o-decoding-error)) "
            +"(cons 2 (list make-syntax-violation make-i/o-encoding-error)))) "
            +"(define (args n) (if (= n 0) '() (cons #f (args (- n 1))))) "
            +"(for-all (lambda (group) (for-all (lambda (p) (for-all (lambda (n) "
            +"(guard (c ((assertion-violation? c) #t) (else #f)) (apply p (args n)) #f)) "
            +"(if (= (car group) 0) '(1) (list (- (car group) 1) (+ (car group) 1))))) (cdr group))) groups)"));
    }
    @Test void conditionFieldsRetainPayloadIdentityWithoutInventingExtraMessageDomains() {
        assertEquals("(#t #t #t #t)",eval("(define p (list 'payload)) "
            +"(list (eq? p (condition-message (make-message-condition p))) "
            +"(eq? p (condition-irritants (make-irritants-condition p))) "
            +"(eq? p (syntax-violation-form (make-syntax-violation p #f))) "
            +"(eq? p (syntax-violation-subform (make-syntax-violation #f p))))"));
    }
    @Test void accessorsResumeMultipleTimesThroughCapturedContinuations() {
        assertEquals("(\"first\" \"second\")",eval("(let ((saved #f) (phase 0) (seen '())) "
            +"(let ((access (condition-accessor (record-type-descriptor &message) "
            +"(lambda (r) (call/cc (lambda (k) (set! saved k) (condition-message r))))))) "
            +"(let ((v (access (make-message-condition \"first\")))) (set! seen (cons v seen)) "
            +"(if (= phase 0) (begin (set! phase 1) (saved \"second\")) (reverse seen)))))"));
    }
    @Test void accessorCallbackHandlersPreserveZeroAndMultipleValues() {
        for (String returned:List.of("(values)","(values 1 2 3)"))
            assertEquals(returned.equals("(values)")?"()":"(1 2 3)",eval(
                "(with-exception-handler (lambda (c) "+returned+") (lambda () "
                +"(call-with-values (lambda () ((condition-accessor (record-type-descriptor &message) "
                +"(lambda (r) (raise-continuable r))) (make-message-condition 'x))) list)))"));
    }
    @Test void continuableHandlersUseThePreviousHandlerThenReinstallThemselves() {
        assertEquals("((111 112) ((inner 1) (outer 1) (inner 2) (outer 2)))",eval(
            "(define events '()) (define (note x) (set! events (cons x events))) "
            +"(define answer (with-exception-handler (lambda (x) (note (list 'outer x)) (+ x 10)) "
            +"(lambda () (with-exception-handler (lambda (x) (note (list 'inner x)) "
            +"(+ 100 (raise-continuable x))) (lambda () (let* ((a (raise-continuable 1)) "
            +"(b (raise-continuable 2))) (list a b))))))) (list answer (reverse events))"));
    }
    @Test void noncontinuableHandlerReturnRaisesForEveryReturnValueCount() {
        for (String result:List.of("(values)","1","(values 1 2 3)"))
            assertEquals("#t",eval("(call/cc (lambda (escape) (with-exception-handler "
                +"(lambda (c) (escape (non-continuable-violation? c))) "
                +"(lambda () (with-exception-handler (lambda (c) "+result+") (lambda () (raise 'x)))))))"));
    }
    @Test void reenteringAHandlerContinuationReinstallsItsOriginalHandlerOnReturn() {
        assertEquals("(13 102)",eval("(let ((saved #f) (phase 0) (seen '())) "
            +"(let ((answer (with-exception-handler (lambda (x) "
            +"(call/cc (lambda (k) (set! saved k) (+ x 1)))) "
            +"(lambda () (+ (raise-continuable 1) (raise-continuable 10)))))) "
            +"(set! seen (cons answer seen)) (if (= phase 0) (begin (set! phase 1) (saved 100)) (reverse seen))))"));
    }
    @Test void guardTestsAndReceiversUseTheOuterDynamicEnvironment() {
        assertEquals("(42 (before after test outer))",eval("(define events '()) "
            +"(define (note x) (set! events (cons x events))) "
            +"(define answer (with-exception-handler (lambda (x) (note 'outer) 40) "
            +"(lambda () (guard (c ((begin (note 'test) #t) => (lambda (x) (+ 2 (raise-continuable 'clause))))) "
            +"(dynamic-wind (lambda () (note 'before)) (lambda () (raise 'body)) (lambda () (note 'after))))))) "
            +"(list answer (reverse events))"));
    }
    @Test void guardReraisesContinuableObjectsInTheOriginalWindEnvironment() {
        assertEquals("(42 (before after before outer after))",eval("(define events '()) "
            +"(define (note x) (set! events (cons x events))) "
            +"(define answer (call/cc (lambda (escape) (with-exception-handler "
            +"(lambda (x) (note 'outer) (escape x)) (lambda () (guard (c ((pair? c) 0)) "
            +"(dynamic-wind (lambda () (note 'before)) (lambda () (raise-continuable 42)) "
            +"(lambda () (note 'after))))))))) (list answer (reverse events))"));
    }
    @Test void guardSupportsZeroValuesAndTailRecursionInHandlerClauses() {
        assertEquals("(() 42)",eval("(list (call-with-values (lambda () (guard (c (else 9)) (values))) list) "
            +"(let loop ((n 20000)) (guard (c ((number? c) (if (= c 0) 42 (loop (- c 1))))) (raise n))))"));
    }
    @Test void handlerAndThunkArityFailuresReachTheInstalledOrPreviousHandler() {
        for (String call:List.of("(with-exception-handler (lambda () 1) (lambda () (raise 1)))",
                "(with-exception-handler (lambda () 1) (lambda () (raise-continuable 1)))",
                "(with-exception-handler (lambda (c) (raise c)) (lambda (x) x))",
                "(with-exception-handler 1 (lambda () 2))"))
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t) (else #f)) "+call+" #f)"),call);
        assertEquals("#t",eval("(guard (c ((non-continuable-violation? c) #t) (else #f)) "
            +"(with-exception-handler values (lambda (x) x)) #f)"));
    }
    @Test void errorAndAssertionConstructExpectedCompoundFieldsAndValidateDomains() {
        assertEquals("((#t #f \"bad\" (1 2) #f #f) (#f #t \"no\" (x) #t source))",eval(
            "(define (inspect thunk) (guard (c (else (list (error? c) (assertion-violation? c) "
            +"(condition-message c) (condition-irritants c) (who-condition? c) "
            +"(if (who-condition? c) (condition-who c) #f)))) (thunk))) "
            +"(list (inspect (lambda () (error #f \"bad\" 1 2))) "
            +"(inspect (lambda () (assertion-violation 'source \"no\" 'x))))"));
        for (String call:List.of("(error 1 \"x\")","(error 'x 1)","(assertion-violation #t \"x\")",
                "(assertion-violation #f 'not-string)"))
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t) (else #f)) "+call+")"));
    }
    @Test void exportedConditionMacrosKeepHygieneAcrossRenamingAndEval() {
        String library="(library (condition build) (export build) (import (rnrs)) "
            +"(define-syntax build (syntax-rules () ((_ n) (let () "
            +"(define-condition-type &custom &error make-custom custom? (x custom-x)) "
            +"(define c (condition (make-custom n) (make-custom 99))) "
            +"(list (custom? c) (custom-x c) (error? c)))))))";
        try (Engine engine=new Engine(t->{},Map.of("condition.sls",library))) {
            assertEquals("((#t 42 #t) (#t 43 #t))",engine.evaluate("condition-library.ss",
                "(import (rnrs) (rnrs eval) (rename (condition build) (build make))) "
                +"(list (let ((make-custom 0) (custom? 0) (custom-x 0)) (make 42)) "
                +"(eval '(build 43) (environment '(rnrs) '(condition build))))").value.toString());
        }
    }
}
