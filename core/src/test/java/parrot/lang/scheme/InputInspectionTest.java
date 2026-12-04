package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InputInspectionTest {
    @Test void classifiesStructuredInputWithoutRunningOrBindingIt() {
        StringBuilder output=new StringBuilder();
        try(Engine engine=new Engine(output::append); Engine.Interaction session=engine.interaction()) {
            for(String source:List.of("", "; comment", "#| outer #| inner |# |#", "#;42"))
                assertEquals(Engine.InputStatus.EMPTY,session.inspectInput("input.ss",source));
            for(String source:List.of("(","\"unterminated", "'", "#;", "#| comment"))
                assertEquals(Engine.InputStatus.INCOMPLETE,session.inspectInput("input.ss",source));
            assertEquals(Engine.InputStatus.COMPLETE,session.inspectInput("input.ss","(display \"effect\") (define x 9)"));
            assertEquals("",output.toString());
            assertThrows(Source.Error.class,()->session.evaluate("query.ss","x"));
            assertEquals("42",session.evaluate("next.ss","42").value.toString());
        }
    }
    @Test void malformedInputKeepsReaderErrorsAndSourceRevision() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->session.inspectInput("input.ss","(]"));
            assertEquals("reader",caughtProblem.code); assertFalse(caughtProblem.incomplete);
            assertEquals("(]",caughtProblem.span.source.orElseThrow().content());
            assertNull(ResourceBudget.current());
        }
    }
    @Test void commentInspectionConsumesWorkAndSourceEvenWithoutAnExpression() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            ResourceLimits.Usage before=session.resources();
            assertEquals(Engine.InputStatus.EMPTY,session.inspectInput("input.ss",";comment"));
            ResourceLimits.Usage after=session.resources();
            assertTrue(after.workUnits>before.workUnits);
            assertTrue(after.sourceBytes>before.sourceBytes);
            assertTrue(after.allocationBytes>before.allocationBytes);
        }
    }
    @Test void previewsCannotResetTheLedgerAndANewSessionCanRecover() {
        ResourceLimits defaults=ResourceLimits.DEFAULT;
        ResourceLimits policy=new ResourceLimits(defaults.allocationBytes,defaults.sourceBytes,defaults.snapshotBytes,20000);
        try(Engine engine=new Engine(text->{},Map.of(),List.of(),policy)) {
            try(Engine.Interaction session=engine.interaction()) {
                Source.Error caughtProblem=assertThrows(Source.Error.class,()-> {
                    for(int i=0;i<100;i++)session.inspectInput("preview.ss","("+" ".repeat(1000));
                });
                assertEquals("resource",caughtProblem.code);
                assertTrue(caughtProblem.detail.contains("Work"));
                assertEquals("preview.ss",caughtProblem.span.name);
                assertNull(ResourceBudget.current());
            }
            try(Engine.Interaction session=engine.interaction()) {
                assertEquals("42",session.evaluate("new.ss","42").value.toString());
            }
        }
    }
    @Test void refusesToInspectWhileAnExpressionIsPausedOrTheSessionIsClosed() {
        try(Engine engine=new Engine()) {
            Engine.Interaction session=engine.interaction();
            session.start("loop.ss","(let loop () (loop))");
            assertThrows(IllegalStateException.class,()->session.inspectInput("input.ss","42"));
            session.close();
            assertThrows(IllegalStateException.class,()->session.inspectInput("input.ss","42"));
        }
    }
    @Test void inspectingAfterCancellationDoesNotReplayOrLoseExistingBindings() {
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            session.evaluate("binding.ss","(define x 42)");
            session.start("loop.ss","(let loop () (loop))");
            session.cancel();
            while(!session.isTerminal())session.pump(100);
            assertEquals("cancelled",assertThrows(Source.Error.class,session::result).code);
            assertEquals(Engine.InputStatus.COMPLETE,session.inspectInput("input.ss","x"));
            assertEquals("42",session.evaluate("input.ss","x").value.toString());
        }
    }
}
