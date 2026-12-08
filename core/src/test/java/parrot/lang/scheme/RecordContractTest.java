package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecordContractTest {
    private String eval(String program) {
        try (Engine engine=new Engine()) {
            return engine.evaluate("record-contract.ss","(import (rnrs) (rnrs eval)) "+program).value.toString();
        }
    }
    private void invalid(String program) {
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t) (else #f)) "
            +"(eval '"+program+" (environment '(rnrs))) #f)"),program);
    }
    @Test void implicitNamesKeepMacroIntroductionMarksAndAvoidOuterVariables() {
        assertEquals("(42 #t 0 0 0)",eval("(let ((make-t 0) (t? 0) (t-x 0)) "
            +"(define-syntax go (syntax-rules () ((_ value) (let () "
            +"(define-record-type t (fields x)) (let ((r (make-t value))) (list (t-x r) (t? r))))))) "
            +"(append (go 42) (list make-t t? t-x)))"));
    }
    @Test void implicitMutableNamesKeepTheRecordContextInBothMacroEngines() {
        for (String transformer:List.of(
            "(syntax-rules () ((_ v) (let () (define-record-type t (fields (mutable x))) "
                +"(define r (make-t v)) (t-x-set! r 42) (list (t-x r) (t? r)))))",
            "(lambda (stx) (syntax-case stx () ((_ v) #'(let () "
                +"(define-record-type t (fields (mutable x))) (define r (make-t v)) "
                +"(t-x-set! r 42) (list (t-x r) (t? r))))))")) {
            assertEquals("(42 #t)",eval("(let ((make-t 0) (t? 0) (t-x 0) (t-x-set! 0)) "
                +"(define-syntax go "+transformer+") (go 7))"),transformer);
        }
    }
    @Test void nestedIntroductionsAndRepeatedExpansionsKeepIndependentRecords() {
        assertEquals("(1 2 #f #f)",eval(
            "(define-syntax make (syntax-rules () ((_ value) (let () "
            +"(define-record-type t (fields x)) (let ((r (make-t value))) (list r t? t-x)))))) "
            +"(define-syntax twice (syntax-rules () ((_ x y) (list (make x) (make y))))) "
            +"(define rs (twice 1 2)) (define a (car rs)) (define b (cadr rs)) "
            +"(list ((caddr a) (car a)) ((caddr b) (car b)) "
            +"((cadr a) (car b)) ((cadr b) (car a)))"));
    }
    @Test void mixedContextMutableNamesFollowTheRecordRatherThanTheField() {
        for (String engine:List.of("rules","case")) {
            String fieldPattern="((_ field) (let () (define-record-type t (fields (mutable field))) "
                +"(define r (make-t 1)) (t-x-set! r 42) (t-x r)))";
            String typePattern="((_ type maker getter setter) (let () "
                +"(define-record-type type (fields (mutable x))) "
                +"(define r (maker 1)) (setter r 42) (getter r)))";
            for (String pattern:List.of(fieldPattern,typePattern)) {
                String transform=engine.equals("rules") ? "(syntax-rules () "+pattern+")"
                    : "(lambda (stx) (syntax-case stx () "+pattern.replace(" (let ()"," #'(let ()")+"))";
                String invocation=pattern.equals(fieldPattern) ? "(build x)" : "(build t make-t t-x t-x-set!)";
                assertEquals("42",eval("(let ((t-x-set! 0)) (define-syntax build "+transform+") "+invocation+")"),
                    engine+":"+pattern);
            }
        }
    }
    @Test void implicitNamesMatchExplicitContextualNamesWithCapturedTypeAndFieldNames() {
        assertEquals("(42 #t)",eval("(define-syntax build (syntax-rules () "
            +"((_ type field maker getter pred) (let () (define-record-type type (fields field)) "
            +"(define r (maker 42)) (list (getter r) (pred r)))))) "
            +"(build t x make-t t-x t?)"));
        assertEquals("42",eval("(define-syntax build (syntax-rules () "
            +"((_ field) (let () (define-record-type t (fields field)) "
            +"(t-x (make-t 42)))))) (build x)"));
        assertEquals("42",eval("(define-syntax build (syntax-rules () "
            +"((_ type maker getter) (let () (define-record-type type (fields x)) "
            +"(getter (maker 42)))))) (build t make-t t-x)"));
    }
    @Test void importedRecordMacrosRetainImplicitNamesAcrossRenamingAndEval() {
        String library="(library (record maker) (export build) (import (rnrs)) "
            +"(define-syntax build (syntax-rules () ((_ v) (let () "
            +"(define-record-type t (fields (mutable x))) (define r (make-t v)) "
            +"(t-x-set! r (+ (t-x r) 1)) (list (t-x r) (t? r)))))))";
        try (Engine engine=new Engine(text->{},Map.of("maker.sls",library))) {
            assertEquals("((42 #t) (43 #t))",engine.evaluate("library-record-contract.ss",
                "(import (rnrs) (rnrs eval) (rename (record maker) (build construct))) "
                +"(list (let ((make-t 0) (t-x 0) (t-x-set! 0) (t? 0)) (construct 41)) "
                +"(eval '(let ((make-t 0) (t-x 0) (t-x-set! 0) (t? 0)) (build 42)) "
                +"(environment '(rnrs) '(record maker))))").value.toString());
        }
    }
    @Test void explicitSyntacticProtocolsMustBeProceduresIncludingFalse() {
        for(String bad:List.of("#f","0","'not-a-procedure","'#()")) {
            invalid("(let () (define-record-type t (fields x) (protocol "+bad+")) (make-t 1))");
            invalid("(let () (define-record-type t (fields x)) "
                +"(define-record-type u (parent t) (fields y) (protocol "+bad+")) (make-u 1 2))");
            invalid("(let () (define-record-type t (fields x)) (define-record-type u "
                +"(parent-rtd (record-type-descriptor t) (record-constructor-descriptor t)) "
                +"(fields y) (protocol "+bad+")) (make-u 1 2))");
        }
        assertEquals("42",eval("(define-record-type t (fields x)) (t-x (make-t 42))"));
    }
    @Test void parentRtdClauseSupportsDefaultsAndValidatesExplicitDescriptors() {
        assertEquals("1",eval("(define-record-type t (parent-rtd #f #f) (fields x)) (t-x (make-t 1))"));
        assertEquals("(1 2)",eval("(define-record-type t (fields x)) (define-record-type u "
            +"(parent-rtd (record-type-descriptor t) #f) (fields y)) (define r (make-u 1 2)) (list (t-x r) (u-y r))"));
        invalid("(let () (define-record-type base) (define-record-type t "
            +"(parent-rtd #f (record-constructor-descriptor base))) (make-t))");
        invalid("(let () (define-record-type t (parent-rtd 0 #f)) (make-t))");
        invalid("(let () (define-record-type base) (define-record-type t "
            +"(parent-rtd (record-type-descriptor base) 0)) (make-t))");
        invalid("(let () (define-record-type t) (define-record-type other) (define-record-type u "
            +"(parent-rtd (record-type-descriptor t) (record-constructor-descriptor other))) (make-u))");
        assertEquals("(41 42)",eval("(define-record-type t (fields x)) "
            +"(define-record-type u (parent-rtd (record-type-descriptor t) "
            +"(record-constructor-descriptor t)) (fields y)) (define r (make-u 41 42)) (list (t-x r) (u-y r))"));
    }
    @Test void syntacticExpressionsRunOnceAndProtocolsCanReferToOtherGeneratedBindings() {
        assertEquals("(42 #t (cd expression protocol rtd))",eval(
            "(define events '()) (define-record-type t (fields x)) "
            +"(define-record-type u (fields y) (parent-rtd "
            +"(begin (set! events (cons 'rtd events)) (record-type-descriptor t)) "
            +"(begin (set! events (cons 'cd events)) (record-constructor-descriptor t))) "
            +"(protocol (begin (set! events (cons 'expression events)) "
            +"(lambda (n) (set! events (cons 'protocol events)) "
            +"(lambda (x) (let ((r ((n x) 1))) (if (u? r) r (assertion-violation #f \"bad\")))))))) "
            +"(define r (make-u 42)) (list (t-x r) (u? r) "
            +"(list-sort (lambda (a b) (string<? (symbol->string a) (symbol->string b))) events))"));
    }
    @Test void proceduralDefaultsAndCustomProtocolsKeepSeparateContracts() {
        assertEquals("(41 42)",eval("(define t (make-record-type-descriptor 't #f #f #f #f '#((immutable x)))) "
            +"(define u (make-record-type-descriptor 'u t #f #f #f '#((immutable y)))) "
            +"(define tc (make-record-constructor-descriptor t #f #f)) "
            +"(define uc (make-record-constructor-descriptor u tc "
            +"(lambda (n) (lambda (v) ((n v) (+ v 1)))))) "
            +"(define r ((record-constructor uc) 41)) (list ((record-accessor t 0) r) ((record-accessor u 0) r))"));
        assertEquals("#t",eval("(let* ((t (make-record-type-descriptor 't #f #f #f #f '#())) "
            +"(u (make-record-type-descriptor 'u t #f #f #f '#()))) "
            +"(let ((make (record-constructor (make-record-constructor-descriptor u #f "
            +"(lambda (n) (lambda () ((n)))))))) ((record-predicate u) (make))))"));
    }
    @Test void nongenerativeCompatibilityChecksEveryComponentButIgnoresDisplayName() {
        String first="(make-record-type-descriptor 'one #f 'same #f #f '#((mutable x) (immutable x))) ";
        assertEquals("#t",eval("(define a "+first+") (eqv? a "
            +"(make-record-type-descriptor 'other #f 'same #f #f '#((mutable x) (immutable x))))"));
        for(String fields:List.of("'#()","'#((mutable x))","'#((immutable x) (immutable x))",
                "'#((mutable y) (immutable x))","'#((mutable x) (immutable y))")) {
            invalid("(begin "+first+"(make-record-type-descriptor 'two #f 'same #f #f "+fields+"))");
        }
        for(String flags:List.of("#t #f","#f #t","#t #t")) {
            invalid("(begin "+first+"(make-record-type-descriptor 'two #f 'same "+flags+" '#((mutable x) (immutable x))))");
        }
        invalid("(let ((p (make-record-type-descriptor 'p #f #f #f #f '#()))) "
            +first+"(make-record-type-descriptor 'two p 'same #f #f '#((mutable x) (immutable x))))");
    }
    @Test void inheritedMutableFieldsGiveEachConstructorCallFreshStorage() {
        assertEquals("((#t #t) (#f #f) (#f #f) 42 7)", eval(
            "(define-record-type base (fields (mutable x))) "
            + "(define-record-type leaf (parent base) (fields tag)) "
            + "(define a (make-leaf 7 't)) (define alias a) (define b (make-leaf 7 't)) "
            + "(define base-instance (make-base 7)) "
            + "(define (compare a b) (list (eq? a b) (eqv? a b))) "
            + "(let ((same (compare a alias)) (fresh (compare a b)) (types (compare a base-instance))) "
            + "  (base-x-set! alias 42) (list same fresh types (base-x a) (base-x b)))"));
    }

    @Test void immutableRecordIdentityPermitsBothChoicesOnlyForEquivalentFields() {
        assertEquals("((#t #t) (#f #f) (#f #f) #t #t)", eval(
            "(define-record-type point (fields x)) (define-record-type marker (fields x)) "
            + "(define shared (cons 1 2)) (define a (make-point shared)) "
            + "(define b (make-point shared)) (define c (make-point (cons 1 2))) "
            + "(define other (make-marker shared)) "
            + "(define (compare a b) (list (eq? a b) (eqv? a b))) "
            + "(list (compare a a) (compare a c) (compare a other) "
            + "      (boolean? (eqv? a b)) (eq? (eq? a b) (eqv? a b)))"));
    }

    @Test void fullUidRegistryStillAllowsFreshTypesInTheSameSession() {
        try (Engine engine = new Engine(); Engine.Interaction session = engine.interaction()) {
            session.evaluate("register.ss", "(import (rnrs)) "
                + "(define (descriptor uid) (make-record-type-descriptor 'event #f uid #f #f '#())) "
                + "(define first (descriptor 'first)) "
                + "(do ((i 1 (+ i 1))) ((= i 4096)) (descriptor (string->symbol (number->string i))))");
            assertEquals("#t", Engine.write(session.evaluate("full.ss",
                "(guard (c ((implementation-restriction-violation? c) #t)) (descriptor 'extra) #f)").value));
            assertEquals("(#t #t #f 42)", Engine.write(session.evaluate("use.ss",
                "(define (local value) (define-record-type item (fields x)) (item-x (make-item value))) "
                + "(let ((a (descriptor #f)) (b (descriptor #f))) "
                + "  (list (eqv? first (descriptor 'first)) (record-type-generative? a) "
                + "        (eqv? a b) (local 42)))").value));
        }
    }
    @Test void descriptorDomainsAndIndexesAlwaysRaiseSchemeAssertions() {
        for(String call:List.of("(make-record-type-descriptor 1 #f #f #f #f '#())",
                "(make-record-type-descriptor 't 1 #f #f #f '#())",
                "(make-record-type-descriptor 't #f 1 #f #f '#())",
                "(make-record-type-descriptor 't #f #f 1 #f '#())",
                "(make-record-type-descriptor 't #f #f #f 1 '#())",
                "(make-record-type-descriptor 't #f #f #f #f '((immutable x)))",
                "(make-record-type-descriptor 't #f #f #f #f '#((readonly x)))",
                "(make-record-type-descriptor 't #f #f #f #f '#((mutable 1)))",
                "(make-record-type-descriptor 't #f #f #f #f '#((mutable x extra)))",
                "(make-record-type-descriptor 't #f #f #f #f '#((mutable . x)))")) invalid(call);
        for(String index:List.of("-1","1","1/2","0.0","'x")) {
            for(String proc:List.of("record-accessor","record-mutator","record-field-mutable?"))
                invalid("(let ((t (make-record-type-descriptor 't #f #f #f #f '#((mutable x))))) ("+proc+" t "+index+"))");
        }
    }
    @Test void inheritedFieldOffsetsAndMutationMatchAnIndependentLayoutOracle() {
        for(int width=0;width<=3;width++) for(int depth=1;depth<=4;depth++) {
            StringBuilder p=new StringBuilder();
            for(int level=0;level<depth;level++) {
                p.append("(define t").append(level).append(" (make-record-type-descriptor 't")
                    .append(level).append(' ').append(level==0 ? "#f" : "t"+(level-1)).append(" #f #f #f '#(");
                for(int f=0;f<width;f++)p.append("(mutable same)");
                p.append("))) ");
            }
            p.append("(define r ((record-constructor (make-record-constructor-descriptor t")
                .append(depth-1).append(" #f #f))");
            for(int i=0;i<width*depth;i++)p.append(' ').append(i);
            p.append(")) ");
            for(int l=0;l<depth;l++)for(int f=0;f<width;f++)
                p.append("((record-mutator t").append(l).append(' ').append(f).append(") r ").append(100+l*width+f).append(") ");
            p.append("(list ");
            StringBuilder expected=new StringBuilder("(");
            for(int l=0;l<depth;l++)for(int f=0;f<width;f++) {
                p.append("((record-accessor t").append(l).append(' ').append(f).append(") r) ");
                if(expected.length()>1)expected.append(' ');
                expected.append(100+l*width+f);
            }
            p.append(')'); expected.append(')');
            assertEquals(expected.toString(),eval(p.toString()),"width="+width+",depth="+depth);
        }
    }
}
