package parrot.lang.scheme;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Invocation identity and one pending-operation slot; task/UI capabilities are added by the platform layer. */
public final class HostCallContext {
    public final String engineId, fiberId;
    public final long generation, operationId;
    public final Source.Span source;
    private final Thread dispatcher;
    private final LongSupplier clock;
    private final Consumer<PendingToken> publish;
    private final AtomicBoolean cancelled;
    private boolean sealed;
    PendingToken token;

    HostCallContext(String engineId,String fiberId,long generation,long operationId,Source.Span source,
                    LongSupplier clock,Consumer<PendingToken> publish,AtomicBoolean cancelled) {
        this.engineId=engineId; this.fiberId=fiberId; this.generation=generation; this.operationId=operationId;
        this.source=source; this.clock=clock; this.publish=publish; this.cancelled=cancelled;
        dispatcher=Thread.currentThread();
    }

    public boolean isCancelled() { return cancelled.get(); }
    public PendingToken pending(Duration timeout,Runnable cancel,AutoCloseable resource) {
        return pending(timeout,cancel,resource,null);
    }
    PendingToken pending(Duration timeout,Runnable cancel,AutoCloseable resource,Source.Error timeoutError) {
        if(Thread.currentThread()!=dispatcher)throw new IllegalStateException("Pending registration belongs to the dispatcher thread");
        if(sealed)throw new IllegalStateException("Host invocation has already returned");
        if(token!=null)throw new IllegalStateException("One host invocation may register only one pending operation");
        if(cancelled.get())throw new Source.Error("cancelled","Host invocation cancelled",source);
        token=new PendingToken(engineId,fiberId,generation,operationId,Objects.requireNonNull(timeout).toNanos(),
            source,dispatcher,clock,publish,cancel,resource,timeoutError);
        return token;
    }
    public Source.Error failure(String message) { return new Source.Error("host",Objects.requireNonNull(message),source); }
    void seal() { sealed=true; }
}
