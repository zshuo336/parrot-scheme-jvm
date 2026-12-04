package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Runtime syntax-case matcher. Captures retain their original wrapped/unwrapped representation. */
final class SyntaxPattern {
    final Map<Object,Integer> variables=new LinkedHashMap<>();
    private final Datum pattern;
    private final Compiler.Code definition;
    private final List<Datum.Symbol> literals=new ArrayList<>();

    SyntaxPattern(Datum pattern,List<Datum> literals,Compiler.Code definition) {
        ResourceBudget.allocate(192); ResourceBudget.array(literals.size(),8);
        this.pattern=pattern; this.definition=definition;
        for(Datum literal:literals) {
            if(!(literal.value instanceof Datum.Symbol)||auxiliary(literal,"_")||auxiliary(literal,"..."))
                fail("Invalid syntax-case literal",literal);
            Datum.Symbol symbol=(Datum.Symbol)literal.value;
            this.literals.add(symbol);
        }
        collect(pattern,0);
    }
    private boolean auxiliary(Datum datum,String name) { return Compiler.coreHead(definition,datum).equals(name); }
    private Datum.Symbol literal(Datum.Symbol symbol) {
        // Import aliases may share a binding without being the same pattern identifier.
        for(Datum.Symbol literal:literals) {
            Compiler.checkCancelled(definition,pattern.span);
            if(symbol.name.equals(literal.name)&&Datum.Symbol.sameMarks(symbol,literal))return literal;
        }
        return null;
    }
    private void collect(Datum datum,int depth) {
        Compiler.checkCancelled(definition,datum.span);
        if(depth>128)fail("Syntax-case pattern nesting limit exceeded",datum);
        if(auxiliary(datum,"_"))return;
        if(datum.value instanceof Datum.Symbol) {
            Datum.Symbol symbol=(Datum.Symbol)datum.value;
            if(auxiliary(datum,"..."))fail("Misplaced syntax-case ellipsis",datum);
            ResourceBudget.allocate(64);
            if(literal(symbol)==null&&variables.put(symbol.boundKey,depth)!=null)fail("Repeated syntax-case pattern variable",datum);
        } else if(datum.value instanceof Datum.Form||datum.value instanceof Datum.Vector) {
            List<Datum> elements=elements(datum); boolean repeated=false;
            for(int i=0;i<elements.size();i++) {
                boolean repeat=i+1<elements.size()&&auxiliary(elements.get(i+1),"...");
                if(repeated&&repeat)fail("Only one repeated subpattern is permitted in a sequence",datum);
                collect(elements.get(i),depth+(repeat?1:0));
                if(repeat) { repeated=true; i++; }
            }
            if(datum.value instanceof Datum.Form&&((Datum.Form)datum.value).tail!=null)collect(((Datum.Form)datum.value).tail,depth);
        }
    }
    Value match(Value value,Source.Span span) {
        ResourceBudget.array(variables.size(),80);
        State state=new State(span); Map<Object,Capture> captures=new LinkedHashMap<>();
        variables.forEach((key,depth)->captures.put(key,new Capture(depth)));
        if(!state.match(pattern,value,List.of(),captures))return Value.FALSE;
        List<Value> values=new ArrayList<>();
        for(Capture capture:captures.values())values.add(state.tree(capture,List.of()));
        return new Value.Vec(values,false);
    }
    private static final class Capture {
        final int depth;
        final Map<List<Integer>,Value> values=new HashMap<>();
        final Map<List<Integer>,Integer> counts=new HashMap<>();
        Capture(int depth) { ResourceBudget.allocate(160); this.depth=depth; }
        Capture(Capture source) {
            this(source.depth); ResourceBudget.array(source.values.size()+source.counts.size(),64);
            RuntimeChecks.work(source.values.size()+source.counts.size());
            values.putAll(source.values); counts.putAll(source.counts);
        }
    }
    private final class State {
        final Source.Span span;
        int work;
        State(Source.Span span) { this.span=span; }
        void tick() {
            Compiler.checkCancelled(definition,span);
            if(++work>100_000)throw new Source.Error("restriction","Syntax-case matching work limit exceeded",span);
        }
        Value tree(Capture capture,List<Integer> path) {
            tick();
            if(path.size()==capture.depth)return capture.values.get(path);
            List<Value> result=new ArrayList<>();
            for(int i=0;i<capture.counts.getOrDefault(path,0);i++)result.add(tree(capture,extend(path,i)));
            return Value.list(result,false);
        }
        boolean match(Datum p,Value value,List<Integer> path,Map<Object,Capture> captures) {
            tick();
            if(auxiliary(p,"_"))return true;
            if(p.value instanceof Datum.Symbol) {
                Datum.Symbol symbol=(Datum.Symbol)p.value,literal=literal(symbol);
                if(literal!=null) {
                    if(!SyntaxObjects.identifier(value))return false;
                    SyntaxObjects.Wrapped wrapped=(SyntaxObjects.Wrapped)value;
                    return Compiler.bindingIdentity(definition,literal).equals(Compiler.bindingIdentity(wrapped.context,(Datum.Symbol)wrapped.datum.value));
                }
                ResourceBudget.allocate(64); ResourceBudget.array(path.size(),8);
                captures.get(symbol.boundKey).values.put(List.copyOf(path),value); return true;
            }
            if(p.value instanceof Datum.Form||p.value instanceof Datum.Vector) {
                boolean vector=p.value instanceof Datum.Vector;
                Input input=decompose(value,vector);
                if(input==null)return false;
                Datum tail=vector?null:((Datum.Form)p.value).tail;
                return sequence(elements(p),tail,input,path,captures);
            }
            Value atom=value instanceof SyntaxObjects.Wrapped ? ((SyntaxObjects.Wrapped)value).datum.toValue(false) : value;
            return Primitives.equal(Value.fromJava(p.value),atom);
        }
        boolean sequence(List<Datum> patterns,Datum tail,Input input,List<Integer> path,Map<Object,Capture> captures) {
            int repeated=-1;
            for(int i=0;i+1<patterns.size();i++)if(auxiliary(patterns.get(i+1),"...")) { repeated=i; break; }
            if(repeated<0) {
                if(input.values.size()<patterns.size())return false;
                for(int i=0;i<patterns.size();i++)if(!match(patterns.get(i),input.values.get(i),path,captures))return false;
                return tail==null ? input.emptyAfter(patterns.size()) : match(tail,input.rest(patterns.size()),path,captures);
            }
            int suffix=patterns.size()-repeated-2;
            if(input.values.size()<repeated+suffix)return false;
            for(int i=0;i<repeated;i++)if(!match(patterns.get(i),input.values.get(i),path,captures))return false;
            for(int count=input.values.size()-repeated-suffix;count>=0;count--) {
                ResourceBudget.array(captures.size(),64);
                tick(); Map<Object,Capture> trial=new LinkedHashMap<>();
                captures.forEach((key,capture)->trial.put(key,new Capture(capture)));
                counts(patterns.get(repeated),path,count,trial);
                boolean matches=true;
                for(int i=0;i<count&&matches;i++)matches=match(patterns.get(repeated),input.values.get(repeated+i),extend(path,i),trial);
                for(int i=0;i<suffix&&matches;i++)matches=match(patterns.get(repeated+2+i),input.values.get(repeated+count+i),path,trial);
                int end=repeated+count+suffix;
                if(matches&&(tail==null?input.emptyAfter(end):match(tail,input.rest(end),path,trial))) {
                    captures.clear(); captures.putAll(trial); return true;
                }
            }
            return false;
        }
        void counts(Datum p,List<Integer> path,int count,Map<Object,Capture> captures) {
            tick();
            if(p.value instanceof Datum.Symbol) {
                Capture capture=captures.get(((Datum.Symbol)p.value).boundKey);
                if(capture!=null) {
                    ResourceBudget.allocate(64); ResourceBudget.array(path.size(),8);
                    capture.counts.put(List.copyOf(path),count);
                }
            } else if(p.value instanceof Datum.Form||p.value instanceof Datum.Vector) {
                for(Datum element:elements(p))counts(element,path,count,captures);
                if(p.value instanceof Datum.Form&&((Datum.Form)p.value).tail!=null)counts(((Datum.Form)p.value).tail,path,count,captures);
            }
        }
        Input decompose(Value value,boolean vector) {
            ResourceBudget.allocate(320);
            Input input=new Input(value); IdentityHashMap<Value,Boolean> seen=new IdentityHashMap<>();
            while(true) {
                tick();
                if(value instanceof SyntaxObjects.Wrapped) {
                    SyntaxObjects.Wrapped wrapped=(SyntaxObjects.Wrapped)value; Object datum=wrapped.datum.value;
                    if(vector) {
                        if(!(datum instanceof Datum.Vector))return null;
                        for(Datum element:((Datum.Vector)datum).elements) { tick(); ResourceBudget.allocate(16); input.values.add(SyntaxObjects.child(element,wrapped)); }
                        input.tail=Value.NIL; return input;
                    }
                    if(!(datum instanceof Datum.Form)) { input.tail=value; return input.values.isEmpty()?null:input; }
                    Datum.Form form=(Datum.Form)datum;
                    ResourceBudget.allocate(64); input.wrappedTails.put(input.values.size(),wrapped);
                    for(Datum element:form.elements) { tick(); ResourceBudget.allocate(16); input.values.add(SyntaxObjects.child(element,wrapped)); }
                    value=form.tail==null?Value.NIL:SyntaxObjects.child(form.tail,wrapped);
                } else if(vector) {
                    if(!(value instanceof Value.Vec))return null;
                    Value.Vec v=(Value.Vec)value;
                    for(int i=0;i<v.length();i++) { tick(); ResourceBudget.allocate(16); input.values.add(v.ref(i)); }
                    input.tail=Value.NIL; return input;
                } else if(value instanceof Value.Pair) {
                    ResourceBudget.allocate(160);
                    if(seen.put(value,true)!=null)throw new Source.Error("assertion","Cyclic syntax-case input",span);
                    input.tails.put(input.values.size(),value);
                    input.values.add(((Value.Pair)value).car()); value=((Value.Pair)value).cdr();
                } else { input.tail=value; return input.values.isEmpty()&&value!=Value.NIL?null:input; }
            }
        }
    }
    private static final class Input {
        final Value original;
        final List<Value> values=new ArrayList<>();
        final Map<Integer,Value> tails=new HashMap<>();
        final Map<Integer,SyntaxObjects.Wrapped> wrappedTails=new LinkedHashMap<>();
        Value tail;
        Input(Value original) { this.original=original; }
        boolean emptyAfter(int index) { return index==values.size()&&tail==Value.NIL; }
        Value rest(int index) {
            if(index==0)return original;
            if(tails.containsKey(index))return tails.get(index);
            if(wrappedTails.containsKey(index))return wrappedTails.get(index);
            for(Map.Entry<Integer,SyntaxObjects.Wrapped> entry:wrappedTails.entrySet()) {
                SyntaxObjects.Wrapped wrapped=entry.getValue(); Datum.Form form=(Datum.Form)wrapped.datum.value;
                int offset=index-entry.getKey();
                if(offset<0||offset>form.elements.size())continue;
                if(offset==form.elements.size()&&form.tail!=null)return SyntaxObjects.child(form.tail,wrapped);
                return new SyntaxObjects.Wrapped(new Datum(new Datum.Form(form.elements.subList(offset,form.elements.size()),form.tail),
                    wrapped.datum.span),wrapped.context,wrapped.input);
            }
            if(index==values.size()&&tail!=Value.NIL)return tail;
            if(original instanceof SyntaxObjects.Wrapped) {
                SyntaxObjects.Wrapped wrapped=(SyntaxObjects.Wrapped)original;
                List<Datum> remaining=new ArrayList<>();
                for(Value value:values.subList(index,values.size()))remaining.add(new Datum(value,wrapped.datum.span));
                Datum end=tail==Value.NIL?null:new Datum(tail,wrapped.datum.span);
                return new SyntaxObjects.Wrapped(new Datum(new Datum.Form(remaining,end),wrapped.datum.span),wrapped.context,wrapped.input);
            }
            Value result=tail;
            for(int i=values.size()-1;i>=index;i--)result=new Value.Pair(values.get(i),result,false);
            return result;
        }
    }
    static List<Datum> elements(Datum datum) {
        return datum.value instanceof Datum.Form?((Datum.Form)datum.value).elements:((Datum.Vector)datum.value).elements;
    }
    private static List<Integer> extend(List<Integer> path,int index) {
        ResourceBudget.array(path.size()+1,16); RuntimeChecks.work(path.size()+1);
        List<Integer> result=new ArrayList<>(path); result.add(index); return result;
    }
    private static void fail(String message,Datum datum) { throw new Source.Error("syntax",message,datum.span); }
}
