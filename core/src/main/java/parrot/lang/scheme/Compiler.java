package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** In-memory bytecode is private to core and is never loaded from untrusted input. */
final class Compiler {
    private final java.util.function.Consumer<String> expansionOutput;
    private final HostIO expansionIO;
    private final Libraries libraries;
    Compiler() { this(text->{},null); }
    Compiler(java.util.function.Consumer<String> output,HostIO io) { this(output,io,null); }
    Compiler(java.util.function.Consumer<String> output,HostIO io,Libraries libraries) {
        expansionOutput=output; expansionIO=io; this.libraries=libraries;
    }
    private Code configure(Code code) {
        code.expansionOutput=expansionOutput; code.expansionIO=expansionIO; code.libraries=libraries; return code;
    }
    static void checkCancelled(Code code,Source.Span span) {
        ResourceBudget.work(1);
        Libraries resolver=code.root().libraries;
        if(resolver!=null)resolver.checkCancelled(span);
    }
    private static final java.util.Map<String, Value.Procedure> INTRINSICS = intrinsicProcedures();
    private static java.util.Map<String,Value.Procedure> intrinsicProcedures() {
        try(Ports.Session io=new Ports.Session(text->{},null)) {
            java.util.Map<String,Value.Procedure> all=Primitives.create(io);
            java.util.Map<String,Value.Procedure> selected=new java.util.HashMap<>();
            for(String name:List.of("cons","append","list","list->vector","memv"))selected.put(name,all.get(name));
            return java.util.Map.copyOf(selected);
        }
    }
    private int expansions;
    private int nesting;
    private int syntaxWork;
    enum Op { CONST, LOAD, DEFINE, SET, LOCAL, INIT_LOCAL, STORE_LOCAL, POP, DUP, SWAP, BRANCH_FALSE, JUMP, CLOSURE, CASE_LAMBDA, CALL, TAILCALL, RETURN }
    static final class Address {
        final int depth, slot;
        Address(int depth, int slot) { this.depth = depth; this.slot = slot; }
    }
    static final class PatternBinding {
        final Code owner;
        final Object key;
        final int depth;
        PatternBinding(Code owner,Object key,int depth) { this.owner=owner; this.key=key; this.depth=depth; }
    }
    static final class ReferenceBoundary {
        final java.util.Map<Code,java.util.Map<Object,Object>> bindings=new java.util.IdentityHashMap<>();
        final java.util.Map<Code,java.util.Map<Object,PatternBinding>> patterns=new java.util.IdentityHashMap<>();
        ReferenceBoundary(Code use) {
            ResourceBudget.allocate(128);
            for(Code scope=use;scope!=null;scope=scope.parent) {
                ResourceBudget.allocate(128);
                ResourceBudget.array(scope.boundBindings.size()+scope.patterns.size(),64);
                bindings.put(scope,java.util.Map.copyOf(scope.boundBindings));
                patterns.put(scope,java.util.Map.copyOf(scope.patterns));
            }
        }
        boolean excludes(Code scope,Object bound,Object key) {
            java.util.Map<Object,Object> previous=bindings.get(scope);
            return previous!=null&&previous.containsKey(bound)&&previous.get(bound).equals(key);
        }
        boolean excludesPattern(Code scope,Object bound) {
            java.util.Map<Object,PatternBinding> previous=patterns.get(scope);
            return previous!=null&&previous.containsKey(bound)&&previous.get(bound)==scope.patterns.get(bound);
        }
    }
    static final class Instruction {
        final Op op;
        Object arg;
        final Source.Span span;
        Instruction(Op op, Object arg, Source.Span span) {
            ResourceBudget.allocate(48); this.op = op; this.arg = arg; this.span = span;
        }
    }
    static final class Code {
        final List<Object> parameters;
        final List<Object> locals = new ArrayList<>();
        final java.util.Map<Object,Object> boundBindings=new java.util.HashMap<>();
        final Code parent;
        final java.util.Map<Object, Transformer> macros = new java.util.HashMap<>();
        final java.util.Map<Object,PatternBinding> patterns=new java.util.HashMap<>();
        final java.util.Map<Object, RecordSyntax> records = new java.util.HashMap<>();
        final java.util.Map<Object, Binding> globals;
        final List<Engine.Expansion> expansionVMs=new ArrayList<>();
        final Set<Code> dependencies=new java.util.LinkedHashSet<>();
        Libraries libraries;
        java.math.BigInteger phase=java.math.BigInteger.ZERO;
        Code syntaxDefinition;
        BindingUses expansionUses;
        java.util.function.Consumer<String> expansionOutput=text->{};
        HostIO expansionIO;
        final boolean strict;
        boolean interaction;
        boolean topLevelProgram;
        String debugName = "lambda";
        Code bodyScope;
        Object rest;
        final List<Instruction> instructions = new ArrayList<>();
        Code(List<Object> parameters) { this(parameters, null); }
        Code(List<Object> parameters, Code parent) {
            ResourceBudget.allocate(512); ResourceBudget.array(parameters.size(),16);
            this.parameters = List.copyOf(parameters); this.parent = parent;
            globals = parent == null ? new java.util.LinkedHashMap<>() : parent.globals;
            strict = parent != null && parent.strict;
            locals.addAll(parameters);
        }
        Code(java.util.Map<Object, Binding> globals) {
            ResourceBudget.allocate(512); ResourceBudget.array(globals.size(),48);
            parameters = List.of(); parent = null; this.globals = globals; strict = true;
            if(globals instanceof ImportScope)dependencies.addAll(((ImportScope)globals).runDependencies);
        }
        Code root() { Code root = this; while (root.parent != null) root = root.parent; return root; }
        Object bindingKey(Datum.Symbol symbol) {
            // A local syntax substitution is newer than the enclosing region's declarations.
            if(macros.containsKey(symbol.key))return symbol.key;
            Object key=boundBindings.getOrDefault(symbol.boundKey,symbol.key);
            return symbol.reference!=null&&symbol.reference.boundary.excludes(this,symbol.boundKey,key) ? symbol.key : key;
        }
        PatternBinding pattern(Datum.Symbol symbol) {
            return symbol.reference!=null&&symbol.reference.boundary.excludesPattern(this,symbol.boundKey)
                ? null : patterns.get(symbol.boundKey);
        }
        boolean globalDefinitionExists(Datum.Symbol symbol) {
            return globals.containsKey(symbol.key)
                || symbol.reference!=null&&globals.containsKey(symbol.boundKey);
        }
        void bind(Datum.Symbol symbol) { boundBindings.put(symbol.boundKey,symbol.key); }
        Address resolveReference(Datum.Symbol symbol) {
            int depth=0;
            for(Code scope=this;scope.parent!=null;scope=scope.parent,depth++) {
                int slot=scope.locals.indexOf(scope.bindingKey(symbol));
                if(slot>=0)return new Address(depth,slot);
            }
            return null;
        }
        void name(String name) {
            debugName = name;
            if (bodyScope != null) bodyScope.debugName = name + " [body]";
        }
        void closeExpansions() {
            Throwable failure=null; List<Engine.Expansion> sessions=List.copyOf(expansionVMs); expansionVMs.clear();
            for(Engine.Expansion session:sessions)try { session.close(); }
            catch(RuntimeException|Error error) { failure=Engine.mergeFailure(failure,error); }
            if(failure!=null)Engine.throwFailure(failure);
        }
        Address resolve(Object name) {
            int depth = 0;
            for (Code c = this; c.parent != null; c = c.parent, depth++) {
                int slot = c.locals.indexOf(name);
                if (slot >= 0) return new Address(depth, slot);
            }
            return null;
        }
    }

