package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PrimitiveSyntaxTest {
    private static final String IMPORTS =
        "(import (for (rnrs) run expand) (for (rnrs mutable-strings) run expand) (rnrs eval)) ";

    private String evaluate(String expression) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("primitive-syntax.ss", IMPORTS + expression).value.toString();
        }
    }

    @Test void transformerResultsBecomeImmutableConstants() {
        assertEquals("(#t #t \"a\" 7)", evaluate(
            "(define-syntax text (lambda (s) (string #\\a))) " +
            "(define-syntax bytes (lambda (s) (make-bytevector 1 7))) " +
            "(let* ((w (text)) (b (bytes)) " +
            "       (text-error (guard (c (else (assertion-violation? c))) (string-set! w 0 #\\z) #f)) " +
            "       (byte-error (guard (c (else (assertion-violation? c))) (bytevector-u8-set! b 0 9) #f))) " +
            "  (list text-error byte-error w (bytevector-u8-ref b 0)))"));
    }

    @Test void allFiveLiteralKindsEvaluateWithoutAnImportedBinding() {
        assertEquals("(145932 #t #f 97 \"abc\" (2 24 123))", evaluate(
            "(define env (environment)) " +
            "(list (eval 145932 env) (eval #t env) (eval #f env) (char->integer (eval #\\a env)) " +
            "      (eval \"abc\" env) (bytevector->u8-list (eval #vu8(2 24 123) env)))"));
    }

    @Test void operatorAndOperandsRunOnceInASequentialOrder() {
        assertEquals("((a b) #t)", evaluate(
            "(define events '()) " +
            "(define (step n value) (set! events (cons n events)) " +
            "  (set! events (cons (- n) events)) value) " +
            "(define result ((step 1 list) (step 2 'a) (step 3 'b))) " +
            "(list result (and (member (reverse events) " +
            "  '((1 -1 2 -2 3 -3) (1 -1 3 -3 2 -2) (2 -2 1 -1 3 -3) " +
            "    (2 -2 3 -3 1 -1) (3 -3 1 -1 2 -2) (3 -3 2 -2 1 -1))) #t))"));
    }

    @Test void retainedTransformerStorageCannotRewriteEarlierOutput() {
        assertEquals("(\"a\" 7 \"z\" 9)", evaluate(
            "(define-syntax snapshot (let ((w (string #\\a)) (b (make-bytevector 1 7))) " +
            "  (lambda (s) (syntax-case s () " +
            "    ((_ read) (if (syntax->datum #'read) (list #'list w b) " +
            "       (begin (string-set! w 0 #\\z) (bytevector-u8-set! b 0 9) (list #'list w b)))))))) " +
            "(define first (snapshot #t)) (define second (snapshot #f)) " +
            "(list (car first) (bytevector-u8-ref (cadr first) 0) (car second) (bytevector-u8-ref (cadr second) 0))"));
    }

    @Test void evalLiteralsDetachFromMutableInputAndProtectMacroOutput() {
        assertEquals("(\"a\" 7 #t)", evaluate(
            "(define env (environment '(for (rnrs) run expand))) " +
            "(let* ((w (string #\\a)) (b (make-bytevector 1 7)) (v (eval (list 'list w b) env))) " +
            "  (string-set! w 0 #\\z) (bytevector-u8-set! b 0 9) " +
            "  (list (car v) (bytevector-u8-ref (cadr v) 0) " +
            "    (eval '(let-syntax ((bytes (lambda (s) (make-bytevector 1 7)))) " +
            "      (guard (c (else (assertion-violation? c))) (bytevector-u8-set! (bytes) 0 9) #f)) env)))"));
    }

    @Test void primitiveReferencesCallsAndKeywordsHaveDistinctContexts() {
        assertEquals("(42 12 #t #t #t #t 7 11)", evaluate(
            "(define env (environment '(rnrs))) " +
            "(define (test pred expr) (guard (c (else (pred c))) (eval expr env) #f)) " +
            "(define-syntax op (syntax-rules () ((_ x) (+ x 1)))) " +
            "(list (let ((x 40)) (let ((read (lambda () x))) (set! x 42) (read))) " +
            "  ((if #f + *) 3 4) (test syntax-violation? '(lambda () missing)) " +
            "  (test syntax-violation? '()) (test assertion-violation? '(1 2)) " +
            "  (test assertion-violation? '((lambda (x) x))) " +
            "  (let ((op (lambda (x) x))) (op 7)) (let ((+ *)) (op 10)))"));
    }
}
