package parrot.lang.scheme.akka.runtime;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import parrot.lang.scheme.HostOutcome;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.CancellableHandle;
import parrot.lang.scheme.akka.SchemeActorSystem;
import parrot.lang.scheme.akka.SchemeParrotPort;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SchemeActorError;

/** Explicit native bindings exposed to Scheme code as {@code (akka actor)}. */
public final class SchemeHostLibrary {
    public static final String NAME = "parrot akka";
    public static final String ACTOR_LIBRARY_NAME = "parrot actor";

    private static final ThreadLocal<InvocationScope> CURRENT_SCOPE = new ThreadLocal<>();

    /** Shared NativeLibrary for SchemeEngineBehavior actors, dispatched via the active owner thread's scope. */
    static final NativeLibrary SHARED_ACTOR_LIBRARY = createDynamic(ACTOR_LIBRARY_NAME);

    static InvocationScope enterScope(InvocationScope scope) {
        InvocationScope previous = CURRENT_SCOPE.get();
        CURRENT_SCOPE.set(scope);
        return previous;
    }

    static void exitScope(InvocationScope previous) {
        if (previous == null) CURRENT_SCOPE.remove();
        else CURRENT_SCOPE.set(previous);
    }

    private static InvocationScope currentScope() {
        InvocationScope scope = CURRENT_SCOPE.get();
        if (scope == null) throw new IllegalStateException("No active Scheme actor invocation scope");
        return scope;
    }

    private SchemeHostLibrary() {}

    public static NativeLibrary create(InvocationScope scope) {
        return create(NAME, scope);
    }

    public static NativeLibrary create(String libraryName, InvocationScope scope) {
        Objects.requireNonNull(libraryName, "libraryName");
        Objects.requireNonNull(scope, "scope");
        return createFromSupplier(libraryName, () -> scope);
    }

    private static NativeLibrary createDynamic(String libraryName) {
        return createFromSupplier(libraryName, SchemeHostLibrary::currentScope);
    }