    Code compile(List<Datum> forms) {
        Code code = configure(new Code(List.of()));
        return compileBody(forms, code);
    }
    Code compile(List<Datum> forms, java.util.Map<Object, Binding> imports) {
        return compileBody(forms, configure(new Code(imports)));
    }
    Code compileProgram(List<Datum> forms, java.util.Map<Object, Binding> imports) {
        Code code = configure(new Code(imports));
        code.topLevelProgram = true;
        return compileBody(forms, code);
    }
    Code compileInteraction(List<Datum> forms, Code previous, java.util.Map<Object, Binding> imports) {
        ResourceBudget.array(previous.macros.size()+previous.records.size()+previous.boundBindings.size()
            +previous.globals.size()+imports.size(),64);
        ResourceBudget.work((long)previous.macros.size()+previous.records.size()+previous.boundBindings.size()+previous.globals.size()+imports.size());
        Code code = configure(new Code(List.of()));
        code.debugName = "<interaction>";
        code.interaction = true;
        code.macros.putAll(previous.macros); code.records.putAll(previous.records);
        code.boundBindings.putAll(previous.boundBindings);
        code.globals.putAll(previous.globals); code.globals.putAll(imports);
        if (imports instanceof ImportScope) code.dependencies.addAll(((ImportScope) imports).runDependencies);
        return compileBody(forms, code);
    }
    Code compileExpression(Datum form,java.util.Map<Object,Binding> imports) {
        Code code=configure(new Code(ImportScope.copy(imports)));
        return compileSingle(form,code);
    }
    Code compileTransformer(Datum form,Code definition) {
        Code code=definition.strict?new Code(ImportScope.copy(definition.globals)):new Code(List.of());
        // Transformer execution is a separate phase; runtime import dependencies are not its invocation graph.
        code.dependencies.clear();
        code.libraries=definition.root().libraries;
        code.phase=definition.root().phase.add(java.math.BigInteger.ONE);
        code.syntaxDefinition=definition;
        code.expansionOutput=definition.root().expansionOutput; code.expansionIO=definition.root().expansionIO;
        List<Code> scopes=new ArrayList<>(); for(Code scope=definition;scope!=null;scope=scope.parent)scopes.add(scope);
        ResourceBudget.array(scopes.size(),16); ResourceBudget.array(definition.root().boundBindings.size(),64);
        code.boundBindings.putAll(definition.root().boundBindings);
        for(int i=scopes.size()-1;i>=0;i--) {
            Code scope=scopes.get(i); checkCancelled(definition,form.span);
            ResourceBudget.array(scope.macros.size()+scope.boundBindings.size(),64);
            ResourceBudget.work((long)scope.macros.size()+scope.boundBindings.size());
            code.macros.putAll(scope.macros);
            scope.boundBindings.forEach((bound,key)-> { if(scope.macros.containsKey(key))code.boundBindings.put(bound,key); });
        }
        code.expansionUses=definition.root().expansionUses;
        try { return compileSingle(form,code); }
        finally { code.expansionUses=null; }
    }
    private Code compileSingle(Datum form,Code code) {
        try { expression(code,form,true); emit(code,Op.RETURN,null,form.span); Verifier.verify(code); return code; }
        catch(RuntimeException|Error failure) {
            try { code.closeExpansions(); } catch(RuntimeException|Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
    private Code compileBody(List<Datum> forms, Code code) {
        try {
        Source.Span span = forms.isEmpty() ? new Source.Span("<empty>", 0, 0, 1, 1) : forms.get(0).span;
        sequence(code, expandBody(forms, code), true, span, true);
        emit(code, Op.RETURN, null, span);
        Verifier.verify(code);
        return code;
        } catch(RuntimeException|Error failure) {
            try { code.closeExpansions(); } catch(RuntimeException|Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private void sequence(Code code, List<Datum> forms, boolean tail, Source.Span span) {
        sequence(code, forms, tail, span, false);
    }
    private void sequence(Code code, List<Datum> forms, boolean tail, Source.Span span, boolean definitions) {
        if (forms.isEmpty()) { emit(code, Op.CONST, Value.UNSPECIFIED, span); return; }
        boolean expressionSeen = false;
        for (int i = 0; i < forms.size(); i++) {
            Datum datum = forms.get(i);
            boolean definition = datum.value instanceof Datum.Form && !((Datum.Form) datum.value).elements.isEmpty()
                && coreHead(code, ((Datum.Form) datum.value).elements.get(0)).equals("define");
            if (definition && expressionSeen && !code.interaction && !code.topLevelProgram) throw error("Definitions must precede body expressions", datum.span);
            if (!definition) expressionSeen = true;
            expression(code, datum, tail && i == forms.size() - 1, definitions);
            if (i < forms.size() - 1) emit(code, Op.POP, null, forms.get(i).span);
        }
    }

    private void expression(Code code, Datum datum, boolean tail) {
        expression(code, datum, tail, false);
    }
    static String coreHead(Code code, Datum datum) {
        Object head = datum.value;
        if (head instanceof Datum.Core) return ((Datum.Core) head).name;
        if (!(head instanceof Datum.Symbol)) return "";
        // Syntax classification needs binding identity, not a runtime address across phases.
        Object identity = resolveBindingIdentity(code, (Datum.Symbol) head);
        if (identity instanceof Binding) {
            String syntax = ((Binding) identity).syntax;
            return syntax == null ? "" : syntax;
        }
        return !code.strict && identity instanceof String ? (String) identity : "";
    }
    static Binding globalBinding(Code code, Datum.Symbol symbol) {
        while (true) {
            Binding binding = code.globals.get(code.root().bindingKey(symbol));
            if (binding != null) return binding;
            if (symbol.reference != null) { code=symbol.reference.context; symbol=symbol.reference.symbol; continue; }
            if (symbol.definition == null) return null;
            code = symbol.definition; symbol = symbol.origin;
        }
    }
    private Object globalOperand(Code code, Datum.Symbol symbol, Source.Span span) {
        Binding binding = globalBinding(code, symbol);
        if (binding != null) {
            if (binding.syntax != null || binding.transformer != null) throw error("Syntax identifier used as a value: " + symbol.name, span);
            if (binding.owner != null && binding.owner != code.root() && binding.assignment != null)
                throw error("Macro exposes an assigned private library binding: " + symbol.name, span);
            if(binding.owner!=null&&binding.owner!=code.root())code.root().dependencies.add(binding.owner);
            return binding;
        }
        if (code.strict) throw error("Unbound identifier: " + symbol.name, span);
        return symbol.name;
    }
    static Address resolveSymbol(Code code, Datum.Symbol symbol) {
        Code context = code;
        while (true) {
            Address original = context.resolveReference(symbol);
            if (original != null) {
                Code owner = context;
                for (int i = 0; i < original.depth; i++) owner = owner.parent;
                int depth = 0;
                for (Code scope = code; scope != null; scope = scope.parent, depth++)
                    if (scope == owner) return new Address(depth, original.slot);
                throw new Source.Error("compile", "Macro reference escaped its defining scope", new Source.Span("<macro>", 0, 0, 1, 1));
            }
            if (symbol.reference != null) { context=symbol.reference.context; symbol=symbol.reference.symbol; continue; }
            if (symbol.definition == null) return null;
            context = symbol.definition; symbol = symbol.origin;
        }
    }
    static Object bindingIdentity(Code code, Datum.Symbol symbol) {
        expansionUse(code,symbol);
        return resolveBindingIdentity(code,symbol);
    }
    private static Object resolveBindingIdentity(Code code, Datum.Symbol symbol) {
        while(true) {
            for(Code scope=code;scope!=null;scope=scope.parent) {
                Object key=scope.bindingKey(symbol);
                int slot=scope.parent==null?-1:scope.locals.indexOf(key);
                if(slot>=0)return java.util.Arrays.asList(scope,slot);
                if(scope.macros.containsKey(key))return scope.macros.get(key);
                if(scope.records.containsKey(key))return scope.records.get(key);
                PatternBinding pattern=scope.pattern(symbol);
                if(pattern!=null)return java.util.Arrays.asList(scope,scope.locals.indexOf(pattern.key));
            }
            Binding binding=code.globals.get(code.root().bindingKey(symbol));
            if(binding!=null)return binding;
            if(symbol.reference!=null) { code=symbol.reference.context; symbol=symbol.reference.symbol; continue; }
            if(symbol.definition!=null) { code=symbol.definition; symbol=symbol.origin; continue; }
            if(code.root().syntaxDefinition!=null) { code=code.root().syntaxDefinition; continue; }
            return symbol.name;
        }
    }
    static Code syntaxContext(Code code,Datum.Symbol symbol) {
        return code.resolveReference(symbol)==null&&code.root().syntaxDefinition!=null ? code.root().syntaxDefinition : code;
    }
    private static final class BindingUses {
        final BindingUses parent;
        final java.util.Map<Code,java.util.IdentityHashMap<Datum.Symbol,Object>> references=new java.util.IdentityHashMap<>();
        BindingUses(BindingUses parent) { this.parent=parent; }
        void remember(Code context,Datum.Symbol symbol) {
            references.computeIfAbsent(context,unused->new java.util.IdentityHashMap<>())
                .putIfAbsent(symbol,resolveBindingIdentity(context,symbol));
            if(parent!=null)parent.remember(context,symbol);
        }
        void validate(Source.Span span) {
            for(java.util.Map.Entry<Code,java.util.IdentityHashMap<Datum.Symbol,Object>> scope:references.entrySet())
                for(java.util.Map.Entry<Datum.Symbol,Object> use:scope.getValue().entrySet())
                    if(!use.getValue().equals(resolveBindingIdentity(scope.getKey(),use.getKey())))
                        throw new Source.Error("syntax","Definition changes an identifier already used during expansion: "+use.getKey().name,span);
            if(parent!=null)parent.validate(span);
        }
    }
    static void expansionUse(Code code,Datum datum) {
        if(datum.value instanceof Datum.Symbol)expansionUse(code,(Datum.Symbol)datum.value);
    }
    static void expansionUse(Code code,Datum.Symbol symbol) {
        Code root=code.root();
        while(root.expansionUses==null&&root.syntaxDefinition!=null)root=root.syntaxDefinition.root();
        BindingUses uses=root.expansionUses;
        if(uses!=null) {
            // Transformer-local variables stay local; free references use the definition region.
            uses.remember(syntaxContext(code,symbol),symbol);
        }
    }
    static PatternBinding findPattern(Code code,Datum.Symbol symbol) {
        while(true) {
            for(Code scope=code;scope!=null;scope=scope.parent) {
                Object key=scope.bindingKey(symbol);
                if(scope.macros.containsKey(key)||scope.records.containsKey(key))return null;
                if(scope.boundBindings.containsKey(symbol.boundKey)&&scope.locals.contains(key))return null;
                if(scope.pattern(symbol)!=null)return scope.pattern(symbol);
                if(scope.locals.contains(key))return null;
            }
            if(symbol.reference!=null) { code=symbol.reference.context; symbol=symbol.reference.symbol; continue; }
            if(symbol.definition==null)return null;
            code=symbol.definition; symbol=symbol.origin;
        }
    }
    private static Transformer findMacro(Code code, Datum.Symbol symbol) {
        while (true) {
            for (Code scope = code; scope != null; scope = scope.parent) {
                Object key=scope.bindingKey(symbol);
                if (scope.locals.contains(key)) return null;
                if (scope.macros.containsKey(key)) return scope.macros.get(key);
                if (scope.pattern(symbol)!=null) return null;
            }
            Binding binding = code.globals.get(code.root().bindingKey(symbol));
            if (binding != null) return binding.transformer;
            if (symbol.reference != null) { code=symbol.reference.context; symbol=symbol.reference.symbol; continue; }
            if (symbol.definition == null) return null;
            code = symbol.definition; symbol = symbol.origin;
        }
    }
    private Datum expand(Datum datum, Code code) {
        while (true) {
            checkCancelled(code,datum.span);
            Transformer macro=null; boolean assignment=false; Datum keyword=datum;
            if(datum.value instanceof Datum.Symbol) {
                macro=findMacro(code,(Datum.Symbol)datum.value);
                if(macro!=null&&!macro.identifierUses())break;
            } else if(datum.value instanceof Datum.Form) {
                List<Datum> parts=((Datum.Form)datum.value).elements;
                if(parts.isEmpty())break;
                if(parts.get(0).value instanceof Datum.Symbol) {
                    keyword=parts.get(0); macro=findMacro(code,(Datum.Symbol)keyword.value);
                }
                if(macro==null&&coreHead(code,parts.get(0)).equals("set!")&&parts.size()>1
                        &&parts.get(1).value instanceof Datum.Symbol) {
                    keyword=parts.get(1); macro=findMacro(code,(Datum.Symbol)keyword.value); assignment=true;
                }
            } else break;
            if (macro == null) break;
            expansionUse(code,keyword);
            if (++expansions > 4096) throw new Source.Error("restriction", "Macro expansion limit exceeded", datum.span);
            Source.Expansion event=new Source.Expansion(((Datum.Symbol)keyword.value).name,datum.span,macro.definition());
            try {
                Datum output=assignment ? macro.assign(datum,code) : macro.expand(datum,code);
                CompilationInspector.expanded(event,datum,output);
                datum=new ExpansionSources(event,code).copy(output,0);
            } catch(Source.Error failure) { throw failure.expanded(event); }
        }
        return datum;
    }
    private static final class ExpansionSources {
        final Source.Expansion event;
        final Code code;
        final java.util.IdentityHashMap<Datum,Datum> data=new java.util.IdentityHashMap<>();
        final java.util.IdentityHashMap<Source.Span,Source.Span> positions=new java.util.IdentityHashMap<>();
        int work;
        ExpansionSources(Source.Expansion event,Code code) { this.event=event; this.code=code; }
        Datum copy(Datum datum,int depth) {
            checkCancelled(code,datum.span);
            if(++work>100_000 || depth>256)
                throw new Source.Error("restriction","Expansion source structure limit exceeded",datum.span);
            Datum cached=data.get(datum); if(cached!=null)return cached;
            Object value=datum.value;
            if(value instanceof Datum.Form || value instanceof Datum.Vector) {
                List<Datum> elements=value instanceof Datum.Form ? ((Datum.Form)value).elements : ((Datum.Vector)value).elements;
                List<Datum> parts=new ArrayList<>();
                for(Datum element:elements)parts.add(copy(element,depth+1));
                Datum tail=value instanceof Datum.Form ? ((Datum.Form)value).tail : null;
                value=value instanceof Datum.Vector ? new Datum.Vector(parts) : new Datum.Form(parts,tail==null?null:copy(tail,depth+1));
            }
            Datum result=new Datum(value,positions.computeIfAbsent(datum.span,span->span.expanded(event)));
            data.put(datum,result); return result;
        }
    }
    private List<Datum> expandBody(List<Datum> body, Code code) {
        Code root=code.root(); BindingUses previous=root.expansionUses;
        BindingUses uses=new BindingUses(previous); root.expansionUses=uses;
        try {
        java.util.Deque<Datum> pending = new java.util.ArrayDeque<>(body);
        List<Datum> result = new ArrayList<>(); boolean expressionSeen = false;
        while (!pending.isEmpty()) {
            Datum datum = expand(pending.removeFirst(), code);
            if (datum.value instanceof Datum.Form && !((Datum.Form) datum.value).elements.isEmpty()) {
                List<Datum> parts = proper(datum); String head = coreHead(code, parts.get(0));
                if (head.equals("begin")) {
                    expansionUse(code,parts.get(0));
                    if(expressionSeen&&parts.size()==1&&code.strict&&!code.topLevelProgram)throw error("Empty begin after a body expression",datum.span);
                    for (int i = parts.size() - 1; i >= 1; i--) pending.addFirst(parts.get(i));
                    continue;
                }
                if(head.equals("let-syntax")||head.equals("letrec-syntax")) {
                    expansionUse(code,parts.get(0));
                    if(expressionSeen&&parts.size()==2&&code.strict&&!code.topLevelProgram)throw error("Empty syntax body after a body expression",datum.span);
                    List<Datum> scoped=localSyntax(parts,code,head.equals("letrec-syntax"),datum.span);
                    for(int i=scoped.size()-1;i>=0;i--)pending.addFirst(scoped.get(i));
                    continue;
                }
                if (head.equals("define-enumeration")) {
                    expansionUse(code,parts.get(0));
                    if (expressionSeen && !code.interaction && !code.topLevelProgram) throw error("Enumeration definitions must precede expressions",datum.span);
                    pending.addFirst(Enumerations.declare(datum,code));
                    uses.validate(parts.get(1).span); continue;
                }
                if (head.equals("define-record-type") || head.equals("define-condition-type")) {
                    expansionUse(code,parts.get(0));
                    if (expressionSeen && !code.interaction && !code.topLevelProgram) throw error("Record definitions must precede expressions", datum.span);
                    List<Datum> definitions = head.equals("define-condition-type")
                        ? RecordSyntax.declareCondition(datum,code) : RecordSyntax.declare(datum, code);
                    uses.validate(parts.get(1).span);
                    for (int i = definitions.size() - 1; i >= 0; i--) pending.addFirst(definitions.get(i));
                    continue;
                }
                if (head.equals("define-syntax")) {
                    expansionUse(code,parts.get(0));
                    if (expressionSeen && !code.interaction && !code.topLevelProgram) throw error("Syntax definitions must precede expressions", datum.span);
                    arity(parts, 3, datum.span); symbol(parts.get(1));
                    Object key = ((Datum.Symbol) parts.get(1).value).key;
                    Datum.Symbol name=(Datum.Symbol)parts.get(1).value;
                    if ((!code.interaction && (code.macros.containsKey(key)||code.boundBindings.containsKey(name.boundKey)))
                            || code.records.containsKey(key) || code.locals.contains(key)) throw error("Duplicate syntax binding", datum.span);
                    Transformer transformer = Transformer.parse(parts.get(2), code);
                    if (code.parent == null && code.strict) {
                        if (code.globalDefinitionExists(name)) throw error("Definition conflicts with imported binding", datum.span);
                        Binding binding = new Binding(symbol(parts.get(1)), null, null, code);
                        binding.transformer = transformer; code.globals.put(key, binding);
                    } else code.macros.put(key, transformer);
                    code.bind(name);
                    uses.validate(parts.get(1).span);
                    continue;
                }
                if (head.equals("define")) {
                    expansionUse(code,parts.get(0));
                    if (expressionSeen && !code.interaction && !code.topLevelProgram) throw error("Definitions must precede body expressions", datum.span);
                    if (parts.size() < 2 || parts.size() == 2 && !(parts.get(1).value instanceof Datum.Symbol))
                        throw error("Malformed definition", datum.span);
                    if (code.parent != null) {
                        Datum name = parts.get(1);
                        if (name.value instanceof Datum.Form) {
                            List<Datum> declaration = ((Datum.Form) name.value).elements;
                            if (declaration.isEmpty()) throw error("Missing procedure name", name.span);
                            name = declaration.get(0);
                        }
                        symbol(name); Object key = ((Datum.Symbol) name.value).key;
                        if (code.boundBindings.containsKey(((Datum.Symbol)name.value).boundKey)
                                || code.locals.contains(key) || code.macros.containsKey(key) || code.records.containsKey(key)) throw error("Duplicate local binding", name.span);
                        code.locals.add(key);
                        code.bind((Datum.Symbol)name.value);
                    } else if (code.strict) {
                        Datum name = parts.get(1);
                        if (name.value instanceof Datum.Form) {
                            List<Datum> declaration = ((Datum.Form) name.value).elements;
                            if (declaration.isEmpty()) throw error("Missing procedure name", name.span);
                            name = declaration.get(0);
                        }
                        symbol(name); Object key = ((Datum.Symbol) name.value).key;
                        if (code.boundBindings.containsKey(((Datum.Symbol)name.value).boundKey)
                                || code.globalDefinitionExists((Datum.Symbol)name.value)||code.macros.containsKey(key)) throw error("Duplicate or imported definition: " + symbol(name), name.span);
                        code.globals.put(key, new Binding(symbol(name), null, null, code));
                        code.bind((Datum.Symbol)name.value);
                    }
                    uses.validate(parts.get(1).span);
                } else expressionSeen = true;
            } else expressionSeen = true;
            result.add(datum);
        }
        return result;
        } finally { root.expansionUses=previous; }
    }
    private void expression(Code code, Datum datum, boolean tail, boolean definitions) {
        checkCancelled(code,datum.span);
        if (++nesting > 256) { nesting--; throw new Source.Error("restriction", "Compilation nesting limit exceeded", datum.span); }
        try {
        datum = expand(datum, code);
        Object value = datum.value;
        Source.Span span = datum.span;
        if (value instanceof GuardDispatch) {
            GuardDispatch dispatch = (GuardDispatch) value;
            conditional(code, dispatch.clauses, dispatch.unmatched, tail, span);
            return;
        }
        if(value instanceof Datum.PatternScope) {
            Datum.PatternScope scope=(Datum.PatternScope)value; List<Object> keys=new ArrayList<>();
            for(Datum name:scope.names)keys.add(((Datum.Symbol)name.value).key);
            Code inner=new Code(keys,code);
            for(Datum name:scope.names) {
                Datum.Symbol symbol=(Datum.Symbol)name.value;
                inner.patterns.put(symbol.boundKey,new PatternBinding(inner,symbol.key,scope.depths.get(symbol.boundKey)));
            }
            expression(inner,scope.body,true); emit(inner,Op.RETURN,null,span);
            emit(code,Op.CLOSURE,inner,span);
            for(Datum initializer:scope.values)expression(code,initializer,false);
            emit(code,tail?Op.TAILCALL:Op.CALL,scope.values.size(),span); return;
        }
        if (value instanceof RecordSyntax.Initializer) {
            RecordSyntax.Initializer initializer = (RecordSyntax.Initializer)value;
            Code owner = initializer.record.definition;
            Binding global = owner.parent == null && owner.strict ? owner.globals.remove(initializer.record.key) : null;
            RecordSyntax local = owner.records.remove(initializer.record.key);
            try { expression(code,initializer.expression,tail); }
            finally {
                if (global != null) owner.globals.put(initializer.record.key,global);
                if (local != null) owner.records.put(initializer.record.key,local);
            }
            return;
        }
        if (value instanceof Datum.Builtin) {
            Binding binding = ((Datum.Builtin)value).binding;
            code.globals.put(binding,binding);
            if(binding.owner!=null&&binding.owner!=code.root())code.root().dependencies.add(binding.owner);
            emit(code,Op.LOAD,binding,span); return;
        }
        if (value instanceof Datum.Recursive) {
            Datum.Recursive binding = (Datum.Recursive) value;
            Code inner = new Code(List.of(), code);
            for (Datum name : binding.names) { inner.locals.add(((Datum.Symbol) name.value).key); inner.bind((Datum.Symbol)name.value); }
            for (Datum initializer : binding.values) expression(inner, initializer, false);
            for (int i = binding.names.size() - 1; i >= 0; i--) {
                emit(inner, Op.INIT_LOCAL, new Address(0, i), span); emit(inner, Op.POP, null, span);
            }
            // A separate body scope gives internal definitions their own locations.
            expression(inner, application(List.of(lambda(List.of(), binding.body, span)), span), true);
            emit(inner, Op.RETURN, null, span);
            emit(code, Op.CLOSURE, inner, span); emit(code, tail ? Op.TAILCALL : Op.CALL, 0, span);
            return;
        }
        if (value instanceof Datum.Symbol) {
            expansionUse(code,datum);
            if(findPattern(code,(Datum.Symbol)value)!=null)throw error("Pattern variable outside a syntax template",span);
            if (RecordSyntax.find(code,(Datum.Symbol)value) != null) throw error("Record name used as a value",span);
            String name = ((Datum.Symbol) value).name;
            Address address = resolveSymbol(code, (Datum.Symbol) value);
            emit(code, address == null ? Op.LOAD : Op.LOCAL, address == null ? globalOperand(code, (Datum.Symbol) value, span) : address, span);
            return;
        }
        if (value instanceof Datum.Vector) throw error("Vector literal requires quote", span);
        if (!(value instanceof Datum.Form)) { emit(code, Op.CONST, Value.fromJava(value), span); return; }
        if (((Datum.Form) value).tail != null) throw error("Application must be a proper list", span);
        List<Datum> xs = ((Datum.Form) value).elements;
        if (xs.isEmpty()) throw error("Empty application", span);
        String keyword = coreHead(code, xs.get(0));
        expansionUse(code,xs.get(0));
        switch (keyword) {
            case "record-type-descriptor": case "record-constructor-descriptor":
                arity(xs,2,span); symbol(xs.get(1));
                RecordSyntax record = RecordSyntax.find(code,(Datum.Symbol)xs.get(1).value);
                if (record == null) throw error("Unknown record name",xs.get(1).span);
                expression(code,record.reference(keyword.equals("record-type-descriptor")),tail); return;
            case "define-record-type": case "define-condition-type": case "define-enumeration":
                throw error("Definition outside body prefix",span);
            case "library": case "import": case "export":
                throw new Source.Error("unsupported", "Standard form is not implemented yet: " + keyword, span);
            case "syntax-rules": expression(code,syntaxRulesExpression(xs,span),tail); return;
            case "identifier-syntax": expression(code,identifierSyntaxExpression(code,xs,span),tail); return;
            case "syntax":
                arity(xs,2,span); syntaxTemplate(code,xs.get(1),tail); return;
            case "syntax-case": syntaxCase(code,xs,tail,span); return;
            case "with-syntax": expression(code,withSyntax(xs,span),tail); return;
            case "quasisyntax": {
                arity(xs,2,span); List<Datum> bindings=new ArrayList<>();
                Datum template=quasisyntax(code,xs.get(1),1,bindings,false,0).get(0);
                Datum result=application(List.of(identifier("syntax",span),template),span);
                if(!bindings.isEmpty())result=application(List.of(identifier("with-syntax",span),application(bindings,span),result),span);
                expression(code,result,tail); return;
            }
            case "unsyntax": case "unsyntax-splicing": throw error("Unsyntax outside quasisyntax",span);
            case "endianness":
                arity(xs, 2, span); String order = symbol(xs.get(1));
                if (!order.equals("big") && !order.equals("little")) throw error("Expected big or little endianness", span);
                emit(code, Op.CONST, new Value.Sym(order), span); return;
            case "buffer-mode": case "eol-style": case "error-handling-mode": {
                arity(xs,2,span); String option=symbol(xs.get(1));
                List<String> allowed=keyword.equals("buffer-mode") ? List.of("none","line","block")
                    : keyword.equals("eol-style") ? List.of("none","lf","cr","crlf","nel","crnel","ls")
                    : List.of("ignore","raise","replace");
                if(!allowed.contains(option))throw error("Unknown "+keyword+" option",span);
                emit(code,Op.CONST,new Value.Sym(option),span); return;
            }
            case "file-options":
                emit(code,Op.CONST,Enumerations.fileOptions(xs.subList(1,xs.size())),span); return;
            case "let-syntax": case "letrec-syntax": {
                if(xs.size()<3)throw error("Syntax expression requires a nonempty body",span);
                sequence(code,localSyntax(xs,code,keyword.equals("letrec-syntax"),span),tail,span); return;
            }
            case "define-syntax": throw error("Syntax definition outside body prefix", span);
            case "let": case "let*": case "letrec": case "letrec*":
                expression(code, bindingForm(keyword, xs, span), tail); return;
            case "let-values": case "let*-values":
                expression(code, valueBindings(keyword, xs, span), tail); return;
            case "and": case "or": logical(code, keyword, xs.subList(1, xs.size()), tail, span); return;
            case "cond":
                if (xs.size() < 2) throw error("cond requires at least one clause", span);
                conditional(code, xs.subList(1, xs.size()), null, tail, span); return;
            case "case": expression(code, caseForm(code, xs, span), tail); return;
            case "when": case "unless":
                if (xs.size() < 3) throw error("Expected test and a nonempty body", span);
                expression(code, application(List.of(identifier("if", span), xs.get(1),
                    keyword.equals("when") ? begin(xs.subList(2, xs.size()), span) : new Datum(Value.UNSPECIFIED, span),
                    keyword.equals("unless") ? begin(xs.subList(2, xs.size()), span) : new Datum(Value.UNSPECIFIED, span)), span), tail);
                return;
            case "quasiquote":
                arity(xs, 2, span); expression(code, quasiquote(code,xs.get(1), 1), tail); return;
            case "delay":
                arity(xs,2,span);
                expression(code,application(List.of(new Datum(new Datum.Builtin("%make-promise"),span),
                    lambda(List.of(),List.of(xs.get(1)),span)),span),tail); return;
            case "unquote": case "unquote-splicing": throw error("Unquote outside quasiquote", span);
            case "do": expression(code, doForm(xs, span), tail); return;
            case "guard": expression(code, guardForm(xs, span), tail); return;
            case "assert":
                arity(xs, 2, span);
                logical(code, "or", List.of(xs.get(1),
                    application(List.of(control(Engine.Control.ASSERTION_VIOLATION, span), new Datum(Value.FALSE, span),
                        new Datum(new Value.Str("Assertion failed", false), span), new Datum(quoted(xs.get(1)), span)), span)), tail, span);
                return;
            case "quote":
                arity(xs, 2, span); emit(code, Op.CONST, quoted(xs.get(1)), span); return;
            case "begin":
                if(xs.size()==1&&code.strict)throw error("Begin expression requires an expression",span);
                sequence(code, xs.subList(1, xs.size()), tail, span); return;
            case "if": {
                if (xs.size() != 3 && xs.size() != 4) throw error("if expects 2 or 3 operands", span);
                expression(code, xs.get(1), false);
                int branch = emit(code, Op.BRANCH_FALSE, 0, span);
                expression(code, xs.get(2), tail);
                int jump = emit(code, Op.JUMP, 0, span);
                code.instructions.get(branch).arg = code.instructions.size();
                if (xs.size() == 4) expression(code, xs.get(3), tail);
                else emit(code, Op.CONST, Value.UNSPECIFIED, span);
                code.instructions.get(jump).arg = code.instructions.size();
                return;
            }
            case "lambda": {
                if (xs.size() < 3) throw error("lambda needs parameters and body", span);
                closure(code, xs.get(1), xs.subList(2, xs.size()), span); return;
            }
            case "case-lambda":
                for (Datum clause : xs.subList(1, xs.size())) {
                    List<Datum> parts = proper(clause);
                    if (parts.size() < 2) throw error("case-lambda clause requires formals and body", clause.span);
                    closure(code, parts.get(0), parts.subList(1, parts.size()), clause.span);
                }
                emit(code, Op.CASE_LAMBDA, xs.size() - 1, span); return;
            case "define": {
                if (!definitions) throw error("Definition outside a body definition context", span);
                if (xs.size() < 2) throw error("define needs a name", span);
                String name;
                if (xs.get(1).value instanceof Datum.Form) {
                    List<Datum> declaration = ((Datum.Form) xs.get(1).value).elements;
                    if (declaration.isEmpty()) throw error("Missing procedure name", span);
                    name = symbol(declaration.get(0));
                    closure(code, new Datum(new Datum.Form(declaration.subList(1, declaration.size()), ((Datum.Form) xs.get(1).value).tail), span),
                        xs.subList(2, xs.size()), span);
                } else {
                    name = symbol(xs.get(1));
                    if (xs.size() == 2) emit(code,Op.CONST,Value.UNSPECIFIED,span);
                    else { arity(xs, 3, span); expression(code, xs.get(2), false); }
                }
                if (code.parent == null) {
                    if (!code.instructions.isEmpty()) {
                        Instruction valueInstruction = code.instructions.get(code.instructions.size() - 1);
                        if (valueInstruction.op == Op.CLOSURE) ((Code) valueInstruction.arg).name(name);
                    }
                    Datum declaration = xs.get(1).value instanceof Datum.Form ? ((Datum.Form) xs.get(1).value).elements.get(0) : xs.get(1);
                    emit(code, Op.DEFINE, globalOperand(code, (Datum.Symbol) declaration.value, span), span);
                }
                else {
                    Address address = code.resolve(((Datum.Symbol) (xs.get(1).value instanceof Datum.Form
                        ? ((Datum.Form) xs.get(1).value).elements.get(0) : xs.get(1)).value).key);
                    if (address == null || address.depth != 0) throw error("Definition outside body prefix", span);
                    emit(code, Op.INIT_LOCAL, address, span);
                }
                return;
            }
            case "set!":
                arity(xs, 3, span); String name = symbol(xs.get(1));
                if(findPattern(code,(Datum.Symbol)xs.get(1).value)!=null)throw error("Cannot assign a pattern variable",span);
                expression(code, xs.get(2), false);
                Address address = resolveSymbol(code, (Datum.Symbol) xs.get(1).value);
                Object operand = address == null ? globalOperand(code, (Datum.Symbol) xs.get(1).value, span) : address;
                if (operand instanceof Binding && ((Binding) operand).owner != code.root())
                    throw error("Cannot assign an imported binding: " + name, span);
                if (operand instanceof Binding) ((Binding) operand).assignment = span;
                emit(code, address == null ? Op.SET : Op.STORE_LOCAL,
                    operand, span); return;
            default:
                for (Datum x : xs) expression(code, x, false);
                emit(code, tail ? Op.TAILCALL : Op.CALL, xs.size() - 1, span);
        }
        } finally { nesting--; }
    }

    private void syntaxTemplate(Code code,Datum datum,boolean tail) {
        SyntaxTemplate template=new SyntaxTemplate(datum,code);
        emit(code,Op.CONST,new Primitives.Native(template.bindings.size(),template.bindings.size(),template::render),datum.span);
        for(PatternBinding binding:template.bindings) {
            int depth=0; Code scope=code;
            while(scope!=null&&scope!=binding.owner) { depth++; scope=scope.parent; }
            if(scope==null)throw error("Pattern variable escaped its defining scope",datum.span);
            emit(code,Op.LOCAL,new Address(depth,scope.locals.indexOf(binding.key)),datum.span);
        }
        emit(code,tail?Op.TAILCALL:Op.CALL,template.bindings.size(),datum.span);
    }
    private void syntaxCase(Code code,List<Datum> xs,boolean tail,Source.Span span) {
        if(xs.size()<3)throw error("syntax-case requires an expression and literals",span);
        List<Datum> literals=proper(xs.get(2));
        Datum input=new Datum(Datum.Symbol.fresh("syntax-input"),span);
        Datum failure=new Datum(new Primitives.Native(1,1,(a,s)-> {
            throw new Source.Error("syntax","No syntax-case pattern matched",s,
                new Value.Condition(List.of(Conditions.simple("&syntax",List.of(a.get(0),Value.FALSE)),
                    Conditions.simple("&message",List.of(new Value.Str("No syntax-case pattern matched",false))))));
        }),span);
        Datum rest=application(List.of(failure,input),span);
        for(int i=xs.size()-1;i>=3;i--) {
            List<Datum> clause=proper(xs.get(i));
            if(clause.size()!=2&&clause.size()!=3)throw error("syntax-case clause requires pattern, optional fender, and output",xs.get(i).span);
            SyntaxPattern pattern=new SyntaxPattern(clause.get(0),literals,code);
            Datum next=new Datum(Datum.Symbol.fresh("syntax-next"),span);
            Datum matched=new Datum(Datum.Symbol.fresh("syntax-match"),span);
            Datum advance=application(List.of(next),span);
            Datum output=clause.get(clause.size()-1);
            if(clause.size()==3)output=application(List.of(identifier("if",span),clause.get(1),output,advance),span);
            List<Datum> names=new ArrayList<>(),values=new ArrayList<>(); int index=0;
            for(Object key:pattern.variables.keySet()) {
                names.add(new Datum(symbolInPattern(clause.get(0),key),span)); final int slot=index++;
                Datum extract=new Datum(new Primitives.Native(1,1,(a,s)->((Value.Vec)a.get(0)).ref(slot)),span);
                values.add(application(List.of(extract,matched),span));
            }
            Datum scope=new Datum(new Datum.PatternScope(names,values,pattern.variables,output),span);
            Datum select=application(List.of(identifier("if",span),matched,scope,advance),span);
            Datum match=application(List.of(new Datum(new Primitives.Native(1,1,(a,s)->pattern.match(a.get(0),s)),span),input),span);
            Datum attempt=application(List.of(lambda(List.of(matched),List.of(select),span),match),span);
            rest=application(List.of(lambda(List.of(next),List.of(attempt),span),lambda(List.of(),List.of(rest),span)),span);
        }
        // Validate the literal list even when syntax-case has no clauses.
        if(xs.size()==3)new SyntaxPattern(new Datum(new Datum.Core("_"),span),literals,code);
        expression(code,application(List.of(lambda(List.of(input),List.of(rest),span),xs.get(1)),span),tail);
    }
    private Datum.Symbol symbolInPattern(Datum pattern,Object key) {
        if(pattern.value instanceof Datum.Symbol&&((Datum.Symbol)pattern.value).boundKey.equals(key))return (Datum.Symbol)pattern.value;
        if(pattern.value instanceof Datum.Form||pattern.value instanceof Datum.Vector) {
            for(Datum element:SyntaxPattern.elements(pattern)) {
                Datum.Symbol found=symbolInPattern(element,key); if(found!=null)return found;
            }
            if(pattern.value instanceof Datum.Form&&((Datum.Form)pattern.value).tail!=null)
                return symbolInPattern(((Datum.Form)pattern.value).tail,key);
        }
        return null;
    }
    private Datum withSyntax(List<Datum> xs,Source.Span span) {
        if(xs.size()<3)throw error("with-syntax requires bindings and body",span);
        List<Datum> patterns=new ArrayList<>(),values=new ArrayList<>();
        values.add(new Datum(INTRINSICS.get("list"),span));
        for(Datum binding:proper(xs.get(1))) {
            List<Datum> pair=proper(binding); arity(pair,2,binding.span); patterns.add(pair.get(0)); values.add(pair.get(1));
        }
        List<Datum> body=new ArrayList<>(List.of(identifier("let",span),new Datum(new Datum.Form(List.of()),span)));
        body.addAll(xs.subList(2,xs.size()));
        Datum clause=application(List.of(application(patterns,span),application(body,span)),span);
        return application(List.of(identifier("syntax-case",span),application(values,span),new Datum(new Datum.Form(List.of()),span),clause),span);
    }
    private Datum syntaxRulesExpression(List<Datum> xs,Source.Span span) {
        if(xs.size()<2)throw error("syntax-rules requires literal identifiers",span);
        Datum input=new Datum(Datum.Symbol.fresh("rules-input"),span);
        List<Datum> form=new ArrayList<>(List.of(identifier("syntax-case",span),input,xs.get(1)));
        for(Datum rule:xs.subList(2,xs.size())) {
            List<Datum> clause=proper(rule); arity(clause,2,rule.span);
            if(!(clause.get(0).value instanceof Datum.Form))throw error("syntax-rules requires a keyword pattern",rule.span);
            Datum.Form pattern=(Datum.Form)clause.get(0).value;
            if(pattern.elements.isEmpty()||!(pattern.elements.get(0).value instanceof Datum.Symbol))
                throw error("syntax-rules keyword must be an identifier",rule.span);
            List<Datum> parts=new ArrayList<>(pattern.elements); parts.set(0,identifier("_",span));
            form.add(application(List.of(new Datum(new Datum.Form(parts,pattern.tail),rule.span),
                application(List.of(identifier("syntax",span),clause.get(1)),span)),rule.span));
        }
        return lambda(List.of(input),List.of(application(form,span)),span);
    }
    private Datum identifierSyntaxExpression(Code code,List<Datum> xs,Source.Span span) {
        if(xs.size()!=2&&xs.size()!=3)throw error("identifier-syntax requires getter and optional setter",span);
        Datum input=new Datum(Datum.Symbol.fresh("identifier-input"),span);
        Datum id=new Datum(Datum.Symbol.fresh("identifier-name"),span);
        Datum arg=new Datum(Datum.Symbol.fresh("identifier-argument"),span);
        Datum literalList=application(List.of(),span),getter=xs.get(1),setter=null;
        if(xs.size()==3) {
            List<Datum> get=proper(xs.get(1)),set=proper(xs.get(2));
            arity(get,2,span); arity(set,2,span); symbol(get.get(0)); id=get.get(0); getter=get.get(1);
            List<Datum> assignment=proper(set.get(0)); arity(assignment,3,span);
            if(!coreHead(code,assignment.get(0)).equals("set!"))throw error("identifier-syntax requires set! pattern",span);
            symbol(assignment.get(1));
            literalList=application(List.of(assignment.get(0)),span);
            setter=application(List.of(set.get(0),application(List.of(identifier("syntax",span),set.get(1)),span)),span);
        }
        Datum quotedId=application(List.of(identifier("syntax",span),id),span);
        Datum predicate=application(List.of(new Datum(new Primitives.Native(1,1,(a,s)->Value.bool(SyntaxObjects.identifier(a.get(0)))),span),quotedId),span);
        Datum read=application(List.of(id,predicate,application(List.of(identifier("syntax",span),getter),span)),span);
        Datum operator=application(List.of(id,arg,identifier("...",span)),span);
        Datum call=application(List.of(getter,arg,identifier("...",span)),span);
        List<Datum> cases=new ArrayList<>(List.of(identifier("syntax-case",span),input,literalList));
        if(setter!=null)cases.add(setter);
        cases.add(read); cases.add(application(List.of(operator,application(List.of(identifier("syntax",span),call),span)),span));
        Datum procedure=lambda(List.of(input),List.of(application(cases,span)),span);
        if(setter==null)return procedure;
        return application(List.of(new Datum(new Primitives.Native(1,1,(a,s)->new SyntaxObjects.VariableTransformer(Primitives.procedure(a.get(0),s))),span),procedure),span);
    }
    private List<Datum> quasisyntax(Code code,Datum datum,int level,List<Datum> bindings,boolean splicing,int nesting) {
        if(nesting>128)throw new Source.Error("restriction","Quasisyntax nesting limit exceeded",datum.span);
        Object value=datum.value;
        if(!(value instanceof Datum.Form||value instanceof Datum.Vector))return List.of(datum);
        List<Datum> elements=SyntaxPattern.elements(datum); List<Datum> result=new ArrayList<>(); int start=0,nextLevel=level;
        if(value instanceof Datum.Form&&!elements.isEmpty()) {
            String keyword=coreHead(code,elements.get(0));
            if(keyword.equals("unsyntax")||keyword.equals("unsyntax-splicing")) {
                if(((Datum.Form)value).tail!=null)throw error("Unsyntax requires a proper form",datum.span);
                if(level==1) {
                    boolean flatten=keyword.equals("unsyntax-splicing");
                    if(!splicing&&(flatten||elements.size()!=2))throw error("Unsyntax arity or splicing outside a sequence",datum.span);
                    for(Datum expression:elements.subList(1,elements.size())) {
                        Datum name=new Datum(Datum.Symbol.fresh("quasisyntax-value"),datum.span);
                        Datum pattern=flatten?application(List.of(name,identifier("...",datum.span)),datum.span):name;
                        bindings.add(application(List.of(pattern,expression),datum.span)); result.add(name);
                        if(flatten)result.add(identifier("...",datum.span));
                    }
                    return result;
                }
                nextLevel--; result.add(elements.get(0)); start=1;
            } else if(keyword.equals("quasisyntax")) {
                arity(elements,2,datum.span); nextLevel++; result.add(elements.get(0)); start=1;
            }
        }
        Datum tail=value instanceof Datum.Form?((Datum.Form)value).tail:null;
        boolean evaluatedTail=false;
        for(int i=start;i<elements.size();i++) {
            String suffix=value instanceof Datum.Form&&i>start?coreHead(code,elements.get(i)):"";
            if(start==0&&(suffix.equals("unsyntax")||suffix.equals("unsyntax-splicing")||suffix.equals("quasisyntax"))) {
                Datum remainder=new Datum(new Datum.Form(elements.subList(i,elements.size()),tail),datum.span);
                tail=quasisyntax(code,remainder,level,bindings,false,nesting+1).get(0); evaluatedTail=true; break;
            }
            result.addAll(quasisyntax(code,elements.get(i),nextLevel,bindings,true,nesting+1));
        }
        if(tail!=null&&!evaluatedTail)tail=quasisyntax(code,tail,level,bindings,false,nesting+1).get(0);
        return List.of(new Datum(value instanceof Datum.Vector?new Datum.Vector(result):new Datum.Form(result,tail),datum.span));
    }

    private void closure(Code target, Datum parameters, List<Datum> body, Source.Span span) {
        List<Object> names = new ArrayList<>();
        Set<Object> unique = new HashSet<>();
        List<Datum> fixed;
        Datum rest;
        if (parameters.value instanceof Datum.Symbol) { fixed = List.of(); rest = parameters; }
        else if (parameters.value instanceof Datum.Form) {
            fixed = ((Datum.Form) parameters.value).elements; rest = ((Datum.Form) parameters.value).tail;
        } else throw error("Expected lambda formals", parameters.span);
        for (Datum d : fixed) {
            String name = symbol(d);
            Object key = ((Datum.Symbol) d.value).key;
            if (!unique.add(((Datum.Symbol)d.value).boundKey)) throw error("Duplicate parameter: " + name, d.span);
            names.add(key);
        }
        Code code = new Code(names, target);
        for(Datum name:fixed)code.bind((Datum.Symbol)name.value);
        if (rest != null) {
            symbol(rest); code.rest = ((Datum.Symbol) rest.value).key;
            if (!unique.add(((Datum.Symbol)rest.value).boundKey)) throw error("Duplicate rest parameter", rest.span);
            code.locals.add(code.rest);
            code.bind((Datum.Symbol)rest.value);
        }
        // R6RS body definitions form a letrec* region inside the formal parameter region.
        Code bodyCode = new Code(List.of(), code);
        bodyCode.debugName = "<body>";
        code.bodyScope = bodyCode;
        finishBody(bodyCode, body, span);
        Source.Span entry = bodyCode.instructions.get(0).span;
        emit(code, Op.CLOSURE, bodyCode, entry);
        emit(code, Op.TAILCALL, 0, entry);
        emit(target, Op.CLOSURE, code, span);
    }
    private void finishBody(Code code, List<Datum> body, Source.Span span) {
        body = expandBody(body, code);
        boolean expressionSeen = false;
        for (Datum form : body) {
            if (form.value instanceof Datum.Form) {
                List<Datum> parts = ((Datum.Form) form.value).elements;
                if (!parts.isEmpty() && coreHead(code, parts.get(0)).equals("define")) {
                    if (expressionSeen) throw error("Internal definitions must precede expressions", form.span);
                    if (parts.size() < 2) throw error("Malformed internal definition", form.span);
                    Datum declaration = parts.get(1);
                    if (declaration.value instanceof Datum.Form) {
                        List<Datum> ds = ((Datum.Form) declaration.value).elements;
                        if (ds.isEmpty()) throw error("Missing procedure name", declaration.span);
                        declaration = ds.get(0);
                    }
                    symbol(declaration);
                    continue;
                }
            }
            expressionSeen = true;
        }
        if (!expressionSeen) throw error("Body requires an expression after definitions", span);
        sequence(code, body, true, span, true);
        emit(code, Op.RETURN, null, span);
    }

    private Datum bindingForm(String kind, List<Datum> xs, Source.Span span) {
        if (kind.equals("let") && xs.size() >= 4 && xs.get(1).value instanceof Datum.Symbol) {
            Datum name = xs.get(1);
            List<Datum> bindings = proper(xs.get(2));
            List<Datum> names = new ArrayList<>(), values = new ArrayList<>();
            for (Datum binding : bindings) {
                List<Datum> pair = proper(binding);
                arity(pair, 2, binding.span); symbol(pair.get(0));
                names.add(pair.get(0)); values.add(pair.get(1));
            }
            // Initializers run outside the recursive procedure's scope.
            Datum producer = new Datum(new Datum.Recursive(List.of(name),
                List.of(lambda(names, xs.subList(3, xs.size()), span)), List.of(name)), span);
            List<Datum> call = new ArrayList<>(); call.add(producer); call.addAll(values);
            return application(call, span);
        }
        if (xs.size() < 3 || !(xs.get(1).value instanceof Datum.Form))
            throw error("Expected binding list and body", span);
        List<Datum> bindings = proper(xs.get(1));
        if (bindings.size() > 128) throw new Source.Error("restriction", "Binding count limit exceeded", span);
        List<Datum> names = new ArrayList<>(), values = new ArrayList<>();
        Set<Object> unique = new HashSet<>();
        for (Datum binding : bindings) {
            if (!(binding.value instanceof Datum.Form)) throw error("Expected binding pair", binding.span);
            List<Datum> pair = proper(binding);
            if (pair.size() != 2) throw error("Expected name and initializer", binding.span);
            String name = symbol(pair.get(0));
            if (!unique.add(((Datum.Symbol) pair.get(0).value).boundKey) && !kind.equals("let*")) throw error("Duplicate binding: " + name, binding.span);
            names.add(pair.get(0)); values.add(pair.get(1));
        }
        List<Datum> body = new ArrayList<>(xs.subList(2, xs.size()));
        if (kind.equals("letrec")) return new Datum(new Datum.Recursive(names, values, body), span);
        if (kind.equals("let*")) {
            // The final empty scope keeps body definitions distinct from the last binding.
            Datum nested = application(List.of(lambda(List.of(), body, span)), span);
            for (int i = names.size() - 1; i >= 0; i--)
                nested = application(List.of(lambda(List.of(names.get(i)), List.of(nested), span), values.get(i)), span);
            return nested;
        }
        if (kind.equals("letrec*")) {
            List<Datum> definitions = new ArrayList<>();
            for (int i = 0; i < names.size(); i++)
                definitions.add(application(List.of(identifier("define", span), names.get(i), values.get(i)), span));
            definitions.add(application(List.of(lambda(List.of(), body, span)), span));
            return application(List.of(lambda(List.of(), definitions, span)), span);
        }
        List<Datum> call = new ArrayList<>();
        call.add(lambda(names, body, span)); call.addAll(values);
        return application(call, span);
    }

    private Datum lambda(List<Datum> parameters, List<Datum> body, Source.Span span) {
        return lambdaFormals(application(parameters, span), body, span);
    }
    private Datum lambdaFormals(Datum parameters, List<Datum> body, Source.Span span) {
        List<Datum> parts = new ArrayList<>();
        parts.add(identifier("lambda", span)); parts.add(parameters); parts.addAll(body);
        return application(parts, span);
    }
    private List<Datum> proper(Datum d) {
        if (!(d.value instanceof Datum.Form) || ((Datum.Form) d.value).tail != null)
            throw error("Expected proper syntax list", d.span);
        return ((Datum.Form) d.value).elements;
    }
    private Datum fresh(Source.Span span) { return new Datum(Datum.Symbol.fresh("temporary"), span); }
    private List<Datum> localSyntax(List<Datum> form,Code code,boolean recursive,Source.Span span) {
        if(form.size()<2)throw error("Expected syntax bindings",span);
        List<Datum> bindings=proper(form.get(1));
        if(bindings.size()>128)throw new Source.Error("restriction","Syntax binding count limit exceeded",span);
        if(bindings.isEmpty())return new ArrayList<>(form.subList(2,form.size()));
        java.util.Map<Object,Object> keys=new java.util.LinkedHashMap<>();
        for(Datum binding:bindings) {
            List<Datum> pair=proper(binding); arity(pair,2,binding.span); symbol(pair.get(0));
            if(keys.put(((Datum.Symbol)pair.get(0).value).boundKey,new Object())!=null)throw error("Duplicate syntax binding",binding.span);
        }
        Datum.Symbol.LexicalScope scope=new Datum.Symbol.LexicalScope(java.util.Map.of(),keys);
        for(Datum binding:bindings) {
            List<Datum> pair=proper(binding);
            Datum expression=recursive?syntaxScope(pair.get(1),scope,0):pair.get(1);
            code.macros.put(keys.get(((Datum.Symbol)pair.get(0).value).boundKey),Transformer.parse(expression,code));
        }
        List<Datum> body=new ArrayList<>();
        for(Datum datum:form.subList(2,form.size()))body.add(syntaxScope(datum,scope,0));
        return body;
    }
    private Datum syntaxScope(Datum datum,Datum.Symbol.LexicalScope scope,int depth) {
        if(libraries!=null)libraries.checkCancelled(datum.span);
        if(++syntaxWork>1_048_576||depth>256)throw new Source.Error("restriction","Lexical syntax scope structural limit exceeded",datum.span);
        Object value=datum.value;
        if(value instanceof Datum.Symbol)return new Datum(Datum.Symbol.scoped((Datum.Symbol)value,scope),datum.span);
        if(value instanceof Datum.Form||value instanceof Datum.Vector) {
            List<Datum> parts=new ArrayList<>();
            for(Datum part:SyntaxPattern.elements(datum))parts.add(syntaxScope(part,scope,depth+1));
            Datum tail=value instanceof Datum.Form?((Datum.Form)value).tail:null;
            return new Datum(value instanceof Datum.Vector?new Datum.Vector(parts)
                :new Datum.Form(parts,tail==null?null:syntaxScope(tail,scope,depth+1)),datum.span);
        }
        return datum;
    }
    private Datum begin(List<Datum> body, Source.Span span) {
        if(body.isEmpty())return new Datum(Value.UNSPECIFIED,span);
        List<Datum> parts = new ArrayList<>(); parts.add(identifier("begin", span)); parts.addAll(body);
        return application(parts, span);
    }
    private Datum intrinsic(String name, Source.Span span) { return new Datum(INTRINSICS.get(name), span); }
    private Datum control(Engine.Control kind, Source.Span span) { return new Datum(new Engine.ControlProcedure(kind), span); }
    private Datum callIntrinsic(String name, List<Datum> args, Source.Span span) {
        List<Datum> parts = new ArrayList<>(); parts.add(intrinsic(name, span)); parts.addAll(args);
        return application(parts, span);
    }
    private void logical(Code code, String kind, List<Datum> operands, boolean tail, Source.Span span) {
        if (operands.isEmpty()) { emit(code, Op.CONST, Value.bool(kind.equals("and")), span); return; }
        List<Integer> exits = new ArrayList<>();
        for (int i = 0; i < operands.size() - 1; i++) {
            expression(code, operands.get(i), false); emit(code, Op.DUP, null, span);
            int branch = emit(code, Op.BRANCH_FALSE, 0, span);
            if (kind.equals("or")) {
                exits.add(emit(code, Op.JUMP, 0, span));
                code.instructions.get(branch).arg = code.instructions.size();
            } else exits.add(branch);
            emit(code, Op.POP, null, span);
        }
        expression(code, operands.get(operands.size() - 1), tail);
        for (int exit : exits) code.instructions.get(exit).arg = code.instructions.size();
    }
    private void conditional(Code code, List<Datum> clauses, Datum unmatched, boolean tail, Source.Span span) {
        List<Integer> exits = new ArrayList<>(); boolean otherwise = false;
        for (int i = 0; i < clauses.size(); i++) {
            List<Datum> clause = proper(clauses.get(i));
            if (clause.isEmpty()) throw error("Empty cond clause", clauses.get(i).span);
            if (coreHead(code, clause.get(0)).equals("else")) {
                if (i != clauses.size() - 1 || clause.size() < 2) throw error("else must be last and have a body", clauses.get(i).span);
                sequence(code, clause.subList(1, clause.size()), tail, span); otherwise = true; break;
            }
            expression(code, clause.get(0), false); emit(code, Op.DUP, null, span);
            int branch = emit(code, Op.BRANCH_FALSE, 0, span);
            if (clause.size() > 1 && coreHead(code, clause.get(1)).equals("=>")) {
                arity(clause, 3, clauses.get(i).span);
                expression(code, clause.get(2), false); emit(code, Op.SWAP, null, span);
                emit(code, tail ? Op.TAILCALL : Op.CALL, 1, span);
            } else if (clause.size() > 1) {
                emit(code, Op.POP, null, span); sequence(code, clause.subList(1, clause.size()), tail, span);
            }
            exits.add(emit(code, Op.JUMP, 0, span));
            code.instructions.get(branch).arg = code.instructions.size(); emit(code, Op.POP, null, span);
        }
        if (!otherwise) {
            if (unmatched == null) emit(code, Op.CONST, Value.UNSPECIFIED, span);
            else expression(code, unmatched, tail);
        }
        for (int exit : exits) code.instructions.get(exit).arg = code.instructions.size();
    }
    private Datum caseForm(Code code, List<Datum> xs, Source.Span span) {
        if (xs.size() < 3) throw error("case requires a key and at least one clause", span);
        Datum key = fresh(span); List<Datum> clauses = new ArrayList<>(); clauses.add(identifier("cond", span));
        for (int i = 2; i < xs.size(); i++) {
            List<Datum> clause = proper(xs.get(i));
            if (clause.isEmpty()) throw error("Empty case clause", xs.get(i).span);
            List<Datum> lowered = new ArrayList<>();
            if (coreHead(code, clause.get(0)).equals("else")) lowered.add(identifier("else", span));
            else {
                proper(clause.get(0));
                Datum datums = new Datum(quoted(clause.get(0)), span);
                lowered.add(callIntrinsic("memv", List.of(key, datums), span));
            }
            if (clause.size() < 2) throw error("case clause needs a body", xs.get(i).span);
            // A case body is a sequence of expressions. Only cond has receiver clauses.
            lowered.add(begin(clause.subList(1, clause.size()), xs.get(i).span));
            clauses.add(application(lowered, span));
        }
        return application(List.of(lambda(List.of(key), List.of(application(clauses, span)), span), xs.get(1)), span);
    }
    private Datum valueBindings(String kind, List<Datum> xs, Source.Span span) {
        if (xs.size() < 3) throw error("Expected value bindings and body", span);
        List<Datum> bindings = proper(xs.get(1));
        List<Datum> producers = new ArrayList<>(), consumers = new ArrayList<>(), aliases = new ArrayList<>();
        Set<Object> unique = new HashSet<>();
        for (Datum binding : bindings) {
            List<Datum> pair = proper(binding); arity(pair, 2, binding.span);
            Datum formals = pair.get(0); producers.add(pair.get(1));
            if (kind.equals("let*-values")) { consumers.add(formals); continue; }
            if (formals.value instanceof Datum.Symbol) {
                consumers.add(valueAlias(formals, aliases, unique, span));
            } else {
                if (!(formals.value instanceof Datum.Form)) throw error("Expected value formals", formals.span);
                Datum.Form form = (Datum.Form) formals.value;
                List<Datum> fixed = new ArrayList<>();
                for (Datum name : form.elements) fixed.add(valueAlias(name, aliases, unique, span));
                Datum rest = form.tail == null ? null : valueAlias(form.tail, aliases, unique, span);
                consumers.add(new Datum(new Datum.Form(fixed, rest), formals.span));
            }
        }
        Datum body = kind.equals("let*-values") ? application(List.of(lambda(List.of(), xs.subList(2, xs.size()), span)), span)
            : application(List.of(identifier("let", span), application(aliases, span), begin(xs.subList(2, xs.size()), span)), span);
        for (int i = producers.size() - 1; i >= 0; i--) {
            Datum producer = lambda(List.of(), List.of(producers.get(i)), span);
            Datum consumer = lambdaFormals(consumers.get(i), List.of(body), span);
            body = application(List.of(new Datum(new Engine.ControlProcedure(Engine.Control.CALL_WITH_VALUES), span), producer, consumer), span);
        }
        return body;
    }
    private Datum valueAlias(Datum name, List<Datum> aliases, Set<Object> unique, Source.Span span) {
        symbol(name);
        if (!unique.add(((Datum.Symbol) name.value).boundKey)) throw error("Duplicate value binding", name.span);
        Datum temp = fresh(span); aliases.add(application(List.of(name, temp), span)); return temp;
    }
    private Datum doForm(List<Datum> xs, Source.Span span) {
        if (xs.size() < 3) throw error("do needs bindings and termination clause", span);
        List<Datum> bindings = proper(xs.get(1)), finish = proper(xs.get(2));
        if (finish.isEmpty()) throw error("Missing do termination test", span);
        List<Datum> names = new ArrayList<>(), initial = new ArrayList<>(), steps = new ArrayList<>();
        for (Datum binding : bindings) {
            List<Datum> parts = proper(binding);
            if (parts.size() != 2 && parts.size() != 3) throw error("Invalid do binding", binding.span);
            symbol(parts.get(0)); names.add(parts.get(0)); initial.add(parts.get(1));
            steps.add(parts.size() == 3 ? parts.get(2) : parts.get(0));
        }
        Datum loop = fresh(span); List<Datum> recur = new ArrayList<>(); recur.add(loop); recur.addAll(steps);
        List<Datum> commands = new ArrayList<>(xs.subList(3, xs.size())); commands.add(application(recur, span));
        Datum body = application(List.of(identifier("if", span), finish.get(0), begin(finish.subList(1, finish.size()), span), begin(commands, span)), span);
        Datum procedure = lambda(names, List.of(body), span);
        Datum recursive = new Datum(new Datum.Recursive(List.of(loop), List.of(procedure), List.of(loop)), span);
        List<Datum> call = new ArrayList<>(); call.add(recursive); call.addAll(initial); return application(call, span);
    }
    // Classify the clauses inside the binding of the raised object, like an ordinary cond.
    private static final class GuardDispatch {
        final List<Datum> clauses;
        final Datum unmatched;
        GuardDispatch(List<Datum> clauses, Datum unmatched) {
            this.clauses = List.copyOf(clauses);
            this.unmatched = unmatched;
        }
    }
    private Datum guardForm(List<Datum> xs, Source.Span span) {
        if (xs.size() < 3) throw error("guard requires a condition binding and body", span);
        List<Datum> specification = proper(xs.get(1));
        if (specification.isEmpty()) throw error("guard requires a condition variable", span);
        Datum variable = specification.get(0); symbol(variable);
        Datum escape = fresh(span), resume = fresh(span), condition = fresh(span), results = fresh(span);
        Datum reraise = application(List.of(control(Engine.Control.RAISE_CONTINUABLE, span), condition), span);
        Datum fallback = application(List.of(resume, lambda(List.of(), List.of(reraise), span)), span);
        Datum clauses = new Datum(new GuardDispatch(specification.subList(1, specification.size()), fallback), span);
        Datum dispatch = application(List.of(lambda(List.of(variable), List.of(clauses), span), condition), span);
        Datum dispatchThunk = lambda(List.of(), List.of(dispatch), span);
        Datum jump = application(List.of(escape, dispatchThunk), span);
        Datum handlerResult = application(List.of(control(Engine.Control.CALL_CC, span), lambda(List.of(resume), List.of(jump), span)), span);
        Datum handler = lambda(List.of(condition), List.of(application(List.of(handlerResult), span)), span);
        Datum applyValues = application(List.of(control(Engine.Control.APPLY, span), control(Engine.Control.VALUES, span), results), span);
        Datum success = lambdaFormals(results, List.of(application(List.of(escape, lambda(List.of(), List.of(applyValues), span)), span)), span);
        Datum body = application(List.of(control(Engine.Control.CALL_WITH_VALUES, span), lambda(List.of(), xs.subList(2, xs.size()), span), success), span);
        Datum handle = application(List.of(control(Engine.Control.WITH_HANDLER, span), handler, lambda(List.of(), List.of(body), span)), span);
        Datum protect = application(List.of(control(Engine.Control.CALL_CC, span), lambda(List.of(escape), List.of(handle), span)), span);
        return application(List.of(protect), span);
    }
    private Datum quasiquote(Code code,Datum datum, int depth) {
        checkCancelled(code,datum.span);
        Source.Span span = datum.span;
        if (datum.value instanceof Datum.Vector) {
            Datum elements = quasiquoteSequence(code,
                ((Datum.Vector) datum.value).elements, null, depth, span, false);
            if (elements.value instanceof Value)
                return new Datum(new Value.Vec(Value.properList((Value) elements.value,span),false),span);
            return callIntrinsic("list->vector", List.of(elements), span);
        }
        if (!(datum.value instanceof Datum.Form)) {
            if (quasiquoteMarker(code, datum)) throw error("Quasiquote marker requires parentheses", span);
            return new Datum(quoted(datum), span);
        }
        Datum.Form form = (Datum.Form) datum.value;
        List<Datum> parts = form.elements;
        String marker = parts.isEmpty() ? "" : coreHead(code,parts.get(0));
        if (marker.equals("unquote") || marker.equals("unquote-splicing") || marker.equals("quasiquote")) {
            if (form.tail != null || parts.size() != 2) throw error("Malformed quasiquote marker", span);
            if (!marker.equals("quasiquote") && depth == 1) {
                if (marker.equals("unquote-splicing")) throw error("Splicing requires sequence context", span);
                return parts.get(1);
            }
            Value retained = parts.get(0).value instanceof Datum.Symbol ? quoted(parts.get(0)) : new Value.Sym(marker);
            if (marker.equals("quasiquote")) {
                Datum nested = quasiquote(code,parts.get(1),depth + 1);
                return quasiquoteCons(new Datum(retained,span),
                    quasiquoteCons(nested,new Datum(Value.NIL,span),span),span);
            }
            Datum operands = quasiquoteSequence(code,parts.subList(1,parts.size()),null,depth - 1,span,true);
            return quasiquoteCons(new Datum(retained,span),operands,span);
        }
        return quasiquoteSequence(code, parts, form.tail, depth, span, true);
    }
    private boolean quasiquoteMarker(Code code, Datum datum) {
        String name = coreHead(code, datum);
        return name.equals("quasiquote") || name.equals("unquote") || name.equals("unquote-splicing");
    }
    private Datum quasiquoteSequence(Code code, List<Datum> parts, Datum tail, int depth, Source.Span span, boolean list) {
        Datum result = tail == null ? new Datum(Value.NIL, span) : quasiquote(code,tail, depth);
        int count = parts.size();
        // A flattened dotted tail still has marker precedence over an ordinary list suffix.
        if (list) for (int i = 1; i < count; i++) {
            checkCancelled(code,parts.get(i).span);
            if (quasiquoteMarker(code, parts.get(i))) {
                result = quasiquote(code,new Datum(new Datum.Form(parts.subList(i, count),tail), span), depth);
                count = i; break;
            }
        }
        for (int i = count - 1; i >= 0; i--) {
            Datum item = parts.get(i);
            checkCancelled(code,item.span);
            if (item.value instanceof Datum.Form) {
                Datum.Form itemForm = (Datum.Form) item.value;
                List<Datum> elements = itemForm.elements;
                String marker = elements.isEmpty() ? "" : coreHead(code,elements.get(0));
                if (marker.equals("unquote") || marker.equals("unquote-splicing")) {
                    if (itemForm.tail != null) throw error("Malformed quasiquote marker", item.span);
                    if (depth == 1) {
                        for (int j = elements.size() - 1; j >= 1; j--)
                            result = callIntrinsic(marker.equals("unquote") ? "cons" : "append",
                                List.of(elements.get(j), result), span);
                    } else {
                        Datum operands = quasiquoteSequence(code, elements.subList(1,elements.size()), null, depth - 1, item.span, true);
                        Value retained = elements.get(0).value instanceof Datum.Symbol ? quoted(elements.get(0)) : new Value.Sym(marker);
                        Datum nested = quasiquoteCons(new Datum(retained,item.span),operands,item.span);
                        result = quasiquoteCons(nested,result,span);
                    }
                    continue;
                }
            }
            result = quasiquoteCons(quasiquote(code,item, depth), result, span);
        }
        return result;
    }
    private Datum quasiquoteCons(Datum car,Datum cdr,Source.Span span) {
        // Fold only validated template constants; active unquotes keep their expression semantics.
        if (car.value instanceof Value && cdr.value instanceof Value)
            return new Datum(new Value.Pair((Value) car.value,(Value) cdr.value,false),span);
        return callIntrinsic("cons",List.of(car,cdr),span);
    }
    private Datum identifier(String name, Source.Span span) { return new Datum(new Datum.Core(name), span); }
    private Datum application(List<Datum> parts, Source.Span span) { return new Datum(new Datum.Form(parts), span); }

    private Value quoted(Datum d) {
        return d.toValue(false);
    }
    private String symbol(Datum d) {
        if (!(d.value instanceof Datum.Symbol)) throw error("Expected identifier", d.span);
        return ((Datum.Symbol) d.value).name;
    }
    private void arity(List<Datum> xs, int expected, Source.Span span) {
        if (xs.size() != expected) throw error("Unexpected number of operands", span);
    }
    private int emit(Code c, Op op, Object arg, Source.Span span) {
        checkCancelled(c,span);
        c.instructions.add(new Instruction(op, arg, span)); return c.instructions.size() - 1;
    }
    private Source.Error error(String message, Source.Span span) { return new Source.Error("compile", message, span); }
}
