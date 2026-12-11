package parrot.lang.scheme;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Each evaluation owns its state. Native code never calls Scheme recursively. */
public final class Engine implements AutoCloseable {
    private static final ThreadLocal<Fiber> ACTIVE_FIBER = new ThreadLocal<>();

    static Fiber activeFiber() {
        Fiber fiber = ACTIVE_FIBER.get();
        if (fiber == null) throw new IllegalStateException("No active Scheme Fiber on this thread");
        return fiber;
    }
    static Ports.Session activeSession() { return activeFiber().session(); }
    static Records.Registry activeRecords() { return activeFiber().records(); }
    static List<String> activeCommandLine() { return activeFiber().commandLine; }

    /** Reusable compiled interaction bytecode shared read-only across independent Engines/actors. */
    public static final class CompiledProgram {
        final Libraries.Program base;
        final Compiler.Code code;
        final List<Compiler.Code> units;
        final List<NativeLibrary> nativeLibraries;
        final boolean shareable;
        CompiledProgram(Libraries.Program base, Compiler.Code code, List<Compiler.Code> units,
                        List<NativeLibrary> nativeLibraries) {
            this.base = base;
            this.code = code;
            this.units = units;
            this.nativeLibraries = nativeLibraries;
            this.shareable = code.expansionVMs.isEmpty() && base.code.expansionVMs.isEmpty()
                    && base.resolver.isShareable();
        }
        public boolean isShareable() { return shareable; }
    }

    /** Compiles an interactive Scheme script once so many actors can instantiate isolated Fibers from it. */
    public static CompiledProgram compile(String name, String source, Map<String, String> librarySources,
                                          List<NativeLibrary> nativeLibraries) {
        return compile(name, source, librarySources, nativeLibraries, null);
    }

