package parrot.lang.scheme.akka.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/** Measures the local ask path across a fixed actor population. */
public final class SchemeFanOutProbe {
    private SchemeFanOutProbe() {}

    public static void main(String[] args) throws Exception {
        int actors = args.length > 0 ? Integer.parseInt(args[0]) : 16;
        int messages = args.length > 1 ? Integer.parseInt(args[1]) : 1_000;
        if (actors <= 0 || messages <= 0)
            throw new IllegalArgumentException("actors and messages must be positive");
        AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-fanout-" + actors);
        try {
            String source = "(import (parrot actor))\n"
                    + "(define handle-message (lambda (m) "
                    + "(actor-reply (message \"fanout.out#v1\" (message-payload m)))))\n";
            List<ActorHandle> handles = new ArrayList<>(actors);
            for (int index = 0; index < actors; index++) {
                handles.add(system.spawn("actor-" + index, new SchemeEngineBehavior(
                        "fanout-" + index + ".scm", source, RuntimeSettings.defaults()).withSystem(system),
                        new SpawnOptions(4096, SpawnOptions.Supervision.STOP, 1_000_000_000L)));
            }
            byte[] payload = new byte[64];
            Arrays.fill(payload, (byte) 3);
            for (ActorHandle handle : handles) warm(system, handle, payload);

            long[] latency = new long[messages];
            long start = System.nanoTime();
            List<CompletableFuture<SchemeMessage>> window = new ArrayList<>();
            for (int index = 0; index < messages; index++) {
                final int sample = index;
                final long sent = System.nanoTime();
                waivePending(window, 64, system, handles.get(index % handles.size()), payload, latency, sample);
            }
            while (!window.isEmpty())
                window.remove(0).get(30, TimeUnit.SECONDS);
            long elapsed = System.nanoTime() - start;
            Arrays.sort(latency);
            System.out.println("SCHEME-AKKA-FANOUT {"
                    + "\"actors\":" + actors
                    + ",\"messages\":" + messages
                    + ",\"concurrency\":64"
                    + ",\"payload_bytes\":" + payload.length
                    + ",\"elapsed_ms\":" + (elapsed / 1_000_000)
                    + ",\"throughput_per_second\":" + Math.round(messages / (elapsed / 1_000_000_000.0))
                    + ",\"p50_ms\":" + millis(latency, 0.50)
                    + ",\"p95_ms\":" + millis(latency, 0.95)
                    + ",\"p99_ms\":" + millis(latency, 0.99)
                    + ",\"max_ms\":" + millis(latency, 1.0)
                    + "}");
        } finally { system.close(); }
    }

    private static void waivePending(List<CompletableFuture<SchemeMessage>> window, int capacity,
                                     AkkaSchemeActorSystem system, ActorHandle handle, byte[] payload,
                                     long[] latency, int sample) throws Exception {
        final long sent = System.nanoTime();
        window.add(system.ask(handle, new SchemeMessage("fanout.in#v1", payload),
                Duration.ofSeconds(30)).thenApply(reply -> {
                    latency[sample] = System.nanoTime() - sent;
                    return reply;
                }).toCompletableFuture());
        if (window.size() >= capacity)
            window.remove(0).get(30, TimeUnit.SECONDS);
    }

    private static void warm(AkkaSchemeActorSystem system, ActorHandle handle, byte[] payload) throws Exception {
        for (int index = 0; index < 16; index++)
            system.ask(handle, new SchemeMessage("fanout.in#v1", payload), Duration.ofSeconds(5))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static double millis(long[] samples, double percentile) {
        int index = (int) Math.ceil(percentile * samples.length) - 1;
        return Math.round(samples[Math.max(0, Math.min(index, samples.length - 1))] / 10_000.0) / 100.0;
    }
}
