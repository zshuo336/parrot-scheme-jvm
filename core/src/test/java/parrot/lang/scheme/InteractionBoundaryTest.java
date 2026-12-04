package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InteractionBoundaryTest {
    private NativeLibrary library(NativeLibrary.Body callback) {
        return new NativeLibrary("boundary test", List.of(BigInteger.ONE),
            Map.of("invoke", new NativeLibrary.Function(0, 0, callback)));
    }

    @Test void nativeSubmissionIsRejectedBeforeChangingAnIdleInteraction() {
        try (Engine target = new Engine(); Engine.Interaction session = target.interaction()) {
            session.evaluate("init.ss", "(define n 0)");
            try (Engine caller = new Engine(text -> {}, Map.of(), List.of(library((args, span) -> {
                session.start("injected.ss", "(set! n 99)");
                return List.of(Value.TRUE);
            })))) {
                Source.Error failure = assertThrows(Source.Error.class,
                    () -> caller.evaluate("caller.ss", "(import (boundary test)) (invoke)"));
                assertEquals("host", failure.code);
                assertInstanceOf(IllegalStateException.class, failure.getCause());
                assertTrue(session.isTerminal());
                assertEquals("0", session.evaluate("after.ss", "n").value.toString());
                assertEquals("42", caller.evaluate("reuse.ss", "42").value.toString());
            }
        }
    }

    @Test void nativeCloseIsRejectedBeforeDisposingAnIdleInteraction() {
        try (Engine target = new Engine(); Engine.Interaction session = target.interaction()) {
            session.evaluate("init.ss", "(define n 42)");
            try (Engine caller = new Engine(text -> {}, Map.of(), List.of(library((args, span) -> {
                session.close();
                return List.of();
            })))) {
                Source.Error failure = assertThrows(Source.Error.class,
                    () -> caller.evaluate("caller.ss", "(import (boundary test)) (invoke)"));
                assertEquals("host", failure.code);
                assertInstanceOf(IllegalStateException.class, failure.getCause());
                assertEquals("42", session.evaluate("after.ss", "n").value.toString());
            }
        }
    }

    @Test void asynchronousNativeSubmissionIsRejectedBeforeChangingTheSession() {
        try (Engine target = new Engine(); Engine.Interaction session = target.interaction()) {
            session.evaluate("init.ss", "(define n 0)");
            NativeLibrary callback = new NativeLibrary("boundary test", List.of(BigInteger.ONE),
                Map.of("invoke", NativeLibrary.Function.asynchronous(0, 0, (context, args) -> {
                    session.start("injected.ss", "(set! n 99)");
                    return HostOutcome.done(List.of());
                })));
            try (Engine caller = new Engine(text -> {}, Map.of(), List.of(callback))) {
                Source.Error failure = assertThrows(Source.Error.class,
                    () -> caller.evaluate("caller.ss", "(import (boundary test)) (invoke)"));
                assertEquals("host", failure.code);
                assertInstanceOf(IllegalStateException.class, failure.getCause());
                assertTrue(session.isTerminal());
                assertEquals("0", session.evaluate("after.ss", "n").value.toString());
            }
        }
    }

    @Test void rejectedNestedEvaluateDoesNotLeaveSubmittedCodeBehind() {
        try (Engine target = new Engine(); Engine.Interaction session = target.interaction()) {
            session.evaluate("init.ss", "(define n 0)");
            AtomicBoolean rejected = new AtomicBoolean();
            try (Engine caller = new Engine(text -> {}, Map.of(), List.of(library((args, span) -> {
                try { session.evaluate("injected.ss", "(set! n 99)"); }
                catch (IllegalStateException error) { rejected.set(true); }
                return List.of(Value.TRUE);
            })))) {
                assertEquals("#t", caller.evaluate("caller.ss", "(import (boundary test)) (invoke)").value.toString());
                assertTrue(rejected.get());
                assertTrue(session.isTerminal());
                assertEquals("0", session.evaluate("after.ss", "n").value.toString());
            }
        }
    }
}
