package parrot.lang.scheme.akka;

/** Opaque cancellation capability returned by the scheduler. */
public interface CancellableHandle extends AutoCloseable {
    boolean cancel();
    boolean isCancelled();
    @Override default void close() { cancel(); }
}
