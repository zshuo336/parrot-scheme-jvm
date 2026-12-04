package parrot.lang.scheme;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InteractionCancellationTest {
    @Test void externallyCancelledTokenIsNotResetByPreviewOrSubmission() {
        AtomicBoolean cancelled = new AtomicBoolean();
        try (Engine engine = new Engine(); Engine.Interaction session = engine.interaction(cancelled)) {
            session.evaluate("a", "(define n 42)"); cancelled.set(true);
            assertEquals("cancelled", assertThrows(Source.Error.class, () -> session.inspectInput("b", "n")).code);
            assertTrue(cancelled.get());
            assertEquals("cancelled", assertThrows(Source.Error.class, () -> session.start("b", "n")).code);
            assertTrue(cancelled.get()); cancelled.set(false);
            assertEquals("42", Engine.write(session.evaluate("c", "n").value));
        }
    }
    @Test void externalCancellationStopsCompileTimeTransformerAndKeepsSessionReusable() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean(); AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch entered = new CountDownLatch(1);
        Thread owner = new Thread(() -> {
            try (Engine engine = new Engine(text -> entered.countDown()); Engine.Interaction session = engine.interaction(cancelled)) {
                Source.Error stopped = assertThrows(Source.Error.class, () -> session.start("macro",
                    "(import (rnrs)) (define-syntax m (lambda (x) (display \"entered\") (let loop () (loop)))) (m)"));
                assertEquals("cancelled", stopped.code); assertTrue(cancelled.get()); cancelled.set(false);
                assertEquals("42", Engine.write(session.evaluate("next", "42").value));
            } catch (Throwable error) { failure.set(error); }
        });
        owner.start();
        try { assertTrue(entered.await(5, TimeUnit.SECONDS)); }
        finally { cancelled.set(true); owner.join(5000); }
        assertFalse(owner.isAlive()); if (failure.get() != null) throw new AssertionError(failure.get());
    }
    @Test void defaultSessionsStillClearTheirOwnCancellationBetweenInputs() {
        try (Engine engine = new Engine(); Engine.Interaction session = engine.interaction()) {
            session.cancel(); assertEquals(Engine.InputStatus.COMPLETE, session.inspectInput("x", "42"));
            assertEquals("42", Engine.write(session.evaluate("x", "42").value));
        }
    }
}
