package parrot.lang.scheme.akka.runtime;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.ActorInvocation;
import parrot.lang.scheme.akka.BehaviorDecision;
import parrot.lang.scheme.akka.ReplyTarget;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeMessage;

/** Mailbox and owner-thread bridge for one Scheme behavior. */
public final class SchemeActorRuntime implements AutoCloseable {
    private final ActorHandle self;
    private final ActorSpec spec;
    private final ActorMailbox<InboundEnvelope> mailbox;
    private final SchemeCallExecutor executor;
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong deadLettered = new AtomicLong();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicBoolean drainRequested = new AtomicBoolean();
    private final AtomicBoolean activeHandler = new AtomicBoolean();
    private final ReentrantLock drainLock = new ReentrantLock();
    private final Condition drainProgress = drainLock.newCondition();
    private volatile ActorRuntimeState state = ActorRuntimeState.CREATED;
    private volatile CompletableFuture<Void> processor;
    private volatile Runnable onRetired = () -> { };

    public SchemeActorRuntime(ActorHandle self, ActorSpec spec) {
        this.self = Objects.requireNonNull(self, "self");
        this.spec = Objects.requireNonNull(spec, "spec");
        this.mailbox = new ActorMailbox<>(spec.settings().mailboxCapacity());
        this.executor = new SchemeCallExecutor(self.path());
    }

    public CompletionStage<Void> start() {
        if (!started.compareAndSet(false, true)) return failedStart();
        state = ActorRuntimeState.STARTING;
        CompletableFuture<Void> result = new CompletableFuture<>();
        executor.start(() -> {
            ActorInvocation invocation = invocation(Optional.empty(), Optional.empty());
            return spec.behavior().onStart(invocation);
        }).whenComplete((ignored, error) -> {
            if (error == null) {
                state = ActorRuntimeState.RUNNING;
                processor = CompletableFuture.runAsync(this::processLoop);
                result.complete(null);
            } else {
                state = ActorRuntimeState.FAILED;
                failed.incrementAndGet();
                // A failed start has no running behavior to stop. The behavior
                // owns cleanup of resources created during initialization.
                retireExecutor();
                result.completeExceptionally(asActorError(error));
            }
        });
        return result;
    }

    public ActorMailbox.Offer offer(SchemeMessage message, Optional<ReplyTarget> replyTarget) {
        return offer(message, replyTarget, Optional.empty());
    }

    public ActorMailbox.Offer offer(SchemeMessage message, Optional<ReplyTarget> replyTarget,
                                    Optional<InboundEnvelope.DeliveryReceipt> deliveryReceipt) {
        // One snapshot decides admission. Reading the volatile field three
        // times let a concurrent lifecycle transition mix values.
        ActorRuntimeState observed = state;
        if (observed != ActorRuntimeState.RUNNING && observed != ActorRuntimeState.BUSY
                && observed != ActorRuntimeState.WAITING)
            return ActorMailbox.Offer.CLOSED;
        ActorMailbox.Offer result = mailbox.offer(new InboundEnvelope(message, replyTarget, deliveryReceipt));
        if (result == ActorMailbox.Offer.ACCEPTED) accepted.incrementAndGet();
        else rejected.incrementAndGet();
        return result;
    }

