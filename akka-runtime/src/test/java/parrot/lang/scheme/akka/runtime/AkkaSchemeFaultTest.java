package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.ActorInvocation;
import parrot.lang.scheme.akka.BehaviorDecision;
import parrot.lang.scheme.akka.ReplyTarget;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeBehavior;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/** Failure and resource-admission behavior for the Scheme/Akka boundary. */
class AkkaSchemeFaultTest {
    private AkkaSchemeActorSystem system;

    @AfterEach void close() {
        if (system != null) system.close();
    }

    @Test void askTimeoutAndStopLeaveNoPendingReplyOrRoute() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-fault-timeout");
        CompletableFuture<Void> entered = new CompletableFuture<>();
        CompletableFuture<Void> release = new CompletableFuture<>();
        AtomicInteger stops = new AtomicInteger();
        ActorHandle actor = system.spawn("slow", blocking(entered, release, stops), new SpawnOptions());
        CompletionStage<SchemeMessage> call = system.ask(actor,
                new SchemeMessage("test.v1", new byte[]{1}), Duration.ofMillis(80));
        entered.get(5, TimeUnit.SECONDS);
        ExecutionException timeout = assertThrows(ExecutionException.class,
                () -> call.toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(timeout.getCause() instanceof java.util.concurrent.TimeoutException,
                String.valueOf(timeout.getCause()));
        // A timed-out ask must not own the handler thread. Release the handler
        // before stopping so stop reaches onStop within the shutdown budget.
        release.complete(null);
        system.stop(actor);
        assertTrue(awaitMissing("/user/slow"));
        assertTrue(awaitStops(stops, 1), "stop callback must run exactly once");
        assertEquals(1, stops.get());
        assertEquals(0, system.runtimeStats("/user/slow") == null ? 0
                : system.runtimeStats("/user/slow").completed);
    }

