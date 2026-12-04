package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DynamicControlTest {
    private String eval(String source) { return new Engine().evaluate("dynamic.ss", source).value.toString(); }
    @Test void normalWindIgnoresHookValuesAndPreservesThunkValues() {
        StringBuilder output = new StringBuilder();
        Engine.Result result = new Engine(output::append).evaluate("wind", "(dynamic-wind "
            + "(lambda () (display 'in) (values)) (lambda () (values 1 2)) (lambda () (display 'out) (values 3 4)))");
        assertEquals("inout", output.toString()); assertEquals("(1 2)", Value.list(result.values, false).toString());
    }
    @Test void escapingRunsAfterFromInnerToOuter() {
        assertEquals("(inner outer)", eval("(define log '()) (define (push x) (set! log (cons x log))) "
            + "(call/cc (lambda (escape) (dynamic-wind (lambda () #f) "
            + "(lambda () (dynamic-wind (lambda () #f) (lambda () (escape 9)) (lambda () (push 'inner)))) "
            + "(lambda () (push 'outer))))) (reverse log)"));
    }
    @Test void multiShotReentryRunsBeforeAgain() {
        assertEquals("(in body out in body out in body out)", eval("(define log '()) (define saved #f) (define n 0) "
            + "(define (push x) (set! log (cons x log))) "
            + "(dynamic-wind (lambda () (push 'in)) "
            + "(lambda () (call/cc (lambda (k) (set! saved k))) (push 'body)) (lambda () (push 'out))) "
            + "(set! n (+ n 1)) (if (< n 3) (saved #f) (reverse log))"));
    }
    @Test void jumpWithinSameWindDoesNotRunHooksAgain() {
        assertEquals("(in done out)", eval("(define log '()) (define (push x) (set! log (cons x log))) "
            + "(dynamic-wind (lambda () (push 'in)) (lambda () (call/cc (lambda (k) (k 1))) (push 'done)) "
            + "(lambda () (push 'out))) (reverse log)"));
    }
    @Test void afterCanAbandonAnInProgressTransfer() {
        assertEquals("(overridden (after))", eval("(define log '()) (define answer "
            + "(call/cc (lambda (escape) (dynamic-wind (lambda () #f) "
            + "(lambda () (escape 'original)) (lambda () (set! log (cons 'after log)) (escape 'overridden)))))) "
            + "(list answer log)"));
    }
}
