package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Trusted embedding API. Invocation bodies must be bounded and must not reenter Scheme. */
public final class NativeLibrary {
    private static final ThreadLocal<Boolean> IN_CALL = ThreadLocal.withInitial(() -> false);
    private static final java.util.Set<String> VALID_EXPORTS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    public final String name;
    public final List<BigInteger> version;
    private final Map<String, Function> functions;
    private volatile Map<String, Binding> cachedBindings;
    private volatile Map<Object, Engine.Cell> cachedCells;

    @FunctionalInterface
    public interface Body {
        List<Value> apply(List<Value> arguments, Source.Span source) throws Exception;
    }
    @FunctionalInterface
    public interface AsyncBody {
        HostOutcome apply(HostCallContext context,List<Value> arguments) throws Exception;
    }

    public static final class Function {
        public final int minimumArguments, maximumArguments;
        private final Body body;
        private final AsyncBody async;
        public Function(int minimumArguments, int maximumArguments, Body body) {
            this(minimumArguments,maximumArguments,Objects.requireNonNull(body),null);
        }
        private Function(int minimumArguments,int maximumArguments,Body body,AsyncBody async) {
            if (minimumArguments < 0 || maximumArguments < minimumArguments || maximumArguments > 4096)
                throw new IllegalArgumentException("Native arity must be between 0 and 4096");
            this.minimumArguments = minimumArguments; this.maximumArguments = maximumArguments;
            this.body = body; this.async=async;
        }
        public static Function asynchronous(int minimumArguments,int maximumArguments,AsyncBody body) {
            return new Function(minimumArguments,maximumArguments,null,Objects.requireNonNull(body));
        }
    }
    static final class SyncProcedure extends Value.Procedure {
        final String name;
        final Function function;
        SyncProcedure(String name, Function function) { this.name = name; this.function = function; }
        List<Value> call(List<Value> arguments, Source.Span source, AtomicBoolean cancelled) {
            if (arguments.size() < function.minimumArguments || arguments.size() > function.maximumArguments)
                throw new Source.Error("arity", "Primitive argument count mismatch", source);
            checkCancelled(cancelled, source);
            checkEntry();
            IN_CALL.set(true);
            try {
                List<Value> values = function.body.apply(List.copyOf(arguments), source);
                checkCancelled(cancelled, source);
                if (values == null || values.size() > 4096)
                    throw new Source.Error("host", "Invalid native result count: " + name, source);
                return List.copyOf(values);
            } catch (Source.Error error) {
                throw error;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                cancelled.set(true);
                throw new Source.Error("cancelled", "Native operation interrupted", source);
            } catch (Exception error) {
                Source.Error failure = new Source.Error("host", "Native operation failed: " + name, source);
                failure.initCause(error);
                throw failure;
            } finally {
                IN_CALL.remove();
            }
        }
    }
    static final class AsyncProcedure extends Value.Procedure {
        final String name;
        final Function function;
        AsyncProcedure(String name,Function function) { this.name=name; this.function=function; }
        HostOutcome call(HostCallContext context,List<Value> arguments,AtomicBoolean cancelled) {
            if(arguments.size()<function.minimumArguments||arguments.size()>function.maximumArguments)
                throw new Source.Error("arity","Host argument count mismatch",context.source);
            checkCancelled(cancelled,context.source); enterBoundary();
            try {
                HostOutcome result=Objects.requireNonNull(function.async.apply(context,List.copyOf(arguments)));
                checkCancelled(cancelled,context.source); return result;
            } catch(Source.Error error) { throw error; }
            catch(InterruptedException error) {
                Thread.currentThread().interrupt(); cancelled.set(true);
                throw new Source.Error("cancelled","Native operation interrupted",context.source);
            } catch(Exception error) {
                Source.Error failure=new Source.Error("host","Native operation failed: "+name,context.source);
                failure.initCause(error); throw failure;
            } finally { leaveBoundary(); }
        }
    }

