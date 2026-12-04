package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.Deque;
import static parrot.lang.scheme.NativeSteps.*;

/** Feeds the shared incremental codec only after each VM callback has returned. */
final class CallbackTranscoded extends Ports.Port {
    private static final class NeedByte extends RuntimeException {
        NeedByte() { super(null,null,false,false); }
    }
    private final Ports.Port binary;
    private final TextCodecs.Decoder decoder;
    private final TextCodecs.Encoder encoder;
    private final boolean sharedPosition;
    private final Deque<Integer> bytes=new ArrayDeque<>();
    private boolean eof, reading=true;
    private BigInteger revision=BigInteger.ZERO;
    CallbackTranscoded(Ports.Port binary,TextCodecs.Transcoder transcoder) {
        super(binary.input,binary.output,true,transcoder); this.binary=binary;
        sharedPosition=input&&output&&binary.positioned()&&binary.setPositioned();
        decoder=input ? new TextCodecs.Decoder(span-> {
            if(!bytes.isEmpty())return bytes.removeFirst();
            if(eof) { eof=false; return -1; }
            throw new NeedByte();
        },transcoder,sharedPosition) : null;
        encoder=output ? new TextCodecs.Encoder(transcoder) : null;
    }
    boolean callbacks() { return true; }
    @Override void consumePeekedEof() { decoder.consumePeekedEof(); changed(); }
    private void changed() { revision=revision.add(BigInteger.ONE); }
    Step peekStep(int ahead,Source.Span span) {
        open(span); reading=true;
        try { return done(new Value.Int(decoder.peek(ahead,this,span))); }
        catch(NeedByte missing) {
            BigInteger expected=revision;
            return binary.takeStep(span,this).then(value-> {
                open(span);
                if(!expected.equals(revision))throw Ports.assertion("Transcoded port changed during callback",span);
                changed(); int unit=((Value.Int)value).intValueExact();
                if(unit<0)eof=true; else bytes.addLast(unit);
                return defer(()->peekStep(ahead,span));
            });
        }
    }
    Step takeStep(Source.Span span) {
        return peekStep(0,span).then(value-> { open(span); decoder.take(this,span); changed(); return done(value); });
    }
    Step putStep(int unit,Source.Span span) {
        open(span); changed();
        if(!sharedPosition||!reading)return write(encoder.encode(unit,this,span),0,span);
        BigInteger expected=revision;
        return binary.positionStep(span).then(cookie-> {
            checkRevision(expected,span);
            long unread=decoder.unreadBytes()+bytes.size();
            BigInteger position=Primitives.integer(cookie,span).subtract(BigInteger.valueOf(unread));
            encoder.atPosition(position.signum()==0,decoder.littleEndian());
            byte[] encoded=encoder.encode(unit,this,span);
            if(encoded.length==0)return done(Value.UNSPECIFIED);
            Step seek=unread==0 ? done(Value.UNSPECIFIED) : binary.positionStep(new Value.Int(position),span);
            return seek.then(ignored-> {
                checkRevision(expected,span);
                bytes.clear(); eof=false; decoder.afterWrite(encoder.littleEndian()); reading=false;
                return write(encoded,0,span);
            });
        });
    }
    private void checkRevision(BigInteger expected,Source.Span span) {
        open(span);
        if(!expected.equals(revision))throw Ports.assertion("Transcoded port changed during callback",span);
    }
    private Step write(byte[] encoded,int offset,Source.Span span) {
        open(span);
        if(offset==encoded.length)return done(Value.UNSPECIFIED);
        BigInteger expected=revision;
        return binary.putStep(encoded[offset]&255,span,this).then(ignored-> {
            open(span);
            if(!expected.equals(revision))throw Ports.assertion("Transcoded port changed during callback",span);
            changed(); return defer(()->write(encoded,offset+1,span));
        });
    }
    Step flushStep(Source.Span span) { open(span); return binary.flushStep(span,this); }
    Step closeStep(Source.Span span) {
        if(closed)return done(Value.UNSPECIFIED);
        closed=true; changed(); bytes.clear(); return binary.closeStep(span);
    }
    int peek(int ahead,Source.Span span) { throw Ports.assertion("Custom I/O requires the VM callback dispatcher",span); }
    int take(Source.Span span) { return peek(0,span); }
    void put(int unit,Source.Span span) { throw Ports.assertion("Custom I/O requires the VM callback dispatcher",span); }
}
