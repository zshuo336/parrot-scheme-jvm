package parrot.lang.scheme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EngineSecurityPolicyTest {

    @Test
    void l0DataOnlyAllowsDatumParsingAndBlocksEvaluation() {
        Value parsed = Reader.readDatum("cfg.sexp", "((amount . 120) (rate . 1/10) (sig . #vu8(1 2 3)))",
                EngineSecurityPolicy.dataOnly().resourceLimits());
        assertTrue(DatumVerifier.isPureData(parsed, 64));

        Source.Error err1 = assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("x.ss", "(import (rnrs base)) (+ 1 2)", EngineSecurityPolicy.dataOnly()));
        assertEquals("security:eval-denied", err1.code);

        Source.Error err2 = assertThrows(Source.Error.class, () ->
                Engine.compile("x.ss", "(+ 1 2)", Map.of(), List.of(), EngineSecurityPolicy.dataOnly()));
        assertEquals("security:eval-denied", err2.code);
    }

    @Test
    void l1RestrictedPureAllowsSafeComputationAndBlocksDangerousLibrariesAndFeatures() {
        EngineSecurityPolicy l1 = EngineSecurityPolicy.restrictedPure();

        // Legitimate pure computation with exact rationals, lists, bytevectors, and local recursion
        String safeProgram = ""
                + "(import (rnrs base) (rnrs lists))\n"
                + "(define (sum-list xs) (fold-left + 0 xs))\n"
                + "(let ((total (sum-list '(100 200 50))))\n"
                + "  `((total . ,total) (payable . ,(* total 9/10)) (bin . #vu8(1 2 3))))\n";
        Engine.Result ok = Engine.evaluateRestricted("safe.ss", safeProgram, l1);
        assertEquals("((total . 350) (payable . 315) (bin . #vu8(1 2 3)))", Engine.write(ok.value));

        // Dangerous libraries all blocked at compile time
        for (String badImport : List.of(
                "(import (rnrs)) 1",
                "(import (rnrs files)) 1",
                "(import (rnrs io simple)) 1",
                "(import (rnrs io ports)) 1",
                "(import (rnrs programs)) 1",
                "(import (rnrs eval)) 1")) {
            Source.Error err = assertThrows(Source.Error.class, () ->
                    Engine.evaluateRestricted("bad-lib.ss", badImport, l1), "Should block: " + badImport);
            assertEquals("security:library-denied", err.code);
        }

        // User library declaration blocked
        Source.Error userLibErr = assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("ulib.ss",
                        "(library (evil) (export x) (import (rnrs base)) (define x 1)) (import (evil)) x", l1));
        assertEquals("security:library-denied", userLibErr.code);

        // Forbidden bindings (set!, call/cc, dynamic-wind) blocked even via (rnrs base)
        assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("mut.ss", "(import (rnrs base)) (define x 1) (set! x 2) x", l1));
        assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("cc.ss", "(import (rnrs base)) (call/cc (lambda (k) (k 42)))", l1));
        assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("rename.ss",
                        "(import (rename (rnrs base) (set! s!))) (define x 1) (s! x 2) x", l1));

        // Returning a closure/procedure is blocked by DatumVerifier
        Source.Error closureErr = assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("escape.ss", "(import (rnrs base)) (lambda (x) (+ x 1))", l1));
        assertEquals("security:non-data-result", closureErr.code);
    }

    @Test
    void l1ExprBytecodeVerifierBlocksClosuresEvenWhenGeneratedViaMacros() {
        EngineSecurityPolicy exprPolicy = EngineSecurityPolicy.restrictedExpr();

        // Simple pure expression works
        Engine.Result r = Engine.evaluateRestricted("rule.ss",
                "(import (rnrs base)) (if (> (* 15 2) 20) 'approve 'reject)", exprPolicy);
        assertEquals("approve", Engine.write(r.value));

        // Macro attempting to smuggle a lambda (CLOSURE opcode) is caught by BytecodeVerifier!
        String macroSmuggle = ""
                + "(import (rnrs base))\n"
                + "(define-syntax sneaky\n"
                + "  (syntax-rules () ((_ body) ((lambda () body)))))\n"
                + "(sneaky 42)\n";
        Source.Error opcodeErr = assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("smuggle.ss", macroSmuggle, exprPolicy));
        assertEquals("security:opcode-denied", opcodeErr.code);
    }

    @Test
    void l1ResourceGuardsStopInfiniteLoopsMemoryBombsDeepAstAndOversizedSource() {
        EngineSecurityPolicy l1 = EngineSecurityPolicy.restrictedPure();

        // Infinite loop hits instruction budget
        assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("loop.ss",
                        "(import (rnrs base)) (let loop () (loop))", l1));

        // Memory bomb hits allocationBytes
        assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("oom.ss",
                        "(import (rnrs base)) (let loop ((v (make-bytevector 1048576 0))) (loop (make-bytevector 1048576 0)))", l1));

        // Deep AST (> 64) rejected by Reader
        String deep = "(import (rnrs base)) " + "(".repeat(70) + "+ 1 1" + ")".repeat(70);
        assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("deep.ss", deep, l1));

        // Oversized source (> 64 KiB) rejected before parsing
        String huge = "(import (rnrs base)) \"" + "a".repeat(70_000) + "\"";
        Source.Error sizeErr = assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("huge.ss", huge, l1));
        assertEquals("restriction", sizeErr.code);
    }

    @Test
    void l2CapabilitySandboxAndCustomBindingWhitelistWorkAsConfigured() {
        NativeLibrary capLib = new NativeLibrary("demo cap", List.of(BigInteger.ONE), Map.of(
                "cap-ping", new NativeLibrary.Function(0, 0, (args, span) -> List.of(new Value.Str("pong", false)))));
        EngineSecurityPolicy l2 = EngineSecurityPolicy.capabilitySandbox(Set.of(List.of("demo", "cap")));

        Engine.Result r = Engine.evaluateRestricted("cap.ss",
                "(import (rnrs base) (demo cap)) (string-append \"ok:\" (cap-ping))", l2, List.of(capLib));
        assertEquals("\"ok:pong\"", Engine.write(r.value));

        // L2 still blocks dangerous libraries
        assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("l2-files.ss", "(import (rnrs files)) 1", l2, List.of(capLib)));

        // Custom fine-grained binding whitelist: allow ONLY + and * from (rnrs base)
        EngineSecurityPolicy mathOnly = EngineSecurityPolicy.restrictedExpr().toBuilder()
                .allowedBindings(List.of("rnrs", "base"), Set.of("+", "*"))
                .build();
        Engine.Result m = Engine.evaluateRestricted("math.ss", "(import (rnrs base)) (+ (* 3 4) 5)", mathOnly);
        assertEquals("17", Engine.write(m.value));
        assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("div.ss", "(import (rnrs base)) (- 10 3)", mathOnly));

        // Verify DatumVerifier cycle and depth detection
        Value.Pair cyclic = new Value.Pair(new Value.Int(1), Value.NIL, true);
        cyclic.setCdr(cyclic);
        assertFalse(DatumVerifier.isPureData(cyclic, 64));
        assertEquals(EngineSecurityPolicy.Mode.CAPABILITY_SANDBOX, l2.mode());
        assertEquals(Duration.ofSeconds(10), l2.maxWallTime());
        assertTrue(EnumSet.allOf(EngineSecurityPolicy.Opcode.class).contains(EngineSecurityPolicy.Opcode.CONST));
    }

    @Test
    void l0GoldenVectorsCompilePolicyAndHostIoDiscard() throws Exception {
        // Shared Parrot S-Expr 1.0 golden vector payload
        String golden = ""
                + ";; Parrot S-Expr 1.0 Golden Vector\n"
                + "#| Nested #| block comment |# support check |#\n"
                + "((spec . \"parrot-sexpr-1.0\")\n"
                + " (scalars . ((bool-t . #t) (bool-f . #f) (int-pos . 42) (int-neg . -1024)\n"
                + "             (float-val . 3.14159) (str-esc . \"line1\\nline2\\t\\\"quoted\\\"\\\\slash\")\n"
                + "             (sym-val . risk-check) (null-val . null)))\n"
                + " (collections . ((list-val . (1 2 3)) (empty-list . ())\n"
                + "                 (vec-val . #(10 20 30)) (bytes-val . #vu8(0 127 255)))))\n";
        Value parsed = Reader.readDatum("golden.sexp", golden, EngineSecurityPolicy.dataOnly().resourceLimits());
        assertTrue(DatumVerifier.isPureData(parsed, 64));
        String rendered = Printer.render(parsed, false);
        Value reparsed = Reader.readDatum("golden2.sexp", rendered, EngineSecurityPolicy.dataOnly().resourceLimits());
        assertEquals(rendered, Printer.render(reparsed, false));

        // Direct Engine.compile with security policy + interaction execution
        Engine.CompiledProgram compiled = Engine.compile(
                "ok.ss", "(import (rnrs base)) (define answer (+ 10 32))",
                Map.of(), List.of(), EngineSecurityPolicy.restrictedPure());
        try (Engine eng = new Engine(EngineSecurityPolicy.restrictedPure(), List.of());
             Engine.Interaction inter = eng.interaction(compiled, 100_000L)) {
            assertEquals("42", Engine.write(inter.evaluate("q.ss", "answer").value));
        }

        // Wall-clock timeout watchdog fires cancelled
        EngineSecurityPolicy shortWall = EngineSecurityPolicy.restrictedPure().toBuilder()
                .resourceLimits(ResourceLimits.DEFAULT)
                .maxInstructionBudget(1_000_000_000L)
                .maxWallTime(Duration.ofMillis(20))
                .build();
        Source.Error timeoutErr = assertThrows(Source.Error.class, () ->
                Engine.evaluateRestricted("slow.ss", "(import (rnrs base)) (let loop () (loop))", shortWall));
        assertEquals("cancelled", timeoutErr.code);

        // HostIO.discard() cuts off stdin/stdout/stderr cleanly
        HostIO discard = HostIO.discard();
        assertEquals(-1, discard.input.read());
        discard.output.write(65);
        discard.error.write(66);
        discard.finish();
    }
}
