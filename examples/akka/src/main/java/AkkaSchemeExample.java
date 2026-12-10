import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;
import parrot.lang.scheme.akka.runtime.AkkaSchemeActorSystem;
import parrot.lang.scheme.akka.runtime.RuntimeSettings;
import parrot.lang.scheme.akka.runtime.SchemeEngineBehavior;

/** Runs a Scheme actor that keeps a running total across Akka messages. */
public final class AkkaSchemeExample {
    public static void main(String[] args) throws Exception {
        String source;
        if (args.length == 0) {
            try (var stream = AkkaSchemeExample.class.getResourceAsStream("/orders.ss")) {
                source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        } else {
            source = Files.readString(Path.of(args[0]), StandardCharsets.UTF_8);
        }
        try (AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("orders")) {
            ActorHandle orders = system.spawn("orders",
                    new SchemeEngineBehavior("orders.ss", source, RuntimeSettings.defaults())
                            .withSystem(system), new SpawnOptions());
            ask(system, orders, "order.add.v1", "10");
            ask(system, orders, "order.add.v1", "32");
            System.out.println("total=" + ask(system, orders, "order.total.v1", ""));
        }
    }

    private static String ask(AkkaSchemeActorSystem system, ActorHandle actor,
                              String typeKey, String payload) throws Exception {
        SchemeMessage reply = system.ask(actor,
                new SchemeMessage(typeKey, payload.getBytes(StandardCharsets.UTF_8)),
                Duration.ofSeconds(5)).toCompletableFuture().get(5, TimeUnit.SECONDS);
        if (!"order.total.v1".equals(reply.typeKey()))
            throw new IllegalStateException("unexpected reply: " + reply.typeKey());
        return new String(reply.payload(), StandardCharsets.UTF_8);
    }
}
