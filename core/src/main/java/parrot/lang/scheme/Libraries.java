package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-compilation registry. Library bodies execute later through the VM. */
final class Libraries {
    static final class Program {
        final Compiler.Code code;
        final List<Compiler.Code> initializers;
        final Libraries resolver;
        Program(Compiler.Code code, Libraries resolver) {
            this.code = code; this.initializers = resolver.unitsFor(code); this.resolver=resolver;
        }
    }
    static Program expansionProgram(Compiler.Code code) { return new Program(code,new Libraries(code.expansionOutput,code.expansionIO)); }
    static Program expansionProgram(Compiler.Code code,Libraries resolver) { return new Program(code,resolver); }
    private static final class Export {
        final Binding binding;
        final Set<BigInteger> levels;
        Export(Binding binding,Set<BigInteger> levels) {
            ResourceBudget.allocate(64); ResourceBudget.array(levels.size(),48);
            this.binding=binding; this.levels=Set.copyOf(levels);
        }
    }
    private static final class Exports extends LinkedHashMap<String,Export> {
        private static final long serialVersionUID=1L;
        final Set<Compiler.Code> units=new java.util.LinkedHashSet<>();
        Exports() { ResourceBudget.allocate(128); }
        Exports(Exports original) {
            this(); ResourceBudget.array(original.size()+original.units.size(),64);
            RuntimeChecks.work(original.size()+original.units.size());
            putAll(original); units.addAll(original.units);
        }
    }
    private static final class Library {
        final List<String> name;
        final List<BigInteger> version;
        final List<Datum> exports, imports, body;
        final Source.Span span;
        Exports resolved;
        Library(List<String> name, List<BigInteger> version, List<Datum> exports, List<Datum> imports, List<Datum> body, Source.Span span) {
            ResourceBudget.allocate(128);
            this.name = name; this.version = version; this.exports = exports; this.imports = imports; this.body = body; this.span = span;
        }
    }
    private final Map<List<String>, List<Library>> libraries = new HashMap<>();
    private final Set<Library> visiting = new HashSet<>();
    private final List<Compiler.Code> initializers = new ArrayList<>();
    private final Map<List<String>,NativeLibrary> nativeLibraries = new HashMap<>();
    private final Map<List<String>,Map<String,Binding>> nativeBindings = new HashMap<>();
    private final List<Library> declarations = new ArrayList<>();
    private static final class Resolution {
        int importSets;
    }
    private final java.util.function.Consumer<String> output;
    private final HostIO io;
    final java.nio.file.Path workingDirectory;
    private final java.util.concurrent.atomic.AtomicBoolean cancelled;
    private final EngineSecurityPolicy policy;
    private Engine.Expansion expansion;
    private Libraries(java.util.function.Consumer<String> output,HostIO io) { this(output,io,new java.util.concurrent.atomic.AtomicBoolean(),null,null); }
    private Libraries(java.util.function.Consumer<String> output,HostIO io,java.util.concurrent.atomic.AtomicBoolean cancelled,
                      java.nio.file.Path workingDirectory,EngineSecurityPolicy policy) {
        ResourceBudget.allocate(512);
        this.workingDirectory=workingDirectory;
        this.output=output; this.io=io; this.cancelled=java.util.Objects.requireNonNull(cancelled);
        this.policy=policy;
    }
    EngineSecurityPolicy securityPolicy() { return policy; }
    java.util.concurrent.atomic.AtomicBoolean cancellation() { return cancelled; }
    void checkCancelled(Source.Span span) {
        if(cancelled.get())throw new Source.Error("cancelled","Compilation cancelled",span);
        ResourceBudget.work(1);
    }
    Compiler compiler() { return new Compiler(output,io,this); }
    Engine.Expansion expansion() {
        if(expansion==null) {
            Compiler.Code empty=new Compiler(output,io).compile(List.of());
            expansion=new Engine.Expansion(empty,this);
            expansion.initialize();
        }
        return expansion;
    }
    List<NativeLibrary> nativeLibraries() { return List.copyOf(nativeLibraries.values()); }
    List<Compiler.Code> unitsFor(Compiler.Code code) {
        ResourceBudget.allocate(192);
        List<Compiler.Code> result=new ArrayList<>();
        Set<Compiler.Code> done=new HashSet<>(),active=new HashSet<>();
        for(Compiler.Code dependency:code.dependencies)collect(dependency,result,done,active);
        ResourceBudget.array(result.size(),8); return List.copyOf(result);
    }
    List<Compiler.Code> unitsFor(Map<Object,Binding> scope) {
        Compiler.Code code=new Compiler.Code(ImportScope.copy(scope));
        return unitsFor(code);
    }
    private void collect(Compiler.Code code,List<Compiler.Code> result,Set<Compiler.Code> done,Set<Compiler.Code> active) {
        if(done.contains(code))return;
        ResourceBudget.allocate(192);
        Source.Span span=code.instructions.isEmpty()?new Source.Span("<library>",0,0,1,1):code.instructions.get(0).span;
        checkCancelled(span);
        if(active.size()>=128)throw new Source.Error("restriction","Library invocation depth limit exceeded",span);
        if(!active.add(code))throw new Source.Error("library","Circular library invocation",span);
        if(!initializers.contains(code))throw new Source.Error("syntax","Transformer refers to a library body before it is available",
            span);
        for(Compiler.Code dependency:code.dependencies)collect(dependency,result,done,active);
        active.remove(code); done.add(code); result.add(code);
    }

