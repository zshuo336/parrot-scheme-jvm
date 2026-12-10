package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/** A bounded check that actor count does not change mailbox correctness. */
class SchemeActorScaleTest {
    @Test void oneSixteenAndTwoHundredFiftySixActorsKeepIndependentMailboxes() throws Exception {
        for (int actors : new int[]{1, 16, 256}) {
            try (AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("scheme-scale-" + actors)) {
                List<ActorHandle> handles = spawn(system, actors);
                for (int index = 0; index < actors; index++) {
                    ActorHandle handle = handles.get(index);
                    for (int message = 0; message < 4; message++)
                        system.tell(handle, new SchemeMessage("scale.v1", new byte[]{(byte) message}));
                }
                for (ActorHandle handle : handles)
                    awaitCompleted(system, handle.path(), 4);
                for (ActorHandle handle : handles) {
                    RuntimeStats stats = system.runtimeStats(handle.path());
                    assertEquals(4, stats.completed);
                    assertEquals(0, stats.rejected);
                }
                SchemeMessage reply = system.ask(handles.get(actors - 1),
                        new SchemeMessage("scale.in", new byte[]{9}), Duration.ofSeconds(5))
                        .toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertEquals("scale.out", reply.typeKey());
            }
        }
    }

    private static List<ActorHandle> spawn(AkkaSchemeActorSystem system, int count) throws Exception {
        String source = "(import (parrot actor))\n"
                + "(define handle-message (lambda (m) "
                + "(if (equal? (message-type-key m) \"scale.in\") "
                + "    (actor-reply (message \"scale.out\" (message-payload m))) #t)))\n";
        List<ActorHandle> handles = new ArrayList<>(count);
        for (int index = 0; index < count; index++)
            handles.add(system.spawn("scale-" + index, new SchemeEngineBehavior(
                    "scale-" + index + ".scm", source, RuntimeSettings.defaults()).withSystem(system),
                    new SpawnOptions()));
        return handles;
    }

    private static void awaitCompleted(AkkaSchemeActorSystem system, String path, long count)
            throws Exception {
        for (int attempt = 0; attempt < 500; attempt++) {
            RuntimeStats stats = system.runtimeStats(path);
            if (stats != null && stats.completed >= count) return;
            Thread.sleep(10);
        }
        RuntimeStats stats = system.runtimeStats(path);
        fail("actor did not complete its messages: " + path + " -> "
                + (stats == null ? "missing" : stats.completed));
    }
}
