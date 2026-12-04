package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CompilationResourceTest {
    private static final Source.Span HERE = new Source.Span("compile-resource.ss",0,0,1,1);
    private Engine engine(long work) {
        return new Engine(text -> {},Map.of(),List.of(),new ResourceLimits(8L<<20,1L<<20,1L<<20,work));
    }
    @Test void longImportPrefixesAreReservedBeforeConcatenatingAllExports() {
        String prefix="a".repeat(60000);
        String source="(import (prefix (prefix (rnrs) "+prefix+") "+prefix+")) 42";
        try(Engine engine=engine(1000000000)) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("prefix.ss",source));
            assertEquals("resource",caughtProblem.code); assertTrue(caughtProblem.detail.contains("Allocation"));
            assertEquals("42",Engine.write(engine.evaluate("reuse.ss","42").value));
        }
        assertNull(ResourceBudget.current());
    }
    @Test void prefixCopyingAlsoConsumesWorkAndPreservesOrdinaryBindingIdentity() {
        String source="(import (prefix (rnrs) "+"p".repeat(1000)+")) 42";
        try(Engine engine=engine(100000)) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("work.ss",source));
            assertEquals("resource",caughtProblem.code); assertTrue(caughtProblem.detail.contains("Work"));
            assertEquals("42",Engine.write(engine.evaluate("aliases.ss","(import (prefix (rnrs) p:)) (p:+ 20 22)").value));
        }
    }
    @Test void importPhaseProductsShareTheEvaluationAllocationBudget() {
        StringBuilder source=new StringBuilder("(import (for (rnrs) run expand");
        for(int i=2;i<202;i++)source.append(" (meta ").append(i).append(')');
        source.append(")) 42");
        try(Engine engine=engine(1000000000)) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->engine.evaluate("phases.ss",source.toString()));
            assertEquals("resource",caughtProblem.code); assertTrue(caughtProblem.detail.contains("Allocation"));
            assertEquals("42",Engine.write(engine.evaluate("after-phase.ss","42").value));
        }
    }
    @Test void lexicalScopeCopiesReserveBeforeTouchingTheSuppliedMap() {
        Map<Object,Object> source=new java.util.AbstractMap<>() {
            public int size() { return 100000; }
            public java.util.Set<Entry<Object,Object>> entrySet() { throw new AssertionError("copy reached"); }
        };
        ResourceBudget budget=new ResourceBudget(new ResourceLimits(1000,0,0),HERE);
        try(ResourceBudget.Scope ignored=ResourceBudget.enter(budget,()->HERE)) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->new Datum.Symbol.LexicalScope(source));
            assertEquals("resource",caughtProblem.code);
        }
    }
    @Test void importedScopeCopiesReserveBeforeEnumeratingBindings() {
        Map<Object,Binding> source=new java.util.AbstractMap<>() {
            public int size() { return 100000; }
            public java.util.Set<Entry<Object,Binding>> entrySet() { throw new AssertionError("copy reached"); }
        };
        ResourceBudget budget=new ResourceBudget(new ResourceLimits(1000,0,0),HERE);
        try(ResourceBudget.Scope ignored=ResourceBudget.enter(budget,()->HERE)) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()->ImportScope.copy(source));
            assertEquals("resource",caughtProblem.code);
        }
    }
    @Test void syntaxDecompositionHonorsCancellationDuringTraversal() {
        java.util.concurrent.atomic.AtomicInteger polls=new java.util.concurrent.atomic.AtomicInteger();
        Value value=Value.list(java.util.Collections.nCopies(10000,new Value.Int(1)),false);
        try(RuntimeChecks.Scope ignored=RuntimeChecks.enter(()->polls.incrementAndGet()>10,()->HERE)) {
            Source.Error caughtProblem=assertThrows(Source.Error.class,()-> {
                try(Ports.Session ports=new Ports.Session(text->{},null)) {
                    Map<String,Value.Procedure> procedures=Primitives.create(ports);
                    ((Primitives.Native)procedures.get("syntax->datum")).call(List.of(value),HERE);
                }
            });
            assertEquals("cancelled",caughtProblem.code);
        }
    }
}
