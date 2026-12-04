package parrot.lang.scheme.testkit;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.ThreadMXBean;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostOutcome;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.PendingToken;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.SchemeExecutor;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Black-box sustained lifecycle workload against the packaged public SDK. */
public final class LanguageSoak {
    private static final long MIB = 1L << 20, OPERATION_LIMIT_NS = 5_000_000_000L;
    private static final ResourceLimits LIMITS = new ResourceLimits(8 * MIB, MIB, MIB, 10_000_000);
    private static final String LIBRARY = "(library (soak counter) (export next!) (import (rnrs)) "
        + "(define n 40) (define (next!) (set! n (+ n 1)) n))";
    private static final String PROGRAM = "(import (rnrs) (rnrs eval) (soak counter)) "
        + "(define-syntax twice (syntax-rules () ((_ x) (let ((temporary x)) (+ temporary temporary))))) "
        + "(define-record-type item (fields (mutable value))) "
        + "(define r (make-item 40)) (item-value-set! r 42) "
        + "(define h (make-eq-hashtable)) (hashtable-set! h 'answer r) "
        + "(define (sum n a) (if (= n 0) a (sum (- n 1) (+ a n)))) "
        + "(define wind-count 0) "
        + "(define escaped (call/cc (lambda (out) (dynamic-wind "
        + "(lambda () (set! wind-count (+ wind-count 1))) (lambda () (out 42)) "
        + "(lambda () (set! wind-count (+ wind-count 1))))))) "
        + "(list (twice 21) (sum 100 0) (next!) (next!) "
        + "(item-value (hashtable-ref h 'answer #f)) escaped wind-count "
        + "(call-with-values (lambda () (values 20 22)) +) "
        + "(eval '(+ 40 2) (environment '(rnrs))) "
        + "(string=? (utf8->string (string->utf8 \"\\x4e2d;\\x1f642;\")) \"\\x4e2d;\\x1f642;\") "
        + "(get-datum (open-string-input-port \"(1 #vu8(2 3) 4/5)\")))";
    private static final String EXPECTED = "(42 5050 41 42 42 42 2 42 42 #t (1 #vu8(2 3) 4/5))";
    private static final String ALLOCATION = "(import (rnrs)) "
        + "(let loop ((kept '())) (loop (cons (make-bytevector 65536) kept)))";
    private static final String LOOP = "(let loop () (loop))";
    private static final MemoryMXBean MEMORY = ManagementFactory.getMemoryMXBean();
    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static final com.sun.management.UnixOperatingSystemMXBean UNIX =
        ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.UnixOperatingSystemMXBean
        ? (com.sun.management.UnixOperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean() : null;
    private static final long[] LATENCIES = new long[64];
    private static long operations, totalNs, maximumNs, evaluations, slices, cancellations, resourceFailures, asyncRetired, executorJobs;

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static void timed(Runnable action) {
        long start = System.nanoTime(); action.run();
        long elapsed = System.nanoTime() - start;
        require(elapsed <= OPERATION_LIMIT_NS, "operation latency exceeded 5 seconds");
        LATENCIES[elapsed == 0 ? 0 : 64 - Long.numberOfLeadingZeros(elapsed)]++;
        operations++; totalNs += elapsed; maximumNs = Math.max(maximumNs, elapsed);
    }
    private static void value(Engine.Result result, String expected) {
        require(Engine.write(result.value).equals(expected), "wrong Scheme result: " + Engine.write(result.value));
        require(result.exitStatus == null, "unexpected exit"); evaluations++;
    }
    private static void cycle(long cycle) throws Exception {
        AtomicReference<PendingToken> pending = new AtomicReference<>();
        AtomicInteger retired = new AtomicInteger();
        NativeLibrary library = new NativeLibrary("soak async", List.of(BigInteger.ONE), Map.of("wait",
            NativeLibrary.Function.asynchronous(0, 0, (context, args) -> {
                PendingToken token = context.pending(Duration.ofSeconds(5), () -> {}, retired::incrementAndGet);
                pending.set(token); return HostOutcome.pending(token);
            })));
        try (Engine engine = new Engine(text -> {}, Map.of("counter.sls", LIBRARY), List.of(library), LIMITS)) {
            timed(() -> value(engine.evaluate("mixed-" + cycle + ".ss", PROGRAM), EXPECTED));
            try (Engine.Interaction repl = engine.interaction()) {
                repl.evaluate("define.ss", "(define n 0) (define (bump!) (set! n (+ n 1)) n)");
                for (int i = 1; i <= 10; i++) {
                    final String expected = Integer.toString(i);
                    timed(() -> value(repl.evaluate("persistent.ss", "(bump!)"), expected));
                }
            }
            timed(() -> {
                List<Engine.Fiber> fibers = new ArrayList<>();
                try {
                    for (int i = 0; i < 4; i++) fibers.add(engine.start("slice.ss", "(let loop ((n 100) (s 0)) "
                        + "(if (= n 0) s (loop (- n 1) (+ n s))))"));
                    boolean active;
                    do {
                        active = false;
                        for (Engine.Fiber fiber : fibers) if (!fiber.isTerminal()) {
                            fiber.runSlice(31); slices++; active = true;
                        }
                    } while (active);
                    for (Engine.Fiber fiber : fibers) {
                        value(fiber.result(), "5050"); require(fiber.result().maxFrames <= 4, "tail frames grew");
                    }
                } finally { for (Engine.Fiber fiber : fibers) fiber.close(); }
            });
            timed(() -> {
                try (Engine.Fiber fiber = engine.start("cancel.ss", LOOP)) {
                    fiber.runSlice(31); fiber.cancel();
                    while (!fiber.isTerminal()) fiber.runSlice(31);
                    require(fiber.state() == Engine.FiberState.CANCELLED, "cancellation failed"); cancellations++;
                }
                value(engine.evaluate("after-cancel.ss", "42"), "42");
            });
            timed(() -> {
                try { engine.evaluate("allocation.ss", ALLOCATION); throw new AssertionError("allocation escaped quota"); }
                catch (Source.Error error) { require(error.code.equals("resource"), "wrong allocation condition"); resourceFailures++; }
                value(engine.evaluate("after-resource.ss", "42"), "42");
            });
            timed(() -> {
                try (Engine.Fiber fiber = engine.start("async.ss", "(import (rnrs) (soak async)) "
                        + "(call-with-values (lambda () (wait)) +)")) {
                    while (fiber.state() == Engine.FiberState.READY) fiber.runSlice(31);
                    require(fiber.state() == Engine.FiberState.WAITING, "asynchronous call did not suspend");
                    PendingToken token = pending.get();
                    require(token.succeed(List.of(new Value.Int(20), new Value.Int(22))), "completion rejected");
                    require(!token.succeed(List.of(Value.FALSE)), "duplicate completion accepted");
                    while (!fiber.isTerminal()) fiber.runSlice(31);
                    value(fiber.result(), "42");
                    require(token.isRetired() && retired.get() == 1, "pending resource not retired exactly once");
                    require(!token.succeed(List.of(Value.FALSE)), "late completion accepted"); asyncRetired++;
                }
            });
            if (cycle % 25 == 0) executor();
        }
    }
    private static void executor() throws Exception {
        SchemeExecutor executor = new SchemeExecutor(text -> {}, Map.of(), List.of(), 8, 4, 31, LIMITS);
        try {
            List<SchemeExecutor.Execution> jobs = new ArrayList<>();
            for (int i = 0; i < 4; i++) jobs.add(executor.submit("queued.ss", "(+ 40 2)"));
            for (SchemeExecutor.Execution job : jobs) { value(job.await(Duration.ofSeconds(5)), "42"); executorJobs++; }
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            SchemeExecutor.Execution cancelled = executor.submit("queued-cancel.ss", LOOP, fiber -> {
                entered.countDown();
                require(release.await(5, TimeUnit.SECONDS), "cancellation setup was not released");
                return () -> {};
            });
            try {
                require(entered.await(5, TimeUnit.SECONDS), "cancellation setup did not start");
                require(cancelled.cancel(), "executor cancellation rejected before runtime release");
            } finally { release.countDown(); }
            try { cancelled.await(Duration.ofSeconds(5)); throw new AssertionError("cancelled executor succeeded"); }
            catch (CancellationException expected) { /* Admission cancellation completes before compilation. */ }
            catch (ExecutionException error) {
                require(error.getCause() instanceof Source.Error && ((Source.Error) error.getCause()).code.equals("cancelled"),
                        "wrong executor cancellation");
            }
            value(executor.submit("executor-reuse.ss", "42").await(Duration.ofSeconds(5)), "42"); executorJobs++;
        } finally {
            executor.close(); require(executor.awaitTermination(Duration.ofSeconds(5)), "executor owner thread leaked");
        }
        require(executor.terminationFailure() == null, "executor termination failed");
    }
    private static long liveHeap() { System.gc(); return MEMORY.getHeapMemoryUsage().getUsed(); }
    private static long descriptors() { return UNIX == null ? -1 : UNIX.getOpenFileDescriptorCount(); }
    private static long percentile(double fraction) {
        long rank = (long) Math.ceil(operations * fraction), seen = 0;
        for (int i = 0; i < LATENCIES.length; i++) {
            seen += LATENCIES[i]; if (seen >= rank) return i == 63 ? Long.MAX_VALUE : 1L << i;
        }
        return 0;
    }
    public static void main(String[] args) throws Exception {
        int seconds = Integer.parseInt(args[0]), minimumCycles = Integer.parseInt(args[1]);
        require(seconds >= 1 && seconds <= 7200 && minimumCycles >= 1, "invalid soak configuration");
        for (int i = 0; i < 100; i++) cycle(i);
        long baseline = liveHeap(), initialDescriptors = descriptors();
        int initialThreads = THREADS.getThreadCount();
        long start = System.nanoTime(), nextSample = start, cycles = 0, maxLive = baseline;
        List<Long> tail = new ArrayList<>();
        while (System.nanoTime() - start < seconds * 1_000_000_000L || cycles < minimumCycles) {
            cycle(cycles++);
            if (System.nanoTime() >= nextSample) {
                long live = liveHeap(), files = descriptors();
                maxLive = Math.max(maxLive, live); tail.add(live); if (tail.size() > 5) tail.remove(0);
                require(live <= 48 * MIB, "post-GC live heap exceeded 48 MiB");
                require(files < 0 || files <= initialDescriptors + 16, "file descriptor growth exceeded 16");
                require(THREADS.getThreadCount() <= initialThreads + 4, "thread count grew by more than 4");
                System.out.println("{\"event\":\"sample\",\"cycles\":" + cycles + ",\"elapsed_ns\":" + (System.nanoTime() - start)
                    + ",\"live_heap_bytes\":" + live + ",\"file_descriptors\":" + files + ",\"threads\":" + THREADS.getThreadCount() + "}");
                System.out.flush(); nextSample = System.nanoTime() + 10_000_000_000L;
            }
        }
        long elapsed = System.nanoTime() - start;
        long last = liveHeap(); tail.add(last); tail.sort(Long::compareTo);
        long medianTail = tail.get(tail.size() / 2);
        require(medianTail <= baseline + 8 * MIB, "post-GC retained growth exceeded 8 MiB");
        require(cycles * 1_000_000_000.0 / elapsed >= 5, "throughput below 5 mixed cycles per second");
        System.out.println("{\"event\":\"complete\",\"passed\":true,\"cycles\":" + cycles + ",\"elapsed_ns\":" + elapsed
            + ",\"warmup_cycles\":100,\"operations\":" + operations + ",\"evaluations\":" + evaluations + ",\"slices\":" + slices
            + ",\"cancellations\":" + cancellations + ",\"resource_failures\":" + resourceFailures + ",\"async_retired\":" + asyncRetired
            + ",\"executor_jobs\":" + executorJobs + ",\"latency_total_ns\":" + totalNs + ",\"latency_max_ns\":" + maximumNs
            + ",\"latency_p95_upper_ns\":" + percentile(0.95) + ",\"baseline_live_heap_bytes\":" + baseline
            + ",\"max_sampled_live_heap_bytes\":" + maxLive + ",\"tail_median_live_heap_bytes\":" + medianTail
            + ",\"final_live_heap_bytes\":" + last + ",\"final_file_descriptors\":" + descriptors() + "}");
    }
}
