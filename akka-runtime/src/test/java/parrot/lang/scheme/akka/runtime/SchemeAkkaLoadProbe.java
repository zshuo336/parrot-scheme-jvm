package parrot.lang.scheme.akka.runtime;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/**
 * Repeatable local throughput and latency probe for the Scheme/Akka boundary.
 *
 * <p>This is a test-scoped measurement entry point. It is not part of the
 * published SDK surface. The numbers describe one machine, one JDK and one
 * message shape, so they are a regression baseline rather than a service
 * capacity claim.
 */
public final class SchemeAkkaLoadProbe {
    private SchemeAkkaLoadProbe() {}

    public static void main(String[] args) throws Exception {
        int messages = args.length > 0 ? Integer.parseInt(args[0]) : 5_000;
        if (messages <= 0) throw new IllegalArgumentException("messages must be positive");
        AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-load-probe");
        try {
            String source = "(import (parrot actor))\n"
                    + "(define handle-message\n"
                    + "  (lambda (m) (actor-reply (message \"probe.out#v1\" (message-payload m)))))\n";
            ActorHandle actor = system.spawn("echo", new SchemeEngineBehavior("probe.scm", source,
                    RuntimeSettings.defaults()).withSystem(system), new SpawnOptions(65_536, SpawnOptions.Supervision.STOP, 1_000_000_000L));
            byte[] payload = new byte[64];
            Arrays.fill(payload, (byte) 7);

            // Warm up the Scheme reader, the interaction and the reply path so
            // the first measured sample does not include class initialisation.
            for (int index = 0; index < 200; index++) ask(system, actor, payload);

            Queue<CompletionStage<SchemeMessage>> inFlight = new ArrayDeque<>();
            long[] latencyNanos = new long[messages];
            long start = System.nanoTime();
            for (int index = 0; index < messages; index++) {
                final int sample = index;
                final long sent = System.nanoTime();
                inFlight.add(system.ask(actor, new SchemeMessage("probe.in#v1", payload),
                        Duration.ofSeconds(30)).thenApply(reply -> {
                            latencyNanos[sample] = System.nanoTime() - sent;
                            if (!"probe.out#v1".equals(reply.typeKey()))
                                throw new IllegalStateException("unexpected reply " + reply.typeKey()
                                        + ": " + new String(reply.payload(),
                                        java.nio.charset.StandardCharsets.UTF_8));
                            if (reply.payload().length != payload.length)
                                throw new IllegalStateException("payload length changed");
                            return reply;
                        }));
                // Keep a fixed window of outstanding asks so the probe measures
                // steady-state latency instead of an unbounded queue build-up.
                if (inFlight.size() == 64)
                    inFlight.remove().toCompletableFuture().get(30, TimeUnit.SECONDS);
            }
            while (!inFlight.isEmpty())
                inFlight.remove().toCompletableFuture().get(30, TimeUnit.SECONDS);
            long elapsed = System.nanoTime() - start;

            Arrays.sort(latencyNanos);
            double seconds = elapsed / 1_000_000_000.0;
            System.out.println("SCHEME-AKKA-LOAD {"
                    + "\"messages\":" + messages
                    + ",\"concurrency\":64"
                    + ",\"payload_bytes\":" + payload.length
                    + ",\"elapsed_ms\":" + (elapsed / 1_000_000)
                    + ",\"throughput_per_second\":" + Math.round(messages / seconds)
                    + ",\"p50_ms\":" + millis(latencyNanos, 0.50)
                    + ",\"p95_ms\":" + millis(latencyNanos, 0.95)
                    + ",\"p99_ms\":" + millis(latencyNanos, 0.99)
                    + ",\"max_ms\":" + millis(latencyNanos, 1.0)
                    + ",\"completed\":" + system.runtimeStats("/user/echo").completed
                    + ",\"failed\":" + system.runtimeStats("/user/echo").failed
                    + "}");
        } finally {
            system.close();
        }
    }

    private static SchemeMessage ask(AkkaSchemeActorSystem system, ActorHandle actor, byte[] payload)
            throws Exception {
        return system.ask(actor, new SchemeMessage("probe.in#v1", payload), Duration.ofSeconds(30))
                .toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    private static double millis(long[] samples, double percentile) {
        int index = (int) Math.ceil(percentile * samples.length) - 1;
        return Math.round(samples[Math.max(0, Math.min(index, samples.length - 1))] / 10_000.0) / 100.0;
    }
}