    private void processLoop() {
        try {
            while (!mailbox.isClosed()) {
                Optional<InboundEnvelope> next;
                try { next = mailbox.take(); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); return; }
                if (next.isEmpty()) return;
                InboundEnvelope envelope = next.get();
                activeHandler.set(true);
                state = ActorRuntimeState.BUSY;
                CompletionStage<BehaviorDecision> decision;
                try {
                    decision = executor.message(envelope.message, () -> {
                        ActorInvocation invocation = invocation(Optional.of(envelope.message), envelope.replyTarget);
                        return spec.behavior().onMessage(invocation, envelope.message);
                    });
                    BehaviorDecision result = decision.toCompletableFuture().join();
                    if (result != null && result.reply() != null)
                        reply(envelope.replyTarget, result.reply());
                    envelope.deliveryReceipt.ifPresent(InboundEnvelope.DeliveryReceipt::done);
                    completed.incrementAndGet();
                    if (result != null && result.kind() == BehaviorDecision.Kind.STOP) {
                        state = ActorRuntimeState.STOPPING;
                        close();
                        return;
                    }
                    state = ActorRuntimeState.RUNNING;
                    if (drainRequested.get()) state = ActorRuntimeState.DRAINING;
                    signalDrainProgress();
                } catch (Throwable error) {
                    failed.incrementAndGet();
                    state = ActorRuntimeState.FAILED;
                    failReply(envelope.replyTarget, asActorError(error));
                    failDelivery(envelope, asActorError(error));
                    close();
                    return;
                } finally {
                    activeHandler.set(false);
                    signalDrainProgress();
                }
            }
        } finally {
            if (state != ActorRuntimeState.FAILED) state = ActorRuntimeState.STOPPED;
            signalDrainProgress();
        }
    }

    /** Rejects new work immediately and closes once the active handler and queue are empty. */
    public CompletionStage<Void> drain(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative())
            return failedFuture(new IllegalArgumentException("drain timeout must be positive"));
        if (!drainRequested.compareAndSet(false, true))
            return failedFuture(new SchemeActorError(SchemeActorError.Code.ASSERTION,
                    "drain is already in progress", false, null));
        state = ActorRuntimeState.DRAINING;
        long deadline = System.nanoTime() + timeout.toNanos();
        CompletableFuture<Void> result = new CompletableFuture<>();
        CompletableFuture.runAsync(() -> {
            drainLock.lock();
            try {
                while (!drainComplete()) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        result.completeExceptionally(new SchemeActorError(
                                SchemeActorError.Code.TIMEOUT, "drain deadline elapsed", false, null));
                        return;
                    }
                    try { drainProgress.awaitNanos(remaining); }
                    catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        result.completeExceptionally(new SchemeActorError(
                                SchemeActorError.Code.CANCELLED, "drain interrupted", false, error));
                        return;
                    }
                }
            } finally { drainLock.unlock(); }
            result.complete(null);
            CompletableFuture.runAsync(this::close);
        });
        return result;
    }

    private boolean drainComplete() {
        return stopped.get() || (!activeHandler.get() && mailbox.size() == 0
                && (state == ActorRuntimeState.RUNNING || state == ActorRuntimeState.DRAINING
                    || state == ActorRuntimeState.STOPPED || state == ActorRuntimeState.FAILED));
    }

    private void signalDrainProgress() {
        drainLock.lock();
        try { drainProgress.signalAll(); } finally { drainLock.unlock(); }
    }

    /** Records a TELL that the bounded mailbox could not admit. */
    public void deadLetter(ActorMailbox.Offer offer) {
        deadLettered.incrementAndGet();
    }

    public RuntimeStats stats() {
        return new RuntimeStats(self.path(), state, mailbox.size(), mailbox.capacity(),
                accepted.get(), rejected.get(), completed.get(), failed.get(), deadLettered.get());
    }

    public ActorHandle self() { return self; }
    public RuntimeSettings settings() { return spec.settings(); }
    public ActorRuntimeState state() { return state; }

    /** Runs once when the owner executor retires, including failure paths. */
    public void onRetired(Runnable callback) {
        onRetired = Objects.requireNonNull(callback, "callback");
    }

    @Override public void close() {
        if (!closing.compareAndSet(false, true) || stopped.get()) return;
        state = ActorRuntimeState.STOPPING;
        mailbox.close();
        failAbandonedReplies();
        CompletionStage<Void> stop = stopOnOwner();
        if (executor.isOwnerThread()) {
            // The owner cannot await its own termination. The lifecycle callback
            // has already run on this thread; retire the pool from a helper.
            stop.whenComplete((ignored, error) -> retireExecutor());
        } else {
        try {
            stop.toCompletableFuture().get(spec.settings().shutdownTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
        } finally { retireExecutor(); }
        }
    }

    private CompletionStage<Void> stopOnOwner() {
        try {
            if (executor.isClosed()) return CompletableFuture.completedFuture(null);
            // Lifecycle callbacks share the mailbox's owner thread. Running
            // onStop inline would execute a Scheme VM operation on whichever
            // Akka dispatcher retired the envelope actor.
            return executor.stop(() -> spec.behavior().onStop(invocation(Optional.empty(), Optional.empty())))
                    .exceptionally(error -> null);
        } catch (Throwable error) {
            return CompletableFuture.completedFuture(null);
        }
    }

    private void retireExecutor() {
        if (!stopped.compareAndSet(false, true)) return;
        state = ActorRuntimeState.STOPPED;
        try { onRetired.run(); } catch (RuntimeException ignored) { }
        if (executor.isOwnerThread()) executor.retireAsynchronously();
        else executor.close();
    }

    private void failAbandonedReplies() {
        List<InboundEnvelope> abandoned = mailbox.drain();
        SchemeActorError cancelled = new SchemeActorError(SchemeActorError.Code.CANCELLED,
                "Scheme actor stopped before the request completed", false, null);
        for (InboundEnvelope envelope : abandoned) failReply(envelope.replyTarget, cancelled);
        for (InboundEnvelope envelope : abandoned) envelope.deliveryReceipt.ifPresent(receipt -> receipt.fail(cancelled));
    }

    private static CompletionStage<Void> failedStart() {
        return failedFuture(new SchemeActorError(SchemeActorError.Code.SUPERVISION,
                "Scheme actor is already starting, running or closed", false, null));
    }

    private static <T> CompletionStage<T> failedFuture(Throwable error) {
        CompletableFuture<T> result = new CompletableFuture<>();
        result.completeExceptionally(error);
        return result;
    }

    private ActorInvocation invocation(Optional<SchemeMessage> message, Optional<ReplyTarget> replyTarget) {
        return new ActorInvocation(self, message,
                message.flatMap(SchemeMessage::traceParent), replyTarget);
    }

    private static void failReply(Optional<ReplyTarget> target, SchemeActorError error) {
        target.ifPresent(value -> { try { value.fail(error); } catch (SchemeActorError ignored) { } });
    }

    private static void failDelivery(InboundEnvelope envelope, SchemeActorError error) {
        envelope.deliveryReceipt.ifPresent(receipt -> {
            try { receipt.fail(error); } catch (RuntimeException ignored) { }
        });
    }

    static SchemeActorError asActorError(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) current = current.getCause();
        if (current instanceof SchemeActorError) return (SchemeActorError) current;
        return new SchemeActorError(SchemeActorError.Code.SUPERVISION,
                current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage(), false, current);
    }

    private static void reply(Optional<ReplyTarget> target, SchemeMessage message) throws SchemeActorError {
        if (target.isEmpty())
            throw new SchemeActorError(SchemeActorError.Code.ASSERTION, "message has no reply target", false, null);
        target.get().reply(message);
    }
}
