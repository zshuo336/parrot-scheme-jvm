package parrot.lang.scheme.testkit;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import parrot.lang.scheme.*;

public final class VmContractProbe {
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    public static String[] verify() {
        List<String> checks = new ArrayList<>();
        require(InstructionSet.VERSION == 1 && InstructionSet.entries().size() == 17, "instruction identity");
        require(InstructionSet.entries().stream().map(e -> e.opcode).distinct().count() == 17, "duplicate opcode");
        checks.add("instruction-contract");
        try { InstructionSet.entries().clear(); throw new AssertionError("mutable contract"); }
        catch (UnsupportedOperationException expected) { checks.add("immutable-contract"); }
        CompilationInspector.Result listing = CompilationInspector.disassemble("code.ss", "(import (rnrs) (x)) "
            + "(define (f x) (lambda (y) (+ x y))) (display \"must-not-run\") (f 1)",
            Map.of("x.sls", "(library (x) (export p) (import (rnrs)) (define (p) 1) (display \"init\"))"),
            ResourceLimits.DEFAULT, 100000, new AtomicBoolean());
        require(!listing.truncated && listing.transformerOutput.isEmpty(), "program body ran");
        require(listing.bytecode.stream().anyMatch(s -> s.contains("x.sls")), "initializer missing");
        checks.add("no-body-execution");
        require(listing.bytecode.stream().anyMatch(s -> s.contains("depth=1")), "nested closure missing");
        require(listing.bytecode.stream().anyMatch(s -> s.contains("CLOSURE code #")), "closure identity missing");
        require(listing.bytecode.stream().anyMatch(s -> s.contains(listing.sourceSha256)), "revision missing");
        checks.add("closure-and-source-identity");
        try { CompilationInspector.disassemble("x", "42", Map.of(), ResourceLimits.DEFAULT, 10000, new AtomicBoolean(true));
            throw new AssertionError("cancellation ignored"); }
        catch (Source.Error error) { require(error.code.equals("cancelled"), "wrong cancellation"); }
        checks.add("inspection-cancellation");
        try { CompilationInspector.disassemble("x", "42", Map.of(), new ResourceLimits(1024, 1024, 0), 10000, new AtomicBoolean());
            throw new AssertionError("budget ignored"); }
        catch (Source.Error error) { require(error.code.equals("resource"), "wrong budget failure"); }
        checks.add("inspection-budget");
        try (Engine engine = new Engine()) {
            require(Engine.write(engine.evaluate("case.ss", "((case-lambda (() 0) ((x) x)) 42)").value).equals("42"), "case lambda");
            checks.add("case-lambda");
            require(Engine.write(engine.evaluate("dynamic.ss", "(import (rnrs)) "
                + "(guard (c ((assertion-violation? c) 'caught)) (42))").value).equals("caught"), "runtime assertion");
            checks.add("dynamic-checks-preserved");
        }
        return checks.toArray(new String[0]);
    }
    public static void main(String[] args) { System.out.println("vm-contract-probe: " + verify().length + " passed"); }
}
