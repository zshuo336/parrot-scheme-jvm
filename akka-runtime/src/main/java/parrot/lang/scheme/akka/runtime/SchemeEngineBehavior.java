package parrot.lang.scheme.akka.runtime;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostIO;
import parrot.lang.scheme.HostCallContext;
import parrot.lang.scheme.HostOutcome;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.ActorInvocation;
import parrot.lang.scheme.akka.BehaviorDecision;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeActorSystem;
import parrot.lang.scheme.akka.SchemeBehavior;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SchemeParrotPort;
import parrot.lang.scheme.akka.RemoteActorHandle;
import parrot.lang.scheme.akka.SpawnOptions;

/** Runs Scheme source as a persistent interaction on the actor owner thread. */
public final class SchemeEngineBehavior implements SchemeBehavior, AutoCloseable {
    public static final String HANDLER_BINDING = "handle-message";
    public static final String START_BINDING = "actor-started!";
    public static final String STOP_BINDING = "actor-stopped!";

    private static final java.util.concurrent.ConcurrentHashMap<Object, Engine.CompiledProgram> COMPILED_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_COMPILED_CACHE = 256;
    private static final List<NativeLibrary> SHARED_NATIVE_LIBRARIES = List.of(SchemeHostLibrary.SHARED_ACTOR_LIBRARY);

    private final String sourceName;
    private final String source;
    private final RuntimeSettings settings;
    private final AtomicBoolean closing = new AtomicBoolean();
    private List<NativeLibrary> extraNativeLibraries = List.of();
    private Engine engine;
    private Engine.Interaction interaction;
    private Value handler;
    private List<parrot.lang.scheme.akka.ReceptionSubscription> registrations;
    private List<ActorHandle> children;
    private ActorInvocation invocation;
    private SchemeActorSystem system;
    private ActorHandle self;
    private SchemeParrotPort parrotPort;
    private String localNodeId = "";
    private CapabilityRegistry capabilities;
    private SchemeHostLibrary.InvocationScope scope;

