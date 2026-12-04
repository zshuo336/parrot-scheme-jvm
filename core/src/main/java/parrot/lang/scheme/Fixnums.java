package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

final class Fixnums {
    static final int WIDTH = 61;
    static final BigInteger LEAST = BigInteger.ONE.shiftLeft(WIDTH-1).negate();
    static final BigInteger GREATEST = LEAST.negate().subtract(BigInteger.ONE);
    private static final BigInteger MODULUS = BigInteger.ONE.shiftLeft(WIDTH);
    private Fixnums() {}
    static boolean contains(Value value) {
        return value instanceof Value.Int && ((Value.Int)value).value.compareTo(LEAST)>=0 && ((Value.Int)value).value.compareTo(GREATEST)<=0;
    }
    static BigInteger argument(Value value,Source.Span span) {
        if (!contains(value)) throw new Source.Error("assertion","Expected fixnum",span);
        return ((Value.Int)value).value;
    }
    private static Value result(BigInteger n,boolean assertion,Source.Span span) {
        if (n.compareTo(LEAST)<0 || n.compareTo(GREATEST)>0)
            throw new Source.Error(assertion ? "assertion" : "unsupported","Fixnum result outside supported range",span);
        return new Value.Int(n);
    }
    private static Value wrapped(BigInteger n) {
        BigInteger bits = n.mod(MODULUS); return new Value.Int(bits.testBit(WIDTH-1) ? bits.subtract(MODULUS) : bits);
    }
    private static int index(Value value,Source.Span span) {
        BigInteger n = argument(value,span);
        if (n.signum()<0 || n.compareTo(BigInteger.valueOf(WIDTH))>=0)
            throw new Source.Error("assertion","Fixnum bit index outside width",span);
        return n.intValue();
    }
    static void install(Map<String,Value.Procedure> b) {
        put(b,"fixnum?",1,(a,s) -> Value.bool(contains(a.get(0))));
        put(b,"fixnum-width",0,(a,s) -> new Value.Int(WIDTH));
        put(b,"least-fixnum",0,(a,s) -> new Value.Int(LEAST));
        put(b,"greatest-fixnum",0,(a,s) -> new Value.Int(GREATEST));
        for (String op : List.of("=?","<?",">?","<=?",">=?")) b.put("fx"+op,new Primitives.Native(2,Integer.MAX_VALUE,(a,s) -> {
            boolean ok = true; BigInteger previous = argument(a.get(0),s);
            for (int i=1;i<a.size();i++) {
                BigInteger next = argument(a.get(i),s); int c = previous.compareTo(next);
                ok &= op.equals("=?") ? c==0 : op.equals("<?") ? c<0 : op.equals(">?") ? c>0 : op.equals("<=?") ? c<=0 : c>=0;
                previous = next;
            }
            return Value.bool(ok);
        }));
        for (String op : List.of("zero?","positive?","negative?","odd?","even?")) put(b,"fx"+op,1,(a,s) -> {
            BigInteger n = argument(a.get(0),s);
            return Value.bool(op.equals("zero?") ? n.signum()==0 : op.equals("positive?") ? n.signum()>0
                : op.equals("negative?") ? n.signum()<0 : op.equals("odd?") ? n.testBit(0) : !n.testBit(0));
        });
        for (String op : List.of("min","max")) b.put("fx"+op,new Primitives.Native(1,Integer.MAX_VALUE,(a,s) -> {
            BigInteger selected = argument(a.get(0),s);
            for (Value v : a) selected = op.equals("min") ? selected.min(argument(v,s)) : selected.max(argument(v,s));
            return new Value.Int(selected);
        }));
        for (String op : List.of("+","-","*")) b.put("fx"+op,new Primitives.Native(op.equals("-") ? 1 : 2,2,(a,s) -> {
            BigInteger x = argument(a.get(0),s), y = a.size()==2 ? argument(a.get(1),s) : BigInteger.ZERO;
            return result(op.equals("+") ? x.add(y) : op.equals("*") ? x.multiply(y) : a.size()==1 ? x.negate() : x.subtract(y),false,s);
        }));
        for (String op : List.of("div","mod","div0","mod0")) put(b,"fx"+op,2,(a,s) -> {
            Value.Int selected = (Value.Int)division(a,s,op.endsWith("0")).get(op.startsWith("div") ? 0 : 1);
            return result(selected.value,false,s);
        });
        for (String op : List.of("div-and-mod","div0-and-mod0"))
            b.put("fx"+op,new Primitives.Multiple(2,(a,s) -> {
                List<Value> values = division(a,s,op.startsWith("div0"));
                return List.of(result(((Value.Int)values.get(0)).value,false,s),result(((Value.Int)values.get(1)).value,false,s));
            }));
        for (String op : List.of("+","-","*")) b.put("fx"+op+"/carry",new Primitives.Multiple(3,(a,s) -> {
            BigInteger x = argument(a.get(0),s), y = argument(a.get(1),s), z = argument(a.get(2),s);
            BigInteger total = op.equals("+") ? x.add(y).add(z) : op.equals("-") ? x.subtract(y).subtract(z) : x.multiply(y).add(z);
            Value.Int low = (Value.Int)wrapped(total);
            return List.of(low,result(total.subtract(low.value).divide(MODULUS),false,s));
        }));
        put(b,"fxnot",1,(a,s) -> new Value.Int(argument(a.get(0),s).not()));
        for (String op : List.of("and","ior","xor")) b.put("fx"+op,new Primitives.Native(0,Integer.MAX_VALUE,(a,s) -> {
            BigInteger n = op.equals("and") ? BigInteger.valueOf(-1) : BigInteger.ZERO;
            for (Value v : a) { BigInteger next = argument(v,s); n = op.equals("and") ? n.and(next) : op.equals("ior") ? n.or(next) : n.xor(next); }
            return new Value.Int(n);
        }));
        put(b,"fxif",3,(a,s) -> {
            BigInteger mask = argument(a.get(0),s); return new Value.Int(mask.and(argument(a.get(1),s)).or(mask.not().and(argument(a.get(2),s))));
        });
        for (String op : List.of("bit-count","length","first-bit-set")) put(b,"fx"+op,1,(a,s) -> {
            BigInteger n = argument(a.get(0),s);
            return new Value.Int(op.equals("length") ? n.bitLength() : op.equals("first-bit-set") ? n.getLowestSetBit() : n.signum()<0 ? -1-n.bitCount() : n.bitCount());
        });
        put(b,"fxbit-set?",2,(a,s) -> {
            BigInteger value = argument(a.get(0),s);
            long position = argument(a.get(1),s).longValueExact();
            if (position < 0) throw new Source.Error("assertion","Negative fixnum bit index",s);
            return Value.bool(position >= WIDTH - 1 ? value.signum() < 0 : value.testBit((int)position));
        });
        put(b,"fxcopy-bit",3,(a,s) -> {
            BigInteger n = argument(a.get(0),s), bit = argument(a.get(2),s); int index = index(a.get(1),s);
            if (index == WIDTH - 1) throw new Source.Error("assertion","Cannot copy into fixnum sign bit",s);
            if (!bit.equals(BigInteger.ZERO) && !bit.equals(BigInteger.ONE)) throw new Source.Error("assertion","Expected bit 0 or 1",s);
            return wrapped(bit.signum()==0 ? n.clearBit(index) : n.setBit(index));
        });
        for (String op : List.of("bit-field","copy-bit-field","rotate-bit-field","reverse-bit-field")) {
            int count = op.equals("copy-bit-field") || op.equals("rotate-bit-field") ? 4 : 3;
            put(b,"fx"+op,count,(a,s) -> {
                BigInteger n = argument(a.get(0),s); int start = index(a.get(1),s), end = index(a.get(2),s), width = end-start;
                if (width<0) throw new Source.Error("assertion","Invalid fixnum bit field",s);
                BigInteger mask = BigInteger.ONE.shiftLeft(width).subtract(BigInteger.ONE), bits = n.shiftRight(start).and(mask);
                if (op.equals("bit-field")) return new Value.Int(bits);
                if (op.equals("copy-bit-field")) bits = argument(a.get(3),s).and(mask);
                else if (op.equals("rotate-bit-field")) {
                    int rotate = index(a.get(3),s);
                    if (rotate>width) throw new Source.Error("assertion","Rotation exceeds field width",s);
                    bits = bits.shiftLeft(rotate).or(bits.shiftRight(width-rotate)).and(mask);
                } else {
                    BigInteger reverse = BigInteger.ZERO;
                    for (int i=0;i<width;i++) if (bits.testBit(i)) reverse = reverse.setBit(width-1-i);
                    bits = reverse;
                }
                return wrapped(n.andNot(mask.shiftLeft(start)).or(bits.shiftLeft(start)));
            });
        }
        for (String op : List.of("arithmetic-shift","arithmetic-shift-left","arithmetic-shift-right")) put(b,"fx"+op,2,(a,s) -> {
            BigInteger n = argument(a.get(0),s), amount = argument(a.get(1),s);
            if (amount.abs().compareTo(BigInteger.valueOf(WIDTH))>=0 || !op.equals("arithmetic-shift") && amount.signum()<0)
                throw new Source.Error("assertion","Fixnum shift outside width",s);
            int shift = amount.intValue(); return result(n.shiftLeft(op.endsWith("right") ? -shift : shift),false,s);
        });
    }
    private static List<Value> division(List<Value> args,Source.Span span,boolean balanced) {
        for (Value arg : args) argument(arg,span);
        return NumericLibrary.division(args.get(0),args.get(1),balanced,span);
    }
    private static void put(Map<String,Value.Procedure> b,String name,int count,Primitives.Body body) { b.put(name,new Primitives.Native(count,count,body)); }
}
