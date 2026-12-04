package parrot.lang.scheme;

import java.util.List;

public final class Datum {
    public final Object value;
    public final Source.Span span;

    public Datum(Object value, Source.Span span) {
        ResourceBudget.allocate(32);
        this.value = value;
        this.span = span;
    }

    Value toValue(boolean mutable) {
        if (value instanceof Symbol) return new Value.Sym(((Symbol)value).name);
        if (value instanceof Vector) {
            java.util.ArrayList<Value> values = new java.util.ArrayList<>();
            for (Datum element : ((Vector)value).elements) values.add(element.toValue(mutable));
            return new Value.Vec(values,mutable);
        }
        if (value instanceof Form) {
            Form form = (Form)value;
            Value result = form.tail == null ? Value.NIL : form.tail.toValue(mutable);
            for (int i=form.elements.size()-1;i>=0;i--) result = new Value.Pair(form.elements.get(i).toValue(mutable),result,mutable);
            return result;
        }
        if (value instanceof Value.Str) return new Value.Str(((Value.Str)value).text(),mutable);
        if (value instanceof Value.Bytes) {
            Value.Bytes source = (Value.Bytes)value; byte[] copy = new byte[ResourceBudget.array(source.length(),1)];
            for (int i=0;i<copy.length;i++) copy[i]=(byte)source.ref(i);
            return new Value.Bytes(copy,mutable);
        }
        return Value.fromJava(value);
    }

    public static final class Symbol {
        public final String name;
        final Object key;
        final Object boundKey;
        final Compiler.Code definition;
        final Symbol origin;
        final Introduction introduction;
        final ScopeChain lexicalScopes;
        final Reference reference;
        static final class Reference {
            final Symbol symbol;
            final Compiler.Code context;
            final Compiler.ReferenceBoundary boundary;
            Reference(Symbol symbol,Compiler.Code context,Compiler.ReferenceBoundary boundary) {
                ResourceBudget.allocate(40);
                this.symbol=symbol; this.context=context; this.boundary=boundary;
            }
        }
        private static final class ScopeChain {
            final LexicalScope scope;
            final ScopeChain previous;
            ScopeChain(LexicalScope scope,ScopeChain previous) { ResourceBudget.allocate(32); this.scope=scope; this.previous=previous; }
        }
        static final class LexicalScope {
            private final java.util.Map<Object,Object> substitutions;
            private final java.util.Map<Object,Object> bindings;
            LexicalScope(java.util.Map<Object,Object> substitutions) { this(substitutions,java.util.Map.of()); }
            LexicalScope(java.util.Map<Object,Object> substitutions,java.util.Map<Object,Object> bindings) {
                ResourceBudget.allocate(64); ResourceBudget.array(substitutions.size()+bindings.size(),64);
                RuntimeChecks.work((long)substitutions.size()+bindings.size());
                this.substitutions=java.util.Map.copyOf(substitutions); this.bindings=java.util.Map.copyOf(bindings);
            }
            Object key(Symbol original) { return bindings.getOrDefault(original.boundKey,substitutions.getOrDefault(original.key,original.key)); }
        }
        static final class Introduction {
            private final java.util.Map<Object,Object> keys=new java.util.HashMap<>();
            Object key(Object original) {
                return keys.computeIfAbsent(original,unused->{ ResourceBudget.allocate(80); return new Object(); });
            }
        }
        public Symbol(String name) { this(name, name, null, null); }
        private Symbol(String name, Object key) { this(name, key, null, null); }
        private Symbol(String name, Object key, Compiler.Code definition, Symbol origin) {
            this(name,key,definition,origin,null);
        }
        private Symbol(String name,Object key,Compiler.Code definition,Symbol origin,Introduction introduction) {
            this(name,key,definition,origin,introduction,null);
        }
        private Symbol(String name,Object key,Compiler.Code definition,Symbol origin,Introduction introduction,ScopeChain lexicalScopes) {
            this(name,key,definition,origin,introduction,lexicalScopes,null);
        }
        private Symbol(String name,Object key,Compiler.Code definition,Symbol origin,Introduction introduction,ScopeChain lexicalScopes,Reference reference) {
            ResourceBudget.allocate(64);
            this.name = name; this.key = key; this.definition = definition; this.origin = origin;
            this.introduction=introduction; this.lexicalScopes=lexicalScopes; this.reference=reference;
            // Binding positions compare names and marks, independently of lexical substitutions.
            boundKey=introduction==null ? name : introduction.key(origin==null ? name : origin.boundKey);
        }
        static Symbol fresh(String name) {
            Introduction mark=new Introduction(); return new Symbol(name,mark.key(name),null,null,mark);
        }
        static Symbol introduced(Symbol original, Compiler.Code definition) {
            return introduced(original,definition,new Introduction());
        }
        static Symbol introduced(Symbol original,Compiler.Code definition,Introduction introduction) {
            return new Symbol(original.name,introduction.key(original.key),definition,original,introduction);
        }
        static Symbol contextual(Symbol template,String name) {
            if(template.name.equals(name))return template;
            if(template.reference!=null) {
                Reference reference=template.reference;
                Symbol result=retained(contextual(reference.symbol,name),reference.context,reference.boundary);
                java.util.Deque<LexicalScope> scopes=new java.util.ArrayDeque<>();
                for(ScopeChain chain=template.lexicalScopes;chain!=reference.symbol.lexicalScopes;chain=chain.previous)
                    scopes.push(chain.scope);
                while(!scopes.isEmpty())result=scoped(result,scopes.pop());
                return result;
            }
            Symbol result=template.origin!=null ? introduced(contextual(template.origin,name),template.definition,template.introduction)
                : template.introduction==null ? new Symbol(name)
                : new Symbol(name,template.introduction.key(name),null,null,template.introduction);
            java.util.Deque<LexicalScope> scopes=new java.util.ArrayDeque<>();
            for(ScopeChain chain=template.lexicalScopes;chain!=null;chain=chain.previous)scopes.push(chain.scope);
            while(!scopes.isEmpty())result=scoped(result,scopes.pop());
            return result;
        }
        static Symbol scoped(Symbol original,LexicalScope scope) {
            return new Symbol(original.name,scope.key(original),original.definition,original.origin,original.introduction,
                new ScopeChain(scope,original.lexicalScopes),original.reference);
        }
        static Symbol retained(Symbol original,Compiler.Code context,Compiler.ReferenceBoundary boundary) {
            // An old input's antimark cancels too; its lexical context is not a new introduction mark.
            return new Symbol(original.name,new Object(),original.definition,original.origin,original.introduction,
                original.lexicalScopes,new Reference(original,context,boundary));
        }
        static boolean sameMarks(Symbol a,Symbol b) {
            while(true) {
                RuntimeChecks.check();
                if(a.introduction!=b.introduction)return false;
                if(a.origin==null||b.origin==null)return a.origin==null&&b.origin==null;
                a=a.origin; b=b.origin;
            }
        }
        @Override public String toString() { return name; }
        @Override public boolean equals(Object other) {
            return other instanceof Symbol && name.equals(((Symbol) other).name);
        }
        @Override public int hashCode() { return name.hashCode(); }
    }

