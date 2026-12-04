package parrot.lang.scheme;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CompilationCancellationTest {
    private static final String IMPORT = "(import (for (rnrs) run expand)) ";
    private static final Duration WAIT = Duration.ofSeconds(5);
    @TempDir Path directory;

    @Test void preCancelledInputIsRejectedBeforeParsingOrMacroSideEffects() {
        AtomicBoolean cancelled = new AtomicBoolean(true);
        StringBuilder output = new StringBuilder();
        try (Engine engine = new Engine(output::append)) {
            for (String source : List.of("(", IMPORT + "(define-syntax m (begin (display \"unexpected\") (lambda (s) #'42))) (m)")) {
                Source.Error failure = assertThrows(Source.Error.class, () -> engine.start("cancelled.ss", source, 1000, cancelled, List.of("cancelled.ss")));
                assertEquals("cancelled", failure.code);
                assertEquals("cancelled.ss", failure.span.name);
            }
            assertEquals("", output.toString());
            assertEquals("42", engine.evaluate("valid.ss", "42").value.toString());
        }
    }

    @Test void cancellationDuringTransformerInitializationStopsItsVm() {
        AtomicBoolean cancelled = new AtomicBoolean();
        StringBuilder output = new StringBuilder();
        try (Engine engine = new Engine(text -> { output.append(text); if (output.toString().equals("initializing")) cancelled.set(true); })) {
            Source.Error failure = assertThrows(Source.Error.class, () -> engine.start("initialize.ss", IMPORT
                + "(define-syntax m (begin (display \"initializing\") (let loop () (loop)))) (m)", 1000, cancelled, List.of("initialize.ss")));
            assertEquals("cancelled", failure.code);
            assertEquals("initializing", output.toString());
            assertEquals("42", engine.evaluate("valid.ss", "42").value.toString());
        }
    }

    @Test void cancellationDuringTransformerApplicationStopsItsVm() {
        AtomicBoolean cancelled = new AtomicBoolean();
        try (Engine engine = new Engine(text -> cancelled.set(true))) {
            Source.Error failure = assertThrows(Source.Error.class, () -> engine.start("apply.ss", IMPORT
                + "(define-syntax m (lambda (s) (display \"applying\") (let loop () (loop)))) (m)", 1000, cancelled, List.of("apply.ss")));
            assertEquals("cancelled", failure.code);
            assertEquals("42", engine.evaluate("valid.ss", "42").value.toString());
        }
    }

    @Test void runtimeEnvironmentCompilationCannotContinueAfterCancellationOrCatchIt() {
        AtomicBoolean cancelled = new AtomicBoolean();
        StringBuilder output = new StringBuilder();
        String library = "(library (late) (export m) (import (rnrs)) "
            + "(define-syntax m (begin (display \"compiling\") (display \"unexpected\") (lambda (s) #'42))))";
        try (Engine engine = new Engine(text -> { output.append(text); if (output.toString().equals("compiling")) cancelled.set(true); }, Map.of("late.sls", library))) {
            Source.Error failure = assertThrows(Source.Error.class, () -> engine.evaluate("environment.ss",
                "(import (rnrs) (rnrs eval)) (guard (c (else (display \"caught\"))) (environment '(late))) (display \"runtime\")",
                10000, cancelled));
            assertEquals("cancelled", failure.code);
            assertEquals("compiling", output.toString());
        }
    }

    @Test void cancelledTransformerResourcesAreClosedBeforeFailureIsObserved() throws Exception {
        Path source = directory.resolve("input.txt"); Files.writeString(source, "data");
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicReference<Ports.Port> captured = new AtomicReference<>();
        NativeLibrary library = new NativeLibrary("parrot capture", List.of(BigInteger.ONE), Map.of("remember",
            new NativeLibrary.Function(1, 1, (args, span) -> { captured.set((Ports.Port) args.get(0)); return List.of(Value.TRUE); })));
        try (Engine engine = new Engine(text -> cancelled.set(true), Map.of(), List.of(library))) {
            String program = "(import (rnrs) (parrot capture)) (define-syntax m (let ((p (open-file-input-port \"" + source
                + "\"))) (remember p) (display \"cancel\") (let loop () (loop)))) (m)";
            assertEquals("cancelled", assertThrows(Source.Error.class, () -> engine.start("port.ss", program, 1000, cancelled, List.of("port.ss"))).code);
            assertNotNull(captured.get());
            assertEquals("i/o", assertThrows(Source.Error.class, () -> captured.get().take(new Source.Span("port.ss", 0, 0, 1, 1))).code);
        }
    }

    @Test void nestedExpansionEvalCannotCatchOrLoseTheCallersCancellation() {
        AtomicBoolean cancelled = new AtomicBoolean();
        StringBuilder output = new StringBuilder();
        String library = "(library (inner) (export m) (import (rnrs)) "
            + "(define-syntax m (lambda (s) (display \"cancel\") (let loop () (loop)))))";
        try (Engine engine = new Engine(text -> { output.append(text); cancelled.set(true); }, Map.of("inner.sls", library))) {
            String source = "(import (rnrs) (for (rnrs eval) run expand)) "
                + "(define-syntax outer (lambda (s) (guard (c (else #'0)) "
                + "(eval '(m) (environment '(rnrs) '(inner)))))) (outer)";
            assertEquals("cancelled", assertThrows(Source.Error.class,
                () -> engine.evaluate("nested.ss", source, 10000, cancelled)).code);
            assertEquals("c", output.toString());
            assertEquals("42", engine.evaluate("valid.ss", "42").value.toString());
        }
    }

    @Test void rejectedExpansionPendingIsRetiredWithoutSettingTheCallerCancellationFlag() {
        AtomicBoolean cancellation = new AtomicBoolean();
        AtomicInteger cancelled = new AtomicInteger(), closed = new AtomicInteger();
        NativeLibrary library = new NativeLibrary("parrot pending", List.of(BigInteger.ONE), Map.of("wait",
            NativeLibrary.Function.asynchronous(0, 0, (context, args) -> HostOutcome.pending(
                context.pending(WAIT, cancelled::incrementAndGet, closed::incrementAndGet)))));
        try (Engine engine = new Engine(text -> {}, Map.of(), List.of(library))) {
            Source.Error failure = assertThrows(Source.Error.class, () -> engine.start("pending.ss",
                "(import (rnrs) (parrot pending)) (define-syntax m (lambda (s) (wait))) (m)", 1000, cancellation, List.of("pending.ss")));
            assertEquals("unsupported", failure.code);
            assertFalse(cancellation.get());
            assertEquals(1, cancelled.get()); assertEquals(1, closed.get());
            assertEquals("42", engine.evaluate("valid.ss", "42").value.toString());
        }
    }

    @Test void executorCancelsCompilationWithoutOpeningExecutionAuthorityAndRemainsUsable() throws Exception {
        CountDownLatch compiling = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger enrolled = new AtomicInteger();
        SchemeExecutor executor = new SchemeExecutor(text -> {
            compiling.countDown();
            try { if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Compilation test barrier timed out"); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
        }, Map.of(), List.of());
        try {
            SchemeExecutor.Execution execution = executor.submit("compile.ss", IMPORT
                + "(define-syntax m (lambda (s) (display \"compiling\") (let loop () (loop)))) (m)",
                fiber -> { enrolled.incrementAndGet(); return () -> {}; });
            assertTrue(compiling.await(5, TimeUnit.SECONDS));
            assertTrue(execution.cancel()); release.countDown();
            Source.Error failure = assertInstanceOf(Source.Error.class,
                assertThrows(ExecutionException.class, () -> execution.await(WAIT)).getCause());
            assertEquals("cancelled", failure.code);
            assertEquals(0, enrolled.get());
            assertEquals("42", executor.submit("valid.ss", "42").await(WAIT).value.toString());
        } finally {
            release.countDown(); executor.close(); assertTrue(executor.awaitTermination(WAIT));
        }
        assertNull(executor.terminationFailure());
    }

    @Test void preCancelledReaderRejectsEvenEmptyOrMalformedInput() {
        for (String source : List.of("", "\ud800", "(")) {
            Source.Error failure = assertThrows(Source.Error.class,
                () -> new Reader("reader.ss", source, new AtomicBoolean(true)));
            assertEquals("cancelled", failure.code); assertEquals("reader.ss", failure.span.name);
        }
    }

    @Test void incrementalReaderPollsInsideTokensAndBeforeReturningTheLastDatum() {
        for (String source : List.of("abc", "abcdef")) {
            AtomicBoolean cancelled = new AtomicBoolean(); AtomicInteger taken = new AtomicInteger();
            Reader.Input input = new Reader.Input() {
                public int peek(int ahead) { int offset = taken.get() + ahead; return offset >= source.length() ? -1 : source.charAt(offset); }
                public int take() { int value = peek(0); if (taken.incrementAndGet() == 3) cancelled.set(true); return value; }
            };
            Reader reader = new Reader("stream.ss", input, cancelled);
            Source.Error failure = assertThrows(Source.Error.class, reader::readNext);
            assertEquals("cancelled", failure.code); assertEquals(3, taken.get());
            assertEquals(3, failure.span.startByte); assertEquals("stream.ss", failure.span.name);
        }
    }

    @Test void compiledResolverRetainsCancellationForFurtherCompilationAndVerification() {
        AtomicBoolean cancelled = new AtomicBoolean();
        Libraries.Program program = Libraries.compile("initial.ss", "(import (rnrs)) 42", Map.of(), List.of(), text -> {}, null, cancelled);
        cancelled.set(true);
        try {
            assertEquals("cancelled", assertThrows(Source.Error.class,
                () -> program.resolver.compiler().compile(new Reader("later.ss", "(+ 1 2)").readAll())).code);
            assertEquals("cancelled", assertThrows(Source.Error.class, () -> Verifier.verify(program.code)).code);
        } finally { program.resolver.closeExpansions(); }
    }

    @Test void syntaxMatchingAndRenderingPollTheDefiningEvaluationCancellation() {
        AtomicBoolean cancelled = new AtomicBoolean();
        Libraries.Program program = Libraries.compile("initial.ss", "(import (rnrs)) 42", Map.of(), List.of(), text -> {}, null, cancelled);
        Datum id = new Reader("pattern.ss", "x").readAll().get(0);
        SyntaxPattern pattern = new SyntaxPattern(id, List.of(), program.code);
        SyntaxTemplate template = new SyntaxTemplate(id, program.code);
        SyntaxRules rules = new SyntaxRules(new Reader("rules.ss", "(syntax-rules () ((_ x ...) (list x ...)))").readAll().get(0), program.code);
        Datum input = new Reader("call.ss", "(m 1 2)").readAll().get(0);
        cancelled.set(true);
        try {
            assertEquals("cancelled", assertThrows(Source.Error.class,
                () -> pattern.match(new SyntaxObjects.Wrapped(id, program.code), id.span)).code);
            assertEquals("cancelled", assertThrows(Source.Error.class, () -> template.render(List.of(), id.span)).code);
            assertEquals("cancelled", assertThrows(Source.Error.class, () -> rules.expand(input, program.code)).code);
        } finally { program.resolver.closeExpansions(); }
    }

    @Test void dynamicDatumConversionInheritsTheCurrentCancellation() {
        Source.Span span = new Source.Span("eval.ss", 0, 0, 1, 1);
        DynamicEval conversion = new DynamicEval(span, new AtomicBoolean(true));
        Source.Error failure = assertThrows(Source.Error.class, () -> conversion.datum(Value.NIL));
        assertEquals("cancelled", failure.code); assertSame(span, failure.span);
    }
}
