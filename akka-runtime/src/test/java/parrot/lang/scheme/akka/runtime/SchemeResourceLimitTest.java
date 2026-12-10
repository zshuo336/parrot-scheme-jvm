package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/** Actor capacity, mailbox capacity and VM resource budgets at runtime. */
class SchemeResourceLimitTest {
    @Test void actorCapacityRejectsTheNextSpawnAndKeepsTheCountRecoverable() throws Exception {
        RuntimeSettings settings = new RuntimeSettings(8, 1_000_000, Duration.ofSeconds(2),
                Duration.ofSeconds(5), ResourceLimits.DEFAULT, 1);
        AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-capacity", settings);
        try {
            ActorHandle first = system.spawn("first", behavior(system), new SpawnOptions());
            SchemeActorError exhausted = assertThrows(SchemeActorError.class,
                    () -> system.spawn("second", behavior(system), new SpawnOptions()));
            assertEquals(SchemeActorError.Code.RESOURCE, exhausted.code());
            assertEquals("actor capacity exhausted: 1", exhausted.detail());
            assertTrue(system.lookup("/user/second").isEmpty());

            system.stop(first);
            assertTrue(awaitMissing(system, "/user/first"));
            ActorHandle replacement = system.spawn("second", behavior(system), new SpawnOptions());
            assertEquals("/user/second", replacement.path());
        } finally { system.close(); }
    }

    @Test void failedStartsDoNotConsumeCapacity() throws Exception {
        RuntimeSettings settings = new RuntimeSettings(8, 1_000_000, Duration.ofSeconds(2),
                Duration.ofSeconds(5), ResourceLimits.DEFAULT, 1);
        AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-capacity-failure", settings);
        try {
            SchemeEngineBehavior broken = new SchemeEngineBehavior("broken.scm",
                    "(define handle-message 1)", RuntimeSettings.defaults()).withSystem(system);
            assertThrows(SchemeActorError.class, () -> system.spawn("broken", broken, new SpawnOptions()));
            ActorHandle healthy = system.spawn("healthy", behavior(system), new SpawnOptions());
            assertEquals("/user/healthy", healthy.path());
            assertTrue(system.runtimeStats("/user/healthy") != null);
        } finally { system.close(); }
    }

    @Test void mailboxFillTurnsTellIntoADeadLetterAndAskIntoOverload() throws Exception {
        AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-mailbox-limit");
        try {
            java.util.concurrent.CompletableFuture<Void> entered = new java.util.concurrent.CompletableFuture<>();
            java.util.concurrent.CompletableFuture<Void> release = new java.util.concurrent.CompletableFuture<>();
            ActorHandle actor = system.spawn("narrow", behavior(system, entered, release),
                    new SpawnOptions(1, SpawnOptions.Supervision.STOP, 1_000_000));
            system.tell(actor, new SchemeMessage("test.v1", new byte[]{1}));
            entered.get(5, java.util.concurrent.TimeUnit.SECONDS);
            system.tell(actor, new SchemeMessage("test.v1", new byte[]{2}));
            system.tell(actor, new SchemeMessage("test.v1", new byte[]{3}));
            RuntimeStats full = awaitDeadLetter(system, "/user/narrow", 1);
            assertEquals(1, full.deadLettered);
            assertEquals(1, full.rejected);
            assertEquals(2, full.accepted);

            SchemeMessage overload = system.ask(actor, new SchemeMessage("test.v1", new byte[]{4}),
                    Duration.ofSeconds(2)).toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("err:scheme.actor#v1", overload.typeKey());
            release.complete(null);
            awaitCompleted(system, "/user/narrow", 2);
        } finally { system.close(); }
    }

