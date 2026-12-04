package parrot.lang.scheme.testkit;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Exercises numeric conversion quotas through public Scheme calls on JVM and ART. */
public final class NumberResourceProbe {
    public static String[] verify() {
        Value.Str digits = new Value.Str("7".repeat(10000), false);
        Value.Int number = new Value.Int(BigInteger.ONE.shiftLeft(10000));
        NativeLibrary library = new NativeLibrary("number input", List.of(BigInteger.ONE), Map.of(
            "digits", new NativeLibrary.Function(0, 0, (args, span) -> List.of(digits)),
            "number", new NativeLibrary.Function(0, 0, (args, span) -> List.of(number))));
        for (String expression : List.of("(string->number (digits))",
                "(string->number \"#e1e18000\")", "(number->string (number))")) {
            ResourceLimits limits = new ResourceLimits(32L << 20, 1L << 20, 1L << 20, 100000);
            try (Engine engine = new Engine(text -> {}, Map.of(), List.of(library), limits)) {
                try {
                    engine.evaluate("number-quota.ss", "(import (rnrs) (number input)) "
                        + "(guard (c (else 'caught)) " + expression + ")");
                    throw new AssertionError("Numeric work quota was bypassed: " + expression);
                } catch (Source.Error caughtProblem) {
                    if (!caughtProblem.code.equals("resource") || !caughtProblem.detail.contains("Work")) throw caughtProblem;
                }
                if (!engine.evaluate("next.ss", "42").value.toString().equals("42"))
                    throw new AssertionError("Engine was not reusable");
            }
        }
        try (Engine engine = new Engine()) {
            String result = engine.evaluate("number-values.ss", "(import (rnrs)) "
                + "(list (string->number \"#e1.25\") (number->string 65535 16) "
                + "(= (string->number (number->string 5e-324)) 5e-324))").value.toString();
            if (!result.equals("(5/4 \"ffff\" #t)")) throw new AssertionError(result);
        }
        return new String[]{"integer-text-preflight", "decimal-exponent-preflight", "integer-format-preflight", "numeric-semantics-and-reuse"};
    }
    public static void main(String[] args) { System.out.println("number-resource-probe: " + verify().length + " passed"); }
}
