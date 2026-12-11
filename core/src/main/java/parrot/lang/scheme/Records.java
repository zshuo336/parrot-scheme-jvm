package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Runtime record identities and field access; constructor protocols run in Scheme. */
final class Records {
    private static final int MAX_REGISTERED_UIDS = 4096;

    static final class Type extends Value {
        final Value.Sym name;
        final Type parent;
        final Value uid;
        final boolean sealed, declaredOpaque, opaque;
        final List<Value.Sym> names;
        final List<Boolean> mutable;
        final int offset, total, depth;
        Type(Value.Sym name, Type parent, Value uid, boolean sealed, boolean opaque,
                List<Value.Sym> names, List<Boolean> mutable) {
            this.name = name; this.parent = parent; this.uid = uid; this.sealed = sealed;
            this.declaredOpaque = opaque; this.opaque = opaque || parent != null && parent.opaque;
            this.names = List.copyOf(names); this.mutable = List.copyOf(mutable);
            offset = parent == null ? 0 : parent.total; total = offset + names.size();
            depth = parent == null ? 1 : parent.depth + 1;
        }
        boolean accepts(Type candidate) {
            for (Type next = candidate; next != null; next = next.parent) if (next == this) return true;
            return false;
        }
    }
    static final class Constructor extends Value {
        final Type type;
        final Constructor parent;
        final Value protocol;
        Constructor(Type type, Constructor parent, Value protocol) {
            this.type = type; this.parent = parent; this.protocol = protocol;
        }
    }
    static final class Instance extends Value {
        final Type type;
        final Value[] fields;
        Instance(Type type, List<Value> fields) { ResourceBudget.array(fields.size(),8); this.type = type; this.fields = fields.toArray(new Value[0]); }
    }
    static final class Registry {
        private Map<String, Type> identities;
        Type find(String key) {
            Type found = identities != null ? identities.get(key) : null;
            return found != null ? found : Conditions.TYPES_BY_UID.get(key);
        }
        void register(String key, Type result, Source.Span span) {
            if (identities == null) identities = new HashMap<>(4);
            if (identities.size() >= MAX_REGISTERED_UIDS)
                throw new Source.Error("restriction", "Record UID registry limit exceeded", span);
            identities.put(key, result);
        }
    }
    static void install(Map<String, Value.Procedure> bindings) {
        installStateless(bindings);
        installPerFiber(bindings);
    }
    static void installStateless(Map<String, Value.Procedure> b) {
        put(b, "record-type-descriptor?",1,(a,s) -> Value.bool(a.get(0) instanceof Type));
        put(b, "make-record-constructor-descriptor",3,(a,s) -> constructor(type(a.get(0),s),a.get(1),a.get(2),s));
        put(b, "%record-require-protocol",1,(a,s) -> Primitives.procedure(a.get(0),s));
        put(b, "record-predicate",1,(a,s) -> {
            Type type = type(a.get(0),s);
            return new Primitives.Native(1,1,(args,span) -> Value.bool(args.get(0) instanceof Instance && type.accepts(((Instance)args.get(0)).type)));
        });
        put(b, "record-accessor",2,(a,s) -> {
            Type type = type(a.get(0),s); int index = fieldIndex(type,a.get(1),s);
            return new Primitives.Native(1,1,(args,span) -> instance(type,args.get(0),span).fields[type.offset+index]);
        });
        put(b, "record-mutator",2,(a,s) -> {
            Type type = type(a.get(0),s); int index = fieldIndex(type,a.get(1),s);
            if (!type.mutable.get(index)) throw assertion("Cannot obtain mutator for immutable field",s);
            return new Primitives.Native(2,2,(args,span) -> {
                instance(type,args.get(0),span).fields[type.offset+index] = args.get(1); return Value.UNSPECIFIED;
            });
        });
        put(b, "record?",1,(a,s) -> Value.bool(a.get(0) instanceof Instance && !((Instance)a.get(0)).type.opaque));
        put(b, "record-rtd",1,(a,s) -> {
            if (!(a.get(0) instanceof Instance) || ((Instance)a.get(0)).type.opaque) throw assertion("Expected non-opaque record",s);
            return ((Instance)a.get(0)).type;
        });
        put(b, "record-type-name",1,(a,s) -> type(a.get(0),s).name);
        put(b, "record-type-parent",1,(a,s) -> { Type parent = type(a.get(0),s).parent; return parent == null ? Value.FALSE : parent; });
        put(b, "record-type-uid",1,(a,s) -> type(a.get(0),s).uid);
        put(b, "record-type-generative?",1,(a,s) -> Value.bool(type(a.get(0),s).uid == Value.FALSE));
        put(b, "record-type-sealed?",1,(a,s) -> Value.bool(type(a.get(0),s).sealed));
        put(b, "record-type-opaque?",1,(a,s) -> Value.bool(type(a.get(0),s).opaque));
        put(b, "record-type-field-names",1,(a,s) -> new Value.Vec(new ArrayList<>(type(a.get(0),s).names),true));
        put(b, "record-field-mutable?",2,(a,s) -> {
            Type type = type(a.get(0),s); return Value.bool(type.mutable.get(fieldIndex(type,a.get(1),s)));
        });
        put(b, "%record-info",1,(a,s) -> {
            if (!(a.get(0) instanceof Constructor)) throw assertion("Expected record constructor descriptor",s);
            Constructor c = (Constructor)a.get(0);
            return new Value.Vec(List.of(c.type,c.parent == null ? Value.FALSE : c.parent,c.protocol,
                new Value.Int(c.type.offset),new Value.Int(c.type.total)),false);
        });
        put(b, "%record-check-fields",3,(a,s) -> {
            Type type = type(a.get(0),s); List<Value> fields = Value.properList(a.get(1),s);
            int count = a.get(2) == Value.FALSE ? type.total : type.names.size();
            if (fields.size() != count) throw assertion("Record constructor field count mismatch",s);
            return Value.UNSPECIFIED;
        });
        put(b, "%record-create",2,(a,s) -> {
            Type type = type(a.get(0),s); List<Value> fields = Value.properList(a.get(1),s);
            if (fields.size() != type.total) throw assertion("Record constructor field count mismatch",s);
            return new Instance(type,fields);
        });
    }
    static void installPerFiber(Map<String, Value.Procedure> bindings) {
        Registry registry = new Registry();
        installDynamic(bindings, () -> registry);
    }
    static void installDynamic(Map<String, Value.Procedure> b, java.util.function.Supplier<Registry> registrySupplier) {
        put(b, "make-record-type-descriptor", 6, (a,s) -> {
            Value.Sym name = symbol(a.get(0),s); Type parent = a.get(1) == Value.FALSE ? null : type(a.get(1),s);
            Value uid = a.get(2); if (uid != Value.FALSE) symbol(uid,s);
            boolean sealed = bool(a.get(3),s), opaque = bool(a.get(4),s);
            if (parent != null && parent.sealed) throw assertion("Cannot extend a sealed record type",s);
            if (!(a.get(5) instanceof Value.Vec)) throw assertion("Expected field specifier vector",s);
            Value.Vec fields = (Value.Vec) a.get(5);
            List<Value.Sym> names = new ArrayList<>(); List<Boolean> mutable = new ArrayList<>();
            for (int i = 0; i < fields.length(); i++) {
                List<Value> field = Value.properList(fields.ref(i),s);
                if (field.size() != 2) throw assertion("Expected (mutable name) or (immutable name)",s);
                String mode = symbol(field.get(0),s).name;
                if (!mode.equals("mutable") && !mode.equals("immutable")) throw assertion("Invalid record field mode",s);
                names.add(symbol(field.get(1),s)); mutable.add(mode.equals("mutable"));
            }
            Registry registry = registrySupplier.get();
            Type previous = uid != Value.FALSE ? registry.find(((Value.Sym) uid).name) : null;
            if (previous != null) {
                if (previous.parent != parent || previous.sealed != sealed || previous.declaredOpaque != opaque
                        || !previous.mutable.equals(mutable) || previous.names.size() != names.size())
                    throw assertion("Incompatible nongenerative record declaration",s);
                for (int i = 0; i < names.size(); i++) if (!previous.names.get(i).name.equals(names.get(i).name))
                    throw assertion("Incompatible nongenerative record fields",s);
                return previous;
            }
            Type result = new Type(name,parent,uid,sealed,opaque,names,mutable);
            if (result.depth > 128 || result.total > 65536)
                throw new Source.Error("restriction","Record descriptor limit exceeded",s);
            if (uid != Value.FALSE) registry.register(((Value.Sym) uid).name, result, s);
            return result;
        });
    }
    private static Constructor constructor(Type type, Value parentValue, Value protocol, Source.Span s) {
        if (protocol != Value.FALSE) Primitives.procedure(protocol,s);
        if (parentValue != Value.FALSE && !(parentValue instanceof Constructor)) throw assertion("Expected parent constructor descriptor",s);
        Constructor parent = parentValue == Value.FALSE ? null : (Constructor)parentValue;
        if (parent != null && parent.type != type.parent) throw assertion("Parent constructor type mismatch",s);
        if (parent != null && parent.protocol != Value.FALSE && protocol == Value.FALSE)
            throw assertion("Default child protocol cannot extend custom parent protocol",s);
        if (parent == null && type.parent != null) parent = constructor(type.parent,Value.FALSE,Value.FALSE,s);
        return new Constructor(type,parent,protocol);
    }
    private static Instance instance(Type type, Value value, Source.Span s) {
        if (!(value instanceof Instance) || !type.accepts(((Instance)value).type)) throw assertion("Record type mismatch",s);
        return (Instance)value;
    }
    private static int fieldIndex(Type type, Value value, Source.Span s) {
        int index = Primitives.index(value,s); if (index >= type.names.size()) throw assertion("Record field index out of range",s); return index;
    }
    private static Type type(Value value, Source.Span s) {
        if (!(value instanceof Type)) throw assertion("Expected record type descriptor",s); return (Type)value;
    }
    private static Value.Sym symbol(Value value, Source.Span s) {
        if (!(value instanceof Value.Sym)) throw assertion("Expected symbol",s); return (Value.Sym)value;
    }
    private static boolean bool(Value value, Source.Span s) {
        if (!(value instanceof Value.Bool)) throw assertion("Expected boolean",s); return value == Value.TRUE;
    }
    private static Source.Error assertion(String message, Source.Span s) { return new Source.Error("assertion",message,s); }
    private static void put(Map<String, Value.Procedure> b, String name, int arity, Primitives.Body body) {
        b.put(name,new Primitives.Native(arity,arity,body));
    }
}
