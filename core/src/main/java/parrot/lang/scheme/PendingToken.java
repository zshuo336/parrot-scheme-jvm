package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Callback threads publish one immutable completion; only the dispatcher retires owned resources. */
public final class PendingToken {
    public enum State { PENDING, SUCCEEDED, FAILED, TIMED_OUT, CANCELLED, ABANDONED }
    static final class Completion {
        final State state;
        final List<Value> values;
        final Source.Error error;
        Completion(State state,List<Value> values,Source.Error error) {
            this.state=state; this.values=values; this.error=error;
        }
    }
    public final String engineId, fiberId;
    public final long generation, operationId, deadlineNanos;
    final Source.Span source;
    private final Thread dispatcher;
    private final LongSupplier clock;
    private final Consumer<PendingToken> publish;
    private final Runnable cancel;
    private final AutoCloseable resource;
    private final Source.Error timeoutError;
    private final AtomicReference<Completion> completion = new AtomicReference<>();
    private final AtomicBoolean retired = new AtomicBoolean();
    private final AtomicLong rejected = new AtomicLong();

    PendingToken(String engineId,String fiberId,long generation,long operationId,long timeoutNanos,
                 Source.Span source,Thread dispatcher,LongSupplier clock,Consumer<PendingToken> publish,
                 Runnable cancel,AutoCloseable resource) {
        this(engineId,fiberId,generation,operationId,timeoutNanos,source,dispatcher,clock,publish,cancel,resource,null);
    }
    PendingToken(String engineId,String fiberId,long generation,long operationId,long timeoutNanos,
                 Source.Span source,Thread dispatcher,LongSupplier clock,Consumer<PendingToken> publish,
                 Runnable cancel,AutoCloseable resource,Source.Error timeoutError) {
        this.engineId=engineId; this.fiberId=fiberId; this.generation=generation; this.operationId=operationId;
        this.source=source; this.dispatcher=dispatcher; this.clock=clock; this.publish=publish;
        this.cancel=Objects.requireNonNull(cancel); this.resource=Objects.requireNonNull(resource);
        this.timeoutError=timeoutError;
        if(timeoutNanos<0||timeoutNanos>Long.MAX_VALUE/4)throw new IllegalArgumentException("Pending timeout is outside the monotonic clock range");
        deadlineNanos=clock.getAsLong()+timeoutNanos;
    }

    public State state() { Completion result=completion.get(); return result==null ? State.PENDING : result.state; }
    public long rejectedCompletions() { return rejected.get(); }
    public boolean isRetired() { return retired.get(); }

    public boolean succeed(List<Value> values) {
        if(!accepting())return false;
        return complete(new Completion(State.SUCCEEDED,HostOutcome.checked(values),null));
    }
    public boolean fail(Source.Error error) {
        if(!accepting())return false;
        return complete(new Completion(State.FAILED,null,Objects.requireNonNull(error)));
    }

    private boolean accepting() {
        if(completion.get()!=null) { rejected.incrementAndGet(); return false; }
        if(remainingNanos()==0) { expire(); rejected.incrementAndGet(); return false; }
        return true;
    }
    private boolean complete(Completion result) {
        if(remainingNanos()==0) { expire(); rejected.incrementAndGet(); return false; }
        if(!completion.compareAndSet(null,result)) { rejected.incrementAndGet(); return false; }
        publish.accept(this); return true;
    }
    boolean expire() {
        if(remainingNanos()!=0)return false;
        if(!completion.compareAndSet(null,new Completion(State.TIMED_OUT,null,
            timeoutError==null ? new Source.Error("host-timeout","Host operation deadline expired",source) : timeoutError)))return false;
        publish.accept(this); return true;
    }
    long remainingNanos() { return Math.max(0,deadlineNanos-clock.getAsLong()); }
    Completion completion() { return completion.get(); }

    List<Throwable> retire(State reason) {
        try(ResourceBudget.Scope ignored=ResourceBudget.suspend()) { return retireUnmetered(reason); }
    }
    private List<Throwable> retireUnmetered(State reason) {
        if(Thread.currentThread()!=dispatcher)throw new IllegalStateException("Only the Fiber dispatcher may retire a pending operation");
        if(!retired.compareAndSet(false,true))return List.of();
        completion.compareAndSet(null,new Completion(reason,null,null));
        Completion terminal=completion.get();
        List<Throwable> failures=new ArrayList<>();
        NativeLibrary.enterBoundary();
        try {
            if(terminal.state==State.CANCELLED||terminal.state==State.TIMED_OUT||terminal.state==State.ABANDONED) {
                try { cancel.run(); } catch(Throwable failure) { failures.add(failure); }
            }
            try { resource.close(); } catch(Throwable failure) { failures.add(failure); }
        } finally { NativeLibrary.leaveBoundary(); }
        return List.copyOf(failures);
    }
}
