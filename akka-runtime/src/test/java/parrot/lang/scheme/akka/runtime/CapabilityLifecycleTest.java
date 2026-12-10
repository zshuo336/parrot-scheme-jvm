package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.ActorInvocation;
import parrot.lang.scheme.akka.BehaviorDecision;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeBehavior;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/** Ownership, type confusion and retirement at the capability boundary. */
class CapabilityLifecycleTest {
    @Test void aRegistryRejectsUnknownForeignAndRetiredActorHandles() throws Exception {
        CapabilityRegistry first = new CapabilityRegistry("/user/first");
        CapabilityRegistry second = new CapabilityRegistry("/user/second");
        ActorHandle handle = new parrot.lang.scheme.akka.LocalActorHandle("/user/target", "capability", 1L);
        Value actorValue = first.wrapActor(handle);

        assertEquals(handle, first.actor(actorValue));
        assertEquals(1, first.liveCount());
        SchemeActorError foreign = assertThrows(SchemeActorError.class, () -> second.actor(actorValue));
        assertEquals(SchemeActorError.Code.CAPABILITY, foreign.code());
        assertEquals("unknown actor capability", foreign.detail());

        SchemeActorError mixed = assertThrows(SchemeActorError.class,
                () -> first.actor(CapabilityRegistry.MESSAGE.wrap(
                        new SchemeMessage("test.v1", new byte[]{1}))));
        assertEquals(SchemeActorError.Code.CAPABILITY, mixed.code());
        assertEquals("expected actor handle", mixed.detail());

        first.retire(handle);
        assertEquals(0, first.liveCount());
        SchemeActorError retired = assertThrows(SchemeActorError.class, () -> first.actor(actorValue));
        assertEquals(SchemeActorError.Code.CAPABILITY, retired.code());
        assertEquals("unknown actor capability", retired.detail());
    }

    @Test void aHandWrittenActorReferenceIsNotAValidCapability() {
        CapabilityRegistry registry = new CapabilityRegistry("/user/first");
        Value forged = CapabilityRegistry.ACTOR.wrap(
                new parrot.lang.scheme.akka.LocalActorHandle("/user/forged", "capability", 2L));
        SchemeActorError failure = assertThrows(SchemeActorError.class, () -> registry.actor(forged));
        assertEquals(SchemeActorError.Code.CAPABILITY, failure.code());
        assertEquals("unknown actor capability", failure.detail());
    }

    @Test void closingTheRegistryInvalidatesEveryIssuedHandle() throws Exception {
        CapabilityRegistry registry = new CapabilityRegistry("/user/first");
        ActorHandle handle = new parrot.lang.scheme.akka.LocalActorHandle("/user/target", "capability", 3L);
        Value actorValue = registry.wrapActor(handle);
        registry.close();
        assertEquals(0, registry.liveCount());
        SchemeActorError retired = assertThrows(SchemeActorError.class, () -> registry.actor(actorValue));
        assertEquals(SchemeActorError.Code.CAPABILITY, retired.code());
    }

    @Test void aStoppedChildCannotBeUsedFromItsParentAfterRetirement() throws Exception {
        AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-capability-stop");
        try {
            String child = "(import (parrot actor))\n(define handle-message (lambda (msg) #t))\n";
            String parent = "(import (parrot actor))\n"
                    + "(define handle-message (lambda (msg) "
                    + "(let ((child (actor-spawn \"gone\" \"" + escape(child) + "\")))\n"
                    + "  (actor-stop child)\n"
                    + "  (actor-tell child (message \"test.v1\" #vu8(1)))\n"
                    + "  (actor-reply (message \"test.reply\" #vu8(1))))))\n";
            SchemeEngineBehavior behavior = new SchemeEngineBehavior("capability.scm", parent,
                    RuntimeSettings.defaults()).withSystem(system);
            ActorHandle actor = system.spawn("parent", behavior, new SpawnOptions());
            SchemeMessage reply = system.ask(actor, new SchemeMessage("test.in", new byte[]{1}),
                    Duration.ofSeconds(5)).toCompletableFuture().get();
            assertEquals("err:scheme.actor#v1", reply.typeKey());
            assertTrue(new String(reply.payload(), java.nio.charset.StandardCharsets.UTF_8)
                    .contains("actor-tell"), new String(reply.payload(),
                    java.nio.charset.StandardCharsets.UTF_8));
        } finally { system.close(); }
    }

    private static String escape(String source) {
        return source.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
