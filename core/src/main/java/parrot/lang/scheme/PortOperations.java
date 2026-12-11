package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static parrot.lang.scheme.NativeSteps.*;
import static parrot.lang.scheme.Ports.*;

/** Public port operations yield at callback boundaries and bounded loop steps. */
final class PortOperations {
    private PortOperations() {}
    private static int unit(Value value) { return ((Value.Int)value).intValueExact(); }
    private static void put(Map<String,Value.Procedure> b,String name,int min,int max,Body body) { b.put(name,new Procedure(min,max,body)); }
    static void installStateless(Map<String,Value.Procedure> b) {
        put(b,"close-port",1,1,(a,s)->port(a.get(0),s).closeStep(s));
        for(boolean input:List.of(true,false))put(b,input ? "close-input-port" : "close-output-port",1,1,(a,s)-> {
            Port p=port(a.get(0),s);
            if(input ? !p.input : !p.output)throw assertion("Wrong port direction",s);
            return p.closeStep(s);
        });
        put(b,"flush-output-port",1,1,(a,s)->direction(a.get(0),false,s).flushStep(s));
        b.put("port-has-set-port-position!?",new Primitives.Native(1,1,(a,s)->Value.bool(port(a.get(0),s).setPositioned())));
        put(b,"port-position",1,1,(a,s)-> {
            Port p=port(a.get(0),s); p.open(s);
            if(!p.positioned())throw assertion("Port does not support positions",s); return p.positionStep(s);
        });
        put(b,"set-port-position!",2,2,(a,s)-> {
            Port p=port(a.get(0),s); p.open(s);
            if(!p.setPositioned())throw assertion("Port does not support setting positions",s); return p.positionStep(a.get(1),s);
        });
        put(b,"port-eof?",1,1,(a,s)->direction(a.get(0),true,s).peekStep(0,s).then(v->done(Value.bool(unit(v)<0))));
        for(boolean textual:List.of(true,false)) {
            for(boolean look:List.of(true,false))put(b,textual ? look ? "lookahead-char" : "get-char" : look ? "lookahead-u8" : "get-u8",1,1,(a,s)-> {
                Port p=channel(a.get(0),true,textual,s);
                return (look ? p.peekStep(0,s) : p.takeStep(s)).then(v->done(unit(v)<0 ? Value.EOF : textual ? new Value.Chr(unit(v)) : v));
            });
            String prefix=textual ? "get-string" : "get-bytevector";
            put(b,prefix+"-n",2,2,(a,s)-> {
                Port p=channel(a.get(0),true,textual,s);
                BigInteger count=Primitives.integer(a.get(1),s);
                if(count.signum()<0)throw assertion("Read count must be nonnegative",s);
                if(count.compareTo(BigInteger.valueOf(LIMIT))>0)return readToEof(p,s);
                return read(p,count.intValue(),new ArrayList<>(),s);
            });
            put(b,prefix+"-all",1,1,(a,s)->readToEof(channel(a.get(0),true,textual,s),s));
            put(b,prefix+"-n!",4,4,(a,s)-> {
                Port p=channel(a.get(0),true,textual,s); Value target=a.get(1);
                int length;
                if(textual) { Value.Str text=string(target,s); length=text.length(); if(!text.mutable)throw assertion("Expected mutable string",s); }
                else { Value.Bytes bytes=bytevector(target,s); length=bytes.length(); if(!bytes.mutable)throw assertion("Expected mutable bytevector",s); }
                int start=bufferIndex(a.get(2),length,s),count=bufferIndex(a.get(3),length-start,s);
                return readInto(p,target,start,count,0,s);
            });
            put(b,textual ? "put-string" : "put-bytevector",2,4,(a,s)-> {
                Port p=channel(a.get(0),false,textual,s); Value value=a.get(1);
                int length=textual ? string(value,s).length() : bytevector(value,s).length();
                int start=a.size()>2 ? bufferIndex(a.get(2),length,s) : 0;
                int count=a.size()>3 ? bufferIndex(a.get(3),length-start,s) : length-start;
                return write(p,value,start,start+count,s);
            });
        }
        put(b,"get-bytevector-some",1,1,(a,s)->read(channel(a.get(0),true,false,s),1,new ArrayList<>(),s));
        put(b,"get-line",1,1,(a,s)->line(channel(a.get(0),true,true,s),new StringBuilder(),0,s));
        put(b,"get-datum",1,1,(a,s)->datum(channel(a.get(0),true,true,s),s));
        put(b,"put-u8",2,2,(a,s)-> {
            Port p=channel(a.get(0),false,false,s);
            java.math.BigInteger n=Primitives.integer(a.get(1),s);
            if(n.signum()<0||n.compareTo(java.math.BigInteger.valueOf(255))>0)throw assertion("Expected octet",s);
            return p.putStep(n.intValue(),s);
        });
        put(b,"put-char",2,2,(a,s)->channel(a.get(0),false,true,s).putStep(character(a.get(1),s),s));
        put(b,"put-datum",2,2,(a,s)->render(channel(a.get(0),false,true,s),a.get(1),false,s));
    }
    static void installSession(Map<String,Value.Procedure> b,Ports.Session session) {
        installSession(b, () -> session);
    }
    static void installSession(Map<String,Value.Procedure> b,java.util.function.Supplier<Ports.Session> sessionSupplier) {
        for(boolean display:List.of(true,false))put(b,display ? "display" : "write",1,2,(a,s)->render(channel(a.size()==2 ? a.get(1) : sessionSupplier.get().currentPort(1),false,true,s),a.get(0),display,s));
        put(b,"newline",0,1,(a,s)->channel(a.isEmpty() ? sessionSupplier.get().currentPort(1) : a.get(0),false,true,s).putStep('\n',s));
        put(b,"write-char",1,2,(a,s)->channel(a.size()==2 ? a.get(1) : sessionSupplier.get().currentPort(1),false,true,s).putStep(character(a.get(0),s),s));
        for(boolean look:List.of(true,false))put(b,look ? "peek-char" : "read-char",0,1,(a,s)-> {
            Port p=channel(a.isEmpty() ? sessionSupplier.get().currentPort(0) : a.get(0),true,true,s);
            return (look ? p.peekStep(0,s) : p.takeStep(s)).then(v->done(unit(v)<0 ? Value.EOF : new Value.Chr(unit(v))));
        });
        put(b,"read",0,1,(a,s)->datum(channel(a.isEmpty() ? sessionSupplier.get().currentPort(0) : a.get(0),true,true,s),s));
    }
    private static Step render(Port p,Value value,boolean display,Source.Span span) {
        String rendered;
        try {
            rendered = Printer.render(value, display);
        } catch (Printer.LimitExceeded limit) {
            throw new Source.Error("restriction", limit.getMessage(), span);
        }
        Value.Str text = new Value.Str(rendered, false);
        return write(p, text, 0, text.length(), span);
    }
    private static Step write(Port p,Value source,int offset,int end,Source.Span span) {
        if(offset==end)return done(Value.UNSPECIFIED);
        if(p instanceof CustomPorts)return ((CustomPorts)p).writeBuffer(source,offset,end-offset,span);
        int cp=p.textual ? ((Value.Str)source).ref(offset) : ((Value.Bytes)source).ref(offset);
        return p.putStep(cp,span).then(ignored->defer(()->write(p,source,offset+1,end,span)));
    }
    private static Step readToEof(Port p,Source.Span span) {
        List<Integer> units=new ArrayList<>();
        return read(p,LIMIT,units,span).then(result-> {
            if(units.size()<LIMIT)return done(result);
            return p.peekStep(0,span).then(v-> {
                if(unit(v)>=0)throw new Source.Error("restriction","Port read exceeds limit",span);
                p.consumePeekedEof();
                return done(result);
            });
        });
    }
    private static Step read(Port p,int count,List<Integer> units,Source.Span span) {
        if(units.size()==count)return done(collected(p,units));
        if(p instanceof CustomPorts)return ((CustomPorts)p).readBuffer(count-units.size(),span).then(chunk-> {
            if(chunk==Value.EOF)return done(units.isEmpty() ? Value.EOF : collected(p,units));
            int length=p.textual ? ((Value.Str)chunk).length() : ((Value.Bytes)chunk).length();
            for(int i=0;i<length;i++)units.add(p.textual ? ((Value.Str)chunk).ref(i) : ((Value.Bytes)chunk).ref(i));
            return defer(()->read(p,count,units,span));
        });
        return p.takeStep(span).then(v-> {
            if(unit(v)<0)return done(units.isEmpty() ? Value.EOF : collected(p,units));
            units.add(unit(v)); return defer(()->read(p,count,units,span));
        });
    }
    private static Value collected(Port p,List<Integer> units) {
        if(p.textual) { int[] scalars=units.stream().mapToInt(Integer::intValue).toArray(); return new Value.Str(new String(scalars,0,scalars.length),true); }
        byte[] bytes=new byte[units.size()]; for(int i=0;i<bytes.length;i++)bytes[i]=(byte)(int)units.get(i); return new Value.Bytes(bytes,true);
    }
    private static Step readInto(Port p,Value target,int start,int count,int n,Source.Span span) {
        if(n==count)return done(new Value.Int(n));
        if(p instanceof CustomPorts)return ((CustomPorts)p).readBuffer(count-n,span).then(chunk-> {
            if(chunk==Value.EOF)return done(n==0 ? Value.EOF : new Value.Int(n));
            int length=p.textual ? ((Value.Str)chunk).length() : ((Value.Bytes)chunk).length();
            for(int i=0;i<length;i++) {
                if(p.textual)((Value.Str)target).set(start+n+i,((Value.Str)chunk).ref(i));
                else ((Value.Bytes)target).set(start+n+i,((Value.Bytes)chunk).ref(i));
            }
            return defer(()->readInto(p,target,start,count,n+length,span));
        });
        return p.takeStep(span).then(v-> {
            if(unit(v)<0)return done(n==0 ? Value.EOF : new Value.Int(n));
            if(p.textual)((Value.Str)target).set(start+n,unit(v)); else ((Value.Bytes)target).set(start+n,unit(v));
            return defer(()->readInto(p,target,start,count,n+1,span));
        });
    }
    private static Step line(Port p,StringBuilder text,int length,Source.Span span) {
        return p.takeStep(span).then(v-> {
            int cp=unit(v);
            if(cp<0)return done(length==0 ? Value.EOF : new Value.Str(text.toString(),true));
            if(cp=='\n')return done(new Value.Str(text.toString(),true));
            if(length>=LIMIT)throw new Source.Error("restriction","Line exceeds limit",span);
            text.appendCodePoint(cp); return defer(()->line(p,text,length+1,span));
        });
    }
    private static Step datum(Port p,Source.Span span) {
        return p.callbacks() ? new CallbackDatumReader(p,span).next() : done(Ports.datum(p,span));
    }
}
