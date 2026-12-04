package parrot.lang.scheme;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousByteChannel;
import java.nio.channels.CompletionHandler;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import static parrot.lang.scheme.NativeSteps.*;

/** Channel callbacks publish immutable octets/counts; only the VM owner mutates port state. */
final class AsyncStreamPorts extends Ports.Port {
    static final class Scope implements AutoCloseable {
        private static final Map<AsynchronousByteChannel,Scope> LIVE=new IdentityHashMap<>();
        final HostIO.Channels channels;
        final Duration timeout;
        private final List<AsynchronousByteChannel> owned=new ArrayList<>();
        private boolean closed;
        private Scope(HostIO.Channels channels,Duration timeout) {
            this.channels=channels; this.timeout=timeout;
            for(AsynchronousByteChannel channel:List.of(channels.input,channels.output,channels.error))
                if(owned.stream().noneMatch(previous->previous==channel))owned.add(channel);
        }
        static Scope open(HostIO host) throws IOException {
            Scope scope=new Scope(java.util.Objects.requireNonNull(host.channelFactory.open()),host.operationTimeout);
            Throwable failure=null;
            synchronized(LIVE) {
                try {
                    for(AsynchronousByteChannel channel:scope.owned)
                        if(LIVE.containsKey(channel)||!channel.isOpen())failure=new IOException("Factory returned an active or closed host channel");
                } catch(RuntimeException|Error cause) { failure=cause; }
                if(failure==null) {
                    for(AsynchronousByteChannel channel:scope.owned)LIVE.put(channel,scope);
                    return scope;
                }
                // Do not take ownership of another session's channels, including on failed setup.
                scope.owned.removeIf(LIVE::containsKey);
                for(AsynchronousByteChannel channel:scope.owned)LIVE.put(channel,scope);
            }
            try { scope.close(); } catch(IOException|RuntimeException|Error cleanup) { failure=Engine.mergeFailure(failure,cleanup); }
            if(failure instanceof IOException)throw (IOException)failure;
            Engine.throwFailure(failure); throw new AssertionError("Unreachable");
        }
        void abort() {
            try { close(); } catch(IOException failure) { throw new UncheckedIOException(failure); }
        }
        public void close() throws IOException {
            if(closed)return;
            closed=true; Throwable failure=null;
            for(AsynchronousByteChannel channel:owned) {
                try { channel.close(); }
                catch(IOException|RuntimeException|Error next) { failure=Engine.mergeFailure(failure,next); }
                finally { synchronized(LIVE) { if(LIVE.get(channel)==this)LIVE.remove(channel); } }
            }
            if(failure instanceof IOException)throw (IOException)failure;
            if(failure!=null)Engine.throwFailure(failure);
        }
    }
    private final Scope scope;
    private final AsynchronousByteChannel channel;
    private final Deque<Integer> ahead=new ArrayDeque<>();
    private boolean eof;
    private BigInteger revision=BigInteger.ZERO;
    AsyncStreamPorts(Scope scope,int slot) {
        this(scope,slot==0 ? scope.channels.input : slot==1 ? scope.channels.output : scope.channels.error,slot==0);
    }
    private AsyncStreamPorts(Scope scope,AsynchronousByteChannel channel,boolean input) {
        super(input,!input,false,null); this.scope=scope; this.channel=channel;
    }
    boolean callbacks() { return true; }
    private void changed() { revision=revision.add(BigInteger.ONE); }
    private Source.Error failure(boolean read,Ports.Port requested,Source.Span span,Throwable cause) {
        Source.Error error=TextCodecs.ioError(read ? "&i/o-read" : "&i/o-write",requested,Value.FALSE,
            "Host channel operation failed",span);
        error.initCause(cause); return error;
    }
    private Step operation(boolean read,int unit,Ports.Port requested,Source.Span span,java.util.function.Function<Integer,Step> resume) {
        open(span); BigInteger expected=revision;
        Value.Procedure callback=new NativeLibrary.AsyncProcedure("host-channel",NativeLibrary.Function.asynchronous(0,0,(context,args)-> {
            ByteBuffer buffer=ByteBuffer.allocate(1);
            if(!read)buffer.put((byte)unit).flip();
            Source.Error timeout=failure(read,requested,span,new java.util.concurrent.TimeoutException("Host channel deadline expired"));
            PendingToken token=context.pending(scope.timeout,scope::abort,()->{},timeout);
            CompletionHandler<Integer,Object> completion=new CompletionHandler<>() {
                public void completed(Integer count,Object ignored) {
                    if(count==null||count < (read ? -1 : 0)||count>1) {
                        failed(new IOException("Invalid host channel byte count"),ignored); return;
                    }
                    int result=read ? count==0 ? -2 : count<0 ? -1 : buffer.get(0)&255 : count;
                    token.succeed(List.of(new Value.Int(result)));
                }
                public void failed(Throwable cause,Object ignored) { token.fail(failure(read,requested,span,cause)); }
            };
            try {
                if(read)channel.read(buffer,null,completion); else channel.write(buffer,null,completion);
            } catch(RuntimeException cause) { completion.failed(cause,null); }
            return HostOutcome.pending(token);
        }));
        return call(callback,List.of(),values-> {
            open(span);
            if(!revision.equals(expected))throw Ports.assertion("Host port changed during callback or continuation reentry",span);
            changed(); return resume.apply(((Value.Int)single(values)).intValueExact());
        });
    }
    Step peekStep(int offset,Source.Span span) { return peekStep(offset,span,this); }
    private Step peekStep(int offset,Source.Span span,Ports.Port requested) {
        open(span);
        if(offset<0||offset>=Ports.LIMIT)throw new Source.Error("restriction","Host port lookahead exceeds limit",span);
        if(ahead.size()>offset) {
            int index=0; for(int value:ahead)if(index++==offset)return done(new Value.Int(value));
        }
        if(eof)return done(new Value.Int(-1));
        return operation(true,0,requested,span,value-> {
            if(value==-1)eof=true;
            else if(value>=0)ahead.addLast(value);
            return defer(()->peekStep(offset,span,requested));
        });
    }
    Step takeStep(Source.Span span) { return takeStep(span,this); }
    Step takeStep(Source.Span span,Ports.Port requested) {
        return peekStep(0,span,requested).then(value-> {
            open(span); if(((Value.Int)value).value.signum()>=0) { ahead.removeFirst(); changed(); }
            else consumePeekedEof();
            return done(value);
        });
    }
    @Override void consumePeekedEof() { eof=false; changed(); }
    Step putStep(int unit,Source.Span span) { return putStep(unit,span,this); }
    Step putStep(int unit,Source.Span span,Ports.Port requested) {
        return operation(false,unit,requested,span,count->count==1 ? done(Value.UNSPECIFIED) : defer(()->putStep(unit,span,requested)));
    }
    Ports.Port transfer(Source.Span span) {
        open(span); AsyncStreamPorts transferred=new AsyncStreamPorts(scope,channel,input);
        transferred.ahead.addAll(ahead); transferred.eof=eof; ahead.clear(); closed=true; changed(); return transferred;
    }
    void close() { if(!closed) { closed=true; ahead.clear(); changed(); } }
    int peek(int offset,Source.Span span) { throw Ports.assertion("Asynchronous I/O requires the VM callback dispatcher",span); }
    int take(Source.Span span) { return peek(0,span); }
    void put(int unit,Source.Span span) { throw Ports.assertion("Asynchronous I/O requires the VM callback dispatcher",span); }
}
