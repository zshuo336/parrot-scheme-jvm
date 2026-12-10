package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.ActorInvocation;
import parrot.lang.scheme.akka.BehaviorDecision;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeBehavior;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/** Drain removes the route, rejects new work and lets admitted work finish. */
class SchemeDrainContractTest {
    private AkkaSchemeActorSystem system;

    @AfterEach void close() {
        if (system != null) system.close();
    }

    @Test void drainLetsQueuedWorkFinishAndRejectsNewRequests() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-drain-success");
        CompletableFuture<Void> entered = new CompletableFuture<>();
        CompletableFuture<Void> release = new CompletableFuture<>();
        ActorHandle actor = system.spawn("worker", blocking(entered, release),
                new SpawnOptions(4, SpawnOptions.Supervision.STOP, 1_000_000));
        system.tell(actor, new SchemeMessage("test.v1", new byte[]{1}));
        system.tell(actor, new SchemeMessage("test.v1", new byte[]{2}));
        entered.get(5, TimeUnit.SECONDS);

        CompletableFuture<Void> drained = system.drain(actor, Duration.ofSeconds(5)).toCompletableFuture();
        assertTrue(system.lookup(actor.path()).isEmpty(), "the route must be withdrawn immediately");
        SchemeActorError closed = assertThrows(SchemeActorError.class,
                () -> system.tell(actor, new SchemeMessage("test.v1", new byte[]{3})));
        assertEquals(SchemeActorError.Code.ACTOR_NOT_FOUND, closed.code());
        assertFalse(drained.isDone());

        release.complete(null);
        drained.get(5, TimeUnit.SECONDS);
        assertTrue(awaitRetired("/user/worker"));
    }

    @Test void drainDeadlineReturnsTimeoutForAStuckHandler() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-drain-timeout");
        CompletableFuture<Void> entered = new CompletableFuture<>();
        CompletableFuture<Void> release = new CompletableFuture<>();
        ActorHandle actor = system.spawn("stuck", blocking(entered, release), new SpawnOptions());
        system.tell(actor, new SchemeMessage("test.v1", new byte[]{1}));
        entered.get(5, TimeUnit.SECONDS);
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> system.drain(actor, Duration.ofMillis(80)).toCompletableFuture()
                        .get(5, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof SchemeActorError);
        assertEquals(SchemeActorError.Code.TIMEOUT,
                ((SchemeActorError) failure.getCause()).code());
        assertTrue(system.lookup(actor.path()).isEmpty());
        release.complete(null);
        assertTrue(awaitRetired("/user/stuck"),
                "a timed-out drain must not leave a live runtime behind");
    }

    @Test void drainIsSingleShotAndUnknownRoutesFail() throws Exception {
        system = AkkaSchemeActorSystem.create("scheme-drain-shape");
        ActorHandle actor = system.spawn("simple", behavior(), new SpawnOptions());
        system.drain(actor, Duration.ofSeconds(5)).toCompletableFuture().get(5, TimeUnit.SECONDS);
        ExecutionException missing = assertThrows(ExecutionException.class,
                () -> system.drain(actor, Duration.ofSeconds(5)).toCompletableFuture()
                        .get(5, TimeUnit.SECONDS));
        assertTrue(missing.getCause() instanceof SchemeActorError);
        assertEquals(SchemeActorError.Code.ACTOR_NOT_FOUND,
                ((SchemeActorError) missing.getCause()).code());
    }

    private SchemeBehavior behavior() {
        return new SchemeEngineBehavior("drain.scm",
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

    private boolean awaitRetired(String path) throws Exception {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (system.runtimeStats(path) == null) return true;
            Thread.sleep(10);
        }
        return false;
    }
}
