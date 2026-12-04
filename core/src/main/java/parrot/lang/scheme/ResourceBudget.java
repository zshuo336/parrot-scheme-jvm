package parrot.lang.scheme;

import java.util.Objects;
import java.util.function.Supplier;

/** One owner ledger follows compilation, expansion, eval, slices and persistent interactions. */
final class ResourceBudget {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    final ResourceLimits limits;
    private final Thread owner = Thread.currentThread();
    private final Source.Span fallback;
    private long allocation, sources, snapshots, work;
    ResourceBudget(ResourceLimits limits, Source.Span fallback) {
        this.limits = Objects.requireNonNull(limits); this.fallback = Objects.requireNonNull(fallback);
    }
    static ResourceBudget current() {
        Scope scope = CURRENT.get(); return scope == null ? null : scope.budget;
    }
    static Scope enter(ResourceBudget budget, Supplier<Source.Span> source) {
        if (budget != null) budget.checkOwner();
        Scope scope = new Scope(budget, source, CURRENT.get()); CURRENT.set(scope); return scope;
    }
    static Scope suspend() { return enter(null, null); }
    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Resource budget belongs to another owner");
    }
    ResourceLimits.Usage usage() { checkOwner(); return new ResourceLimits.Usage(allocation, sources, snapshots, work); }
    Source.Span fallback() { return fallback; }
    private Source.Error exhausted(String kind) {
        Scope scope = CURRENT.get();
        Source.Span span = scope == null || scope.source == null ? fallback : scope.source.get();
        return new Source.Error("resource", kind + " budget exhausted", span == null ? fallback : span);
    }
    private void reserve(long bytes, long sourceBytes, long snapshotBytes) {
        checkOwner();
        if (bytes < 0 || sourceBytes < 0 || snapshotBytes < 0) throw new IllegalArgumentException("Negative allocation");
        if (bytes > limits.allocationBytes - allocation) throw exhausted("Allocation");
        if (sourceBytes > limits.sourceBytes - sources) throw exhausted("Source");
        if (snapshotBytes > limits.snapshotBytes - snapshots) throw exhausted("Continuation snapshot");
        allocation += bytes; sources += sourceBytes; snapshots += snapshotBytes;
    }
    static void allocate(long bytes) {
        ResourceBudget budget = current(); if (budget != null) budget.reserve(bytes, 0, 0);
    }
    static int array(int length, int width) {
        if (length < 0 || width < 1) throw new IllegalArgumentException("Invalid allocation shape");
        allocate(16L + (long) length * width); return length;
    }
    static void source(int utf8Bytes, int utf16Length, int nameLength) {
        ResourceBudget budget = current();
        if (budget != null) budget.reserve(128L + utf8Bytes + 2L * utf16Length + 2L * nameLength, utf8Bytes, 0);
    }
    static void snapshot(long bytes) {
        ResourceBudget budget = current(); if (budget != null) budget.reserve(bytes, 0, bytes);
    }
    static void work(long units) {
        if (units < 0) throw new IllegalArgumentException("Negative work");
        ResourceBudget budget = current();
        if (budget == null) return;
        budget.consumeWork(units);
    }
    void consumeWork(long units) {
        if (units < 0) throw new IllegalArgumentException("Negative work");
        checkOwner();
        if (units > limits.workUnits - work) throw exhausted("Work");
        work += units;
    }
    static final class Scope implements AutoCloseable {
        final ResourceBudget budget;
        final Supplier<Source.Span> source;
        private final Scope previous;
        private final Thread owner = Thread.currentThread();
        private boolean closed;
        Scope(ResourceBudget budget, Supplier<Source.Span> source, Scope previous) {
            this.budget = budget; this.source = source; this.previous = previous;
        }
        public void close() {
            if (Thread.currentThread() != owner) throw new IllegalStateException("Resource scope belongs to another owner");
            if (closed) return;
            if (CURRENT.get() != this) throw new IllegalStateException("Resource scopes must close in nesting order");
            closed = true;
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
