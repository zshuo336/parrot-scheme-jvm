package parrot.lang.scheme.akka.runtime;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/**
 * Probes a large Scheme actor population where only a slice (default 10%) is active.
 * Args: [totalActors] [activePercent] [messagesPerActiveActor] [payloadBytes] [concurrency] [--histogram]
 */
public final class SchemeActivePopulationProbe {
    private SchemeActivePopulationProbe() {}

    public static void main(String[] args) throws Exception {
        int totalActors = 1_000;
        int activePercent = 10;
        int messagesPerActive = 10;
        int payloadBytes = 64;
        int concurrency = 64;
        boolean printHistogram = false;

        List<String> positional = new ArrayList<>();
        for (String arg : args) {
            if ("--histogram".equals(arg)) printHistogram = true;
            else positional.add(arg);
        }
        if (positional.size() > 0) totalActors = Integer.parseInt(positional.get(0));
        if (positional.size() > 1) activePercent = Integer.parseInt(positional.get(1));
        if (positional.size() > 2) messagesPerActive = Integer.parseInt(positional.get(2));
        if (positional.size() > 3) payloadBytes = Integer.parseInt(positional.get(3));
        if (positional.size() > 4) concurrency = Integer.parseInt(positional.get(4));

        int maxActors = Math.min(1_000_000, Math.max(4096, totalActors + 64));
        RuntimeSettings settings = new RuntimeSettings(
                256, 10_000_000L, Duration.ofSeconds(15), Duration.ofSeconds(30),
                ResourceLimits.DEFAULT, maxActors);

        MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();

        AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-pop-" + totalActors, settings);
        try {
            forceGc();
            long baselineHeap = memory.getHeapMemoryUsage().getUsed();

            String source = "(import (parrot actor))\n"
                    + "(define handle-message (lambda (m) "
                    + "(actor-reply (message \"pop.out#v1\" (message-payload m)))))\n";
            List<ActorHandle> handles = new ArrayList<>(totalActors);
            SpawnOptions spawnOptions = new SpawnOptions(256, SpawnOptions.Supervision.STOP, 10_000_000L);

            long createStart = System.nanoTime();
            for (int i = 0; i < totalActors; i++) {
                handles.add(system.spawn("actor-" + i,
                        new SchemeEngineBehavior("pop-" + i + ".scm", source, settings).withSystem(system),
                        spawnOptions));
            }
            long createMs = (System.nanoTime() - createStart) / 1_000_000L;

            forceGc();
            MemoryUsage idleUsage = memory.getHeapMemoryUsage();
            long idleUsed = idleUsage.getUsed();
            long idleCommitted = idleUsage.getCommitted();
            long perActorBytes = Math.max(0L, idleUsed - baselineHeap) / totalActors;
            long idleRssKb = currentRssKb();
            int platformThreads = threads.getThreadCount();
            int peakPlatformThreads = threads.getPeakThreadCount();

            if (printHistogram) {
                System.out.println("=== IDLE CLASS HISTOGRAM (" + totalActors + " actors) ===");
                printClassHistogram(30);
            }

            int activeActors = Math.max(1, (int) Math.round(totalActors * (activePercent / 100.0)));
            int totalMessages = activeActors * messagesPerActive;
            byte[] payload = new byte[payloadBytes];
            Arrays.fill(payload, (byte) 7);

            long gcCountBefore = gcCount();
            long gcTimeBefore = gcTimeMs();

            long[] latencies = new long[totalMessages];
            AtomicInteger completed = new AtomicInteger();
            AtomicInteger failed = new AtomicInteger();
            AtomicInteger rejected = new AtomicInteger();
            AtomicLong peakHeap = new AtomicLong(idleUsed);
            Semaphore permits = new Semaphore(concurrency);
            List<CompletableFuture<Void>> pending = new ArrayList<>(totalMessages);

            long activeStart = System.nanoTime();
            int sampleIndex = 0;
            for (int round = 0; round < messagesPerActive; round++) {
                for (int a = 0; a < activeActors; a++) {
                    final int idx = sampleIndex++;
                    ActorHandle target = handles.get(a);
                    permits.acquire();
                    final long sent = System.nanoTime();
                    CompletableFuture<Void> cf = system.ask(target, new SchemeMessage("pop.in#v1", payload),
                            Duration.ofSeconds(30)).handle((reply, error) -> {
                        latencies[idx] = System.nanoTime() - sent;
                        if (error != null) {
                            failed.incrementAndGet();
                        } else if ("err:scheme.actor#v1".equals(reply.typeKey())) {
                            rejected.incrementAndGet();
                        } else {
                            completed.incrementAndGet();
                        }
                        if ((idx & 255) == 0) {
                            long used = memory.getHeapMemoryUsage().getUsed();
                            peakHeap.accumulateAndGet(used, Math::max);
                        }
                        permits.release();
                        return (Void) null;
                    }).toCompletableFuture();
                    pending.add(cf);
                }
            }
            for (CompletableFuture<Void> cf : pending) cf.get(60, TimeUnit.SECONDS);
            long activeElapsedNanos = System.nanoTime() - activeStart;

            long gcCountDelta = gcCount() - gcCountBefore;
            long gcTimeDelta = gcTimeMs() - gcTimeBefore;
            long endUsed = memory.getHeapMemoryUsage().getUsed();
            peakHeap.accumulateAndGet(endUsed, Math::max);
            long endRssKb = currentRssKb();
            platformThreads = threads.getThreadCount();
            peakPlatformThreads = threads.getPeakThreadCount();

            Arrays.sort(latencies);
            double seconds = Math.max(1e-6, activeElapsedNanos / 1_000_000_000.0);
            long throughput = Math.round(completed.get() / seconds);

            System.out.println("SCHEME-ACTIVE-POPULATION {"
                    + "\"total_actors\":" + totalActors
                    + ",\"active_percent\":" + activePercent
                    + ",\"active_actors\":" + activeActors
                    + ",\"messages_per_active\":" + messagesPerActive
                    + ",\"total_messages\":" + totalMessages
                    + ",\"payload_bytes\":" + payloadBytes
                    + ",\"concurrency\":" + concurrency
                    + ",\"create_ms\":" + createMs
                    + ",\"baseline_heap_bytes\":" + baselineHeap
                    + ",\"idle_used_heap_bytes\":" + idleUsed
                    + ",\"idle_committed_heap_bytes\":" + idleCommitted
                    + ",\"per_actor_heap_bytes\":" + perActorBytes
                    + ",\"idle_rss_kb\":" + idleRssKb
                    + ",\"end_rss_kb\":" + endRssKb
                    + ",\"platform_threads\":" + platformThreads
                    + ",\"peak_platform_threads\":" + peakPlatformThreads
                    + ",\"completed\":" + completed.get()
                    + ",\"failed\":" + failed.get()
                    + ",\"rejected\":" + rejected.get()
                    + ",\"active_elapsed_ms\":" + (activeElapsedNanos / 1_000_000L)
                    + ",\"throughput_per_second\":" + throughput
                    + ",\"p50_ms\":" + millis(latencies, 0.50)
                    + ",\"p95_ms\":" + millis(latencies, 0.95)
                    + ",\"p99_ms\":" + millis(latencies, 0.99)
                    + ",\"max_ms\":" + millis(latencies, 1.0)
                    + ",\"gc_count\":" + gcCountDelta
                    + ",\"gc_time_ms\":" + gcTimeDelta
                    + ",\"peak_used_heap_bytes\":" + peakHeap.get()
                    + ",\"end_used_heap_bytes\":" + endUsed
                    + "}");
        } finally {
            system.close();
        }
    }

