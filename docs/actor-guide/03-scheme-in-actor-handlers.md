# 03 场景篇（一）：在 Actor 中使用 Scheme 处理消息

本章从**宿主应用（Java / Akka）视角**出发，展示如何把 Scheme 脚本作为 Akka Typed Actor 的消息处理语言，包含从最简接入到背压、排空与链路追踪的 7 个完整实例。

---

## 0. 环境准备与 Maven 依赖

先在 `parrot-scheme-jvm` 根目录执行一次本地安装（或在生产环境配置你的内部仓库）：

```sh
cd parrot-scheme-jvm
mvn -DskipTests install
```

在业务项目的 `pom.xml` 中引入 `akka-runtime`（自动传递依赖 `core` 与 `akka-api`）：

```xml
<dependency>
  <groupId>parrot.lang.scheme</groupId>
  <artifactId>parrot-scheme-jvm-akka-runtime</artifactId>
  <version>0.2.8</version>
</dependency>
```

> 若使用解压后的二进制 SDK，把 `lib/*` 与 `lib-akka/*` 同时加入 `-cp` 即可（详见 [JAVA-SDK.md](../JAVA-SDK.md)）。

---

## 实例 1：最小可运行 Echo Actor

最简只需要约 20 行代码：创建 `AkkaSchemeActorSystem`，包装一段 Scheme 源码为 `SchemeEngineBehavior`，调用 `spawn`，然后 `ask` 等待回复。

```java
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.SpawnOptions;
import parrot.lang.scheme.akka.runtime.AkkaSchemeActorSystem;
import parrot.lang.scheme.akka.runtime.BuiltinCodecs;
import parrot.lang.scheme.akka.runtime.RuntimeSettings;
import parrot.lang.scheme.akka.runtime.SchemeEngineBehavior;

public class EchoSchemeActorDemo {
    public static void main(String[] args) throws Exception {
        String script = ""
                + "(import (rnrs) (parrot actor))\n"
                + "(define (handle-message msg)\n"
                + "  (message \"bin:parrot.text#v1\" (message-payload msg)))\n";

        try (AkkaSchemeActorSystem system = AkkaSchemeActorSystem.create("echo-demo")) {
            SchemeEngineBehavior behavior = new SchemeEngineBehavior(
                    "echo.ss", script, RuntimeSettings.defaults()).withSystem(system);
            ActorHandle echo = system.spawn("echo", behavior, new SpawnOptions());

            SchemeMessage request = new SchemeMessage(
                    BuiltinCodecs.TEXT, "Hello Scheme Actor!".getBytes(StandardCharsets.UTF_8));
            SchemeMessage reply = system.ask(echo, request, Duration.ofSeconds(5))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);

            System.out.println("typeKey=" + reply.typeKey());
            System.out.println("body=" + new String(reply.payload(), StandardCharsets.UTF_8));
        }
    }
}
```

**要点解析**：
- `.withSystem(system)` 是必需调用：它把 `SchemeActorSystem` 绑定到行为实例，否则 `onStart` 会抛 `IllegalStateException`。
- `handle-message` 直接返回一个 `(message type-key payload)`，运行时会自动把它发回给 `ask` 的等待方。
- `try-with-resources` 退出时会自动关闭 `AkkaSchemeActorSystem`，回收全部 Actor 与底层 Akka 系统。

---

## 实例 2：有状态业务 Actor（多消息路由 + 私有状态）

每个 Scheme Actor 拥有完全隔离的顶层 `userGlobals`，用 `define` 定义状态、用 `set!` 更新即可，**天然线程安全**（单 Owner 线程串行求值）。下面直接节选自仓库自带示例 [orders.ss](../../examples/akka/src/main/resources/orders.ss)：

```scheme
(import (rnrs) (parrot actor))

;; 该 Actor 的私有状态，跨消息持久化，与其他 Actor 绝对隔离
(define total 0)

;; 根据 typeKey 路由不同业务指令
(define (handle-message msg)
  (cond
    ((string=? (message-type-key msg) "order.add.v1")
     (let ((delta (string->number (utf8->string (message-payload msg)))))
       (set! total (+ total delta))
       (message "order.total.v1" (string->utf8 (number->string total)))))
    ((string=? (message-type-key msg) "order.total.v1")
     (message "order.total.v1" (string->utf8 (number->string total))))
    ;; 不识别的消息返回 #f（对应 BehaviorDecision.unhandled()）
    (else #f)))
```

