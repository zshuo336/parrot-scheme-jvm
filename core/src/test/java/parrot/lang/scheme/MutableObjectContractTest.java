package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MutableObjectContractTest {
    private String eval(String body) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("mutable-contract.ss", "(import (rnrs) (rnrs mutable-pairs) (rnrs mutable-strings) (rnrs eval) (rnrs r5rs)) " + body).value.toString();
        }
    }
    @Test void pairMutatorsPreserveAliasesAndSupportBothOfficialCyclicExamples() {
        assertEquals("(#t changed tail)", eval("(let* ((p (cons 'a 'b)) (alias p)) "
            + "(set-car! p 'changed) (set-cdr! p 'tail) (list (eq? p alias) (car alias) (cdr alias)))"));
        assertEquals("(#t #t #f)", eval("(let ((x (list 'a 'b 'c 'a)) (y (list 'a 'b 'c 'a 'b 'c 'a))) "
            + "(set-cdr! (list-tail x 2) x) (set-cdr! (list-tail y 5) y) "
            + "(list (equal? x x) (equal? x y) (equal? (list x y 'a) (list y x 'b))))"));
    }
    @Test void stringMutationUsesScalarIndicesAndCopiesDoNotShareCharacterSlots() {
        assertEquals("(3 66560 128512 1 122 98)", eval("(let* ((s (string #\\a #\\x1F600 #\\b)) "
            + "(copy (string-copy s)) (sub (substring s 1 2))) (string-set! s 1 #\\x10400) "
            + "(let ((result (list (string-length s) (char->integer (string-ref s 1)) "
            + "(char->integer (string-ref copy 1)) (string-length sub)))) "
            + "(string-fill! sub #\\z) (append result (list (char->integer (string-ref sub 0)) (char->integer (string-ref copy 2))))))"));
        assertEquals("(0 3 #t)", eval("(let ((empty (make-string 0)) (s (make-string 3 #\\a))) "
            + "(string-fill! empty #\\x1F600) (string-fill! s #\\x1F600) "
            + "(list (string-length empty) (string-length s) (for-all (lambda (c) (char=? c #\\x1F600)) (string->list s))))"));
    }
    @Test void symbolNamesAreImmutableAndExplicitCopiesRemainMutable() {
        try (Engine engine = new Engine()) {
            for (String name : List.of("constant", "", "a\\x1F600;")) {
                Value.Str text = assertInstanceOf(Value.Str.class, engine.evaluate("symbol-name.ss",
                    "(import (rnrs)) (symbol->string (string->symbol \"" + name + "\"))").value);
                assertFalse(text.mutable, name);
            }
        }
        assertEquals("(constant constant bonstant)", eval("(let* ((s (symbol->string 'constant)) (copy (string-copy s))) "
            + "(string-set! copy 0 #\\b) (list 'constant (string->symbol s) (string->symbol copy)))"));
    }
    @Test void invalidMutatorDomainsAritiesAndImmutableObjectChecksAreConsistent() {
        for (String form : List.of("(set-car! #f 1)", "(set-cdr! '() 1)", "(set-car! (list 1))", "(set-cdr! (list 1) 2 3)",
            "(string-set! #f 0 #\\a)", "(string-set! (make-string 1) -1 #\\a)", "(string-set! (make-string 1) 1 #\\a)",
            "(string-set! (make-string 1) 0.0 #\\a)", "(string-set! (make-string 1) 0 'a)",
            "(string-set! (make-string 1) 0)", "(string-fill! #f #\\a)", "(string-fill! (make-string 1) 'a)",
            "(string-fill! (make-string 1))", "(string-fill! (make-string 1) #\\a 0)",
            "(set-car! '(a) 1)", "(set-cdr! '(a) 1)", "(string-set! \"a\" 0 #\\b)",
            "(string-fill! \"a\" #\\b)", "(string-set! (symbol->string 'constant) 0 #\\b)"))
            assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) " + form + " #f)"), form);
    }
    @Test void explicitLibraryRenamingAndTheReportEnvironmentRetainMutationSemantics() {
        assertEquals("(#t x tail 2 128512)", eval("(eval '(let* ((p (list 'a 'b)) (alias p) (s (string #\\a #\\b))) "
            + "(set-car! p 'x) (set-cdr! p 'tail) (string-set! s 1 #\\x1F600) "
            + "(list (eq? alias p) (car alias) (cdr alias) (string-length s) (char->integer (string-ref s 1)))) "
            + "(scheme-report-environment 5))"));
        try (Engine engine = new Engine()) {
            assertEquals("(42 128512)", engine.evaluate("renamed-mutators.ss", "(import (rnrs) "
                + "(prefix (rnrs mutable-pairs) p:) (prefix (rnrs mutable-strings) s:)) "
                + "(let ((p (list 1)) (s (make-string 1))) (p:set-car! p 42) (s:string-fill! s #\\x1F600) "
                + "(list (car p) (char->integer (string-ref s 0))))").value.toString());
        }
        for (String name : List.of("set-car!", "set-cdr!", "string-set!", "string-fill!"))
            assertEquals("#t", eval("(guard (c ((syntax-violation? c) #t)) (eval '" + name + " (environment '(rnrs))))"));
    }
}
