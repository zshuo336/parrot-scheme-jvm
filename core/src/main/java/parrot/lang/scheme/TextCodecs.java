package parrot.lang.scheme;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

final class TextCodecs {
    static final class Codec extends Value {
        final Charset charset;
        Codec(Charset charset) { this.charset = charset; }
    }
    static final class Transcoder extends Value {
        final Codec codec;
        final String eol, errors;
        Transcoder(Codec codec,String eol,String errors) { this.codec=codec; this.eol=eol; this.errors=errors; }
    }
    static final Codec LATIN1 = new Codec(StandardCharsets.ISO_8859_1);
    static final Codec UTF8 = new Codec(StandardCharsets.UTF_8);
    static final Codec UTF16 = new Codec(StandardCharsets.UTF_16);
    static final Transcoder NATIVE = new Transcoder(UTF8,nativeEol(System.lineSeparator()),"replace");
    private TextCodecs() {}

    private static String nativeEol(String separator) {
        switch (separator) {
            case "\r\n": return "crlf";
            case "\r": return "cr";
            case "\u0085": return "nel";
            case "\r\u0085": return "crnel";
            case "\u2028": return "ls";
            default: return "lf";
        }
    }

    static Source.Error ioError(String kind,Value port,Value detail,String message,Source.Span span) {
        List<Value> fields = kind.equals("&i/o-encoding") ? List.of(port,detail) : List.of(port);
        List<Records.Instance> components=new java.util.ArrayList<>();
        if(kind.equals("&i/o-write")||kind.equals("&i/o-read")) {
            components.add(Conditions.simple(kind,List.of())); components.add(Conditions.simple("&i/o-port",List.of(port)));
        } else components.add(Conditions.simple(kind,fields));
        components.add(Conditions.simple("&message",List.of(new Value.Str(message,false))));
        Value condition = new Value.Condition(components);
        return new Source.Error("i/o",message,span,condition);
    }
    static Transcoder transcoder(Value value,Source.Span span) {
        if (!(value instanceof Transcoder)) throw new Source.Error("assertion","Expected transcoder",span);
        return (Transcoder)value;
    }
    private static String option(Value value,List<String> options,Source.Span span) {
        if (!(value instanceof Value.Sym) || !options.contains(((Value.Sym)value).name))
            throw new Source.Error("assertion","Invalid transcoder option",span);
        return ((Value.Sym)value).name;
    }
    static void install(Map<String,Value.Procedure> b) {
        put(b,"latin-1-codec",0,(a,s)->LATIN1); put(b,"utf-8-codec",0,(a,s)->UTF8); put(b,"utf-16-codec",0,(a,s)->UTF16);
        put(b,"native-transcoder",0,(a,s)->NATIVE); put(b,"native-eol-style",0,(a,s)->new Value.Sym(NATIVE.eol));
        b.put("make-transcoder",new Primitives.Native(1,3,(a,s)-> {
            if (!(a.get(0) instanceof Codec)) throw new Source.Error("assertion","Expected codec",s);
            String eol = a.size()>1 ? option(a.get(1),List.of("none","lf","cr","crlf","nel","crnel","ls"),s) : NATIVE.eol;
            String errors = a.size()>2 ? option(a.get(2),List.of("ignore","raise","replace"),s) : "replace";
            return new Transcoder((Codec)a.get(0),eol,errors);
        }));
        put(b,"transcoder-codec",1,(a,s)->transcoder(a.get(0),s).codec);
        put(b,"transcoder-eol-style",1,(a,s)->new Value.Sym(transcoder(a.get(0),s).eol));
        put(b,"transcoder-error-handling-mode",1,(a,s)->new Value.Sym(transcoder(a.get(0),s).errors));
        put(b,"bytevector->string",2,(a,s)-> {
            if (!(a.get(0) instanceof Value.Bytes)) throw new Source.Error("assertion","Expected bytevector",s);
            Decoder decoder = new Decoder(bytes((Value.Bytes)a.get(0)),transcoder(a.get(1),s));
            StringBuilder result = new StringBuilder(); int cp;
            while ((cp=decoder.take(Value.FALSE,s))>=0) result.appendCodePoint(cp);
            return new Value.Str(result.toString(),true);
        });
        put(b,"string->bytevector",2,(a,s)-> {
            if (!(a.get(0) instanceof Value.Str)) throw new Source.Error("assertion","Expected string",s);
            Encoder encoder = new Encoder(transcoder(a.get(1),s)); java.io.ByteArrayOutputStream result = new java.io.ByteArrayOutputStream();
            Value.Str text = (Value.Str)a.get(0);
            for (int i=0;i<text.length();i++) { byte[] next=encoder.encode(text.ref(i),Value.FALSE,s); result.write(next,0,next.length); }
            if(result.size()>Ports.LIMIT)throw new Source.Error("restriction","Encoded bytevector exceeds limit",s);
            return new Value.Bytes(result.toByteArray(),true);
        });
    }
    static byte[] bytes(Value.Bytes source) {
        byte[] data=new byte[ResourceBudget.array(source.length(),1)]; for(int i=0;i<data.length;i++) data[i]=(byte)source.ref(i); return data;
    }
    interface ByteSource { int take(Source.Span span); }
    static final class Decoder {
        private final ByteSource source;
        private final int[] bytes=new int[4];
        private final Transcoder transcoder;
        private final Deque<Integer> decoded = new ArrayDeque<>(), normalized = new ArrayDeque<>();
        private final Deque<Long> characterEnds;
        private long consumedBytes, deliveredBytes, crEnd;
        private Source.Error pendingFailure;
        private int buffered;
        private boolean done, end, first=true, pendingCr, little;
        Decoder(byte[] bytes,Transcoder transcoder) {
            this(new ByteSource() {
                private int position;
                public int take(Source.Span span) { return position<bytes.length ? bytes[position++]&255 : -1; }
            },transcoder,false);
        }
        Decoder(ByteSource source,Transcoder transcoder,boolean seekableDuplex) {
            this.source=source; this.transcoder=transcoder;
            characterEnds=seekableDuplex ? new ArrayDeque<>() : null;
        }
        long unreadBytes() { return consumedBytes+buffered-deliveredBytes; }
        boolean littleEndian() { return little; }
        void consumePeekedEof() {
            end=false;
            done=false;
            if(characterEnds!=null)deliveredBytes=consumedBytes;
        }
        void afterWrite(boolean littleEndian) {
            buffered=0; decoded.clear(); normalized.clear(); characterEnds.clear();
            consumedBytes=0; deliveredBytes=0; pendingFailure=null;
            first=false; little=littleEndian; pendingCr=false; done=false; end=false;
        }
        private int octet(int index,Source.Span span) {
            while(buffered<=index && !end) {
                RuntimeChecks.check();
                int next=source.take(span);
                if(next<0)end=true; else bytes[buffered++]=next;
            }
            return index<buffered ? bytes[index] : -1;
        }
        private void consume(int count) {
            if(characterEnds!=null)consumedBytes+=count;
            buffered-=count;
            System.arraycopy(bytes,count,bytes,0,buffered);
        }
        private int malformed(int count) { consume(count); return -2; }
        private int scalar(Source.Span span) {
            int a=octet(0,span);
            if(a<0)return -1;
            if(transcoder.codec==LATIN1) { consume(1); return a; }
            if(transcoder.codec==UTF16) {
                int b=octet(1,span);
                if(b<0)return malformed(1);
                if(first) {
                    first=false;
                    if(a==0xfe&&b==0xff || a==0xff&&b==0xfe) {
                        little=a==0xff; consume(2); return scalar(span);
                    }
                }
                int unit=little ? b<<8|a : a<<8|b;
                if(unit>=0xdc00&&unit<=0xdfff)return malformed(2);
                if(unit<0xd800||unit>0xdbff) { consume(2); return unit; }
                int c=octet(2,span),d=octet(3,span);
                if(c<0||d<0)return malformed(2);
                int low=little ? d<<8|c : c<<8|d;
                if(low<0xdc00||low>0xdfff)return malformed(2);
                consume(4); return Character.toCodePoint((char)unit,(char)low);
            }
            if(a<0x80) { consume(1); return a; }
            int length=a>=0xc2&&a<=0xdf ? 2 : a>=0xe0&&a<=0xef ? 3 : a>=0xf0&&a<=0xf4 ? 4 : 0;
            if(length==0)return malformed(1);
            int cp=a & (length==2 ? 0x1f : length==3 ? 0x0f : 7);
            for(int i=1;i<length;i++) {
                int next=octet(i,span);
                // Consume the maximal valid prefix of an ill-formed UTF-8 subsequence.
                if(next<0 || next<0x80 || next>0xbf || i==1 &&
                        (a==0xe0&&next<0xa0 || a==0xed&&next>0x9f || a==0xf0&&next<0x90 || a==0xf4&&next>0x8f))
                    return malformed(i);
                cp=cp<<6 | next&0x3f;
            }
            consume(length); return cp;
        }
        private int raw(Value port,Source.Span span,boolean consume) {
            while (decoded.isEmpty() && !done) {
                RuntimeChecks.check();
                int cp=scalar(span);
                if(cp==-1) { done=true; break; }
                if(cp==-2) {
                    first=false;
                    if (transcoder.errors.equals("raise")) throw ioError("&i/o-decoding",port,Value.FALSE,"Invalid encoded input",span);
                    if (transcoder.errors.equals("replace"))decoded.add(0xfffd);
                } else {
                    if(!(first&&cp==0xfeff&&transcoder.codec==UTF8))decoded.add(cp);
                    first=false;
                }
            }
            if(decoded.isEmpty()) return -1;
            return consume ? decoded.removeFirst() : decoded.peekFirst();
        }
        int peek(int ahead,Value port,Source.Span span) {
            while(normalized.size()<=ahead) {
                RuntimeChecks.check();
                if(pendingFailure!=null) {
                    Source.Error failure=pendingFailure; pendingFailure=null;
                    if(characterEnds!=null&&normalized.isEmpty())deliveredBytes=consumedBytes;
                    throw failure;
                }
                int cp;
                try { cp=pendingCr ? '\r' : raw(port,span,true); }
                catch(Source.Error failure) {
                    if(characterEnds!=null&&normalized.isEmpty()&&failure.code.equals("i/o"))deliveredBytes=consumedBytes;
                    throw failure;
                }
                if(cp<0)return -1;
                long charEnd=consumedBytes;
                if(!transcoder.eol.equals("none")) {
                    if(cp=='\r') {
                        if(!pendingCr)crEnd=charEnd;
                        pendingCr=true; charEnd=crEnd;
                        try {
                            int next=raw(port,span,false);
                            if(next=='\n'||next==0x85) { raw(port,span,true); charEnd=consumedBytes; }
                        }
                        catch(Source.Error failure) { if(!failure.code.equals("i/o"))throw failure; pendingFailure=failure; }
                        pendingCr=false;
                        cp='\n';
                    }
                    else if(cp==0x85||cp==0x2028)cp='\n';
                }
                normalized.add(cp);
                if(characterEnds!=null)characterEnds.addLast(charEnd);
            }
            int i=0; for(int cp:normalized) if(i++==ahead)return cp;
            throw new IllegalStateException("Missing decoded scalar");
        }
        int take(Value port,Source.Span span) {
            int cp=peek(0,port,span);
            if(cp>=0) {
                normalized.removeFirst();
                if(characterEnds!=null)deliveredBytes=characterEnds.removeFirst();
            } else consumePeekedEof();
            return cp;
        }
    }
    static final class Encoder {
        private final Transcoder transcoder;
        private boolean first=true, little;
        Encoder(Transcoder transcoder) { this.transcoder=transcoder; }
        void atPosition(boolean atStart,boolean littleEndian) { first=atStart; little=littleEndian; }
        boolean littleEndian() { return little; }
        byte[] encode(int cp,Value port,Source.Span span) {
            String text=new String(Character.toChars(cp));
            if(cp=='\n') switch(transcoder.eol) {
                case "cr":text="\r";break; case "crlf":text="\r\n";break;case "nel":text="\u0085";break;
                case "crnel":text="\r\u0085";break;case "ls":text="\u2028";break;default:break;
            }
            // The two multi-character EOL sequences (CRLF and CRNEL) both fit in Latin-1.
            if(transcoder.codec==LATIN1 && text.codePointAt(0)>255) {
                if(transcoder.errors.equals("raise"))throw ioError("&i/o-encoding",port,new Value.Chr(cp),"Character cannot be encoded",span);
                if(transcoder.errors.equals("ignore"))return new byte[0];
                text="?";
            }
            if(transcoder.codec==UTF16) {
                if(first)text="\ufeff"+text;
                first=false; return text.getBytes(little ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE);
            }
            first=false; return text.getBytes(transcoder.codec.charset);
        }
    }
    private static void put(Map<String,Value.Procedure>b,String name,int n,Primitives.Body body) { b.put(name,new Primitives.Native(n,n,body)); }
}
