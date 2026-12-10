package parrot.lang.scheme.akka;

/** Bounded actor construction parameters. */
public final class SpawnOptions {
    public enum Supervision { RESUME, RESTART, STOP, ESCALATE }

    private final int mailboxCapacity;
    private final Supervision supervision;
    private final long instructionBudget;

    public SpawnOptions() { this(1024, Supervision.STOP, 10_000_000); }

    public SpawnOptions(int mailboxCapacity, Supervision supervision, long instructionBudget) {
        if (mailboxCapacity < 1 || mailboxCapacity > 65_536)
            throw new IllegalArgumentException("mailbox capacity must be between 1 and 65536");
        if (instructionBudget < 1 || instructionBudget > 1_000_000_000L)
            throw new IllegalArgumentException("instruction budget must be between 1 and 1000000000");
        this.mailboxCapacity = mailboxCapacity;
        if (supervision != Supervision.STOP)
            throw new IllegalArgumentException("only STOP supervision is implemented; " + supervision + " is not available");
        this.supervision = java.util.Objects.requireNonNull(supervision, "supervision");
        this.instructionBudget = instructionBudget;
    }

    public int mailboxCapacity() { return mailboxCapacity; }
    public Supervision supervision() { return supervision; }
    public long instructionBudget() { return instructionBudget; }
}
