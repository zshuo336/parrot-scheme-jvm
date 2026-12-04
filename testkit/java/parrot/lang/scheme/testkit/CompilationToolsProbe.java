package parrot.lang.scheme.testkit;

import parrot.lang.scheme.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CompilationToolsProbe {
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    public static String[] verify() {
        List<String> checks = new ArrayList<>(); AtomicBoolean cancelled = new AtomicBoolean();
        CompilationInspector.Result observed = CompilationInspector.inspect("macro.ss", "(define-syntax m (syntax-rules () ((_ x) (+ x 1)))) (display \"body\") (m 41)",
            Map.of(), ResourceLimits.DEFAULT, 100000, cancelled);
        require(observed.steps.size() == 1 && observed.steps.get(0).output.equals("(+ 41 1)"), "real expansion"); checks.add("real-expansion");
        require(observed.transformerOutput.isEmpty() && !observed.truncated, "body ran"); checks.add("no-body-execution");
        require(observed.sourceSha256.equals(observed.steps.get(0).invocation.source.orElseThrow().sha256), "source identity"); checks.add("source-revision");
        require(observed.steps.get(0).identifiers.stream().anyMatch(i -> i.name.equals("+") && i.bindingIdentity > 0), "identity missing"); checks.add("hygiene-identity");
        cancelled.set(true);
        try { CompilationInspector.inspect("cancelled.ss", "42", Map.of(), ResourceLimits.DEFAULT, 100000, cancelled); throw new AssertionError("cancel ignored"); }
        catch (Source.Error failure) { require(failure.code.equals("cancelled"), "wrong cancellation"); }
        checks.add("inspection-cancellation"); cancelled.set(false);
        try (Engine engine = new Engine(); Engine.Interaction session = engine.interaction(cancelled)) {
            session.evaluate("define.ss", "(define n 42)"); cancelled.set(true);
            try { session.start("cancel.ss", "n"); throw new AssertionError("cancel cleared"); }
            catch (Source.Error failure) { require(failure.code.equals("cancelled"), "wrong cancellation"); }
            cancelled.set(false); require(Engine.write(session.evaluate("recover.ss", "n").value).equals("42"), "recovery failed");
        }
        checks.add("external-token-and-recovery"); return checks.toArray(new String[0]);
    }
    public static void main(String[] args) { System.out.println("compilation-tools-probe: " + verify().length + " passed"); }
}
