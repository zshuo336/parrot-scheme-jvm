package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

final class DynamicEval {
    static final class Environment extends Value {
        final Object owner;
        final Map<Object,Binding> imports;
        Environment(Object owner,Map<Object,Binding> imports) { this.owner=owner; this.imports=ImportScope.copy(imports); }
    }
    private final Source.Span span;
    private final java.util.concurrent.atomic.AtomicBoolean cancelled;
    private final IdentityHashMap<Value,Boolean> active=new IdentityHashMap<>();
    private int work;
    DynamicEval(Source.Span span) { this(span,new java.util.concurrent.atomic.AtomicBoolean()); }
    DynamicEval(Source.Span span,java.util.concurrent.atomic.AtomicBoolean cancelled) {
        this.span=span; this.cancelled=java.util.Objects.requireNonNull(cancelled);
    }
    Datum datum(Value value) { return datum(value,0); }
    private Datum datum(Value value,int depth) {
        if(cancelled.get())throw new Source.Error("cancelled","Eval datum conversion cancelled",span);
        if(++work>1_048_576||depth>128)throw new Source.Error("restriction","Eval datum exceeds structural limit",span);
        if(value instanceof Value.Sym)return new Datum(new Datum.Symbol(((Value.Sym)value).name),span);
        if(value==Value.NIL)return new Datum(new Datum.Form(List.of()),span);
        if(value instanceof Value.Pair) {
            List<Value> spine=new ArrayList<>(); List<Datum> elements=new ArrayList<>();
            try {
                while(value instanceof Value.Pair) {
                    if(active.put(value,true)!=null)throw new Source.Error("syntax","Cyclic eval datum",span);
                    spine.add(value); elements.add(datum(((Value.Pair)value).car(),depth+1)); value=((Value.Pair)value).cdr();
                    if(++work>1_048_576)throw new Source.Error("restriction","Eval datum exceeds structural limit",span);
                }
                return new Datum(new Datum.Form(elements,value==Value.NIL ? null : datum(value,depth+1)),span);
            } finally { for(Value pair:spine)active.remove(pair); }
        }
        if(value instanceof Value.Vec) {
            if(active.put(value,true)!=null)throw new Source.Error("syntax","Cyclic eval datum",span);
            try {
                Value.Vec vector=(Value.Vec)value; List<Datum> elements=new ArrayList<>();
                for(int i=0;i<vector.length();i++)elements.add(datum(vector.ref(i),depth+1));
                return new Datum(new Datum.Vector(elements),span);
            } finally { active.remove(value); }
        }
        if(value instanceof Value.Str)return new Datum(new Value.Str(((Value.Str)value).text(),false),span);
        if(value instanceof Value.Bytes)return new Datum(new Value.Bytes(TextCodecs.bytes((Value.Bytes)value),false),span);
        if(value instanceof Value.Bool||value instanceof Value.Chr||ComplexNumbers.number(value))return new Datum(value,span);
        throw new Source.Error("assertion","Value has no eval datum representation",span);
    }
}
