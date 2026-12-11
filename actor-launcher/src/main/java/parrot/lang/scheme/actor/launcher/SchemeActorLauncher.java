package parrot.lang.scheme.actor.launcher;

import akka.actor.typed.ActorRef;
import akka.actor.typed.ActorSystem;
import akka.actor.typed.Behavior;
import akka.actor.typed.javadsl.Behaviors;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.LocalActorHandle;
import parrot.lang.scheme.akka.SchemeActorError;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;
import parrot.lang.scheme.akka.runtime.AkkaInbound;
import parrot.lang.scheme.akka.runtime.AkkaSchemeActorSystem;
import parrot.lang.scheme.akka.runtime.RuntimeSettings;
import parrot.lang.scheme.akka.runtime.SchemeEngineBehavior;

/**
 * Engine-neutral bootstrap launcher for running Scheme actors alongside optional Java actors.
 *
 * <p>Currently backed by Akka Typed ({@link AkkaSchemeActorSystem}); callers interact through this
 * launcher and {@code (parrot actor)} so the underlying actor backend can evolve (e.g. to Pekko)
 * without changing Scheme entrypoints.
 */
public final class SchemeActorLauncher {

    private SchemeActorLauncher() {}

    public static Builder builder() {
        return new Builder();
    }

    /** Configuration builder for launching a Scheme + Java actor system. */
    public static final class Builder {
        private String systemName = "parrot-actor";
        private String rootActorName = "root";
        private String sourceName = "entry.ss";
        private String entrySource;
        private Path entryFile;
        private Path configFile;
        private RuntimeSettings runtimeSettings = RuntimeSettings.defaults();
        private Duration shutdownTimeout = Duration.ofSeconds(5);
        private final Map<String, Behavior<AkkaInbound>> javaActors = new LinkedHashMap<>();
        private final List<NativeLibrary> nativeLibraries = new ArrayList<>();

        public Builder systemName(String systemName) {
            this.systemName = requireNonBlank(systemName, "systemName");
            return this;
        }

        public Builder rootActorName(String rootActorName) {
            this.rootActorName = requireNonBlank(rootActorName, "rootActorName");
            return this;
        }

        public Builder entryFile(Path entryFile) {
            this.entryFile = Objects.requireNonNull(entryFile, "entryFile");
            this.entrySource = null;
            this.sourceName = entryFile.getFileName() == null ? "entry.ss" : entryFile.getFileName().toString();
            return this;
        }

        public Builder entrySource(String sourceName, String source) {
            this.sourceName = requireNonBlank(sourceName, "sourceName");
            this.entrySource = Objects.requireNonNull(source, "source");
            this.entryFile = null;
            return this;
        }

        public Builder configFile(Path configFile) {
            this.configFile = configFile;
            return this;
        }

        public Builder runtimeSettings(RuntimeSettings runtimeSettings) {
            this.runtimeSettings = Objects.requireNonNull(runtimeSettings, "runtimeSettings");
            return this;
        }

        public Builder shutdownTimeout(Duration shutdownTimeout) {
            Objects.requireNonNull(shutdownTimeout, "shutdownTimeout");
            if (shutdownTimeout.isNegative() || shutdownTimeout.isZero()) {
                throw new IllegalArgumentException("shutdownTimeout must be positive");
            }
            this.shutdownTimeout = shutdownTimeout;
            return this;
        }

        /**
         * Registers a Java-written actor that will be spawned under {@code /user/<name>} before the
         * root Scheme actor starts, so Scheme code can immediately {@code (actor-lookup "/user/<name>")}.
         */
        public Builder javaActor(String name, Behavior<AkkaInbound> behavior) {
            String clean = requireNonBlank(name, "name");
            if (clean.indexOf('/') >= 0) {
                throw new IllegalArgumentException("Java actor name must be a single path segment: " + name);
            }
            javaActors.put(clean, Objects.requireNonNull(behavior, "behavior"));
            return this;
        }

        /** Registers an additional Scheme {@link NativeLibrary} (e.g. {@code (merak)}, {@code (merak fsm)}). */
        public Builder nativeLibrary(NativeLibrary library) {
            nativeLibraries.add(Objects.requireNonNull(library, "library"));
            return this;
        }

        /** Registers additional Scheme {@link NativeLibrary} bindings. */
        public Builder nativeLibraries(List<NativeLibrary> libraries) {
            Objects.requireNonNull(libraries, "libraries");
            for (NativeLibrary library : libraries) {
                nativeLibraries.add(Objects.requireNonNull(library, "library"));
            }
            return this;
        }