    @Test void allocationAndSourceBudgetsRejectAnOversizedActorBeforePublication() throws Exception {
        ResourceLimits limits = new ResourceLimits(2048, 256, 0, 1_000_000);
        RuntimeSettings settings = new RuntimeSettings(8, 1_000_000, Duration.ofSeconds(2),
                Duration.ofSeconds(5), limits, 8);
        AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-vm-budget", settings);
        try {
            String source = "(import (parrot actor))\n(define handle-message "
                    + "(lambda (msg) (vector " + "1 ".repeat(2048) + ")))\n";
            SchemeEngineBehavior behavior = new SchemeEngineBehavior("too-large.scm", source, settings)
                    .withSystem(system);
            SchemeActorError failure = assertThrows(SchemeActorError.class,
                    () -> system.spawn("too-large", behavior, new SpawnOptions()));
            assertFalse(failure.detail().isEmpty());
            assertTrue(system.lookup("/user/too-large").isEmpty());
        } finally { system.close(); }
    }

    @Test void payloadAndTypeKeyLimitsAreExactAtTheMessageBoundary() {
        assertThrows(IllegalArgumentException.class, () -> new SchemeMessage("test.v1",
                new byte[SchemeMessage.MAX_PAYLOAD_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> new SchemeMessage(
                "x".repeat(SchemeMessage.MAX_TYPE_KEY_BYTES + 1), new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeSettings(0, 1,
                Duration.ofSeconds(1), Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeSettings(1, 1,
                Duration.ofSeconds(1), Duration.ofSeconds(1), ResourceLimits.DEFAULT, 0));
        assertThrows(IllegalArgumentException.class, () -> new SpawnOptions(8,
                SpawnOptions.Supervision.RESUME, 1_000_000));
    }

    private static SchemeEngineBehavior behavior(AkkaSchemeActorSystem system) {
        return new SchemeEngineBehavior("resource.scm",
                "(import (parrot actor))\n(define handle-message (lambda (msg) #t))\n",
                RuntimeSettings.defaults()).withSystem(system);
    }

    private static parrot.lang.scheme.akka.SchemeBehavior behavior(AkkaSchemeActorSystem system,
                                                  java.util.concurrent.CompletableFuture<Void> entered,
                                                  java.util.concurrent.CompletableFuture<Void> release) {
        return new parrot.lang.scheme.akka.SchemeBehavior() {
            @Override public java.util.concurrent.CompletionStage<Void> onStart(
                    parrot.lang.scheme.akka.ActorInvocation context) {
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
            @Override public java.util.concurrent.CompletionStage<parrot.lang.scheme.akka.BehaviorDecision> onMessage(
                    parrot.lang.scheme.akka.ActorInvocation context, SchemeMessage message) {
                entered.complete(null);
                release.join();
                return java.util.concurrent.CompletableFuture.completedFuture(
                        parrot.lang.scheme.akka.BehaviorDecision.same());
            }
            @Override public java.util.concurrent.CompletionStage<Void> onStop(
                    parrot.lang.scheme.akka.ActorInvocation context) {
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
        };
    }

    private static boolean awaitMissing(AkkaSchemeActorSystem system, String path) throws Exception {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (system.lookup(path).isEmpty()) return true;
            Thread.sleep(10);
        }
        return false;
    }

    private static RuntimeStats awaitDeadLetter(AkkaSchemeActorSystem system, String path, long count)
            throws Exception {
        for (int attempt = 0; attempt < 300; attempt++) {
            RuntimeStats stats = system.runtimeStats(path);
            if (stats != null && stats.deadLettered >= count) return stats;
            Thread.sleep(10);
        }
        RuntimeStats stats = system.runtimeStats(path);
        fail("dead-letter count did not reach " + count + ": "
                + (stats == null ? "no runtime" : stats.deadLettered));
        return stats;
    }

    private static void awaitCompleted(AkkaSchemeActorSystem system, String path, long count) throws Exception {
        for (int attempt = 0; attempt < 300; attempt++) {
            RuntimeStats stats = system.runtimeStats(path);
            if (stats == null || stats.completed >= count) return;
            Thread.sleep(10);
        }
        fail("completed count did not reach " + count);
    }
}
