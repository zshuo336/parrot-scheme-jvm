package parrot.lang.scheme.testkit;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostIO;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Deterministic public API contracts shared by the packaged CLI, ART and AutoX. */
public final class PrimitiveCancellationProbe {
    private static final class Bits extends BigInteger {
        final AtomicBoolean cancellation;
        final AtomicInteger reads;
        Bits(AtomicBoolean cancellation, AtomicInteger reads) {
            super("3"); this.cancellation = cancellation; this.reads = reads;
        }
        public BigInteger shiftRight(int count) { return count == 0 ? this : super.shiftRight(count); }
        public BigInteger and(BigInteger other) {
            BigInteger result = super.and(other); return equals(result) ? this : result;
        }
        public boolean testBit(int index) {
            if (reads.incrementAndGet() == 10) cancellation.set(true);
            return super.testBit(index);
        }
    }
    private static final class Printed extends BigInteger {
        final AtomicBoolean cancellation;
        final AtomicInteger prints;
        Printed(AtomicBoolean cancellation, AtomicInteger prints) {
            super("3"); this.cancellation = cancellation; this.prints = prints;
        }
        public String toString() {
            if (prints.incrementAndGet() == 10) cancellation.set(true);
            return "3";
        }
    }
    private static void require(boolean value) {
        if (!value) throw new AssertionError("Primitive cancellation contract failed");
    }
    private static NativeLibrary bits(AtomicBoolean cancellation, AtomicInteger reads) {
        return new NativeLibrary("probe bits", List.of(BigInteger.ONE), Map.of("load-bits",
            new NativeLibrary.Function(0, 0, (a, s) -> List.of(new Value.Int(new Bits(cancellation, reads))))));
    }
    private static void cancelled(Engine engine, String program, AtomicBoolean cancellation) {
        try {
            engine.evaluate("primitive-probe.ss", program, 100000, cancellation);
            throw new AssertionError("Cancelled primitive completed");
        } catch (Source.Error failure) {
            require(failure.code.equals("cancelled"));
            require(failure.span.name.equals("primitive-probe.ss"));
        }
        require(engine.evaluate("reuse.ss", "(+ 40 2)").value.toString().equals("42"));
    }
    public static String[] verify() {
        String operation = "(bitwise-reverse-bit-field (load-bits) 0 65536)";
        for (String program : List.of(
                "(import (rnrs) (probe bits)) (guard (c (else (display \"caught\"))) " + operation + ") (display \"unexpected\")",
                "(import (for (rnrs) run expand) (for (probe bits) run expand)) "
                    + "(define-syntax m (lambda (s) " + operation + " #'42)) (m)",
                "(import (rnrs) (rnrs eval) (probe bits)) (eval '" + operation + " (environment '(rnrs) '(probe bits)))")) {
            AtomicBoolean cancellation = new AtomicBoolean(); AtomicInteger reads = new AtomicInteger();
            StringBuilder output = new StringBuilder();
            try (Engine engine = new Engine(output::append, Map.of(), List.of(bits(cancellation, reads)))) {
                cancelled(engine, program, cancellation);
                require(reads.get() == 10 && output.length() == 0);
            }
        }
        AtomicBoolean cancellation = new AtomicBoolean(); AtomicInteger prints = new AtomicInteger();
        Value data = Value.list(Collections.nCopies(1000, new Value.Int(new Printed(cancellation, prints))), true);
        NativeLibrary values = new NativeLibrary("probe values", List.of(BigInteger.ONE), Map.of("load-values",
            new NativeLibrary.Function(0, 0, (a, s) -> List.of(data))));
        StringBuilder output = new StringBuilder();
        try (Engine engine = new Engine(output::append, Map.of(), List.of(values))) {
            cancelled(engine, "(import (rnrs) (probe values)) (write (load-values))", cancellation);
            require(prints.get() == 10 && output.length() == 0);
        }
        AtomicBoolean cleanupCancellation = new AtomicBoolean(); AtomicInteger reads = new AtomicInteger(), flushes = new AtomicInteger();
        Value cleanupData = Value.list(Collections.nCopies(1000, Value.TRUE), true);
        ByteArrayOutputStream sink = new ByteArrayOutputStream() {
            public void flush() { require(Value.properList(cleanupData).size() == 1000); flushes.incrementAndGet(); }
        };
        try (Engine engine = new Engine(new HostIO(new ByteArrayInputStream(new byte[0]), sink, sink),
                Map.of(), List.of(bits(cleanupCancellation, reads)))) {
            cancelled(engine, "(import (rnrs) (probe bits)) " + operation, cleanupCancellation);
            require(reads.get() == 10 && flushes.get() >= 1);
        }
        try (Engine engine = new Engine()) {
            require(engine.evaluate("normal.ss", "(import (rnrs)) (list (bitwise-reverse-bit-field 3 0 4) "
                + "(equal? #vu8(1 2) (u8-list->bytevector '(1 2))))").value.toString().equals("(12 #t)"));
        }
        return new String[] {"runtime-unrecoverable-cancellation", "macro-expansion-cancellation", "runtime-eval-cancellation",
            "printer-interruption-without-output", "cleanup-outside-cancelled-scope", "normal-semantics-and-engine-reuse"};
    }
    public static void main(String[] args) {
        System.out.println("primitive-cancellation-probe: " + verify().length + " passed");
    }
}