    public SchemeEngineBehavior(String sourceName, String source, RuntimeSettings settings) {
        this.sourceName = Objects.requireNonNull(sourceName, "sourceName");
        this.source = Objects.requireNonNull(source, "source");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /** Binds the runtime system before the first start callback. */
    public SchemeEngineBehavior bind(SchemeActorSystem system, ActorHandle self) {
        this.system = Objects.requireNonNull(system, "system");
        this.self = Objects.requireNonNull(self, "self");
        return this;
    }

    /** Binds the host system; the self handle is supplied by the first start callback. */
    public SchemeEngineBehavior withSystem(SchemeActorSystem system) {
        this.system = Objects.requireNonNull(system, "system");
        return this;
    }

    /** Enables Parrot path routing and remote ASK/TELL for this behavior. */
    public SchemeEngineBehavior withParrot(SchemeParrotPort port, String localNodeId) {
        this.parrotPort = Objects.requireNonNull(port, "port");
        this.localNodeId = Objects.requireNonNull(localNodeId, "localNodeId");
        return this;
    }

    /**
     * Attaches additional Scheme {@link NativeLibrary} bindings (e.g. {@code (merak)},
     * {@code (merak fsm)}, {@code (merak json)}) alongside {@code (parrot actor)}.
     * Prefer stateless, shared {@link NativeLibrary} instances to preserve compiled program caching.
     */
    public SchemeEngineBehavior withNativeLibraries(List<NativeLibrary> libraries) {
        Objects.requireNonNull(libraries, "libraries");
        for (NativeLibrary library : libraries) {
            Objects.requireNonNull(library, "library");
        }
        this.extraNativeLibraries = List.copyOf(libraries);
        return this;
    }

    private List<NativeLibrary> effectiveNativeLibraries() {
        if (extraNativeLibraries.isEmpty()) return SHARED_NATIVE_LIBRARIES;
        java.util.ArrayList<NativeLibrary> all = new java.util.ArrayList<>(1 + extraNativeLibraries.size());
        all.add(SchemeHostLibrary.SHARED_ACTOR_LIBRARY);
        all.addAll(extraNativeLibraries);
        return List.copyOf(all);
    }

    @Override public CompletionStage<Void> onStart(ActorInvocation context) {
        SchemeHostLibrary.InvocationScope previous = null;
        boolean entered = false;
        try {
            if (system == null)
                throw new IllegalStateException("SchemeEngineBehavior must be bound to its actor system");
            self = context.self();
            capabilities = new CapabilityRegistry(self.path());
            invocation = context;
            scope = createScope();
            previous = SchemeHostLibrary.enterScope(scope);
            entered = true;
            List<NativeLibrary> libraries = effectiveNativeLibraries();
            engine = new Engine(text -> { }, java.util.Map.of(), libraries,
                    settings.resourceLimits());
            Engine.CompiledProgram cached = cachedProgram(libraries);
            if (cached != null) {
                interaction = engine.interaction(cached, settings.instructionBudget());
            } else {
                interaction = engine.interaction();
                interaction.budget(settings.instructionBudget());
                interaction.evaluate(sourceName, source);
            }
            handler = retainedBinding(HANDLER_BINDING);
            Optional<Value> started = optionalBinding(START_BINDING);
            if (started.isPresent() && started.get() instanceof Value.Procedure)
                interaction.apply(sourceName + "@start", started.get(), List.of());
            return CompletableFuture.completedFuture(null);
        } catch (Throwable error) {
            close();
            return failed(error);
        } finally {
            if (entered) SchemeHostLibrary.exitScope(previous);
        }
    }

    private Engine.CompiledProgram cachedProgram(List<NativeLibrary> libraries) {
        if (!settings.resourceLimits().equals(parrot.lang.scheme.ResourceLimits.DEFAULT)) return null;
        Object cacheKey = extraNativeLibraries.isEmpty() ? source : new CacheKey(source, extraNativeLibraries);
        Engine.CompiledProgram existing = COMPILED_CACHE.get(cacheKey);
        if (existing != null) return existing;
        try {
            Engine.CompiledProgram compiled = Engine.compile(
                    sourceName, source, java.util.Map.of(), libraries);
            if (compiled.isShareable()) {
                if (COMPILED_CACHE.size() < MAX_COMPILED_CACHE)
                    COMPILED_CACHE.putIfAbsent(cacheKey, compiled);
                return compiled;
            }
        } catch (RuntimeException ignored) {
            // Fall back to fresh per-actor compilation so errors surface through the normal path.
        }
        return null;
    }

    private static final class CacheKey {
        private final String source;
        private final List<NativeLibrary> extras;

        CacheKey(String source, List<NativeLibrary> extras) {
            this.source = source;
            this.extras = extras;
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof CacheKey)) return false;
            CacheKey that = (CacheKey) other;
            return source.equals(that.source) && extras.equals(that.extras);
        }

