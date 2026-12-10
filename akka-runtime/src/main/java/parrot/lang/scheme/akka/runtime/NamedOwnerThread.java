package parrot.lang.scheme.akka.runtime;

import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/** Names one dedicated executor thread per Scheme actor for diagnostics and ownership checks. */
public final class NamedOwnerThread implements ThreadFactory {
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private final String prefix;

    public NamedOwnerThread(String actorPath) {
        this.prefix = "scheme-actor-" + SEQUENCE.incrementAndGet() + "-" + safe(actorPath);
    }

    @Override public Thread newThread(Runnable task) {
        Thread thread = new Thread(task, prefix);
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler((failed, error) ->
                System.err.println("[parrot-scheme] actor owner failed: " + failed.getName() + ": " + error));
        return thread;
    }

    private static String safe(String value) {
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < value.length() && result.length() < 120; index++) {
            char ch = value.charAt(index);
            result.append(Character.isLetterOrDigit(ch) || ch == '-' || ch == '_' ? ch : '_');
        }
        return result.toString();
    }
}
