package parrot.lang.scheme.akka.runtime;

import java.time.Duration;
import java.util.Objects;

/** Immutable, bounded runtime limits. */
public final class RuntimeSettings {
    private final int mailboxCapacity;
    private final long instructionBudget;
    private final Duration askTimeout;
    private final Duration shutdownTimeout;

    public RuntimeSettings(int mailboxCapacity, long instructionBudget,
                           Duration askTimeout, Duration shutdownTimeout) {
        if (mailboxCapacity < 1 || mailboxCapacity > 65_536)
            throw new IllegalArgumentException("mailbox capacity must be between 1 and 65536");
        if (instructionBudget < 1 || instructionBudget > 1_000_000_000L)
            throw new IllegalArgumentException("instruction budget is outside the supported range");
        this.mailboxCapacity = mailboxCapacity;
        this.instructionBudget = instructionBudget;
        this.askTimeout = positive(askTimeout, "ask timeout");
        this.shutdownTimeout = positive(shutdownTimeout, "shutdown timeout");
    }

    public static RuntimeSettings defaults() {
        return new RuntimeSettings(1024, 10_000_000, Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    public int mailboxCapacity() { return mailboxCapacity; }
    public long instructionBudget() { return instructionBudget; }
    public Duration askTimeout() { return askTimeout; }
    public Duration shutdownTimeout() { return shutdownTimeout; }

    private static Duration positive(Duration value, String label) {
        Objects.requireNonNull(value, label);
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException(label + " must be positive");
        return value;
    }
}
