package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Wrapped syntax retains source and lexical context; ordinary aggregate syntax may remain unwrapped. */
final class SyntaxObjects {
    static final class Wrapped extends Value {
        final Datum datum;
        final Compiler.Code context;
        final Object input;
        Wrapped(Datum datum,Compiler.Code context) { this(datum,context,null); }
        Wrapped(Datum datum,Compiler.Code context,Object input) { this.datum=datum; this.context=context; this.input=input; }
    }
    static final class VariableTransformer extends Value {
        final Value.Procedure procedure;
        VariableTransformer(Value.Procedure procedure) { this.procedure=procedure; }
    }
    private final Source.Span span;
    private final IdentityHashMap<Value,Boolean> active=new IdentityHashMap<>();
    private int work;
    SyntaxObjects(Source.Span span) { this.span=span; }

    static void install(Map<String,Value.Procedure> procedures) {
        procedures.put("identifier?",new Primitives.Native(1,1,(a,s)->Value.bool(identifier(a.get(0)))));
        procedures.put("bound-identifier=?",new Primitives.Native(2,2,(a,s)-> {
            Wrapped left=identifier(a.get(0),s),right=identifier(a.get(1),s);
            Datum.Symbol x=(Datum.Symbol)left.datum.value,y=(Datum.Symbol)right.datum.value;
            // Input wraps carry the same antimark even when retained from different applications.
            return Value.bool((left.input==null)==(right.input==null)&&x.name.equals(y.name)&&Datum.Symbol.sameMarks(x,y));
        }));
        procedures.put("free-identifier=?",new Primitives.Native(2,2,(a,s)-> {
            Wrapped left=identifier(a.get(0),s),right=identifier(a.get(1),s);
            return Value.bool(Compiler.bindingIdentity(left.context,(Datum.Symbol)left.datum.value)
                .equals(Compiler.bindingIdentity(right.context,(Datum.Symbol)right.datum.value)));
        }));
        procedures.put("syntax->datum",new Primitives.Native(1,1,(a,s)->new SyntaxObjects(s).strip(a.get(0),0)));
        procedures.put("datum->syntax",new Primitives.Native(2,2,(a,s)-> {
            Wrapped template=identifier(a.get(0),s);
            if(a.get(1) instanceof Wrapped)return a.get(1);
            return new Wrapped(new SyntaxObjects(s).wrap(a.get(1),template,0),template.context,template.input);
        }));
        procedures.put("generate-temporaries",new Primitives.Native(1,1,(a,s)-> {
            List<Value> input=new SyntaxObjects(s).listElements(a.get(0)); List<Value> temporaries=new ArrayList<>();
            for(int i=0;i<input.size();i++) {
                String name="temporary-"+java.util.UUID.randomUUID();
                temporaries.add(new Wrapped(new Datum(Datum.Symbol.fresh(name),s),new Compiler.Code(Map.of())));
            }
            return Value.list(temporaries,true);
        }));
        procedures.put("make-variable-transformer",new Primitives.Native(1,1,(a,s)->
            new VariableTransformer(Primitives.procedure(a.get(0),s))));
        procedures.put("syntax-violation",new Primitives.Native(3,4,(a,s)-> {
            Value who=a.get(0), message=a.get(1), form=a.get(2),subform=a.size()==4 ? a.get(3) : Value.FALSE;
            if(!(who==Value.FALSE||who instanceof Value.Sym||who instanceof Value.Str)||!(message instanceof Value.Str))
                throw assertion("Invalid syntax-violation who or message",s);
            if(who==Value.FALSE) {
                Value first=first(form);
                if(identifier(first))who=new Value.Sym(((Datum.Symbol)((Wrapped)first).datum.value).name);
            }
            List<Records.Instance> components=new ArrayList<>();
            components.add(Conditions.simple("&syntax",List.of(form,subform)));
            components.add(Conditions.simple("&message",List.of(message)));
            if(who!=Value.FALSE)components.add(Conditions.simple("&who",List.of(who)));
            Source.Span location=subform instanceof Wrapped ? ((Wrapped)subform).datum.span
                : form instanceof Wrapped ? ((Wrapped)form).datum.span : s;
            throw new Source.Error("syntax",((Value.Str)message).text(),location,new Value.Condition(components));
        }));
    }
    static boolean identifier(Value value) { return value instanceof Wrapped&&((Wrapped)value).datum.value instanceof Datum.Symbol; }
    private static Wrapped identifier(Value value,Source.Span span) {
        if(!identifier(value))throw assertion("Expected syntax identifier",span); return (Wrapped)value;
    }
    static Value first(Value value) {
        if(value instanceof Wrapped) {
            Wrapped wrapped=(Wrapped)value;
            if(wrapped.datum.value instanceof Datum.Form) {
                List<Datum> parts=((Datum.Form)wrapped.datum.value).elements;
                return parts.isEmpty() ? Value.FALSE : child(parts.get(0),wrapped);
            }
        }
        return value instanceof Value.Pair ? ((Value.Pair)value).car() : value;
    }
    private void tick(int depth) {
        RuntimeChecks.check(); ResourceBudget.allocate(96);
        if(++work>1_048_576||depth>128)throw new Source.Error("restriction","Syntax object exceeds structural limit",span);
    }
    private Value strip(Value value,int depth) {
        tick(depth);
        if(value instanceof Wrapped)return stripDatum(((Wrapped)value).datum,depth);
        if(value instanceof Value.Pair) {
            List<Value> spine=new ArrayList<>(), elements=new ArrayList<>();
            try {
                while(value instanceof Value.Pair) {
                    tick(depth); enter(value); spine.add(value);
                    elements.add(strip(((Value.Pair)value).car(),depth+1)); value=((Value.Pair)value).cdr();
                }
                Value tail=strip(value,depth+1);
                for(int i=elements.size()-1;i>=0;i--)tail=new Value.Pair(elements.get(i),tail,true);
                return tail;
            } finally { for(Value pair:spine)active.remove(pair); }
        }
        if(value instanceof Value.Vec) {
            enter(value);
            try {
                Value.Vec vector=(Value.Vec)value; List<Value> elements=new ArrayList<>();
                for(int i=0;i<vector.length();i++)elements.add(strip(vector.ref(i),depth+1));
                return new Value.Vec(elements,true);
            } finally { active.remove(value); }
        }
        return value;
    }
    private Value stripDatum(Datum datum,int depth) {
        tick(depth);
        if(datum.value instanceof Wrapped)return strip((Wrapped)datum.value,depth+1);
        if(datum.value instanceof Datum.Symbol)return new Value.Sym(((Datum.Symbol)datum.value).name);
        if(datum.value instanceof Datum.Form) {
            Datum.Form form=(Datum.Form)datum.value; List<Value> elements=new ArrayList<>();
            for(Datum element:form.elements)elements.add(stripDatum(element,depth+1));
            Value result=form.tail==null ? Value.NIL : stripDatum(form.tail,depth+1);
            for(int i=elements.size()-1;i>=0;i--)result=new Value.Pair(elements.get(i),result,true);
            return result;
        }
        if(datum.value instanceof Datum.Vector) {
            List<Value> elements=new ArrayList<>();
            for(Datum element:((Datum.Vector)datum.value).elements)elements.add(stripDatum(element,depth+1));
            return new Value.Vec(elements,true);
        }
        return Value.fromJava(datum.value);
    }
    private Datum wrap(Value value,Wrapped template,int depth) {
        tick(depth);
        if(value instanceof Wrapped)return new Datum(value,((Wrapped)value).datum.span);
        if(value instanceof Value.Sym)return new Datum(Datum.Symbol.contextual((Datum.Symbol)template.datum.value,((Value.Sym)value).name),span);
        if(value instanceof Value.Pair) {
            List<Value> spine=new ArrayList<>(); List<Datum> elements=new ArrayList<>();
            try {
                while(value instanceof Value.Pair) {
                    tick(depth); enter(value); spine.add(value);
                    elements.add(wrap(((Value.Pair)value).car(),template,depth+1)); value=((Value.Pair)value).cdr();
                }
                return new Datum(new Datum.Form(elements,value==Value.NIL ? null : wrap(value,template,depth+1)),span);
            } finally { for(Value pair:spine)active.remove(pair); }
        }
        if(value instanceof Value.Vec) {
            enter(value);
            try {
                Value.Vec vector=(Value.Vec)value; List<Datum> elements=new ArrayList<>();
                for(int i=0;i<vector.length();i++)elements.add(wrap(vector.ref(i),template,depth+1));
                return new Datum(new Datum.Vector(elements),span);
            } finally { active.remove(value); }
        }
        return literalDatum(value,span);
    }
    private static Datum literalDatum(Value value,Source.Span span) {
        if(value==Value.NIL)return new Datum(new Datum.Form(List.of()),span);
        if(value instanceof Value.Str && ((Value.Str)value).mutable)
            return new Datum(new Value.Str(((Value.Str)value).text(),false),span);
        if(value instanceof Value.Bytes && ((Value.Bytes)value).mutable)
            return new Datum(new Value.Bytes(TextCodecs.bytes((Value.Bytes)value),false),span);
        return new Datum(value,span);
    }
    List<Value> listElements(Value value) {
        List<Value> elements=new ArrayList<>(); List<Value> spine=new ArrayList<>();
        try {
            while(true) {
                tick(0);
                if(value instanceof Wrapped) {
                    Wrapped wrapped=(Wrapped)value;
                    if(!(wrapped.datum.value instanceof Datum.Form))throw assertion("Expected a list or list syntax object",span);
                    Datum.Form form=(Datum.Form)wrapped.datum.value;
                    for(Datum element:form.elements) { tick(0); elements.add(child(element,wrapped)); }
                    if(form.tail==null)return elements;
                    value=child(form.tail,wrapped); continue;
                }
                if(value==Value.NIL)return elements;
                if(!(value instanceof Value.Pair))throw assertion("Expected a proper list",span);
                enter(value); spine.add(value); elements.add(((Value.Pair)value).car()); value=((Value.Pair)value).cdr();
            }
        } finally { for(Value pair:spine)active.remove(pair); }
    }
    private void enter(Value value) {
        if(active.put(value,true)!=null)throw assertion("Cyclic syntax object",span);
    }
    static Value child(Datum datum,Compiler.Code context) {
        return datum.value instanceof Wrapped ? (Wrapped)datum.value : new Wrapped(datum,context);
    }
    static Value child(Datum datum,Wrapped parent) {
        return datum.value instanceof Wrapped ? (Wrapped)datum.value : new Wrapped(datum,parent.context,parent.input);
    }
    static Datum expansion(Value syntax,Object input,Compiler.Code use,Source.Span span) {
        return new Output(input,use,span).value(syntax,0);
    }
    private static final class Output {
        final Object input;
        final Compiler.Code use;
        Compiler.ReferenceBoundary boundary;
        final Source.Span span;
        final Datum.Symbol.Introduction mark=new Datum.Symbol.Introduction();
        final IdentityHashMap<Value,Boolean> active=new IdentityHashMap<>();
        int work;
        Output(Object input,Compiler.Code use,Source.Span span) { this.input=input; this.use=use; this.span=span; }
        void tick(int depth) {
            Compiler.checkCancelled(use,span); ResourceBudget.allocate(96);
            if(++work>100_000||depth>128)throw new Source.Error("restriction","Transformer output structural limit exceeded",span);
        }
        Datum value(Value value,int depth) {
            tick(depth);
            if(value instanceof Wrapped) {
                Wrapped wrapped=(Wrapped)value; return datum(wrapped.datum,wrapped,depth);
            }
            if(value instanceof Value.Sym)throw new Source.Error("syntax","Transformer output contains an unwrapped symbol",span);
            if(value instanceof Value.Pair) {
                List<Value> spine=new ArrayList<>(); List<Datum> parts=new ArrayList<>();
                try {
                    while(value instanceof Value.Pair) {
                        tick(depth); enter(value); spine.add(value);
                        parts.add(value(((Value.Pair)value).car(),depth+1)); value=((Value.Pair)value).cdr();
                    }
                    return new Datum(new Datum.Form(parts,value==Value.NIL?null:value(value,depth+1)),span);
                } finally { for(Value pair:spine)active.remove(pair); }
            }
            if(value instanceof Value.Vec) {
                enter(value);
                try {
                    List<Datum> parts=new ArrayList<>(); Value.Vec vector=(Value.Vec)value;
                    for(int i=0;i<vector.length();i++)parts.add(value(vector.ref(i),depth+1));
                    return new Datum(new Datum.Vector(parts),span);
                } finally { active.remove(value); }
            }
            return literalDatum(value,span);
        }
        Datum datum(Datum datum,Wrapped wrapped,int depth) {
            tick(depth); Object value=datum.value;
            if(value instanceof Wrapped)return value((Wrapped)value,depth+1);
            if(value instanceof Datum.Symbol) {
                Datum.Symbol symbol=(Datum.Symbol)value;
                if(wrapped.input==input)return datum;
                if(wrapped.input!=null) {
                    if(boundary==null)boundary=new Compiler.ReferenceBoundary(use);
                    return new Datum(Datum.Symbol.retained(symbol,Compiler.syntaxContext(wrapped.context,symbol),boundary),datum.span);
                }
                return new Datum(Datum.Symbol.introduced(symbol,Compiler.syntaxContext(wrapped.context,symbol),mark),datum.span);
            }
            if(value instanceof Datum.Form||value instanceof Datum.Vector) {
                List<Datum> parts=new ArrayList<>();
                for(Datum part:SyntaxPattern.elements(datum))parts.add(datum(part,wrapped,depth+1));
                Datum tail=value instanceof Datum.Form?((Datum.Form)value).tail:null;
                return new Datum(value instanceof Datum.Vector?new Datum.Vector(parts)
                    :new Datum.Form(parts,tail==null?null:datum(tail,wrapped,depth+1)),datum.span);
            }
            return datum;
        }
        void enter(Value value) {
            if(active.put(value,true)!=null)throw new Source.Error("syntax","Cyclic transformer output",span);
        }
    }
    private static Source.Error assertion(String message,Source.Span span) { return new Source.Error("assertion",message,span); }
}
