package parrot.lang.scheme.akka.runtime;

/** Immutable bounded snapshot used by diagnostics and Parrot metrics. */
public final class RuntimeStats {
    public final String actorPath;
    public final ActorRuntimeState state;
    public final int mailboxDepth;
    public final int mailboxCapacity;
    public final long accepted;
    public final long rejected;
    public final long completed;
    public final long failed;
    public final long deadLettered;

    RuntimeStats(String actorPath, ActorRuntimeState state, int mailboxDepth, int mailboxCapacity,
                 long accepted, long rejected, long completed, long failed) {
        this.actorPath = actorPath;
        this.state = state;
        this.mailboxDepth = mailboxDepth;
        this.mailboxCapacity = mailboxCapacity;
        this.accepted = accepted;
        this.rejected = rejected;
        this.completed = completed;
        this.failed = failed;
        this.deadLettered = 0;
    }

    RuntimeStats(String actorPath, ActorRuntimeState state, int mailboxDepth, int mailboxCapacity,
                 long accepted, long rejected, long completed, long failed, long deadLettered) {
        this.actorPath = actorPath;
        this.state = state;
        this.mailboxDepth = mailboxDepth;
        this.mailboxCapacity = mailboxCapacity;
        this.accepted = accepted;
        this.rejected = rejected;
        this.completed = completed;
        this.failed = failed;
        this.deadLettered = deadLettered;
    }
}
