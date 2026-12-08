import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostIO;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** 同一 SDK 交付物的仓外 Java 客户。仅依赖公共 API。 */
public final class EmbeddedIsolation {
    private static final int WORKERS = 8;

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
    }

    private static String value(Engine.Interaction session, String body) {
        return Engine.write(session.evaluate("session.ss", body).value);
    }

    private static void sameThread() throws InterruptedException {
        try (Engine left = new Engine(); Engine right = new Engine();
             Engine.Interaction a = left.interaction(); Engine.Interaction b = right.interaction()) {
            value(a, "(define state (vector 4))");
            value(b, "(define state (vector 7))");
            value(a, "(vector-set! state 0 41)");
            equal("7", value(b, "(vector-ref state 0)"));
            try (Engine.Fiber f = left.start("forever.ss", "(let loop () (loop))")) {
                equal(Engine.FiberState.READY, f.runSlice(64));
                Thread canceller = new Thread(f::cancel);
                canceller.start();
                canceller.join(2000);
                equal(false, canceller.isAlive());
                equal(Engine.FiberState.CANCELLED, f.runSlice(64));
                try {
                    f.result();
                    throw new AssertionError("缺少取消诊断");
                } catch (Source.Error cancelled) {
                    equal("cancelled", cancelled.code);
                }
            }
            equal("41", value(a, "(vector-ref state 0)"));
            a.close();
            left.close();
            equal("42", value(b, "(* 6 (vector-ref state 0))"));
        }
    }

    private static Callable<String> worker(int id, Path folder, CyclicBarrier together, AtomicInteger visits) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        HostIO io = new HostIO(new ByteArrayInputStream(new byte[0]), output, errors);
        AtomicReference<Thread> owner = new AtomicReference<>();
        NativeLibrary.Function rendezvous = new NativeLibrary.Function(0, 0, (args, span) -> {
            equal(owner.get(), Thread.currentThread());
            visits.incrementAndGet();
            together.await(30, TimeUnit.SECONDS);
            return List.of(new Value.Int(id));
        });
        NativeLibrary host = new NativeLibrary("business", List.of(BigInteger.ONE), Map.of("my-id", rendezvous));
        String library = "(library (settings) (export config) (import (rnrs base)) (define config " + id + "))";
        Engine vm = new Engine(io, Map.of("settings.sls", library), List.of(host), ResourceLimits.DEFAULT, folder);
        return () -> {
            owner.set(Thread.currentThread());
            try (vm) {
                String program = "(import (rnrs) (settings) (business)) "
                        + "(define shape (make-record-type-descriptor 'r #f 'shared-uid #f #f "
                        + "'#((immutable field" + id + ")))) "
                        + "(define name (my-id)) (display (+ name config)) "
                        + "(call-with-output-file \"result.txt\" (lambda (out) (display name out))) "
                        + "(list (record-type-field-names shape) name config)";
                equal("(#(field" + id + ") " + id + " " + id + ")", Engine.write(vm.evaluate("tenant.ss", program).value));
                equal(Integer.toString(2 * id), output.toString(StandardCharsets.UTF_8));
                equal(0, errors.size());
                equal(Integer.toString(id), Files.readString(folder.resolve("result.txt")));
                return vm.id();
            }
        };
    }

    private static void rejectForeignThread(ExecutorService pool) throws Exception {
        try (Engine owned = new Engine()) {
            equal("1", Engine.write(owned.evaluate("first.ss", "1").value));
            for (Runnable misuse : List.<Runnable>of(() -> owned.evaluate("other.ss", "2"), owned::close)) {
                Future<?> rejected = pool.submit(() -> {
                    try {
                        misuse.run();
                    } catch (IllegalStateException expected) {
                        return;
                    }
                    throw new AssertionError("错误线程获得所属权");
                });
                rejected.get(10, TimeUnit.SECONDS);
            }
            equal("42", Engine.write(owned.evaluate("last.ss", "(+ 40 2)").value));
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("需要一个空输出目录和当前 SDK 的核心 JAR 路径");
        }
        Path jar = Path.of(Engine.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        equal(Path.of(args[1]).toRealPath(), jar.toRealPath());
        sameThread();
        ExecutorService pool = Executors.newFixedThreadPool(WORKERS);
        try {
            rejectForeignThread(pool);
            CyclicBarrier together = new CyclicBarrier(WORKERS);
            AtomicInteger visits = new AtomicInteger();
            List<Callable<String>> jobs = new ArrayList<>();
            for (int i = 0; i < WORKERS; i++) {
                jobs.add(worker(i, Files.createDirectory(Path.of(args[0], "engine-" + i)), together, visits));
            }
            Set<String> engines = new HashSet<>();
            for (Future<String> completed : pool.invokeAll(jobs, 60, TimeUnit.SECONDS)) {
                engines.add(completed.get());
            }
            equal(WORKERS, engines.size());
            equal(WORKERS, visits.get());
            System.out.println("同线程双实例、跨线程取消、错误线程拒绝及继续求值通过");
            System.out.println("8 个工作线程分别通过同名库、同名记录 UID、相对文件、独立输出和宿主回调检查");
        } finally {
            pool.shutdownNow();
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) throw new AssertionError("线程池未退出");
        }
    }
}