    /** Compiles an interactive Scheme script once under an explicit {@link EngineSecurityPolicy}. */
    public static CompiledProgram compile(String name, String source, Map<String, String> librarySources,
                                          List<NativeLibrary> nativeLibraries, EngineSecurityPolicy policy) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(source, "source");
        if (policy != null && policy.mode() == EngineSecurityPolicy.Mode.DATA_ONLY) {
            throw new Source.Error("security:eval-denied", "Evaluation is disabled in DATA_ONLY mode", new Source.Span(name, 0, 0, 1, 1));
        }
        List<NativeLibrary> checked = NativeLibrary.checked(nativeLibraries);
        Libraries.Program base = Libraries.compile("<repl-init>", "(values)", Map.copyOf(librarySources), checked,
                text -> { }, policy != null && !policy.allowHostIO() ? HostIO.discard() : null,
                new AtomicBoolean(), null, policy);
        Compiler.Code code = base.resolver.interaction(name, source, base.code);
        List<Compiler.Code> units = new ArrayList<>(base.resolver.unitsFor(code));
        units.add(code);
        return new CompiledProgram(base, code, List.copyOf(units), checked);
    }

    private final Consumer<String> output;
    private final HostIO io;
    private final Map<String, String> librarySources;
    private final List<NativeLibrary> nativeLibraries;
    private final ResourceLimits resourceLimits;
    private final Path workingDirectory;
    private final EngineSecurityPolicy securityPolicy;
    private final String engineId=java.util.UUID.randomUUID().toString();
    private final java.util.Set<Fiber> fibers=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final java.util.Set<Interaction> interactions=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final Object wake=new Object();
    private volatile Runnable workSignal=()->{};
    private Thread dispatcher;
    private boolean closed, dispatching;

    public enum FiberState { READY, RUNNING, WAITING, SUCCEEDED, FAILED, CANCELLED }
    public enum InputStatus { EMPTY, INCOMPLETE, COMPLETE }

    public String id() { return engineId; }

    void setWorkSignal(Runnable signal) {
        checkOwner();
        if(closed||dispatching||!fibers.isEmpty())throw new IllegalStateException("Work signal must be installed before dispatch");
        workSignal=Objects.requireNonNull(signal);
    }
    private void signalWork() {
        synchronized(wake) { wake.notifyAll(); }
        workSignal.run();
    }

    private synchronized void checkOwner() {
        if(dispatcher==null)dispatcher=Thread.currentThread();
        if(dispatcher!=Thread.currentThread())throw new IllegalStateException("Engine belongs to another dispatcher thread");
    }
    public Engine() { this(text -> {}); }
    public Engine(Consumer<String> output) { this(output, Map.of()); }
    public Engine(Consumer<String> output, Map<String, String> librarySources) {
        this(output,librarySources,List.of());
    }
    public Engine(Consumer<String> output,Map<String,String> librarySources,List<NativeLibrary> nativeLibraries) {
        this(output,librarySources,nativeLibraries,ResourceLimits.DEFAULT);
    }
    public Engine(Consumer<String> output,Map<String,String> librarySources,List<NativeLibrary> nativeLibraries,ResourceLimits limits) {
        this(output,librarySources,nativeLibraries,limits,null);
    }
    /** Relative Scheme file names resolve against the supplied host directory, across evaluation phases. */
    public Engine(Consumer<String> output,Map<String,String> librarySources,List<NativeLibrary> nativeLibraries,
                  ResourceLimits limits,Path workingDirectory) {
        warmRuntime(); this.resourceLimits=Objects.requireNonNull(limits);
        this.workingDirectory=workingDirectory==null ? null : workingDirectory.toAbsolutePath();
        this.output = Objects.requireNonNull(output); this.librarySources = Map.copyOf(librarySources); this.io=null;
        this.nativeLibraries=NativeLibrary.checked(nativeLibraries);
        this.securityPolicy=EngineSecurityPolicy.trustedHost();
    }
    public Engine(EngineSecurityPolicy policy) {
        this(policy, List.of());
    }
    public Engine(EngineSecurityPolicy policy, List<NativeLibrary> nativeLibraries) {
        this(Objects.requireNonNull(policy, "policy").allowHostIO() ? HostIO.callback(text -> {}) : HostIO.discard(),
                Map.of(), nativeLibraries, policy.resourceLimits(), null, policy);
    }
    public Engine(HostIO io,Map<String,String> librarySources) {
        this(io,librarySources,List.of());
    }
    public Engine(HostIO io,Map<String,String> librarySources,List<NativeLibrary> nativeLibraries) {
        this(io,librarySources,nativeLibraries,ResourceLimits.DEFAULT);
    }
    public Engine(HostIO io,Map<String,String> librarySources,List<NativeLibrary> nativeLibraries,ResourceLimits limits) {
        this(io,librarySources,nativeLibraries,limits,null);
    }
    /** Use the supplied host streams and resolve relative Scheme files against the host directory. */
    public Engine(HostIO io,Map<String,String> librarySources,List<NativeLibrary> nativeLibraries,
                  ResourceLimits limits,Path workingDirectory) {
        this(io, librarySources, nativeLibraries, limits, workingDirectory, EngineSecurityPolicy.trustedHost());
    }
    /** Full constructor with explicit {@link EngineSecurityPolicy} enforcement. */
    public Engine(HostIO io,Map<String,String> librarySources,List<NativeLibrary> nativeLibraries,
                  ResourceLimits limits,Path workingDirectory,EngineSecurityPolicy policy) {
        warmRuntime();
        this.securityPolicy=Objects.requireNonNull(policy, "policy");
        this.resourceLimits=Objects.requireNonNull(limits);
        this.workingDirectory=workingDirectory==null ? null : workingDirectory.toAbsolutePath();
        this.io=policy.allowHostIO() ? Objects.requireNonNull(io) : HostIO.discard();
        this.librarySources=Map.copyOf(librarySources); this.output=text->{};
        this.nativeLibraries=NativeLibrary.checked(nativeLibraries);
    }
    public EngineSecurityPolicy securityPolicy() { return securityPolicy; }

    private static void warmRuntime() {
        try(ResourceBudget.Scope ignored=ResourceBudget.suspend()) { Objects.requireNonNull(Bootstrap.CODE); }
    }

    public static final class Result {
        public final Value value;
        public final List<Value> values;
        public final long instructions;
        public final int maxFrames;
        public final Integer exitStatus;
        public final ResourceLimits.Usage resources;
        Result(List<Value> values, long instructions, int maxFrames, Integer exitStatus,ResourceLimits.Usage resources) {
            this.resources=resources;
            this.values = List.copyOf(values);
            this.value = values.size() == 1 ? values.get(0) : Value.UNSPECIFIED;
            this.instructions = instructions; this.maxFrames = maxFrames; this.exitStatus = exitStatus;
        }
    }
    static final class Exit extends RuntimeException {
        final int status;
        Exit(int status) { this.status = status; }
    }
    private static final class Bundle {
        final List<Value> values;
        Bundle(List<Value> values) { ResourceBudget.array(values.size(),8); this.values = List.copyOf(values); }
        static Bundle one(Value value) { return new Bundle(List.of(value)); }
        Value single(Source.Span span) {
            if (values.size() != 1) throw new Source.Error("values", "Expected one value, got " + values.size(), span);
            return values.get(0);
        }
    }
    static final class Cell {
        Value value = Value.UNSPECIFIED;
        boolean initialized;
        final boolean readOnly;
        Cell() { ResourceBudget.allocate(32); this.readOnly = false; }
        Cell(Value value) { this(); this.value = value; initialized = true; }
        private Cell(Value value, boolean readOnly) {
            this.value = Objects.requireNonNull(value);
            this.initialized = true;
            this.readOnly = readOnly;
        }
        static Cell readOnly(Value value) { return new Cell(value, true); }
        Value get(Source.Span span) {
            if (!initialized) throw new Source.Error("uninitialized", "Binding used before initialization", span);
            return value;
        }
        void set(Value value) {
            if (readOnly) throw new IllegalStateException("Cannot mutate shared read-only cell");
            this.value = Objects.requireNonNull(value);
            initialized = true;
        }
    }
    /**
     * A global environment with an immutable shared table, optional fallback layer,
     * and a per-evaluation copy-on-write overlay. Reads fall through
     * local -> shared -> fallback -> primitiveScope. Writes always target local,
     * promoting inherited cells before mutation so evaluations stay isolated.
     */
    static final class Globals extends java.util.AbstractMap<Object, Cell> {
        private Map<Object, Cell> shared;
        private final Map<Object, Cell> extraShared;
        private final Globals primitiveScope;
        private final Globals fallback;
        private final boolean hideInternal;
        private Map<Object, Cell> local;

        Globals(Map<Object, Cell> shared) { this(shared, null, null, false); }

        Globals(Map<Object, Cell> shared, Globals primitiveScope) {
            this(shared, primitiveScope, null, false);
        }

        Globals(Map<Object, Cell> shared, Globals primitiveScope, Globals fallback, boolean hideInternal) {
            this(shared, Map.of(), primitiveScope, fallback, hideInternal, null);
        }

        private Globals(Map<Object, Cell> shared, Map<Object, Cell> extraShared, Globals primitiveScope,
                        Globals fallback, boolean hideInternal, Map<Object, Cell> local) {
            this.shared = shared;
            this.extraShared = extraShared;
            this.primitiveScope = primitiveScope;
            this.fallback = fallback;
            this.hideInternal = hideInternal;
            this.local = local;
        }

        void freezeShared(Map<Object, Cell> immutable) {
            this.shared = immutable;
        }

        private Map<Object, Cell> writableLocal() {
            if (local == null) local = new HashMap<>(4);
            return local;
        }

        /** Copies the alias table while sharing every cell, as eval environments require. */
        Globals snapshot() {
            Map<Object, Cell> copiedLocal = (local == null || local.isEmpty()) ? null : new HashMap<>(local);
            return new Globals(shared, extraShared, primitiveScope, fallback, hideInternal, copiedLocal);
        }

        private static boolean isInternalName(Object key) {
            return key instanceof String && ((String) key).startsWith("%");
        }

        @Override public Cell get(Object key) {
            Cell cell = local != null ? local.get(key) : null;
            if (cell != null) return cell;
            if (!hideInternal || !isInternalName(key)) {
                if (!extraShared.isEmpty()) {
                    cell = extraShared.get(key);
                    if (cell != null) return cell;
                }
                cell = shared.get(key);
                if (cell != null) return cell;
                if (fallback != null) {
                    cell = fallback.get(key);
                    if (cell != null) return cell;
                }
            }
            if (primitiveScope != null && key instanceof Binding) {
                String primitive = ((Binding) key).primitive;
                if (primitive != null) return primitiveScope.get(primitive);
            }
            return null;
        }

        @Override public boolean containsKey(Object key) { return get(key) != null; }
        @Override public Cell put(Object key, Cell value) { return writableLocal().put(key, value); }

        @Override public Cell putIfAbsent(Object key, Cell value) {
            Cell existing = get(key);
            return existing != null ? existing : writableLocal().put(key, value);
        }

        @Override public Cell computeIfAbsent(
                Object key, java.util.function.Function<? super Object, ? extends Cell> mapping) {
            Cell existing = get(key);
            return existing != null ? existing : writableLocal().computeIfAbsent(key, mapping);
        }

        /** Returns the overlay cell a definition must create or update. */
        Cell define(Object key) { return writableLocal().computeIfAbsent(key, unused -> new Cell()); }

        /** Promotes an inherited cell into this overlay before a set! mutates it. */
        Cell writable(Object key) {
            Cell cell = local != null ? local.get(key) : null;
            if (cell != null) return cell;
            Cell inherited = get(key);
            if (inherited == null) return null;
            Cell promoted = inherited.initialized ? new Cell(inherited.value) : new Cell();
            writableLocal().put(key, promoted);
            return promoted;
        }

        private void collect(Map<Object, Cell> into, boolean skipInternal) {
            if (fallback != null) fallback.collect(into, skipInternal || hideInternal);
            for (Map.Entry<Object, Cell> entry : shared.entrySet()) {
                if (!(skipInternal || hideInternal) || !isInternalName(entry.getKey()))
                    into.put(entry.getKey(), entry.getValue());
            }
            if (!extraShared.isEmpty()) {
                for (Map.Entry<Object, Cell> entry : extraShared.entrySet()) {
                    if (!(skipInternal || hideInternal) || !isInternalName(entry.getKey()))
                        into.put(entry.getKey(), entry.getValue());
                }
            }
            if (local != null) {
                for (Map.Entry<Object, Cell> entry : local.entrySet()) {
                    if (!skipInternal || !isInternalName(entry.getKey()))
                        into.put(entry.getKey(), entry.getValue());
                }
            }
        }

        @Override public java.util.Set<Entry<Object, Cell>> entrySet() {
            Map<Object, Cell> merged = new java.util.LinkedHashMap<>();
            collect(merged, false);
            return merged.entrySet();
        }
    }
    private static final class Env {
        final Cell[] locals;
        final Env parent;
        final Globals globals;
        Env(Globals globals) { this.parent = null; this.globals = globals; locals = new Cell[0]; }
        Env(Env parent, int count) {
            ResourceBudget.allocate(32); ResourceBudget.array(count,8);
            this.parent = parent; globals = parent.globals; locals = new Cell[count];
            for (int i = 0; i < count; i++) locals[i] = new Cell();
        }
        Cell local(Compiler.Address address) {
            Env env = this;
            for (int i = 0; i < address.depth; i++) env = env.parent;
            return env.locals[address.slot];
        }
        Cell global(Object name, Source.Span span) {
            Cell cell = globals.get(name);
            if (cell == null && name instanceof Binding && ((Binding) name).primitive != null)
                throw new Source.Error("unsupported", "Standard procedure is not implemented yet: " + name, span);
            if (cell == null) throw new Source.Error("unbound", "Unbound identifier: " + name, span);
            return cell;
        }
        Cell writable(Object name, Source.Span span) {
            Cell cell = globals.writable(name);
            if (cell == null && name instanceof Binding && ((Binding) name).primitive != null)
                throw new Source.Error("unsupported", "Standard procedure is not implemented yet: " + name, span);
            if (cell == null) throw new Source.Error("unbound", "Unbound identifier: " + name, span);
            return cell;
        }
    }
    private static final class Closure extends Value.Procedure {
        final Compiler.Code code; final Env captured;
        Closure(Compiler.Code code, Env captured) { this.code = code; this.captured = captured; }
    }
    private static final class CaseClosure extends Value.Procedure {
        final List<Closure> clauses;
        CaseClosure(List<Closure> clauses) { this.clauses = List.copyOf(clauses); }
    }
    private static final class Frame {
        final Compiler.Code code; final Env env;
        final List<Bundle> stack = new ArrayList<>();
        int pc;
        boolean shared;
        Frame(Compiler.Code code, Env env) { ResourceBudget.allocate(64); this.code = code; this.env = env; }
        Frame(Frame frame) { this(frame.code, frame.env); ResourceBudget.array(frame.stack.size(),8); pc = frame.pc; stack.addAll(frame.stack); }
        Bundle pop() { return stack.remove(stack.size() - 1); }
        Value single(Source.Span span) { return pop().single(span); }
        void push(Value value) { stack.add(Bundle.one(value)); }
    }
    private interface Target {}
    private static final class Targets implements Iterable<Target> {
        private final Deque<Target> items=new ArrayDeque<>();
        private int callers;
        Targets() { ResourceBudget.allocate(64); }
        void push(Target target) { reserve(target); items.push(target); }
        void addLast(Target target) { reserve(target); items.addLast(target); }
        private void reserve(Target target) {
            ResourceBudget.allocate(target instanceof Transfer ? 80 : 48);
            if(target instanceof Caller)callers++;
        }
        Target pop() {
            Target result=items.pop();
            if(result instanceof Caller)callers--;
            return result;
        }
        int size() { return items.size(); }
        boolean isEmpty() { return items.isEmpty(); }
        void clear() { items.clear(); callers=0; }
        public java.util.Iterator<Target> iterator() { return items.iterator(); }
    }
    private static final class NativeResume implements Target {
        final java.util.function.Function<List<Value>,NativeSteps.Step> resume;
        final Source.Span span;
        NativeResume(java.util.function.Function<List<Value>,NativeSteps.Step> resume,Source.Span span) {
            this.resume=resume; this.span=span;
        }
    }
    private static final class Caller implements Target {
        final Frame frame; Caller(Frame frame) { this.frame = frame; }
    }
    private static final class Receiver implements Target {
        final Value.Procedure procedure;
        Receiver(Value.Procedure procedure) { this.procedure = procedure; }
    }
    private static final class StartUser implements Target {
        final Libraries.Program program;
        StartUser(Libraries.Program program) { this.program = program; }
    }
    private static final class StartCode implements Target {
        final Compiler.Code code;
        final Globals globals;
        final boolean library;
        StartCode(Compiler.Code code, Globals globals) { this(code,globals,false); }
        StartCode(Compiler.Code code,Globals globals,boolean library) { this.code=code; this.globals=globals; this.library=library; }
    }
    private static final class UnitReady implements Target {
        final Compiler.Code code;
        UnitReady(Compiler.Code code) { this.code=code; }
    }
    private static final class EnvironmentReady implements Target {
        final DynamicEval.Environment environment;
        EnvironmentReady(DynamicEval.Environment environment) { this.environment=environment; }
    }
    private static final class Wind {
        final Wind parent;
        final Value.Procedure before;
        final Value after;
        final Handler handlers;
        Wind(Wind parent, Value.Procedure before, Value after, Handler handlers) {
            ResourceBudget.allocate(48);
            this.parent = parent; this.before = before; this.after = after; this.handlers = handlers;
        }
    }
    private static final class Handler {
        final Handler parent; final Value.Procedure procedure;
        Handler(Handler parent, Value.Procedure procedure) { ResourceBudget.allocate(32); this.parent = parent; this.procedure = procedure; }
    }
    private static final class HandlerFinish implements Target {
        final Handler previous;
        HandlerFinish(Handler previous) { this.previous = previous; }
    }
    private static final class HandlerReturn implements Target {
        final Handler handler; final boolean continuable;
        HandlerReturn(Handler handler, boolean continuable) { this.handler = handler; this.continuable = continuable; }
    }
    private static final class WindStart implements Target {
        final Wind wind; final Value thunk;
        WindStart(Wind wind, Value thunk) { this.wind = wind; this.thunk = thunk; }
    }
    private static final class WindFinish implements Target {
        final Wind wind;
        WindFinish(Wind wind) { this.wind = wind; }
    }
    private static final class Restore implements Target {
        final Bundle result;
        Restore(Bundle result) { this.result = result; }
    }
    private static final class Transfer implements Target {
        final Continuation destination;
        final Bundle result;
        final List<Wind> exits, enters;
        final int exitIndex, enterIndex;
        final Wind entered;
        Transfer(Continuation destination, Bundle result, List<Wind> exits, List<Wind> enters,
                int exitIndex, int enterIndex, Wind entered) {
            this.destination = destination; this.result = result; this.exits = exits; this.enters = enters;
            this.exitIndex = exitIndex; this.enterIndex = enterIndex; this.entered = entered;
        }
    }
    private static Targets snapshot(Targets source) {
        long bytes=32L+8L*source.size();
        for(Target target:source)if(target instanceof Caller)bytes+=96L+8L*((Caller)target).frame.stack.size();
        ResourceBudget.snapshot(bytes);
        Targets result = new Targets();
        // Dormant callers are immutable until restored. A snapshot pins their
        // operand stacks; only the resumed branch needs a writable frame copy.
        for (Target target : source) {
            if (target instanceof Caller) ((Caller) target).frame.shared = true;
            result.addLast(target);
        }
        return result;
    }
    private static final class Continuation extends Value.Procedure {
        final Object owner; final Targets targets;
        final Object activation;
        final Wind wind;
        final Handler handlers;
        Continuation(Object owner,Object activation,Targets targets,Wind wind,Handler handlers) {
            this.owner=owner; this.activation=activation; this.targets=snapshot(targets); this.wind=wind; this.handlers=handlers;
        }
    }
    private static final class ExpansionEscape extends RuntimeException {
        private static final long serialVersionUID=1L;
        final Continuation continuation;
        final List<Value> values;
        final Wind wind;
        final Handler handlers;
        final Source.Span span;
        ExpansionEscape(Continuation continuation,List<Value> values,Wind wind,Handler handlers,Source.Span span) {
            super(null,null,false,false);
            this.continuation=continuation; this.values=List.copyOf(values); this.wind=wind; this.handlers=handlers; this.span=span;
        }
    }
    enum Control { APPLY, VALUES, CALL_WITH_VALUES, CALL_CC, DYNAMIC_WIND, WITH_HANDLER, RAISE, RAISE_CONTINUABLE, ERROR, ASSERTION_VIOLATION, ENVIRONMENT, EVAL, NULL_ENVIRONMENT, REPORT_ENVIRONMENT }
    static final class ControlProcedure extends Value.Procedure {
        final Control control;
        ControlProcedure(Control control) { this.control = control; }
    }
    static final Map<Object, Cell> STATIC_GLOBALS = buildStaticGlobals();
    static final Globals STATIC_ROOT_GLOBALS = new Globals(STATIC_GLOBALS, Map.of(), null, null, false, null);
    private static Map<Object, Cell> buildStaticGlobals() {
        try (ResourceBudget.Scope ignored = ResourceBudget.suspend()) {
            Map<Object, Cell> result = new HashMap<>(1024);
            Primitives.shared().forEach((key, proc) -> result.put(key, Cell.readOnly(proc)));
            Map<String, Value.Procedure> dynamic = new HashMap<>(32);
            Ports.installSession(dynamic, Engine::activeSession);
            Records.installDynamic(dynamic, Engine::activeRecords);
            dynamic.put("command-line", new Primitives.Native(0, 0, (a, s) -> {
                List<String> arguments = Engine.activeCommandLine();
                List<Value> strings = new ArrayList<>(arguments.size());
                for (String arg : arguments) strings.add(new Value.Str(arg, true));
                return Value.list(strings, true);
            }));
            dynamic.forEach((key, proc) -> result.put(key, Cell.readOnly(proc)));
            result.put("apply", Cell.readOnly(new ControlProcedure(Control.APPLY)));
            result.put("values", Cell.readOnly(new ControlProcedure(Control.VALUES)));
            result.put("call-with-values", Cell.readOnly(new ControlProcedure(Control.CALL_WITH_VALUES)));
            Cell cc = Cell.readOnly(new ControlProcedure(Control.CALL_CC));
            result.put("call/cc", cc);
            result.put("call-with-current-continuation", cc);
            result.put("dynamic-wind", Cell.readOnly(new ControlProcedure(Control.DYNAMIC_WIND)));
            result.put("with-exception-handler", Cell.readOnly(new ControlProcedure(Control.WITH_HANDLER)));
            result.put("raise", Cell.readOnly(new ControlProcedure(Control.RAISE)));
            result.put("raise-continuable", Cell.readOnly(new ControlProcedure(Control.RAISE_CONTINUABLE)));
            result.put("error", Cell.readOnly(new ControlProcedure(Control.ERROR)));
            result.put("assertion-violation", Cell.readOnly(new ControlProcedure(Control.ASSERTION_VIOLATION)));
            result.put("environment", Cell.readOnly(new ControlProcedure(Control.ENVIRONMENT)));
            result.put("eval", Cell.readOnly(new ControlProcedure(Control.EVAL)));
            result.put("null-environment", Cell.readOnly(new ControlProcedure(Control.NULL_ENVIRONMENT)));
            result.put("scheme-report-environment", Cell.readOnly(new ControlProcedure(Control.REPORT_ENVIRONMENT)));

            Globals staticScope = new Globals(result, Map.of(), null, null, false, null);
            Env staticEnv = new Env(staticScope);
            List<Value> stack = new ArrayList<>(8);
            for (Compiler.Instruction instruction : Bootstrap.CODE.instructions) {
                switch (instruction.op) {
                    case CONST: stack.add((Value) instruction.arg); break;
                    case CLOSURE: stack.add(new Closure((Compiler.Code) instruction.arg, staticEnv)); break;
                    case CASE_LAMBDA: {
                        int count = (Integer) instruction.arg;
                        List<Closure> clauses = new ArrayList<>(count);
                        for (int i = 0; i < count; i++) clauses.add((Closure) stack.remove(stack.size() - 1));
                        Collections.reverse(clauses);
                        stack.add(new CaseClosure(clauses));
                        break;
                    }
                    case DEFINE: {
                        Value value = stack.remove(stack.size() - 1);
                        result.put(instruction.arg, Cell.readOnly(value));
                        stack.add(Value.UNSPECIFIED);
                        break;
                    }
                    case POP: stack.remove(stack.size() - 1); break;
                    case RETURN: break;
                    default: throw new IllegalStateException("Unsupported static bootstrap op: " + instruction.op);
                }
            }
            Map<Object, Cell> frozen = Map.copyOf(result);
            staticScope.freezeShared(frozen);
            return frozen;
        }
    }

    public Result evaluate(String name, String text) {
        return evaluate(name, text, 10_000_000, new AtomicBoolean());
    }
    public Result evaluate(String name, String text, long budget, AtomicBoolean cancelled) {
        return evaluate(name,text,budget,cancelled,List.of(name));
    }
    public Result evaluate(String name,String text,List<String> commandLine) {
        return evaluate(name,text,10_000_000,new AtomicBoolean(),commandLine);
    }
    public Result evaluate(String name,String text,long budget,AtomicBoolean cancelled,List<String> commandLine) {
        long effectiveBudget = securityPolicy.isUnrestricted() ? budget : Math.min(budget, securityPolicy.maxInstructionBudget());
        try(Fiber fiber=start(name,text,effectiveBudget,cancelled,commandLine)) {
            while(!fiber.isTerminal())if(fiber.runSlice(4096)==FiberState.WAITING)fiber.awaitCompletion();
            Result res = fiber.result();
            if (securityPolicy.requirePureDataResult()) {
                for (Value v : res.values) DatumVerifier.requirePureData(v, securityPolicy.maxAstDepth(), new Source.Span(name,0,0,1,1));
            }
            return res;
        }
    }

    /**
     * One-shot restricted evaluation enforcing {@link EngineSecurityPolicy} opcodes, library/binding
     * whitelists, logical resource limits, instruction budget, wall-clock timeout, and pure-data result check.
     */
    public static Result evaluateRestricted(String name, String source, EngineSecurityPolicy policy) {
        return evaluateRestricted(name, source, policy, List.of());
    }

    public static Result evaluateRestricted(String name, String source, EngineSecurityPolicy policy,
                                            List<NativeLibrary> nativeLibraries) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(policy, "policy");
        if (policy.mode() == EngineSecurityPolicy.Mode.DATA_ONLY) {
            throw new Source.Error("security:eval-denied", "Evaluation is disabled in DATA_ONLY mode", new Source.Span(name, 0, 0, 1, 1));
        }
        AtomicBoolean cancelled = new AtomicBoolean(false);
        java.util.concurrent.ScheduledExecutorService watchdog =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "scheme-restricted-watchdog");
                    t.setDaemon(true);
                    return t;
                });
        java.util.concurrent.ScheduledFuture<?> timeoutTask = watchdog.schedule(
                () -> cancelled.set(true), policy.maxWallTime().toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        try (Engine engine = new Engine(policy, nativeLibraries)) {
            return engine.evaluate(name, source, policy.maxInstructionBudget(), cancelled);
        } finally {
            timeoutTask.cancel(false);
            watchdog.shutdownNow();
        }
    }
    public Fiber start(String name,String text) {
        return start(name,text,10_000_000,new AtomicBoolean(),List.of(name));
    }
    public Fiber start(String name,String text,long budget,AtomicBoolean cancelled,List<String> commandLine) {
        return start(name,text,budget,cancelled,commandLine,System::nanoTime);
    }

    /** A local development session shares cells and ports without replaying previous source. */
    public Interaction interaction() {
        return createInteraction(null);
    }
    /** Caller-owned token is never reset by the VM, including before compilation. */
    public Interaction interaction(AtomicBoolean cancelled) {
        return createInteraction(Objects.requireNonNull(cancelled));
    }
    private Interaction createInteraction(AtomicBoolean cancelled) {
        NativeLibrary.checkEntry(); checkOwner();
        if(closed || dispatching || interactions.size()>=4 || fibers.size()>=4)throw new IllegalStateException("Interaction unavailable");
        Interaction interaction=new Interaction(cancelled); interactions.add(interaction); return interaction;
    }
    /** Creates an interaction initialized directly from a shared compiled program. */
    public Interaction interaction(CompiledProgram initial, long instructionBudget) {
        Objects.requireNonNull(initial, "initial");
        NativeLibrary.checkEntry(); checkOwner();
        if(closed || dispatching || interactions.size()>=4 || fibers.size()>=4)throw new IllegalStateException("Interaction unavailable");
        Interaction interaction=new Interaction(initial, instructionBudget); interactions.add(interaction); return interaction;
    }
    public final class Interaction implements AutoCloseable {
        private final Fiber fiber;
        private Compiler.Code syntax;
        private boolean disposed;
        private long limit=10_000_000;
        private Debugger debugger;
        private final boolean ownsCancellation;
        private Interaction(CompiledProgram initial, long instructionBudget) {
            if(instructionBudget<1 || instructionBudget>1_000_000_000L)
                throw new IllegalArgumentException("Budget must be 1..1000000000");
            ownsCancellation=true;
            limit=instructionBudget;
            ResourceBudget resources=new ResourceBudget(resourceLimits,new Source.Span("<actor>",0,0,1,1));
            try(ResourceBudget.Scope ignored=ResourceBudget.enter(resources,()->resources.fallback())) {
                AtomicBoolean cancellation=new AtomicBoolean();
                fiber=new Fiber(initial.base,initial.units,initial.code,limit,cancellation,List.of("<actor>"),System::nanoTime,false,true,initial.shareable);
                fibers.add(fiber);
                while(!fiber.isTerminal()) {
                    if(fiber.runSlice(4096)==FiberState.WAITING)fiber.awaitCompletion();
                }
                try { fiber.result(); }
                catch(RuntimeException|Error error) {
                    try { fiber.closeSession(); } catch(RuntimeException|Error cleanup) { error.addSuppressed(cleanup); }
                    try { fiber.closeExpansions(); } catch(RuntimeException|Error cleanup) { error.addSuppressed(cleanup); }
                    throw error;
                }
                syntax=initial.code;
                fiber.interactionCode=initial.code;
            }
        }
        private Interaction(AtomicBoolean externalCancellation) {
            ownsCancellation=externalCancellation==null;
            ResourceBudget resources=new ResourceBudget(resourceLimits,new Source.Span("<repl>",0,0,1,1));
            try(ResourceBudget.Scope ignored=ResourceBudget.enter(resources,()->resources.fallback())) {
            AtomicBoolean cancellation=ownsCancellation ? new AtomicBoolean() : externalCancellation;
            List<String> arguments=checkedArguments(List.of("<repl>"));
            Libraries.Program program=compileProgram("<repl-init>","(values)",limit,cancellation);
            fiber=new Fiber(program,limit,cancellation,arguments,System::nanoTime,false,true,false);
            fibers.add(fiber);
            while(!fiber.isTerminal())fiber.runSlice(4096);
            try { fiber.result(); }
            catch(RuntimeException|Error error) {
                try { fiber.closeSession(); } catch(RuntimeException|Error cleanup) { error.addSuppressed(cleanup); }
                try { fiber.closeExpansions(); } catch(RuntimeException|Error cleanup) { error.addSuppressed(cleanup); }
                throw error;
            }
            syntax=program.code;
            }
        }
        private void check() {
            NativeLibrary.checkEntry(); checkOwner();
            if(disposed || closed || dispatching)throw new IllegalStateException("Interaction is closed or dispatching");
        }
        public Debugger debugger() {
            check();
            if(debugger==null) { debugger=new Debugger(); fiber.debugger=debugger; }
            return debugger;
        }
        public FiberState state() { check(); return fiber.state(); }
        public boolean isTerminal() { check(); return fiber.isTerminal(); }
        public void budget(long instructions) {
            check(); if(instructions<1 || instructions>1_000_000_000L)throw new IllegalArgumentException("Budget must be 1..1000000000");
            limit=instructions;
        }
        public long budget() { check(); return limit; }
        public ResourceLimits.Usage resources() { check(); return fiber.resources(); }
        /** Read-only syntax inspection; repeated previews share the interaction resource ledger. */
        public InputStatus inspectInput(String name,String source) {
            check(); Objects.requireNonNull(name); Objects.requireNonNull(source);
            if(!fiber.isTerminal())throw new IllegalStateException("Finish or cancel the current expression first");
            Source.Span location=new Source.Span(name,0,0,1,1);
            if(ownsCancellation)fiber.cancelled.set(false);
            try(ResourceBudget.Scope ignored=ResourceBudget.enter(fiber.resources,()->location)) {
                return new Reader(name,source,fiber.cancelled).readAll().isEmpty() ? InputStatus.EMPTY : InputStatus.COMPLETE;
            } catch(Source.Error error) {
                if(error.incomplete)return InputStatus.INCOMPLETE;
                throw error;
            }
        }
        public String readLine() {
            check(); StringBuilder line=new StringBuilder(); Ports.Port input=fiber.session().consoleInput();
            while(true) {
                int scalar=input.take(fiber.span);
                if(scalar<0)return line.length()==0 ? null : line.toString();
                if(scalar=='\n')return line.toString();
                if(scalar=='\r') { if(input.peek(0,fiber.span)=='\n')input.take(fiber.span); return line.toString(); }
                line.appendCodePoint(scalar);
                if(line.length()>1_048_576)throw new IllegalArgumentException("Input line exceeds source limit");
            }
        }
        public List<String> syntaxBindings() {
            check(); java.util.Set<String> names=new java.util.TreeSet<>();
            for(Object name:syntax.macros.keySet())names.add(name.toString());
            for(Map.Entry<Object,Binding> entry:syntax.globals.entrySet())
                if(entry.getValue().transformer!=null || entry.getValue().syntax!=null)names.add(entry.getKey().toString());
            return List.copyOf(names);
        }
        public void start(String name,String source) {
            check();
            try(ResourceBudget.Scope ignored=ResourceBudget.enter(fiber.resources,()->fiber.span)) {
            if(!fiber.isTerminal())throw new IllegalStateException("Finish or cancel the current expression first");
            if(fibers.size()>=4)throw new IllegalStateException("Engine live Fiber limit exceeded");
            if(!fiber.cleanupFailures.isEmpty())throw new IllegalStateException("Resource cleanup failed; reset the session");
            if(fiber.knownUnits.size()>=10000)throw new IllegalStateException("Interaction unit limit exceeded; reset the session");
            if(ownsCancellation)fiber.cancelled.set(false);
            Libraries resolver=fiber.program.resolver;
            Libraries.InteractionCheckpoint checkpoint=resolver.new InteractionCheckpoint();
            Compiler.Code next=null;
            List<Compiler.Code> units;
            try {
                next=resolver.interaction(name,source,syntax);
                units=new ArrayList<>(fiber.uninitialized(resolver.unitsFor(next)));
                units.add(next);
                fiber.span=next.instructions.get(0).span;
                installGlobals(units,fiber.userGlobals,fiber.globals,fiber.span);
            } catch (RuntimeException | Error failure) {
                if (next!=null) try { next.closeExpansions(); }
                catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
                checkpoint.rollback(failure);
                throw failure;
            }
            fiber.knownUnits.addAll(units); syntax=next;
            fiber.interactionCode=next;
            fiber.targets=new Targets(); fiber.current=null; fiber.scheduled=null; fiber.args=List.of(); fiber.delivered=null;
            fiber.wind=null; fiber.handlers=null; fiber.result=null; fiber.failure=null; fiber.released=false; fiber.failureFrames=List.of();
            fiber.budget=Math.addExact(fiber.steps,limit); fiber.state=FiberState.READY;
            for(int i=units.size()-1;i>=1;i--)fiber.targets.push(new StartCode(units.get(i),fiber.userGlobals,i<units.size()-1));
            fiber.enterCode(new StartCode(units.get(0),fiber.userGlobals,units.size()>1));
            fibers.add(fiber); if(debugger!=null)debugger.submitted();
            }
        }
        public FiberState pump(long instructions) { check(); return fiber.runSlice(instructions); }
        public void cancel() { fiber.cancel(); }
        public Result result() { check(); return fiber.result(); }
        public Result evaluate(String name,String source) {
            start(name,source);
            while(!fiber.isTerminal()) {
                if(debugger!=null && debugger.paused())throw new IllegalStateException("Debugger paused; resume using pump");
                if(pump(4096)==FiberState.WAITING)fiber.awaitCompletion();
            }
            return result();
        }
        /** Applies a retained procedure to host values without compiling a new source unit. */
        public Result apply(String name,Value procedure,List<Value> arguments) {
            check();
            if(!(procedure instanceof Value.Procedure))
                throw new IllegalArgumentException("Expected a Scheme procedure");
            if(!fiber.isTerminal())throw new IllegalStateException("Finish or cancel the current expression first");
            if(fibers.size()>=4)throw new IllegalStateException("Engine live Fiber limit exceeded");
            if(!fiber.cleanupFailures.isEmpty())throw new IllegalStateException("Resource cleanup failed; reset the session");
            if(ownsCancellation)fiber.cancelled.set(false);
            Source.Span span=new Source.Span(Objects.requireNonNull(name),0,0,1,1);
            try(ResourceBudget.Scope ignored=ResourceBudget.enter(fiber.resources,()->span)) {
                fiber.span=span;
                fiber.targets=new Targets(); fiber.current=null; fiber.scheduled=(Value.Procedure)procedure;
                fiber.args=List.copyOf(arguments); fiber.delivered=null; fiber.wind=null; fiber.handlers=null;
                fiber.result=null; fiber.failure=null; fiber.released=false; fiber.failureFrames=List.of();
                fiber.budget=Math.addExact(fiber.steps,limit); fiber.state=FiberState.READY;
                fibers.add(fiber); if(debugger!=null)debugger.submitted();
                while(!fiber.isTerminal()) {
                    if(debugger!=null && debugger.paused())throw new IllegalStateException("Debugger paused; resume using pump");
                    if(pump(4096)==FiberState.WAITING)fiber.awaitCompletion();
                }
                return result();
            }
        }
        public Debugger.Snapshot snapshot() {
            check();
            return fiber.failure!=null && debugger!=null && debugger.failureSnapshot()!=null ? debugger.failureSnapshot() : fiber.debugSnapshot(null);
        }
        public Debugger.Event event() { check(); return fiber.debugEvent(); }
        public String inspect(String name,int frame) {
            check(); Value value=fiber.debugValue(name,frame);
            if(value instanceof Closure)return fiber.describeClosure((Closure)value);
            if(value instanceof CaseClosure) {
                StringBuilder text=new StringBuilder("case-lambda\n");
                for(Closure clause:((CaseClosure)value).clauses) {
                    if(text.length()>32768) { text.append("...\n"); break; }
                    text.append(fiber.describeClosure(clause));
                }
                return text.toString();
            }
            return Inspector.describe(value);
        }
        /** Returns one retained binding for a trusted host adapter. */
        public Value binding(String name) { check(); return fiber.debugValue(name,0); }
        public List<String> disassemble(String name) { check(); return fiber.disassemble(name,syntax); }
        @Override public void close() {
            NativeLibrary.checkEntry(); checkOwner(); if(disposed)return;
            if(dispatching)throw new IllegalStateException("Cannot close an interaction during dispatch");
            disposed=true; Throwable error=null;
            try { fiber.close(); } catch(RuntimeException|Error failure) { error=failure; }
            try { fiber.closeSession(); } catch(RuntimeException|Error failure) { error=mergeFailure(error,failure); }
            try { fiber.closeExpansions(); } catch(RuntimeException|Error failure) { error=mergeFailure(error,failure); }
            interactions.remove(this);
            if(error!=null)throwFailure(error);
        }
    }

    /** Wait on a dedicated owner dispatcher, without executing Scheme or retiring resources. */
    public boolean awaitWork(java.time.Duration maximumWait) throws InterruptedException {
        NativeLibrary.checkEntry(); checkOwner();
        if(closed)throw new IllegalStateException("Engine is closed");
        if(dispatching)throw new IllegalStateException("Cannot wait during dispatch");
        long nanos=Objects.requireNonNull(maximumWait).toNanos();
        if(nanos<0||nanos>Long.MAX_VALUE/4)throw new IllegalArgumentException("Wait duration is outside the monotonic clock range");
        long deadline=System.nanoTime()+nanos;
        synchronized(wake) {
            while(true) {
                long remaining=Math.max(0,deadline-System.nanoTime());
                for(Fiber fiber:fibers) {
                    if(fiber.state==FiberState.READY||fiber.cancelled.get())return true;
                    if(fiber.pending!=null) {
                        long untilDeadline=fiber.pending.remainingNanos();
                        if(fiber.pending.completion()!=null||untilDeadline==0)return true;
                        remaining=Math.min(remaining,untilDeadline);
                    }
                }
                if(fibers.isEmpty()||remaining==0)return false;
                java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(wake,remaining);
            }
        }
    }
    Fiber start(String name,String text,long budget,AtomicBoolean cancelled,List<String> commandLine,java.util.function.LongSupplier clock) {
        NativeLibrary.checkEntry();
        checkOwner();
        if(closed)throw new IllegalStateException("Engine is closed");
        if(dispatching)throw new IllegalStateException("Engine cannot recursively start an evaluation during dispatch");
        if(fibers.size()>=4)throw new IllegalStateException("Engine live Fiber limit exceeded");
        ResourceBudget resources=new ResourceBudget(resourceLimits,new Source.Span(name,0,0,1,1));
        try(ResourceBudget.Scope ignored=ResourceBudget.enter(resources,()->resources.fallback())) {
            List<String> arguments=checkedArguments(commandLine);
            Objects.requireNonNull(clock);
            Fiber fiber=new Fiber(compileProgram(name,text,budget,cancelled),budget,cancelled,arguments,clock,false);
            try { CompilationInspector.finished(name,text,fiber.code,fiber.program.initializers); }
            catch(RuntimeException|Error failure) {
                try { fiber.close(); } catch(RuntimeException|Error cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
            fibers.add(fiber); return fiber;
        }
    }
    private Libraries.Program compileProgram(String name,String text,long budget,AtomicBoolean cancelled) {
        if(budget<=0)throw new IllegalArgumentException("Instruction budget must be positive");
        Objects.requireNonNull(cancelled);
        if (securityPolicy.mode() == EngineSecurityPolicy.Mode.DATA_ONLY) {
            throw new Source.Error("security:eval-denied", "Evaluation is disabled in DATA_ONLY mode", new Source.Span(name,0,0,1,1));
        }
        EngineSecurityPolicy activePolicy = securityPolicy.isUnrestricted() ? null : securityPolicy;
        return Libraries.compile(name,text,librarySources,nativeLibraries,output,io,cancelled,workingDirectory,activePolicy);
    }
    private static List<String> checkedArguments(List<String> commandLine) {
        List<String> arguments=List.copyOf(commandLine);
        if(arguments.isEmpty()||arguments.size()>4096)throw new IllegalArgumentException("Command line requires 1 to 4096 strings");
        long argumentBytes=0;
        for(String arg:arguments) {
            if(arg.length()>1_048_576)throw new IllegalArgumentException("Command line exceeds byte limit");
            new Value.Str(arg,false); argumentBytes+=arg.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if(argumentBytes>1_048_576)throw new IllegalArgumentException("Command line exceeds byte limit");
        }
        return arguments;
    }
    @Override public void close() {
        NativeLibrary.checkEntry(); checkOwner();
        if(dispatching)throw new IllegalStateException("Cannot close an Engine during dispatch");
        if(closed)return;
        closed=true;
        Throwable failure=null;
        for(Interaction interaction:List.copyOf(interactions)) {
            try { interaction.close(); }
            catch(RuntimeException|Error error) { failure=mergeFailure(failure,error); }
        }
        for(Fiber fiber:List.copyOf(fibers)) {
            try { fiber.close(); }
            catch(RuntimeException|Error error) { failure=mergeFailure(failure,error); }
        }
        if(failure!=null)throwFailure(failure);
    }

    static Throwable mergeFailure(Throwable primary,Throwable next) {
        if(primary==null)return next;
        if(next==null||primary==next)return primary;
        if(next instanceof Error&&!(primary instanceof Error)) { next.addSuppressed(primary); return next; }
        primary.addSuppressed(next); return primary;
    }
    static void throwFailure(Throwable failure) {
        if(failure instanceof Error)throw (Error)failure;
        throw (RuntimeException)failure;
    }

    /** A compiler-owned VM preserves transformer closures and ports across applications. */
    static final class Expansion implements AutoCloseable {
        private final Engine engine;
        private final Fiber fiber;
        private boolean closed;
        private static final class Activation {
            final Object identity;
            final Targets targets;
            final Frame current;
            final Value.Procedure scheduled;
            final List<Value> args;
            final Bundle delivered;
            final Wind wind;
            final Handler handlers;
            final Source.Span span;
            final FiberState state;
            final Result result;
            final Throwable failure;
            final boolean released,dispatching;
            Activation(Fiber fiber,boolean dispatching) {
                identity=fiber.activation; targets=fiber.targets; current=fiber.current; scheduled=fiber.scheduled;
                args=fiber.args; delivered=fiber.delivered; wind=fiber.wind; handlers=fiber.handlers; span=fiber.span;
                state=fiber.state; result=fiber.result; failure=fiber.failure; released=fiber.released; this.dispatching=dispatching;
            }
            void restore(Fiber fiber) {
                fiber.activation=identity; fiber.targets=targets; fiber.current=current; fiber.scheduled=scheduled;
                fiber.args=args; fiber.delivered=delivered; fiber.wind=wind; fiber.handlers=handlers; fiber.span=span;
                fiber.state=state; fiber.result=result; fiber.failure=failure; fiber.released=released;
            }
        }
        Expansion(Compiler.Code code) { this(code,null); }
        Expansion(Compiler.Code code,Libraries libraries) {
            List<NativeLibrary> nativeLibraries=libraries==null?List.of():libraries.nativeLibraries();
            engine=code.expansionIO==null?new Engine(code.expansionOutput,Map.of(),nativeLibraries):new Engine(code.expansionIO,Map.of(),nativeLibraries);
            engine.checkOwner();
            Libraries.Program program=libraries==null?Libraries.expansionProgram(code):Libraries.expansionProgram(code,libraries);
            fiber=engine.new Fiber(program,10_000_000,libraries==null?new AtomicBoolean():libraries.cancellation(),List.of("<expansion>"),System::nanoTime,true);
            engine.fibers.add(fiber);
        }
        Value initialize() {
            fiber.activation=new Object();
            try { return run(); } finally { fiber.activation=null; }
        }
        Value evaluate(Compiler.Code code,List<Compiler.Code> dependencies) {
            return invoke(()-> {
                List<Compiler.Code> units=new ArrayList<>(fiber.uninitialized(dependencies));
                // Transformer compilation uses the resolver's shared expansion VM.
                fiber.knownUnits.addAll(units);
                units.add(code);
                fiber.span=units.get(0).instructions.get(0).span;
                installGlobals(units,fiber.userGlobals,fiber.globals,fiber.span);
                for(int i=units.size()-1;i>=1;i--)fiber.targets.push(new StartCode(units.get(i),fiber.userGlobals,i<units.size()-1));
                fiber.enterCode(new StartCode(units.get(0),fiber.userGlobals,units.size()>1));
                return run();
            });
        }
        private Value invoke(java.util.function.Supplier<Value> operation) {
            if(closed)throw new IllegalStateException("Expansion VM is closed");
            if(fiber.expansionActivations.size()>=64)throw new Source.Error("restriction","Expansion activation depth limit exceeded",fiber.span);
            // Compilation can reenter this VM through eval; cells, resources and the instruction budget remain shared.
            Activation previous=fiber.state==FiberState.RUNNING?new Activation(fiber,engine.dispatching):null;
            if(previous!=null)fiber.expansionActivations.push(previous);
            fiber.activation=new Object(); fiber.targets=new Targets(); fiber.current=null; fiber.scheduled=null;
            fiber.args=List.of(); fiber.delivered=null;
            if(previous==null) { fiber.wind=null; fiber.handlers=null; }
            fiber.state=FiberState.READY; fiber.released=false; fiber.result=null; fiber.failure=null;
            engine.dispatching=false; engine.fibers.add(fiber);
            try { return operation.get(); }
            finally {
                if(previous!=null) {
                    fiber.expansionActivations.pop(); previous.restore(fiber);
                    engine.dispatching=previous.dispatching; engine.fibers.add(fiber);
                } else fiber.activation=null;
            }
        }
        Value apply(Value.Procedure procedure,Value input,Source.Span span) {
            return invoke(()-> { fiber.scheduled=procedure; fiber.args=List.of(input); fiber.span=span; return run(); });
        }
        private Value run() {
            while(!fiber.isTerminal()) {
                if(fiber.runSlice(4096)==FiberState.WAITING)
                    throw new Source.Error("unsupported","Asynchronous host calls are unavailable during expansion",fiber.span);
            }
            Result result=fiber.result();
            if(result.exitStatus!=null)throw new Source.Error("syntax","Transformer exited during expansion",fiber.span);
            if(result.values.size()!=1)throw new Source.Error("syntax","Transformer must return exactly one value",fiber.span);
            return result.value;
        }
        @Override public void close() {
            try(ResourceBudget.Scope ignored=ResourceBudget.suspend()) { closeOwned(); }
        }
        private void closeOwned() {
            if(closed)return; closed=true; Throwable failure=null;
            try { engine.close(); } catch(RuntimeException|Error error) { failure=error; }
            try { fiber.closeSession(); } catch(RuntimeException|Error error) { failure=mergeFailure(failure,error); }
            try { fiber.closeExpansions(); } catch(RuntimeException|Error error) { failure=mergeFailure(failure,error); }
            if(failure!=null)throwFailure(failure);
        }
    }

    public final class Fiber implements AutoCloseable {
        public final String id=java.util.UUID.randomUUID().toString();
        private final long generation=1;
        private long budget;
        private final AtomicBoolean cancelled;
        private final java.util.function.LongSupplier clock;
        private final Libraries.Program program;
        private final ResourceBudget resources;
        private final Compiler.Code code;
        private Ports.Session session;
        private Records.Registry records;
        private final List<String> commandLine;
        private final boolean retainExpansionResources;
        private final boolean interactive;
        private final boolean sharedProgram;
        private Compiler.Code interactionCode;
        private Debugger debugger;
        private List<Frame> failureFrames=List.of();
        private final Globals globals;
        private final Globals userGlobals;
        private final Object owner=new Object();
        private Object activation;
        private final Deque<Expansion.Activation> expansionActivations=new ArrayDeque<>(2);
        private final java.util.Set<Compiler.Code> knownUnits=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>(4));
        private final Map<Compiler.Code,Boolean> invocations=new java.util.IdentityHashMap<>(4);
        private final List<Throwable> cleanupFailures=new ArrayList<>(0);
        private Targets targets=new Targets();
        private Frame current;
        private Value.Procedure scheduled;
        private List<Value> args=List.of();
        private Bundle delivered;
        private Wind wind;
        private Handler handlers;
        private Source.Span span;
        private long steps, operationSequence;
        private int maxFrames=1;
        private PendingToken pending;
        private volatile FiberState state=FiberState.READY;
        private Result result;
        private Throwable failure;
        private boolean released;

        private Fiber(Libraries.Program program,long budget,AtomicBoolean cancelled,List<String> commandLine,java.util.function.LongSupplier clock,
                boolean retainExpansionResources) {
            this(program,budget,cancelled,commandLine,clock,retainExpansionResources,false,false);
        }
        private Fiber(Libraries.Program program,long budget,AtomicBoolean cancelled,List<String> commandLine,java.util.function.LongSupplier clock,
                boolean retainExpansionResources,boolean interactive,boolean sharedProgram) {
            this(program, null, program.code, budget, cancelled, commandLine, clock, retainExpansionResources, interactive, sharedProgram);
        }
        private Fiber(Libraries.Program program,List<Compiler.Code> precompiledUnits,Compiler.Code entryCode,long budget,AtomicBoolean cancelled,List<String> commandLine,java.util.function.LongSupplier clock,
                boolean retainExpansionResources,boolean interactive,boolean sharedProgram) {
        if (budget <= 0) throw new IllegalArgumentException("Instruction budget must be positive");
        this.resources=ResourceBudget.current()==null
            ? new ResourceBudget(resourceLimits,new Source.Span("<expansion>",0,0,1,1)) : ResourceBudget.current();
        this.budget=budget; this.cancelled=Objects.requireNonNull(cancelled); this.clock=Objects.requireNonNull(clock);
        // Public entry points validate and freeze arguments before acquiring expansion resources.
        this.commandLine=commandLine;
        this.program=program; this.retainExpansionResources=retainExpansionResources;
        this.interactive=interactive; this.sharedProgram=sharedProgram;
        code = entryCode;
        if (io != null) {
            try { session=new Ports.Session(output,io,program.resolver.workingDirectory); }
            catch(RuntimeException|Error failure) {
                try { closeExpansions(); } catch(RuntimeException|Error cleanup) { throwFailure(mergeFailure(failure,cleanup)); }
                throw failure;
            }
        }
        try {
            if (nativeLibraries.isEmpty()) {
                this.globals = STATIC_ROOT_GLOBALS;
            } else if (nativeLibraries.size() == 1) {
                this.globals = new Globals(STATIC_GLOBALS, nativeLibraries.get(0).cells(), null, null, false, null);
            } else {
                Map<Object, Cell> merged = new HashMap<>();
                for (NativeLibrary library : nativeLibraries) merged.putAll(library.cells());
                this.globals = new Globals(STATIC_GLOBALS, Map.copyOf(merged), null, null, false, null);
            }
            this.userGlobals = program.code.strict
                    ? new Globals(Map.of(), this.globals, null, false)
                    : new Globals(Map.of(), this.globals, this.globals, true);
            List<Compiler.Code> units;
            if (precompiledUnits != null) {
                units = precompiledUnits;
            } else {
                units = new ArrayList<>(program.initializers.size() + 1);
                units.addAll(program.initializers);
                units.add(program.code);
            }
            knownUnits.addAll(units);
            span = code.instructions.get(0).span;
            installGlobals(units, userGlobals, globals, span);
            for (int i = units.size() - 1; i >= 1; i--)
                targets.push(new StartCode(units.get(i), userGlobals, i < units.size() - 1));
            enterCode(new StartCode(units.get(0), userGlobals, units.size() > 1));
        } catch(RuntimeException|Error error) {
            try { closeSession(); } catch(RuntimeException|Error cleanup) { error.addSuppressed(cleanup); }
            try { closeExpansions(); } catch(RuntimeException|Error cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
        }
        Ports.Session session() {
            if (session == null) session = new Ports.Session(output, io, program.resolver.workingDirectory);
            return session;
        }
        void closeSession() {
            if (session != null) session.close();
        }
        Records.Registry records() {
            if (records == null) records = new Records.Registry();
            return records;
        }

        public FiberState state() { return state; }
        public String engineId() { return Engine.this.engineId; }
        public long generation() { return generation; }
        public boolean isTerminal() { return state==FiberState.SUCCEEDED||state==FiberState.FAILED||state==FiberState.CANCELLED; }
        public long instructions() { checkOwner(); return steps; }
        public ResourceLimits.Usage resources() { checkOwner(); return resources.usage(); }
        public List<Throwable> cleanupFailures() { checkOwner(); return List.copyOf(cleanupFailures); }
        public long pendingNanos() { checkOwner(); return pending==null ? 0 : pending.remainingNanos(); }
        boolean hasPendingOperation() { checkOwner(); return pending!=null; }
        private List<Frame> debugFrames() {
            List<Frame> frames=new ArrayList<>();
            if(current!=null)frames.add(current);
            java.util.Set<Frame> seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            if(current!=null)seen.add(current);
            for(Target target:targets)if(target instanceof Caller && seen.add(((Caller)target).frame))frames.add(((Caller)target).frame);
            return frames.isEmpty() ? failureFrames : frames;
        }
        private void captureCallTrace(Source.Error error) {
            if(!error.callTrace().frames.isEmpty())return;
            List<Source.CallFrame> frames=new ArrayList<>();
            java.util.Set<Frame> seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            if(current!=null) {
                frames.add(new Source.CallFrame(current.code.debugName,error.span)); seen.add(current);
            }
            int visited=0; boolean truncated=false;
            // Error reporting must stay bounded even after a resource budget has been exhausted.
            for(Target target:targets) {
                if(++visited>4096) { truncated=true; break; }
                if(!(target instanceof Caller))continue;
                Frame frame=((Caller)target).frame;
                if(seen.contains(frame))continue;
                if(frames.size()==Source.CallTrace.LIMIT) { truncated=true; break; }
                seen.add(frame);
                int pc=Math.max(0,Math.min(frame.pc-1,frame.code.instructions.size()-1));
                frames.add(new Source.CallFrame(frame.code.debugName,frame.code.instructions.get(pc).span));
            }
            error.attachCallTrace(new Source.CallTrace(frames,truncated));
        }
        private String procedureName(Value.Procedure procedure) {
            if(procedure instanceof Closure)return ((Closure)procedure).code.debugName;
            if(procedure instanceof CaseClosure)return "case-lambda";
            for(Map.Entry<Object,Cell> entry:userGlobals.entrySet())
                if(entry.getValue().initialized && entry.getValue().value==procedure)return entry.getKey().toString();
            for(Map.Entry<Object,Cell> entry:globals.entrySet())
                if(entry.getValue().initialized && entry.getValue().value==procedure)return entry.getKey().toString();
            return procedure instanceof Continuation ? "continuation" : procedure.getClass().getSimpleName();
        }
        boolean debugProcedureMatches(String name) {
            if(scheduled==null)return false;
            Cell direct=userGlobals.get(name);
            if(direct!=null && direct.initialized && direct.value==scheduled)return true;
            Binding alias=interactionCode==null ? null : interactionCode.globals.get(name);
            Cell imported=alias==null ? null : userGlobals.get(alias);
            if(imported!=null && imported.initialized && imported.value==scheduled)return true;
            for(Map.Entry<Object,Cell> entry:userGlobals.entrySet())
                if(name.equals(entry.getKey().toString()) && entry.getValue().initialized && entry.getValue().value==scheduled)return true;
            return false;
        }
        private String describeClosure(Closure closure) {
            StringBuilder text=new StringBuilder("closure ").append(closure.code.debugName)
                .append(" parameters=").append(closure.code.parameters).append(" rest=").append(closure.code.rest).append('\n');
            Compiler.Code lexical=closure.code.parent; Env environment=closure.captured;
            for(int depth=0;environment!=null && depth<16;depth++,environment=environment.parent) {
                text.append("captured-scope=").append(depth).append('\n');
                for(int slot=0;slot<Math.min(environment.locals.length,32);slot++) {
                    String name=lexical!=null && slot<lexical.locals.size() ? lexical.locals.get(slot).toString() : "slot"+slot;
                    Cell cell=environment.locals[slot];
                    text.append("  ").append(name).append(" = ").append(cell.initialized ? Debugger.render(cell.value) : "#<uninitialized>").append('\n');
                }
                lexical=lexical==null ? null : lexical.parent;
                if(text.length()>32768) { text.append("...\n"); break; }
            }
            return text.toString();
        }
        Debugger.Event debugEvent() {
            checkOwner(); Source.Span location=span;
            int pc=current==null ? -1 : current.pc;
            String operation=state.name(), procedure="";
            if(scheduled!=null) { procedure=procedureName(scheduled); operation="CALL "+procedure; }
            else if(pending!=null)operation="PENDING";
            else if(delivered!=null)operation="DELIVER";
            else if(current!=null && current.pc<current.code.instructions.size()) {
                Compiler.Instruction instruction=current.code.instructions.get(current.pc);
                location=instruction.span; operation=instruction.op.name();
            }
            int depth=Math.max(1,debugFrames().size());
            boolean tail=current!=null && current.pc>0 && current.pc<=current.code.instructions.size()
                && current.code.instructions.get(current.pc-1).op==Compiler.Op.TAILCALL && scheduled!=null;
            return new Debugger.Event(steps,location,depth,pc,operation,procedure,tail || operation.equals("TAILCALL"));
        }
        Debugger.Snapshot debugSnapshot(Throwable error) {
            checkOwner(); List<Debugger.Frame> frames=new ArrayList<>();
            boolean truncated=false; int captured=0;
            for(Frame frame:debugFrames()) {
                if(frames.size()>=128 || captured>=2048) { truncated=true; break; }
                List<Map<String,String>> environments=new ArrayList<>();
                Env environment=frame.env; Compiler.Code lexical=frame.code;
                for(int depth=0;environment!=null && depth<16;depth++,environment=environment.parent) {
                    Map<String,String> locals=new java.util.LinkedHashMap<>();
                    for(int slot=0;slot<environment.locals.length;slot++) {
                        if(slot>=128 || captured++>=2048) { truncated=true; break; }
                        String name=lexical!=null && slot<lexical.locals.size() ? lexical.locals.get(slot).toString() : "slot"+slot;
                        Cell cell=environment.locals[slot];
                        locals.put(name,cell.initialized ? Debugger.render(cell.value) : "#<uninitialized>");
                    }
                    environments.add(java.util.Collections.unmodifiableMap(locals));
                    lexical=lexical==null ? null : lexical.parent;
                }
                if(environment!=null)truncated=true;
                List<String> operands=new ArrayList<>();
                for(Bundle bundle:frame.stack) {
                    if(operands.size()>=128 || captured>=2048) { truncated=true; break; }
                    List<String> values=new ArrayList<>(); for(Value value:bundle.values) {
                        if(captured++>=2048) { truncated=true; break; }
                        values.add(Debugger.render(value));
                    }
                    operands.add(values.toString());
                }
                int pc=Math.max(0,Math.min(frame.pc,frame.code.instructions.size()-1));
                frames.add(new Debugger.Frame(frames.size(),frame.pc,frame.code.debugName,
                    error!=null && frames.isEmpty() ? span : frame.code.instructions.get(pc).span,environments,operands));
            }
            Map<String,String> visible=new java.util.TreeMap<>();
            for(Map.Entry<Object,Cell> entry:userGlobals.entrySet()) {
                String name=entry.getKey().toString();
                if(visible.size()>=4096) { truncated=true; break; }
                if(!name.startsWith("%"))visible.put(name,
                    entry.getValue().initialized ? Debugger.render(entry.getValue().value) : "#<uninitialized>");
            }
            if(interactionCode!=null)for(Map.Entry<Object,Binding> alias:interactionCode.globals.entrySet()) {
                Cell cell=userGlobals.get(alias.getValue());
                if(cell!=null && visible.size()<4096)visible.put(alias.getKey().toString(),
                    cell.initialized ? Debugger.render(cell.value) : "#<uninitialized>");
            }
            int handlerCount=0,windCount=0;
            for(Handler handler=handlers;handler!=null;handler=handler.parent)handlerCount++;
            for(Wind dynamic=wind;dynamic!=null;dynamic=dynamic.parent)windCount++;
            List<String> arguments=new ArrayList<>();
            if(scheduled!=null)for(Value argument:args) {
                if(arguments.size()>=128) { truncated=true; break; }
                arguments.add(Debugger.render(argument));
            }
            Debugger.Event event=debugEvent();
            if(error!=null)event=new Debugger.Event(steps,span,event.depth,event.pc,"ERROR",event.procedure,false);
            return new Debugger.Snapshot(engineId,id,state.name(),pending==null ? "none" : "remaining-nanos="+pending.remainingNanos(),
                error==null ? failure==null ? "" : failure.toString() : error.toString(),steps,Math.max(0,budget-steps),operationSequence,
                maxFrames,handlerCount,windCount,knownUnits.size(),cleanupFailures.size(),event,frames,visible,
                scheduled==null ? "none" : procedureName(scheduled),arguments,truncated);
        }
        private Value debugValue(String name,int selected) {
            List<Frame> frames=debugFrames();
            if(selected<0 || selected>=Math.max(1,frames.size()))throw new IllegalArgumentException("Unknown frame");
            if(!frames.isEmpty()) {
                Frame frame=frames.get(selected); Env environment=frame.env; Compiler.Code lexical=frame.code;
                while(environment!=null) {
                    for(int slot=0;slot<environment.locals.length && lexical!=null && slot<lexical.locals.size();slot++)
                        if(name.equals(lexical.locals.get(slot).toString()))return environment.locals[slot].get(span);
                    environment=environment.parent; lexical=lexical==null ? null : lexical.parent;
                }
                Cell direct=frame.env.globals.get(name); if(direct!=null)return direct.get(span);
                Binding alias=frame.code.globals.get(name);
                if(alias!=null && frame.env.globals.containsKey(alias))return frame.env.globals.get(alias).get(span);
                for(Map.Entry<Object,Cell> entry:frame.env.globals.entrySet())if(name.equals(entry.getKey().toString()))return entry.getValue().get(span);
            }
            Cell direct=userGlobals.get(name); if(direct!=null)return direct.get(span);
            Binding alias=interactionCode==null ? null : interactionCode.globals.get(name);
            if(alias!=null && userGlobals.containsKey(alias))return userGlobals.get(alias).get(span);
            for(Map.Entry<Object,Cell> entry:userGlobals.entrySet())if(name.equals(entry.getKey().toString()))return entry.getValue().get(span);
            throw new IllegalArgumentException("Unknown binding: "+name);
        }
        private List<String> disassemble(String name,Compiler.Code latest) {
            Compiler.Code selected=current==null ? latest : current.code;
            if(name!=null && !name.isEmpty()) {
                Value value=debugValue(name,0);
                if(!(value instanceof Closure))throw new IllegalArgumentException("Expected a Scheme closure: "+name);
                selected=((Closure)value).code;
            }
            List<String> output=new ArrayList<>();
            appendDisassembly(output,selected);
            if(selected.bodyScope!=null)appendDisassembly(output,selected.bodyScope);
            return List.copyOf(output);
        }
        private void appendDisassembly(List<String> output,Compiler.Code selected) {
            output.add(selected.debugName+" parameters="+selected.parameters+" rest="+selected.rest+" locals="+selected.locals);
            for(int pc=0;pc<selected.instructions.size();pc++) {
                Compiler.Instruction instruction=selected.instructions.get(pc); Object arg=instruction.arg;
                String operand=arg instanceof Value ? Debugger.render((Value)arg) : arg instanceof Compiler.Address
                    ? "depth="+((Compiler.Address)arg).depth+" slot="+((Compiler.Address)arg).slot
                    : arg instanceof Compiler.Code ? ((Compiler.Code)arg).debugName : String.valueOf(arg);
                output.add(pc+" "+instruction.op+" "+operand+" @ "+instruction.span);
            }
        }
        public void cancel() { cancelled.set(true); signalWork(); }
        public Result result() {
            checkOwner();
            if(!isTerminal())throw new IllegalStateException("Fiber is not terminal");
            if(failure instanceof RuntimeException)throw (RuntimeException)failure;
            if(failure instanceof Error)throw (Error)failure;
            return result;
        }

        public FiberState runSlice(long maximumInstructions) {
            return runSlice(maximumInstructions, false);
        }
        FiberState runSlice(long maximumInstructions, boolean yieldAfterHostCompletion) {
            NativeLibrary.checkEntry(); checkOwner();
            try(ResourceBudget.Scope ignored=ResourceBudget.enter(resources,()->span)) {
                return runSliceMetered(maximumInstructions, yieldAfterHostCompletion);
            }
        }
        private FiberState runSliceMetered(long maximumInstructions, boolean yieldAfterHostCompletion) {
        NativeLibrary.checkEntry(); checkOwner();
        if(maximumInstructions<=0)throw new IllegalArgumentException("Slice instruction count must be positive");
        if(dispatching||state==FiberState.RUNNING)throw new IllegalStateException("Recursive Fiber dispatch is forbidden");
        if(isTerminal())return state;
        dispatching=true; state=FiberState.RUNNING;
        long sliceSteps=0;
        Fiber previousFiber = ACTIVE_FIBER.get();
        ACTIVE_FIBER.set(this);
        try {
            while (true) {
                if (cancelled.get()) throw new Source.Error("cancelled", "Execution cancelled", span);
                if (steps >= budget) throw new Source.Error("resource", "Instruction budget exhausted", span);
                if(pending!=null) {
                    pending.expire();
                    if(pending.completion()==null) { state=FiberState.WAITING; return state; }
                }
                if(sliceSteps>=maximumInstructions) { state=FiberState.READY; return state; }
                if(debugger!=null && debugger.before(this)) { state=FiberState.READY; return state; }
                steps++; sliceSteps++;
                resources.consumeWork(1);
                try {
                if(pending!=null) {
                    // A callback can publish its result before its native invocation returns.
                    // Give the executor a safe point before Scheme can start another operation.
                    if (yieldAfterHostCompletion) maximumInstructions = sliceSteps;
                    PendingToken completed=pending; pending=null;
                    PendingToken.Completion completion=completed.completion();
                    Throwable cleanup=retire(completed,PendingToken.State.ABANDONED);
                    if(cleanup!=null)throwFailure(cleanup);
                    if(completion.error!=null)throw completion.error;
                    if(completion.values==null)throw new Source.Error("host","Invalid pending operation terminal state",span);
                    delivered=new Bundle(completion.values);
                }
                if (delivered != null) {
                    if (targets.isEmpty()) { finish(new Result(delivered.values,steps,maxFrames,null,resources.usage()),null); return state; }
                    Target target = targets.pop();
                    if (target instanceof StartUser) {
                        StartUser start = (StartUser) target; Globals user = userGlobals;
                        List<Compiler.Code> units = new ArrayList<>(start.program.initializers); units.add(start.program.code);
                        knownUnits.addAll(units);
                        installGlobals(units, user, globals, span);
                        for (int i = units.size() - 1; i >= 1; i--) targets.push(new StartCode(units.get(i), user,i<units.size()-1));
                        enterCode(new StartCode(units.get(0),user,units.size()>1));
                    } else if (target instanceof StartCode) {
                        if(!enterCode((StartCode)target))continue;
                    } else if(target instanceof UnitReady) {
                        Compiler.Code unit=((UnitReady)target).code;
                        if(Boolean.TRUE.equals(invocations.put(unit,true)))
                            throw new Source.Error("assertion","Library initialization continuation reentered",span);
                        continue;
                    } else if (target instanceof NativeResume) {
                        NativeResume returned=(NativeResume)target; span=returned.span;
                        List<Value> results=delivered.values;
                        scheduled=new NativeSteps.Procedure(0,0,(a,s)->returned.resume.apply(results)); args=List.of();
                    } else if (target instanceof Caller) {
                        Frame frame = ((Caller) target).frame;
                        current = frame.shared ? new Frame(frame) : frame;
                        current.stack.add(delivered);
                    } else if (target instanceof Receiver) {
                        scheduled = ((Receiver) target).procedure; args = delivered.values;
                    } else if (target instanceof WindStart) {
                        WindStart start = (WindStart) target;
                        scheduled = Primitives.procedure(start.thunk, span);
                        wind = start.wind; targets.push(new WindFinish(wind)); args = List.of();
                    } else if (target instanceof WindFinish) {
                        WindFinish finish = (WindFinish) target;
                        wind = finish.wind.parent; handlers = finish.wind.handlers; targets.push(new Restore(delivered));
                        scheduled = Primitives.procedure(finish.wind.after, span); args = List.of();
                    } else if (target instanceof EnvironmentReady) {
                        delivered=Bundle.one(((EnvironmentReady)target).environment); continue;
                    } else if (target instanceof Restore) {
                        delivered = ((Restore) target).result; continue;
                    } else if (target instanceof HandlerFinish) {
                        handlers = ((HandlerFinish) target).previous; continue;
                    } else if (target instanceof HandlerReturn) {
                        HandlerReturn returned = (HandlerReturn) target;
                        if (returned.continuable) { handlers = returned.handler; continue; }
                        scheduled = new ControlProcedure(Control.RAISE);
                        args = List.of(Conditions.failure("&non-continuable", "Non-continuable exception handler returned", delivered.values));
                    } else {
                        Transfer transfer = (Transfer) target;
                        if (transfer.entered != null) wind = transfer.entered;
                        if (transfer.exitIndex < transfer.exits.size()) {
                            Wind leaving = transfer.exits.get(transfer.exitIndex); wind = leaving.parent; handlers = leaving.handlers;
                            targets.push(new Transfer(transfer.destination, transfer.result, transfer.exits, transfer.enters,
                                transfer.exitIndex + 1, transfer.enterIndex, null));
                            scheduled = Primitives.procedure(leaving.after, span); args = List.of();
                        } else if (transfer.enterIndex < transfer.enters.size()) {
                            Wind entering = transfer.enters.get(transfer.enterIndex);
                            handlers = entering.handlers;
                            targets.push(new Transfer(transfer.destination, transfer.result, transfer.exits, transfer.enters,
                                transfer.exitIndex, transfer.enterIndex + 1, entering));
                            scheduled = entering.before; args = List.of();
                        } else {
                            targets = snapshot(transfer.destination.targets); wind = transfer.destination.wind;
                            handlers = transfer.destination.handlers;
                            delivered = transfer.result; continue;
                        }
                    }
                    delivered = null; continue;
                }
                if (scheduled != null) {
                    Value.Procedure procedure = scheduled; scheduled = null;
                    if (procedure instanceof Primitives.Native) {
                        try(RuntimeChecks.Scope checks=RuntimeChecks.enter(cancelled::get,()->span)) {
                            RuntimeChecks.check();
                            delivered = Bundle.one(((Primitives.Native) procedure).call(args, span));
                            RuntimeChecks.check();
                        }
                        catch (ArithmeticException ex) { throw new Source.Error("numeric", ex.getMessage(), span); }
                        catch (IndexOutOfBoundsException ex) { throw new Source.Error("range", "Index outside value bounds", span); }
                        catch (IllegalArgumentException ex) { throw new Source.Error("assertion", ex.getMessage(), span); }
                    } else if (procedure instanceof NativeSteps.Procedure) {
                        NativeSteps.Step step;
                        try(RuntimeChecks.Scope checks=RuntimeChecks.enter(cancelled::get,()->span)) {
                            RuntimeChecks.check(); step=((NativeSteps.Procedure)procedure).call(args,span); RuntimeChecks.check();
                        }
                        catch(ArithmeticException ex) { throw new Source.Error("numeric",ex.getMessage(),span); }
                        catch(IndexOutOfBoundsException ex) { throw new Source.Error("range","Index outside value bounds",span); }
                        catch(IllegalArgumentException ex) { throw new Source.Error("assertion",ex.getMessage(),span); }
                        if(step.result!=null)delivered=new Bundle(step.result);
                        else if(step.next!=null) { scheduled=NativeSteps.scheduled(step); args=List.of(); }
                        else {
                            targets.push(new NativeResume(step.resume,span)); scheduled=step.callback; args=step.args;
                        }
                    } else if(procedure instanceof NativeLibrary.AsyncProcedure) {
                        if(operationSequence==Long.MAX_VALUE)throw new Source.Error("restriction","Host operation identity exhausted",span);
                        HostCallContext context=new HostCallContext(engineId,id,generation,++operationSequence,span,clock,this::publish,cancelled);
                        try {
                            HostOutcome outcome=((NativeLibrary.AsyncProcedure)procedure).call(context,args,cancelled);
                            if(outcome instanceof HostOutcome.Pending) {
                                PendingToken token=((HostOutcome.Pending)outcome).token;
                                if(token!=context.token||token.generation!=generation||!token.fiberId.equals(id)||!token.engineId.equals(engineId))
                                    throw new Source.Error("host","Pending token does not belong to this host invocation",span);
                                if(retainExpansionResources)
                                    throw new Source.Error("unsupported","Asynchronous host calls are unavailable during expansion",span);
                                pending=token;
                            } else {
                                if(context.token!=null)throw new Source.Error("host","Host registered a pending operation without returning it",span);
                                if(outcome instanceof HostOutcome.Failed)throw ((HostOutcome.Failed)outcome).error;
                                delivered=new Bundle(((HostOutcome.Done)outcome).values);
                            }
                        } catch(RuntimeException|Error error) {
                            if(context.token!=null&&context.token!=pending) {
                                Throwable cleanup=retire(context.token,PendingToken.State.ABANDONED);
                                if(cleanup!=null)throwFailure(mergeFailure(error,cleanup));
                            }
                            throw error;
                        } finally { context.seal(); }
                    } else if (procedure instanceof NativeLibrary.SyncProcedure) {
                        delivered = new Bundle(((NativeLibrary.SyncProcedure) procedure).call(args, span, cancelled));
                    } else if (procedure instanceof Primitives.Multiple) {
                        try(RuntimeChecks.Scope checks=RuntimeChecks.enter(cancelled::get,()->span)) {
                            RuntimeChecks.check(); delivered = new Bundle(((Primitives.Multiple) procedure).call(args, span)); RuntimeChecks.check();
                        }
                        catch (ArithmeticException ex) { throw new Source.Error("numeric", ex.getMessage(), span); }
                        catch (IllegalArgumentException ex) { throw new Source.Error("assertion", ex.getMessage(), span); }
                    } else if (procedure instanceof Closure) {
                        Closure closure = (Closure) procedure;
                        int fixed = closure.code.parameters.size();
                        if (args.size() < fixed || closure.code.rest == null && args.size() != fixed)
                            throw new Source.Error("arity", "Procedure argument count mismatch", span);
                        Env env = new Env(closure.captured, closure.code.locals.size());
                        for (int i = 0; i < fixed; i++) env.locals[i].set(args.get(i));
                        if (closure.code.rest != null) env.locals[fixed].set(Value.list(args.subList(fixed, args.size()), true));
                        current = new Frame(closure.code, env);
                        maxFrames = Math.max(maxFrames, 1+targets.callers);
                    } else if (procedure instanceof CaseClosure) {
                        for (Closure clause : ((CaseClosure) procedure).clauses) {
                            int fixed = clause.code.parameters.size();
                            if (args.size() == fixed || clause.code.rest != null && args.size() >= fixed) { scheduled = clause; break; }
                        }
                        if (scheduled == null) throw new Source.Error("arity", "No case-lambda clause accepts argument count", span);
                    } else if (procedure instanceof Continuation) {
                        Continuation continuation = (Continuation) procedure;
                        if (continuation.owner != owner) throw new Source.Error("continuation", "Continuation belongs to another evaluation", span);
                        for(Expansion.Activation parent:expansionActivations)if(parent.identity==continuation.activation)
                            throw new ExpansionEscape(continuation,args,wind,handlers,span);
                        transfer(continuation,args);
                    } else {
                        switch (((ControlProcedure) procedure).control) {
                            case NULL_ENVIRONMENT: case REPORT_ENVIRONMENT: {
                                if (!securityPolicy.allowDynamicEval())
                                    throw new Source.Error("security:eval-denied", "Dynamic eval environments are denied by security policy", span);
                                Primitives.arity(args,1,span);
                                if(!Primitives.integer(args.get(0),span).equals(java.math.BigInteger.valueOf(5)))
                                    throw new Source.Error("assertion","Report environment version must be exact integer 5",span);
                                delivered=Bundle.one(new DynamicEval.Environment(owner,StandardLibraries.reportEnvironment(
                                    ((ControlProcedure)procedure).control==Control.NULL_ENVIRONMENT))); break;
                            }
                            case ENVIRONMENT: {
                                if (!securityPolicy.allowDynamicEval())
                                    throw new Source.Error("security:eval-denied", "Dynamic environment is denied by security policy", span);
                                DynamicEval conversion=new DynamicEval(span,cancelled); List<Datum> specs=new ArrayList<>();
                                for(Value arg:args)specs.add(conversion.datum(arg));
                                DynamicEval.Environment environment=new DynamicEval.Environment(owner,program.resolver.environment(specs));
                                List<Compiler.Code> units=uninitialized(program.resolver.unitsFor(environment.imports));
                                knownUnits.addAll(units);
                                installGlobals(units,userGlobals,globals,span);
                                if(units.isEmpty())delivered=Bundle.one(environment);
                                else {
                                    targets.push(new EnvironmentReady(environment));
                                    for(int i=units.size()-1;i>=1;i--)targets.push(new StartCode(units.get(i),userGlobals,true));
                                    enterCode(new StartCode(units.get(0),userGlobals,true));
                                }
                                break;
                            }
                            case EVAL: {
                                if (!securityPolicy.allowDynamicEval())
                                    throw new Source.Error("security:eval-denied", "Dynamic eval is denied by security policy", span);
                                Primitives.arity(args,2,span);
                                if(!(args.get(1) instanceof DynamicEval.Environment))throw new Source.Error("assertion","Expected eval environment",span);
                                DynamicEval.Environment environment=(DynamicEval.Environment)args.get(1);
                                if(environment.owner!=owner)throw new Source.Error("assertion","Eval environment belongs to another evaluation",span);
                                Compiler.Code evaluated;
                                try { evaluated=program.resolver.compiler().compileExpression(new DynamicEval(span,cancelled).datum(args.get(0)),environment.imports); }
                                catch(Source.Error failure) {
                                    if (failure.raised.isPresent()) throw failure;
                                    if(!failure.code.equals("compile")&&!failure.code.equals("syntax"))throw failure;
                                    Value condition=new Value.Condition(List.of(Conditions.simple("&syntax",List.of(args.get(0),Value.FALSE)),
                                        Conditions.simple("&message",List.of(new Value.Str(failure.getMessage(),false)))));
                                    throw new Source.Error("syntax",failure.getMessage(),failure.span,condition);
                                }
                                BytecodeVerifier.verify(evaluated, securityPolicy.isUnrestricted() ? null : securityPolicy);
                                List<Compiler.Code> dependencies=uninitialized(program.resolver.unitsFor(evaluated));
                                knownUnits.addAll(dependencies);
                                installGlobals(dependencies,userGlobals,globals,span);
                                Globals evaluationGlobals = userGlobals.snapshot();
                                // Frames, escaped closures and continuations retain the code they use.
                                // The resolver owns its macro expansion resources.
                                installGlobals(List.of(evaluated),evaluationGlobals,globals,span);
                                if(dependencies.isEmpty())current=new Frame(evaluated,new Env(evaluationGlobals));
                                else {
                                    targets.push(new StartCode(evaluated,evaluationGlobals));
                                    for(int i=dependencies.size()-1;i>=1;i--)targets.push(new StartCode(dependencies.get(i),userGlobals,true));
                                    enterCode(new StartCode(dependencies.get(0),userGlobals,true));
                                }
                                break;
                            }
                            case VALUES: delivered = new Bundle(args); break;
                            case APPLY: {
                                if (args.size() < 2) throw new Source.Error("arity", "apply requires a procedure and argument list", span);
                                scheduled = Primitives.procedure(args.get(0), span);
                                List<Value> expanded = new ArrayList<>(args.subList(1, args.size() - 1));
                                try { expanded.addAll(Value.properList(args.get(args.size() - 1), span)); }
                                catch (IllegalArgumentException ex) { throw new Source.Error("type", ex.getMessage(), span); }
                                args = expanded; break;
                            }
                            case CALL_WITH_VALUES:
                                Primitives.arity(args, 2, span);
                                scheduled = Primitives.procedure(args.get(0), span);
                                targets.push(new Receiver(Primitives.procedure(args.get(1), span)));
                                args = List.of(); break;
                            case CALL_CC:
                                if (!securityPolicy.allowCallCC())
                                    throw new Source.Error("security:opcode-denied", "call/cc is denied by security policy", span);
                                Primitives.arity(args, 1, span);
                                scheduled = Primitives.procedure(args.get(0), span);
                                args = List.of(new Continuation(owner,activation,targets,wind,handlers)); break;
                            case DYNAMIC_WIND: {
                                if (!securityPolicy.allowCallCC())
                                    throw new Source.Error("security:opcode-denied", "dynamic-wind is denied by security policy", span);
                                Primitives.arity(args, 3, span);
                                Value.Procedure before = Primitives.procedure(args.get(0), span);
                                // R6RS delays thunk/after restrictions until their actual calls.
                                targets.push(new WindStart(new Wind(wind, before, args.get(2), handlers), args.get(1)));
                                scheduled = before; args = List.of(); break;
                            }
                            case WITH_HANDLER: {
                                Primitives.arity(args, 2, span);
                                Value.Procedure handler = Primitives.procedure(args.get(0), span);
                                Value.Procedure thunk = Primitives.procedure(args.get(1), span);
                                targets.push(new HandlerFinish(handlers)); handlers = new Handler(handlers, handler);
                                scheduled = thunk; args = List.of(); break;
                            }
                            case RAISE: case RAISE_CONTINUABLE: {
                                Primitives.arity(args, 1, span);
                                if (handlers == null) throw new Source.Error("uncaught", "Unhandled Scheme exception", span, args.get(0));
                                Handler handler = handlers; handlers = handler.parent;
                                targets.push(new HandlerReturn(handler, ((ControlProcedure) procedure).control == Control.RAISE_CONTINUABLE));
                                scheduled = handler.procedure; break;
                            }
                            case ERROR: case ASSERTION_VIOLATION: {
                                if (args.size() < 2) throw new Source.Error("arity", "Expected who, message and optional irritants", span);
                                Value who = args.get(0), message = args.get(1);
                                if (!(who == Value.FALSE || who instanceof Value.Sym || who instanceof Value.Str) || !(message instanceof Value.Str))
                                    throw new Source.Error("type", "Invalid who or message", span);
                                Value.Condition condition = Conditions.failure(((ControlProcedure) procedure).control == Control.ERROR ? "&error" : "&assertion",
                                    ((Value.Str) message).text(), args.subList(2, args.size()));
                                if (who != Value.FALSE) {
                                    List<Records.Instance> parts = new ArrayList<>(condition.components);
                                    parts.add(Conditions.simple("&who", List.of(who))); condition = new Value.Condition(parts);
                                }
                                scheduled = new ControlProcedure(Control.RAISE); args = List.of(condition); break;
                            }
                            default: throw new IllegalStateException("Unknown control procedure");
                        }
                    }
                    continue;
                }
                Compiler.Instruction instruction = current.code.instructions.get(current.pc++);
                span = instruction.span;
                switch (instruction.op) {
                    case CONST: current.push((Value) instruction.arg); break;
                    case LOAD: current.push(current.env.global(instruction.arg, span).get(span)); break;
                    case LOCAL: current.push(current.env.local((Compiler.Address) instruction.arg).get(span)); break;
                    case INIT_LOCAL: case STORE_LOCAL: {
                        Cell cell = current.env.local((Compiler.Address) instruction.arg);
                        if (instruction.op == Compiler.Op.STORE_LOCAL) cell.get(span);
                        else if (cell.initialized) throw new Source.Error("assertion", "Initializer continuation invoked more than once", span);
                        cell.set(current.single(span)); current.push(Value.UNSPECIFIED); break;
                    }
                    case DEFINE: {
                        Value value = current.single(span);
                        Cell cell = current.env.globals.define(instruction.arg);
                        if (instruction.arg instanceof Binding && cell.initialized)
                            throw new Source.Error("assertion", "Library or program initializer invoked more than once", span);
                        cell.set(value);
                        current.push(Value.UNSPECIFIED); break;
                    }
                    case SET: {
                        Cell cell = current.env.writable(instruction.arg, span);
                        cell.get(span);
                        cell.set(current.single(span));
                        current.push(Value.UNSPECIFIED); break;
                    }
                    case POP: current.pop(); break;
                    case DUP: current.stack.add(current.stack.get(current.stack.size() - 1)); break;
                    case SWAP: {
                        Bundle top = current.pop(), below = current.pop();
                        current.stack.add(top); current.stack.add(below); break;
                    }
                    case BRANCH_FALSE: if (current.single(span) == Value.FALSE) current.pc = (Integer) instruction.arg; break;
                    case JUMP: current.pc = (Integer) instruction.arg; break;
                    case CLOSURE: current.push(new Closure((Compiler.Code) instruction.arg, current.env)); break;
                    case CASE_LAMBDA: {
                        List<Closure> clauses = new ArrayList<>();
                        for (int i = 0; i < (Integer) instruction.arg; i++) clauses.add((Closure) current.single(span));
                        Collections.reverse(clauses); current.push(new CaseClosure(clauses)); break;
                    }
                    case CALL: case TAILCALL: {
                        int count = (Integer) instruction.arg;
                        args = new ArrayList<>();
                        for (int i = 0; i < count; i++) args.add(current.single(span));
                        Collections.reverse(args);
                        scheduled = Primitives.procedure(current.single(span), span);
                        if (instruction.op == Compiler.Op.CALL) targets.push(new Caller(current));
                        break;
                    }
                    case RETURN: delivered = current.pop(); break;
                    default: throw new IllegalStateException("Unknown instruction");
                }
                } catch(ExpansionEscape escape) {
                    if(escape.continuation.activation!=activation)throw escape;
                    wind=escape.wind; handlers=escape.handlers; span=escape.span;
                    transfer(escape.continuation,escape.values);
                } catch (Source.Error failure) {
                    if (handlers == null || failure.code.equals("resource") || failure.code.equals("cancelled") || failure.code.equals("uncaught")) throw failure;
                    String kind = failure.code.equals("unbound") ? "&undefined"
                        : failure.code.equals("reader") ? "&lexical"
                        : failure.code.equals("compile")||failure.code.equals("syntax") ? "&syntax"
                        : (failure.code.equals("unsupported") || failure.code.equals("restriction")) ? "&implementation-restriction" : "&assertion";
                    scheduled = new ControlProcedure(Control.RAISE);
                    Value condition=failure.raised.orElseGet(()->kind.equals("&syntax")
                        ? new Value.Condition(List.of(Conditions.simple("&syntax",List.of(Value.FALSE,Value.FALSE)),
                            Conditions.simple("&message",List.of(new Value.Str(failure.getMessage(),false)))))
                        : Conditions.failure(kind,failure.getMessage(),List.of()));
                    args = List.of(condition); delivered = null;
                }
            }
        } catch(Exit exit) { finish(new Result(List.of(Value.UNSPECIFIED),steps,maxFrames,exit.status,resources.usage()),null); }
        catch(ExpansionEscape escape) { throw escape; }
        catch(RuntimeException error) {
            try(ResourceBudget.Scope ignored=ResourceBudget.suspend()) {
                Throwable failure=error;
                if(debugger!=null)try { failureFrames=List.copyOf(debugFrames()); debugger.failed(this,error); }
                catch(RuntimeException|Error diagnostic) { failure=mergeFailure(failure,diagnostic); }
                else if(interactive && !sharedProgram)failureFrames=List.copyOf(debugFrames());
                finish(null,failure);
            }
        }
        catch(Error error) { finish(null,error); throw error; }
        finally {
            dispatching=false;
            if (previousFiber == null) ACTIVE_FIBER.remove();
            else ACTIVE_FIBER.set(previousFiber);
        }
        return state;
        }

        private void transfer(Continuation continuation,List<Value> values) {
            List<Wind> exits=new ArrayList<>(),enters=new ArrayList<>();
            java.util.Set<Wind> ancestors=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for(Wind node=wind;node!=null;node=node.parent) {
                ResourceBudget.work(1); ResourceBudget.allocate(64); ancestors.add(node);
            }
            Wind common=continuation.wind;
            while(common!=null&&!ancestors.contains(common)) { ResourceBudget.work(1); common=common.parent; }
            for(Wind node=wind;node!=common;node=node.parent) { ResourceBudget.work(1); ResourceBudget.allocate(16); exits.add(node); }
            for(Wind node=continuation.wind;node!=common;node=node.parent) { ResourceBudget.work(1); ResourceBudget.allocate(16); enters.add(node); }
            Collections.reverse(enters); targets=new Targets();
            targets.push(new Transfer(continuation,new Bundle(values),exits,enters,0,0,null));
            delivered=Bundle.one(Value.UNSPECIFIED); scheduled=null;
        }

        private void publish(PendingToken token) {
            // The token's atomic completion is the authoritative wake predicate.
            // awaitWork/awaitCompletion check it under the same wake monitor.
            signalWork();
        }
        private Throwable retire(PendingToken token,PendingToken.State reason) {
            List<Throwable> failures=token.retire(reason);
            for(Throwable error:failures)if(cleanupFailures.size()<64)cleanupFailures.add(error);
            if(failures.isEmpty())return null;
            Error fatal=null;
            for(Throwable failure:failures)if(failure instanceof Error) { fatal=(Error)failure; break; }
            if(fatal!=null) {
                for(Throwable failure:failures)if(failure!=fatal)fatal.addSuppressed(failure);
                return fatal;
            }
            Source.Error error=new Source.Error("host","Pending operation resource cleanup failed",token.source);
            for(Throwable cause:failures)error.addSuppressed(cause);
            return error;
        }
        private void finish(Result value,Throwable error) {
            try(ResourceBudget.Scope ignored=ResourceBudget.suspend()) { finishOwned(value,error); }
        }
        private void finishOwned(Result value,Throwable error) {
            if(released)return;
            released=true;
            if(pending!=null) {
                try { error=mergeFailure(error,retire(pending,PendingToken.State.CANCELLED)); }
                catch(RuntimeException|Error cleanup) { error=mergeFailure(error,cleanup); }
                finally { pending=null; }
            }
            try { if(!retainExpansionResources && !interactive)closeSession(); }
            catch(RuntimeException|Error cleanup) {
                if(cleanupFailures.size()<64)cleanupFailures.add(cleanup);
                error=mergeFailure(error,cleanup);
            }
            if(!retainExpansionResources && !interactive)try { closeExpansions(); }
            catch(RuntimeException|Error cleanup) { error=mergeFailure(error,cleanup); }
            if(error instanceof Source.Error)captureCallTrace((Source.Error)error);
            result=value; failure=error;
            state=error==null ? FiberState.SUCCEEDED
                : error instanceof Source.Error&&((Source.Error)error).code.equals("cancelled") ? FiberState.CANCELLED : FiberState.FAILED;
            targets.clear(); current=null; scheduled=null; args=List.of(); delivered=null; wind=null; handlers=null;
            if(!retainExpansionResources && !interactive) { knownUnits.clear(); invocations.clear(); }
            fibers.remove(this);
            if(error instanceof Error)throw (Error)error;
        }
        private void closeExpansions() {
            if(sharedProgram)return;
            Throwable failure=null; java.util.Set<Compiler.Code> units=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            units.add(code); units.addAll(program.resolver.initializers()); units.addAll(knownUnits);
            for(Compiler.Code unit:units)try { unit.closeExpansions(); }
            catch(RuntimeException|Error error) { failure=mergeFailure(failure,error); }
            try { if(!retainExpansionResources)program.resolver.closeExpansions(); }
            catch(RuntimeException|Error error) { failure=mergeFailure(failure,error); }
            if(failure!=null)throwFailure(failure);
        }
        private List<Compiler.Code> uninitialized(List<Compiler.Code> units) {
            List<Compiler.Code> result=new ArrayList<>();
            for(Compiler.Code unit:units) {
                Boolean state=invocations.get(unit);
                if(Boolean.FALSE.equals(state))throw new Source.Error("assertion","Library initialization did not complete",span);
                if(state==null)result.add(unit);
            }
            return result;
        }
        private boolean enterCode(StartCode start) {
            if(start.library) {
                Boolean state=invocations.get(start.code);
                if(Boolean.FALSE.equals(state))throw new Source.Error("assertion","Library initialization did not complete",span);
                if(Boolean.TRUE.equals(state)) { delivered=Bundle.one(Value.UNSPECIFIED); return false; }
                invocations.put(start.code,false); targets.push(new UnitReady(start.code));
            }
            current=new Frame(start.code,new Env(start.globals)); return true;
        }
        private void awaitCompletion() {
            checkOwner();
            synchronized(wake) {
                while(state==FiberState.WAITING&&!cancelled.get()&&pending!=null&&pending.completion()==null) {
                    long remaining=Math.min(10_000_000,pending.remainingNanos());
                    if(remaining==0)return;
                    try { java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(wake,remaining); }
                    catch(InterruptedException error) { Thread.currentThread().interrupt(); cancel(); return; }
                }
            }
        }
        @Override public void close() {
            NativeLibrary.checkEntry(); checkOwner();
            if(state==FiberState.RUNNING)throw new IllegalStateException("Cannot close a running Fiber");
            if(!isTerminal()) {
                // Expansion borrows the caller's cancellation flag; retiring it must not cancel that caller.
                if(!retainExpansionResources)cancelled.set(true);
                finish(null,new Source.Error("cancelled","Fiber closed before completion",span));
            }
        }
    }
    private static void installGlobals(List<Compiler.Code> units,Globals user,Globals bootstrap,Source.Span span) {
        for(Compiler.Code unit:units)for(Binding binding:unit.globals.values()) {
            if(binding.primitive==null&&binding.syntax==null&&binding.transformer==null&&!user.containsKey(binding))
                user.put(binding,new Cell());
        }
    }
    public static String write(Object value) { return Printer.render(Value.fromJava(value), false); }
    public static boolean isUnspecified(Object value) { return value == Value.UNSPECIFIED; }
}
