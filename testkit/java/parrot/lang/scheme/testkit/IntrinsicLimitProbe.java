package parrot.lang.scheme.testkit;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.Source;

/** 固有实现限制属于语言条件，显式宿主配额与取消保持宿主控制。 */
public final class IntrinsicLimitProbe {
    private IntrinsicLimitProbe() {}
    private static String evaluate(Engine engine, String body) {
        return Engine.write(engine.evaluate("intrinsic-probe.ss", "(import (rnrs) (rnrs eval)) " + body).value);
    }
    private static void restricted(Engine engine, String form) {
        require("restriction".equals(evaluate(engine,
            "(guard (c ((implementation-restriction-violation? c) 'restriction) (else 'wrong)) "
            + form + " 'unexpected)")), form);
    }
    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
    public static String[] verify() {
        try (Engine engine = new Engine()) {
            restricted(engine, "(expt 2 18446744073709551616)");
            restricted(engine, "(expt 2 -18446744073709551616)");
            restricted(engine, "(expt 1+i 18446744073709551616)");
            require("#t".equals(evaluate(engine, "(let ((n (expt 2 32768))) "
                + "(= (expt 1+i 65537) (make-rectangular n n)))")), "representable exact complex power");
            require("#f".equals(evaluate(engine, "(string->number \"#e1e3000000000\")")), "string->number");
            restricted(engine, "(get-datum (open-string-input-port "
                + "(string-append (make-string 150 #\\() \"0\" (make-string 150 #\\)))))");
            restricted(engine, "(string-upcase (make-string 400000 #\\xFB03))");
            restricted(engine, "(string-append (make-string 600000 #\\a) (make-string 600000 #\\b))");
            restricted(engine, "(eval '(let () (define-syntax loop (syntax-rules () ((_) (loop)))) (loop)) "
                + "(environment '(rnrs)))");
            restricted(engine, "(bitwise-copy-bit 0 (expt 2 100) 1)");
            require("42".equals(Engine.write(engine.evaluate("macro.ss", "(import (for (rnrs) run expand)) "
                + "(define-syntax answer (lambda (s) "
                + "(guard (c ((implementation-restriction-violation? c) #'42)) (expt 2 18446744073709551616) #'0))) (answer)").value)), "macro handler");
            require("#t".equals(evaluate(engine,
                "(define p (open-bytevector-input-port #vu8(65))) "
                + "(and (guard (c ((assertion-violation? c) #t)) (get-bytevector-n p -1) #f) "
                + "(equal? (get-bytevector-n p (expt 2 100)) #vu8(65)) "
                + "(eof-object? (get-u8 p)))")), "port read count and position");
            require("(restriction (after before))".equals(evaluate(engine,
                "(define trace '()) (define result (guard (c ((implementation-restriction-violation? c) 'restriction)) "
                + "(dynamic-wind (lambda () (set! trace (cons 'before trace))) "
                + "(lambda () (expt 2 18446744073709551616)) (lambda () (set! trace (cons 'after trace)))))) (list result trace)")), "wind cleanup");
            try (Engine.Interaction session = engine.interaction()) {
                session.evaluate("init.ss", "(define n 40)");
                try { session.evaluate("limit.ss", "(expt 2 18446744073709551616)"); throw new AssertionError("missing restriction"); }
                catch (Source.Error error) { require("restriction".equals(error.code), "uncaught diagnostic"); }
                require("42".equals(Engine.write(session.evaluate("next.ss", "(+ n 2)").value)), "session reuse");
            }
            try {
                engine.evaluate("instructions.ss", "(import (rnrs)) (guard (c (else 'swallowed)) (let loop () (loop)))", 10000, new AtomicBoolean());
                throw new AssertionError("instruction limit swallowed");
            } catch (Source.Error error) { require("resource".equals(error.code), "instruction policy"); }
            try {
                engine.evaluate("cancel.ss", "(import (rnrs)) (guard (c (else 'swallowed)) 42)", 10000, new AtomicBoolean(true));
                throw new AssertionError("cancellation swallowed");
            } catch (Source.Error error) { require("cancelled".equals(error.code), "cancellation policy"); }
        }
        try (Engine engine = new Engine(text -> {}, Map.of(), List.of(), new ResourceLimits(2L << 20, 1L << 20, 1L << 20))) {
            try {
                evaluate(engine, "(guard (c (else 'swallowed)) (let loop () (make-bytevector 65536) (loop)))");
                throw new AssertionError("allocation limit swallowed");
            } catch (Source.Error error) { require("resource".equals(error.code), "allocation policy"); }
            require("42".equals(evaluate(engine, "42")), "reuse after policy failure");
        }
        return new String[]{"exact-and-numeric", "reader", "unicode-and-string", "dynamic-eval",
            "macro-handler", "port-state", "wind-cleanup", "session-reuse", "host-budgets", "host-cancellation"};
    }
    public static void main(String[] args) {
        System.out.println("intrinsic-limit-probe: " + verify().length + " passed");
    }
}
