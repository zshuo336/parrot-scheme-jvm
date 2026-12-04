package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class Enumerations {
    private static final class Universe {
        final List<Value.Sym> symbols;
        final Map<String,Integer> positions = new LinkedHashMap<>();
        Universe(List<Value> values,Source.Span span) {
            List<Value.Sym> symbols = new ArrayList<>();
            for (Value value : values) {
                Value.Sym symbol = symbol(value,span);
                if (!positions.containsKey(symbol.name)) { positions.put(symbol.name,symbols.size()); symbols.add(symbol); }
                if (symbols.size() > 65536) throw new Source.Error("restriction","Enumeration universe limit exceeded",span);
            }
            this.symbols = List.copyOf(symbols);
        }
    }
    static final class SetValue extends Value {
        private final Universe universe;
        private final BitSet bits;
        SetValue(Universe universe,BitSet bits) { this.universe = universe; this.bits = (BitSet)bits.clone(); }
    }
    private static final Universe FILE_OPTIONS=new Universe(List.of(new Value.Sym("no-create"),new Value.Sym("no-fail"),new Value.Sym("no-truncate")),
        new Source.Span("<stdlib/file-options>",0,0,1,1));
    static SetValue fileOptions(List<Datum> members) {
        BitSet bits=new BitSet();
        for(Datum member:members) {
            Integer index=FILE_OPTIONS.positions.get(identifier(member).name);
            if(index==null)throw syntax("Unknown file option",member); bits.set(index);
        }
        return new SetValue(FILE_OPTIONS,bits);
    }
    static boolean fileOption(Value value,String name,Source.Span span) {
        SetValue options=set(value,span);
        if(options.universe!=FILE_OPTIONS)throw assertion("Expected file-options enumeration",span);
        return options.bits.get(FILE_OPTIONS.positions.get(name));
    }
    private Enumerations() {}
    static void install(Map<String,Value.Procedure> b) {
        put(b,"make-enumeration",1,(a,s) -> full(new Universe(Value.properList(a.get(0)),s)));
        put(b,"enum-set-universe",1,(a,s) -> full(set(a.get(0),s).universe));
        put(b,"enum-set-indexer",1,(a,s) -> {
            Universe universe = set(a.get(0),s).universe;
            return new Primitives.Native(1,1,(args,span) -> {
                Integer index = args.get(0) instanceof Value.Sym ? universe.positions.get(((Value.Sym)args.get(0)).name) : null;
                return index == null ? Value.FALSE : new Value.Int(index);
            });
        });
        put(b,"enum-set-constructor",1,(a,s) -> {
            Universe universe = set(a.get(0),s).universe;
            return new Primitives.Native(1,1,(args,span) -> {
                BitSet bits = new BitSet();
                for (Value value : Value.properList(args.get(0))) {
                    Integer index = universe.positions.get(symbol(value,span).name);
                    if (index == null) throw assertion("Symbol is outside enumeration universe",span); bits.set(index);
                }
                return new SetValue(universe,bits);
            });
        });
        put(b,"enum-set->list",1,(a,s) -> {
            SetValue set = set(a.get(0),s); List<Value> result = new ArrayList<>();
            for (int i = set.bits.nextSetBit(0); i >= 0; i = set.bits.nextSetBit(i+1)) result.add(set.universe.symbols.get(i));
            return Value.list(result,true);
        });
        put(b,"enum-set-member?",2,(a,s) -> Value.bool(member(set(a.get(1),s),symbol(a.get(0),s).name)));
        put(b,"enum-set-subset?",2,(a,s) -> Value.bool(subset(set(a.get(0),s),set(a.get(1),s))));
        put(b,"enum-set=?",2,(a,s) -> {
            SetValue x = set(a.get(0),s), y = set(a.get(1),s); return Value.bool(subset(x,y) && subset(y,x));
        });
        for (String op : List.of("union","intersection","difference")) put(b,"enum-set-"+op,2,(a,s) -> {
            SetValue x = set(a.get(0),s), y = set(a.get(1),s);
            if (x.universe != y.universe) throw assertion("Enumeration operations require the same type",s);
            BitSet bits = (BitSet)x.bits.clone();
            if (op.equals("union")) bits.or(y.bits); else if (op.equals("intersection")) bits.and(y.bits); else bits.andNot(y.bits);
            return new SetValue(x.universe,bits);
        });
        put(b,"enum-set-complement",1,(a,s) -> {
            SetValue set = set(a.get(0),s); BitSet bits = (BitSet)set.bits.clone(); bits.flip(0,set.universe.symbols.size());
            return new SetValue(set.universe,bits);
        });
        put(b,"enum-set-projection",2,(a,s) -> {
            SetValue x = set(a.get(0),s), y = set(a.get(1),s); BitSet bits = new BitSet();
            for (Map.Entry<String,Integer> entry : y.universe.positions.entrySet()) if (member(x,entry.getKey())) bits.set(entry.getValue());
            return new SetValue(y.universe,bits);
        });
    }
    static Datum declare(Datum datum,Compiler.Code code) {
        List<Datum> parts = list(datum);
        if (parts.size() != 4) throw syntax("Expected type, universe and constructor names",datum);
        Datum.Symbol name = identifier(parts.get(1)), constructor = identifier(parts.get(3));
        if (name.boundKey.equals(constructor.boundKey)) throw syntax("Enumeration macro names must be distinct",datum);
        List<Value> symbols = new ArrayList<>(); Map<String,Boolean> names = new LinkedHashMap<>();
        for (Datum member : list(parts.get(2))) {
            String text = identifier(member).name; symbols.add(new Value.Sym(text)); names.put(text,true);
        }
        Datum hidden = new Datum(Datum.Symbol.fresh("enumeration"),datum.span);
        Transformer memberMacro = new Transformer() {
            public Source.Span definition() { return datum.span; }
            public Datum expand(Datum input,Compiler.Code use) {
            List<Datum> args = list(input); if (args.size() != 2) throw syntax("Enumeration member requires one name",input);
            String member = identifier(args.get(1)).name;
            if (!names.containsKey(member)) throw syntax("Unknown enumeration member",args.get(1));
            return new Datum(new Value.Sym(member),input.span);
            }
        };
        Transformer setMacro = new Transformer() {
            public Source.Span definition() { return datum.span; }
            public Datum expand(Datum input,Compiler.Code use) {
            List<Value> members = new ArrayList<>(); List<Datum> args = list(input);
            for (Datum arg : args.subList(1,args.size())) {
                String member = identifier(arg).name; if (!names.containsKey(member)) throw syntax("Unknown enumeration member",arg);
                members.add(new Value.Sym(member));
            }
            Datum reference = new Datum(Datum.Symbol.introduced((Datum.Symbol)hidden.value,code),input.span);
            Datum procedure = application(input,new Datum(new Datum.Builtin("enum-set-constructor"),input.span),reference);
            return application(input,procedure,new Datum(Value.list(members,false),input.span));
            }
        };
        bind(code,name,memberMacro,datum); bind(code,constructor,setMacro,datum);
        Datum initializer = application(datum,new Datum(new Datum.Builtin("make-enumeration"),datum.span),
            new Datum(Value.list(symbols,false),datum.span));
        return application(datum,new Datum(new Datum.Core("define"),datum.span),hidden,initializer);
    }
    private static void bind(Compiler.Code code,Datum.Symbol name,Transformer macro,Datum site) {
        if (code.boundBindings.containsKey(name.boundKey) || code.locals.contains(name.key) || code.macros.containsKey(name.key) || code.records.containsKey(name.key)
                || code.parent == null && code.strict && code.globalDefinitionExists(name)) throw syntax("Duplicate enumeration definition",site);
        if (code.parent == null && code.strict) {
            Binding binding = new Binding(name.name,null,null,code); binding.transformer = macro; code.globals.put(name.key,binding);
        } else code.macros.put(name.key,macro);
        code.bind(name);
    }
    private static Datum application(Datum site,Datum... parts) { return new Datum(new Datum.Form(List.of(parts)),site.span); }
    private static Datum.Symbol identifier(Datum datum) {
        if (!(datum.value instanceof Datum.Symbol)) throw syntax("Expected enumeration identifier",datum); return (Datum.Symbol)datum.value;
    }
    private static List<Datum> list(Datum datum) {
        if (!(datum.value instanceof Datum.Form) || ((Datum.Form)datum.value).tail != null) throw syntax("Expected proper enumeration syntax list",datum);
        return ((Datum.Form)datum.value).elements;
    }
    private static boolean subset(SetValue x,SetValue y) {
        if (!y.universe.positions.keySet().containsAll(x.universe.positions.keySet())) return false;
        for (int i = x.bits.nextSetBit(0); i >= 0; i = x.bits.nextSetBit(i+1)) if (!member(y,x.universe.symbols.get(i).name)) return false;
        return true;
    }
    private static boolean member(SetValue set,String name) {
        Integer position = set.universe.positions.get(name); return position != null && set.bits.get(position);
    }
    private static SetValue full(Universe universe) { BitSet bits = new BitSet(); bits.set(0,universe.symbols.size()); return new SetValue(universe,bits); }
    private static SetValue set(Value value,Source.Span span) {
        if (!(value instanceof SetValue)) throw assertion("Expected enumeration set",span); return (SetValue)value;
    }
    private static Value.Sym symbol(Value value,Source.Span span) {
        if (!(value instanceof Value.Sym)) throw assertion("Expected symbol",span); return (Value.Sym)value;
    }
    private static Source.Error syntax(String text,Datum datum) { return new Source.Error("syntax",text,datum.span); }
    private static Source.Error assertion(String text,Source.Span span) { return new Source.Error("assertion",text,span); }
    private static void put(Map<String,Value.Procedure> b,String name,int arity,Primitives.Body body) { b.put(name,new Primitives.Native(arity,arity,body)); }
}
