package parrot.lang.scheme.akka;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** Java-only boundary implemented by the Parrot JVM adapter. */
public interface SchemeParrotPort extends AutoCloseable {
    CompletionStage<SchemeMessage> ask(String path, SchemeMessage message,
                                       Duration timeout, Optional<TraceParent> trace);
    CompletionStage<Void> tell(String path, SchemeMessage message, Optional<TraceParent> trace);
    CompletionStage<Void> deliver(String path, SchemeMessage message,
                                  Duration timeout, Optional<TraceParent> trace);
    Flow.Publisher<ReceptionEvent> subscribe(String key);

    @Override void close();
}
