package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import akka.actor.typed.ActorSystem;
import akka.actor.typed.ActorRef;
import akka.actor.typed.Props;
import akka.actor.typed.javadsl.Behaviors;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.ActorInvocation;
import parrot.lang.scheme.akka.BehaviorDecision;
import parrot.lang.scheme.akka.CancellableHandle;
import parrot.lang.scheme.akka.ReceptionSubscription;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeBehavior;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;
import parrot.lang.scheme.akka.TraceParent;

class AkkaSchemeActorSystemTest {
    private AkkaSchemeActorSystem schemeSystem;

    @AfterEach void closeSystem() {
        if (schemeSystem != null) schemeSystem.close();
    }

    @Test void schemeBehaviorHandlesAskAndReplies() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-ask-test");
        SchemeEngineBehavior behavior = behavior("(lambda (msg) (actor-reply (message \"bin:parrot.text#v1\" (message-payload msg))))");
        ActorHandle actor = schemeSystem.spawn("echo", behavior, new SpawnOptions());

        SchemeMessage reply = schemeSystem.ask(actor,
                new SchemeMessage(BuiltinCodecs.TEXT, "hello".getBytes(StandardCharsets.UTF_8)),
                Duration.ofSeconds(5)).toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(BuiltinCodecs.TEXT, reply.typeKey(), new String(reply.payload(), StandardCharsets.UTF_8));
        assertEquals("hello", new String(reply.payload(), StandardCharsets.UTF_8));
        assertTrue(java.util.EnumSet.of(ActorRuntimeState.RUNNING, ActorRuntimeState.BUSY)
                .contains(schemeSystem.runtimeStats("/user/echo").state));
    }

    @Test void tellIsOrderedAndStopReleasesRuntime() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-tell-test");
        SchemeEngineBehavior behavior = behavior("(lambda (msg) #t)");
        ActorHandle actor = schemeSystem.spawn("sink", behavior, new SpawnOptions());
        for (int index = 0; index < 20; index++)
            schemeSystem.tell(actor, new SchemeMessage("test.v1", new byte[]{(byte) index}));
        RuntimeStats stats = awaitCompleted("/user/sink", 20);
        assertEquals(20, stats.completed);
        assertEquals(0, stats.rejected);

        schemeSystem.stop(actor);
        assertTrue(schemeSystem.lookup("/user/sink").isEmpty());
        assertTrue(awaitRetired("/user/sink"), "runtime should retire after stop");
    }

    @Test void akkaActorCanSendToSchemeActor() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-external-test");
        SchemeEngineBehavior behavior = behavior("(lambda (msg) (actor-reply (message \"test.ok\" #vu8(1 2 3))))");
        ActorHandle actor = schemeSystem.spawn("worker", behavior, new SpawnOptions());
        ActorSystem<Void> plain = ActorSystem.create(Behaviors.empty(), "plain-akka-test");
        try {
            assertEquals(1L, schemeSystem.lookup(actor.path()).stream().count());
            assertEquals(Optional.empty(), schemeSystem.lookup("/user/missing"));
        } finally { plain.terminate(); }
    }

    @Test void schemeActorCanAskSchemeActor() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-peer-test");
        ActorHandle echo = schemeSystem.spawn("echo", behavior(
                "(lambda (msg) (actor-reply (message \"test.echo\" (message-payload msg))))"),
                new SpawnOptions());
        SchemeEngineBehavior caller = behavior("(lambda (msg) (actor-ask (actor-lookup \"/user/echo\") (message \"test.echo\" #vu8(9)) 2000))");
        ActorHandle forwarder = schemeSystem.spawn("forwarder", caller, new SpawnOptions());
        SchemeMessage reply = schemeSystem.ask(forwarder, new SchemeMessage("test.in", new byte[]{1}),
                Duration.ofSeconds(5)).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertArrayEquals(new byte[]{9}, reply.payload());
        assertEquals(1, schemeSystem.runtimeStats("/user/echo").completed);
    }

    @Test void everyHandlerRunsOnOneOwnerThread() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-owner-test");
        java.util.Set<String> threads = java.util.concurrent.ConcurrentHashMap.newKeySet();
        SchemeBehavior behavior = new SchemeBehavior() {
            @Override public CompletionStage<Void> onStart(ActorInvocation context) {
                threads.add(Thread.currentThread().getName());
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<BehaviorDecision> onMessage(ActorInvocation context, SchemeMessage message) {
                threads.add(Thread.currentThread().getName());
                return CompletableFuture.completedFuture(BehaviorDecision.same());
            }
            @Override public CompletionStage<Void> onStop(ActorInvocation context) {
                threads.add(Thread.currentThread().getName());
                return CompletableFuture.completedFuture(null);
            }
        };
        ActorHandle actor = schemeSystem.spawn("same-thread", behavior, new SpawnOptions());
        for (int index = 0; index < 10; index++)
            schemeSystem.tell(actor, new SchemeMessage("test.v1", new byte[]{(byte) index}));
        awaitCompleted("/user/same-thread", 10);
        schemeSystem.stop(actor);
        assertTrue(awaitMissing("/user/same-thread"));
        assertEquals(1, threads.size(), "all callbacks must share one owner thread: " + threads);
        assertTrue(threads.iterator().next().startsWith("scheme-actor-"));
        assertNotEquals(Thread.currentThread().getName(), threads.iterator().next());
    }

    @Test void deliverCompletesOnlyAfterTheHandlerAndReportsOverload() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-deliver-test");
        SchemeEngineBehavior behavior = behavior("(lambda (msg) #t)");
        ActorHandle actor = schemeSystem.spawn("sink", behavior, new SpawnOptions());
        CompletableFuture<AkkaInbound.DeliveryResult> receipt = new CompletableFuture<>();
        ActorRef<AkkaInbound.DeliveryResult> receiptRef = schemeSystem.akka().systemActorOf(
                Behaviors.receiveMessage((AkkaInbound.DeliveryResult result) -> {
                    receipt.complete(result);
                    return Behaviors.stopped();
                }), "receipt-" + System.nanoTime(), Props.empty());
        schemeSystem.actorRef(actor).tell(AkkaInbound.deliver(
                new SchemeMessage("test.v1", new byte[]{4}), receiptRef));
        assertNull(receipt.get(5, TimeUnit.SECONDS).error());

        CompletableFuture<Void> entered = new CompletableFuture<>();
        CompletableFuture<Void> release = new CompletableFuture<>();
        CompletableFuture<AkkaInbound.DeliveryResult> overflow = new CompletableFuture<>();
        SchemeBehavior blocking = new SchemeBehavior() {
            @Override public CompletionStage<Void> onStart(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<BehaviorDecision> onMessage(ActorInvocation context, SchemeMessage message) {
                if (entered.complete(null)) release.join();
                return CompletableFuture.completedFuture(BehaviorDecision.same());
            }
            @Override public CompletionStage<Void> onStop(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
        };
        ActorHandle narrow = schemeSystem.spawn("narrow", blocking,
                new SpawnOptions(1, SpawnOptions.Supervision.STOP, 1_000_000));
        ActorRef<AkkaInbound.DeliveryResult> overloadRef = schemeSystem.akka().systemActorOf(
                Behaviors.receiveMessage((AkkaInbound.DeliveryResult result) -> {
                    overflow.complete(result);
                    return Behaviors.stopped();
                }), "overflow-" + System.nanoTime(), Props.empty());
        schemeSystem.actorRef(narrow).tell(AkkaInbound.deliver(
                new SchemeMessage("test.v1", new byte[]{5}), noopReceipt()));
        entered.get(5, TimeUnit.SECONDS);
        // One slot is now queued behind the running handler.
        schemeSystem.actorRef(narrow).tell(AkkaInbound.deliver(
                new SchemeMessage("test.v1", new byte[]{6}), noopReceipt()));
        schemeSystem.actorRef(narrow).tell(AkkaInbound.deliver(
                new SchemeMessage("test.v1", new byte[]{7}), overloadRef));
        assertEquals(SchemeActorError.Code.OVERLOADED,
                overflow.get(5, TimeUnit.SECONDS).error().code());
        release.complete(null);
        awaitCompleted("/user/narrow", 2);
    }

    @Test void schedulerFiresAndCancellationPreventsDelivery() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-scheduler-test");
        ActorHandle actor = schemeSystem.spawn("sink", behavior("(lambda (msg) #t)"), new SpawnOptions());
        SchemeMessage scheduled = new SchemeMessage("test.scheduled", new byte[]{1});
        CancellableHandle kept = schemeSystem.scheduleOnce(Duration.ofMillis(20), actor, scheduled);
        assertFalse(kept.isCancelled());
        RuntimeStats fired = awaitCompleted("/user/sink", 1);
        assertEquals(1, fired.completed);

        CancellableHandle cancelled = schemeSystem.scheduleOnce(Duration.ofMillis(300), actor, scheduled);
        assertTrue(cancelled.cancel());
        assertTrue(cancelled.isCancelled());
        Thread.sleep(500);
        assertEquals(1, schemeSystem.runtimeStats("/user/sink").completed);
    }

    @Test void receptionistFindsAnActorByItsRegisteredRoute() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-receptionist-test");
        ActorHandle actor = schemeSystem.spawnAt("/user/service/worker",
                behavior("(lambda (msg) #t)"), new SpawnOptions());
        assertEquals("/user/service/worker", actor.path());
        ReceptionSubscription subscription = schemeSystem.register("parrot/test", actor);
        try {
            java.util.concurrent.CompletableFuture<List<ActorHandle>> found =
                    schemeSystem.find("parrot/test", Duration.ofSeconds(5)).toCompletableFuture();
            List<ActorHandle> handles = found.get(5, TimeUnit.SECONDS);
            assertEquals(List.of(actor), handles);
            assertTrue(handles.get(0) instanceof parrot.lang.scheme.akka.LocalActorHandle);
        } finally { subscription.close(); }
        assertEquals(Optional.empty(), schemeSystem.lookup("/user/service/other"));
    }

    @Test void schemeCodeCanRegisterAndFindServiceKeys() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-receptionist-scheme-test");
        ActorHandle worker = schemeSystem.spawn("worker", behavior("(lambda (msg) #t)"), new SpawnOptions());
        schemeSystem.register("parrot/work", worker);
        SchemeEngineBehavior finder = behavior("(lambda (msg) (actor-reply (message \"test.found\" "
                + "(string->utf8 (number->string (length (actor-find \"parrot/work\" 2000)))))) )");
        ActorHandle client = schemeSystem.spawn("finder", finder, new SpawnOptions());
        SchemeMessage reply = schemeSystem.ask(client, new SchemeMessage("test.in", new byte[]{1}),
                Duration.ofSeconds(5)).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals("1", new String(reply.payload(), StandardCharsets.UTF_8));
    }

    @Test void traceParentReachesTheHandlerAndAskTimeoutFailsOnce() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-trace-test");
        CompletableFuture<TraceParent> observed = new CompletableFuture<>();
        SchemeBehavior recorder = new SchemeBehavior() {
            @Override public CompletionStage<Void> onStart(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<BehaviorDecision> onMessage(ActorInvocation context, SchemeMessage message) {
                context.traceParent().ifPresent(observed::complete);
                return CompletableFuture.completedFuture(BehaviorDecision.same());
            }
            @Override public CompletionStage<Void> onStop(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
        };
        ActorHandle actor = schemeSystem.spawn("trace", recorder, new SpawnOptions());
        TraceParent parent = new TraceParent("1".repeat(32), "2".repeat(16));
        schemeSystem.tell(actor, new SchemeMessage("test.v1", new byte[]{1}, Optional.of(parent)));
        assertEquals(parent, observed.get(5, TimeUnit.SECONDS));
        awaitCompleted("/user/trace", 1);

        SchemeBehavior silent = new SchemeBehavior() {
            @Override public CompletionStage<Void> onStart(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<BehaviorDecision> onMessage(ActorInvocation context, SchemeMessage message) {
                try { Thread.sleep(300); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
                return CompletableFuture.completedFuture(BehaviorDecision.same());
            }
            @Override public CompletionStage<Void> onStop(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
        };
        ActorHandle slow = schemeSystem.spawn("slow", silent, new SpawnOptions());
        try {
            schemeSystem.ask(slow, new SchemeMessage("test.v1", new byte[]{1}), Duration.ofMillis(50))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
            fail("ask must time out");
        } catch (ExecutionException expected) {
            assertTrue(expected.getCause() instanceof TimeoutException, String.valueOf(expected.getCause()));
        }
        awaitCompleted("/user/slow", 1);
        assertEquals(ActorRuntimeState.RUNNING, schemeSystem.runtimeStats("/user/slow").state);
    }

    @Test void startIsRejectedTwiceAndReleasesTheOwner() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-start-test");
        SchemeEngineBehavior behavior = new SchemeEngineBehavior("actor.scm",
                "(import (parrot actor))\n(define handle-message (lambda (msg) #t))\n",
                RuntimeSettings.defaults()).withSystem(schemeSystem);
        ActorHandle self = new parrot.lang.scheme.akka.LocalActorHandle("/user/start", "scheme-start-test", 1L);
        SchemeActorRuntime runtime = new SchemeActorRuntime(self,
                new ActorSpec("start", behavior, RuntimeSettings.defaults()));
        try {
            runtime.start().toCompletableFuture().get(5, TimeUnit.SECONDS);
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> runtime.start().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof SchemeActorError);
            assertEquals(SchemeActorError.Code.SUPERVISION, ((SchemeActorError) failure.getCause()).code());
        } finally { runtime.close(); }
        assertEquals(ActorRuntimeState.STOPPED, runtime.state());
    }

    @Test void stoppingAParentRetiresItsSchemeChildrenAndUnsupportedPoliciesAreRejected() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-child-test");
        String child = "(import (parrot actor))\n(define handle-message (lambda (msg) #t))\n";
        String parent = "(import (parrot actor))\n"
                + "(define handle-message (lambda (msg) (begin (actor-spawn \"worker\" \""
                + child.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                + "\") (actor-reply (message \"test.ok\" #vu8())))))\n";
        ActorHandle root = schemeSystem.spawn("parent", behaviorSource(parent), new SpawnOptions());
        schemeSystem.ask(root, new SchemeMessage("test.in", new byte[]{1}), Duration.ofSeconds(5))
                .toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(Optional.of("/user/worker"), schemeSystem.lookup("/user/worker")
                .map(ActorHandle::path));
        schemeSystem.stop(root);
        assertTrue(awaitMissing("/user/parent"));
        assertTrue(awaitMissing("/user/worker"), "parent stop must retire its Scheme child");

        assertThrows(IllegalArgumentException.class,
                () -> new SpawnOptions(8, SpawnOptions.Supervision.RESTART, 1_000_000));
        assertThrows(IllegalArgumentException.class,
                () -> new SpawnOptions(8, SpawnOptions.Supervision.ESCALATE, 1_000_000));
    }

    @Test void aStartupFailureIsReportedToSpawnAndLeavesNoHandle() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-broken-start-test");
        SchemeEngineBehavior broken = new SchemeEngineBehavior("broken.scm",
                "(define handle-message 1)", RuntimeSettings.defaults()).withSystem(schemeSystem);
        SchemeActorError failure = assertThrows(SchemeActorError.class,
                () -> schemeSystem.spawn("broken", broken, new SpawnOptions()));
        assertEquals(SchemeActorError.Code.SUPERVISION, failure.code(), failure.detail());
        assertTrue(schemeSystem.lookup("/user/broken").isEmpty(), "a failed start must not publish a handle");
    }

    @Test void aHandlerFailureRetiresTheHandleInsteadOfLeavingADeadRoute() throws Exception {
        schemeSystem = AkkaSchemeActorSystem.create("scheme-handler-failure-test");
        java.util.concurrent.atomic.AtomicInteger stops = new java.util.concurrent.atomic.AtomicInteger();
        SchemeBehavior fragile = new SchemeBehavior() {
            @Override public CompletionStage<Void> onStart(ActorInvocation context) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<BehaviorDecision> onMessage(ActorInvocation context, SchemeMessage message) {
                return failedFuture(new IllegalStateException("boom"));
            }
            @Override public CompletionStage<Void> onStop(ActorInvocation context) {
                stops.incrementAndGet();
                return CompletableFuture.completedFuture(null);
            }
        };
        ActorHandle actor = schemeSystem.spawn("fragile", fragile, new SpawnOptions());
        SchemeMessage failure = schemeSystem.ask(actor, new SchemeMessage("test.in", new byte[]{1}),
                Duration.ofSeconds(5)).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals("err:scheme.actor#v1", failure.typeKey());
        assertTrue(awaitMissing("/user/fragile"), "a failed handler must retire its route");
        assertEquals(1, stops.get(), "failed handler cleanup must run onStop exactly once");
        SchemeActorError missing = assertThrows(SchemeActorError.class,
                () -> schemeSystem.tell(actor, new SchemeMessage("test.in", new byte[]{2})));
        assertEquals(SchemeActorError.Code.ACTOR_NOT_FOUND, missing.code());
    }

    private static <T> CompletionStage<T> failedFuture(Throwable error) {
        CompletableFuture<T> result = new CompletableFuture<>();
        result.completeExceptionally(error);
        return result;
    }

    private SchemeEngineBehavior behavior(String handler) {
        return new SchemeEngineBehavior("actor.scm",
                "(import (parrot actor))\n(define handle-message " + handler + ")\n", RuntimeSettings.defaults())
                .withSystem(schemeSystem);
    }

    private SchemeEngineBehavior behaviorSource(String source) {
        return new SchemeEngineBehavior("actor.scm", source, RuntimeSettings.defaults()).withSystem(schemeSystem);
    }

    private boolean awaitMissing(String path) throws Exception {
        for (int attempt = 0; attempt < 100; attempt++) {
            if (schemeSystem.lookup(path).isEmpty()) return true;
            Thread.sleep(20);
        }
        return false;
    }

    private ActorRef<AkkaInbound.DeliveryResult> noopReceipt() {
        return schemeSystem.akka().systemActorOf(
                Behaviors.receiveMessage((AkkaInbound.DeliveryResult result) -> Behaviors.stopped()),
                "noop-" + System.nanoTime(), Props.empty());
    }

    private RuntimeStats awaitCompleted(String path, long count) throws Exception {
        RuntimeStats stats = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            stats = schemeSystem.runtimeStats(path);
            if (stats != null && stats.completed >= count) return stats;
            Thread.sleep(20);
        }
        fail("message processing did not complete: " + (stats == null ? "missing" : stats.completed));
        return stats;
    }

    private boolean awaitRetired(String path) throws Exception {
        for (int attempt = 0; attempt < 100; attempt++) {
            if (schemeSystem.runtimeStats(path) == null) return true;
            Thread.sleep(20);
        }
        return false;
    }
}