    @Test void aRetiredHandleCannotSendAndTheRuntimeSnapshotIsRemoved() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-fault-retired");
        ActorHandle actor = system.spawn("sink", behavior("(lambda (msg) #t)"), new SpawnOptions());
        system.stop(actor);
        assertTrue(awaitMissing("/user/sink"));
        SchemeActorError missing = assertThrows(SchemeActorError.class,
                () -> system.tell(actor, new SchemeMessage("test.v1", new byte[]{1})));
        assertEquals(SchemeActorError.Code.ACTOR_NOT_FOUND, missing.code());
        assertTrue(awaitRetired("/user/sink"));
        assertNull(system.runtimeStats("/user/sink"));
    }

    @Test void concurrentAsksEachCompleteExactlyOnce() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-fault-concurrent");
        ActorHandle actor = system.spawn("sink", behavior(
                        "(lambda (msg) (message \"test.ok#v1\" (message-payload msg)))"),
                new SpawnOptions(4, SpawnOptions.Supervision.STOP, 1_000_000));
        List<CompletionStage<SchemeMessage>> calls = new ArrayList<>();
        for (int index = 0; index < 4; index++)
            calls.add(system.ask(actor, new SchemeMessage("test.v1", new byte[]{(byte) index}),
                    Duration.ofSeconds(5)));
        int completed = 0;
        boolean[] seen = new boolean[4];
        for (CompletionStage<SchemeMessage> call : calls) {
            SchemeMessage reply = call.toCompletableFuture().get(5, TimeUnit.SECONDS);
            completed++;
            int value = reply.payload()[0];
            assertFalse(seen[value], "each reply must belong to exactly one ask");
            seen[value] = true;
        }
        assertEquals(4, completed, "the public runtime must either complete or reject each ask");
        assertEquals(4, system.runtimeStats("/user/sink").completed);
        assertEquals(0, system.runtimeStats("/user/sink").failed);
    }

    @Test void anUnboundedSchemeHandlerIsStoppedByTheInstructionBudget() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-fault-budget");
        String source = "(import (parrot actor))\n"
                + "(define (handle-message msg) (let loop () (loop)))\n";
        SchemeEngineBehavior behavior = new SchemeEngineBehavior("loop.scm", source,
                new RuntimeSettings(16, 1000, Duration.ofSeconds(2), Duration.ofSeconds(2)))
                .withSystem(system);
        ActorHandle actor = system.spawn("loop", behavior, new SpawnOptions(16,
                SpawnOptions.Supervision.STOP, 1000));
        SchemeMessage reply = system.ask(actor, new SchemeMessage("test.loop", new byte[]{1}),
                Duration.ofSeconds(5)).toCompletableFuture().get(8, TimeUnit.SECONDS);
        assertEquals("err:scheme.actor#v1", reply.typeKey());
        assertTrue(awaitMissing("/user/loop"), "an exhausted handler must retire its route");
    }

    @Test void deliveryReceiptIsExactlyOnceWhenTheHandlerStops() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-fault-delivery");
        ActorHandle actor = system.spawn("stop-on-message",
                behavior("(lambda (msg) #t)"), new SpawnOptions());
        CompletableFuture<AkkaInbound.DeliveryResult> receipt = new CompletableFuture<>();
        AtomicInteger receipts = new AtomicInteger();
        akka.actor.typed.ActorRef<AkkaInbound.DeliveryResult> reply =
                system.akka().systemActorOf(akka.actor.typed.javadsl.Behaviors.receiveMessage(result -> {
                    receipts.incrementAndGet();
                    receipt.complete(result);
                    return akka.actor.typed.javadsl.Behaviors.stopped();
                }), "fault-receipt-" + System.nanoTime(), akka.actor.typed.Props.empty());
        system.actorRef(actor).tell(AkkaInbound.deliver(new SchemeMessage("test.v1", new byte[]{1}), reply));
        assertNull(receipt.get(5, TimeUnit.SECONDS).error());
        system.stop(actor);
        assertTrue(awaitMissing("/user/stop-on-message"));
        assertEquals(1, receipts.get(), "delivery must not be completed twice");
    }

    /**
     * A sustained ask workload crosses many lifecycle transitions of the
     * runtime state field. Admission must decide from one snapshot, so a
     * request is never reported as "actor stopping" while the actor runs.
     */
    @Test void sustainedAskLoadAdmitsEveryRequest() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-load-admission");
        ActorHandle actor = system.spawn("echo", behavior(
                        "(lambda (msg) (message \"test.ok#v1\" (message-payload msg)))"),
                new SpawnOptions(65_536, SpawnOptions.Supervision.STOP, 1_000_000_000L));
        byte[] payload = new byte[64];
        java.util.Arrays.fill(payload, (byte) 7);
        java.util.ArrayDeque<CompletionStage<SchemeMessage>> window = new java.util.ArrayDeque<>();
        int messages = 20_000;
        for (int index = 0; index < messages; index++) {
            window.add(system.ask(actor, new SchemeMessage("test.in#v1", payload),
                    Duration.ofSeconds(30)));
            if (window.size() == 64)
                assertReply(window.remove().toCompletableFuture().get(30, TimeUnit.SECONDS), payload);
        }
        while (!window.isEmpty())
            assertReply(window.remove().toCompletableFuture().get(30, TimeUnit.SECONDS), payload);
        RuntimeStats stats = system.runtimeStats("/user/echo");
        assertEquals(messages, stats.completed);
        assertEquals(0, stats.rejected);
        assertEquals(0, stats.failed);
    }

    private static void assertReply(SchemeMessage reply, byte[] payload) {
        assertEquals("test.ok#v1", reply.typeKey(),
                () -> "unexpected reply: " + new String(reply.payload(),
                        java.nio.charset.StandardCharsets.UTF_8));
        assertArrayEquals(payload, reply.payload());
    }

    private SchemeBehavior behavior(String handler) {
        return new SchemeEngineBehavior("fault.scm",
                "(import (parrot actor))\n(define handle-message " + handler + ")\n",
                RuntimeSettings.defaults()).withSystem(system);
    }

    private SchemeBehavior blocking(CompletableFuture<Void> entered, CompletableFuture<Void> release,
                                    AtomicInteger stops) {
        return new SchemeBehavior() {
            @Override public CompletionStage<Void> onStart(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<BehaviorDecision> onMessage(ActorInvocation context,
                                                                        SchemeMessage message) {
                entered.complete(null);
                release.join();
                return CompletableFuture.completedFuture(BehaviorDecision.same());
            }
            @Override public CompletionStage<Void> onStop(ActorInvocation context) {
                stops.incrementAndGet();
                return CompletableFuture.completedFuture(null);
            }
        };
    }

    private boolean awaitMissing(String path) throws Exception {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (system.lookup(path).isEmpty()) return true;
            Thread.sleep(10);
        }
        return false;
    }

    private boolean awaitRetired(String path) throws Exception {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (system.runtimeStats(path) == null) return true;
            Thread.sleep(10);
        }
        return false;
    }

    private boolean awaitStops(AtomicInteger stops, int expected) throws Exception {
        for (int attempt = 0; attempt < 500; attempt++) {
            if (stops.get() >= expected) return true;
            Thread.sleep(10);
        }
        return false;
    }
}
