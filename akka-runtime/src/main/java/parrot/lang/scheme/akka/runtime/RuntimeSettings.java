package parrot.lang.scheme.akka.runtime;

import java.time.Duration;
import java.util.Objects;
import parrot.lang.scheme.ResourceLimits;

/** Immutable, bounded runtime limits. */
public final class RuntimeSettings {
    private final int mailboxCapacity;
    private final long instructionBudget;
    private final Duration askTimeout;
    private final Duration shutdownTimeout;
    private final ResourceLimits resourceLimits;
    private final int maxActors;

    public RuntimeSettings(int mailboxCapacity, long instructionBudget,
                           Duration askTimeout, Duration shutdownTimeout) {
        this(mailboxCapacity, instructionBudget, askTimeout, shutdownTimeout,
                ResourceLimits.DEFAULT, 4096);
    }

    public RuntimeSettings(int mailboxCapacity, long instructionBudget,
                           Duration askTimeout, Duration shutdownTimeout,
                           ResourceLimits resourceLimits, int maxActors) {
        if (mailboxCapacity < 1 || mailboxCapacity > 65_536)
            throw new IllegalArgumentException("mailbox capacity must be between 1 and 65536");
        if (instructionBudget < 1 || instructionBudget > 1_000_000_000L)
            throw new IllegalArgumentException("instruction budget is outside the supported range");
        if (maxActors < 1 || maxActors > 1_000_000)
            throw new IllegalArgumentException("maximum actors must be between 1 and 1000000");
        this.mailboxCapacity = mailboxCapacity;
        this.instructionBudget = instructionBudget;
        this.askTimeout = positive(askTimeout, "ask timeout");
        this.shutdownTimeout = positive(shutdownTimeout, "shutdown timeout");
        this.resourceLimits = Objects.requireNonNull(resourceLimits, "resource limits");
        this.maxActors = maxActors;
    }

    public static RuntimeSettings defaults() {
        return new RuntimeSettings(1024, 10_000_000, Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    public int mailboxCapacity() { return mailboxCapacity; }
    public long instructionBudget() { return instructionBudget; }
    public Duration askTimeout() { return askTimeout; }
    public Duration shutdownTimeout() { return shutdownTimeout; }
    public ResourceLimits resourceLimits() { return resourceLimits; }
    public int maxActors() { return maxActors; }

    private static Duration positive(Duration value, String label) {
        Objects.requireNonNull(value, label);
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException(label + " must be positive");
        return value;
    }
}
