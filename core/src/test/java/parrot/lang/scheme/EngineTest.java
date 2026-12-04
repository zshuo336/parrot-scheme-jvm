package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EngineTest {
    @Test void bindingFormsRespectInitializerScopeAndOrder() {
        assertEquals(BigInteger.valueOf(12), eval("(define x 10) (let ((x 2) (y x)) (+ x y))"));
        assertEquals(BigInteger.valueOf(5), eval("(let* ((x 2) (x (+ x 1))) (+ x 2))"));
        assertEquals(BigInteger.valueOf(3), eval("(letrec* ((f (lambda () x)) (x 3)) (f))"));
        assertEquals(BigInteger.valueOf(8), eval("(let () (begin (define x 8)) x)"));
        assertEquals("uninitialized", assertThrows(Source.Error.class,
            () -> eval("(letrec* ((x y) (y 3)) x)")).code);
        assertEquals("uninitialized", assertThrows(Source.Error.class,
            () -> eval("(letrec* ((x (begin (set! y 2) 1)) (y 3)) x)")).code);
        assertEquals("compile", assertThrows(Source.Error.class,
            () -> eval("(let ((x 1) (x 2)) x)")).code);
        assertEquals(BigInteger.valueOf(50005000), eval("(letrec* "
            + "((sum (lambda (n a) (if (= n 0) a (sum (- n 1) (+ a n)))))) (sum 10000 0))"));
    }
    @Test void internalDefinitionsHaveLexicalScopeAndSharedSlots() {
        assertEquals(BigInteger.valueOf(42), eval("((lambda () "
            + "(define (read) x) (define x 41) (define (inc) (set! x (+ x 1))) (inc) (read)))"));
        assertEquals(Boolean.TRUE, eval("((lambda () "
            + "(define (even n) (if (= n 0) #t (odd (- n 1)))) "
            + "(define (odd n) (if (= n 0) #f (even (- n 1)))) (even 10000)))"));
        assertEquals(BigInteger.valueOf(9), eval("((lambda (x) ((lambda (y) "
            + "((lambda (z) (set! x (+ x y z)) x) 4)) 3)) 2)"));
    }
    @Test void localSlotsShadowGlobalsEvenBeforeInitialization() {
        assertEquals("uninitialized", assertThrows(Source.Error.class, () -> eval(
            "(define x 99) ((lambda () (define y x) (define x 1) y))")).code);
        assertEquals("compile", assertThrows(Source.Error.class, () -> eval(
            "((lambda () 1 (define x 2) x))")).code);
        assertEquals(BigInteger.valueOf(2), eval("((lambda (x) (define x 2) x) 1)"));
        assertEquals(BigInteger.valueOf(99), eval("(define x 99) "
            + "(define f ((lambda (x) (lambda () x)) 1)) ((lambda (x) (f)) 2) x"));
    }
    @Test void displayAndExitAreScopedToEvaluation() {
        StringBuilder output = new StringBuilder();
        Engine engine = new Engine(output::append);
        Engine.Result result = engine.evaluate("display.ss",
            "(display \"Hello World\\n\") (display '(\"hello\" 42)) (newline) "
            + "((lambda () (exit 7))) (display \"unreachable\")");
        assertEquals("Hello World\n(hello 42)\n", output.toString());
        assertEquals(Integer.valueOf(7), result.exitStatus);
        assertTrue(Engine.isUnspecified(result.value));
        assertEquals(BigInteger.ONE, engine.evaluate("again", "1").value.toJava());
        assertEquals(Integer.valueOf(0), engine.evaluate("exit", "(exit)").exitStatus);
        assertEquals(Integer.valueOf(1), engine.evaluate("exit", "(exit #f)").exitStatus);
        assertEquals("arity", assertThrows(Source.Error.class, () -> eval("(display)")).code);
        assertEquals("assertion", assertThrows(Source.Error.class, () -> eval("(newline 1)")).code);
        assertEquals("arity", assertThrows(Source.Error.class, () -> eval("(newline 1 2)")).code);
        assertEquals("arity", assertThrows(Source.Error.class, () -> eval("(exit 1 2)")).code);
    }
    private Object eval(String source) { return new Engine().evaluate("test.scm", source).value.toJava(); }

    @Test void exactIntegersDoNotWrapAtLongBoundary() {
        assertEquals(new BigInteger("9223372036854775808"), eval("(+ 9223372036854775807 1)"));
    }
    @Test void onlyFalseIsFalseAndBranchesAreLazy() {
        assertEquals(BigInteger.ONE, eval("(if '() 1 unbound)"));
        assertEquals(BigInteger.TWO, eval("(if #f unbound 2)"));
    }
    @Test void lexicalClosuresPreserveMutableCells() {
        String source = "(define (counter n) (lambda () (set! n (+ n 1)) n)) "
            + "(define next (counter 40)) (next) (next)";
        assertEquals(BigInteger.valueOf(42), eval(source));
    }
    @Test void closureUsesDefinitionEnvironmentRatherThanCallingEnvironment() {
        assertEquals(BigInteger.ONE, eval("(define x 1) (define (f) x) ((lambda (x) (f)) 99)"));
    }
    @Test void argumentsEvaluateLeftToRight() {
        assertEquals(BigInteger.valueOf(11), eval("(define n 0) "
            + "((lambda (a b) n) (set! n (+ n 1)) (set! n (+ n 10)))"));
    }
    @Test void nonTailCallsReturnToCaller() {
        assertEquals(BigInteger.valueOf(720), eval("(define (f n) (if (= n 0) 1 (* n (f (- n 1))))) (f 6)"));
    }
    @Test void deepTailCallsDoNotGrowFrames() {
        Engine.Result result = new Engine().evaluate("tail.scm",
            "(define (sum n a) (if (= n 0) a (sum (- n 1) (+ a n)))) (sum 100000 0)");
        assertEquals(new BigInteger("5000050000"), result.value.toJava());
        assertEquals(1, result.maxFrames);
    }
    @Test void mutuallyRecursiveTailCallsAlsoUseBoundedFrames() {
        Engine.Result result = new Engine().evaluate("mutual.scm",
            "(define (even n) (if (= n 0) #t (odd (- n 1)))) "
            + "(define (odd n) (if (= n 0) #f (even (- n 1)))) (even 100001)");
        assertEquals(Boolean.FALSE, result.value.toJava());
        assertEquals(1, result.maxFrames);
    }
    @Test void infiniteLoopExhaustsBudgetAndEngineCanBeUsedAgain() {
        Engine engine = new Engine();
        Source.Error error = assertThrows(Source.Error.class, () -> engine.evaluate("loop.scm",
            "(define (loop) (loop)) (loop)", 1000, new AtomicBoolean()));
        assertEquals("resource", error.code);
        assertEquals(BigInteger.valueOf(3), engine.evaluate("ok.scm", "(+ 1 2)").value.toJava());
    }
    @Test void cancellationIsCheckedByDispatch() {
        Source.Error error = assertThrows(Source.Error.class, () -> new Engine().evaluate("cancel.scm",
            "(+ 1 2)", 100, new AtomicBoolean(true)));
        assertEquals("cancelled", error.code);
    }
    @Test void failuresHaveCategoriesAndSourceNames() {
        Source.Error type = assertThrows(Source.Error.class, () -> eval("(+ 1 #t)"));
        assertEquals("type", type.code);
        assertTrue(type.getMessage().contains("test.scm"));
        assertEquals("arity", assertThrows(Source.Error.class, () -> eval("((lambda (x) x))")).code);
        assertEquals("unbound", assertThrows(Source.Error.class, () -> eval("missing")).code);
    }
    @Test void listAndStringPrintingPreservesSchemeDistinctions() {
        assertEquals("(hello \"你好\\n\" #f)", Engine.write(eval("(list 'hello \"你好\\n\" #f)")));
        assertEquals(BigInteger.TWO, eval("(car (cdr '(1 2 3)))"));
    }
    @Test void duplicateParametersAndUnsupportedSyntaxAreRejected() {
        assertEquals("compile", assertThrows(Source.Error.class, () -> eval("(lambda (x x) x)")).code);
        assertEquals("compile", assertThrows(Source.Error.class, () -> eval("#(1 2)")).code);
        assertEquals("reader", assertThrows(Source.Error.class, () -> eval("#0=")).code);
    }
}
