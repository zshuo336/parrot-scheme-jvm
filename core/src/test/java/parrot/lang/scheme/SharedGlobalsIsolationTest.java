package parrot.lang.scheme;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Verifies isolation and copy-on-write guarantees for shared static primitives and layered Globals. */
class SharedGlobalsIsolationTest {

    @Test void v1SetAndDefineOnGlobalsAndPrimitivesStayIsolatedAcrossEvaluations() {
        try (Engine first = new Engine(); Engine second = new Engine()) {
            Engine.Interaction a = first.interaction();
            Engine.Interaction b = second.interaction();

            a.evaluate("a1.ss", "(define counter 10) (set! counter 11)");
            b.evaluate("b1.ss", "(define counter 20) (set! counter 25)");
            assertEquals(BigInteger.valueOf(11), a.evaluate("a2.ss", "counter").value.toJava());
            assertEquals(BigInteger.valueOf(25), b.evaluate("b2.ss", "counter").value.toJava());

            // Mutating a shared primitive via set! or define in A must not leak to B or bootstrap helpers.
            a.evaluate("a3.ss", "(set! + *) (define car (lambda (p) 'shadowed))");
            assertEquals(BigInteger.valueOf(12), a.evaluate("a4.ss", "(+ 3 4)").value.toJava());
            assertEquals("shadowed", a.evaluate("a5.ss", "(symbol->string (car '(1 2)))").value.toJava());
            // Bootstrap's map still uses its own fiber-level car, not userGlobals's shadowed car.
            assertEquals("(2 4 6)", Engine.write(a.evaluate("a6.ss", "(map (lambda (n) (* n 2)) '(1 2 3))").value));

            // Second evaluation still sees the original + and car.
            assertEquals(BigInteger.valueOf(7), b.evaluate("b3.ss", "(+ 3 4)").value.toJava());
            assertEquals(BigInteger.ONE, b.evaluate("b4.ss", "(car '(1 2))").value.toJava());
        }
    }

    @Test void v2CurrentInputAndOutputPortsStayIsolatedAcrossEvaluations() {
        ByteArrayOutputStream outA = new ByteArrayOutputStream();
        ByteArrayOutputStream outB = new ByteArrayOutputStream();
        HostIO ioA = new HostIO(
                new ByteArrayInputStream("alpha\n".getBytes(StandardCharsets.UTF_8)),
                outA, new ByteArrayOutputStream());
        HostIO ioB = new HostIO(
                new ByteArrayInputStream("beta\n".getBytes(StandardCharsets.UTF_8)),
                outB, new ByteArrayOutputStream());
        try (Engine first = new Engine(ioA, Map.of()); Engine second = new Engine(ioB, Map.of())) {
            Engine.Interaction a = first.interaction();
            Engine.Interaction b = second.interaction();

            assertEquals("alpha", a.evaluate("read-a.ss", "(symbol->string (read))").value.toJava());
            assertEquals("beta", b.evaluate("read-b.ss", "(symbol->string (read))").value.toJava());

            a.evaluate("write-a.ss", "(display \"from-A\")");
            b.evaluate("write-b.ss", "(display \"from-B\")");
            assertEquals("from-A", outA.toString(StandardCharsets.UTF_8));
            assertEquals("from-B", outB.toString(StandardCharsets.UTF_8));
        }
    }

    @Test void v3EvalEnvironmentChangesDoNotLeakBackToParent() {
        try (Engine engine = new Engine()) {
            Engine.Interaction session = engine.interaction();
            session.evaluate("init.ss", "(define x 100)");
            Engine.Result evaluated = session.evaluate("eval.ss",
                    "(eval '(let ((x 999)) (+ x 1)) (environment '(rnrs base)))");
            assertEquals(BigInteger.valueOf(1000), evaluated.value.toJava());
            assertEquals(BigInteger.valueOf(100), session.evaluate("check.ss", "x").value.toJava());

            // Unbound names in strict eval environment remain unbound even if defined in parent interaction.
            Source.Error error = assertThrows(Source.Error.class, () ->
                    session.evaluate("eval-unbound.ss", "(eval 'x (environment '(rnrs base)))"));
            assertEquals("syntax", error.code);
        }
    }

    @Test void v4CommandLineReturnsEachEvaluationOwnArguments() {
        try (Engine first = new Engine(); Engine second = new Engine()) {
            Engine.Result r1 = first.evaluate("p1.ss", "(command-line)", List.of("app-one", "--port", "8081"));
            Engine.Result r2 = second.evaluate("p2.ss", "(command-line)", List.of("app-two", "--port", "8082"));
            assertEquals("(\"app-one\" \"--port\" \"8081\")", Engine.write(r1.value));
            assertEquals("(\"app-two\" \"--port\" \"8082\")", Engine.write(r2.value));
        }
    }

    @Test void v5BootstrapExportsRemainVisibleInStrictAndNonStrictPrograms() {
        try (Engine engine = new Engine()) {
            String strict = "(import (rnrs))\n"
                    + "(list (map (lambda (x) (+ x 1)) '(1 2 3))\n"
                    + "      (filter odd? '(1 2 3 4 5))\n"
                    + "      (fold-left + 0 '(10 20 30))\n"
                    + "      (list-sort < '(3 1 2)))";
            assertEquals("((2 3 4) (1 3 5) 60 (1 2 3))",
                    Engine.write(engine.evaluate("strict.ss", strict).value));

            String nonStrict = "(list (map (lambda (x) (* x 2)) '(1 2 3))\n"
                    + "      (filter even? '(1 2 3 4))\n"
                    + "      (fold-left + 0 '(1 2 3 4)))";
            assertEquals("((2 4 6) (2 4) 10)",
                    Engine.write(engine.evaluate("nonstrict.ss", nonStrict).value));
        }
    }

