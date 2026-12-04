package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Syntactic records expand to private descriptors and ordinary body definitions. */
final class RecordSyntax {
    private final Datum type, constructor;
    final Compiler.Code definition;
    final Object key;
    static final class Initializer {
        final RecordSyntax record;
        final Datum expression;
        Initializer(RecordSyntax record,Datum expression) { this.record = record; this.expression = expression; }
    }
    private RecordSyntax(Datum type, Datum constructor, Compiler.Code definition,Object key) {
        this.type = type; this.constructor = constructor; this.definition = definition; this.key = key;
    }
    Datum reference(boolean descriptor) {
        Datum original = descriptor ? type : constructor;
        if (!(original.value instanceof Datum.Symbol)) return original;
        return new Datum(Datum.Symbol.introduced((Datum.Symbol)original.value,definition),original.span);
    }
    static RecordSyntax builtin(String name) {
        Records.Type type = Conditions.builtin(name); if (type == null) return null;
        Source.Span span = new Source.Span("<stdlib/conditions>",0,0,1,1);
        return new RecordSyntax(new Datum(type,span),new Datum(defaultConstructor(type),span),null,null);
    }
    private static Records.Constructor defaultConstructor(Records.Type type) {
        return new Records.Constructor(type,type.parent == null ? null : defaultConstructor(type.parent),Value.FALSE);
    }
    static RecordSyntax find(Compiler.Code code, Datum.Symbol symbol) {
        while (true) {
            for (Compiler.Code scope = code; scope != null; scope = scope.parent) {
                Object key=scope.bindingKey(symbol);
                if (scope.locals.contains(key) || scope.macros.containsKey(key) || scope.pattern(symbol)!=null) return null;
                RecordSyntax record = scope.records.get(key);
                if (record != null) { Compiler.expansionUse(code,symbol); return record; }
            }
            Binding binding = code.globals.get(code.root().bindingKey(symbol));
            if (binding != null) {
                if(binding.record!=null)Compiler.expansionUse(code,symbol);
                return binding.record;
            }
            if (symbol.reference != null) { code=symbol.reference.context; symbol=symbol.reference.symbol; continue; }
            if (symbol.definition == null) return code.strict ? null : builtin(symbol.name);
            code = symbol.definition; symbol = symbol.origin;
        }
    }
    static List<Datum> declare(Datum form, Compiler.Code code) {
        return declare(form,code,false);
    }
    static List<Datum> declareCondition(Datum form, Compiler.Code code) {
        List<Datum> parts = list(form); if (parts.size() < 5) fail("Missing condition type names",form);
        List<Datum> fields = new ArrayList<>(); fields.add(new Datum(new Datum.Core("fields"),form.span));
        for (Datum field : parts.subList(5,parts.size())) {
            List<Datum> spec = list(field); count(spec,2,field); symbol(spec.get(0)); symbol(spec.get(1));
            fields.add(new Datum(new Datum.Form(List.of(new Datum(new Datum.Core("immutable"),field.span),spec.get(0),spec.get(1))),field.span));
        }
        Datum expanded = new Datum(new Datum.Form(List.of(
            new Datum(new Datum.Core("define-record-type"),form.span),
            new Datum(new Datum.Form(List.of(parts.get(1),parts.get(3),parts.get(4))),form.span),
            new Datum(new Datum.Form(List.of(new Datum(new Datum.Core("parent"),form.span),parts.get(2))),form.span),
            new Datum(new Datum.Form(fields),form.span))),form.span);
        return declare(expanded,code,true);
    }
    private static List<Datum> declare(Datum form, Compiler.Code code, boolean condition) {
        List<Datum> parts = list(form); if (parts.size() < 2) fail("Missing record name",form);
        Datum name, maker, predicate;
        if (parts.get(1).value instanceof Datum.Symbol) {
            name = parts.get(1); String text = symbol(name).name;
            maker = identifier("make-"+text,name); predicate = identifier(text+"?",name);
        } else {
            List<Datum> names = list(parts.get(1)); if (names.size() != 3) fail("Expected record, constructor and predicate names",parts.get(1));
            name = names.get(0); maker = names.get(1); predicate = names.get(2);
        }
        symbol(name); symbol(maker); symbol(predicate);
        Datum type = fresh("record-type",form), cd = fresh("record-constructor",form);
        Datum parent = constant(Value.FALSE,form), parentCd = parent, protocol = parent, uid = parent, sealed = parent, opaque = parent;
        List<Datum> fields = List.of(); Set<String> clauses = new HashSet<>();
        for (Datum clause : parts.subList(2,parts.size())) {
            List<Datum> values = list(clause); if (values.isEmpty()) fail("Empty record clause",clause);
            String kind = Compiler.coreHead(code,values.get(0));
            Compiler.expansionUse(code,values.get(0));
            if (!clauses.add(kind)) fail("Duplicate record clause",clause);
            switch (kind) {
                case "fields": fields = values.subList(1,values.size()); break;
                case "parent":
                    count(values,2,clause); RecordSyntax base = find(code,symbol(values.get(1)));
                    if (base == null) fail("Unknown parent record name",values.get(1));
                    parent = base.reference(true); parentCd = base.reference(false); break;
                case "parent-rtd": count(values,3,clause); parent = values.get(1); parentCd = values.get(2); break;
                case "protocol": count(values,2,clause); protocol = values.get(1); break;
                case "sealed": case "opaque":
                    count(values,2,clause);
                    if (!(values.get(1).value instanceof Boolean) && !(values.get(1).value instanceof Value.Bool))
                        fail("Expected literal boolean",clause);
                    if (kind.equals("sealed")) sealed = values.get(1); else opaque = values.get(1); break;
                case "nongenerative":
                    if (values.size() > 2) fail("Invalid nongenerative clause",clause);
                    uid = constant(new Value.Sym(values.size() == 2 ? symbol(values.get(1)).name : "record:"+java.util.UUID.randomUUID()),clause); break;
                default: fail("Unknown record clause",clause);
            }
        }
        if (clauses.contains("parent") && clauses.contains("parent-rtd")) fail("Record cannot specify parent and parent-rtd",form);
        List<Value> fieldSpecs = new ArrayList<>(); List<Datum> accessors = new ArrayList<>();
        Set<Object> generatedNames = new HashSet<>(); generatedNames.add(symbol(name).boundKey);
        unique(generatedNames,maker); unique(generatedNames,predicate);
        for (int i = 0; i < fields.size(); i++) {
            Datum field = fields.get(i), fieldName, accessor, mutator = null; boolean mutable = false;
            if (field.value instanceof Datum.Symbol) fieldName = field;
            else {
                List<Datum> values = list(field); if (values.size() < 2) fail("Invalid record field",field);
                String mode = Compiler.coreHead(code,values.get(0)); mutable = mode.equals("mutable");
                Compiler.expansionUse(code,values.get(0));
                if (!mutable && !mode.equals("immutable")) fail("Expected mutable or immutable field",field);
                if (values.size() != 2 && values.size() != (mutable ? 4 : 3)) fail("Invalid record field arity",field);
                fieldName = values.get(1);
                if (values.size() > 2) {
                    accessor = values.get(2); if (mutable) mutator = values.get(3);
                    unique(generatedNames,accessor); if (mutator != null) unique(generatedNames,mutator);
                    addField(fieldSpecs,accessors,type,i,fieldName,accessor,mutator,mutable,form,condition); continue;
                }
            }
            accessor = identifier(symbol(name).name+"-"+symbol(fieldName).name,name);
            if (mutable) mutator = identifier(symbol(accessor).name+"-set!",accessor);
            unique(generatedNames,accessor); if (mutator != null) unique(generatedNames,mutator);
            addField(fieldSpecs,accessors,type,i,fieldName,accessor,mutator,mutable,form,condition);
        }
        Object key = symbol(name).key;
        if (code.boundBindings.containsKey(symbol(name).boundKey) || code.locals.contains(key) || code.macros.containsKey(key) || code.records.containsKey(key)
                || code.parent == null && code.strict && code.globalDefinitionExists(symbol(name))) fail("Duplicate record binding",name);
        RecordSyntax record = new RecordSyntax(type,cd,code,key);
        if (code.parent == null && code.strict) {
            Binding binding = new Binding(symbol(name).name,null,"record-name",code); binding.record = record; code.globals.put(key,binding);
        } else code.records.put(key,record);
        code.bind(symbol(name));
        List<Datum> definitions = new ArrayList<>();
        if (clauses.contains("parent-rtd")) {
            parent = call("%record-require-rtd",parent,parent);
            parentCd = call("%record-require-cd",parentCd,parentCd);
        }
        if (clauses.contains("protocol")) protocol = call("%record-require-protocol",protocol,protocol);
        if (condition) parent = call("%condition-type",form,parent);
        parent = new Datum(new Initializer(record,parent),parent.span);
        parentCd = new Datum(new Initializer(record,parentCd),parentCd.span);
        protocol = new Datum(new Initializer(record,protocol),protocol.span);
        definitions.add(define(type,call("make-record-type-descriptor",form,constant(new Value.Sym(symbol(name).name),name),
            parent,uid,sealed,opaque,constant(new Value.Vec(fieldSpecs,false),form)),form));
        definitions.add(define(cd,call("%make-syntactic-constructor-descriptor",form,type,parentCd,protocol),form));
        definitions.add(define(maker,call("record-constructor",form,cd),form));
        definitions.add(define(predicate,call(condition ? "condition-predicate" : "record-predicate",form,type),form));
        definitions.addAll(accessors); return definitions;
    }
    private static void addField(List<Value> specs,List<Datum> definitions,Datum type,int index,Datum name,
            Datum accessor,Datum mutator,boolean mutable,Datum site,boolean condition) {
        specs.add(Value.list(List.of(new Value.Sym(mutable ? "mutable" : "immutable"),new Value.Sym(symbol(name).name)),false));
        Datum position = constant(new Value.Int(index),site);
        Datum access = call("record-accessor",site,type,position);
        if (condition) access = call("condition-accessor",site,type,access);
        definitions.add(define(accessor,access,site));
        if (mutator != null) definitions.add(define(mutator,call("record-mutator",site,type,position),site));
    }
    private static Datum call(String name,Datum site,Datum... args) {
        List<Datum> parts = new ArrayList<>(); parts.add(new Datum(new Datum.Builtin(name),site.span)); parts.addAll(List.of(args));
        return new Datum(new Datum.Form(parts),site.span);
    }
    private static Datum define(Datum name,Datum value,Datum site) {
        return new Datum(new Datum.Form(List.of(new Datum(new Datum.Core("define"),site.span),name,value)),site.span);
    }
    private static Datum constant(Value value,Datum site) { return new Datum(value,site.span); }
    private static Datum fresh(String name,Datum site) { return new Datum(Datum.Symbol.fresh(name),site.span); }
    private static Datum identifier(String name,Datum site) { return new Datum(Datum.Symbol.contextual(symbol(site),name),site.span); }
    private static Datum.Symbol symbol(Datum datum) {
        if (!(datum.value instanceof Datum.Symbol)) fail("Expected record identifier",datum); return (Datum.Symbol)datum.value;
    }
    private static List<Datum> list(Datum datum) {
        if (!(datum.value instanceof Datum.Form) || ((Datum.Form)datum.value).tail != null) fail("Expected proper record syntax list",datum);
        return ((Datum.Form)datum.value).elements;
    }
    private static void unique(Set<Object> names,Datum name) { if (!names.add(symbol(name).boundKey)) fail("Duplicate record definition name",name); }
    private static void count(List<Datum> values,int count,Datum site) { if (values.size() != count) fail("Record clause arity mismatch",site); }
    private static void fail(String message,Datum site) { throw new Source.Error("syntax",message,site.span); }
}
