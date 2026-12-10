package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.ActorInvocation;
import parrot.lang.scheme.akka.BehaviorDecision;
import parrot.lang.scheme.akka.ReceptionSubscription;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeBehavior;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/** Akka-facing mailbox contracts independent of the Scheme compiler. */
class AkkaMailboxContractTest {
    private AkkaSchemeActorSystem system;

    @AfterEach void close() {
        if (system != null) system.close();
    }

    @Test void aBlockedHandlerDoesNotBlockTheAkkaDispatcherOrOtherActors() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-dispatcher-progress");
        CompletableFuture<Void> entered = new CompletableFuture<>();
        CompletableFuture<Void> release = new CompletableFuture<>();
        ActorHandle blocked = system.spawn("blocked", blocking(entered, release), new SpawnOptions());
        ActorHandle healthy = system.spawn("healthy", behavior(), new SpawnOptions());

        system.tell(blocked, new SchemeMessage("test.v1", new byte[]{1}));
        entered.get(5, TimeUnit.SECONDS);
        long started = System.nanoTime();
        system.tell(blocked, new SchemeMessage("test.v1", new byte[]{2}));
        system.tell(healthy, new SchemeMessage("test.v1", new byte[]{3}));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(elapsedMillis < 100, "tell must not wait for the blocked Scheme handler: " + elapsedMillis);
        awaitCompleted("/user/healthy", 1);
        assertEquals(ActorRuntimeState.BUSY, system.runtimeStats("/user/blocked").state);
        release.complete(null);
        awaitCompleted("/user/blocked", 2);
    }

    @Test void theMailboxLoopRunsOnTheOwnerThreadRatherThanAPublicPoolThread() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-mailbox-thread");
        java.util.concurrent.atomic.AtomicReference<Thread> handlerThread =
                new java.util.concurrent.atomic.AtomicReference<>();
        ActorHandle actor = system.spawn("owner", new parrot.lang.scheme.akka.SchemeBehavior() {
            @Override public java.util.concurrent.CompletionStage<Void> onStart(
                    parrot.lang.scheme.akka.ActorInvocation context) {
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
            @Override public java.util.concurrent.CompletionStage<parrot.lang.scheme.akka.BehaviorDecision> onMessage(
                    parrot.lang.scheme.akka.ActorInvocation context, SchemeMessage message) {
                handlerThread.set(Thread.currentThread());
                return java.util.concurrent.CompletableFuture.completedFuture(
                        parrot.lang.scheme.akka.BehaviorDecision.same());
            }
            @Override public java.util.concurrent.CompletionStage<Void> onStop(
                    parrot.lang.scheme.akka.ActorInvocation context) {
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
        }, new SpawnOptions());
        system.tell(actor, new SchemeMessage("test.v1", new byte[]{1}));
        awaitCompleted("/user/owner", 1);
        assertTrue(handlerThread.get() != null);
        assertTrue(handlerThread.get().getName().startsWith("scheme-actor-"),
                "the handler must run on the actor owner: " + handlerThread.get().getName());
        assertEquals(NamedOwnerThread.virtualThreadsAvailable(), NamedOwnerThread.isVirtual(handlerThread.get()),
                "the owner must be a virtual thread where the JDK supports it");
        long poolLoops = Thread.getAllStackTraces().entrySet().stream()
                .filter(entry -> entry.getKey().getName().startsWith("ForkJoinPool.commonPool"))
                .filter(entry -> java.util.Arrays.stream(entry.getValue())
                        .anyMatch(frame -> frame.getClassName().endsWith("ActorMailbox")
                                && frame.getMethodName().equals("take")))
                .count();
        assertEquals(0, poolLoops, "no common-pool thread may block on an actor mailbox");
    }

    @Test void aScheduledTimerIsCancelledWhenItsActorStops() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-scheduler-stop");
        ActorHandle actor = system.spawn("sink", behavior(), new SpawnOptions());
        system.scheduleOnce(Duration.ofMillis(250), actor, new SchemeMessage("test.late", new byte[]{1}));
        system.stop(actor);
        assertTrue(awaitMissing("/user/sink"));
        Thread.sleep(400);
        assertNull(system.runtimeStats("/user/sink"), "a stopped actor must not retain a fired timer");
    }

    @Test void receptionistPublishesDeregistrationAndFindBecomesEmpty() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-receptionist-deregister");
        ActorHandle actor = system.spawn("worker", behavior(), new SpawnOptions());
        ReceptionSubscription subscription = system.register("parrot/deregister", actor);
        assertEquals(List.of(actor), system.find("parrot/deregister", Duration.ofSeconds(5))
                .toCompletableFuture().get(5, TimeUnit.SECONDS));
        subscription.close();
        subscription.close();
        List<ActorHandle> after = awaitFindEmpty("parrot/deregister");
        assertTrue(after.isEmpty(), "deregistered service must disappear: " + after);
    }

    @Test void aDuplicateStopIsHarmlessAndOnStopRunsOnce() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-duplicate-stop");
        AtomicInteger stops = new AtomicInteger();
        SchemeBehavior counted = new SchemeBehavior() {
            @Override public java.util.concurrent.CompletionStage<Void> onStart(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public java.util.concurrent.CompletionStage<BehaviorDecision> onMessage(
                    ActorInvocation context, SchemeMessage message) {
                return CompletableFuture.completedFuture(BehaviorDecision.same());
            }
            @Override public java.util.concurrent.CompletionStage<Void> onStop(ActorInvocation context) {
                stops.incrementAndGet();
                return CompletableFuture.completedFuture(null);
            }
        };
        ActorHandle actor = system.spawn("once", counted, new SpawnOptions());
        system.stop(actor);
        assertThrows(SchemeActorError.class, () -> system.stop(actor));
        assertTrue(awaitMissing("/user/once"));
        assertTrue(awaitCount(stops, 1));
        Thread.sleep(100);
        assertEquals(1, stops.get());
    }

    private SchemeBehavior behavior() {
        return new SchemeEngineBehavior("mailbox.scm",
                "(import (parrot actor))\n(define handle-message (lambda (msg) #t))\n",
                RuntimeSettings.defaults()).withSystem(system);
    }

    private static SchemeBehavior blocking(CompletableFuture<Void> entered, CompletableFuture<Void> release) {
        return new SchemeBehavior() {
            @Override public java.util.concurrent.CompletionStage<Void> onStart(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public java.util.concurrent.CompletionStage<BehaviorDecision> onMessage(
                    ActorInvocation context, SchemeMessage message) {
                entered.complete(null);
                release.join();
                return CompletableFuture.completedFuture(BehaviorDecision.same());
            }
            @Override public java.util.concurrent.CompletionStage<Void> onStop(ActorInvocation context) {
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

    private void awaitCompleted(String path, long expected) throws Exception {
        for (int attempt = 0; attempt < 300; attempt++) {
            RuntimeStats stats = system.runtimeStats(path);
            if (stats != null && stats.completed >= expected) return;
            Thread.sleep(10);
        }
        fail("handler did not complete " + expected + " messages");
    }

    private List<ActorHandle> awaitFindEmpty(String key) throws Exception {
        List<ActorHandle> handles = List.of();
        for (int attempt = 0; attempt < 200; attempt++) {
            handles = system.find(key, Duration.ofSeconds(2)).toCompletableFuture().get(3, TimeUnit.SECONDS);
            if (handles.isEmpty()) return handles;
            Thread.sleep(10);
        }
        return handles;
    }

    private static boolean awaitCount(AtomicInteger count, int expected) throws Exception {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (count.get() >= expected) return true;
            Thread.sleep(10);
        }
        return false;
    }
}