    @Test void v6SharedPrimitivesAreSafeUnderConcurrentExecution() throws Exception {
        int workers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                final int id = i;
                tasks.add(() -> {
                    try (Engine engine = new Engine()) {
                        String script = "(import (rnrs))\n"
                                + "(let ((xs (map (lambda (n) (+ n " + id + ")) '(1 2 3 4 5))))\n"
                                + "  (let ((ht (make-eqv-hashtable)))\n"
                                + "    (for-each (lambda (x) (hashtable-set! ht x (* x x))) xs)\n"
                                + "    (fold-left + 0 (map (lambda (x) (hashtable-ref ht x 0)) xs))))";
                        return Engine.write(engine.evaluate("worker-" + id + ".ss", script).value);
                    }
                });
            }
            List<Future<String>> results = pool.invokeAll(tasks);
            for (int i = 0; i < workers; i++) {
                int expected = 0;
                for (int n = 1; n <= 5; n++) expected += (n + i) * (n + i);
                assertEquals(String.valueOf(expected), results.get(i).get(10, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void v7CopyOnWriteCellIdentityAndReadOnlyProtection() {
        Engine.Cell staticPlus = Engine.STATIC_GLOBALS.get("+");
        assertNotNull(staticPlus);
        assertTrue(staticPlus.readOnly);
        assertThrows(IllegalStateException.class, () -> staticPlus.set(Value.FALSE));

        Engine.Globals base = new Engine.Globals(Engine.STATIC_GLOBALS);
        Engine.Globals user = new Engine.Globals(Map.of(), base, base, true);
        assertSame(staticPlus, user.get("+"));

        Engine.Cell promoted = user.writable("+");
        assertNotNull(promoted);
        assertNotSame(staticPlus, promoted);
        assertFalse(promoted.readOnly);
        promoted.set(new Value.Int(42));

        assertSame(promoted, user.get("+"));
        assertSame(staticPlus, base.get("+"));
        assertSame(staticPlus, Engine.STATIC_GLOBALS.get("+"));
        assertNotEquals(new Value.Int(42), staticPlus.value);
    }

    @Test void v8NongenerativeRecordUidRegistryIsIsolatedPerEvaluationAndThreadSafe() throws Exception {
        // Two independent evaluations registering the SAME nongenerative UID with INCOMPATIBLE fields must both succeed.
        String recordA = "(import (rnrs))\n"
                + "(define rtd (make-record-type-descriptor 'box #f 'shared-test-uid #f #f '#((immutable a))))\n"
                + "(define mk (record-constructor (make-record-constructor-descriptor rtd #f #f)))\n"
                + "((record-accessor rtd 0) (mk 111))";
        String recordB = "(import (rnrs))\n"
                + "(define rtd (make-record-type-descriptor 'box #f 'shared-test-uid #f #f '#((immutable x) (immutable y))))\n"
                + "(define mk (record-constructor (make-record-constructor-descriptor rtd #f #f)))\n"
                + "(+ ((record-accessor rtd 0) (mk 10 20)) ((record-accessor rtd 1) (mk 10 20)))";

        try (Engine first = new Engine(); Engine second = new Engine()) {
            assertEquals(BigInteger.valueOf(111), first.evaluate("rec-a.ss", recordA).value.toJava());
            assertEquals(BigInteger.valueOf(30), second.evaluate("rec-b.ss", recordB).value.toJava());
        }

        // Concurrent nongenerative record creation across threads must not race or collide.
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<BigInteger>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                final int fieldCount = (i % 3) + 1;
                tasks.add(() -> {
                    try (Engine engine = new Engine()) {
                        StringBuilder fields = new StringBuilder("#(");
                        StringBuilder args = new StringBuilder();
                        for (int f = 0; f < fieldCount; f++) {
                            fields.append("(immutable f").append(f).append(") ");
                            args.append(' ').append(f + 1);
                        }
                        fields.append(')');
                        String script = "(import (rnrs))\n"
                                + "(define rtd (make-record-type-descriptor 'rec #f 'concurrent-uid #f #f '" + fields + "))\n"
                                + "(define mk (record-constructor (make-record-constructor-descriptor rtd #f #f)))\n"
                                + "((record-accessor rtd " + (fieldCount - 1) + ") (mk" + args + "))";
                        return (BigInteger) engine.evaluate("rec-c.ss", script).value.toJava();
                    }
                });
            }
            List<Future<BigInteger>> results = pool.invokeAll(tasks);
            for (int i = 0; i < 8; i++) {
                assertEquals(BigInteger.valueOf((i % 3) + 1), results.get(i).get(10, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void v9InternalPercentHelpersStayHiddenAndStrictProgramsRejectUnimportedBindings() {
        try (Engine engine = new Engine()) {
            assertEquals("unbound", assertThrows(Source.Error.class,
                    () -> engine.evaluate("internal-1.ss", "%hashtable-find")).code);
            assertEquals("unbound", assertThrows(Source.Error.class,
                    () -> engine.evaluate("internal-2.ss", "%set-current-input-port!")).code);
            assertEquals("unbound", assertThrows(Source.Error.class,
                    () -> engine.evaluate("internal-3.ss", "%record-create")).code);

            // Strict program importing only (rnrs base) must not see unimported (rnrs lists) or (rnrs sorting) names.
            assertEquals("compile", assertThrows(Source.Error.class,
                    () -> engine.evaluate("strict-hide.ss", "(import (rnrs base)) (filter odd? '(1 2 3))")).code);
        }
    }
}
