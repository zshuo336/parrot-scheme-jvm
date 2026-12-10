package parrot.lang.scheme.akka.runtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** Bounded FIFO shared by Akka callbacks and the single Scheme owner thread. */
public final class ActorMailbox<T> implements AutoCloseable {
    public enum Offer { ACCEPTED, FULL, CLOSED }

    private final int capacity;
    private final ArrayDeque<T> values = new ArrayDeque<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition available = lock.newCondition();
    private boolean closed;

    public ActorMailbox(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("mailbox capacity must be positive");
        this.capacity = capacity;
    }

    public Offer offer(T value) {
        Objects.requireNonNull(value, "value");
        lock.lock();
        try {
            if (closed) return Offer.CLOSED;
            if (values.size() == capacity) return Offer.FULL;
            values.addLast(value);
            available.signal();
            return Offer.ACCEPTED;
        } finally { lock.unlock(); }
    }

    public Optional<T> take() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (values.isEmpty() && !closed) available.await();
            if (values.isEmpty()) return Optional.empty();
            return Optional.of(values.removeFirst());
        } finally { lock.unlock(); }
    }

    public void close() {
        lock.lock();
        try { closed = true; available.signalAll(); }
        finally { lock.unlock(); }
    }

    /** Removes every queued value so retirement can answer abandoned requests. */
    public List<T> drain() {
        lock.lock();
        try {
            List<T> result = new ArrayList<>(values);
            values.clear();
            return List.copyOf(result);
        } finally { lock.unlock(); }
    }

    public boolean isClosed() {
        lock.lock();
        try { return closed; } finally { lock.unlock(); }
    }

    public int size() {
        lock.lock();
        try { return values.size(); } finally { lock.unlock(); }
    }

    public int capacity() { return capacity; }
}
