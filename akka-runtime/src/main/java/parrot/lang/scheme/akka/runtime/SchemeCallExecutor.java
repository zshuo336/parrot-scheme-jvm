package parrot.lang.scheme.akka.runtime;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.ActorInvocation;
import parrot.lang.scheme.akka.BehaviorDecision;
import parrot.lang.scheme.akka.ReplyTarget;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeMessage;

/** Owner-thread executor for Scheme callbacks. Nothing runs on an Akka dispatcher. */
public final class SchemeCallExecutor implements AutoCloseable {
    private final String actorPath;
    private final ExecutorService owner;
    private volatile Thread ownerThread;
    private volatile boolean closed;

    public SchemeCallExecutor(String actorPath) {
        this.actorPath = Objects.requireNonNull(actorPath, "actorPath");
        this.owner = Executors.newSingleThreadExecutor(NamedOwnerThread.create(actorPath));
        CompletableFuture<Void> ready = new CompletableFuture<>();
        owner.execute(() -> {
            ownerThread = Thread.currentThread();
            ready.complete(null);
        });
        try { ready.get(10, TimeUnit.SECONDS); }
        catch (Exception error) { owner.shutdownNow(); throw new IllegalStateException("cannot start Scheme owner", error); }
    }

    public CompletionStage<Void> start(Supplier<CompletionStage<Void>> work) {
        return submit(work);
    }

    public CompletionStage<BehaviorDecision> message(
            SchemeMessage message, Supplier<CompletionStage<BehaviorDecision>> work) {
        return submit(work);
    }

    public CompletionStage<Void> stop(Supplier<CompletionStage<Void>> work) {
        return submit(work);
    }

    /** Runs a long-lived mailbox loop on the actor's owner thread. */
    public void execute(Runnable task) {
        Objects.requireNonNull(task, "task");
        try {
            owner.execute(() -> {
                if (closed) return;
                task.run();
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Retirement already closed the owner; there is no loop left to run.
        }
    }

    private <T> CompletionStage<T> submit(Supplier<CompletionStage<T>> work) {
        Objects.requireNonNull(work, "work");
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            owner.execute(() -> {
                if (closed) { result.completeExceptionally(closedError()); return; }
                try {
                    work.get().whenComplete((value, error) -> {
                        if (error == null) result.complete(value);
                        else result.completeExceptionally(error);
                    });
                } catch (Throwable error) { result.completeExceptionally(error); }
            });
        } catch (java.util.concurrent.RejectedExecutionException error) {
            result.completeExceptionally(closedError());
        }
        return result;
    }

    public boolean isOwnerThread() { return Thread.currentThread() == ownerThread; }
    public Thread ownerThread() { return ownerThread; }

    /** Stops accepting work without waiting, safe from the owner thread itself. */
    public void retireAsynchronously() {
        closed = true;
        owner.shutdown();
    }

    @Override public void close() {
        closed = true;
        owner.shutdown();
        try {
            if (!owner.awaitTermination(10, TimeUnit.SECONDS)) owner.shutdownNow();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            owner.shutdownNow();
        }
    }

    public boolean isClosed() { return closed; }

    private SchemeActorError closedError() {
        return new SchemeActorError(SchemeActorError.Code.CANCELLED,
                "Scheme actor executor is closed: " + actorPath, false, null);
    }
}