    private static void forceGc() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(100);
        }
    }

    private static long gcCount() {
        long total = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long count = bean.getCollectionCount();
            if (count > 0) total += count;
        }
        return total;
    }

    private static long gcTimeMs() {
        long total = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long time = bean.getCollectionTime();
            if (time > 0) total += time;
        }
        return total;
    }

    private static long currentRssKb() {
        try {
            long pid = ProcessHandle.current().pid();
            Process process = new ProcessBuilder("ps", "-o", "rss=", "-p", Long.toString(pid)).start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                process.waitFor(5, TimeUnit.SECONDS);
                return line == null ? -1L : Long.parseLong(line.trim());
            }
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private static void printClassHistogram(int topLines) {
        try {
            long pid = ProcessHandle.current().pid();
            String jcmd = System.getProperty("java.home") + "/bin/jcmd";
            Process process = new ProcessBuilder(jcmd, Long.toString(pid), "GC.class_histogram").start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int printed = 0;
                while ((line = reader.readLine()) != null) {
                    if (printed < topLines + 4 || line.startsWith("Total")) {
                        System.out.println(line);
                        printed++;
                    }
                }
            }
            process.waitFor(10, TimeUnit.SECONDS);
        } catch (Exception error) {
            System.out.println("histogram failed: " + error);
        }
    }

    private static double millis(long[] samples, double percentile) {
        if (samples.length == 0) return 0.0;
        int index = (int) Math.ceil(percentile * samples.length) - 1;
        return Math.round(samples[Math.max(0, Math.min(index, samples.length - 1))] / 10_000.0) / 100.0;
    }
}