        @Override public int hashCode() {
            return 31 * source.hashCode() + extras.hashCode();
        }
    }

    @Override public CompletionStage<BehaviorDecision> onMessage(ActorInvocation context, SchemeMessage message) {
        SchemeHostLibrary.InvocationScope previous = SchemeHostLibrary.enterScope(scope);
        try {
            invocation = context;
            Value dispatched = interaction.apply(sourceName + "@message", handler,
                    List.of(CapabilityRegistry.MESSAGE.wrap(message))).value;
            if (dispatched == Value.FALSE) return CompletableFuture.completedFuture(BehaviorDecision.unhandled());
            if (dispatched == Value.TRUE) return CompletableFuture.completedFuture(BehaviorDecision.same());
            if (CapabilityRegistry.MESSAGE.accepts(dispatched))
                return CompletableFuture.completedFuture(BehaviorDecision.reply(
                        CapabilityRegistry.MESSAGE.unwrap(dispatched)));
            return CompletableFuture.completedFuture(BehaviorDecision.same());
        } catch (Throwable error) {
            return failed(error);
        } finally {
            SchemeHostLibrary.exitScope(previous);
        }
    }

    @Override public CompletionStage<Void> onStop(ActorInvocation context) {
        SchemeHostLibrary.InvocationScope previous = scope != null ? SchemeHostLibrary.enterScope(scope) : null;
        try {
            invocation = context;
            Optional<Value> stopped = optionalBinding(STOP_BINDING);
            if (stopped.isPresent() && stopped.get() instanceof Value.Procedure)
                interaction.apply(sourceName + "@stop", stopped.get(), List.of());
            return CompletableFuture.completedFuture(null);
        } catch (Throwable error) {
            return failed(error);
        } finally {
            if (scope != null) SchemeHostLibrary.exitScope(previous);
            close();
        }
    }

    private Value retainedBinding(String name) {
        Optional<Value> value = optionalBinding(name);
        if (value.isEmpty() || !(value.get() instanceof Value.Procedure))
            throw new IllegalArgumentException("Scheme actor requires a procedure binding: " + name);
        return value.get();
    }

    private Optional<Value> optionalBinding(String name) {
        try {
            return Optional.of(interaction.binding(name));
        } catch (RuntimeException missing) {
            return Optional.empty();
        }
    }

    private SchemeHostLibrary.InvocationScope createScope() {
        return new SchemeHostLibrary.InvocationScope() {
            @Override public CapabilityRegistry capabilities() { return capabilities; }
            @Override public SchemeActorSystem system() { return system; }
            @Override public ActorHandle handle(Value value) {
                try { return capabilities.actor(value); }
                catch (SchemeActorError error) {
                    throw new IllegalArgumentException(error.code().wireName() + ": " + error.detail(), error);
                }
            }
            @Override public SchemeMessage message(Value value) {
                if (!CapabilityRegistry.MESSAGE.accepts(value))
                    throw new IllegalArgumentException("expected scheme message");
                return CapabilityRegistry.MESSAGE.unwrap(value);
            }
            @Override public SchemeMessage currentMessage() {
                if (invocation == null || invocation.message().isEmpty())
                    throw new IllegalStateException("no message is being processed");
                return invocation.message().get();
            }
            @Override public ActorHandle self() { return self; }
            @Override public ActorHandle spawn(String name, String source) {
                try {
                    SchemeEngineBehavior childBehavior = new SchemeEngineBehavior(sourceName + "/" + name, source, settings)
                            .withSystem(system);
                    if (!extraNativeLibraries.isEmpty()) {
                        childBehavior.withNativeLibraries(extraNativeLibraries);
                    }
                    ActorHandle child = system.spawn(name, childBehavior, new SpawnOptions());
                    if (children == null) children = new java.util.ArrayList<>(2);
                    children.add(child);
                    return child;
                } catch (SchemeActorError error) {
                    throw new IllegalStateException(error.getMessage(), error);
                }
            }
            @Override public void stop(ActorHandle target) {
                try {
                    system.stop(target);
                    capabilities.retire(target);
                }
                catch (SchemeActorError error) { throw new IllegalStateException(error.getMessage(), error); }
            }
            @Override public Optional<ActorHandle> lookup(String path) {
                return system.lookup(path);
            }
            @Override public void register(String key, ActorHandle target) {
                try {
                    if (registrations == null) registrations = new java.util.ArrayList<>(2);
                    registrations.add(system.register(key, target));
                }
                catch (SchemeActorError error) { throw new IllegalStateException(error.getMessage(), error); }
            }
            @Override public HostOutcome find(HostCallContext context, String key, java.time.Duration timeout) {
                CompletableFuture<List<ActorHandle>> result = system.find(key, timeout).toCompletableFuture();
                parrot.lang.scheme.PendingToken token = context.pending(timeout,
                        () -> result.cancel(true), () -> { });
                result.whenComplete((handles, error) -> {
                    if (error == null) {
                        List<Value> values = new java.util.ArrayList<>(handles.size());
                        for (ActorHandle handle : handles) values.add(capabilities.wrapActor(handle));
                        token.succeed(List.of(Value.list(values, false)));
                    } else token.fail(hostFailure(error, context.source));
                });
                return HostOutcome.pending(token);
            }
            @Override public HostOutcome ask(HostCallContext context, ActorHandle target,
                                             SchemeMessage message, java.time.Duration timeout) {
                CompletionStage<SchemeMessage> operation = target instanceof RemoteActorHandle && parrotPort != null
                        ? parrotPort.ask(target.path(), message, timeout, message.traceParent())
                        : system.ask(target, message, timeout);
                CompletableFuture<SchemeMessage> result = operation.toCompletableFuture();
                parrot.lang.scheme.PendingToken token = context.pending(timeout,
                        () -> result.cancel(true), () -> { });
                result.whenComplete((reply, error) -> {
                    if (error == null) token.succeed(List.of(CapabilityRegistry.MESSAGE.wrap(reply)));
                    else token.fail(hostFailure(error, context.source));
                });
                return HostOutcome.pending(token);
            }
            @Override public boolean reply(SchemeMessage message) {
                if (invocation == null || invocation.replyTarget().isEmpty()) return false;
                try { invocation.replyTarget().get().reply(message); }
                catch (SchemeActorError error) { throw new IllegalStateException(error.getMessage(), error); }
                return true;
            }
            @Override public Optional<SchemeParrotPort> parrotPort() { return Optional.ofNullable(parrotPort); }
            @Override public void parrotTell(String path, SchemeMessage message) {
                if (parrotPort == null) throw new IllegalStateException("Parrot bridge is not configured");
                try { parrotPort.tell(path, message, message.traceParent()).toCompletableFuture().join(); }
                catch (RuntimeException error) { throw new IllegalStateException("Parrot tell failed", error); }
            }
            @Override public HostOutcome parrotAsk(HostCallContext context, String path,
                                                    SchemeMessage message, java.time.Duration timeout) {
                if (parrotPort == null) throw new IllegalStateException("Parrot bridge is not configured");
                return pending(context, parrotPort.ask(path, message, timeout, message.traceParent()), timeout);
            }
            @Override public HostOutcome parrotDeliver(HostCallContext context, String path,
                                                       SchemeMessage message, java.time.Duration timeout) {
                if (parrotPort == null) throw new IllegalStateException("Parrot bridge is not configured");
                CompletionStage<Void> operation = parrotPort.deliver(path, message, timeout, message.traceParent());
                CompletableFuture<Void> result = operation.toCompletableFuture();
                parrot.lang.scheme.PendingToken token = context.pending(timeout,
                        () -> result.cancel(true), () -> { });
                result.whenComplete((ignored, error) -> {
                    if (error == null) token.succeed(List.of(Value.UNSPECIFIED));
                    else token.fail(hostFailure(error, context.source));
                });
                return HostOutcome.pending(token);
            }
            @Override public Optional<ActorHandle> parrotLookup(String path) {
                Optional<ActorHandle> local = system.lookup(path);
                if (local.isPresent() || parrotPort == null || !path.startsWith("parrot://"))
                    return local;
                return Optional.of(new RemoteActorHandle(path, localNodeId));
            }
        };
    }

    private static HostOutcome pending(HostCallContext context, CompletionStage<SchemeMessage> operation,
                                       java.time.Duration timeout) {
        CompletableFuture<SchemeMessage> result = operation.toCompletableFuture();
        parrot.lang.scheme.PendingToken token = context.pending(timeout,
                () -> result.cancel(true), () -> { });
        result.whenComplete((reply, error) -> {
            if (error == null) token.succeed(List.of(CapabilityRegistry.MESSAGE.wrap(reply)));
            else token.fail(hostFailure(error, context.source));
        });
        return HostOutcome.pending(token);
    }

    private String actorLibrarySource() {
        return "(library (parrot actor (1))\n"
                + "  (export actor-path actor-local? message message-type-key message-payload\n"
                + "          message-trace-id message-trace-span-id\n"
                + "          current-message actor-tell actor-ask actor-reply actor-schedule\n"
                + "          actor-cancel actor-self actor-spawn actor-stop actor-lookup\n"
                + "          actor-register actor-find\n"
                + "          parrot-tell parrot-ask parrot-deliver parrot-lookup)\n"
                + "  (import (parrot akka (1))))\n";
    }

    private static Source.Error hostFailure(Throwable error, Source.Span span) {
        Throwable current = error;
        while (current.getCause() != null && (current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException)) current = current.getCause();
        return new Source.Error("host", current.getMessage() == null ? current.getClass().getSimpleName()
                : current.getMessage(), span);
    }

    private static <T> CompletionStage<T> failed(Throwable error) {
        CompletableFuture<T> result = new CompletableFuture<>();
        result.completeExceptionally(error);
        return result;
    }

    @Override public void close() {
        if (!closing.compareAndSet(false, true)) return;
        if (capabilities != null) capabilities.close();
        if (children != null) {
            for (ActorHandle child : children)
                try { system.stop(child); } catch (RuntimeException | SchemeActorError ignored) { }
            children.clear();
        }
        if (registrations != null) {
            for (parrot.lang.scheme.akka.ReceptionSubscription registration : registrations)
                try { registration.close(); } catch (RuntimeException ignored) { }
            registrations.clear();
        }
        try { if (interaction != null) interaction.close(); } catch (RuntimeException ignored) { }
        try { if (engine != null) engine.close(); } catch (RuntimeException ignored) { }
        interaction = null;
        engine = null;
        handler = null;
    }

    /** Releases VM state without raising out of an Akka stop callback. */
    public void closeQuietly() {
        try { close(); } catch (RuntimeException ignored) { }
    }
}
