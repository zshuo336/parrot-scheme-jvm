package parrot.lang.scheme.akka;

import java.util.Objects;

/** Opaque identity for an actor address. Capability checks are performed by the runtime registry. */
public abstract class ActorHandle {
    private final String path;

    protected ActorHandle(String path) {
        this.path = Objects.requireNonNull(path, "path");
        if (path.isEmpty() || path.length() > 1024)
            throw new IllegalArgumentException("actor path must contain 1 to 1024 characters");
    }

    public final String path() { return path; }

    @Override public final String toString() { return path; }
}
