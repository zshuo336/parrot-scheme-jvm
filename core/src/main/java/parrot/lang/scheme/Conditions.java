package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class Conditions {
    private static final Map<String, Records.Type> TYPES = types();
    static final Map<String, Records.Type> TYPES_BY_UID = TYPES.values().stream()
        .collect(java.util.stream.Collectors.toUnmodifiableMap(type -> ((Value.Sym)type.uid).name, type -> type));
    private Conditions() {}
    static Records.Type builtin(String name) { return TYPES.get(name); }
    private static Map<String, Records.Type> types() {
        Map<String, Records.Type> types = new LinkedHashMap<>();
        add(types,"condition",null);
        add(types,"message","condition","message"); add(types,"warning","condition");
        add(types,"serious","condition"); add(types,"error","serious"); add(types,"violation","serious");
        add(types,"assertion","violation"); add(types,"irritants","condition","irritants");
        add(types,"who","condition","who"); add(types,"non-continuable","violation");
        add(types,"implementation-restriction","violation"); add(types,"lexical","violation");
        add(types,"no-infinities","implementation-restriction"); add(types,"no-nans","implementation-restriction");
        add(types,"syntax","violation","form","subform"); add(types,"undefined","violation");
        add(types,"i/o","error"); add(types,"i/o-read","i/o"); add(types,"i/o-write","i/o");
        add(types,"i/o-invalid-position","i/o","position"); add(types,"i/o-filename","i/o","filename");
        add(types,"i/o-file-protection","i/o-filename"); add(types,"i/o-file-is-read-only","i/o-file-protection");
        add(types,"i/o-file-already-exists","i/o-filename"); add(types,"i/o-file-does-not-exist","i/o-filename");
        add(types,"i/o-port","i/o","port"); add(types,"i/o-decoding","i/o-port"); add(types,"i/o-encoding","i/o-port","char");
        return Map.copyOf(types);
    }
    private static void add(Map<String, Records.Type> types,String name,String parent,String... fields) {
        List<Value.Sym> names = new ArrayList<>(); List<Boolean> mutable = new ArrayList<>();
        for (String field : fields) { names.add(new Value.Sym(field)); mutable.add(false); }
        types.put("&"+name,new Records.Type(new Value.Sym("&"+name),parent == null ? null : types.get("&"+parent),
            new Value.Sym("parrot:r6rs:&"+name),false,false,names,mutable));
    }
    static Records.Instance simple(String kind, List<Value> fields) {
        Records.Type type = TYPES.get(kind);
        if (type == null || fields.size() != type.total) throw new IllegalArgumentException("Invalid standard condition constructor");
        return new Records.Instance(type,fields);
    }
    static Value.Condition failure(String kind, String message, List<Value> irritants) {
        return new Value.Condition(List.of(simple(kind,List.of()),
            simple("&message",List.of(new Value.Str(message,false))),
            simple("&irritants",List.of(Value.list(irritants,false)))));
    }
    private static boolean isCondition(Value value) {
        return value instanceof Value.Condition || value instanceof Records.Instance && TYPES.get("&condition").accepts(((Records.Instance)value).type);
    }
    private static List<Records.Instance> components(Value value,Source.Span span) {
        if (value instanceof Value.Condition) return ((Value.Condition)value).components;
        if (isCondition(value)) return List.of((Records.Instance)value);
        throw new Source.Error("assertion","Expected condition",span);
    }
    private static Records.Type conditionType(Value value,Source.Span span) {
        if (!(value instanceof Records.Type) || !TYPES.get("&condition").accepts((Records.Type)value))
            throw new Source.Error("assertion","Expected condition record type descriptor",span);
        return (Records.Type)value;
    }
    private static Records.Instance component(Records.Type type,Value value,Source.Span span) {
        for (Records.Instance instance : components(value,span)) if (type.accepts(instance.type)) return instance;
        throw new Source.Error("assertion","Condition has no component of the requested type",span);
    }
    static void install(Map<String, Value.Procedure> b) {
        b.put("condition?",new Primitives.Native(1,1,(a,s) -> Value.bool(isCondition(a.get(0)))));
        b.put("condition",new Primitives.Native(0,Integer.MAX_VALUE,(a,s) -> {
            List<Records.Instance> result = new ArrayList<>();
            for (Value value : a) {
                result.addAll(components(value,s));
                if (result.size() > 65536) throw new Source.Error("restriction","Compound condition size limit exceeded",s);
            }
            return new Value.Condition(result);
        }));
        b.put("simple-conditions",new Primitives.Native(1,1,(a,s) -> Value.list(components(a.get(0),s),false)));
        b.put("condition-predicate",new Primitives.Native(1,1,(a,s) -> {
            Records.Type type = conditionType(a.get(0),s);
            return new Primitives.Native(1,1,(args,span) -> {
                if (!isCondition(args.get(0))) return Value.FALSE;
                for (Records.Instance instance : components(args.get(0),span)) if (type.accepts(instance.type)) return Value.TRUE;
                return Value.FALSE;
            });
        }));
        b.put("%condition-type",new Primitives.Native(1,1,(a,s) -> conditionType(a.get(0),s)));
        b.put("%condition-component",new Primitives.Native(2,2,(a,s) -> component(conditionType(a.get(0),s),a.get(1),s)));
        for (Map.Entry<String,Records.Type> entry : TYPES.entrySet()) {
            String name = entry.getKey().substring(1); Records.Type type = entry.getValue();
            String constructor = name.equals("condition") ? "%make-condition" : "make-"+name+"-condition";
            b.put(constructor,new Primitives.Native(type.total,type.total,(a,s) -> new Records.Instance(type,a)));
            b.put(name+"-condition?",new Primitives.Native(1,1,(a,s) -> {
                if (!isCondition(a.get(0))) return Value.FALSE;
                for (Records.Instance instance : components(a.get(0),s)) if (type.accepts(instance.type)) return Value.TRUE;
                return Value.FALSE;
            }));
            for (int index = 0; index < type.names.size(); index++) {
                String field = type.names.get(index).name;
                String accessor = name.equals("syntax") ? "syntax-violation-"+field
                    : name.startsWith("i/o") ? name+"-error-"+field : "condition-"+field;
                int offset = type.offset+index;
                b.put(accessor,new Primitives.Native(1,1,(a,s) -> component(type,a.get(0),s).fields[offset]));
            }
        }
        for (String name : List.of("assertion","lexical","syntax","undefined","implementation-restriction","non-continuable","no-infinities","no-nans")) {
            b.put(name+"-violation?",b.get(name+"-condition?"));
            b.put("make-"+name+"-violation",b.get("make-"+name+"-condition"));
        }
        for (String name : List.of("warning","error","violation")) {
            b.put(name+"?",b.get(name+"-condition?")); b.put("make-"+name,b.get("make-"+name+"-condition"));
        }
        for (String name : List.of("i/o","i/o-read","i/o-write","i/o-invalid-position","i/o-filename","i/o-file-protection",
                "i/o-file-is-read-only","i/o-file-already-exists","i/o-file-does-not-exist","i/o-port","i/o-decoding","i/o-encoding")) {
            b.put(name+"-error?",b.get(name+"-condition?")); b.put("make-"+name+"-error",b.get("make-"+name+"-condition"));
        }
        b.put("i/o-error-position",b.get("i/o-invalid-position-error-position"));
        b.put("i/o-error-filename",b.get("i/o-filename-error-filename"));
        b.put("i/o-error-port",b.get("i/o-port-error-port"));
    }
}
