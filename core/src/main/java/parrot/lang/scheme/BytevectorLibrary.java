package parrot.lang.scheme;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class BytevectorLibrary {
    private BytevectorLibrary() {}
    private static Value.Bytes bytes(Value value, Source.Span span) {
        if (!(value instanceof Value.Bytes)) throw new Source.Error("type", "Expected bytevector", span);
        return (Value.Bytes) value;
    }
    private static Value.Str string(Value value, Source.Span span) {
        if (!(value instanceof Value.Str)) throw new Source.Error("type", "Expected string", span);
        return (Value.Str) value;
    }
    private static boolean little(Value value, Source.Span span) {
        if (!(value instanceof Value.Sym)) throw new Source.Error("type", "Expected endianness symbol", span);
        String name = ((Value.Sym) value).name;
        if (!name.equals("little") && !name.equals("big")) throw new Source.Error("assertion", "Unknown endianness", span);
        return name.equals("little");
    }
    private static void range(Value.Bytes bytes, int offset, int count, Source.Span span) {
        if (offset > bytes.length() || count > bytes.length() - offset) throw new Source.Error("range", "Bytevector range outside bounds", span);
    }
    private static int size(Value value, Source.Span span) {
        BigInteger width = Primitives.integer(value, span);
        if (width.signum() <= 0) throw new Source.Error("assertion", "Integer field size must be positive", span);
        // Any wider field exceeds every Java byte array. Empty list conversions still accept it.
        return width.bitLength() > 31 ? Integer.MAX_VALUE : width.intValue();
    }
    private static BigInteger read(Value.Bytes source, int offset, int count, boolean little, boolean signed, Source.Span span) {
        range(source, offset, count, span);
        int index = little ? offset + count - 1 : offset;
        int step = little ? -1 : 1;
        boolean negative = signed && source.ref(index) >= 128;
        int padding = negative ? 255 : 0;
        while (count > 1 && source.ref(index) == padding) {
            index += step;
            count--;
        }
        if (count > Primitives.exactBitLimit() / 8)
            throw new Source.Error("restriction", "Exact number size limit exceeded", span);
        int first = negative ? 1 : 0;
        byte[] data = new byte[ResourceBudget.array(first + count, 1)];
        if (negative) data[0] = (byte) 255;
        for (int i = first; i < data.length; i++, index += step)
            data[i] = (byte) source.ref(index);
        return negative ? new BigInteger(data) : new BigInteger(1, data);
    }
    private static void write(Value.Bytes dest, int offset, int count, boolean little, boolean signed, BigInteger number, Source.Span span) {
        range(dest, offset, count, span);
        long bits = 8L * count;
        if (signed ? number.bitLength() >= bits : number.signum() < 0 || number.bitLength() > bits)
            throw new Source.Error("assertion", "Integer outside bytevector field range", span);
        if (!dest.mutable) throw new Source.Error("assertion", "Cannot mutate literal bytevector", span);
        ResourceBudget.array(number.bitLength() / 8 + 1, 1);
        dest.setIntegerField(offset, count, little, number.toByteArray());
    }
    private static byte[] copy(Value.Bytes value) {
        byte[] result = new byte[ResourceBudget.array(value.length(),1)]; for (int i = 0; i < result.length; i++) result[i] = (byte) value.ref(i); return result;
    }
    static void install(Map<String, Value.Procedure> bindings) {
        boolean nativeLittle = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
        bindings.put("native-endianness", new Primitives.Native(0, 0, (a,s) -> new Value.Sym(nativeLittle ? "little" : "big")));
        bindings.put("bytevector-fill!", new Primitives.Native(2, 2, (a,s) -> {
            Value.Bytes target = bytes(a.get(0), s); BigInteger fill = Primitives.integer(a.get(1),s);
            if (fill.compareTo(BigInteger.valueOf(-128)) < 0 || fill.compareTo(BigInteger.valueOf(255)) > 0)
                throw new Source.Error("assertion", "Invalid byte fill", s);
            if (!target.mutable) throw new Source.Error("assertion", "Cannot mutate literal bytevector", s);
            for (int i = 0; i < target.length(); i++) target.set(i, fill.intValue() & 255); return Value.UNSPECIFIED;
        }));
        bindings.put("bytevector-copy!", new Primitives.Native(5, 5, (a,s) -> {
            Value.Bytes source = bytes(a.get(0),s), dest = bytes(a.get(2),s);
            int from = Primitives.index(a.get(1),s), to = Primitives.index(a.get(3),s), n = Primitives.index(a.get(4),s);
            range(source,from,n,s); range(dest,to,n,s);
            if (!dest.mutable) throw new Source.Error("assertion", "Cannot mutate literal bytevector", s);
            byte[] saved = new byte[ResourceBudget.array(n,1)]; for (int i=0;i<n;i++) saved[i]=(byte)source.ref(from+i);
            for (int i=0;i<n;i++) dest.set(to+i, Byte.toUnsignedInt(saved[i])); return Value.UNSPECIFIED;
        }));
        bindings.put("bytevector->u8-list", new Primitives.Native(1,1,(a,s) -> {
            Value.Bytes value=bytes(a.get(0),s); List<Value> result=new ArrayList<>();
            for (int i=0;i<value.length();i++) result.add(new Value.Int(value.ref(i))); return Value.list(result,true);
        }));
        bindings.put("u8-list->bytevector", new Primitives.Native(1,1,(a,s) -> {
            List<Value> values=Value.properList(a.get(0),s); byte[] result=new byte[ResourceBudget.array(values.size(),1)];
            for (int i=0;i<result.length;i++) {
                BigInteger n=Primitives.integer(values.get(i),s);
                if(n.signum()<0||n.bitLength()>8)throw new Source.Error("assertion","Expected octet",s);
                result[i]=n.byteValue();
            } return new Value.Bytes(result,true);
        }));
        for (String type : List.of("u", "s")) {
            boolean signed=type.equals("s");
            for (int width : new int[]{8,16,32,64}) for (boolean nativeOrder : new boolean[]{false,true}) {
                if(width==8&&nativeOrder)continue;
                int count=width/8; String stem="bytevector-"+type+width+(nativeOrder?"-native":"");
                int arity=width==8||nativeOrder?2:3;
                bindings.put(stem+"-ref",new Primitives.Native(arity,arity,(a,s) -> {
                    int offset=Primitives.index(a.get(1),s);
                    if(nativeOrder&&offset%count!=0)throw new Source.Error("assertion","Unaligned native field",s);
                    return new Value.Int(read(bytes(a.get(0),s),offset,count,nativeOrder?nativeLittle:width!=8&&little(a.get(2),s),signed,s));
                }));
                bindings.put(stem+"-set!",new Primitives.Native(arity+1,arity+1,(a,s) -> {
                    int offset=Primitives.index(a.get(1),s);
                    if(nativeOrder&&offset%count!=0)throw new Source.Error("assertion","Unaligned native field",s);
                    write(bytes(a.get(0),s),offset,count,nativeOrder?nativeLittle:width!=8&&little(a.get(3),s),signed,Primitives.integer(a.get(2),s),s);
                    return Value.UNSPECIFIED;
                }));
            }
            bindings.put("bytevector-"+type+"int-ref",new Primitives.Native(4,4,(a,s) -> new Value.Int(read(bytes(a.get(0),s),Primitives.index(a.get(1),s),size(a.get(3),s),little(a.get(2),s),signed,s))));
            bindings.put("bytevector-"+type+"int-set!",new Primitives.Native(5,5,(a,s) -> {
                write(bytes(a.get(0),s),Primitives.index(a.get(1),s),size(a.get(4),s),little(a.get(3),s),signed,Primitives.integer(a.get(2),s),s);return Value.UNSPECIFIED;
            }));
            bindings.put("bytevector->"+type+"int-list",new Primitives.Native(3,3,(a,s) -> {
                Value.Bytes source=bytes(a.get(0),s); boolean le=little(a.get(1),s);int count=size(a.get(2),s);
                if(source.length()%count!=0)throw new Source.Error("assertion","Incomplete integer field",s);
                List<Value> result=new ArrayList<>();for(int i=0;i<source.length();i+=count)result.add(new Value.Int(read(source,i,count,le,signed,s)));
                return Value.list(result,true);
            }));
            bindings.put(type+"int-list->bytevector",new Primitives.Native(3,3,(a,s) -> {
                List<Value> values=Value.properList(a.get(0),s); boolean le=little(a.get(1),s); int count=size(a.get(2),s);
                if((long)values.size()*count>1_048_576)throw new Source.Error("restriction","Bytevector size limit exceeded",s);
                Value.Bytes result=new Value.Bytes(new byte[ResourceBudget.array(values.size()*count,1)],true);
                for(int i=0;i<values.size();i++)write(result,i*count,count,le,signed,Primitives.integer(values.get(i),s),s);return result;
            }));
        }
        for (int width : new int[]{32,64}) for (boolean nativeOrder : new boolean[]{false,true}) {
            int count=width/8, arity=nativeOrder?2:3;String stem="bytevector-ieee-"+(width==32?"single":"double")+(nativeOrder?"-native":"");
            bindings.put(stem+"-ref",new Primitives.Native(arity,arity,(a,s) -> {
                int offset=Primitives.index(a.get(1),s);
                if(nativeOrder&&offset%count!=0)throw new Source.Error("assertion","Unaligned native field",s);
                long bits=read(bytes(a.get(0),s),offset,count,nativeOrder?nativeLittle:little(a.get(2),s),false,s).longValue();
                return new Value.Real(width==32?Float.intBitsToFloat((int)bits):Double.longBitsToDouble(bits));
            }));
            bindings.put(stem+"-set!",new Primitives.Native(arity+1,arity+1,(a,s) -> {
                int offset=Primitives.index(a.get(1),s);
                if(nativeOrder&&offset%count!=0)throw new Source.Error("assertion","Unaligned native field",s);
                if(!Primitives.number(a.get(2)))throw new Source.Error("type","Expected real number",s);
                Value number = a.get(2);
                long bits = width == 32 ? Integer.toUnsignedLong(Float.floatToRawIntBits(Primitives.single(number)))
                                        : Double.doubleToRawLongBits(Primitives.real(number));
                BigInteger n=BigInteger.valueOf(bits);if(n.signum()<0)n=n.add(BigInteger.ONE.shiftLeft(64));
                write(bytes(a.get(0),s),offset,count,nativeOrder?nativeLittle:little(a.get(3),s),false,n,s);return Value.UNSPECIFIED;
            }));
        }
        bindings.put("string->utf8",new Primitives.Native(1,1,(a,s) -> new Value.Bytes(string(a.get(0),s).text().getBytes(StandardCharsets.UTF_8),true)));
        bindings.put("utf8->string",new Primitives.Native(1,1,(a,s) -> new Value.Str(new String(copy(bytes(a.get(0),s)),StandardCharsets.UTF_8),true)));
        for (int width : new int[]{16,32}) {
            bindings.put("string->utf"+width,new Primitives.Native(1,2,(a,s) -> {
                boolean le=a.size()==2&&little(a.get(1),s);String text=string(a.get(0),s).text();
                if(width==16)return new Value.Bytes(text.getBytes(le?StandardCharsets.UTF_16LE:StandardCharsets.UTF_16BE),true);
                ByteBuffer result=ByteBuffer.allocate(ResourceBudget.array(text.codePointCount(0,text.length())*4,1)).order(le?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN);
                for (int i = 0; i < text.length();) {
                    RuntimeChecks.check();
                    int cp = text.codePointAt(i);
                    result.putInt(cp);
                    i += Character.charCount(cp);
                }
                return new Value.Bytes(result.array(),true);
            }));
            bindings.put("utf"+width+"->string",new Primitives.Native(2,3,(a,s) -> {
                byte[] data=copy(bytes(a.get(0),s));boolean le=little(a.get(1),s);int start=0;
                boolean mandatory=a.size()==3&&a.get(2)!=Value.FALSE;
                if(!mandatory&&data.length>=width/8) {
                    ByteBuffer prefix=ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
                    long bom=width==16?Short.toUnsignedInt(prefix.getShort()):Integer.toUnsignedLong(prefix.getInt());
                    if(bom==0xFEFF){le=false;start=width/8;}
                    else if(bom==(width==16?0xFFFE:0xFFFE0000L)){le=true;start=width/8;}
                }
                if(width==16)return decodeUtf16(data,start,le);
                ByteBuffer input=ByteBuffer.wrap(data,start,data.length-start).order(le?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN);
                StringBuilder result=new StringBuilder();
                while(input.remaining()>=4){
                    RuntimeChecks.check();
                    int cp=input.getInt();result.appendCodePoint(cp<0||cp>0x10FFFF||cp>=0xD800&&cp<=0xDFFF?0xFFFD:cp);
                }
                if(input.hasRemaining())result.append('\uFFFD');return new Value.Str(result.toString(),true);
            }));
        }
    }
    private static Value.Str decodeUtf16(byte[] data,int start,boolean little) {
        ByteBuffer input=ByteBuffer.wrap(data,start,data.length-start).order(little?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN);
        StringBuilder result=new StringBuilder();
        while(input.remaining()>=2) {
            RuntimeChecks.check();
            char unit=input.getChar();
            if(Character.isHighSurrogate(unit)) {
                if(input.remaining()>=2 && Character.isLowSurrogate(input.getChar(input.position()))) {
                    result.append(unit).append(input.getChar());
                } else result.append('\uFFFD');
            } else result.append(Character.isLowSurrogate(unit) ? '\uFFFD' : unit);
        }
        if(input.hasRemaining())result.append('\uFFFD');
        return new Value.Str(result.toString(),true);
    }
}
