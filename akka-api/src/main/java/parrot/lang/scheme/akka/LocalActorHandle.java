package parrot.lang.scheme.akka;

import java.util.Objects;

/** A handle usable only through the ActorSystem that created it. */
public final class LocalActorHandle extends ActorHandle {
    private final String systemName;
    private final long generation;

    public LocalActorHandle(String path, String systemName, long generation) {
        super(path);
        this.systemName = Objects.requireNonNull(systemName, "systemName");
        this.generation = generation;
    }

    public String systemName() { return systemName; }
    public long generation() { return generation; }

    @Override public boolean equals(Object other) {
        if (!(other instanceof LocalActorHandle)) return false;
        LocalActorHandle handle = (LocalActorHandle) other;
        return path().equals(handle.path()) && systemName.equals(handle.systemName()) && generation == handle.generation;
    }

    @Override public int hashCode() { return Objects.hash(path(), systemName, generation); }
}