        public LaunchedSystem start() throws IOException, SchemeActorError {
            String resolvedSource = entrySource;
            if (resolvedSource == null) {
                if (entryFile == null) {
                    throw new IllegalStateException("Either entryFile or entrySource must be provided");
                }
                resolvedSource = Files.readString(entryFile, StandardCharsets.UTF_8);
            }

            Config config = configFile == null
                    ? ConfigFactory.load()
                    : ConfigFactory.parseFile(configFile.toFile()).withFallback(ConfigFactory.load()).resolve();

            CompletableFuture<Map<String, ActorRef<AkkaInbound>>> spawnedJavaRefs = new CompletableFuture<>();
            Map<String, Behavior<AkkaInbound>> actorSpecs = new LinkedHashMap<>(javaActors);

            ActorSystem<Void> actorSystem = ActorSystem.create(
                    Behaviors.setup(context -> {
                        try {
                            Map<String, ActorRef<AkkaInbound>> refs = new LinkedHashMap<>();
                            for (Map.Entry<String, Behavior<AkkaInbound>> entry : actorSpecs.entrySet()) {
                                ActorRef<AkkaInbound> ref = context.spawn(entry.getValue(), entry.getKey());
                                refs.put(entry.getKey(), ref);
                            }
                            spawnedJavaRefs.complete(Collections.unmodifiableMap(refs));
                        } catch (Throwable error) {
                            spawnedJavaRefs.completeExceptionally(error);
                            throw error;
                        }
                        return Behaviors.empty();
                    }),
                    systemName,
                    config);

            try {
                Map<String, ActorRef<AkkaInbound>> javaRefs = spawnedJavaRefs.get(10, TimeUnit.SECONDS);
                AkkaSchemeActorSystem schemeSystem = AkkaSchemeActorSystem.attach(actorSystem, runtimeSettings);
                Map<String, ActorHandle> javaHandles = new LinkedHashMap<>();
                for (Map.Entry<String, ActorRef<AkkaInbound>> entry : javaRefs.entrySet()) {
                    ActorHandle handle = new LocalActorHandle("/user/" + entry.getKey(), actorSystem.name(), 1L);
                    schemeSystem.register(handle, entry.getValue());
                    javaHandles.put(entry.getKey(), handle);
                }
                SchemeEngineBehavior rootBehavior =
                        new SchemeEngineBehavior(sourceName, resolvedSource, runtimeSettings).withSystem(schemeSystem);
                if (!nativeLibraries.isEmpty()) {
                    rootBehavior.withNativeLibraries(nativeLibraries);
                }
                ActorHandle rootHandle = schemeSystem.spawn(
                        rootActorName,
                        rootBehavior,
                        new SpawnOptions());
                return new LaunchedSystem(
                        actorSystem,
                        schemeSystem,
                        rootHandle,
                        Collections.unmodifiableMap(javaHandles),
                        shutdownTimeout);
            } catch (SchemeActorError error) {
                actorSystem.terminate();
                throw error;
            } catch (Exception error) {
                actorSystem.terminate();
                throw new SchemeActorError(
                        SchemeActorError.Code.SUPERVISION,
                        "Failed to start actor launcher: " + error.getMessage(),
                        false,
                        error);
            }
        }
    }

    /** Handle to a running launched actor system. */
    public static final class LaunchedSystem implements AutoCloseable {
        private final ActorSystem<Void> actorSystem;
        private final AkkaSchemeActorSystem schemeSystem;
        private final ActorHandle rootHandle;
        private final Map<String, ActorHandle> javaActorHandles;
        private final Duration shutdownTimeout;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final CountDownLatch shutdownLatch = new CountDownLatch(1);

        LaunchedSystem(
                ActorSystem<Void> actorSystem,
                AkkaSchemeActorSystem schemeSystem,
                ActorHandle rootHandle,
                Map<String, ActorHandle> javaActorHandles,
                Duration shutdownTimeout) {
            this.actorSystem = actorSystem;
            this.schemeSystem = schemeSystem;
            this.rootHandle = rootHandle;
            this.javaActorHandles = javaActorHandles;
            this.shutdownTimeout = shutdownTimeout;
        }

        public ActorSystem<Void> actorSystem() {
            return actorSystem;
        }

        public AkkaSchemeActorSystem schemeSystem() {
            return schemeSystem;
        }

        public ActorHandle rootHandle() {
            return rootHandle;
        }

        public Map<String, ActorHandle> javaActorHandles() {
            return javaActorHandles;
        }

        public void tellRoot(SchemeMessage message) throws SchemeActorError {
            schemeSystem.tell(rootHandle, message);
        }

        public CompletionStage<SchemeMessage> askRoot(SchemeMessage message, Duration timeout) {
            return schemeSystem.ask(rootHandle, message, timeout);
        }

        /** Registers an additional Java-written actor after startup. */
        public ActorHandle registerJavaActor(String path, ActorRef<AkkaInbound> ref) {
            ActorHandle handle = new LocalActorHandle(path, actorSystem.name(), 1L);
            schemeSystem.register(handle, ref);
            return handle;
        }

        /** Blocks until {@link #close()} is invoked (for example from a JVM shutdown hook). */
        public void awaitShutdown() throws InterruptedException {
            shutdownLatch.await();
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                schemeSystem.drain(rootHandle, shutdownTimeout).toCompletableFuture()
                        .get(shutdownTimeout.toMillis() + 2000L, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                // Best-effort drain before terminating the underlying ActorSystem.
            } finally {
                actorSystem.terminate();
                shutdownLatch.countDown();
            }
        }
    }

    private static String requireNonBlank(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }
}
