package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeLibraryTest {
    private NativeLibrary library(Map<String,NativeLibrary.Function> exports) {
        return new NativeLibrary("parrot test",List.of(BigInteger.ONE),exports);
    }
    private Engine engine(NativeLibrary library) { return new Engine(text->{},Map.of(),List.of(library)); }
    private NativeLibrary.Function constant(long value) {
        return new NativeLibrary.Function(0,0,(args,span)->List.of(new Value.Int(value)));
    }

    @Test void importsVersionsAliasesAndReexportsPreserveProcedureIdentity() {
        NativeLibrary library=library(Map.of("answer",constant(42)));
        Engine engine=new Engine(text->{},Map.of("relay","(library (relay) (export answer) (import (parrot test (1))))"),List.of(library));
        assertEquals("(42 #t)",engine.evaluate("host.ss","(import (rnrs) (relay) (prefix (parrot test ((>= 1))) h:)) (list (answer) (eq? answer h:answer))").value.toString());
        assertEquals("library",assertThrows(Source.Error.class,()->engine.evaluate("host.ss","(import (parrot test (2))) (answer)")).code);
        assertEquals("compile",assertThrows(Source.Error.class,()->engine.evaluate("host.ss","(import (rnrs) (parrot test)) (set! answer 3)")).code);
    }

    @Test void hostsAreExplicitAndNeverLeakIntoDefaultStandardOrOtherEngineEnvironments() {
        Engine engine=engine(library(Map.of("answer",constant(42))));
        assertThrows(Source.Error.class,()->engine.evaluate("hidden.ss","(import (rnrs)) (answer)"));
        assertThrows(Source.Error.class,()->engine.evaluate("hidden.ss","(answer)"));
        assertThrows(Source.Error.class,()->new Engine().evaluate("hidden.ss","(import (parrot test)) (answer)"));
        assertThrows(Source.Error.class,()->engine.evaluate("hidden.ss","(import (rnrs)) (%native:parrot:test:answer)"));
    }

    @Test void dynamicEvalResolvesTheSameNativeBindingAndCanInitializeADependentLibrary() {
        Engine engine=new Engine(text->{},Map.of("relay","(library (relay) (export value) (import (rnrs base) (parrot test)) (define value (answer)))"),
            List.of(library(Map.of("answer",constant(42)))));
        assertEquals("42",engine.evaluate("host.ss","(import (rnrs) (rnrs eval)) (eval 'value (environment '(relay)))").value.toString());
    }

    @Test void argumentSnapshotsMultipleValuesAndZeroValuesUseTheVmCallingConvention() {
        Engine engine=engine(library(Map.of(
            "pair",new NativeLibrary.Function(2,2,(args,span)-> {
                assertThrows(UnsupportedOperationException.class,()->args.clear());
                return new ArrayList<>(args);
            }),"none",new NativeLibrary.Function(0,0,(args,span)->List.of()))));
        assertEquals("(2 3)",engine.evaluate("host.ss","(import (rnrs) (parrot test)) (call-with-values (lambda () (pair 2 3)) list)").value.toString());
        assertEquals("()",engine.evaluate("host.ss","(import (rnrs) (parrot test)) (call-with-values none list)").value.toString());
    }

    @Test void wrongArityNeverCallsTheHostAndFailuresCarryTheOriginalSourceIdentity() {
        AtomicInteger calls=new AtomicInteger();
        Engine engine=engine(library(Map.of("next",new NativeLibrary.Function(0,0,(args,span)-> {
            calls.incrementAndGet(); return List.of(Value.TRUE);
        }))));
        Source.Error error=assertThrows(Source.Error.class,()->engine.evaluate("arity.ss","(import (parrot test)) (next 1)"));
        assertEquals("arity",error.code); assertEquals(0,calls.get());
        assertEquals("arity.ss",error.span.source.orElseThrow().name);
    }

    @Test void callbackErrorsBecomeSchemeConditionsWithoutExposingExceptionMessages() {
        Engine engine=engine(library(Map.of("fail",new NativeLibrary.Function(0,0,(args,span)-> {
            throw new java.io.IOException("private credential value");
        }))));
        Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("host.ss","(import (parrot test)) (fail)"));
        assertEquals("host",failure.code); assertInstanceOf(java.io.IOException.class,failure.getCause());
        assertFalse(failure.getMessage().contains("credential"));
        String message=((Value.Str)engine.evaluate("host.ss","(import (rnrs) (parrot test)) (guard (e ((assertion-violation? e) (condition-message e))) (fail))").value).text();
        assertTrue(message.contains("parrot test/fail")); assertFalse(message.contains("credential"));
    }

    @Test void nullOversizedAndNullContainingResultsAreRejected() {
        List<List<Value>> results=new ArrayList<>(); results.add(null);
        results.add(java.util.Collections.nCopies(4097,Value.TRUE));
        results.add(java.util.Arrays.asList(Value.TRUE,null));
        for(List<Value> result:results) {
            Engine engine=engine(library(Map.of("bad",new NativeLibrary.Function(0,0,(args,span)->result))));
            assertEquals("host",assertThrows(Source.Error.class,()->engine.evaluate("host.ss","(import (parrot test)) (bad)")).code);
        }
    }

    @Test void cancellationAtEitherBoundaryStopsTheEvaluationAndCannotBeCaughtByGuard() {
        AtomicBoolean cancelled=new AtomicBoolean(); AtomicInteger calls=new AtomicInteger();
        Engine engine=engine(library(Map.of("cancel",new NativeLibrary.Function(0,0,(args,span)-> {
            calls.incrementAndGet(); cancelled.set(true); return List.of(Value.TRUE);
        }))));
        String source="(import (rnrs) (parrot test)) (guard (e (else 'caught)) (cancel))";
        assertEquals("cancelled",assertThrows(Source.Error.class,()->engine.evaluate("cancel.ss",source,10000,cancelled)).code);
        assertEquals(1,calls.get());
        assertEquals("cancelled",assertThrows(Source.Error.class,()->engine.evaluate("cancel.ss",source,10000,cancelled)).code);
        assertEquals(1,calls.get());
    }

    @Test void interruptedCallbacksPreserveTheThreadSignalAndReturnCancellation() {
        AtomicBoolean cancelled=new AtomicBoolean();
        Engine engine=engine(library(Map.of("stop",new NativeLibrary.Function(0,0,(args,span)-> { throw new InterruptedException(); }))));
        try {
            assertEquals("cancelled",assertThrows(Source.Error.class,()->engine.evaluate("host.ss","(import (parrot test)) (stop)",10000,cancelled)).code);
            assertTrue(cancelled.get()); assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test void recursiveHostEvaluationIsRejectedAndTheThreadGuardIsAlwaysReleased() {
        Engine engine=engine(library(Map.of("nested",new NativeLibrary.Function(0,0,(args,span)->List.of(new Engine().evaluate("nested.ss","42").value)))));
        Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("host.ss","(import (parrot test)) (nested)"));
        assertEquals("host",failure.code); assertInstanceOf(IllegalStateException.class,failure.getCause());
        assertEquals("42",new Engine().evaluate("after.ss","42").value.toString());
    }

    @Test void registrationSnapshotsAndNamespaceChecksPreventShadowingAndInjection() {
        Map<String,NativeLibrary.Function> exports=new HashMap<>(); exports.put("answer",constant(42));
        NativeLibrary library=library(exports); exports.put("answer",constant(99)); exports.put("extra",constant(1));
        List<NativeLibrary> libraries=new ArrayList<>(List.of(library));
        Engine engine=new Engine(text->{},Map.of(),libraries); libraries.clear();
        assertEquals("42",engine.evaluate("host.ss","(import (parrot test)) (answer)").value.toString());
        assertThrows(Source.Error.class,()->engine.evaluate("host.ss","(import (parrot test)) (extra)"));
        assertThrows(IllegalArgumentException.class,()->new Engine(text->{},Map.of(),List.of(library,library)));
        assertEquals("library",assertThrows(Source.Error.class,()->engine.evaluate("host.ss",
            "(library (parrot test) (export) (import (rnrs))) (import (parrot test))")).code);
        assertThrows(IllegalArgumentException.class,()->new NativeLibrary("rnrs base",List.of(BigInteger.ONE),Map.of("x",constant(1))));
        assertThrows(IllegalArgumentException.class,()->library(Map.of("x) (evil",constant(1))));
        assertThrows(IllegalArgumentException.class,()->library(Map.of("%private",constant(1))));
        assertThrows(IllegalArgumentException.class,()->new NativeLibrary.Function(2,1,(a,s)->List.of()));
        assertThrows(IllegalArgumentException.class,()->new NativeLibrary("parrot test",List.of(BigInteger.valueOf(-1)),Map.of("x",constant(1))));
    }
}
