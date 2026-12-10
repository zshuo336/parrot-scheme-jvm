package parrot.lang.scheme.akka;

import java.util.Objects;
import java.util.Optional;

/** Read-only context for one actor callback. */
public final class ActorInvocation {
    private final ActorHandle self;
    private final Optional<SchemeMessage> message;
    private final Optional<TraceParent> traceParent;
    private final Optional<ReplyTarget> replyTarget;

    public ActorInvocation(ActorHandle self, Optional<SchemeMessage> message,
                           Optional<TraceParent> traceParent, Optional<ReplyTarget> replyTarget) {
        this.self = Objects.requireNonNull(self, "self");
        this.message = Objects.requireNonNull(message, "message");
        this.traceParent = Objects.requireNonNull(traceParent, "traceParent");
        this.replyTarget = Objects.requireNonNull(replyTarget, "replyTarget");
    }

    public ActorHandle self() { return self; }
    public Optional<SchemeMessage> message() { return message; }
    public Optional<TraceParent> traceParent() { return traceParent; }
    public Optional<ReplyTarget> replyTarget() { return replyTarget; }
}
