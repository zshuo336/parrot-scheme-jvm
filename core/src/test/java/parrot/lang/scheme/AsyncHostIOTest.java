package parrot.lang.scheme;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousByteChannel;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AsyncHostIOTest {
    private static final String IMPORT="(import (rnrs)) ";
    private static final Duration WAIT=Duration.ofSeconds(5);
    @FunctionalInterface private interface Reply { void complete(Integer count,Throwable failure); }
    private static final class Channel implements AsynchronousByteChannel {
        final byte[] input;
        final ByteArrayOutputStream output=new ByteArrayOutputStream();
        final BlockingQueue<Reply> pending=new LinkedBlockingQueue<>();
        final AtomicInteger reads=new AtomicInteger(),writes=new AtomicInteger(),closes=new AtomicInteger();
        boolean opened=true,blockRead,blockWrite,keepLate;
        int offset,zeroReads,zeroWrites;
        Throwable readFailure,writeFailure;
        IOException closeFailure;
        Error fatalClose;
        Thread closing;
        Channel(String text) { input=text.getBytes(StandardCharsets.UTF_8); }
        public boolean isOpen() { return opened; }
        public <A> void read(ByteBuffer buffer,A attachment,CompletionHandler<Integer,? super A> handler) {
            reads.incrementAndGet();
            if(blockRead) {
                pending.add((count,failure)-> {
                    if(failure!=null)handler.failed(failure,attachment);
                    else { if(count!=null&&count>0&&count<=buffer.remaining())buffer.put((byte)65); handler.completed(count,attachment); }
                }); return;
            }
            if(!opened) { handler.failed(new IOException("closed"),attachment); return; }
            if(readFailure!=null) { handler.failed(readFailure,attachment); return; }
            if(zeroReads-->0) { handler.completed(0,attachment); return; }
            if(offset==input.length) { handler.completed(-1,attachment); return; }
            buffer.put(input[offset++]); handler.completed(1,attachment);
        }
        public <A> void write(ByteBuffer buffer,A attachment,CompletionHandler<Integer,? super A> handler) {
            writes.incrementAndGet();
            if(blockWrite) { pending.add((count,failure)-> {
                if(failure!=null)handler.failed(failure,attachment); else handler.completed(count,attachment);
            }); return; }
            if(!opened) { handler.failed(new IOException("closed"),attachment); return; }
            if(writeFailure!=null) { handler.failed(writeFailure,attachment); return; }
            if(zeroWrites-->0) { handler.completed(0,attachment); return; }
            output.write(buffer.get()&255); handler.completed(1,attachment);
        }
        public Future<Integer> read(ByteBuffer buffer) { throw new UnsupportedOperationException(); }
        public Future<Integer> write(ByteBuffer buffer) { throw new UnsupportedOperationException(); }
        public void close() throws IOException {
            closes.incrementAndGet(); closing=Thread.currentThread(); opened=false;
            if(!keepLate)for(Reply reply;(reply=pending.poll())!=null;)reply.complete(null,new IOException("closed"));
            if(closeFailure!=null)throw closeFailure;
            if(fatalClose!=null)throw fatalClose;
        }
    }
    private static HostIO io(Channel input,Channel output,Channel error) {
        return HostIO.ownedChannels(()->new HostIO.Channels(input,output,error),WAIT);
    }
    private static Engine engine(Channel input,Channel output,Channel error) { return new Engine(io(input,output,error),Map.of()); }
    private static Engine.Result finish(Engine.Fiber fiber) {
        for(int i=0;i<10000&&!fiber.isTerminal();i++)fiber.runSlice(128);
        assertTrue(fiber.isTerminal(),"VM did not finish"); return fiber.result();
    }
    private static void waiting(Engine.Fiber fiber) {
        for(int i=0;i<10000;i++) {
            if(fiber.runSlice(128)==Engine.FiberState.WAITING)return;
            if(fiber.isTerminal())fail("Expected pending I/O, got "+fiber.result().value);
        }
        fail("VM never suspended");
    }
    private static Reply reply(Channel channel) throws InterruptedException {
        Reply reply=channel.pending.poll(5,TimeUnit.SECONDS); assertNotNull(reply); return reply;
    }
    private static void worker(Runnable action) throws Exception {
        FutureTask<Void> task=new FutureTask<>(action,null); Thread thread=new Thread(task,"async-io-test"); thread.start();
        try { task.get(5,TimeUnit.SECONDS); }
        finally { thread.interrupt(); thread.join(5000); assertFalse(thread.isAlive()); }
    }

    @Test void unicodeDatumsAndTextOutputUseTheIncrementalCodecAndSeparateErrorChannel() {
        Channel input=new Channel("😀\r\n(a 1)"),output=new Channel(""),error=new Channel("");
        try(Engine engine=engine(input,output,error)) {
            assertEquals("(\"😀\" (a 1) #t)",engine.evaluate("unicode",IMPORT
                +"(display \"中文😀\") (display \"错\" (current-error-port)) "
                +"(list (get-line (current-input-port)) (read) (eof-object? (read-char)))").value.toString());
        }
        assertEquals("中文😀",output.output.toString(StandardCharsets.UTF_8));
        assertEquals("错",error.output.toString(StandardCharsets.UTF_8));
        for(Channel channel:List.of(input,output,error))assertEquals(1,channel.closes.get());
    }
    @Test void zeroProgressRetriesYieldAndDoNotLoseOrDuplicateBytes() {
        Channel input=new Channel("😀"),output=new Channel(""),error=new Channel("");
        input.zeroReads=4; output.zeroWrites=5;
        try(Engine engine=engine(input,output,error)) {
            assertEquals("#\\x1f600",engine.evaluate("zero",IMPORT+"(display \"中\") (read-char)").value.toString());
        }
        assertEquals(8,input.reads.get()); assertEquals(8,output.writes.get());
        assertEquals("中",output.output.toString(StandardCharsets.UTF_8));
    }
    @Test void asyncReadResumesAfterAConsumedEof() throws Exception {
        Channel channel=new Channel("");
        channel.blockRead=true;
        try(Engine engine=engine(channel,channel,channel);
            Engine.Fiber fiber=engine.start("segments",IMPORT+"(let* ((p (current-input-port)) (x (lookahead-char p)) "
                +"(y (get-char p)) (z (get-char p))) (list (eof-object? x) (eof-object? y) (char->integer z)))")) {
            waiting(fiber);
            reply(channel).complete(-1,null);
            waiting(fiber);
            reply(channel).complete(1,null);
            assertEquals("(#t #t 65)",finish(fiber).value.toString());
            assertEquals(2,channel.reads.get());
        }
    }
    @Test void endlesslyEmptyReadsAndWritesCannotBypassTheVmInstructionBudget() {
        for(boolean read:List.of(true,false)) {
            Channel channel=new Channel(""); channel.zeroReads=Integer.MAX_VALUE; channel.zeroWrites=Integer.MAX_VALUE;
            try(Engine engine=engine(channel,channel,channel)) {
                Engine.Fiber fiber=engine.start("budget",IMPORT+(read ? "(read-char)" : "(display \"a\")"),
                    3000,new AtomicBoolean(),List.of("budget"));
                Source.Error failure=assertThrows(Source.Error.class,()->finish(fiber)); assertEquals("resource",failure.code);
            }
            assertEquals(1,channel.closes.get()); assertTrue((read ? channel.reads : channel.writes).get()>0);
        }
    }
    @Test void pendingReadDoesNotBlockAnotherFiberAndCallbacksOnlyPublishOnTheirThread() throws Exception {
        Channel first=new Channel(""),second=new Channel(""); first.blockRead=true;
        AtomicInteger sessions=new AtomicInteger();
        HostIO host=HostIO.ownedChannels(()-> {
            Channel channel=sessions.getAndIncrement()==0 ? first : second; return new HostIO.Channels(channel,channel,channel);
        },WAIT);
        try(Engine engine=new Engine(host,Map.of()); Engine.Fiber a=engine.start("wait",IMPORT+"(read-char)")) {
            waiting(a); long steps=a.instructions();
            for(int i=0;i<30;i++)assertEquals(Engine.FiberState.WAITING,a.runSlice(1));
            assertEquals(steps,a.instructions()); assertEquals(1,first.reads.get());
            assertEquals("42",finish(engine.start("other","(+ 40 2)")).value.toString());
            Reply completion=reply(first); worker(()->completion.complete(1,null));
            assertEquals(Engine.FiberState.WAITING,a.state()); assertEquals(steps,a.instructions()); assertEquals(0,first.closes.get());
            assertEquals("#\\x41",finish(a).value.toString()); assertSame(Thread.currentThread(),first.closing);
        }
    }
    @Test void cancelPendingReadAndWriteRetiresAllUniqueChannelsAndRejectsLateCompletion() throws Exception {
        for(boolean read:List.of(true,false)) {
            Channel channel=new Channel(""); channel.blockRead=read; channel.blockWrite=!read; channel.keepLate=true;
            try(Engine engine=engine(channel,channel,channel); Engine.Fiber fiber=engine.start("cancel",IMPORT
                    +(read ? "(read-char)" : "(display \"x\")"))) {
                waiting(fiber); Reply completion=reply(channel); fiber.cancel();
                assertEquals("cancelled",assertThrows(Source.Error.class,()->finish(fiber)).code);
                assertEquals(1,channel.closes.get()); assertSame(Thread.currentThread(),channel.closing);
                worker(()-> { completion.complete(1,null); completion.complete(null,new IOException("late")); });
                assertEquals(Engine.FiberState.CANCELLED,fiber.state()); assertEquals(1,channel.closes.get());
            }
        }
    }
    @Test void readAndWriteDeadlinesAreCatchableIoConditionsWithTheRequestedPortIdentity() {
        for(boolean read:List.of(true,false))for(boolean textual:List.of(true,false)) {
            Channel channel=new Channel(""); channel.blockRead=read; channel.blockWrite=!read;
            AtomicLong clock=new AtomicLong(100);
            HostIO host=HostIO.ownedChannels(()->new HostIO.Channels(channel,channel,channel),Duration.ofNanos(10));
            String port=textual ? "(current-"+(read ? "input" : "output")+"-port)" : "(standard-"+(read ? "input" : "output")+"-port)";
            String operation=read ? textual ? "(get-char p)" : "(get-u8 p)" : textual ? "(put-char p #\\a)" : "(put-u8 p 65)";
            try(Engine engine=new Engine(host,Map.of()); Engine.Fiber fiber=engine.start("timeout",IMPORT+"(define p "+port+") "
                    +"(guard (c ((i/o-"+(read ? "read" : "write")+"-error? c) (eq? p (i/o-error-port c)))) "+operation+")",
                    100000,new AtomicBoolean(),List.of("timeout"),clock::get)) {
                waiting(fiber); clock.addAndGet(10); assertEquals("#t",finish(fiber).value.toString());
                assertEquals(1,channel.closes.get());
            }
        }
    }
    @Test void callbackFailuresCarryTextualOrBinaryPortAndOriginalException() {
        for(boolean read:List.of(true,false)) {
            Channel channel=new Channel(""); IOException cause=new IOException("offline");
            channel.readFailure=cause; channel.writeFailure=cause;
            try(Engine engine=engine(channel,channel,channel)) {
                String kind=read ? "read" : "write";
                String source=IMPORT+"(define raw (standard-"+(read ? "input" : "output")+"-port)) "
                    +"(list (guard (c ((i/o-"+kind+"-error? c) (eq? (i/o-error-port c) (current-"+(read ? "input" : "output")+"-port)))) "
                    +(read ? "(read-char)" : "(display \"x\")")+") "
                    +"(guard (c ((i/o-"+kind+"-error? c) (eq? raw (i/o-error-port c)))) "+(read ? "(get-u8 raw)" : "(put-u8 raw 1)")+"))";
                assertEquals("(#t #t)",engine.evaluate("fail",source).value.toString());
            }
            Channel next=new Channel(""); next.readFailure=cause; next.writeFailure=cause;
            try(Engine engine=engine(next,next,next)) {
                Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("cause",IMPORT+(read ? "(read-char)" : "(display \"x\")")));
                assertEquals("i/o",failure.code); assertSame(cause,failure.getCause());
            }
        }
    }
    @Test void logicalCloseAndTranscodePreserveOtherHandlesAndTransferLookahead() {
        Channel channel=new Channel("AB");
        try(Engine engine=engine(channel,channel,channel)) {
            assertEquals("(#\\x41 #\\x42 #t #t)",engine.evaluate("transfer",IMPORT
                +"(define raw (standard-input-port)) (define ignored (lookahead-u8 raw)) "
                +"(define p (transcoded-port raw (native-transcoder))) (close-port raw) (close-port (current-output-port)) "
                +"(put-u8 (standard-output-port) 33) (flush-output-port (standard-output-port)) "
                +"(list (get-char p) (get-char p) (eof-object? (get-char p)) "
                +"(guard (c ((assertion-violation? c) #t)) (get-u8 raw)))").value.toString());
        }
        assertEquals("!",channel.output.toString(StandardCharsets.UTF_8)); assertEquals(1,channel.closes.get());
    }
    @Test void invalidActiveChannelReuseDoesNotCloseTheFirstSessionsChannelsAndReclaimsNewOnes() {
        Channel input=new Channel(""),firstOutput=new Channel(""),secondOutput=new Channel(""); input.blockRead=true;
        AtomicInteger sessions=new AtomicInteger();
        HostIO host=HostIO.ownedChannels(()-> {
            Channel output=sessions.getAndIncrement()==0 ? firstOutput : secondOutput;
            return new HostIO.Channels(input,output,output);
        },WAIT);
        try(Engine engine=new Engine(host,Map.of()); Engine.Fiber first=engine.start("first",IMPORT+"(read-char)")) {
            waiting(first);
            assertEquals("i/o",assertThrows(Source.Error.class,()->engine.start("second","42")).code);
            assertEquals(0,input.closes.get()); assertEquals(0,firstOutput.closes.get()); assertEquals(1,secondOutput.closes.get());
            first.cancel(); assertThrows(Source.Error.class,()->finish(first));
        }
        assertEquals(1,input.closes.get()); assertEquals(1,firstOutput.closes.get());
    }
    @Test void closedChannelDuringAcquisitionAndCleanupFailuresAreReportedWithoutSkippingOtherChannels() {
        Channel input=new Channel(""),output=new Channel(""),error=new Channel(""); input.opened=false;
        try(Engine engine=engine(input,output,error)) {
            assertEquals("i/o",assertThrows(Source.Error.class,()->engine.start("closed","42")).code);
        }
        for(Channel channel:List.of(input,output,error))assertEquals(1,channel.closes.get());
        input=new Channel(""); output=new Channel(""); error=new Channel("");
        input.closeFailure=new IOException("input close"); output.closeFailure=new IOException("output close");
        try(Engine engine=engine(input,output,error)) {
            Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("close","42"));
            assertEquals("i/o",failure.code); assertEquals(1,failure.getCause().getSuppressed().length);
        }
        for(Channel channel:List.of(input,output,error))assertEquals(1,channel.closes.get());
    }
    @Test void invalidTimeoutsAndNullConfigurationAreRejectedBeforeAcquisition() {
        HostIO.ChannelFactory factory=()-> { fail("Invalid configuration opened channels"); return null; };
        for(Duration timeout:List.of(Duration.ZERO,Duration.ofNanos(-1),Duration.ofNanos(Long.MAX_VALUE),Duration.ofSeconds(Long.MAX_VALUE)))
            assertThrows(IllegalArgumentException.class,()->HostIO.ownedChannels(factory,timeout));
        assertThrows(NullPointerException.class,()->HostIO.ownedChannels(null,WAIT));
        assertThrows(NullPointerException.class,()->HostIO.ownedChannels(factory,null));
    }
    @Test void runtimeChannelAcquisitionFailureClosesAlreadyCompiledTransformerResources() {
        Channel expansion=new Channel(""); AtomicInteger calls=new AtomicInteger();
        HostIO host=HostIO.ownedChannels(()-> {
            if(calls.incrementAndGet()==1)return new HostIO.Channels(expansion,expansion,expansion);
            throw new IOException("runtime acquisition failed");
        },WAIT);
        try(Engine engine=new Engine(host,Map.of())) {
            assertEquals("i/o",assertThrows(Source.Error.class,()->engine.start("acquisition",
                "(import (for (rnrs) run expand)) (define-syntax m (lambda (s) #'42)) (m)")).code);
            assertEquals(2,calls.get()); assertEquals(1,expansion.closes.get(),"Compiled transformer channels leaked");
        }
    }
    @Test void rejectedExpansionIoAbortsOwnedChannelsWithoutLeavingPendingWork() {
        Channel expansion=new Channel(""); expansion.blockWrite=true; AtomicInteger calls=new AtomicInteger();
        HostIO host=HostIO.ownedChannels(()-> {
            calls.incrementAndGet(); return new HostIO.Channels(expansion,expansion,expansion);
        },WAIT);
        try(Engine engine=new Engine(host,Map.of())) {
            assertEquals("unsupported",assertThrows(Source.Error.class,()->engine.start("expansion",
                "(import (for (rnrs) run expand)) (define-syntax m (lambda (s) (display \"x\") #'42)) (m)")).code);
        }
        assertEquals(1,calls.get()); assertEquals(1,expansion.closes.get()); assertTrue(expansion.pending.isEmpty());
    }
    @Test void fatalChannelCleanupStillAttemptsEveryChannelAndPreservesTheFatalFailure() {
        Channel input=new Channel(""),output=new Channel(""),error=new Channel("");
        AssertionError fatal=new AssertionError("fatal channel close"); input.fatalClose=fatal;
        try(Engine engine=engine(input,output,error)) {
            assertSame(fatal,assertThrows(AssertionError.class,()->engine.evaluate("fatal","42")));
        }
        for(Channel channel:List.of(input,output,error))assertEquals(1,channel.closes.get());
    }
    @Test void realTimeDeadlineWakesDedicatedOwnerAndExecutorCloseRetiresSuspendedChannels() throws Exception {
        BlockingQueue<Channel> sessions=new LinkedBlockingQueue<>();
        HostIO host=HostIO.ownedChannels(()-> {
            Channel channel=new Channel(""); channel.blockRead=true; sessions.add(channel); return new HostIO.Channels(channel,channel,channel);
        },Duration.ofMillis(100));
        SchemeExecutor executor=new SchemeExecutor(host,Map.of(),List.of());
        try {
            SchemeExecutor.Execution timed=executor.submit("deadline",IMPORT+"(guard (c ((i/o-read-error? c) 'expired)) (read-char))");
            Channel a=sessions.poll(5,TimeUnit.SECONDS); assertNotNull(a);
            assertEquals("expired",timed.await(WAIT).value.toString()); assertEquals(1,a.closes.get());
            SchemeExecutor.Execution blocked=executor.submit("shutdown",IMPORT+"(read-char)");
            Channel b=sessions.poll(5,TimeUnit.SECONDS); assertNotNull(b); reply(b); executor.close();
            assertTrue(executor.awaitTermination(WAIT)); assertThrows(ExecutionException.class,()->blocked.await(WAIT));
            assertEquals(1,b.closes.get()); assertNotSame(Thread.currentThread(),b.closing);
        } finally { executor.close(); assertTrue(executor.awaitTermination(WAIT)); }
        assertNull(executor.terminationFailure());
    }
    @Test void dedicatedExecutorWakesForCompletionAndCancellationWithoutExtraSubmissions() throws Exception {
        BlockingQueue<Channel> sessions=new LinkedBlockingQueue<>();
        HostIO host=HostIO.ownedChannels(()-> {
            Channel channel=new Channel(""); channel.blockRead=true; sessions.add(channel); return new HostIO.Channels(channel,channel,channel);
        },WAIT);
        SchemeExecutor executor=new SchemeExecutor(host,Map.of(),List.of(),4,2,128);
        try {
            SchemeExecutor.Execution first=executor.submit("read",IMPORT+"(read-char)");
            Channel a=sessions.poll(5,TimeUnit.SECONDS); assertNotNull(a); Reply completion=reply(a);
            SchemeExecutor.Execution other=executor.submit("other","42"); assertEquals("42",other.await(WAIT).value.toString());
            completion.complete(1,null); assertEquals("#\\x41",first.await(WAIT).value.toString()); assertEquals(1,a.closes.get());
            sessions.clear(); SchemeExecutor.Execution cancelled=executor.submit("cancel",IMPORT+"(read-char)");
            Channel b=sessions.poll(5,TimeUnit.SECONDS); assertNotNull(b); reply(b); assertTrue(cancelled.cancel());
            ExecutionException failure=assertThrows(ExecutionException.class,()->cancelled.await(WAIT));
            assertEquals("cancelled",((Source.Error)failure.getCause()).code); assertEquals(1,b.closes.get());
        } finally { executor.close(); assertTrue(executor.awaitTermination(WAIT)); }
        assertNull(executor.terminationFailure());
    }
    @Test void localhostAsynchronousSocketSupportsActualUtf8InputOutputAndOwnedClosure() throws Exception {
        try(AsynchronousServerSocketChannel listener=AsynchronousServerSocketChannel.open().bind(new InetSocketAddress("127.0.0.1",0));
            AsynchronousSocketChannel client=AsynchronousSocketChannel.open()) {
            Future<AsynchronousSocketChannel> accepted=listener.accept(); client.connect(listener.getLocalAddress()).get(5,TimeUnit.SECONDS);
            try(AsynchronousSocketChannel server=accepted.get(5,TimeUnit.SECONDS)) {
                ByteBuffer sent=StandardCharsets.UTF_8.encode("😀\r\n(a 1)");
                while(sent.hasRemaining())assertTrue(server.write(sent).get(5,TimeUnit.SECONDS)>0);
                server.shutdownOutput();
                HostIO host=HostIO.ownedChannels(()->new HostIO.Channels(client,client,client),WAIT);
                try(Engine engine=new Engine(host,Map.of())) {
                    assertEquals("(\"😀\" (a 1) #t)",engine.evaluate("socket",IMPORT
                        +"(define line (get-line (current-input-port))) (display \"回😀\") "
                        +"(list line (read) (eof-object? (read-char)))").value.toString());
                }
                assertFalse(client.isOpen()); ByteBuffer received=ByteBuffer.allocate(64);
                while(server.read(received).get(5,TimeUnit.SECONDS)>=0) {}
                received.flip(); assertEquals("回😀",StandardCharsets.UTF_8.decode(received).toString());
            }
        }
    }
}
