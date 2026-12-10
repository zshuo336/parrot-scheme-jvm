package parrot.lang.scheme.akka.runtime;

import java.util.Objects;
import java.util.Optional;
import parrot.lang.scheme.akka.ReplyTarget;
import parrot.lang.scheme.akka.SchemeMessage;

/** One accepted message and its optional reply capability. */
final class InboundEnvelope {
    final SchemeMessage message;
    final Optional<ReplyTarget> replyTarget;
    final Optional<DeliveryReceipt> deliveryReceipt;

    InboundEnvelope(SchemeMessage message, Optional<ReplyTarget> replyTarget) {
        this(message, replyTarget, Optional.empty());
    }

    InboundEnvelope(SchemeMessage message, Optional<ReplyTarget> replyTarget,
                    Optional<DeliveryReceipt> deliveryReceipt) {
        this.message = Objects.requireNonNull(message, "message");
        this.replyTarget = Objects.requireNonNull(replyTarget, "replyTarget");
        this.deliveryReceipt = Objects.requireNonNull(deliveryReceipt, "deliveryReceipt");
    }

    /** Terminal notification for a one-way message admitted with a receipt.
      * The runtime owns the exactly-once edge, so an implementation only needs
      * to forward the outcome to the host. */
    interface DeliveryReceipt {
        void done();
        void fail(parrot.lang.scheme.akka.SchemeActorError error);
    }
}
