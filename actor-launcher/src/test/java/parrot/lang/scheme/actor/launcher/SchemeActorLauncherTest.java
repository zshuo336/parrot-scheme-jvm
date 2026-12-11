package parrot.lang.scheme.actor.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import akka.actor.typed.Behavior;
import akka.actor.typed.javadsl.Behaviors;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.runtime.AkkaInbound;
import parrot.lang.scheme.akka.runtime.AkkaSchemeActorSystem;

class SchemeActorLauncherTest {

    private static SchemeMessage text(String value) {
        return new SchemeMessage("bin:parrot.text#v1", value.getBytes(StandardCharsets.UTF_8));
    }

    private static String utf8(SchemeMessage msg) {
        return new String(msg.payload(), StandardCharsets.UTF_8);
    }

    @Test
    void pureSchemeEntrySpawnsChildActorTree() throws Exception {
        String rootSource = ""
                + "(import (rnrs) (parrot actor))\n"
                + "(define worker #f)\n"
                + "(define (actor-started!)\n"
                + "  (set! worker\n"
                + "    (actor-spawn \"worker\"\n"
                + "      \"(import (rnrs) (parrot actor))\n"
                + "       (define (handle-message msg)\n"
                + "         (message \\\"bin:parrot.text#v1\\\"\n"
                + "           (string->utf8 (string-append \\\"worker:\\\" (utf8->string (message-payload msg))))))\")))\n"
                + "(define (handle-message msg)\n"
                + "  (actor-ask worker msg 3000))\n";

        try (SchemeActorLauncher.LaunchedSystem launched = SchemeActorLauncher.builder()
                .systemName("pure-scheme-test")
                .rootActorName("app")
                .entrySource("app.ss", rootSource)
                .start()) {
            SchemeMessage reply = launched
                    .askRoot(text("hello"), Duration.ofSeconds(3))
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            assertEquals("worker:hello", utf8(reply));
        }
    }

    @Test
    void schemeCallsJavaWrittenActor() throws Exception {
        Behavior<AkkaInbound> javaPricer = Behaviors.receiveMessage(msg -> {
            if (msg instanceof AkkaInbound.Ask) {
                AkkaInbound.Ask ask = (AkkaInbound.Ask) msg;
                String sku = utf8(ask.message());
                ask.replyTo().tell(text("price(" + sku + ")=99"));
            }
            return Behaviors.same();
        });

        String schemeSource = ""
                + "(import (rnrs) (parrot actor))\n"
                + "(define (handle-message msg)\n"
                + "  (let* ((pricer (actor-lookup \"/user/java-pricer\"))\n"
                + "         (quoted (actor-ask pricer msg 3000)))\n"
                + "    (message \"bin:parrot.text#v1\"\n"
                + "      (string->utf8 (string-append \"scheme-got:\" (utf8->string (message-payload quoted)))))))\n";

        try (SchemeActorLauncher.LaunchedSystem launched = SchemeActorLauncher.builder()
                .systemName("scheme-to-java-test")
                .rootActorName("gateway")
                .javaActor("java-pricer", javaPricer)
                .entrySource("gateway.ss", schemeSource)
                .start()) {
            SchemeMessage reply = launched
                    .askRoot(text("SKU-42"), Duration.ofSeconds(3))
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            assertEquals("scheme-got:price(SKU-42)=99", utf8(reply));
        }
    }

    @Test
    void bidirectionalSchemeAndJavaActorInterop() throws Exception {
        AtomicReference<AkkaSchemeActorSystem> schemeSystemRef = new AtomicReference<>();
        AtomicReference<ActorHandle> schemeHandleRef = new AtomicReference<>();

        // Java Actor 1: discount calculator called BY Scheme Actor
        Behavior<AkkaInbound> javaDiscount = Behaviors.receiveMessage(msg -> {
            if (msg instanceof AkkaInbound.Ask) {
                AkkaInbound.Ask ask = (AkkaInbound.Ask) msg;
                ask.replyTo().tell(text(utf8(ask.message()) + "-10%"));
            }
            return Behaviors.same();
        });

        // Java Actor 2: frontend coordinator that calls Scheme Actor (which calls Java Actor 1)
        Behavior<AkkaInbound> javaCoordinator = Behaviors.receiveMessage(msg -> {
            if (msg instanceof AkkaInbound.Ask) {
                AkkaInbound.Ask ask = (AkkaInbound.Ask) msg;
                AkkaSchemeActorSystem sys = schemeSystemRef.get();
                ActorHandle schemeActor = schemeHandleRef.get();
                sys.ask(schemeActor, ask.message(), Duration.ofSeconds(3))
                        .whenComplete((schemeReply, err) -> {
                            if (err != null) {
                                ask.replyTo().tell(text("ERR:" + err.getMessage()));
                            } else {
                                ask.replyTo().tell(text("java-coord[" + utf8(schemeReply) + "]"));
                            }
                        });
            }
            return Behaviors.same();
        });

        // Scheme Actor: receives request from Java Coordinator, calls Java Discount, returns result
        String schemeSource = ""
                + "(import (rnrs) (parrot actor))\n"
                + "(define (handle-message msg)\n"
                + "  (let* ((discount (actor-lookup \"/user/java-discount\"))\n"
                + "         (res (actor-ask discount msg 3000)))\n"
                + "    (message \"bin:parrot.text#v1\"\n"
                + "      (string->utf8 (string-append \"scheme[\" (utf8->string (message-payload res)) \"]\"))))\n"
                + "  )\n";

        try (SchemeActorLauncher.LaunchedSystem launched = SchemeActorLauncher.builder()
                .systemName("bidirectional-test")
                .rootActorName("scheme-order")
                .javaActor("java-discount", javaDiscount)
                .javaActor("java-coord", javaCoordinator)
                .entrySource("order.ss", schemeSource)
                .start()) {
            schemeSystemRef.set(launched.schemeSystem());
            schemeHandleRef.set(launched.rootHandle());

            ActorHandle coordHandle = launched.javaActorHandles().get("java-coord");
            SchemeMessage reply = launched.schemeSystem()
                    .ask(coordHandle, text("ORD-7"), Duration.ofSeconds(3))
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            assertEquals("java-coord[scheme[ORD-7-10%]]", utf8(reply));
        }
    }

    @Test
    void cliOptionsParseFlagsAndPositionalEntry() {
        ActorLauncherMain.CliOptions opts = ActorLauncherMain.CliOptions.parse(new String[] {
            "--system", "demo",
            "--name", "app",
            "--max-actors", "2048",
            "--ask", "ping",
            "examples/actor/pure-scheme-app.ss"
        });
        assertEquals("demo", opts.systemName);
        assertEquals("app", opts.rootActorName);
        assertEquals(2048, opts.maxActors);
        assertEquals("ping", opts.askPayload);
        assertEquals(Path.of("examples/actor/pure-scheme-app.ss"), opts.entryFile);

        ActorLauncherMain.CliOptions help = ActorLauncherMain.CliOptions.parse(new String[] {"--help"});
        assertTrue(help.help);

        assertThrows(IllegalArgumentException.class, () -> ActorLauncherMain.CliOptions.parse(new String[] {}));
    }
}
