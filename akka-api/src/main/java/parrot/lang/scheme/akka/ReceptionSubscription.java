package parrot.lang.scheme.akka;

/** Owned service registration removed when the actor runtime stops. */
public interface ReceptionSubscription extends AutoCloseable {
    @Override void close();
}
