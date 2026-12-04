package parrot.lang.scheme.testkit;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostOutcome;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Public SDK contract: rejected reentry must leave an existing session usable. */
public final class InteractionBoundaryProbe {
    private InteractionBoundaryProbe() {}

    public static List<String> verify() {
        try (Engine target = new Engine(); Engine.Interaction session = target.interaction()) {
            session.evaluate("init.ss", "(define n 0)");
            Map<String, NativeLibrary.Function> functions = Map.of(
                "submit", new NativeLibrary.Function(0, 0, (args, span) -> {
                    session.start("injected.ss", "(set! n 99)"); return List.of();
                }),
                "evaluate", new NativeLibrary.Function(0, 0, (args, span) ->
                    List.of(session.evaluate("injected.ss", "(set! n 99)").value)),
                "close", new NativeLibrary.Function(0, 0, (args, span) -> {
                    session.close(); return List.of();
                }),
                "async-submit", NativeLibrary.Function.asynchronous(0, 0, (context, args) -> {
                    session.start("injected.ss", "(set! n 99)"); return HostOutcome.done(List.of());
                }));
            NativeLibrary library = new NativeLibrary("boundary test", List.of(BigInteger.ONE), functions);
            try (Engine caller = new Engine(text -> {}, Map.of(), List.of(library))) {
                for (String name : List.of("submit", "evaluate", "close", "async-submit")) {
                    boolean rejected = false;
                    try { caller.evaluate("caller.ss", "(import (boundary test)) (" + name + ")"); }
                    catch (Source.Error error) {
                        rejected = error.code.equals("host") && error.getCause() instanceof IllegalStateException;
                    }
                    require(rejected, "native " + name + " rejection");
                    require(session.isTerminal(), "no pending submission after " + name);
                    require("0".equals(session.evaluate("after.ss", "n").value.toString()), "session preserved after " + name);
                    require("42".equals(caller.evaluate("reuse.ss", "42").value.toString()), "caller reusable after " + name);
                }
            }
            session.evaluate("normal.ss", "(set! n 42)");
            require("42".equals(session.evaluate("normal-read.ss", "n").value.toString()), "normal session still mutable");
        }
        return List.of("native-submit-preserves-session", "native-evaluate-preserves-session",
            "native-close-preserves-session", "async-native-submit-preserves-session", "ordinary-session-reuse");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        System.out.println("interaction-boundary-probe: " + verify().size() + " passed");
    }
}
