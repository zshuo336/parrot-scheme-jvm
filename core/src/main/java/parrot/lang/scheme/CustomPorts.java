package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

final class CustomPorts extends Ports.Port {
    private static final class State {
        final List<Integer> ahead=new ArrayList<>();
        final ArrayDeque<Value> textPositions=new ArrayDeque<>();
        int head;
        boolean eof;
        BigInteger revision=BigInteger.ZERO;
        int remaining() { return ahead.size()-head; }
        List<Integer> snapshot() { return List.copyOf(ahead.subList(head,ahead.size())); }
        void clear() { ahead.clear(); head=0; eof=false; textPositions.clear(); }
        void consume() {
            if(!textPositions.isEmpty())textPositions.removeFirst();
            head++;
            if(head>=4096&&head>=ahead.size()/2) { ahead.subList(0,head).clear(); head=0; }
        }
    }
    static final class Position extends Value {
        final CustomPorts owner;
        final Value cookie;
        final List<Integer> ahead;
        final boolean eof;
        Position(CustomPorts owner,Value cookie,List<Integer> ahead,boolean eof) {
            this.owner=owner; this.cookie=cookie; this.ahead=ahead; this.eof=eof;
        }
    }
    private final String id;
    private final Value.Procedure read,write,getPosition,setPosition,close;
    private final State state;
    private CustomPorts(String id,boolean textual,Value.Procedure read,Value.Procedure write,
            Value.Procedure getPosition,Value.Procedure setPosition,Value.Procedure close,State state) {
        super(read!=null,write!=null,textual,null);
        this.id=id; this.read=read; this.write=write; this.getPosition=getPosition;
        this.setPosition=setPosition; this.close=close; this.state=state;
    }
    static void install(Map<String,Value.Procedure> bindings) {
        for(boolean textual:List.of(false,true))for(int direction=0;direction<3;direction++) {
            boolean input=direction!=1,output=direction!=0;
            String name="make-custom-"+(textual ? "textual" : "binary")+"-"+(input&&output ? "input/output" : input ? "input" : "output")+"-port";
            int arity=input&&output ? 6 : 5;
            bindings.put(name,new Primitives.Native(arity,arity,(a,s)-> {
                String id=Ports.string(a.get(0),s).text(); int i=1;
                Value.Procedure read=input ? Primitives.procedure(a.get(i++),s) : null;
                Value.Procedure write=output ? Primitives.procedure(a.get(i++),s) : null;
                return new CustomPorts(id,textual,read,write,optional(a.get(i++),s),optional(a.get(i++),s),optional(a.get(i),s),new State());
            }));
        }
    }
    private static Value.Procedure optional(Value value,Source.Span span) { return value==Value.FALSE ? null : Primitives.procedure(value,span); }
    private void changed() { state.revision=state.revision.add(BigInteger.ONE); }
    private NativeSteps.Step request(Value.Procedure callback,List<Value> args,Function<List<Value>,NativeSteps.Step> resume,Source.Span span) {
        BigInteger revision=state.revision;
        return NativeSteps.call(callback,args,values-> {
            if(!state.revision.equals(revision))throw Ports.assertion("Custom port changed during callback or continuation reentry: "+id,span);
            changed(); return resume.apply(values);
        });
    }
    private int count(List<Value> values,int maximum,Source.Span span) {
        BigInteger count=Primitives.integer(NativeSteps.single(values),span);
        if(count.signum()<0||count.compareTo(BigInteger.valueOf(maximum))>0)
            throw Ports.assertion("Custom port callback returned an invalid count: "+id,span);
        return count.intValue();
    }
    NativeSteps.Step peekStep(int offset,Source.Span span) {
        open(span);
        if(offset>=Ports.LIMIT)throw new Source.Error("restriction","Custom port lookahead exceeds limit",span);
        if(state.remaining()>offset)return NativeSteps.done(new Value.Int(state.ahead.get(state.head+offset)));
        if(state.eof)return NativeSteps.done(new Value.Int(-1));
        if(textual&&output&&getPosition!=null&&setPosition!=null)
            return request(getPosition,List.of(),values->readAhead(offset,NativeSteps.single(values),span),span);
        return readAhead(offset,null,span);
    }
    private NativeSteps.Step readAhead(int offset,Value position,Source.Span span) {
        Value buffer=textual ? new Value.Str("\u0000",true) : new Value.Bytes(new byte[1],true);
        return request(read,List.of(buffer,new Value.Int(0),new Value.Int(1)),values-> {
            open(span);
            int n=count(values,1,span);
            // A seekable duplex port can outgrow EOF. Seek back to the source
            // cookie for the lookahead instead of replaying an old EOF on seek.
            if(position!=null)state.textPositions.addLast(position);
            if(n==0) {
                state.eof=true;
                return NativeSteps.done(new Value.Int(-1));
            }
            state.ahead.add(textual ? ((Value.Str)buffer).ref(0) : ((Value.Bytes)buffer).ref(0));
            return NativeSteps.defer(()->peekStep(offset,span));
        },span);
    }
    NativeSteps.Step takeStep(Source.Span span) {
        return peekStep(0,span).then(value-> {
            open(span); if(((Value.Int)value).value.signum()>=0) { state.consume(); changed(); }
            else consumePeekedEof();
            return NativeSteps.done(value);
        });
    }
    @Override void consumePeekedEof() {
        if(state.eof && !state.textPositions.isEmpty())state.textPositions.removeFirst();
        state.eof=false;
        changed();
    }
    NativeSteps.Step putStep(int unit,Source.Span span) {
        open(span);
        if(needsRewind())return rewindForWrite(span).then(ignored->putStep(unit,span));
        Value buffer=textual ? new Value.Str(new String(Character.toChars(unit)),true) : new Value.Bytes(new byte[]{(byte)unit},true);
        return request(write,List.of(buffer,new Value.Int(0),new Value.Int(1)),values-> {
            open(span); int count=count(values,1,span);
            return count==1 ? NativeSteps.done(Value.UNSPECIFIED) : NativeSteps.defer(()->putStep(unit,span));
        },span);
    }
    NativeSteps.Step writeBuffer(Value buffer,int start,int count,Source.Span span) {
        open(span);
        if(count==0)return NativeSteps.done(Value.UNSPECIFIED);
        if(needsRewind())return rewindForWrite(span).then(ignored->writeBuffer(buffer,start,count,span));
        int requested=Math.min(count,1024);
        return request(write,List.of(buffer,new Value.Int(start),new Value.Int(requested)),values-> {
            open(span); int written=count(values,requested,span);
            return NativeSteps.defer(()->writeBuffer(buffer,start+written,count-written,span));
        },span);
    }
    NativeSteps.Step readBuffer(int count,Source.Span span) {
        open(span); int requested=Math.min(count,1024);
        if(state.remaining()>0) {
            int n=Math.min(requested,state.remaining()); Value result=buffer(n);
            for(int i=0;i<n;i++) { set(result,i,state.ahead.get(state.head)); state.consume(); }
            changed(); return NativeSteps.done(result);
        }
        if(state.eof) { consumePeekedEof(); return NativeSteps.done(Value.EOF); }
        Value buffer=buffer(requested);
        return request(read,List.of(buffer,new Value.Int(0),new Value.Int(requested)),values-> {
            open(span); int n=count(values,requested,span);
            if(n==0)return NativeSteps.done(Value.EOF);
            if(n==requested)return NativeSteps.done(buffer);
            if(textual) {
                String text=((Value.Str)buffer).text();
                return NativeSteps.done(new Value.Str(text.substring(0,text.offsetByCodePoints(0,n)),true));
            }
            return NativeSteps.done(new Value.Bytes(java.util.Arrays.copyOf(TextCodecs.bytes((Value.Bytes)buffer),n),true));
        },span);
    }
    private Value buffer(int count) {
        return textual ? new Value.Str("\u0000".repeat(count),true) : new Value.Bytes(new byte[count],true);
    }
    private void set(Value buffer,int index,int unit) {
        if(textual)((Value.Str)buffer).set(index,unit); else ((Value.Bytes)buffer).set(index,unit);
    }
    boolean positioned() { return getPosition!=null; }
    boolean callbacks() { return true; }
    boolean setPositioned() { return setPosition!=null; }
    private boolean needsRewind() {
        return getPosition!=null && setPosition!=null && (state.remaining()>0 || !state.textPositions.isEmpty());
    }
    private NativeSteps.Step rewindForWrite(Source.Span span) {
        return positionStep(span).then(position->positionStep(position,span));
    }
    NativeSteps.Step positionStep(Source.Span span) {
        open(span);
        if(!state.textPositions.isEmpty())
            return NativeSteps.done(new Position(this,state.textPositions.getFirst(),List.of(),false));
        return request(getPosition,List.of(),values-> {
            open(span); Value cookie=NativeSteps.single(values);
            if(textual)return NativeSteps.done(new Position(this,cookie,state.snapshot(),state.eof));
            BigInteger position=Primitives.integer(cookie,span).subtract(BigInteger.valueOf(state.remaining()));
            if(position.signum()<0)throw Ports.assertion("Custom port returned an invalid position: "+id,span);
            return NativeSteps.done(new Value.Int(position));
        },span);
    }
    NativeSteps.Step positionStep(Value value,Source.Span span) {
        open(span); Value cookie=value; List<Integer> ahead=List.of();
        if(textual&&value instanceof Position) {
            Position position=(Position)value;
            if(position.owner!=this)throw Ports.assertion("Position belongs to another custom port",span);
            cookie=position.cookie; ahead=position.ahead;
        } else if(!textual&&Primitives.integer(value,span).signum()<0)throw Ports.assertion("Position must be nonnegative",span);
        List<Integer> restored=ahead;
        boolean restoredEof=textual && value instanceof Position && ((Position)value).eof;
        return request(setPosition,List.of(cookie),ignored-> {
            open(span); state.clear(); state.ahead.addAll(restored); state.eof=restoredEof;
            return NativeSteps.done(Value.UNSPECIFIED);
        },span);
    }
    NativeSteps.Step closeStep(Source.Span span) {
        if(closed)return NativeSteps.done(Value.UNSPECIFIED);
        closed=true; state.clear(); changed();
        return close==null ? NativeSteps.done(Value.UNSPECIFIED) : request(close,List.of(),ignored->NativeSteps.done(Value.UNSPECIFIED),span);
    }
    Ports.Port transfer(Source.Span span) {
        open(span); closed=true; changed();
        return new CustomPorts(id,textual,read,write,getPosition,setPosition,close,state);
    }
    int peek(int ahead,Source.Span span) { throw Ports.assertion("Custom I/O requires the VM callback dispatcher",span); }
    int take(Source.Span span) { return peek(0,span); }
    void put(int unit,Source.Span span) { throw Ports.assertion("Custom I/O requires the VM callback dispatcher",span); }
}
