package parrot.lang.scheme.akka;

/** A handle mediated by a Parrot route; it never exposes a remote ActorRef locally. */
public final class RemoteActorHandle extends ActorHandle {
    private final String nodeId;

    public RemoteActorHandle(String path, String nodeId) {
        super(path);
        this.nodeId = nodeId == null ? "" : nodeId;
        if (this.nodeId.isEmpty() || this.nodeId.length() > 256)
            throw new IllegalArgumentException("remote node id must contain 1 to 256 characters");
    }

    public String nodeId() { return nodeId; }

    @Override public boolean equals(Object other) {
        return other instanceof RemoteActorHandle && path().equals(((RemoteActorHandle) other).path())
                && nodeId.equals(((RemoteActorHandle) other).nodeId);
    }

    @Override public int hashCode() { return 31 * path().hashCode() + nodeId.hashCode(); }
}
