package parrot.lang.scheme;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VerifierTest {
    private final Source.Span span = new Source.Span("invalid", 0, 0, 1, 1);
    private Compiler.Instruction instruction(Compiler.Op op, Object arg) { return new Compiler.Instruction(op, arg, span); }
    private void rejects(Compiler.Instruction... instructions) {
        Compiler.Code code = new Compiler.Code(List.of()); code.instructions.addAll(List.of(instructions));
        assertEquals("verify", assertThrows(Source.Error.class, () -> Verifier.verify(code)).code);
    }
    @Test void rejectsInvalidOperandsAndStackPaths() {
        rejects(instruction(Compiler.Op.POP, null), instruction(Compiler.Op.RETURN, null));
        rejects(instruction(Compiler.Op.CONST, 1), instruction(Compiler.Op.RETURN, null));
        rejects(instruction(Compiler.Op.JUMP, 999));
        rejects(instruction(Compiler.Op.LOCAL, new Compiler.Address(1, 0)), instruction(Compiler.Op.RETURN, null));
        rejects(instruction(Compiler.Op.CONST, Value.TRUE));
        rejects(instruction(Compiler.Op.CONST, Value.TRUE), instruction(Compiler.Op.CONST, Value.TRUE), instruction(Compiler.Op.RETURN, null));
        rejects(instruction(Compiler.Op.CONST, Value.TRUE), instruction(Compiler.Op.BRANCH_FALSE, 3),
            instruction(Compiler.Op.CONST, Value.TRUE), instruction(Compiler.Op.JUMP, 3));
    }
    private Compiler.Code closure(Compiler.Code parent) {
        Compiler.Code child = new Compiler.Code(List.of(), parent);
        child.instructions.add(instruction(Compiler.Op.CONST, Value.TRUE));
        child.instructions.add(instruction(Compiler.Op.RETURN, null)); return child;
    }
    @Test void rejectsScalarAndDynamicBundlesAsCaseLambdaClauses() {
        rejects(instruction(Compiler.Op.CONST, Value.TRUE), instruction(Compiler.Op.CASE_LAMBDA, 1), instruction(Compiler.Op.RETURN, null));
        rejects(instruction(Compiler.Op.LOAD, "f"), instruction(Compiler.Op.CALL, 0),
            instruction(Compiler.Op.CASE_LAMBDA, 1), instruction(Compiler.Op.RETURN, null));
        rejects(instruction(Compiler.Op.CASE_LAMBDA, 0), instruction(Compiler.Op.CASE_LAMBDA, 1), instruction(Compiler.Op.RETURN, null));
    }
    @Test void propagatesClosureTypesThroughDupSwapAndBranches() {
        Compiler.Code code = new Compiler.Code(List.of()); Compiler.Code a = closure(code), b = closure(code);
        code.instructions.addAll(List.of(instruction(Compiler.Op.CONST, Value.TRUE), instruction(Compiler.Op.BRANCH_FALSE, 4),
            instruction(Compiler.Op.CLOSURE, a), instruction(Compiler.Op.JUMP, 5), instruction(Compiler.Op.CLOSURE, b),
            instruction(Compiler.Op.DUP, null), instruction(Compiler.Op.SWAP, null),
            instruction(Compiler.Op.CASE_LAMBDA, 2), instruction(Compiler.Op.RETURN, null)));
        assertDoesNotThrow(() -> Verifier.verify(code));
        code.instructions.set(4, instruction(Compiler.Op.CONST, Value.TRUE));
        assertEquals("verify", assertThrows(Source.Error.class, () -> Verifier.verify(code)).code);
    }
    @Test void revisitsAlreadyCheckedJoinWhenABackedgeWidensAType() {
        Compiler.Code code = new Compiler.Code(List.of()); Compiler.Code a = closure(code);
        code.instructions.addAll(List.of(instruction(Compiler.Op.CLOSURE, a), instruction(Compiler.Op.JUMP, 2),
            instruction(Compiler.Op.DUP, null), instruction(Compiler.Op.CASE_LAMBDA, 1), instruction(Compiler.Op.POP, null),
            instruction(Compiler.Op.POP, null), instruction(Compiler.Op.CONST, Value.TRUE), instruction(Compiler.Op.JUMP, 2)));
        assertEquals("verify", assertThrows(Source.Error.class, () -> Verifier.verify(code)).code);
    }
    @Test void sharedLongStacksAvoidQuadraticCopiesAndStillRespectAllocationLimits() {
        Compiler.Code code = new Compiler.Code(List.of());
        for (int i = 0; i < 20000; i++) code.instructions.add(instruction(Compiler.Op.CONST, Value.TRUE));
        for (int i = 1; i < 20000; i++) code.instructions.add(instruction(Compiler.Op.POP, null));
        code.instructions.add(instruction(Compiler.Op.RETURN, null));
        ResourceBudget budget = new ResourceBudget(new ResourceLimits(4L << 20, 0, 0), span);
        try (ResourceBudget.Scope ignored = ResourceBudget.enter(budget, () -> span)) {
            assertDoesNotThrow(() -> Verifier.verify(code));
            assertTrue(budget.usage().allocationBytes < 4L << 20);
        }
        ResourceBudget small = new ResourceBudget(new ResourceLimits(1024, 0, 0), span);
        try (ResourceBudget.Scope ignored = ResourceBudget.enter(small, () -> span)) {
            assertEquals("resource", assertThrows(Source.Error.class, () -> Verifier.verify(code)).code);
        }
    }
    @Test void rejectsNullMetadataAsStructuredVerifierErrors() {
        rejects(new Compiler.Instruction(null, null, span));
        rejects(new Compiler.Instruction(Compiler.Op.CONST, Value.TRUE, null));
        Compiler.Code code = new Compiler.Code(List.of()); code.instructions.add(null);
        assertEquals("verify", assertThrows(Source.Error.class, () -> Verifier.verify(code)).code);
    }
    @Test void dynamicSchemeTypeAndValueCountFailuresStayRuntimeAssertions() {
        try (Engine engine = new Engine()) {
            assertEquals("caught", engine.evaluate("dynamic.ss", "(import (rnrs)) "
                + "(guard (c ((assertion-violation? c) 'caught)) (42))").value.toString());
            assertEquals("caught", engine.evaluate("values.ss", "(import (rnrs)) "
                + "(guard (c ((assertion-violation? c) 'caught)) (+ (values 1 2) 3))").value.toString());
            assertEquals("3", engine.evaluate("case.ss", "((case-lambda (() 0) ((x) x)) 3)").value.toString());
        }
    }
    @Test void machineReadableContractCoversTheWholeEnumExactlyOnce() {
        assertEquals(java.util.Arrays.stream(Compiler.Op.values()).map(Enum::name).collect(java.util.stream.Collectors.toList()),
            InstructionSet.entries().stream().map(e -> e.opcode).collect(java.util.stream.Collectors.toList()));
        assertThrows(UnsupportedOperationException.class, () -> InstructionSet.entries().clear());
        assertTrue(InstructionSet.entries().stream().allMatch(e -> !e.runtimeChecks.isEmpty() && !e.capability.isEmpty()));
    }
}
