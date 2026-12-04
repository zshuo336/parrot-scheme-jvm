package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NumberResourceTest {
    private final Source.Span span = new Source.Span("number-budget.ss", 0, 0, 1, 1);
    private void quota(long bytes, long work, String kind, Runnable action) {
        ResourceBudget ledger = new ResourceBudget(new ResourceLimits(bytes, 0, 0, work), span);
        try (ResourceBudget.Scope scope = ResourceBudget.enter(ledger, () -> span)) {
            Source.Error caughtProblem = assertThrows(Source.Error.class, action::run);
            assertEquals("resource", caughtProblem.code);
            assertTrue(caughtProblem.detail.contains(kind), caughtProblem.detail);
        }
    }
    @Test void integerTextConversionReservesSuperlinearWorkBeforeJdkParsing() {
        String text = "7".repeat(10000);
        quota(32L << 20, 100000, "Work", () -> NumberSyntax.parse(text, 10, span));
    }
    @Test void exactDecimalExponentReservesWorkspaceBeforePowerOfTen() {
        quota(8192, 1000000000, "Allocation", () -> NumberSyntax.parse("#e1e18000", 10, span));
    }
    @Test void longExactDecimalReservesBeforeBigDecimalParsing() {
        String text = "#e" + "7".repeat(10000) + ".5";
        quota(32L << 20, 100000, "Work", () -> NumberSyntax.parse(text, 10, span));
    }
    @Test void exactDecimalExponentCannotHideBehindAShortToken() {
        quota(32L << 20, 100000, "Work", () -> NumberSyntax.parse("#e1e18000", 10, span));
    }
    @Test void integerFormattingReservesBeforeCallingForeignToString() {
        BigInteger spy = new BigInteger("1".repeat(10000), 2) {
            @Override public String toString(int radix) { fail("Formatting started before quota check"); return ""; }
        };
        Value.Int value = new Value.Int(spy);
        quota(32L << 20, 100, "Work", () -> NumberSyntax.format(value, 10));
    }
    @Test void numberTextParsingObservesCancellationBeforeForeignCode() {
        try (RuntimeChecks.Scope scope = RuntimeChecks.enter(() -> true, () -> span)) {
            assertEquals("cancelled", assertThrows(Source.Error.class,
                () -> NumberSyntax.parse("123456789", 10, span)).code);
        }
    }
    @Test void ordinaryNumberConversionsKeepTheirLanguageValues() {
        ResourceBudget ledger = new ResourceBudget(new ResourceLimits(8L << 20, 0, 0, 1000000), span);
        try (ResourceBudget.Scope scope = ResourceBudget.enter(ledger, () -> span)) {
            for (String text : List.of("42", "#x1234", "#e1.25", "3/7", "1+2i", "5e-324", "-0.0")) {
                Value value = NumberSyntax.parse(text, 10, span);
                assertNotNull(value, text);
                String printed = NumberSyntax.format(value, 10);
                assertEquals(printed, NumberSyntax.format(NumberSyntax.parse(printed, 10, span), 10));
            }
        }
    }
    @Test void verifierReservesFlowAnalysisStorageBeforeAllocatingIt() {
        Compiler.Code code = new Compiler.Code(List.of());
        for (int i = 0; i < 100; i++) {
            code.instructions.add(new Compiler.Instruction(Compiler.Op.CONST, Value.TRUE, span));
            code.instructions.add(new Compiler.Instruction(Compiler.Op.POP, null, span));
        }
        code.instructions.add(new Compiler.Instruction(Compiler.Op.CONST, Value.TRUE, span));
        code.instructions.add(new Compiler.Instruction(Compiler.Op.RETURN, null, span));
        Compiler.checkCancelled(code, span);
        quota(512, 1000000, "Allocation", () -> Verifier.verify(code));
    }
}
