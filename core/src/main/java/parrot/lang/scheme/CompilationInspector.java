package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit compilation inspection; program bodies are not run, but transformers may have effects. */
public final class CompilationInspector {
    private static final ThreadLocal<Collector> ACTIVE = new ThreadLocal<>();
    private static final int TEXT_LIMIT = 1_048_576;
    private CompilationInspector() {}

    public static final class Identifier {
        public final String name;
        public final int referenceIdentity, bindingIdentity;
        private Identifier(Datum.Symbol symbol, Collector owner) {
            name = symbol.name;
            referenceIdentity = owner.identity(symbol.key);
            bindingIdentity = owner.identity(symbol.boundKey);
        }
    }
    public static final class Step {
        public final String keyword, input, output;
        public final Source.Span invocation, definition;
        public final List<Identifier> identifiers;
        private Step(Source.Expansion event, String input, String output, List<Identifier> identifiers) {
            keyword = event.keyword; invocation = event.invocation; definition = event.definition;
            this.input = input; this.output = output; this.identifiers = List.copyOf(identifiers);
        }
    }
    public static final class Result {
        public final String sourceSha256, transformerOutput;
        public final List<Step> steps;
        public final List<String> bytecode;
        public final boolean truncated;
        private Result(String hash, Collector collector) {
            sourceSha256 = hash; steps = List.copyOf(collector.steps);
            transformerOutput = collector.printed.toString(); truncated = collector.truncated;
            bytecode = List.copyOf(collector.bytecode);
        }
    }

    public static Result inspect(String name, String source, Map<String,String> libraries,
                                 ResourceLimits limits, long instructions, AtomicBoolean cancelled) {
        return inspect(name, source, libraries, limits, instructions, cancelled, false);
    }

    /** Compiles and verifies without running program/library bodies; transformers may execute. */
    public static Result disassemble(String name, String source, Map<String,String> libraries,
                                    ResourceLimits limits, long instructions, AtomicBoolean cancelled) {
        return inspect(name, source, libraries, limits, instructions, cancelled, true);
    }

    private static Result inspect(String name, String source, Map<String,String> libraries,
                                  ResourceLimits limits, long instructions, AtomicBoolean cancelled, boolean bytecode) {
        Objects.requireNonNull(name); Objects.requireNonNull(source); Objects.requireNonNull(libraries);
        Objects.requireNonNull(limits); Objects.requireNonNull(cancelled);
        if (ACTIVE.get() != null) throw new IllegalStateException("Compilation inspection cannot be nested");
        Collector collector = new Collector();
        collector.includeBytecode = bytecode;
        ACTIVE.set(collector);
        try (Engine engine = new Engine(collector::printed, libraries, List.of(), limits);
             Engine.Fiber compiled = engine.start(name, source, instructions, cancelled, List.of(name))) {
            return collector.result;
        } finally { ACTIVE.remove(); }
    }

    static void finished(String name, String source, Compiler.Code code, List<Compiler.Code> initializers) {
        Collector collector = ACTIVE.get();
        if (collector != null) {
            if (collector.includeBytecode) {
                java.util.Deque<Compiler.Code> pending = new java.util.ArrayDeque<>();
                pending.add(code); pending.addAll(initializers);
                IdentityHashMap<Compiler.Code,Boolean> seen = new IdentityHashMap<>();
                IdentityHashMap<Compiler.Code,Integer> identities = new IdentityHashMap<>();
                while (!pending.isEmpty() && !collector.truncated) {
                    RuntimeChecks.check();
                    Compiler.Code current = pending.removeFirst();
                    if (seen.containsKey(current)) continue;
                    ResourceBudget.allocate(64); seen.put(current, Boolean.TRUE);
                    collector.line("code #" + collector.codeIdentity(current, identities) + " " + current.debugName + " arity=" + current.parameters.size()
                        + (current.rest == null ? "" : "+") + " locals=" + current.locals.size());
                    for (int pc = 0; pc < current.instructions.size() && !collector.truncated; pc++) {
                        RuntimeChecks.check();
                        Compiler.Instruction instruction = current.instructions.get(pc); Object arg = instruction.arg;
                        String operand;
                        if (arg instanceof Compiler.Code) {
                            ResourceBudget.allocate(24); pending.addLast((Compiler.Code)arg);
                            operand = "code #" + collector.codeIdentity((Compiler.Code)arg, identities) + " " + ((Compiler.Code)arg).debugName;
                        } else if (arg instanceof Compiler.Address) {
                            Compiler.Address address = (Compiler.Address)arg;
                            operand = "depth=" + address.depth + " slot=" + address.slot;
                        } else if (arg instanceof Value) operand = Debugger.render((Value)arg);
                        else if (arg instanceof Binding) operand = ((Binding)arg).name;
                        else operand = String.valueOf(arg);
                        collector.line(pc + " " + instruction.op + " " + operand + " @ " + instruction.span
                            + instruction.span.source.map(id -> "@sha256:" + id.sha256).orElse(""));
                    }
                }
            }
            ResourceBudget.allocate(64L + 8L * collector.steps.size() + 2L * collector.printed.length());
            collector.result = new Result(Source.Identity.text(name, source).sha256, collector);
        }
    }

