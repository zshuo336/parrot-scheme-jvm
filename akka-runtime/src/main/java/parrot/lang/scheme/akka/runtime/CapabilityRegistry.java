package parrot.lang.scheme.akka.runtime;

import java.util.HashMap;
import java.util.Map;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeActorError;

/** Tracks ownership and retirement of opaque host capabilities. */
public final class CapabilityRegistry {
    public static final Value.HostType<ActorHandle> ACTOR =
            new Value.HostType<>("akka.actor", ActorHandle.class);
    public static final Value.HostType<parrot.lang.scheme.akka.SchemeActorSystem> SYSTEM =
            new Value.HostType<>("akka.system", parrot.lang.scheme.akka.SchemeActorSystem.class);
    public static final Value.HostType<parrot.lang.scheme.akka.CancellableHandle> CANCELLABLE =
            new Value.HostType<>("akka.cancellable", parrot.lang.scheme.akka.CancellableHandle.class);
    public static final Value.HostType<parrot.lang.scheme.akka.ReplyTarget> REPLY =
            new Value.HostType<>("akka.reply", parrot.lang.scheme.akka.ReplyTarget.class);
    public static final Value.HostType<parrot.lang.scheme.akka.SchemeMessage> MESSAGE =
            new Value.HostType<>("akka.message", parrot.lang.scheme.akka.SchemeMessage.class);

    private final String ownerId;
    private final Map<String, ActorCapability> actors = new HashMap<>();

    public CapabilityRegistry(String ownerId) {
        if (ownerId == null || ownerId.isEmpty())
            throw new IllegalArgumentException("capability owner must not be empty");
        this.ownerId = ownerId;
    }

    public synchronized Value wrapActor(ActorHandle handle) {
        actors.put(key(handle), new ActorCapability(ownerId, true));
        return ACTOR.wrap(handle);
    }

    public synchronized ActorHandle actor(Value value) throws SchemeActorError {
        if (!ACTOR.accepts(value))
            throw new SchemeActorError(SchemeActorError.Code.CAPABILITY, "expected actor handle", false, null);
        ActorHandle handle = ACTOR.unwrap(value);
        ActorCapability capability = actors.get(key(handle));
        if (capability == null)
            throw new SchemeActorError(SchemeActorError.Code.CAPABILITY, "unknown actor capability", false, null);
        if (!ownerId.equals(capability.ownerId))
            throw new SchemeActorError(SchemeActorError.Code.CAPABILITY,
                    "actor capability belongs to another actor", false, null);
        if (!capability.live)
            throw new SchemeActorError(SchemeActorError.Code.CAPABILITY, "actor capability has retired", false, null);
        return handle;
    }

    public synchronized void retire(ActorHandle handle) { actors.remove(key(handle)); }
    public synchronized void close() {
        for (ActorCapability capability : actors.values()) capability.live = false;
        actors.clear();
    }
    public synchronized int liveCount() { return actors.size(); }
    public String ownerId() { return ownerId; }

    public static parrot.lang.scheme.akka.SchemeMessage message(Value value)
            throws SchemeActorError {
        if (!MESSAGE.accepts(value))
            throw new SchemeActorError(SchemeActorError.Code.CAPABILITY,
                    "expected message handle", false, null);
        return MESSAGE.unwrap(value);
    }

    public static String key(ActorHandle handle) { return handle.getClass().getName() + ':' + handle.path(); }

    private static final class ActorCapability {
        final String ownerId;
        final boolean sendable;
        boolean live = true;
        ActorCapability(String ownerId, boolean sendable) { this.ownerId = ownerId; this.sendable = sendable; }
    }
}
