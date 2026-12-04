package parrot.lang.scheme;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PrimitiveCancellationTest {
    private static final Source.Span HERE=new Source.Span("primitive.ss",0,0,1,1);
    private static final class Bits extends BigInteger {
        final AtomicBoolean cancelled;
        final AtomicInteger reads;
        Bits(AtomicBoolean cancelled,AtomicInteger reads) { super("3"); this.cancelled=cancelled; this.reads=reads; }
        public BigInteger shiftRight(int distance) { return distance==0 ? this : super.shiftRight(distance); }
        public BigInteger and(BigInteger other) { BigInteger n=super.and(other); return equals(n) ? this : n; }
        public boolean testBit(int index) { if(reads.incrementAndGet()==10)cancelled.set(true); return super.testBit(index); }
    }
    private NativeLibrary bits(AtomicBoolean cancellation,AtomicInteger reads) {
        return new NativeLibrary("probe bits",List.of(BigInteger.ONE),Map.of("load-bits",
            new NativeLibrary.Function(0,0,(a,s)->List.of(new Value.Int(new Bits(cancellation,reads))))));
    }
    private void interrupted(Runnable operation) {
        AtomicInteger polls=new AtomicInteger();
        try(RuntimeChecks.Scope checks=RuntimeChecks.enter(()->polls.incrementAndGet()>=40,()->HERE)) {
            Source.Error error=assertThrows(Source.Error.class,operation::run);
            assertEquals("cancelled",error.code); assertSame(HERE,error.span); assertEquals(40,polls.get());
        }
        assertDoesNotThrow(RuntimeChecks::check);
    }
    private Value list() { return Value.list(java.util.Collections.nCopies(1000,new Value.Int(1)),true); }
    private Value call(Map<String,Value.Procedure> bindings,String name,Value... args) {
        return ((Primitives.Native)bindings.get(name)).call(List.of(args),HERE);
    }
    @Test void primitiveScopesRestoreNestingEnforceOwnerAndDoNotLeakToCallbackThreads() throws Exception {
        AtomicBoolean outer=new AtomicBoolean();
        try(RuntimeChecks.Scope a=RuntimeChecks.enter(outer::get,()->HERE)) {
            try(RuntimeChecks.Scope b=RuntimeChecks.enter(()->true,()->HERE)) {
                assertEquals("cancelled",assertThrows(Source.Error.class,RuntimeChecks::check).code);
                assertThrows(IllegalStateException.class,a::close);
                FutureTask<Void> task=new FutureTask<>(()-> {
                    assertDoesNotThrow(RuntimeChecks::check); assertThrows(IllegalStateException.class,b::close); return null;
                });
                Thread thread=new Thread(task,"primitive-scope-test"); thread.start();
                try { task.get(5,TimeUnit.SECONDS); }
                finally { thread.interrupt(); thread.join(5000); assertFalse(thread.isAlive()); }
            }
            assertDoesNotThrow(RuntimeChecks::check); outer.set(true);
            assertEquals("cancelled",assertThrows(Source.Error.class,RuntimeChecks::check).code);
        }
        assertDoesNotThrow(RuntimeChecks::check);
    }
    @Test void listBuildingAndTraversalStopInsideTheLoopAndPreserveExistingCells() {
        Value data=list(); interrupted(()->Value.properList(data));
        interrupted(()->Value.list(java.util.Collections.nCopies(1000,Value.TRUE),true));
        assertEquals(1000,Value.properList(data).size());
    }
    @Test void printerChecksListVectorBytevectorStringAndEscapedSymbolLoops() {
        for(Value value:List.of(list(),new Value.Vec(java.util.Collections.nCopies(1000,Value.TRUE),true),
                new Value.Bytes(new byte[1000],true),new Value.Str("😀".repeat(1000),true),new Value.Sym("a b".repeat(1000))))
            interrupted(()->Printer.render(value,false));
    }
    @Test void equalityChecksNestedAndFlatSequencesBeforeCompletingLargeComparisons() {
        List<Value> first=List.of(list(),new Value.Vec(java.util.Collections.nCopies(1000,Value.TRUE),true),
            new Value.Bytes(new byte[1000],true),new Value.Str("😀".repeat(1000),true));
        List<Value> second=List.of(list(),new Value.Vec(java.util.Collections.nCopies(1000,Value.TRUE),true),
            new Value.Bytes(new byte[1000],true),new Value.Str("😀".repeat(1000),true));
        for(int i=0;i<first.size();i++) { Value a=first.get(i),b=second.get(i); interrupted(()->Primitives.equal(a,b)); assertTrue(Primitives.equal(a,b)); }
    }
    @Test void stringScalarVectorAndBytevectorConversionLoopsObserveCancellation() {
        try(Ports.Session session=new Ports.Session(text->{},null)) {
            Map<String,Value.Procedure> bindings=Primitives.create(session);
            Value.Str text=new Value.Str("a".repeat(1000),true); Value.Vec vector=new Value.Vec(java.util.Collections.nCopies(1000,Value.TRUE),true);
            Value.Bytes bytes=new Value.Bytes(new byte[1000],true);
            interrupted(()->call(bindings,"string->list",text)); interrupted(()->call(bindings,"string-fill!",text,new Value.Chr('z')));
            interrupted(()->call(bindings,"vector->list",vector)); interrupted(()->call(bindings,"vector-fill!",vector,Value.FALSE));
            interrupted(()->call(bindings,"bytevector-copy",bytes)); interrupted(()->call(bindings,"bytevector-fill!",bytes,new Value.Int(3)));
            interrupted(()->Primitives.scalarCompare("a".repeat(1000),"a".repeat(1000)));
        }
    }
    @Test void customCodecIgnoreAndUtf16Utf32DecodingLoopsObserveCancellation() {
        byte[] malformed=new byte[1000]; java.util.Arrays.fill(malformed,(byte)255);
        interrupted(()->new TextCodecs.Decoder(malformed,new TextCodecs.Transcoder(TextCodecs.UTF8,"none","ignore")).take(Value.FALSE,HERE));
        try(Ports.Session session=new Ports.Session(text->{},null)) {
            Map<String,Value.Procedure> bindings=Primitives.create(session);
            Value.Bytes bytes=new Value.Bytes(new byte[4000],true);
            interrupted(()->call(bindings,"utf16->string",bytes,new Value.Sym("big")));
            interrupted(()->call(bindings,"utf32->string",bytes,new Value.Sym("big")));
            interrupted(()->call(bindings,"string->bytevector",new Value.Str("a".repeat(1000),true),TextCodecs.NATIVE));
        }
    }
    @Test void hashtableCopyEntriesAndStructuralHashUseTheSamePrimitiveCancellationScope() {
        try(Ports.Session session=new Ports.Session(text->{},null)) {
            Map<String,Value.Procedure> bindings=Primitives.create(session);
            Hashtables.Table table=(Hashtables.Table)call(bindings,"make-eq-hashtable");
            for(int i=0;i<200;i++)call(bindings,"%table-put",table,new Value.Int(i),Value.TRUE,new Value.Int(i),new Value.Int(table.revision),Value.FALSE);
            interrupted(()->call(bindings,"hashtable-copy",table)); interrupted(()->call(bindings,"hashtable-keys",table));
            interrupted(()->call(bindings,"equal-hash",new Value.Bytes(new byte[1000],true)));
            assertEquals(200,table.size);
        }
    }
    @Test void numericBitFieldReverseChecksInsideThePrimitiveInsteadOfAfterAll65536Bits() {
        AtomicBoolean cancellation=new AtomicBoolean(); AtomicInteger reads=new AtomicInteger(); StringBuilder output=new StringBuilder();
        try(Engine engine=new Engine(output::append,Map.of(),List.of(bits(cancellation,reads)))) {
            Source.Error error=assertThrows(Source.Error.class,()->engine.evaluate("cancel-primitive.ss",
                "(import (rnrs) (probe bits)) (guard (c (else (display \"caught\"))) "
                +"(bitwise-reverse-bit-field (load-bits) 0 65536)) (display \"unexpected\")",100000,cancellation));
            assertEquals("cancelled",error.code); assertEquals("cancel-primitive.ss",error.span.name);
            assertEquals(10,reads.get()); assertEquals("",output.toString());
            assertDoesNotThrow(RuntimeChecks::check); assertEquals("42",engine.evaluate("next","(+ 40 2)").value.toString());
        }
    }
    @Test void macroExpansionPrimitiveAndRuntimeEvalBothObserveTheirCallersCancellation() {
        for(String program:List.of(
                "(import (for (rnrs) run expand) (for (probe bits) run expand)) "
                +"(define-syntax m (lambda (s) (bitwise-reverse-bit-field (load-bits) 0 65536) #'42)) (m)",
                "(import (rnrs) (rnrs eval) (probe bits)) (eval '(bitwise-reverse-bit-field (load-bits) 0 65536) (environment '(rnrs) '(probe bits)))")) {
            AtomicBoolean cancellation=new AtomicBoolean(); AtomicInteger reads=new AtomicInteger();
            try(Engine engine=new Engine(text->{},Map.of(),List.of(bits(cancellation,reads)))) {
                assertEquals("cancelled",assertThrows(Source.Error.class,()->engine.evaluate("phase.ss",program,100000,cancellation)).code);
                assertEquals(10,reads.get()); assertDoesNotThrow(RuntimeChecks::check);
                assertEquals("42",engine.evaluate("next","42").value.toString());
            }
        }
    }
    @Test void cancelledPrimitiveDoesNotInterruptHostFinalizationOrLeavePartialOwnerScope() {
        AtomicBoolean cancellation=new AtomicBoolean(); AtomicInteger reads=new AtomicInteger(),flushed=new AtomicInteger(); Value data=list();
        ByteArrayOutputStream sink=new ByteArrayOutputStream() {
            public void flush() { assertEquals(1000,Value.properList(data).size()); flushed.incrementAndGet(); }
        };
        HostIO io=new HostIO(new ByteArrayInputStream(new byte[0]),sink,sink);
        try(Engine engine=new Engine(io,Map.of(),List.of(bits(cancellation,reads)))) {
            assertEquals("cancelled",assertThrows(Source.Error.class,()->engine.evaluate("cleanup.ss",
                "(import (rnrs) (probe bits)) (bitwise-reverse-bit-field (load-bits) 0 65536)",100000,cancellation)).code);
            assertEquals(1,flushed.get()); assertEquals(10,reads.get());
            assertDoesNotThrow(RuntimeChecks::check);
        }
    }
    @Test void normalPrimitiveResultsAndCyclesRetainTheirExistingSemantics() {
        try(Engine engine=new Engine()) {
            assertEquals("(#t #t 12 126)",engine.evaluate("normal",
                "(import (rnrs)) (list (equal? \"😀\" (string #\\x1f600)) "
                +"(equal? #vu8(1 2) (u8-list->bytevector '(1 2))) (bitwise-reverse-bit-field 3 0 4) "
                +"(bitwise-reverse-bit-field 63 0 7))").value.toString());
            Value.Pair cycle=new Value.Pair(Value.TRUE,Value.NIL,true); cycle.setCdr(cycle);
            assertThrows(IllegalArgumentException.class,()->Value.properList(cycle)); assertTrue(Primitives.equal(cycle,cycle));
        }
    }
}