    static void expanded(Source.Expansion event, Datum input, Datum output) {
        Collector collector = ACTIVE.get();
        if (collector == null || collector.truncated) return;
        try {
            List<Identifier> identifiers = new ArrayList<>();
            String before = collector.render(input, new ArrayList<>());
            String after = collector.render(output, identifiers);
            if ((long)collector.text + before.length() + after.length() > TEXT_LIMIT) throw new Full();
            ResourceBudget.allocate(96);
            collector.text += before.length() + after.length();
            collector.steps.add(new Step(event, before, after, identifiers));
        } catch (Full bounded) { collector.truncated = true; }
    }

    private static final class Full extends RuntimeException { private static final long serialVersionUID = 1L; }
    private static final class Collector {
        final List<Step> steps = new ArrayList<>();
        final Map<Object,Integer> identities = new HashMap<>();
        final StringBuilder printed = new StringBuilder();
        final List<String> bytecode = new ArrayList<>();
        boolean includeBytecode;
        Result result;
        int text;
        boolean truncated;
        int codeIdentity(Compiler.Code code, IdentityHashMap<Compiler.Code,Integer> identities) {
            Integer id = identities.get(code);
            if (id != null) return id;
            ResourceBudget.allocate(64); int assigned = identities.size() + 1;
            identities.put(code, assigned); return assigned;
        }
        void line(String line) {
            if ((long)text + line.length() > TEXT_LIMIT) { truncated = true; return; }
            ResourceBudget.allocate(32L + 2L * line.length()); text += line.length(); bytecode.add(line);
        }
        int identity(Object key) {
            Integer found = identities.get(key);
            if (found != null) return found;
            ResourceBudget.allocate(64); int id = identities.size() + 1;
            identities.put(key, id); return id;
        }
        void printed(String value) {
            int room = TEXT_LIMIT - printed.length();
            ResourceBudget.allocate(4L * Math.min(room, value.length()));
            if (value.length() > room) { printed.append(value, 0, room); truncated = true; }
            else printed.append(value);
        }
        String render(Datum datum, List<Identifier> identifiers) {
            StringBuilder result = new StringBuilder();
            render(datum, identifiers, result, new IdentityHashMap<>(), 0);
            ResourceBudget.array(result.length(),2);
            return result.toString();
        }
        void append(StringBuilder out, String value) {
            if ((long)out.length() + value.length() > TEXT_LIMIT) throw new Full();
            ResourceBudget.allocate(4L * value.length());
            out.append(value);
        }
        void render(Datum datum, List<Identifier> identifiers, StringBuilder out,
                    IdentityHashMap<Datum,Boolean> path, int depth) {
            RuntimeChecks.check();
            if (depth > 256 || path.put(datum, Boolean.TRUE) != null) throw new Full();
            ResourceBudget.allocate(48);
            Object value = datum.value;
            if (value instanceof Datum.Symbol) {
                ResourceBudget.allocate(48);
                identifiers.add(new Identifier((Datum.Symbol)value, this));
                append(out, Engine.write(new Value.Sym(((Datum.Symbol)value).name)));
            } else if (value instanceof Datum.Form) {
                Datum.Form form = (Datum.Form)value; append(out, "(");
                for (int i = 0; i < form.elements.size(); i++) {
                    if (i > 0) append(out, " ");
                    render(form.elements.get(i), identifiers, out, path, depth + 1);
                }
                if (form.tail != null) { append(out, " . "); render(form.tail, identifiers, out, path, depth + 1); }
                append(out, ")");
            } else if (value instanceof Datum.Vector) {
                append(out, "#("); List<Datum> elements = ((Datum.Vector)value).elements;
                for (int i = 0; i < elements.size(); i++) {
                    if (i > 0) append(out, " "); render(elements.get(i), identifiers, out, path, depth + 1);
                }
                append(out, ")");
            } else if (value instanceof Datum.Core) append(out, ((Datum.Core)value).name);
            else if (value instanceof Datum.Builtin) append(out, ((Datum.Builtin)value).binding.name);
            else if (value instanceof Value || value instanceof String || value instanceof Boolean || value instanceof java.math.BigInteger)
                append(out, Engine.write(value));
            else append(out, "#<compiler:" + value.getClass().getSimpleName() + ">");
            path.remove(datum);
        }
    }
}
