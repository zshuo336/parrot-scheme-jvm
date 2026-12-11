package parrot.lang.scheme;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class Ports {
    static final int LIMIT=1_048_576;
    static final class Session implements AutoCloseable {
        final FilePorts.Scope files;
        final HostIO host;
        final AsyncStreamPorts.Scope channels;
        private Port[] current;
        private Port consoleInput;
        Session(Consumer<String> output,HostIO host) {
            this(output,host,null);
        }
        Session(Consumer<String> output,HostIO host,java.nio.file.Path workingDirectory) {
            files=new FilePorts.Scope(workingDirectory);
            this.host=host==null ? HostIO.callback(output) : host;
            try { channels=this.host.channelFactory==null ? null : AsyncStreamPorts.Scope.open(this.host); }
            catch(java.io.IOException|RuntimeException cause) { throw hostFailure("Host channel acquisition failed",cause); }
        }
        Port currentPort(int slot) {
            if(current==null)current=new Port[3];
            Port port=current[slot];
            if(port==null) {
                port=transcode(standard(slot),TextCodecs.NATIVE);
                current[slot]=port;
                if(slot==0 && consoleInput==null)consoleInput=port;
            }
            return port;
        }
        Port replaceCurrentPort(int slot,Port next) {
            Port previous=currentPort(slot);
            current[slot]=next;
            return previous;
        }
        Port consoleInput() {
            if(consoleInput==null)consoleInput=currentPort(0);
            return consoleInput;
        }
        Port standard(int slot) {
            if(channels!=null)return new AsyncStreamPorts(channels,slot);
            return new StreamPorts(slot==0 ? host.input : null,slot==0 ? null : slot==1 ? host.output : host.error);
        }
        private Source.Error hostFailure(String message,Throwable cause) {
            Source.Error failure=TextCodecs.ioError("&i/o-write",Value.FALSE,Value.FALSE,message,
                new Source.Span("<host-io>",0,0,1,1));
            failure.initCause(cause); return failure;
        }
        public void close() {
            try(ResourceBudget.Scope ignored=ResourceBudget.suspend()) { closeOwned(); }
        }
        private void closeOwned() {
            try(FilePorts.Scope owned=files) {
                try { if(channels==null)host.finish(); else channels.close(); }
                catch(java.io.IOException|RuntimeException cause) {
                    throw hostFailure("Host I/O finalization failed",cause);
                }
            }
        }
    }
    static abstract class Port extends Value {
        final boolean input, output, textual;
        final TextCodecs.Transcoder transcoder;
        boolean closed;
        Port(boolean input,boolean output,boolean textual,TextCodecs.Transcoder transcoder) {
            this.input=input; this.output=output; this.textual=textual; this.transcoder=transcoder;
        }
        final void open(Source.Span span) { if(closed)throw assertion("Port is closed",span); }
        abstract int peek(int ahead,Source.Span span);
        abstract int take(Source.Span span);
        /** Called after lookahead found EOF at the current position and a reader consumes it. */
        void consumePeekedEof() {}
        abstract void put(int unit,Source.Span span);
        void text(String value,Source.Span span) {
            for (int i = 0; i < value.length();) {
                int cp = value.codePointAt(i);
                put(cp, span);
                i += Character.charCount(cp);
            }
        }
        boolean positioned() { return false; }
        boolean callbacks() { return false; }
        boolean setPositioned() { return positioned(); }
        long position() { throw new IllegalStateException("No position"); }
        void position(Value value,Source.Span span) { throw assertion("Port does not support setting its position",span); }
        String bufferMode() { return "none"; }
        void flush(Source.Span span) { open(span); }
        Port transfer(Source.Span span) { throw assertion("Port does not support transcoding",span); }
        void close() { closed=true; }
        NativeSteps.Step peekStep(int ahead,Source.Span span) { return NativeSteps.done(new Value.Int(peek(ahead,span))); }
        NativeSteps.Step takeStep(Source.Span span) { return NativeSteps.done(new Value.Int(take(span))); }
        NativeSteps.Step takeStep(Source.Span span,Port requested) { return takeStep(span); }
        NativeSteps.Step putStep(int unit,Source.Span span) { put(unit,span); return NativeSteps.done(Value.UNSPECIFIED); }
        NativeSteps.Step putStep(int unit,Source.Span span,Port requested) { return putStep(unit,span); }
        NativeSteps.Step flushStep(Source.Span span) { flush(span); return NativeSteps.done(Value.UNSPECIFIED); }
        NativeSteps.Step flushStep(Source.Span span,Port requested) { return flushStep(span); }
        NativeSteps.Step closeStep(Source.Span span) { close(); return NativeSteps.done(Value.UNSPECIFIED); }
        NativeSteps.Step positionStep(Source.Span span) { return NativeSteps.done(new Value.Int(position())); }
        NativeSteps.Step positionStep(Value value,Source.Span span) { position(value,span); return NativeSteps.done(Value.UNSPECIFIED); }
    }
    private static final class Memory extends Port {
        private static final class Store {
            int[] units;
            int length, position;
            Store(int[] units) { ResourceBudget.array(units.length,4); this.units=units; length=units.length; }
        }
        private final Store store;
        Memory(int[] units,boolean textual,boolean output) {
            super(!output,output,textual,null); store=new Store(units);
        }
        Memory(Memory source) { super(source.input,source.output,source.textual,null); store=source.store; }
        int peek(int ahead,Source.Span span) { open(span); return store.position+ahead<store.length ? store.units[store.position+ahead] : -1; }
        int take(Source.Span span) { int unit=peek(0,span); if(unit>=0)store.position++; return unit; }
        void put(int unit,Source.Span span) {
            open(span);
            if(store.position>=LIMIT)throw new Source.Error("restriction","Port output exceeds limit",span);
            if(store.position==store.units.length)store.units=Arrays.copyOf(store.units,ResourceBudget.array(Math.min(LIMIT,Math.max(32,store.units.length*2)),4));
            store.units[store.position++]=unit; store.length=Math.max(store.length,store.position);
        }
        boolean positioned() { return true; }
        long position() { return store.position; }
        Port transfer(Source.Span span) { open(span); Memory raw=new Memory(this); closed=true; return raw; }
        void position(Value value,Source.Span span) {
            java.math.BigInteger index=Primitives.integer(value,span);
            if(index.signum()<0)throw assertion("Port position must be nonnegative",span);
            if(index.compareTo(java.math.BigInteger.valueOf(store.length))>0) {
                Value condition=new Value.Condition(List.of(Conditions.simple("&i/o-invalid-position",List.of(value)),
                    Conditions.simple("&i/o-port",List.of(this))));
                throw new Source.Error("i/o","Position is beyond port data",span,condition);
            }
            store.position=index.intValue();
        }
        byte[] bytes() { byte[] data=new byte[ResourceBudget.array(store.length,1)]; for(int i=0;i<data.length;i++)data[i]=(byte)store.units[i]; return data; }
        Value extract() {
            Value result=textual ? new Value.Str(new String(store.units,0,store.length),true) : new Value.Bytes(bytes(),true);
            store.length=store.position=0; return result;
        }
    }
    private static final class Transcoded extends Port {
        private final Port binary;
        private final TextCodecs.Decoder decoder;
        private final TextCodecs.Encoder encoder;
        private final boolean sharedPosition;
        private boolean reading=true;
        Transcoded(Port binary,TextCodecs.Transcoder transcoder) {
            super(binary.input,binary.output,true,transcoder); this.binary=binary;
            sharedPosition=input&&output&&binary.positioned()&&binary.setPositioned();
            decoder=input ? new TextCodecs.Decoder(span-> {
                try { return binary.take(span); }
                catch(Source.Error failure) { throw retarget(failure,"&i/o-read",span); }
            },transcoder,sharedPosition) : null;
            encoder=output ? new TextCodecs.Encoder(transcoder) : null;
        }
        int peek(int ahead,Source.Span span) { open(span); reading=true; return decoder.peek(ahead,this,span); }
        int take(Source.Span span) { open(span); reading=true; return decoder.take(this,span); }
        @Override void consumePeekedEof() { decoder.consumePeekedEof(); }
        void put(int cp,Source.Span span) {
            open(span);
            long unread=0, position=0;
            if(sharedPosition&&reading) {
                unread=decoder.unreadBytes();
                try { position=binary.position()-unread; }
                catch(Source.Error failure) { throw retarget(failure,"&i/o-write",span); }
                encoder.atPosition(position==0,decoder.littleEndian());
            }
            byte[] data=encoder.encode(cp,this,span);
            if(data.length==0)return;
            try {
                if(sharedPosition&&reading) {
                    if(unread>0)binary.position(new Value.Int(position),span);
                    decoder.afterWrite(encoder.littleEndian()); reading=false;
                }
                for(byte octet:data)binary.put(octet&255,span);
            }
            catch(Source.Error failure) { throw retarget(failure,"&i/o-write",span); }
        }
        void close() { super.close(); binary.close(); }
        String bufferMode() { return binary.bufferMode(); }
        void flush(Source.Span span) {
            open(span);
            try { binary.flush(span); }
            catch(Source.Error failure) { throw retarget(failure,"&i/o-write",span); }
        }
        private Source.Error retarget(Source.Error failure,String kind,Source.Span span) {
            if(!failure.code.equals("i/o"))return failure;
            Source.Error result=TextCodecs.ioError(kind,this,Value.FALSE,failure.getMessage(),span);
            result.initCause(failure.getCause()==null ? failure : failure.getCause()); return result;
        }
    }
    private Ports() {}
    static Source.Error assertion(String message,Source.Span span) { return new Source.Error("assertion",message,span); }
    static Port port(Value value,Source.Span span) {
        if(!(value instanceof Port))throw assertion("Expected port",span); return (Port)value;
    }
    static Port direction(Value value,boolean input,Source.Span span) {
        Port p=port(value,span); p.open(span);
        if(input ? !p.input : !p.output)throw assertion(input ? "Expected input port" : "Expected output port",span);
        return p;
    }
    static Port channel(Value value,boolean input,boolean textual,Source.Span span) {
        Port p=direction(value,input,span);
        if(p.textual!=textual)throw assertion(textual ? "Expected textual port" : "Expected binary port",span);
        return p;
    }
    static Value.Str string(Value value,Source.Span span) {
        if(!(value instanceof Value.Str))throw assertion("Expected string",span); return (Value.Str)value;
    }
    static Value.Bytes bytevector(Value value,Source.Span span) {
        if(!(value instanceof Value.Bytes))throw assertion("Expected bytevector",span); return (Value.Bytes)value;
    }
    static void range(int start,int count,int length,Source.Span span) {
        if(start>length||count>length-start)throw assertion("Port buffer range is out of bounds",span);
    }
    static int bufferIndex(Value value,int maximum,Source.Span span) {
        java.math.BigInteger n=Primitives.integer(value,span);
        if(n.signum()<0||n.compareTo(java.math.BigInteger.valueOf(maximum))>0)
            throw assertion("Port buffer range is out of bounds",span);
        return n.intValue();
    }
    private static Memory byteInput(Value.Bytes source) {
        int[] units=new int[ResourceBudget.array(source.length(),4)]; for(int i=0;i<units.length;i++)units[i]=source.ref(i);
        return new Memory(units,false,false);
    }
    static Port converted(Port binary,Value value,Source.Span span) {
        return value==Value.FALSE ? binary : transcode(binary,TextCodecs.transcoder(value,span));
    }
    private static Port transcode(Port binary,TextCodecs.Transcoder transcoder) {
        return binary.callbacks() ? new CallbackTranscoded(binary,transcoder) : new Transcoded(binary,transcoder);
    }
    static void installStateless(Map<String,Value.Procedure> b) {
        put(b,"eof-object",0,(a,s)->Value.EOF);
        put(b,"eof-object?",1,(a,s)->Value.bool(a.get(0)==Value.EOF));
        put(b,"port?",1,(a,s)->Value.bool(a.get(0) instanceof Port));
        put(b,"input-port?",1,(a,s)->Value.bool(a.get(0) instanceof Port && ((Port)a.get(0)).input));
        put(b,"output-port?",1,(a,s)->Value.bool(a.get(0) instanceof Port && ((Port)a.get(0)).output));
        put(b,"textual-port?",1,(a,s)->Value.bool(port(a.get(0),s).textual));
        put(b,"binary-port?",1,(a,s)->Value.bool(!port(a.get(0),s).textual));
        put(b,"port-transcoder",1,(a,s)-> { Port p=port(a.get(0),s); return p.transcoder==null ? Value.FALSE : p.transcoder; });
        put(b,"buffer-mode?",1,(a,s)->Value.bool(a.get(0) instanceof Value.Sym && List.of("none","line","block").contains(((Value.Sym)a.get(0)).name)));
        put(b,"output-port-buffer-mode",1,(a,s)->new Value.Sym(direction(a.get(0),false,s).bufferMode()));
        put(b,"port-has-port-position?",1,(a,s)->Value.bool(port(a.get(0),s).positioned()));
        put(b,"open-string-input-port",1,(a,s)->new Memory(string(a.get(0),s).copyScalars(),true,false));
        b.put("open-bytevector-input-port",new Primitives.Native(1,2,(a,s)->converted(byteInput(bytevector(a.get(0),s)),a.size()==2 ? a.get(1) : Value.FALSE,s)));
        b.put("open-string-output-port",new Primitives.Multiple(0,(a,s)-> {
            Memory p=new Memory(new int[0],true,true);
            return List.of(p,new Primitives.Native(0,0,(args,span)->p.extract()));
        }));
        b.put("open-bytevector-output-port",new Primitives.Multiple(0,1,(a,s)-> {
            Memory binary=new Memory(new int[0],false,true); Port p=converted(binary,a.isEmpty() ? Value.FALSE : a.get(0),s);
            return List.of(p,new Primitives.Native(0,0,(args,span)->binary.extract()));
        }));
        put(b,"transcoded-port",2,(a,s)-> {
            Port p=port(a.get(0),s); p.open(s);
            if(p.textual)throw assertion("Expected binary port",s);
            TextCodecs.Transcoder tx=TextCodecs.transcoder(a.get(1),s);
            return transcode(p.transfer(s),tx);
        });
        CustomPorts.install(b);
        PortOperations.installStateless(b);
    }
    static void installSession(Map<String,Value.Procedure> b,Session session) {
        installSession(b, () -> session);
    }
    static void installSession(Map<String,Value.Procedure> b,java.util.function.Supplier<Session> sessionSupplier) {
        FilePorts.install(b, () -> sessionSupplier.get().files);
        StreamPorts.install(b, sessionSupplier);
        for(int i=0;i<3;i++) {
            final int slot=i;
            String name=i==0 ? "input" : i==1 ? "output" : "error";
            put(b,"current-"+name+"-port",0,(a,s)->sessionSupplier.get().currentPort(slot));
            put(b,"%set-current-"+name+"-port!",1,(a,s)-> {
                // Dynamic exit must restore the saved object even if the thunk closed it.
                Port next=port(a.get(0),s);
                if(!next.textual || (slot==0 ? !next.input : !next.output))
                    throw assertion("Expected textual "+name+" port",s);
                return sessionSupplier.get().replaceCurrentPort(slot,next);
            });
        }
        PortOperations.installSession(b, sessionSupplier);
    }
    static int character(Value value,Source.Span span) {
        if(!(value instanceof Value.Chr))throw assertion("Expected character",span); return ((Value.Chr)value).scalar;
    }
    static Value datum(Port p,Source.Span span) {
        Reader reader=new Reader("<input-port>",new Reader.Input() {
            public int peek(int ahead) { return p.peek(ahead,span); }
            public int take() { return p.take(span); }
        });
        try {
            java.util.Optional<Datum> datum=reader.readNext();
            if(datum.isPresent())return datum.get().toValue(true);
            p.consumePeekedEof();
            return Value.EOF;
        }
        catch(Source.Error failure) {
            if(!failure.code.equals("reader"))throw failure;
            Value condition=new Value.Condition(List.of(Conditions.simple("&lexical",List.of()),
                Conditions.simple("&i/o-read",List.of()),Conditions.simple("&i/o-port",List.of(p)),
                Conditions.simple("&message",List.of(new Value.Str(failure.getMessage(),false)))));
            throw new Source.Error("reader",failure.getMessage(),failure.span,condition);
        }
    }
    private static void put(Map<String,Value.Procedure>b,String name,int n,Primitives.Body body) { b.put(name,new Primitives.Native(n,n,body)); }
}
