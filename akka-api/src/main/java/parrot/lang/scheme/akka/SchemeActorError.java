package parrot.lang.scheme.akka;

import java.util.Objects;

/** Stable error contract returned across Scheme, Akka and Parrot adapters. */
public final class SchemeActorError extends Exception {
    private static final long serialVersionUID = 1L;

    public enum Code {
        ASSERTION("assertion"), CODEC("codec"), ACTOR_NOT_FOUND("actor-not-found"),
        OVERLOADED("overloaded"), TIMEOUT("timeout"), CANCELLED("cancelled"),
        RESOURCE("resource"), SUPERVISION("supervision"), TRANSPORT("transport"),
        CAPABILITY("capability");

        private final String wireName;
        Code(String wireName) { this.wireName = wireName; }
        public String wireName() { return wireName; }
    }

    private final Code code;
    private final boolean retryable;

    public SchemeActorError(Code code, String detail) { this(code, detail, false, null); }

    public SchemeActorError(Code code, String detail, boolean retryable, Throwable cause) {
        super(bounded(Objects.requireNonNull(detail, "detail")), cause);
        this.code = Objects.requireNonNull(code, "code");
        this.retryable = retryable;
    }

    public Code code() { return code; }
    public boolean retryable() { return retryable; }

    /** Stable machine-readable detail for a transport error payload. */
    public String detail() { return getMessage(); }

    private static String bounded(String value) {
        int end = 0;
        while (end < value.length() && value.codePointAt(end) < 0x80) end++;
        String ascii = value.substring(0, end);
        if (ascii.length() > 1024) return ascii.substring(0, 1024);
        if (value.length() <= 1024) return value;
        int cut = value.offsetByCodePoints(0, value.codePointCount(0, Math.min(value.length(), 2048)));
        return value.substring(0, cut > 1024 ? value.offsetByCodePoints(0, value.codePointCount(0, 1024)) : cut);
    }
}
