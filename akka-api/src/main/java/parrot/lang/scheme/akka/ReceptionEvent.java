package parrot.lang.scheme.akka;

import java.util.Objects;

/** A bounded local/remote service-registration transition. */
public final class ReceptionEvent {
    public enum Kind { REGISTERED, UNREGISTERED }

    private final Kind kind;
    private final String key;
    private final String path;

    public ReceptionEvent(Kind kind, String key, ActorHandle actor) {
        this(kind, key, Objects.requireNonNull(actor, "actor").path());
    }

    /** Parrot receptionist events identify a route even before a local handle exists. */
    public ReceptionEvent(Kind kind, String key, String path) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.key = SchemeMessage.checkTypeKey(key);
        this.path = Objects.requireNonNull(path, "path");
    }

    public Kind kind() { return kind; }
    public String key() { return key; }
    public String path() { return path; }
}