    private static NativeLibrary createFromSupplier(
            String libraryName, java.util.function.Supplier<InvocationScope> scopeSupplier) {
        Map<String, NativeLibrary.Function> functions = new LinkedHashMap<>();
        functions.put("actor-path", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(new Value.Str(scopeSupplier.get().handle(arguments.get(0)).path(), false))));
        functions.put("actor-local?", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(Value.bool(scopeSupplier.get().handle(arguments.get(0)) instanceof parrot.lang.scheme.akka.LocalActorHandle))));
        functions.put("message", new NativeLibrary.Function(2, 2, (arguments, source) -> {
            if (!(arguments.get(0) instanceof Value.Str)) throw new IllegalArgumentException("type key must be a string");
            if (!(arguments.get(1) instanceof Value.Bytes)) throw new IllegalArgumentException("payload must be a bytevector");
            return List.of(CapabilityRegistry.MESSAGE.wrap(
                    SchemeValueBridge.messageFrom(Value.list(arguments, false))));
        }));
        functions.put("message-type-key", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(new Value.Str(scopeSupplier.get().message(arguments.get(0)).typeKey(), false))));
        functions.put("message-payload", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(new Value.Bytes(scopeSupplier.get().message(arguments.get(0)).payload(), false))));
        functions.put("message-trace-id", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(scopeSupplier.get().message(arguments.get(0)).traceParent()
                        .<Value>map(trace -> new Value.Str(trace.traceId(), false)).orElse(Value.FALSE))));
        functions.put("message-trace-span-id", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(scopeSupplier.get().message(arguments.get(0)).traceParent()
                        .<Value>map(trace -> new Value.Str(trace.spanId(), false)).orElse(Value.FALSE))));
        functions.put("current-message", new NativeLibrary.Function(0, 0, (arguments, source) ->
                List.of(CapabilityRegistry.MESSAGE.wrap(scopeSupplier.get().currentMessage()))));
        functions.put("actor-tell", new NativeLibrary.Function(2, 2, (arguments, source) -> {
            InvocationScope scope = scopeSupplier.get();
            scope.system().tell(scope.handle(arguments.get(0)), scope.message(arguments.get(1)));
            return List.of(Value.UNSPECIFIED);
        }));
        functions.put("actor-self", new NativeLibrary.Function(0, 0, (arguments, source) -> {
            InvocationScope scope = scopeSupplier.get();
            return List.of(scope.capabilities().wrapActor(scope.self()));
        }));
        functions.put("actor-spawn", new NativeLibrary.Function(2, 2, (arguments, source) -> {
            if (!(arguments.get(0) instanceof Value.Str) || !(arguments.get(1) instanceof Value.Str))
                throw new IllegalArgumentException("actor-spawn requires a name and Scheme source string");
            InvocationScope scope = scopeSupplier.get();
            return List.of(scope.capabilities().wrapActor(scope.spawn(
                    ((Value.Str) arguments.get(0)).text(), ((Value.Str) arguments.get(1)).text())));
        }));
        functions.put("actor-stop", new NativeLibrary.Function(1, 1, (arguments, source) -> {
            InvocationScope scope = scopeSupplier.get();
            scope.stop(scope.handle(arguments.get(0)));
            return List.of(Value.UNSPECIFIED);
        }));
        functions.put("actor-lookup", new NativeLibrary.Function(1, 1, (arguments, source) -> {
            if (!(arguments.get(0) instanceof Value.Str)) throw new IllegalArgumentException("path must be a string");
            InvocationScope scope = scopeSupplier.get();
            Optional<ActorHandle> found = scope.lookup(((Value.Str) arguments.get(0)).text());
            return List.of(found.<Value>map(handle -> scope.capabilities().wrapActor(handle))
                    .orElse(Value.FALSE));
        }));
        functions.put("actor-register", new NativeLibrary.Function(2, 2, (arguments, source) -> {
            InvocationScope scope = scopeSupplier.get();
            scope.register(path(arguments.get(0)), scope.handle(arguments.get(1)));
            return List.of(Value.UNSPECIFIED);
        }));
        functions.put("actor-find", NativeLibrary.Function.asynchronous(2, 2, (context, arguments) ->
                scopeSupplier.get().find(context, path(arguments.get(0)),
                        SchemeValueBridge.timeout(arguments.get(1), context.source))));
        functions.put("actor-ask", NativeLibrary.Function.asynchronous(3, 3, (context, arguments) -> {
            InvocationScope scope = scopeSupplier.get();
            return scope.ask(context, scope.handle(arguments.get(0)), scope.message(arguments.get(1)),
                    SchemeValueBridge.timeout(arguments.get(2), context.source));
        }));
        functions.put("parrot-tell", new NativeLibrary.Function(2, 2, (arguments, source) -> {
            InvocationScope scope = scopeSupplier.get();
            scope.parrotTell(path(arguments.get(0)), scope.message(arguments.get(1)));
            return List.of(Value.UNSPECIFIED);
        }));
        functions.put("parrot-ask", NativeLibrary.Function.asynchronous(3, 3, (context, arguments) -> {
            InvocationScope scope = scopeSupplier.get();
            return scope.parrotAsk(context, path(arguments.get(0)), scope.message(arguments.get(1)),
                    SchemeValueBridge.timeout(arguments.get(2), context.source));
        }));
        functions.put("parrot-deliver", NativeLibrary.Function.asynchronous(3, 3, (context, arguments) -> {
            InvocationScope scope = scopeSupplier.get();
            return scope.parrotDeliver(context, path(arguments.get(0)), scope.message(arguments.get(1)),
                    SchemeValueBridge.timeout(arguments.get(2), context.source));
        }));
        functions.put("parrot-lookup", new NativeLibrary.Function(1, 1, (arguments, source) -> {
            InvocationScope scope = scopeSupplier.get();
            return List.of(scope.parrotLookup(path(arguments.get(0)))
                    .<Value>map(handle -> scope.capabilities().wrapActor(handle))
                    .orElse(Value.FALSE));
        }));
        functions.put("actor-reply", new NativeLibrary.Function(1, 1, (arguments, source) -> {
            InvocationScope scope = scopeSupplier.get();
            return List.of(Value.bool(scope.reply(scope.message(arguments.get(0)))));
        }));
        functions.put("actor-schedule", new NativeLibrary.Function(3, 3, (arguments, source) -> {
            InvocationScope scope = scopeSupplier.get();
            CancellableHandle cancellable = scope.system().scheduleOnce(
                    SchemeValueBridge.timeout(arguments.get(0), source), scope.handle(arguments.get(1)),
                    scope.message(arguments.get(2)));
            return List.of(CapabilityRegistry.CANCELLABLE.wrap(cancellable));
        }));
        functions.put("actor-cancel", new NativeLibrary.Function(1, 1, (arguments, source) -> {
            Value value = arguments.get(0);
            if (!CapabilityRegistry.CANCELLABLE.accepts(value))
                throw new IllegalArgumentException("expected scheduler handle");
            return List.of(Value.bool(CapabilityRegistry.CANCELLABLE.unwrap(value).cancel()));
        }));
        return new NativeLibrary(libraryName, List.of(BigInteger.valueOf(1)), functions);
    }

    public interface InvocationScope {
        CapabilityRegistry capabilities();
        SchemeActorSystem system();
        ActorHandle handle(Value value);
        SchemeMessage message(Value value);
        SchemeMessage currentMessage();
        ActorHandle self();
        ActorHandle spawn(String name, String source);
        void stop(ActorHandle target);
        Optional<ActorHandle> lookup(String path);
        void register(String key, ActorHandle target);
        HostOutcome find(parrot.lang.scheme.HostCallContext context, String key, java.time.Duration timeout);
        HostOutcome ask(parrot.lang.scheme.HostCallContext context, ActorHandle target,
                        SchemeMessage message, java.time.Duration timeout);
        /** Returns false when the inbound message carried no reply address. */
        boolean reply(SchemeMessage message);
        Optional<SchemeParrotPort> parrotPort();
        void parrotTell(String path, SchemeMessage message);
        HostOutcome parrotAsk(parrot.lang.scheme.HostCallContext context, String path,
                              SchemeMessage message, java.time.Duration timeout);
        HostOutcome parrotDeliver(parrot.lang.scheme.HostCallContext context, String path,
                                  SchemeMessage message, java.time.Duration timeout);
        Optional<ActorHandle> parrotLookup(String path);
    }

    private static String path(Value value) {
        if (!(value instanceof Value.Str)) throw new IllegalArgumentException("path must be a string");
        return ((Value.Str) value).text();
    }
}
