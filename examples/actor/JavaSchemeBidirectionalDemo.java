import akka.actor.typed.Behavior;
import akka.actor.typed.javadsl.Behaviors;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import parrot.lang.scheme.actor.launcher.SchemeActorLauncher;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.runtime.AkkaInbound;
import parrot.lang.scheme.akka.runtime.AkkaSchemeActorSystem;

/**
 * 完整双向互调演示：
 *   Java Coordinator Actor  --(ask)-->  Scheme Order Actor (scheme-java-interop.ss)
 *                                              |
 *                                            (ask)
 *                                              v
 *                                     Java Discount Actor
 */
public final class JavaSchemeBidirectionalDemo {

    private static SchemeMessage text(String value) {
        return new SchemeMessage("bin:parrot.text#v1", value.getBytes(StandardCharsets.UTF_8));
    }

    private static String utf8(SchemeMessage message) {
        return new String(message.payload(), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        AtomicReference<AkkaSchemeActorSystem> schemeSystemRef = new AtomicReference<>();
        AtomicReference<ActorHandle> schemeOrderRef = new AtomicReference<>();

        // 1. Java 写的下游 Actor：供 Scheme Actor 通过 (actor-lookup "/user/java-discount") 调用
        Behavior<AkkaInbound> javaDiscount = Behaviors.receiveMessage(msg -> {
            if (msg instanceof AkkaInbound.Ask) {
                AkkaInbound.Ask ask = (AkkaInbound.Ask) msg;
                ask.replyTo().tell(text(utf8(ask.message()) + "-10%"));
            }
            return Behaviors.same();
        });

        // 2. Java 写的协调器 Actor：调用 Scheme Actor，并将结果包装后返回
        Behavior<AkkaInbound> javaCoordinator = Behaviors.receiveMessage(msg -> {
            if (msg instanceof AkkaInbound.Ask) {
                AkkaInbound.Ask ask = (AkkaInbound.Ask) msg;
                schemeSystemRef.get()
                        .ask(schemeOrderRef.get(), ask.message(), Duration.ofSeconds(3))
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

        // 3. 使用通用引导壳启动，同时注册 Java Actor 与 Scheme 入口脚本
        try (SchemeActorLauncher.LaunchedSystem launched = SchemeActorLauncher.builder()
                .systemName("bidirectional-demo")
                .rootActorName("scheme-order")
                .javaActor("java-discount", javaDiscount)
                .javaActor("java-coord", javaCoordinator)
                .entryFile(Path.of("examples/actor/scheme-java-interop.ss"))
                .start()) {
            schemeSystemRef.set(launched.schemeSystem());
            schemeOrderRef.set(launched.rootHandle());

            ActorHandle coord = launched.javaActorHandles().get("java-coord");
            SchemeMessage reply = launched.schemeSystem()
                    .ask(coord, text("ORD-1001"), Duration.ofSeconds(3))
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            System.out.println(utf8(reply));
        }
    }
}
