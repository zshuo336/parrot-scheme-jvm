package parrot.lang.scheme;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;

final class StreamPorts extends Ports.Port {
    private final InputStream source;
    private final OutputStream sink;
    private final Deque<Integer> ahead=new ArrayDeque<>();
    private boolean eof;
    StreamPorts(InputStream source,OutputStream sink) {
        super(source!=null,sink!=null,false,null); this.source=source; this.sink=sink;
    }
    int peek(int offset,Source.Span span) {
        open(span);
        while(ahead.size()<=offset) {
            if(eof)return -1;
            int unit=read(span);
            if(unit<0) { eof=true; return -1; }
            ahead.addLast(unit);
        }
        int i=0; for(int unit:ahead)if(i++==offset)return unit;
        throw new IllegalStateException("Missing stream lookahead");
    }
    int take(Source.Span span) {
        open(span);
        if(!ahead.isEmpty())return ahead.removeFirst();
        if(eof) { consumePeekedEof(); return -1; }
        return read(span);
    }
    @Override void consumePeekedEof() { eof=false; }
    private int read(Source.Span span) {
        try { return source.read(); }
        catch(IOException|RuntimeException cause) { throw failure("&i/o-read",span,cause); }
    }
    void put(int unit,Source.Span span) {
        open(span);
        try { sink.write(unit); sink.flush(); }
        catch(IOException|RuntimeException cause) { throw failure("&i/o-write",span,cause); }
    }
    void flush(Source.Span span) {
        open(span);
        try { sink.flush(); }
        catch(IOException|RuntimeException cause) { throw failure("&i/o-write",span,cause); }
    }
    void close() {
        if(closed)return;
        try { if(output)flush(new Source.Span("<standard-port>",0,0,1,1)); }
        finally { closed=true; }
    }
    Ports.Port transfer(Source.Span span) {
        open(span); StreamPorts transferred=new StreamPorts(source,sink);
        transferred.ahead.addAll(ahead); transferred.eof=eof; ahead.clear(); closed=true; return transferred;
    }
    private Source.Error failure(String kind,Source.Span span,Throwable cause) {
        Source.Error failure=TextCodecs.ioError(kind,this,Value.FALSE,"Host stream operation failed",span);
        failure.initCause(cause); return failure;
    }
    static void install(Map<String,Value.Procedure> bindings,Ports.Session session) {
        install(bindings, () -> session);
    }
    static void install(Map<String,Value.Procedure> bindings,java.util.function.Supplier<Ports.Session> sessionSupplier) {
        bindings.put("standard-input-port",new Primitives.Native(0,0,(a,s)->sessionSupplier.get().standard(0)));
        bindings.put("standard-output-port",new Primitives.Native(0,0,(a,s)->sessionSupplier.get().standard(1)));
        bindings.put("standard-error-port",new Primitives.Native(0,0,(a,s)->sessionSupplier.get().standard(2)));
    }
}