    public NativeLibrary(String name, List<BigInteger> version, Map<String, Function> functions) {
        if (name == null || name.length() > 256 || !name.matches("[a-zA-Z][a-zA-Z0-9-]*( [a-zA-Z][a-zA-Z0-9-]*)*"))
            throw new IllegalArgumentException("Native library name requires space-separated ASCII identifiers");
        if (name.equals("rnrs") || name.startsWith("rnrs "))
            throw new IllegalArgumentException("Standard library namespace is reserved");
        this.name = name; this.version = List.copyOf(version);
        if (version.isEmpty() || version.size() > 16 || version.stream().anyMatch(n -> n.signum() < 0 || n.bitLength() > 63))
            throw new IllegalArgumentException("Native version requires 1 to 16 nonnegative 63-bit components");
        if (functions.isEmpty() || functions.size() > 256)
            throw new IllegalArgumentException("Native library requires 1 to 256 functions");
        Map<String, Function> checked = new LinkedHashMap<>();
        functions.forEach((identifier, function) -> {
            if (identifier == null || identifier.length() > 256 || identifier.startsWith("%"))
                throw new IllegalArgumentException("Invalid native export identifier");
            if (!VALID_EXPORTS.contains(identifier)) {
                List<Datum> parsed;
                try { parsed = new Reader("<native-export>", identifier).readAll(); }
                catch(Source.Error error) { throw new IllegalArgumentException("Native export must be a literal Scheme identifier",error); }
                if (parsed.size() != 1 || !(parsed.get(0).value instanceof Datum.Symbol)
                        || !((Datum.Symbol) parsed.get(0).value).name.equals(identifier))
                    throw new IllegalArgumentException("Native export must be a literal Scheme identifier");
                if (VALID_EXPORTS.size() < 4096) VALID_EXPORTS.add(identifier);
            }
            checked.put(identifier, Objects.requireNonNull(function));
        });
        this.functions = Map.copyOf(checked);
    }

    static void checkEntry() {
        if (IN_CALL.get()) throw new IllegalStateException("Native callbacks cannot recursively evaluate Scheme");
    }
    static void enterBoundary() { checkEntry(); IN_CALL.set(true); }
    static void leaveBoundary() { IN_CALL.remove(); }

    static List<NativeLibrary> checked(List<NativeLibrary> libraries) {
        List<NativeLibrary> copy = List.copyOf(libraries);
        if (copy.size() > 256) throw new IllegalArgumentException("Native library count limit exceeded");
        java.util.Set<String> names = new java.util.HashSet<>();
        int exports = 0;
        for (NativeLibrary library : copy) {
            if (!names.add(library.name)) throw new IllegalArgumentException("Duplicate native library: " + library.name);
            exports += library.functions.size();
        }
        if (exports > 4096) throw new IllegalArgumentException("Native export count limit exceeded");
        return copy;
    }

    private String key(String identifier) { return "%native:" + name + ":" + identifier; }

    Map<String, Binding> bindings() {
        Map<String, Binding> existing = cachedBindings;
        if (existing != null) return existing;
        Map<String, Binding> result = new LinkedHashMap<>();
        functions.forEach((identifier, function) -> result.put(identifier, new Binding(identifier, key(identifier), null, null)));
        Map<String, Binding> frozen = Map.copyOf(result);
        cachedBindings = frozen;
        return frozen;
    }

    Map<Object, Engine.Cell> cells() {
        Map<Object, Engine.Cell> existing = cachedCells;
        if (existing != null) return existing;
        Map<Object, Engine.Cell> result = new LinkedHashMap<>();
        functions.forEach((identifier, function) -> {
            Value.Procedure proc = function.async != null
                    ? new AsyncProcedure(name + "/" + identifier, function)
                    : new SyncProcedure(name + "/" + identifier, function);
            result.put(key(identifier), Engine.Cell.readOnly(proc));
        });
        Map<Object, Engine.Cell> frozen = Map.copyOf(result);
        cachedCells = frozen;
        return frozen;
    }

    private static void checkCancelled(AtomicBoolean cancelled, Source.Span source) {
        if (cancelled.get()) throw new Source.Error("cancelled", "Evaluation cancelled at native boundary", source);
    }
}
