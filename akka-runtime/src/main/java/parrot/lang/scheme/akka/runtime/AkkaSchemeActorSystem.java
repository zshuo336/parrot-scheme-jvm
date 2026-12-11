package parrot.lang.scheme.akka.runtime;

import akka.actor.Cancellable;
import akka.actor.typed.ActorRef;
import akka.actor.typed.ActorSystem;
import akka.actor.typed.Behavior;
import akka.actor.typed.PostStop;
import akka.actor.typed.javadsl.AskPattern;
import akka.actor.typed.javadsl.Behaviors;
import akka.actor.typed.receptionist.Receptionist;
import akka.actor.typed.receptionist.ServiceKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.CancellableHandle;
import parrot.lang.scheme.akka.LocalActorHandle;
import parrot.lang.scheme.akka.ReceptionSubscription;
import parrot.lang.scheme.akka.ReplyTarget;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeActorSystem;
import parrot.lang.scheme.akka.SchemeBehavior;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;

/** Akka Typed host for Scheme behaviors with one owner executor per actor. */
public final class AkkaSchemeActorSystem implements SchemeActorSystem {
    private static final String ERROR_TYPE_KEY = "err:scheme.actor#v1";

    private final ActorSystem<?> system;
    private final boolean ownsSystem;
    private final ActorRef<Control> guardian;
    private final GuardianHolder holder;
    private final RuntimeSettings settings;
    private final Map<String, LocalActorHandle> handles = new ConcurrentHashMap<>();
    private final Map<String, SchemeActorRuntime> runtimes = new ConcurrentHashMap<>();
    private final Map<String, ActorRef<AkkaInbound>> refs = new ConcurrentHashMap<>();
    private final Map<String, LocalActorHandle> handlesByRef = new ConcurrentHashMap<>();
    private final Map<String, String> refPaths = new ConcurrentHashMap<>();
    private final java.util.Set<String> countedPaths = ConcurrentHashMap.newKeySet();
    private final AtomicLong generation = new AtomicLong();
    private final AtomicLong envelopeSequence = new AtomicLong();
    private final AtomicLong liveActors = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();

    private AkkaSchemeActorSystem(ActorSystem<?> system, boolean ownsSystem, RuntimeSettings settings,
                                  ActorRef<Control> guardian, GuardianHolder holder) {
        this.system = Objects.requireNonNull(system, "system");
        this.ownsSystem = ownsSystem;
        this.settings = Objects.requireNonNull(settings, "settings");
        this.guardian = Objects.requireNonNull(guardian, "guardian");
        this.holder = Objects.requireNonNull(holder, "holder");
        holder.owner = this;
    }

    public static AkkaSchemeActorSystem create(String name) {
        return create(name, RuntimeSettings.defaults());
    }

    public static AkkaSchemeActorSystem create(String name, RuntimeSettings settings) {
        GuardianHolder holder = new GuardianHolder();
        ActorSystem<Control> actorSystem = ActorSystem.create(guardianBehavior(holder),
                Objects.requireNonNull(name, "name"));
        awaitGuardian(holder, settings);
        if (holder.ref == null) throw new IllegalStateException("Akka guardian did not start");
        return new AkkaSchemeActorSystem(actorSystem, true, settings, holder.ref, holder);
    }

    public static AkkaSchemeActorSystem attach(ActorSystem<?> actorSystem) {
        return attach(actorSystem, RuntimeSettings.defaults());
    }

    public static AkkaSchemeActorSystem attach(ActorSystem<?> actorSystem, RuntimeSettings settings) {
        Objects.requireNonNull(actorSystem, "actorSystem");
        Objects.requireNonNull(settings, "settings");
        GuardianHolder holder = new GuardianHolder();
        ActorRef<Control> guardian = actorSystem.systemActorOf(guardianBehavior(holder),
                "scheme-actor-guardian-" + System.nanoTime(), akka.actor.typed.Props.empty());
        awaitGuardian(holder, settings);
        return new AkkaSchemeActorSystem(actorSystem, false, settings, guardian, holder);
    }

