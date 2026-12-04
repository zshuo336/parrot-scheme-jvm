package parrot.lang.scheme;

import java.util.List;
import java.util.Objects;

/** A host call either returns values, fails, or transfers one pending operation to its Fiber. */
public abstract class HostOutcome {
    private HostOutcome() {}

    public static final class Done extends HostOutcome {
        public final List<Value> values;
        private Done(List<Value> values) { this.values = checked(values); }
    }
    public static final class Failed extends HostOutcome {
        public final Source.Error error;
        private Failed(Source.Error error) { this.error = Objects.requireNonNull(error); }
    }
    public static final class Pending extends HostOutcome {
        public final PendingToken token;
        private Pending(PendingToken token) { this.token = Objects.requireNonNull(token); }
    }

    public static Done done(List<Value> values) { return new Done(values); }
    public static Failed failed(Source.Error error) { return new Failed(error); }
    public static Pending pending(PendingToken token) { return new Pending(token); }

    static List<Value> checked(List<Value> values) {
        if (values == null || values.size() > 4096) throw new IllegalArgumentException("Host result count exceeds 4096 or is null");
        return List.copyOf(values);
    }
}
