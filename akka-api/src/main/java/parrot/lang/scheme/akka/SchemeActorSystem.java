package parrot.lang.scheme.akka;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** Stable facade for a Scheme actor runtime bound to one Akka ActorSystem. */
public interface SchemeActorSystem extends AutoCloseable {
    ActorHandle spawn(String name, SchemeBehavior behavior, SpawnOptions options) throws SchemeActorError;
    Optional<ActorHandle> lookup(String path);
    void tell(ActorHandle target, SchemeMessage message) throws SchemeActorError;
    void stop(ActorHandle target) throws SchemeActorError;
    CompletionStage<SchemeMessage> ask(ActorHandle target, SchemeMessage message, Duration timeout);
    CancellableHandle scheduleOnce(Duration delay, ActorHandle target, SchemeMessage message) throws SchemeActorError;
    ReceptionSubscription register(String key, ActorHandle target) throws SchemeActorError;
    CompletionStage<List<ActorHandle>> find(String key, Duration timeout);
    /** Stops admitting work, waits for in-flight handlers, then retires the actor. */
    default CompletionStage<Void> drain(ActorHandle target, Duration timeout) {
        return java.util.concurrent.CompletableFuture.failedFuture(
                new UnsupportedOperationException("draining is not supported by this actor system"));
    }
    String systemName();
    boolean isClosed();
    @Override void close();
}