    // Compiler-introduced core syntax cannot be captured by source identifiers.
    static final class Core {
        final String name;
        Core(String name) { this.name = name; }
    }
    static final class Builtin {
        final Binding binding;
        Builtin(String name) { binding = new Binding(name, name, null, null); }
    }
    static final class Recursive {
        final List<Datum> names, values, body;
        Recursive(List<Datum> names, List<Datum> values, List<Datum> body) {
            this.names = names; this.values = values; this.body = body;
        }
    }
    static final class PatternScope {
        final List<Datum> names,values;
        final java.util.Map<Object,Integer> depths;
        final Datum body;
        PatternScope(List<Datum> names,List<Datum> values,java.util.Map<Object,Integer> depths,Datum body) {
            this.names=names; this.values=values; this.depths=depths; this.body=body;
        }
    }

    public static final class Form {
        public final List<Datum> elements;
        public final Datum tail;
        public Form(List<Datum> elements) { this(elements, null); }
        public Form(List<Datum> elements, Datum tail) {
            ResourceBudget.array(elements.size(),16);
            java.util.ArrayList<Datum> normalized = new java.util.ArrayList<>(elements);
            while (tail != null && tail.value instanceof Form) {
                ResourceBudget.array(((Form)tail.value).elements.size(),16);
                normalized.addAll(((Form) tail.value).elements); tail = ((Form) tail.value).tail;
            }
            this.elements = List.copyOf(normalized); this.tail = tail;
        }
    }
    public static final class Vector {
        public final List<Datum> elements;
        public Vector(List<Datum> elements) { ResourceBudget.array(elements.size(),8); this.elements = List.copyOf(elements); }
    }
}