    private static void awaitGuardian(GuardianHolder holder, RuntimeSettings settings) {
        try { holder.started.await(settings.shutdownTimeout().toMillis(), TimeUnit.MILLISECONDS); }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Akka guardian start interrupted", error);
        }
    }

    public ActorSystem<?> akka() { return system; }

    /** Binds the immutable self handle before a behavior starts. */
    public ActorHandle prepare(String name, SchemeBehavior behavior, SpawnOptions options) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(behavior, "behavior");
        Objects.requireNonNull(options, "options");
        return new LocalActorHandle("/user/" + ActorSpec.checkName(name), system.name(),
                generation.get() + 1);
    }

    /** Latest bounded runtime snapshot, or null after retirement. */
    public RuntimeStats runtimeStats(String path) {
        SchemeActorRuntime runtime = runtimes.get(normalize(path));
        return runtime == null ? null : runtime.stats();
    }

    /** Trusted host seam for a Parrot bridge adapter. The envelope type stays
      * runtime-owned so callers cannot bypass the Scheme mailbox. */
    public ActorRef<AkkaInbound> actorRef(ActorHandle handle) {
        String path = normalize(handle.path());
        ActorRef<AkkaInbound> ref = refs.get(path);
        if (ref == null) throw new IllegalArgumentException("unknown local Scheme actor: " + path);
        return ref;
    }

    /** Registers an externally owned Akka envelope actor. Used by a deployed
      * ComponentSpi wrapper whose lifecycle already owns the Scheme behavior. */
    public void register(ActorHandle handle, ActorRef<AkkaInbound> ref) {
        requireOpenStage();
        String path = normalize(handle.path());
        if (liveActors.incrementAndGet() > settings.maxActors()) {
            liveActors.decrementAndGet();
            throw new IllegalArgumentException("actor capacity exhausted: " + settings.maxActors());
        }
        if (refs.putIfAbsent(path, ref) != null)
        { liveActors.decrementAndGet();
            throw new IllegalArgumentException("actor path is already registered: " + path);
        }
        handles.put(path, (LocalActorHandle) handle);
        handlesByRef.put(ref.path().toStringWithoutAddress(), (LocalActorHandle) handle);
        refPaths.put(path, ref.path().toStringWithoutAddress());
        countedPaths.add(path);
    }

    @Override public ActorHandle spawn(String name, SchemeBehavior behavior, SpawnOptions options)
            throws SchemeActorError {
        String actorName = ActorSpec.checkName(name);
        return spawnActor("/user/" + actorName, actorName, behavior, options);
    }

    /** Spawns a Scheme actor whose registry path is the supplied route. The
      * Akka envelope keeps its own internal name, so a nested route such as
      * {@code /user/service/worker} never leaks slash characters into an Akka
      * actor name. */
    public ActorHandle spawnAt(String path, SchemeBehavior behavior, SpawnOptions options)
            throws SchemeActorError {
        checkRoute(path);
        return spawnActor(path, "scheme-" + envelopeSequence.incrementAndGet(), behavior, options);
    }

    /** Routes are slash-separated safe names below {@code /user/}. */
    private static void checkRoute(String path) {
        Objects.requireNonNull(path, "path");
        if (!path.startsWith("/user/") || path.length() > 1024)
            throw new IllegalArgumentException("route must be an absolute path under /user/");
        String[] segments = path.substring("/user/".length()).split("/", -1);
        for (String segment : segments) ActorSpec.checkName(segment);
    }

    private ActorHandle spawnActor(String path, String spawnName, SchemeBehavior behavior,
                                   SpawnOptions options) throws SchemeActorError {
        requireOpen();
        Objects.requireNonNull(behavior, "behavior");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(spawnName, "spawnName");
        if (handles.containsKey(path))
            throw new SchemeActorError(SchemeActorError.Code.ASSERTION,
                    "actor name is already in use: " + path, false, null);
        LocalActorHandle handle = new LocalActorHandle(path, system.name(), generation.incrementAndGet());
        if (liveActors.incrementAndGet() > settings.maxActors()) {
            liveActors.decrementAndGet();
            throw new SchemeActorError(SchemeActorError.Code.RESOURCE,
                    "actor capacity exhausted: " + settings.maxActors(), false, null);
        }
        RuntimeSettings actorSettings = new RuntimeSettings(options.mailboxCapacity(), options.instructionBudget(),
                settings.askTimeout(), settings.shutdownTimeout(), settings.resourceLimits(), settings.maxActors());
        SpawnRequest request = new SpawnRequest(handle, spawnName, new ActorSpec(spawnName, behavior, actorSettings));
        guardian.tell(request);
        try { request.started.await(settings.shutdownTimeout().toMillis(), TimeUnit.MILLISECONDS); }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            liveActors.decrementAndGet();
            throw new SchemeActorError(SchemeActorError.Code.CANCELLED,
                    "actor spawn interrupted", false, error);
        }
        if (request.failure.get() != null) {
            liveActors.decrementAndGet();
            throw request.failure.get();
        }
        if (request.runtime.get() == null) {
            liveActors.decrementAndGet();
            throw new SchemeActorError(SchemeActorError.Code.SUPERVISION,
                    "Scheme behavior did not initialize", true, null);
        }
        if (request.ref.get() == null) {
            liveActors.decrementAndGet();
            throw new SchemeActorError(SchemeActorError.Code.SUPERVISION,
                    "Akka actor reference was not created", true, null);
        }
        handles.put(path, handle);
        runtimes.put(path, request.runtime.get());
        refs.put(path, request.ref.get());
        handlesByRef.put(request.ref.get().path().toStringWithoutAddress(), handle);
        refPaths.put(path, request.ref.get().path().toStringWithoutAddress());
        countedPaths.add(path);
        return handle;
    }

    @Override public Optional<ActorHandle> lookup(String path) {
        Objects.requireNonNull(path, "path");
        return Optional.ofNullable(handles.get(normalize(path)));
    }

    @Override public void tell(ActorHandle target, SchemeMessage message) throws SchemeActorError {
        requireOpen();
        ref(target).tell(AkkaInbound.tell(Objects.requireNonNull(message, "message")));
    }

    @Override public void stop(ActorHandle target) throws SchemeActorError {
        requireOpen();
        String path = normalize(target.path());
        ActorRef<AkkaInbound> ref = ref(target);
        guardian.tell(new StopRequest(ref));
        handles.remove(path);
        refs.remove(path);
        if (countedPaths.remove(path)) liveActors.decrementAndGet();
        String refPath = refPaths.remove(path);
        if (refPath != null) handlesByRef.remove(refPath);
    }

    @Override public CompletionStage<Void> drain(ActorHandle target, Duration timeout) {
        try {
            requireOpen();
            Objects.requireNonNull(timeout, "timeout");
            String path = normalize(target.path());
            ActorRef<AkkaInbound> ref = ref(target);
            SchemeActorRuntime runtime = runtimes.get(path);
            if (runtime == null)
                throw new SchemeActorError(SchemeActorError.Code.ACTOR_NOT_FOUND,
                        "unknown local Scheme actor: " + path, false, null);
            // The route disappears before draining so no new caller can enter.
            handles.remove(path);
            refs.remove(path);
            if (countedPaths.remove(path)) liveActors.decrementAndGet();
            String refPath = refPaths.remove(path);
            if (refPath != null) handlesByRef.remove(refPath);
            return runtime.drain(timeout).whenComplete((ignored, error) -> {
                if (error == null) guardian.tell(new StopRequest(ref));
                else CompletableFuture.runAsync(runtime::close);
            });
        } catch (SchemeActorError error) {
            CompletableFuture<Void> failed = new CompletableFuture<>();
            failed.completeExceptionally(error);
            return failed;
        }
    }

    @Override public CompletionStage<SchemeMessage> ask(ActorHandle target, SchemeMessage message,
                                                        Duration timeout) {
        try {
            requireOpen();
            Objects.requireNonNull(timeout, "timeout");
            return AskPattern.ask(ref(target), replyTo -> AkkaInbound.ask(message, replyTo), timeout,
                    system.scheduler());
        } catch (SchemeActorError error) {
            CompletableFuture<SchemeMessage> failed = new CompletableFuture<>();
            failed.completeExceptionally(error);
            return failed;
        }
    }

    @Override public CancellableHandle scheduleOnce(Duration delay, ActorHandle target,
                                                   SchemeMessage message) throws SchemeActorError {
        requireOpen();
        Objects.requireNonNull(delay, "delay");
        ActorRef<AkkaInbound> ref = ref(target);
        AkkaInbound outbound = AkkaInbound.tell(message);
        Cancellable cancellable = system.scheduler().scheduleOnce(delay,
                () -> ref.tell(outbound), system.executionContext());
        return new AkkaCancellable(cancellable);
    }

    @Override public ReceptionSubscription register(String key, ActorHandle target) throws SchemeActorError {
        requireOpen();
        ServiceKey<AkkaInbound> serviceKey = serviceKey(key);
        ActorRef<AkkaInbound> ref = ref(target);
        system.receptionist().tell(Receptionist.register(serviceKey, ref));
        return new ReceptionSubscription() {
            private final AtomicBoolean unregistered = new AtomicBoolean();
            @Override public void close() {
                if (unregistered.compareAndSet(false, true))
                    system.receptionist().tell(Receptionist.deregister(serviceKey, ref));
            }
        };
    }

    @Override public CompletionStage<List<ActorHandle>> find(String key, Duration timeout) {
        requireOpenStage();
        ServiceKey<AkkaInbound> serviceKey = serviceKey(key);
        return AskPattern.<Receptionist.Command, Receptionist.Listing>ask(
                        system.receptionist(), replyTo -> Receptionist.find(serviceKey, replyTo), timeout,
                        system.scheduler())
                .thenApply(listing -> {
                    List<ActorHandle> result = new ArrayList<>();
                    for (ActorRef<AkkaInbound> ref : listing.getServiceInstances(serviceKey)) {
                        LocalActorHandle handle = handlesByRef.get(ref.path().toStringWithoutAddress());
                        if (handle != null && handles.containsKey(handle.path())) result.add(handle);
                    }
                    return List.copyOf(result);
                });
    }

    @Override public String systemName() { return system.name(); }
    @Override public boolean isClosed() { return closed.get(); }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (SchemeActorRuntime runtime : List.copyOf(runtimes.values())) {
            try { runtime.close(); } catch (RuntimeException ignored) { }
        }
        runtimes.clear();
        handles.clear();
        refs.clear();
        handlesByRef.clear();
        refPaths.clear();
        countedPaths.clear();
        liveActors.set(0);
        if (ownsSystem) system.terminate();
        else guardian.tell(Shutdown.INSTANCE);
    }

    private static Behavior<Control> guardianBehavior(GuardianHolder holder) {
        return Behaviors.setup(context -> {
            holder.ref = context.getSelf();
            holder.started.countDown();
            return Behaviors.receiveMessage(message -> {
                if (message instanceof SpawnRequest) {
                    SpawnRequest request = (SpawnRequest) message;
                    try {
                        SchemeActorRuntime runtime = new SchemeActorRuntime(request.handle, request.spec);
                        String route = request.handle.path();
                        AkkaSchemeActorSystem owner = holder.owner;
                        runtime.onRetired(() -> { if (owner != null) owner.forget(route); });
                        request.runtime.set(runtime);
                        ActorRef<AkkaInbound> ref = context.spawn(
                                schemeActorBehavior(runtime, request),
                                request.spawnName);
                        request.ref.set(ref);
                    } catch (Throwable error) {
                        request.failure.set(SchemeActorRuntime.asActorError(error));
                        request.started.countDown();
                    }
                } else if (message instanceof StopRequest) {
                    context.stop(((StopRequest) message).ref);
                } else if (message == Shutdown.INSTANCE) {
                    return Behaviors.stopped();
                }
                return Behaviors.same();
            });
        });
    }

    private static final class GuardianHolder {
        volatile ActorRef<Control> ref;
        volatile AkkaSchemeActorSystem owner;
        final CountDownLatch started = new CountDownLatch(1);
    }

    private static Behavior<AkkaInbound> schemeActorBehavior(SchemeActorRuntime runtime,
                                                              SpawnRequest request) {
        return Behaviors.setup(context -> {
            request.ref.compareAndSet(null, context.getSelf());
            try {
                runtime.start().toCompletableFuture().join();
            } catch (RuntimeException error) {
                runtime.close();
                request.failure.compareAndSet(null, SchemeActorRuntime.asActorError(error));
                context.getLog().error("Scheme actor failed to start: " + error.getMessage());
                throw error;
            } finally {
                request.started.countDown();
            }
            return Behaviors.receive(AkkaInbound.class)
                    .onMessage(AkkaInbound.Ask.class, ask -> {
                        ActorRef<SchemeMessage> replyTo = ask.replyTo();
                        ActorMailbox.Offer offered = runtime.offer(ask.message(),
                                Optional.of(replyTarget(replyTo)));
                        if (offered != ActorMailbox.Offer.ACCEPTED)
                            replyTo.tell(overloadMessage(offered));
                        return Behaviors.same();
                    })
                    .onMessage(AkkaInbound.Tell.class, tell -> {
                        ActorMailbox.Offer offered = runtime.offer(tell.message(), Optional.empty());
                        if (offered != ActorMailbox.Offer.ACCEPTED) runtime.deadLetter(offered);
                        return Behaviors.same();
                    })
                    .onMessage(AkkaInbound.Deliver.class, deliver -> {
                        InboundEnvelope.DeliveryReceipt receipt = new InboundEnvelope.DeliveryReceipt() {
                            @Override public void done() {
                                deliver.replyTo().tell(AkkaInbound.DeliveryResult.done());
                            }
                            @Override public void fail(SchemeActorError error) {
                                deliver.replyTo().tell(AkkaInbound.DeliveryResult.failed(error));
                            }
                        };
                        ActorMailbox.Offer offered = runtime.offer(deliver.message(), Optional.empty(),
                                Optional.of(receipt));
                        if (offered != ActorMailbox.Offer.ACCEPTED)
                            deliver.replyTo().tell(AkkaInbound.DeliveryResult.failed(overloadError(offered)));
                        return Behaviors.same();
                    })
                    .onAnyMessage(message -> Behaviors.same())
                    .onSignal(PostStop.class, signal -> {
                        runtime.close();
                        return Behaviors.same();
                    })
                    .build();
        });
    }

    private static ReplyTarget replyTarget(ActorRef<SchemeMessage> replyTo) {
        return ReplyTarget.of(replyTo::tell, error -> replyTo.tell(failureMessage(error)));
    }

    private static SchemeMessage failureMessage(SchemeActorError error) {
        String detail = error.code().wireName() + ":" + error.detail();
        return new SchemeMessage(ERROR_TYPE_KEY, detail.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static SchemeMessage overloadMessage(ActorMailbox.Offer offer) {
        String detail = offer == ActorMailbox.Offer.FULL ? "overloaded:mailbox full" : "cancelled:actor stopping";
        return new SchemeMessage(ERROR_TYPE_KEY, detail.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static SchemeActorError overloadError(ActorMailbox.Offer offer) {
        return offer == ActorMailbox.Offer.FULL
                ? new SchemeActorError(SchemeActorError.Code.OVERLOADED, "mailbox full")
                : new SchemeActorError(SchemeActorError.Code.CANCELLED, "actor stopping");
    }

    private ActorRef<AkkaInbound> ref(ActorHandle target) throws SchemeActorError {
        ActorRef<AkkaInbound> result = refs.get(normalize(target.path()));
        if (result == null)
            throw new SchemeActorError(SchemeActorError.Code.ACTOR_NOT_FOUND,
                    "unknown local Scheme actor: " + target.path(), false, null);
        return result;
    }

    /** Removes a route whose runtime has exited, so callers see not-found
      * instead of sending into an actor that will never process the message. */
    private void forget(String path) {
        handles.remove(path);
        refs.remove(path);
        String refPath = refPaths.remove(path);
        if (refPath != null) handlesByRef.remove(refPath);
        runtimes.remove(path);
        if (countedPaths.remove(path)) liveActors.decrementAndGet();
    }

    private void requireOpen() throws SchemeActorError {
        if (closed.get())
            throw new SchemeActorError(SchemeActorError.Code.CANCELLED,
                    "Scheme actor system is closed", false, null);
    }

    private void requireOpenStage() {
        if (closed.get()) throw new IllegalStateException("Scheme actor system is closed");
    }

    private static ServiceKey<AkkaInbound> serviceKey(String key) {
        return ServiceKey.create(AkkaInbound.class, SchemeMessage.checkTypeKey(key));
    }

    private static String normalize(String path) {
        Objects.requireNonNull(path, "path");
        if (path.startsWith("/user/")) return path;
        return path.startsWith("/") ? path : "/user/" + path;
    }

    private abstract static class Control {}
    private static final class Shutdown extends Control {
        static final Shutdown INSTANCE = new Shutdown();
    }

    private static final class SpawnRequest extends Control {
        final LocalActorHandle handle;
        final String spawnName;
        final ActorSpec spec;
        final CountDownLatch started = new CountDownLatch(1);
        final AtomicReference<SchemeActorRuntime> runtime = new AtomicReference<>();
        final AtomicReference<ActorRef<AkkaInbound>> ref = new AtomicReference<>();
        final AtomicReference<SchemeActorError> failure = new AtomicReference<>();
        SpawnRequest(LocalActorHandle handle, String spawnName, ActorSpec spec) {
            this.handle = handle; this.spawnName = spawnName; this.spec = spec;
        }
    }

    private static final class StopRequest extends Control {
        final ActorRef<AkkaInbound> ref;
        StopRequest(ActorRef<AkkaInbound> ref) { this.ref = ref; }
    }

    private static final class AkkaCancellable implements CancellableHandle {
        private final Cancellable cancellable;
        AkkaCancellable(Cancellable cancellable) { this.cancellable = cancellable; }
        @Override public boolean cancel() { return cancellable.cancel(); }
        @Override public boolean isCancelled() { return cancellable.isCancelled(); }
    }
}
