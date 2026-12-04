package parrot.lang.scheme;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Cancellation follows the executing primitive, never an asynchronous callback or cleanup. */
final class RuntimeChecks {
    private static final ThreadLocal<Scope> CURRENT=new ThreadLocal<>();
    private RuntimeChecks() {}
    static Scope enter(BooleanSupplier cancelled,Supplier<Source.Span> source) {
        Scope scope=new Scope(Objects.requireNonNull(cancelled),Objects.requireNonNull(source),CURRENT.get());
        CURRENT.set(scope); return scope;
    }
    static void check() {
        work(1);
    }
    static void work(long units) {
        Scope scope=CURRENT.get();
        if(scope!=null&&scope.cancelled.getAsBoolean())
            throw new Source.Error("cancelled","Primitive execution cancelled",scope.source.get());
        ResourceBudget.work(units);
    }
    static final class Scope implements AutoCloseable {
        private final BooleanSupplier cancelled;
        private final Supplier<Source.Span> source;
        private final Scope previous;
        private final Thread owner=Thread.currentThread();
        private boolean closed;
        private Scope(BooleanSupplier cancelled,Supplier<Source.Span> source,Scope previous) {
            this.cancelled=cancelled; this.source=source; this.previous=previous;
        }
        public void close() {
            if(Thread.currentThread()!=owner)throw new IllegalStateException("Primitive scope belongs to its owner thread");
            if(closed)return;
            if(CURRENT.get()!=this)throw new IllegalStateException("Primitive scopes must close in nesting order");
            closed=true;
            if(previous==null)CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
