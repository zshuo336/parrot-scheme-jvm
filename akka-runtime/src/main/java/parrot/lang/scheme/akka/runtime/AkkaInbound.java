package parrot.lang.scheme.akka.runtime;

import akka.actor.typed.ActorRef;
import java.util.Objects;
import java.util.Optional;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeMessage;

/** Typed envelope accepted by a Scheme actor. Akka routing identity stays separate from payload identity. */
public abstract class AkkaInbound {
    private AkkaInbound() {}

    public static AkkaInbound tell(SchemeMessage message) {
        return new Tell(Objects.requireNonNull(message, "message"));
    }

    public static AkkaInbound ask(SchemeMessage message, ActorRef<SchemeMessage> replyTo) {
        return new Ask(Objects.requireNonNull(message, "message"), Objects.requireNonNull(replyTo, "replyTo"));
    }

    /** One-way application with an explicit completion receipt. */
    public static AkkaInbound deliver(SchemeMessage message, ActorRef<DeliveryResult> replyTo) {
        return new Deliver(Objects.requireNonNull(message, "message"), Objects.requireNonNull(replyTo, "replyTo"));
    }

    /** Result of one request. */
    public static final class Tell extends AkkaInbound {
        private final SchemeMessage message;
        Tell(SchemeMessage message) { this.message = message; }
        public SchemeMessage message() { return message; }
    }

    /** Request carrying a single-use reply address. */
    public static final class Ask extends AkkaInbound {
        private final SchemeMessage message;
        private final ActorRef<SchemeMessage> replyTo;
        Ask(SchemeMessage message, ActorRef<SchemeMessage> replyTo) {
            this.message = message; this.replyTo = replyTo;
        }
        public SchemeMessage message() { return message; }
        public ActorRef<SchemeMessage> replyTo() { return replyTo; }
    }

    /** One-way message that reports when the Scheme handler has finished. */
    public static final class Deliver extends AkkaInbound {
        private final SchemeMessage message;
        private final ActorRef<DeliveryResult> replyTo;
        Deliver(SchemeMessage message, ActorRef<DeliveryResult> replyTo) {
            this.message = message; this.replyTo = replyTo;
        }
        public SchemeMessage message() { return message; }
        public ActorRef<DeliveryResult> replyTo() { return replyTo; }
    }

    /** Exactly one terminal outcome for an {@link Deliver}. */
    public abstract static class DeliveryResult {
        private DeliveryResult() {}
        public static DeliveryResult done() { return Done.INSTANCE; }
        public static DeliveryResult failed(SchemeActorError error) { return new Failed(error); }

        /** Null for a successful delivery. */
        public SchemeActorError error() { return null; }

        private static final class Done extends DeliveryResult {
            static final Done INSTANCE = new Done();
        }

        static final class Failed extends DeliveryResult {
            private final SchemeActorError error;
            Failed(SchemeActorError error) { this.error = Objects.requireNonNull(error, "error"); }
            @Override public SchemeActorError error() { return error; }
        }
    }

    /** Actor-side failure returned instead of a payload. */
    public static final class Failure extends AkkaInbound {
        private final String code;
        public Failure(String code) { this.code = Objects.requireNonNull(code, "code"); }
        public String code() { return code; }
    }
}
