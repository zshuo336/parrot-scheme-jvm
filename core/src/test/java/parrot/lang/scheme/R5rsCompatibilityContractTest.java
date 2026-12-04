package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class R5rsCompatibilityContractTest {
    private static final String IMPORT = "(import (rnrs) (rnrs r5rs) (rnrs eval)) ";
    private Value value(String body) {
        try (Engine engine = new Engine()) { return engine.evaluate("r5rs-contract.ss", IMPORT + body).value; }
    }
    private String eval(String body) { return value(body).toString(); }
    @Test void signedDivisionAndExactnessAgreeWithAnIndependent2240CaseIntegerModel() {
        StringBuilder rows = new StringBuilder();
        for (int n = -17; n <= 17; n++) for (int d = -8; d <= 8; d++) if (d != 0)
            for (int mode = 0; mode < 4; mode++)
                rows.append('(').append(n).append((mode & 1) == 0 ? "" : ".0").append(' ')
                    .append(d).append((mode & 2) == 0 ? "" : ".0").append(") ");
        Value remaining = value("(map (lambda (p) (let ((a (car p)) (b (cadr p))) "
            + "(vector (quotient a b) (remainder a b) (modulo a b)))) '(" + rows + "))");
        int count = 0;
        for (int n = -17; n <= 17; n++) for (int d = -8; d <= 8; d++) if (d != 0)
            for (int mode = 0; mode < 4; mode++) {
                Value.Pair pair = assertInstanceOf(Value.Pair.class, remaining);
                Value.Vec actual = assertInstanceOf(Value.Vec.class, pair.car());
                int remainder = n % d;
                int modulo = remainder == 0 || Integer.signum(remainder) == Integer.signum(d) ? remainder : remainder + d;
                int[] expected = {n / d, remainder, modulo};
                for (int i = 0; i < expected.length; i++) {
                    if (mode == 0) assertEquals(expected[i], assertInstanceOf(Value.Int.class, actual.ref(i)).value.intValueExact());
                    else assertEquals((double) expected[i], assertInstanceOf(Value.Real.class, actual.ref(i)).value);
                }
                remaining = pair.cdr(); count++;
            }
        assertEquals(2240, count);
        assertSame(Value.NIL, remaining);
    }
    @Test void exactDivisionKeepsPracticallyUnboundedIntegersInsteadOfPassingThroughDouble() {
        assertEquals("(#t 22 #t #t)", eval("(define a (expt 10 200)) (define n (+ (* a a) 13)) "
            + "(define d (+ a 3)) (list (= (quotient n d) (- a 3)) (remainder n d) "
            + "(= (modulo (- n) d) (- d 22)) (exact? (quotient n d)))"));
    }
    @Test void outOfRangeInexactIntegerResultsUseTheExplicitRestrictionPolicy() {
        for (String expression : new String[]{"(quotient (expt 10 400) 1.0)",
            "(quotient (- (expt 10 400)) 1.0)", "(modulo -1.0 (expt 10 400))",
            "(modulo 1.0 (- (expt 10 400)))"})
            assertEquals("restricted", eval("(guard (c ((implementation-restriction-violation? c) 'restricted)) "
                + expression + " 'unexpected)"), expression);
        assertEquals("(#t #t 0.0)", eval("(define n (expt 2 1023)) "
            + "(list (integer? (quotient n 1.0)) (= (quotient n 1.0) n) (remainder n 1.0))"));
    }
    @Test void conversionAliasesPreserveIdentityComplexComponentsAndIdempotence() {
        assertEquals("(#t #t #t #t #t #t #t)", eval("(define z 3/2+5/4i) "
            + "(define exact-z (inexact->exact (exact->inexact z))) "
            + "(list (eq? exact->inexact inexact) (eq? inexact->exact exact) "
            + "(= exact-z z) (exact? exact-z) "
            + "(eqv? (exact->inexact (exact->inexact z)) (exact->inexact z)) "
            + "(eqv? (inexact->exact (inexact->exact z)) z) "
            + "(eqv? (exact->inexact +inf.0) +inf.0))"));
        for (String proc : List.of("quotient", "remainder", "modulo"))
            for (String args : List.of("1 0", "1 -0.0", "1/2 1", "1 +inf.0", "+nan.0 1", "#f 1"))
                assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (" + proc + " " + args + ") #f)"), proc + args);
        for (String proc : List.of("exact->inexact", "inexact->exact"))
            assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (" + proc + " #f) #f)"));
    }
    @Test void promiseForcingUsesCurrentDynamicHandlersAndCachesOnlyTheCompletedValue() {
        assertEquals("(42 42 (forced))", eval("(let ((x 40) (entries '())) "
            + "(let ((p (delay (begin (set! entries (cons 'forced entries)) (+ x (raise-continuable 'need)))))) "
            + "(set! x 41) (let* ((a (with-exception-handler (lambda (c) 1) (lambda () (force p)))) "
            + "(b (with-exception-handler (lambda (c) 99) (lambda () (force p))))) (list a b entries))))"));
        assertEquals("(escaped 42 42 2)", eval("(let ((leave #f) (count 0)) "
            + "(let ((p (delay (begin (set! count (+ count 1)) (if (= count 1) (leave 'escaped) 42))))) "
            + "(let* ((a (call/cc (lambda (k) (set! leave k) (force p)))) (b (force p)) (c (force p))) "
            + "(list a b c count))))"));
    }
    @Test void environmentKeywordsAreTheSameR6rsBindingsAndAuxiliaryLiterals() {
        Map<Object,Binding> syntax = StandardLibraries.reportEnvironment(true);
        Map<Object,Binding> report = StandardLibraries.reportEnvironment(false);
        assertEquals(Set.of("quote", "lambda", "if", "set!", "begin", "cond", "and", "or", "case", "let", "let*", "letrec", "do",
            "delay", "quasiquote", "else", "=>", "unquote", "unquote-splicing", "define", "define-syntax", "let-syntax", "letrec-syntax", "syntax-rules", "...", "_"), syntax.keySet());
        syntax.forEach((name, binding) -> assertSame(binding, report.get(name), name.toString()));
        for (String name : List.of("else", "=>", "...", "_"))
            assertSame(StandardLibraries.find("rnrs base").get(name), syntax.get(name), name);
        for (String name : List.of("load", "interaction-environment", "transcript-on", "transcript-off", "char-ready?", "raise", "environment", "letrec*", "syntax-case", "call/cc"))
            assertFalse(report.containsKey(name), name);
        assertEquals("(-3 42 yes)", eval("(eval '(let ((xs (list 1 2 3))) "
            + "(let-syntax ((identity (syntax-rules () ((_ x) x)))) "
            + "(list (identity (quotient -13 4)) (cond ((assq 'x '((x . 42))) => cdr) (else #f)) "
            + "(case (car xs) ((1) 'yes) (else 'no))))) (scheme-report-environment 5))"));
        assertEquals("42", eval("(eval '(let ((x '42)) "
            + "(letrec-syntax ((pick (syntax-rules () ((_ a b ...) a)))) (pick x 'ignored))) (null-environment 5))"));
    }
    @Test void bothEnvironmentConstructorsRequireExactlyFiveAndRejectWrongArity() {
        for (String proc : List.of("null-environment", "scheme-report-environment")) {
            for (String arg : List.of("4", "6", "5.0", "5/2", "#t", "'five", "5+1i"))
                assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (" + proc + " " + arg + ") #f)"), proc + arg);
            for (String args : List.of("", "5 5"))
                assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (" + proc + " " + args + ") #f)"));
            assertEquals("42", eval("(eval ''42 (" + proc + " #e5.0))"));
        }
    }
    @Test void delayIsHygienicUnderRenamingAndShadowsWithoutCapturingLambdaOrPrivateNames() {
        assertEquals("(42 shadow)", eval("(let ((actual-force force)) "
            + "(let ((lambda #f) (force (lambda (x) 'shadow)) (%make-promise #f)) "
            + "(let ((p (delay (let ((force 42)) force)))) (list (actual-force p) (force p)))))"));
        try (Engine engine = new Engine()) {
            assertEquals("42", engine.evaluate("renamed-promise.ss", "(import (rnrs base) (prefix (rnrs r5rs) r:)) "
                + "(let-syntax ((make (syntax-rules () ((_ n) (let ((x n)) (r:delay x)))))) "
                + "(let ((x 0)) (r:force (make 42))))").value.toString());
        }
    }
    @Test void everyCompatibilityProcedureAndDelayChecksItsCallShape() {
        for (String expression : List.of("(exact->inexact)", "(inexact->exact 1 2)", "(quotient 1)",
            "(remainder 1 2 3)", "(modulo)", "(force)", "(force (delay 1) 2)", "(force 42)"))
            assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) " + expression + " #f)"), expression);
        for (String form : List.of("(delay)", "(delay 1 2)", "(delay . 1)"))
            assertEquals("#t", eval("(guard (c ((syntax-violation? c) #t)) "
                + "(eval '" + form + " (environment '(rnrs) '(rnrs r5rs))))"), form);
    }
}
