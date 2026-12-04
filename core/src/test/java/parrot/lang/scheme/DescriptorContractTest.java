package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DescriptorContractTest {
    private String eval(String body) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("descriptors.ss", "(import (rnrs) (rnrs eval)) " + body).value.toString();
        }
    }
    private void yes(String body) { assertEquals("#t", eval(body), body); }
    private void rejected(String body) {
        yes("(guard (c ((assertion-violation? c) #t) (else #f)) " + body + " #f)");
    }
    private static final String PREDICATES = "condition? message-condition? warning? serious-condition? error? "
        + "violation? assertion-violation? irritants-condition? who-condition? non-continuable-violation? "
        + "implementation-restriction-violation? lexical-violation? syntax-violation? undefined-violation? "
        + "no-infinities-violation? no-nans-violation? i/o-error? i/o-read-error? i/o-write-error? "
        + "i/o-invalid-position-error? i/o-filename-error? i/o-file-protection-error? i/o-file-is-read-only-error? "
        + "i/o-file-already-exists-error? i/o-file-does-not-exist-error? i/o-port-error? i/o-decoding-error? i/o-encoding-error?";
    @Test void allStandardConditionPredicatesAreTotalAndCheckTheirArity() {
        yes("(for-all (lambda (p) (for-all (lambda (x) (eq? #f (p x))) "
            + "(list #f #t '() 0 'x \"s\" '#() #vu8() values (current-output-port) "
            + "(make-record-type-descriptor 't #f #f #f #f '#())))) (list " + PREDICATES + "))");
        for (String p : PREDICATES.split(" ")) {
            rejected("(" + p + ")"); rejected("(" + p + " #f #f)");
        }
    }
    @Test void standardConditionFieldsSelectTheFirstSubtypeAndRetainEveryPayload() {
        String[][] rows = {
            {"make-message-condition p", "condition-message"},
            {"make-irritants-condition p", "condition-irritants"}, {"make-who-condition p", "condition-who"},
            {"make-syntax-violation p #f", "syntax-violation-form"},
            {"make-syntax-violation #f p", "syntax-violation-subform"},
            {"make-i/o-invalid-position-error p", "i/o-error-position"},
            {"make-i/o-filename-error p", "i/o-error-filename"},
            {"make-i/o-file-protection-error p", "i/o-error-filename"},
            {"make-i/o-file-is-read-only-error p", "i/o-error-filename"},
            {"make-i/o-file-already-exists-error p", "i/o-error-filename"},
            {"make-i/o-file-does-not-exist-error p", "i/o-error-filename"},
            {"make-i/o-port-error p", "i/o-error-port"}, {"make-i/o-decoding-error p", "i/o-error-port"},
            {"make-i/o-encoding-error p #f", "i/o-error-port"},
            {"make-i/o-encoding-error #f p", "i/o-encoding-error-char"}
        };
        for (String[] row : rows) {
            yes("(let* ((p (vector 'payload)) (a (" + row[0] + ")) (b (" + row[0].replace(" p", " #f") + "))) "
                + "(eq? p (" + row[1] + " (condition (make-warning) a b))))");
            for (String call : List.of("(" + row[1] + ")", "(" + row[1] + " #f #f)",
                    "(" + row[1] + " #f)", "(" + row[1] + " (condition))", "(" + row[1] + " (make-warning))")) rejected(call);
        }
    }
    @Test void compoundConditionAndGeneratedOperationsCheckAllPublicCallShapes() {
        for (String row : List.of("simple-conditions:1", "condition?:1", "condition-predicate:1", "condition-accessor:2")) {
            String[] parts = row.split(":"); int n = Integer.parseInt(parts[1]);
            rejected("(" + parts[0] + " #f".repeat(n - 1) + ")");
            rejected("(" + parts[0] + " #f".repeat(n + 1) + ")");
        }
        for (String body : List.of("(condition #f)", "(condition (make-warning) #f)", "(simple-conditions #f)",
                "(condition-predicate #f)", "(condition-accessor (record-type-descriptor &message) #f)",
                "(condition-accessor (make-record-type-descriptor 't #f #f #f #f '#()) values)",
                "((condition-predicate (record-type-descriptor &message)))",
                "((condition-predicate (record-type-descriptor &message)) #f #f)",
                "((condition-accessor (record-type-descriptor &message) condition-message))",
                "((condition-accessor (record-type-descriptor &message) condition-message) #f #f)")) rejected(body);
        yes("(let ((p (condition-predicate (record-type-descriptor &condition)))) "
            + "(and (condition? (condition)) (not (p (condition))) (p (make-warning)) (not (p #f))))");
    }
    @Test void everyRecordProcedureChecksPublicArityBeforeItsArgumentDomain() {
        for (String row : List.of("make-record-type-descriptor:6", "record-type-descriptor?:1", "make-record-constructor-descriptor:3",
                "record-constructor:1", "record-predicate:1", "record-accessor:2", "record-mutator:2", "record?:1", "record-rtd:1",
                "record-type-name:1", "record-type-parent:1", "record-type-uid:1", "record-type-generative?:1", "record-type-sealed?:1",
                "record-type-opaque?:1", "record-type-field-names:1", "record-field-mutable?:2")) {
            String[] parts = row.split(":"); int n = Integer.parseInt(parts[1]);
            rejected("(" + parts[0] + " #f".repeat(n - 1) + ")");
            rejected("(" + parts[0] + " #f".repeat(n + 1) + ")");
        }
    }
    @Test void descriptorInspectionDistinguishesLocalInheritedOpaqueAndSealedMetadata() {
        yes("(define base (make-record-type-descriptor 'base #f 'base-id #f #t '#((mutable x) (immutable y)))) "
            + "(define leaf (make-record-type-descriptor 'leaf base 'leaf-id #t #f '#((immutable x)))) "
            + "(define empty (make-record-type-descriptor 'empty #f #f #f #f '#())) "
            + "(define names-copy (record-type-field-names leaf)) (vector-set! names-copy 0 'changed) "
            + "(and (eq? (record-type-name leaf) 'leaf) (eq? (record-type-parent leaf) base) "
            + "(not (record-type-parent base)) (eq? (record-type-uid leaf) 'leaf-id) "
            + "(not (record-type-uid empty)) (record-type-generative? empty) (not (record-type-generative? leaf)) "
            + "(record-type-sealed? leaf) (not (record-type-sealed? base)) (record-type-opaque? leaf) "
            + "(record-type-opaque? base) (not (record-type-opaque? empty)) "
            + "(equal? (record-type-field-names base) '#(x y)) (equal? (record-type-field-names leaf) '#(x)) "
            + "(equal? (record-type-field-names empty) '#()) (record-field-mutable? base 0) "
            + "(not (record-field-mutable? base 1)) (not (record-field-mutable? leaf 0)))");
    }
    @Test void generatedRecordOperationsCheckArityAndTypesWithoutRevealingOpaqueRecords() {
        String setup = "(define t (make-record-type-descriptor 't #f #f #f #t '#((mutable x)))) "
            + "(define cd (make-record-constructor-descriptor t #f #f)) (define new (record-constructor cd)) "
            + "(define get (record-accessor t 0)) (define put (record-mutator t 0)) (define pred (record-predicate t)) "
            + "(define r (new 1)) ";
        yes(setup + "(put r 42) (and (= (get r) 42) (pred r) (not (record? r)) "
            + "(for-all (lambda (v) (and (not (pred v)) (not (record? v)))) (list t cd #f 1 values)) "
            + "(record-type-descriptor? t) (not (record-type-descriptor? cd)) (not (record-type-descriptor? r)))");
        for (String call : List.of("(new)", "(new 1 2)", "(get)", "(get r r)", "(get #f)", "(get cd)",
                "(put r)", "(put r 1 2)", "(put #f 1)", "(pred)", "(pred r r)", "(record-rtd r)", "(record-rtd t)",
                "(record-constructor t)", "(record-constructor r)", "(record-type-name r)", "(record-type-parent cd)",
                "(record-type-uid #f)", "(record-type-generative? r)", "(record-type-sealed? cd)", "(record-type-opaque? #f)",
                "(record-type-field-names r)", "(record-field-mutable? cd 0)")) rejected("(let () " + setup + call + ")");
    }
    @Test void evalChecksItsArityAndEnvironmentDomainWhileAllowingEmptyEnvironments() {
        for (String body : List.of("(eval)", "(eval 1)", "(eval 1 (environment) #f)", "(eval 1 #f)",
                "(eval 1 (current-output-port))", "(environment #f)", "(environment 1)", "(environment '(rnrs) #f)")) rejected(body);
        yes("(let ((e (environment))) (and (= (eval 42 e) 42) (= ((eval '(lambda (x) x) "
            + "(environment '(only (rnrs) lambda))) 7) 7)))");
    }
    @Test void exceptionAndSortingProceduresCheckEveryPublicArity() {
        for (String row : List.of("with-exception-handler:2", "raise:1", "raise-continuable:1",
                "list-sort:2", "vector-sort:2", "vector-sort!:2")) {
            String[] parts = row.split(":"); int n = Integer.parseInt(parts[1]);
            rejected("(" + parts[0] + " #f".repeat(n - 1) + ")");
            rejected("(" + parts[0] + " #f".repeat(n + 1) + ")");
        }
        for (String name : List.of("error", "assertion-violation")) {
            rejected("(" + name + ")"); rejected("(" + name + " #f)");
        }
    }
    @Test void recordAuxiliariesRejectIndependentUseAndMalformedClauses() {
        for (String keyword : List.of("fields", "mutable", "immutable", "parent", "protocol", "sealed", "opaque", "nongenerative", "parent-rtd"))
            for (String form : List.of(keyword, "(" + keyword + ")"))
                yes("(guard (c ((syntax-violation? c) #t) (else #f)) (eval '" + form + " (environment '(rnrs))) #f)");
        for (String form : List.of("(define-record-type t (fields (mutable x get set extra)))",
                "(define-record-type t (fields (immutable x get extra)))", "(define-record-type t (fields x) (fields y))",
                "(define-record-type t (parent))", "(define-record-type t (protocol))", "(define-record-type t (sealed))",
                "(define-record-type t (opaque))", "(define-record-type t (nongenerative 1))", "(define-record-type t (parent-rtd #f))"))
            yes("(guard (c ((syntax-violation? c) #t) (else #f)) (eval '(let () " + form + " #t) (environment '(rnrs))) #f)");
    }
}
