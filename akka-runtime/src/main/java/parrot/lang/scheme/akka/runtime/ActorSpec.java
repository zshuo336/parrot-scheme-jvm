package parrot.lang.scheme.akka.runtime;

import java.util.Objects;
import parrot.lang.scheme.akka.SchemeBehavior;

/** Construction inputs for one Scheme actor. */
public final class ActorSpec {
    private final String name;
    private final SchemeBehavior behavior;
    private final RuntimeSettings settings;

    public ActorSpec(String name, SchemeBehavior behavior, RuntimeSettings settings) {
        this.name = checkName(name);
        this.behavior = Objects.requireNonNull(behavior, "behavior");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    public String name() { return name; }
    public SchemeBehavior behavior() { return behavior; }
    public RuntimeSettings settings() { return settings; }

    public static String checkName(String value) {
        Objects.requireNonNull(value, "name");
        if (value.isEmpty() || value.length() > 128 || value.equals(".") || value.equals(".."))
            throw new IllegalArgumentException("actor name must contain 1 to 128 safe characters");
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (!(Character.isLetterOrDigit(ch) || ch == '-' || ch == '_'))
                throw new IllegalArgumentException("actor name contains an unsupported character");
        }
        return value;
    }
}
