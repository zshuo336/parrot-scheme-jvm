package parrot.lang.scheme.akka.runtime;

import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/** Creates the dedicated executor thread for one Scheme actor. */
public final class NamedOwnerThread implements ThreadFactory {
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private final String prefix;

    /** True when this JDK provides virtual threads. */
    public static boolean virtualThreadsAvailable() {
        try {
            Thread.class.getMethod("ofVirtual");
            return true;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    /** Reads Thread.isVirtual without requiring a JDK 21 compile target. */
    public static boolean isVirtual(Thread thread) {
        try {
            return (Boolean) Thread.class.getMethod("isVirtual").invoke(thread);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    /** Returns a virtual-thread factory on JDK 21+, or a platform-thread factory on JDK 11. */
    public static ThreadFactory create(String actorPath) {
        String prefix = "scheme-actor-" + SEQUENCE.incrementAndGet() + "-" + safe(actorPath);
        try {
            Class<?> virtualBuilder = Class.forName("java.lang.Thread$Builder$OfVirtual");
            Object builder = Thread.class.getMethod("ofVirtual").invoke(null);
            virtualBuilder.getMethod("name", String.class).invoke(builder, prefix);
            return (ThreadFactory) virtualBuilder.getMethod("factory").invoke(builder);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return new NamedOwnerThread(prefix, null);
        }
    }

    public NamedOwnerThread(String actorPath) {
        this.prefix = "scheme-actor-" + SEQUENCE.incrementAndGet() + "-" + safe(actorPath);
    }

    private NamedOwnerThread(String prefix, Void ignored) {
        this.prefix = prefix;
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