Java 宿主依次发送 `"10"` 和 `"32"`，最后查询总额（见 [AkkaSchemeExample.java](../../examples/akka/src/main/java/AkkaSchemeExample.java)）：

```java
ask(system, orders, "order.add.v1", "10");
ask(system, orders, "order.add.v1", "32");
System.out.println("total=" + ask(system, orders, "order.total.v1", "")); // 输出 total=42
```

---

## 实例 3：完整生命周期钩子（`actor-started!` 与 `actor-stopped!`）

当 Actor 需要在启动时注册服务/初始化缓存、在停止时通知审计 Actor 或释放资源时，定义可选的无参过程 `actor-started!` 与 `actor-stopped!`：

```scheme
(import (rnrs) (parrot actor))

(define processed 0)
(define heartbeat #f)

(define (actor-started!)
  ;; 1. 把自己注册到 Akka Receptionist，供其他 Actor 通过 actor-find 发现
  (actor-register "service/counter" (actor-self))
  ;; 2. 启动一条 1 秒后的自检定时消息
  (set! heartbeat (actor-schedule 1000 (actor-self) (message "sys.tick.v1" #vu8()))))

(define (handle-message msg)
  (let ((kind (message-type-key msg)))
    (cond
      ((string=? kind "sys.tick.v1")
       ;; 定时自检是单向消息（无回复目标），处理后返回 #t
       #t)
      ((string=? kind "work.v1")
       (set! processed (+ processed 1))
       ;; 兼容 TELL 与 ASK：有回复目标时回复，无回复目标时 actor-reply 安全返回 #f
       (actor-reply (message "work.ack.v1" (string->utf8 (number->string processed))))
       #t)
      (else #f))))

(define (actor-stopped!)
  ;; 停止前取消未触发的定时器（此钩子在 Owner 线程上最多执行一次）
  (when heartbeat
    (actor-cancel heartbeat)))
```

> **注意**：`actor-started!` 在 `system.spawn(...)` 返回句柄**之前**执行完毕；如果 `actor-started!` 抛出异常，`spawn` 直接失败，不发布句柄，也不调用 `actor-stopped!`。

---

## 实例 4：挂载到现有 Akka Typed 系统 + 自定义预算与嵌套路径

如果你的业务已经运行着一个 Akka Typed `ActorSystem<?>`，不要再新建第二个系统，使用 `AkkaSchemeActorSystem.attach(...)` 挂载即可：

```java
import akka.actor.typed.ActorSystem;
import akka.actor.typed.javadsl.Behaviors;
import java.time.Duration;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SpawnOptions;
import parrot.lang.scheme.akka.runtime.AkkaSchemeActorSystem;
import parrot.lang.scheme.akka.runtime.RuntimeSettings;
import parrot.lang.scheme.akka.runtime.SchemeEngineBehavior;

ActorSystem<Void> existingAkka = ActorSystem.create(Behaviors.empty(), "prod-akka");

// 自定义全局运行时参数：邮箱 256、单次求值预算 200 万步、最大 50,000 个 Scheme Actor
RuntimeSettings settings = new RuntimeSettings(
        256,                       // mailboxCapacity (1..65536)
        2_000_000L,                // instructionBudget (1..1_000_000_000)
        Duration.ofSeconds(3),     // askTimeout
        Duration.ofSeconds(10),    // shutdownTimeout
        ResourceLimits.DEFAULT,    // VM 内存与分配额度（保持 DEFAULT 可享共享字节码缓存）
        50_000                     // maxActors (1..1_000_000)
);

try (AkkaSchemeActorSystem scheme = AkkaSchemeActorSystem.attach(existingAkka, settings)) {
    // spawnAt 支持嵌套路由路径（内部 Akka 信封名称自动隔离斜杠）
    ActorHandle handle = scheme.spawnAt(
            "/user/billing/invoice-worker",
            new SchemeEngineBehavior("invoice.ss", script, settings).withSystem(scheme),
            new SpawnOptions(512, SpawnOptions.Supervision.STOP, 5_000_000L));

    System.out.println("mounted at: " + handle.path());
} finally {
    // attach 模式下 scheme.close() 只关闭 Scheme Guardian，不会终止外部 existingAkka
    existingAkka.terminate();
}
```

