package parrot.lang.scheme;

import java.util.IdentityHashMap;

/** Limits apply before traversing aggregates or formatting large scalars. */
final class DebugPreview {
    private final StringBuilder text=new StringBuilder();
    private final IdentityHashMap<Value,Integer> seen=new IdentityHashMap<>();
    private int nodes;
    static String render(Value value) {
        DebugPreview preview=new DebugPreview(); preview.visit(value,0);
        if(preview.text.length()>512) {
            int end=509; if(Character.isHighSurrogate(preview.text.charAt(end-1)))end--;
            return preview.text.substring(0,end)+"...";
        }
        return preview.text.toString();
    }
    private boolean full() { return nodes>=128 || text.length()>=509; }
    private void visit(Value value,int depth) {
        if(full() || depth>=16) { text.append("..."); return; }
        nodes++;
        if(value instanceof Value.Pair || value instanceof Value.Vec) {
            Integer old=seen.get(value);
            if(old!=null) { text.append("#<ref:").append(old).append('>'); return; }
            seen.put(value,seen.size()+1);
        }
        if(value instanceof Value.Pair) {
            text.append('('); Value tail=value; boolean first=true;
            while(tail instanceof Value.Pair) {
                if(!first) {
                    if(full()) { text.append(" ..."); tail=Value.NIL; break; }
                    Integer old=seen.get(tail);
                    if(old!=null) { text.append(" . #<ref:").append(old).append('>'); tail=Value.NIL; break; }
                    seen.put(tail,seen.size()+1); nodes++; text.append(' ');
                }
                Value.Pair pair=(Value.Pair)tail; visit(pair.car(),depth+1); tail=pair.cdr(); first=false;
            }
            if(tail!=Value.NIL) { text.append(" . "); visit(tail,depth+1); }
            text.append(')');
        } else if(value instanceof Value.Vec) {
            Value.Vec vector=(Value.Vec)value; text.append("#(");
            for(int i=0;i<vector.length();i++) {
                if(i>0)text.append(' ');
                if(full()) { text.append("..."); break; }
                visit(vector.ref(i),depth+1);
            }
            text.append(')');
        } else if(value instanceof Value.Bytes) {
            Value.Bytes bytes=(Value.Bytes)value; text.append("#vu8(");
            for(int i=0;i<Math.min(bytes.length(),64);i++) { if(i>0)text.append(' '); text.append(bytes.ref(i)); }
            if(bytes.length()>64)text.append(" ..."); text.append(')');
        } else if(value instanceof Value.Str) {
            Value.Str string=(Value.Str)value; StringBuilder prefix=new StringBuilder();
            for(int i=0;i<Math.min(string.length(),128);i++)prefix.appendCodePoint(string.ref(i));
            text.append(Engine.write(new Value.Str(prefix.toString(),false)));
            if(string.length()>128)text.append("...");
        } else if(value instanceof Value.Sym && ((Value.Sym)value).name.length()>128) {
            text.append("#<symbol length=").append(((Value.Sym)value).name.length()).append('>');
        } else if(value instanceof Value.Int && ((Value.Int)value).value.bitLength()>1024) {
            text.append("#<integer bits=").append(((Value.Int)value).value.bitLength()).append('>');
        } else if(value instanceof Value.Rat && Math.max(((Value.Rat)value).numerator.bitLength(),((Value.Rat)value).denominator.bitLength())>1024) {
            text.append("#<large-rational>");
        } else if(value instanceof Value.Cpx) {
            Value.Cpx number=(Value.Cpx)value; visit(number.real,depth+1); text.append(" + "); visit(number.imaginary,depth+1); text.append('i');
        } else {
            try { text.append(Engine.write(value)); }
            catch(IllegalArgumentException error) { text.append("#<").append(value.getClass().getSimpleName()).append('>'); }
        }
    }
}
