package parrot.lang.scheme.testkit;

import parrot.lang.scheme.Engine;
import parrot.lang.scheme.Source;

/** Public SDK contract for supported argument domains and implementation limits. */
public final class ImplementationRestrictionProbe {
    private ImplementationRestrictionProbe() {}

    public static String[] verify() {
        try (Engine engine = new Engine()) {
            for (String length : new String[]{"1048576", "1099511627776", "(expt 2 4096)"}) {
                for (String constructor : new String[]{"make-vector", "make-string", "make-bytevector"})
                    check(engine, "(" + constructor + " " + length + ")", "restriction");
                check(engine, "(make-eq-hashtable " + length + ")", "success");
                check(engine, "(make-eqv-hashtable " + length + ")", "success");
                check(engine, "(make-hashtable symbol-hash eq? " + length + ")", "success");
                require("#t".equals(evaluate(engine,
                    "(let ((p " + length + ")) (string=? (number->string 1.0 10 p) "
                    + "(string-append \"1.0|\" (number->string p))))")), "precision suffix " + length);
                check(engine, "(vector-ref '#(42) " + length + ")", "assertion");
                check(engine, "(string-ref \"x\" " + length + ")", "assertion");
                check(engine, "(bytevector-u8-ref #vu8(42) " + length + ")", "assertion");
                check(engine, "(list-ref '(42) " + length + ")", "assertion");
            }
            for (String invalid : new String[]{"-1", "1.0", "1/2", "#f"})
                for (String constructor : new String[]{"make-vector", "make-string", "make-bytevector", "make-eq-hashtable"})
                    check(engine, "(" + constructor + " " + invalid + ")", "assertion");
            require("(assertion 1 42)".equals(evaluate(engine,
                "(define h (make-eq-hashtable)) (hashtable-set! h 'key 42) "
                + "(list (guard (c ((assertion-violation? c) 'assertion)) "
                + "(hashtable-clear! h -1) 'wrong) (hashtable-size h) (hashtable-ref h 'key #f))")),
                "failed clear preserves data");
            require("(1048575 1048575 1048575)".equals(evaluate(engine,
                "(list (vector-length (make-vector 1048575)) (string-length (make-string 1048575)) "
                + "(bytevector-length (make-bytevector 1048575)))")), "largest supported lengths");
            try (Engine.Interaction session = engine.interaction()) {
                session.evaluate("init.ss", "(define n 40)");
                boolean rejected = false;
                try { session.evaluate("limit.ss", "(make-vector 1048576)"); }
                catch (Source.Error error) { rejected = "unsupported".equals(error.code); }
                require(rejected, "public diagnostic");
                require("42".equals(Engine.write(session.evaluate("reuse.ss", "(+ n 2)").value)), "session reuse");
            }
        }
        return new String[]{"constructor-restriction", "large-capacity-hints-and-precision",
            "invalid-domains-and-indices", "failed-clear-preserves-data", "largest-supported-lengths", "session-reuse"};
    }

    private static String evaluate(Engine engine, String body) {
        return Engine.write(engine.evaluate("restriction-probe.ss", "(import (rnrs)) " + body).value);
    }
    private static void check(Engine engine, String form, String expected) {
        require(expected.equals(evaluate(engine, "(guard (c ((implementation-restriction-violation? c) 'restriction) "
            + "((assertion-violation? c) 'assertion)) " + form + " 'success)")), form);
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        System.out.println("implementation-restriction-probe: " + verify().length + " passed");
    }
}