---

## 实例 5：在 Scheme Handler 中读取消息元数据与链路追踪上下文

当请求携带 `TraceParent`（无论来自本地 Java 调用还是跨进程 Parrot Wire）进入 Scheme Handler 时，可以直接读取追踪身份与当前消息：

```java
TraceParent trace = new TraceParent("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7");
SchemeMessage msg = new SchemeMessage(
        "audit.check.v1",
        "payload".getBytes(StandardCharsets.UTF_8),
        Optional.of(trace));
```

Scheme 侧：

```scheme
(import (rnrs) (parrot actor))

(define (handle-message msg)
  ;; (current-message) 与入参 msg 指向同一条当前消息，适合在深层辅助函数中读取
  (let* ((tid (message-trace-id msg))       ;; 无追踪时返回 #f
         (sid (message-trace-span-id msg))  ;; 无追踪时返回 #f
         (summary (if tid
                      (string-append "trace=" tid ",span=" sid)
                      "trace=none")))
    (message "audit.ok.v1" (string->utf8 summary))))
```

---

## 实例 6：使用 `BuiltinCodecs` 编解码规范 Scheme Datum

当 Java 侧希望把结构化数据（列表、符号、精确整数）直接作为标准 Scheme datum 传递时，可以使用 `BuiltinCodecs`：

```java
import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.runtime.BuiltinCodecs;

// 编码：UTF-8 文本
SchemeMessage textMsg = BuiltinCodecs.text(new Value.Str("hello", false));
Value decodedText = BuiltinCodecs.textValue(textMsg); // 严格校验合法 UTF-8

// 编码：原始二进制
SchemeMessage rawMsg = BuiltinCodecs.raw(new Value.Bytes(new byte[]{1, 2, 3}, false));
Value decodedRaw = BuiltinCodecs.rawValue(rawMsg);

// 编码：规范 R6RS Datum（例如 '(add 10 32)），反序列化通过受限 R6RS Reader 校验单 datum 且拒绝尾随垃圾
SchemeMessage datumMsg = new SchemeMessage(
        BuiltinCodecs.DATUM, "(add 10 32)".getBytes(StandardCharsets.UTF_8));
Value datum = BuiltinCodecs.datumValue(datumMsg);
```

> 若你需要直接用纯 Java 编写轻量 Actor 与 Scheme Actor 混编（共用同一套 `SchemeActorSystem` 与 `ActorMailbox`），实现 `SchemeBehavior` 接口（`onStart` / `onMessage` / `onStop`）后同样可调用 `system.spawn(...)`。

---

## 实例 7：背压处理、运行指标监控与优雅排空（`drain`）

在生产流量下，合理处理邮箱满载（背压）与无损停机至关重要：

```java
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.runtime.RuntimeStats;

// 1. 监控单个 Actor 的实时运行快照（维度有界，无 payload 泄露）
RuntimeStats stats = system.runtimeStats(handle.path());
if (stats != null) {
    System.out.printf("path=%s state=%s queue=%d/%d accepted=%d completed=%d rejected=%d deadLettered=%d failed=%d%n",
            stats.path, stats.state, stats.mailboxSize, stats.mailboxCapacity,
            stats.accepted, stats.completed, stats.rejected, stats.deadLettered, stats.failed);
}

// 2. 识别 ASK 返回的运行时错误帧（如邮箱满载）
SchemeMessage reply = system.ask(handle, msg, Duration.ofSeconds(2))
        .toCompletableFuture().get(3, TimeUnit.SECONDS);
if ("err:scheme.actor#v1".equals(reply.typeKey())) {
    String errDetail = new String(reply.payload(), StandardCharsets.UTF_8);
    // 例如 "overloaded:mailbox full" 或 "cancelled:actor stopping"
    System.err.println("runtime error: " + errDetail);
}

// 3. 优雅排空：立即撤下路由拒收新请求，等待在途与已入队消息完成后关闭
system.drain(handle, Duration.ofSeconds(10))
        .toCompletableFuture().get(12, TimeUnit.SECONDS);
```

---

下一步：[04 场景篇（二）：在 Scheme 中调用与编排 Actor](04-scheme-calling-actors.md) — 深入 `(parrot actor)` 全部 23 个原语与多 Actor 协作模式。