    static Program compile(String name, String source, Map<String, String> sources) {
        return compile(name,source,sources,List.of());
    }
    static Program compile(String name,String source,Map<String,String> sources,List<NativeLibrary> nativeLibraries) {
        return compile(name,source,sources,nativeLibraries,text->{},null);
    }
    static Program compile(String name,String source,Map<String,String> sources,List<NativeLibrary> nativeLibraries,
            java.util.function.Consumer<String> output,HostIO io) {
        return compile(name,source,sources,nativeLibraries,output,io,new java.util.concurrent.atomic.AtomicBoolean());
    }
    static Program compile(String name,String source,Map<String,String> sources,List<NativeLibrary> nativeLibraries,
            java.util.function.Consumer<String> output,HostIO io,java.util.concurrent.atomic.AtomicBoolean cancelled) {
        return compile(name,source,sources,nativeLibraries,output,io,cancelled,null);
    }
    static Program compile(String name,String source,Map<String,String> sources,List<NativeLibrary> nativeLibraries,
            java.util.function.Consumer<String> output,HostIO io,java.util.concurrent.atomic.AtomicBoolean cancelled,
            java.nio.file.Path workingDirectory) {
        return compile(name,source,sources,nativeLibraries,output,io,cancelled,workingDirectory,null);
    }
    static Program compile(String name,String source,Map<String,String> sources,List<NativeLibrary> nativeLibraries,
            java.util.function.Consumer<String> output,HostIO io,java.util.concurrent.atomic.AtomicBoolean cancelled,
            java.nio.file.Path workingDirectory,EngineSecurityPolicy policy) {
        Libraries resolver = new Libraries(output,io,cancelled,workingDirectory,policy);
        int maxDepth = policy == null ? 128 : policy.maxAstDepth();
        try {
        resolver.checkCancelled(new Source.Span(name,0,0,1,1));
        if (policy != null && source.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > policy.resourceLimits().sourceBytes) {
            throw new Source.Error("restriction", "Source exceeds security policy sourceBytes limit", new Source.Span(name,0,0,1,1));
        }
        for(NativeLibrary library:NativeLibrary.checked(nativeLibraries)) {
            List<String> identity=List.of(library.name.split(" "));
            resolver.nativeLibraries.put(identity,library);
            resolver.nativeBindings.put(identity,library.bindings());
        }
        if (sources.size() > 256) throw new IllegalArgumentException("Library source count limit exceeded");
        long size = source.length();
        for (String sourceName : new java.util.TreeSet<>(sources.keySet())) {
            String librarySource = sources.get(sourceName);
            size += librarySource.length();
            if (size > 16_777_216) throw new IllegalArgumentException("Total library source size limit exceeded");
            for (Datum datum : new Reader(sourceName, librarySource,cancelled,maxDepth).readAll()) resolver.register(datum);
        }
        List<Datum> input = new Reader(name, source,cancelled,maxDepth).readAll();
        ResourceBudget.array(input.size(),16);
        List<Datum> program = new ArrayList<>(); boolean declarationEnded = false;
        for (Datum datum : input) {
            resolver.checkCancelled(datum.span);
            if (headed(datum, "library")) {
                if (policy != null && !policy.allowUserLibraries())
                    throw new Source.Error("security:library-denied", "User library declarations are denied by security policy", datum.span);
                if (declarationEnded) fail("Library declarations must precede program forms", datum.span);
                resolver.register(datum);
            } else { declarationEnded = true; program.add(datum); }
        }
        if (!program.isEmpty() && headed(program.get(0), "import")) {
            List<Datum> spec = proper(program.get(0));
            Map<Object, Binding> imports = resolver.imports(spec.subList(1, spec.size()));
            Compiler.Code code = resolver.compiler().compileProgram(program.subList(1, program.size()), imports);
            BytecodeVerifier.verify(code, policy);
            BytecodeVerifier.verifyAll(resolver.initializers, policy);
            return new Program(code, resolver);
        }
        if (!resolver.libraries.isEmpty() && !input.isEmpty() && headed(input.get(0), "library"))
            fail("Program following library declarations requires import", input.get(0).span);
        Compiler.Code top = resolver.compiler().compile(program);
        BytecodeVerifier.verify(top, policy);
        BytecodeVerifier.verifyAll(resolver.initializers, policy);
        return new Program(top, resolver);
        } catch(RuntimeException|Error failure) {
            try { resolver.closeExpansions(); } catch(RuntimeException|Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
    boolean isShareable() {
        if (expansion != null || !declarations.isEmpty()) return false;
        for (Compiler.Code code : initializers) if (!code.expansionVMs.isEmpty()) return false;
        return true;
    }
    void closeExpansions() {
        Throwable failure=null;
        if(expansion!=null)try { expansion.close(); }
        catch(RuntimeException|Error error) { failure=Engine.mergeFailure(failure,error); }
        for(Compiler.Code code:initializers)try { code.closeExpansions(); }
        catch(RuntimeException|Error error) { failure=Engine.mergeFailure(failure,error); }
        if(failure!=null)Engine.throwFailure(failure);
    }
    Map<Object,Binding> environment(List<Datum> specifications) { return imports(specifications); }
    final class InteractionCheckpoint {
        private final int registered = declarations.size();
        private final int compiled = initializers.size();

        void rollback(Throwable failure) {
            if (registered == declarations.size()) return;
            // Earlier, unresolved libraries may have compiled against this submission too.
            Set<Compiler.Code> discarded = new HashSet<>(initializers.subList(compiled, initializers.size()));
            for (Library library : declarations) {
                if (library.resolved != null && !java.util.Collections.disjoint(library.resolved.units, discarded))
                    library.resolved = null;
            }
            while (initializers.size() > compiled) {
                Compiler.Code code = initializers.remove(initializers.size() - 1);
                try { code.closeExpansions(); }
                catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
            }
            while (declarations.size() > registered) {
                Library library = declarations.remove(declarations.size() - 1);
                List<Library> versions = libraries.get(library.name);
                versions.remove(versions.size() - 1);
                if (versions.isEmpty()) libraries.remove(library.name);
            }
        }
    }
    Compiler.Code interaction(String name, String source, Compiler.Code previous) {
        int maxDepth = policy == null ? 128 : policy.maxAstDepth();
        if (policy != null && source.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > policy.resourceLimits().sourceBytes) {
            throw new Source.Error("restriction", "Source exceeds security policy sourceBytes limit", new Source.Span(name,0,0,1,1));
        }
        List<Datum> forms = new Reader(name, source, cancelled, maxDepth).readAll();
        ResourceBudget.array(forms.size(),24);
        List<Datum> body = new ArrayList<>(), specifications = new ArrayList<>();
        boolean declarations = true;
        for (Datum form : forms) {
            if (declarations && headed(form, "library")) {
                if (policy != null && !policy.allowUserLibraries())
                    throw new Source.Error("security:library-denied", "User library declarations are denied by security policy", form.span);
                register(form);
            }
            else if (declarations && headed(form, "import")) {
                List<Datum> declaration = proper(form);
                specifications.addAll(declaration.subList(1, declaration.size()));
            } else { declarations = false; body.add(form); }
        }
        Compiler.Code compiled = compiler().compileInteraction(body, previous, imports(specifications));
        BytecodeVerifier.verify(compiled, policy);
        BytecodeVerifier.verifyAll(initializers, policy);
        return compiled;
    }
    List<Compiler.Code> initializers() { ResourceBudget.array(initializers.size(),8); return List.copyOf(initializers); }
    private void register(Datum datum) {
        checkCancelled(datum.span);
        List<Datum> form = proper(datum);
        if (form.size() < 4 || !named(form.get(0), "library")) fail("Library source must contain library declarations", datum.span);
        List<Datum> identity = proper(form.get(1));
        ResourceBudget.array(identity.size(),32);
        List<BigInteger> version = new ArrayList<>(); List<String> name = name(identity, datum.span);
        if (name.get(0).equals("rnrs")) fail("Standard library namespace is reserved", datum.span);
        if (nativeLibraries.containsKey(name)) fail("Native library namespace is reserved: "+name,datum.span);
        if (identity.get(identity.size() - 1).value instanceof Datum.Form)
            for (Datum component : proper(identity.get(identity.size() - 1))) version.add(nonnegative(component));
        List<Datum> exports = proper(form.get(2)), imports = proper(form.get(3));
        if (exports.isEmpty() || !named(exports.get(0), "export") || imports.isEmpty() || !named(imports.get(0), "import"))
            fail("Library requires export then import declarations", datum.span);
        for (Library candidate : libraries.getOrDefault(name, List.of()))
            if (candidate.version.equals(version)) fail("Duplicate library identity: " + name, datum.span);
        if (declarations.size() >= 1024) fail("Library declaration limit exceeded", datum.span);
        Library declared = new Library(name, List.copyOf(version), exports.subList(1, exports.size()),
            imports.subList(1, imports.size()), form.subList(4, form.size()), datum.span);
        libraries.computeIfAbsent(name, unused -> new ArrayList<>()).add(declared);
        declarations.add(declared);
    }
    private ImportScope imports(List<Datum> specifications) {
        return imports(specifications, new Resolution());
    }
    private ImportScope imports(List<Datum> specifications, Resolution resolution) {
        ImportScope result = new ImportScope();
        for (Datum spec : specifications) {
            checkCancelled(spec.span);
            Datum set = spec;
            Set<BigInteger> shifts=new java.util.LinkedHashSet<>();
            if (headed(spec, "for")) {
                List<Datum> form = proper(spec);
                if (form.size() < 2) fail("for requires an import set", spec.span);
                for (Datum level : form.subList(2, form.size())) {
                    checkCancelled(level.span); ResourceBudget.allocate(64);
                    if (named(level, "run")) shifts.add(BigInteger.ZERO);
                    else if (named(level, "expand")) shifts.add(BigInteger.ONE);
                    else {
                        List<Datum> meta = proper(level);
                        if (meta.size() != 2 || !named(meta.get(0), "meta")) fail("Invalid import phase", level.span);
                        shifts.add(integer(meta.get(1)));
                    }
                }
                set = form.get(1);
            } else shifts.add(BigInteger.ZERO);
            Exports exported=importSet(set,0,resolution);
            ResourceBudget.array(exported.units.size(),64);
            if(shifts.contains(BigInteger.ZERO))result.runDependencies.addAll(exported.units);
            for (Map.Entry<String, Export> imported : exported.entrySet()) {
                checkCancelled(spec.span); ResourceBudget.allocate(64);
                Set<BigInteger> levels=new java.util.LinkedHashSet<>();
                for(BigInteger level:imported.getValue().levels)for(BigInteger shift:shifts) {
                    checkCancelled(spec.span); RuntimeCosts.integers(level,shift);
                    ResourceBudget.allocate(64); levels.add(level.add(shift));
                }
                result.include(imported.getKey(),imported.getValue().binding,levels,spec.span);
            }
        }
        return result;
    }
    private Exports importSet(Datum datum, int depth, Resolution resolution) {
        checkCancelled(datum.span);
        if (depth > 128 || ++resolution.importSets > 10000) throw new Source.Error("restriction", "Library resolution work limit exceeded", datum.span);
        List<Datum> form = proper(datum);
        if (form.isEmpty()) fail("Empty import set", datum.span);
        String tag = form.get(0).value instanceof Datum.Symbol ? symbol(form.get(0)) : "";
        if (tag.equals("library")) {
            if (form.size() != 2) fail("library import wrapper requires one reference", datum.span);
            return reference(form.get(1),resolution);
        }
        if (tag.equals("for")) fail("A library reference beginning with for requires a library wrapper", datum.span);
        if (!Set.of("only", "except", "prefix", "rename").contains(tag)) return reference(datum,resolution);
        if (form.size() < 2) fail("Missing nested import set", datum.span);
        Exports original = importSet(form.get(1), depth + 1,resolution), result = new Exports(original);
        Set<String> names = new HashSet<>();
        if (tag.equals("prefix")) {
            if (form.size() != 3) fail("prefix requires one identifier", datum.span);
            String prefix = symbol(form.get(2)); result.clear();
            original.forEach((name, binding) -> {
                checkCancelled(datum.span);
                long length=(long)prefix.length()+name.length();
                ResourceBudget.allocate(64L+2L*length); ResourceBudget.work(length);
                result.put(prefix + name, binding);
            }); return result;
        }
        if (tag.equals("rename")) {
            Map<String, Export> additions = new LinkedHashMap<>();
            Set<String> removed = new HashSet<>();
            for (Datum rename : form.subList(2, form.size())) {
                checkCancelled(rename.span); ResourceBudget.allocate(192);
                List<Datum> pair = proper(rename);
                if (pair.size() != 2) fail("rename expects old and new identifiers", rename.span);
                String from = symbol(pair.get(0)), to = symbol(pair.get(1));
                if (!original.containsKey(from)) fail("Unknown rename source: " + from, rename.span);
                if (additions.putIfAbsent(to,original.get(from)) != null) fail("Duplicate rename target: " + to, rename.span);
                removed.add(from);
            }
            result.keySet().removeAll(removed);
            additions.forEach((name, binding) -> {
                if (result.putIfAbsent(name, binding) != null) fail("Duplicate renamed import: " + name, datum.span);
            }); return result;
        }
        for (Datum identifier : form.subList(2, form.size())) {
            checkCancelled(identifier.span); ResourceBudget.allocate(64);
            String name = symbol(identifier);
            if (!original.containsKey(name)) fail("Unknown import identifier: " + name, identifier.span);
            names.add(name);
        }
        if (tag.equals("only")) result.keySet().retainAll(names); else result.keySet().removeAll(names);
        return result;
    }
    private Exports reference(Datum datum, Resolution resolution) {
        List<Datum> reference = proper(datum); List<String> name = name(reference, datum.span);
        if (policy != null) policy.checkLibraryAllowed(name, datum.span);
        Datum version = reference.get(reference.size() - 1).value instanceof Datum.Form ? reference.get(reference.size() - 1) : null;
        NativeLibrary nativeLibrary=nativeLibraries.get(name);
        if(nativeLibrary!=null) {
            if(version!=null&&!versionMatches(nativeLibrary.version,version,0))fail("No matching native library version: "+name,datum.span);
            Map<String, Binding> nb = policy == null ? nativeBindings.get(name) : policy.filterExports(name, nativeBindings.get(name));
            return exports(nb,nativeLibrary.name);
        }
        Map<String, Binding> standard = StandardLibraries.find(name);
        if (standard != null) {
            if (version != null && !versionMatches(List.of(BigInteger.valueOf(6)), version, 0)) fail("No matching standard library version: " + name, datum.span);
            Map<String, Binding> filtered = policy == null ? standard : policy.filterExports(name, standard);
            return exports(filtered,String.join(" ",name));
        }
        List<Library> available=libraries.getOrDefault(name,List.of());
        ResourceBudget.array(available.size(),16);
        List<Library> candidates = new ArrayList<>(available);
        candidates.sort((a,b) -> compareVersions(b.version, a.version));
        for (Library library : candidates) {
            if (version == null || versionMatches(library.version, version, 0)) return instantiate(library,resolution);
        }
        fail("No matching library: " + name, datum.span); return new Exports();
    }
    private static Exports exports(Map<String,Binding> bindings,String library) {
        Exports exports=new Exports();
        bindings.forEach((name,binding)-> {
            RuntimeChecks.check(); ResourceBudget.allocate(64);
            Set<BigInteger> levels=Set.of(BigInteger.ZERO);
            if(library.equals("rnrs"))levels=Set.of(BigInteger.ZERO,BigInteger.ONE);
            else if(library.equals("rnrs base")) {
                if(Set.of("syntax-rules","identifier-syntax","...","_").contains(name))levels=Set.of(BigInteger.ONE);
                else if(name.equals("set!"))levels=Set.of(BigInteger.ZERO,BigInteger.ONE);
            }
            exports.put(name,new Export(binding,levels));
        });
        return exports;
    }
    private Exports instantiate(Library library, Resolution resolution) {
        if (library.resolved != null) return library.resolved;
        if (visiting.size() >= 128) throw new Source.Error("restriction", "Library dependency depth limit exceeded", library.span);
        if (!visiting.add(library)) fail("Circular library dependency: " + library.name, library.span);
        Compiler.Code code=null;
        try {
            code = compiler().compile(library.body, imports(library.imports,resolution));
            Exports exports = new Exports();
            for (Datum export : library.exports) {
                if (export.value instanceof Datum.Symbol) export(code, exports, export, export);
                else {
                    List<Datum> rename = proper(export);
                    if (rename.isEmpty() || !named(rename.get(0), "rename")) fail("Invalid export specification", export.span);
                    for (Datum item : rename.subList(1, rename.size())) {
                        List<Datum> pair = proper(item);
                        if (pair.size() != 2) fail("Export rename requires two identifiers", item.span);
                        export(code, exports, pair.get(0), pair.get(1));
                    }
                }
            }
            exports.units.add(code);
            library.resolved = exports; initializers.add(code); return library.resolved;
        } catch(RuntimeException|Error failure) {
            if(code!=null)try { code.closeExpansions(); } catch(RuntimeException|Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        } finally { visiting.remove(library); }
    }
    private void export(Compiler.Code code, Exports exports, Datum local, Datum external) {
        String name = symbol(local), target = symbol(external); Binding binding = code.globals.get(code.bindingKey((Datum.Symbol)local.value));
        if (binding == null) fail("Export refers to unbound identifier: " + name, local.span);
        if (binding.assignment != null)
            throw new Source.Error("compile", "Cannot assign an exported library binding: " + name, binding.assignment);
        Set<BigInteger> levels=new java.util.LinkedHashSet<>(code.globals instanceof ImportScope
            ? ((ImportScope)code.globals).levels(((Datum.Symbol)local.value).key) : Set.of(BigInteger.ZERO));
        Export previous=exports.get(target);
        if(previous!=null) {
            if(previous.binding!=binding)fail("Conflicting export: " + target, external.span);
            levels.addAll(previous.levels);
        }
        exports.put(target,new Export(binding,levels));
    }
    private static List<String> name(List<Datum> identity, Source.Span span) {
        if (identity.isEmpty()) fail("Empty library name", span);
        int size = identity.size() - (identity.get(identity.size()-1).value instanceof Datum.Form ? 1 : 0);
        if (size == 0) fail("Library name requires an identifier", span);
        ResourceBudget.array(size,16); RuntimeChecks.work(size);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < size; i++) parts.add(symbol(identity.get(i)));
        return List.copyOf(parts);
    }
    private static int compareVersions(List<BigInteger> a, List<BigInteger> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) { int c = a.get(i).compareTo(b.get(i)); if (c != 0) return c; }
        return Integer.compare(a.size(), b.size());
    }
    private boolean versionMatches(List<BigInteger> version, Datum constraint, int depth) {
        checkCancelled(constraint.span);
        if (depth > 128) throw new Source.Error("restriction", "Version constraint depth limit exceeded", constraint.span);
        List<Datum> parts = proper(constraint);
        if (!parts.isEmpty() && parts.get(0).value instanceof Datum.Symbol) {
            String operator = symbol(parts.get(0));
            if (operator.equals("not")) {
                if (parts.size() != 2) fail("not version constraint requires one operand", constraint.span);
                return !versionMatches(version, parts.get(1), depth + 1);
            }
            if (!operator.equals("and") && !operator.equals("or")) fail("Invalid version reference", constraint.span);
            boolean result = operator.equals("and");
            for (Datum part : parts.subList(1, parts.size())) {
                boolean matches = versionMatches(version, part, depth + 1);
                result = operator.equals("and") ? result & matches : result | matches;
            }
            return result;
        }
        boolean matches = parts.size() <= version.size();
        for (int i = 0; i < parts.size(); i++) {
            boolean component = subversion(i < version.size() ? version.get(i) : BigInteger.valueOf(-1), parts.get(i), depth + 1);
            matches &= component;
        }
        return matches;
    }
    private boolean subversion(BigInteger actual, Datum constraint, int depth) {
        checkCancelled(constraint.span);
        if (depth > 128) throw new Source.Error("restriction", "Subversion constraint depth limit exceeded", constraint.span);
        if (!(constraint.value instanceof Datum.Form)) return actual.equals(nonnegative(constraint));
        List<Datum> form = proper(constraint);
        if (form.isEmpty()) fail("Empty subversion constraint", constraint.span);
        String op = symbol(form.get(0));
        if (Set.of(">=", "<=").contains(op)) {
            if (form.size() != 2) fail("Subversion comparison requires one integer", constraint.span);
            int c = actual.compareTo(nonnegative(form.get(1))); return op.equals(">=") ? c >= 0 : c <= 0;
        }
        if (op.equals("not")) {
            if (form.size() != 2) fail("Subversion not requires one operand", constraint.span);
            return !subversion(actual, form.get(1), depth + 1);
        }
        if (!op.equals("and") && !op.equals("or")) fail("Invalid subversion reference", constraint.span);
        boolean result = op.equals("and");
        for (Datum part : form.subList(1, form.size())) {
            boolean matched = subversion(actual, part, depth + 1); result = op.equals("and") ? result & matched : result | matched;
        }
        return result;
    }
    private static BigInteger integer(Datum datum) {
        if (datum.value instanceof BigInteger) return (BigInteger) datum.value;
        if (datum.value instanceof Value.Int) return ((Value.Int) datum.value).value;
        fail("Expected exact integer", datum.span); return null;
    }
    private static BigInteger nonnegative(Datum datum) {
        BigInteger n = integer(datum); if (n.signum() < 0) fail("Expected nonnegative version number", datum.span); return n;
    }
    private static boolean headed(Datum datum, String name) {
        return datum.value instanceof Datum.Form && !((Datum.Form) datum.value).elements.isEmpty() && named(((Datum.Form) datum.value).elements.get(0), name);
    }
    private static boolean named(Datum datum, String name) { return datum.value instanceof Datum.Symbol && ((Datum.Symbol) datum.value).name.equals(name); }
    private static String symbol(Datum datum) {
        if (!(datum.value instanceof Datum.Symbol)) fail("Expected identifier", datum.span);
        return ((Datum.Symbol) datum.value).name;
    }
    private static List<Datum> proper(Datum datum) {
        if (!(datum.value instanceof Datum.Form) || ((Datum.Form) datum.value).tail != null) fail("Expected proper library syntax list", datum.span);
        return ((Datum.Form) datum.value).elements;
    }
    private static void fail(String message, Source.Span span) { throw new Source.Error("library", message, span); }
    private static void unsupported(String message, Source.Span span) { throw new Source.Error("unsupported", message, span); }
}
