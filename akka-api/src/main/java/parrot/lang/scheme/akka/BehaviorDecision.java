package parrot.lang.scheme.akka;

import java.util.Objects;

/** Result of one Scheme actor message. */
public final class BehaviorDecision {
    public enum Kind { SAME, STOP, UNHANDLED }

    private final Kind kind;
    private final SchemeMessage reply;

    private BehaviorDecision(Kind kind, SchemeMessage reply) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.reply = reply;
    }

    public static BehaviorDecision same() { return new BehaviorDecision(Kind.SAME, null); }
    public static BehaviorDecision stop() { return new BehaviorDecision(Kind.STOP, null); }
    public static BehaviorDecision unhandled() { return new BehaviorDecision(Kind.UNHANDLED, null); }
    public static BehaviorDecision reply(SchemeMessage message) {
        return new BehaviorDecision(Kind.SAME, Objects.requireNonNull(message, "reply"));
    }

    public Kind kind() { return kind; }
    public SchemeMessage reply() { return reply; }
}
