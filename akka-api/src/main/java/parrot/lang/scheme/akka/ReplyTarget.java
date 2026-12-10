package parrot.lang.scheme.akka;

import java.util.Objects;

/** Single-use reply capability; runtime rejects duplicate completion. */
public interface ReplyTarget {
    void reply(SchemeMessage message) throws SchemeActorError;
    void fail(SchemeActorError error) throws SchemeActorError;

    static ReplyTarget of(java.util.function.Consumer<SchemeMessage> success,
                          java.util.function.Consumer<SchemeActorError> failure) {
        Objects.requireNonNull(success, "success");
        Objects.requireNonNull(failure, "failure");
        return new ReplyTarget() {
            private boolean used;

            @Override public synchronized void reply(SchemeMessage message) throws SchemeActorError {
                checkAvailable();
                used = true;
                success.accept(Objects.requireNonNull(message, "message"));
            }

            @Override public synchronized void fail(SchemeActorError error) throws SchemeActorError {
                checkAvailable();
                used = true;
                failure.accept(Objects.requireNonNull(error, "error"));
            }

            private void checkAvailable() throws SchemeActorError {
                if (used) throw new SchemeActorError(SchemeActorError.Code.ASSERTION, "reply target already completed", false, null);
            }
        };
    }
}
