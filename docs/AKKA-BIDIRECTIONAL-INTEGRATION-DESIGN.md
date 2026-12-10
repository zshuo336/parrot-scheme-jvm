# parrot-scheme-jvm 与 Akka Typed 双向集成设计

静态 SVG 图位于 `docs/design-diagrams`，每个 Mermaid 源码块旁都保留可编辑的 `.mmd` 文件。以下各节的 Mermaid 源码来自同一设计文档，已由 Mermaid 11 解析并由 mermaid-cli 渲染为 SVG 和 PNG。

## 1. 目标和当前基线

目标是让 `parrot-scheme-jvm` 同时具备以下能力。

1. Scheme 程序可以访问 Parrot JVM 网关中的 Akka ActorSystem、ActorRef、Scheduler、Receptionist 和 Parrot 路由。
2. Scheme 程序可以创建、发送、询问、订阅和停止受其生命周期管理的 Akka actor。
3. 一个 Akka actor 的消息处理逻辑可以由 Scheme 程序实现，且保留 Akka 的 mailbox、监督、停止和路由语义。
4. Scheme 和 Akka 之间可以双向传递消息、回复、超时、取消、追踪上下文和错误。

仓库现有实现提供了几个重要扩展点。

| 现有能力 | 位置 | 集成含义 |
| --- | --- | --- |
| Scheme 解释器、`Engine`、`Interaction`、`Fiber` | `parrot-scheme-jvm/core` | 每个 Scheme actor 使用独立的受控 VM 会话 |
| `NativeLibrary`、`HostCallContext`、`PendingToken` | `parrot-scheme-jvm/core` | 将 Akka ask、定时器和回调暴露为受控异步宿主函数 |
| `Value.HostType`、`Value.HostReference` | `parrot-scheme-jvm/core` | 以不透明 capability 句柄暴露 ActorRef 和运行时对象 |
| `BridgeActor` | `parrot/interop/jvm` | Parrot Wire 请求到本地 Akka actor 的 ASK、TELL 和路径解析 |
| `ParrotTransportExtension` | `parrot/interop/jvm` | Wire 1.0、握手、TLS、重连、注册和远端投递 |
| `ComponentSpi`、`AdminPort` | `parrot/interop/jvm` | 动态部署、准备就绪、排空和停止 |
| `ReceptionistBridge` | `parrot/interop/jvm` | Akka Receptionist 和 Parrot 注册事件的双向映射 |
| `CausalTrace` | `parrot/interop/jvm` | ASK、TELL 和 actor receive 的因果追踪 |

`Engine` 要求所有 VM 操作在其所属 dispatcher 线程执行，且 `Interaction` 不允许并发求值。Akka actor 的连续消息可能由不同线程执行，因此不能直接在 Akka receive 回调里调用 `Engine.evaluate`。本方案用每个 Scheme actor 一个有界 mailbox 和一个单线程 VM 执行器解决这个边界。

## 2. 总体架构

```mermaid
flowchart LR
    P[Parrot Rust actor system]
    W[Parrot Wire 1.0]
    T[ParrotTransportExtension]
    B[BridgeActor]
    A[Akka Typed ActorSystem]
    S[Scheme Actor Runtime]
    E[Scheme Engine / Interaction]
    H[Capability Host Libraries]
    R[Scheme source and libraries]
    D[AdminPort and ComponentSpi]
    Q[ReceptionistBridge]
    O[CausalTrace and metrics]

    P <--> W <--> T
    T <--> B
    B <--> A
    A <--> S
    S --> E
    E --> H
    R --> E
    D --> S
    Q <--> A
    O -.-> T
    O -.-> B
    O -.-> S
```

集成分为三层。

* `parrot-scheme-jvm-core` 只负责 Scheme 语言和宿主扩展契约。它不依赖 Akka 或 Parrot。
* `parrot-scheme-jvm-akka` 负责 Akka Typed 的本地 API、Scheme actor runtime、编解码和生命周期。
* `parrot-scheme-jvm-parrot` 负责 Parrot 路径、Wire、Receptionist、Admin 和 CausalTrace 的适配。它可以放在 `parrot/interop/jvm` 工程中，以复用现有 Scala 实现，也可以作为单独 JVM artifact 发布。

```mermaid
flowchart TB
    subgraph scheme_repo["parrot-scheme-jvm"]
      core["core<br/>Engine Interaction Fiber NativeLibrary"]
      akka_api["akka-api<br/>Java stable API and handles"]
      akka_runtime["akka-runtime<br/>SchemeActorRuntime and codec"]
    end
    subgraph parrot_repo["parrot"]
      protocol["parrot-protocol-jvm<br/>BridgeActor Wire Transport"]
      scheme_parrot["scheme-parrot-interop<br/>path receptionist tracing deployment"]
    end
    app["Application or Parrot JVM gateway"]

    akka_api --> core
    akka_runtime --> akka_api
    akka_runtime --> core
    scheme_parrot --> akka_runtime
    scheme_parrot --> protocol
    app --> scheme_parrot
```

依赖方向必须保持单向。`core` 不引入 Akka。通用 Akka 适配器不引用 Parrot Wire。Parrot 适配器依赖通用 Akka 适配器和已有 `parrot-protocol-jvm`。这样普通 Java 应用可以使用 Scheme actor，而 Parrot 网关可以按需启用双向集成。

## 3. 模块和职责

### 3.1 `parrot-scheme-jvm-akka-api`

该模块使用 Java 11 编译，公开稳定接口，避免业务代码直接依赖 Scala case class。建议包名为 `parrot.lang.scheme.akka`。

核心类型如下。

```java
public interface SchemeActorSystem extends AutoCloseable {
    ActorHandle spawn(String name, SchemeBehavior behavior, SpawnOptions options);
    Optional<ActorHandle> lookup(String path);
    void tell(ActorHandle target, SchemeMessage message);
    CompletionStage<SchemeMessage> ask(ActorHandle target, SchemeMessage message,
                                       Duration timeout);
    Cancellable scheduleOnce(Duration delay, ActorHandle target, SchemeMessage message);
    ReceptionHandle register(String key, ActorHandle target);
    CompletionStage<List<ActorHandle>> find(String key, Duration timeout);
    ActorSystem<?> akkaSystem();
    @Override void close();
}

public interface ActorHandle {
    String path();
    String systemName();
    boolean local();
}

public record SchemeMessage(String typeKey, byte[] payload,
                            Optional<TraceParent> traceParent) {
    public SchemeMessage {
        Objects.requireNonNull(typeKey);
        payload = payload.clone();
        traceParent = traceParent == null ? Optional.empty() : traceParent;
    }
}

public interface SchemeBehavior {
    CompletionStage<Void> onStart(ActorContext context);
    CompletionStage<BehaviorDecision> onMessage(ActorContext context,
                                                 SchemeMessage message);
    CompletionStage<Void> onStop(ActorContext context);
}
```

实际公开 API 应尽量使用 `ActorHandle` 和 `SchemeMessage`。`ActorSystem<?>`、`ActorRef<?>`、`Scheduler` 只通过受信任的 Java 侧工厂取得，不能直接作为 Scheme 值出现。

### 3.2 `parrot-scheme-jvm-akka-runtime`

该模块实现以下组件。

| 类 | 责任 |
| --- | --- |
| `SchemeActorSystemImpl` | 绑定一个 Akka `ActorSystem<?>`，创建本地 actor 和 scheduler |
| `SchemeActorRuntime` | 单个 Scheme actor 的 mailbox、VM owner thread、状态和停止流程 |
| `SchemeActorBehavior` | 把 `Behavior[Any]` 包装成消息转发和信号处理行为 |
| `SchemeHostLibrary` | 注册 `(akka ...)` 和 `(parrot ...)` 的 native bindings |
| `AkkaCapabilityRegistry` | 维护 `Value.HostType`、句柄、所有权和租约 |
| `SchemeMessageCodec` | Scheme Value、bytevector 和二进制协议之间的显式转换 |
| `AskOperation` | Akka ask 与 `PendingToken` 的一次性完成、超时和取消 |
| `ActorSupervisor` | restart、resume、stop、escalate 策略和失败报告 |
| `RuntimeMetrics` | mailbox、执行、ask、错误和资源计量 |

### 3.3 `scheme-parrot-interop`

该模块放在 `parrot/interop/jvm` 的 Scala 源集或独立 artifact 中，包含以下适配。

* `ParrotSchemeGateway` 将 Scheme actor route 注册到 `AdminV2Executor.ComponentRoutes`。
* `ParrotSchemeBridge` 将 Scheme 的 remote tell 和 ask 转换为 `BridgeActor.Tell` 和 `BridgeActor.Ask`。
* `ParrotSchemeReplySink` 将 `REPLY` 和 `REPLY_ERR` 转成 Scheme 的 `PendingToken` 完成。
* `ParrotSchemeReceptionist` 复用 `ReceptionistBridge` 的 listing diff 和远端路径格式。
* `ParrotSchemeTrace` 复用 `CausalTrace.Parent`，在 VM callback 进入和离开时建立 OpenTelemetry scope。
* `ParrotSchemeAdmin` 将 Scheme actor 的 deploy、drain、stop 和 status 纳入 `AdminPort`。

## 4. 运行时对象模型

### 4.1 句柄和 capability

Scheme 只能持有不透明的 host reference。建议注册以下类型。

```java
public final class AkkaCapabilityRegistry {
    public static final Value.HostType<ActorHandle> ACTOR =
        new Value.HostType<>("akka.actor", ActorHandle.class);
    public static final Value.HostType<SchemeActorSystem> SYSTEM =
        new Value.HostType<>("akka.system", SchemeActorSystem.class);
    public static final Value.HostType<Cancellable> CANCELLABLE =
        new Value.HostType<>("akka.cancellable", Cancellable.class);
    public static final Value.HostType<InvocationContext> CONTEXT =
        new Value.HostType<>("akka.context", InvocationContext.class);
}
```

句柄表需要记录拥有者 actor、创建代数、是否本地、是否允许发送和是否已经退休。actor stop 或组件 drain 时，先撤销句柄，再停止底层 actor，防止旧 Scheme 代码继续向已退休对象发送消息。

### 4.2 消息模型

```text
MessageEnvelope {
  protocolVersion: 1
  correlationId: u64
  actorPath: bounded UTF-8 string
  typeKey: bounded ASCII or UTF-8 key
  payload: bounded bytes
  replyMode: none | tell-completion | ask
  deadlineNanos: monotonic deadline
  traceParent: optional 25-byte Parrot prefix
  schemaVersion: optional integer
}
```

`typeKey` 是路由和编解码的身份。payload 采用显式 bytevector 或注册的 codec。不能把任意 Java 对象通过 `Value.fromJava` 隐式传入，因为当前 `Value.fromJava` 只接受受支持的标量类型。

推荐的 Scheme 表示如下。

```scheme
(record-type message
  (fields (immutable type-key)
          (immutable payload)
          (immutable correlation-id)
          (immutable reply-to)))
```

### 4.3 事件循环和线程归属

```mermaid
flowchart LR
    M[Akka mailbox callback] --> Q[Bounded Scheme mailbox]
    Q --> X[Single Scheme executor]
    X --> I[Engine Interaction]
    I --> P{Fiber state}
    P -->|READY| X
    P -->|WAITING| K[PendingToken and async operation]
    K --> C[completion signal]
    C --> X
    P -->|SUCCEEDED| R[reply or next mailbox message]
    P -->|FAILED| F[supervision decision]
```

执行规则如下。

1. Akka receive 回调只做 envelope 校验、trace 捕获和 mailbox 入队，不执行 Scheme。
2. `SchemeActorRuntime` 创建一个专属单线程 executor。第一次调用 `Engine`、创建 `Interaction` 和所有后续 pump 都在该线程执行。
3. 同一个 Scheme actor 同时只允许一个 active fiber。下一个消息留在 runtime mailbox 中。
4. Scheme 调用 `(akka-ask ...)` 时，native function 在 `HostCallContext.pending` 中注册 `PendingToken`，并立即返回 `HostOutcome.pending`。
5. Akka future、定时器或 Parrot reply 完成时，只调用 `PendingToken.succeed` 或 `fail`。该调用可以发生在任意线程，真正的资源回收和 VM 恢复仍由 owner thread 执行。
6. `WAITING` fiber 结束后，runtime executor 继续 pump，得到回复或监督结果。
7. actor 停止时先禁止新入队，再取消 pending operations，关闭 interaction 和 engine，最后完成 Akka `PostStop`。

## 5. Scheme API 设计

建议按能力划分库，而不是把所有 Java 方法暴露成反射调用。

### 5.1 核心 Akka 库

库名可以是 `(akka actor)`。

| Scheme binding | 语义 |
| --- | --- |
| `(actor-self)` | 返回当前 actor handle |
| `(actor-path actor)` | 读取稳定路径字符串 |
| `(actor-spawn name source)` | 在当前 runtime 中创建受管理子 actor，`source` 是包含 `handle-message` 的 Scheme 源码字符串 |
| `(actor-tell actor msg)` | 无等待发送，返回 unspecified |
| `(actor-ask actor msg timeout-ms)` | 返回 pending 消息；超时产生 Scheme host-timeout |
| `(actor-reply msg)` | 回复当前 ask；当前消息没有回复地址时返回 `#f`，actor 继续运行 |
| `(actor-stop actor)` | 只允许停止本 runtime 拥有的 actor |
| `(actor-schedule delay-ms actor msg)` | 使用当前 system scheduler |
| `(actor-cancel cancellable)` | 取消已注册 timer |
| `(actor-register key actor)` | 注册 Receptionist service key |
| `(actor-find key timeout-ms)` | 查找本地或协议层可见的 actor |
| `(current-message)` | 读取当前消息 envelope |
| `(message key payload)` | 构造 `type-key + bytevector` 消息 |
| `(message-type-key msg)`、`(message-payload msg)` | 读取消息内容 |

消息参数统一使用 `(message "type#v1" #vu8(...))` 形式，而不是把 type key 和 payload 拆成两个位置参数。

### 5.2 Parrot 库

库名可以是 `(parrot actor)`。

| Scheme binding | 语义 |
| --- | --- |
| `(parrot-tell path msg)` | 发送到 `parrot://...`、本地 `/user/...` 路径或容器/子 actor 路径 |
| `(parrot-ask path msg timeout-ms)` | 本地经 BridgeActor ASK，远程经注册连接的 Wire ASK |
| `(parrot-deliver path msg timeout-ms)` | 需要完成回执的发送；本地是 BridgeActor Deliver，远程是带 `TELL_ACK` 的 Wire TELL |
| `(parrot-lookup path)` | 返回本地 handle 或 `RemoteActorHandle`，不存在的本地路径不会伪造句柄 |

`(parrot actor)` 是一个导出上述两个库的超集。Scheme 源码必须显式 `(import (parrot actor))`，native library 不会自动注入顶层环境。

订阅 Receptionist 事件流目前在宿主侧通过 `SchemeParrotPort.subscribe(key)` 得到 `Flow.Publisher<ReceptionEvent>`。Scheme 绑定层的订阅回调属于后续增强，本文不把它算作已交付能力。

### 5.3 消息处理脚本

推荐脚本结构如下。`handle-message` 是固定入口。返回值 `#t` 表示继续运行，`#f` 表示未处理，消息对象表示回复当前 ASK。`actor-reply` 和 `actor-started!`、`actor-stopped!` 是可选过程，分别用于显式回复、启动初始化和停止清理。

```scheme
(import (parrot actor))

(define total 0)

(define (handle-message msg)
  (cond
    ((string=? (message-type-key msg) "order.add.v1")
     (set! total (+ total (payload->integer (message-payload msg))))
     (message "order.total.v1" (integer->payload total)))
    ((string=? (message-type-key msg) "order.snapshot.v1")
     (message "order.total.v1" (integer->payload total)))
    (else #f)))
```

运行时在启动阶段执行源码并校验 `handle-message` 是过程。每次消息到达时，runtime 将消息 capability 作为参数执行该过程。`total` 保存在同一个 `Interaction` 中，因此多个消息之间持续存在。`payload->integer` 和 `integer->payload` 是业务提供的编解码过程，可直接使用内置 raw、text、datum codec，也可以由业务 artifact 注册其他 codec。

### 5.4 Scheme 创建 Akka actor

```scheme
(import (parrot actor))

(define worker
  (actor-spawn
    "worker"
    (string-append
      "(import (parrot actor))\n"
      "(define (handle-message msg)\n"
      "  (if (string=? (message-type-key msg) \"echo.v1\")\n"
      "      (message \"echoed.v1\" (message-payload msg))\n"
      "      #f))\n")))

(actor-tell worker (message "echo.v1" (string->utf8 "hello")))
```

`actor-spawn` 的第二个参数是包含 `handle-message` 的完整 Scheme 源码字符串，返回的 actor 由当前 runtime 管理。当前 `SpawnOptions` 默认 mailbox 容量 1024、指令预算 10,000,000，监督策略只支持 STOP，其他策略在构造时被拒绝。

## 6. Akka Typed 适配实现

### 6.1 Scheme actor 的 Behavior

适配器应该使用 `Behavior[Any]`，因为 Wire 和动态 Scheme message 的类型 key 在编译期未知。内部仍然保持 `BridgeAsk`、`BridgeTell` 等已有类型的身份。

```scala
def schemeBehavior(spec: SchemeActorSpec): Behavior[Any] =
  Behaviors.setup { ctx =>
    val runtime = SchemeActorRuntime.create(
      actorSystem = ctx.system,
      actorContext = ctx,
      spec = spec,
      traceTarget = ctx.self.path.toString
    )

    Behaviors.receive[Any] { (_, message) =>
      runtime.offer(AkkaInbound.fromAkka(message)) match {
        case Accepted => Behaviors.same
        case Rejected(reason) =>
          SchemeActorRuntime.reportAdmissionFailure(message, reason)
          Behaviors.same
      }
    }.receiveSignal {
      case (_, PostStop) =>
        runtime.stop().toScala.foreach(_ => ())(ctx.executionContext)
        Behaviors.same
    }
  }
```

`runtime.offer` 绝不能阻塞 Akka dispatcher。队列满时，ASK 返回 `Overloaded`，TELL 记录受控 dead letter，内部创建的子 actor 按配置执行 `stop` 或 `escalate`。

### 6.2 Akka ask 和 `PendingToken`

```java
final class AskOperation implements AutoCloseable {
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ActorRef<Object> target;
    private final Cancellable timeout;
    private final PendingToken token;

    static HostOutcome start(HostCallContext context,
                             ActorRef<Object> target,
                             Object request,
                             Duration timeout,
                             ActorSystem<?> system) {
        AskOperation[] holder = new AskOperation[1];
        CompletionStage<Object> result = AskPattern.ask(
            target,
            replyTo -> new SchemeAsk(request, replyTo),
            timeout,
            system.scheduler());
        PendingToken token = context.pending(timeout, () -> {
            AskOperation op = holder[0];
            if (op != null) op.cancelUnderlying();
        }, () -> {});
        result.whenComplete((value, error) -> {
            if (error == null) token.succeed(List.of(SchemeMessageCodec.toValue(value)));
            else token.fail(SchemeErrors.fromThrowable(error, context.source));
        });
        holder[0] = new AskOperation(token, target, result);
        return HostOutcome.pending(token);
    }

    @Override public void close() { cancelUnderlying(); }
}
```

真实实现中应把 timer、ask future 和 cancellation handle 封装到同一个 resource。`PendingToken` 只有一次终态，late completion 必须被拒绝并计数。

### 6.3 不同消息形态的映射

| 输入 | Scheme runtime 输入 | 处理方式 |
| --- | --- | --- |
| 普通 Akka domain message | `SchemeMessage` | 由注册 codec 转换，未知类型进入 unknown handler |
| `BridgeActor.BridgeAsk` | `SchemeMessage`，带 reply capability | 完成时发送 `BridgeReplyOk` 或 `BridgeReplyErr` |
| `BridgeActor.BridgeTell` | `SchemeMessage`，无 reply | 处理成功后按 Wire capability 发送 completion |
| `BridgeActor.BridgeDeliver` | `SchemeMessage`，要求 delivery completion | 成功发送 `BridgeCompleted` |
| `PostStop` | runtime stop signal | 取消 pending、释放句柄和 engine |
| `Terminated` | lifecycle signal | 由 supervisor 转换为 Scheme condition |

## 7. Parrot 双向数据流

### 7.1 Scheme 发消息到本地 Akka actor

```mermaid
sequenceDiagram
    participant S as Scheme code
    participant R as SchemeActorRuntime
    participant A as Akka ActorRef
    participant T as Target actor
    participant P as PendingToken

    S->>R: (actor-ask ref msg timeout-ms)
    R->>A: AskPattern.ask
    A->>T: SchemeAsk
    T-->>A: reply message
    A-->>R: CompletionStage
    R->>P: succeed(values)
    P-->>R: owner thread wake
    R->>S: resume Fiber
    S-->>R: result or error
```

### 7.2 Scheme 发消息到 Parrot actor

```mermaid
sequenceDiagram
    participant S as Scheme actor
    participant R as SchemeActorRuntime
    participant B as BridgeActor
    participant T as ParrotTransportExtension
    participant P as Parrot actor system

    S->>R: (parrot-ask path msg timeout-ms)
    R->>T: route outbound request or local bridge
    alt local JVM route
        T->>B: BridgeActor.Ask
        B->>B: resolve actor path
    else remote Parrot route
        T->>P: Wire ASK with correlation id
    end
    P-->>T: REPLY or REPLY_ERR
    T-->>R: complete PendingToken
    R-->>S: resume Scheme Fiber
```

### 7.3 Akka actor 收到 Scheme 处理的消息

```mermaid
sequenceDiagram
    participant W as Wire or Akka mailbox
    participant A as Scheme Behavior of Any
    participant Q as Runtime mailbox
    participant E as Engine Interaction
    participant H as Scheme host library
    participant R as reply ActorRef

    W->>A: BridgeAsk or domain message
    A->>Q: offer envelope and trace parent
    Q->>E: invoke handle-message(msg)
    E->>H: message-type-key, message-payload
    E->>E: run Scheme body
    alt handler replies
        E->>H: return message or actor-reply
        H->>R: BridgeReplyOk or domain reply
    else handler fails
        E->>A: failure classification
        A->>A: STOP and retire route
    end
```

### 7.4 Parrot 路径和本地路径

```mermaid
flowchart LR
    X[parrot://node/jvm/user/orders] --> P{route parser}
    P -->|local JVM path| L[ComponentRoutes or targets]
    P -->|remote Parrot path| N[Wire connection]
    L --> A["ActorRef of Any"]
    N --> R[Parrot actor endpoint]
    A --> S[SchemeActorRuntime]
```

现有 `BridgeActor` 适合处理本地 Akka actor path。远端路径由 `ParrotTransportExtension` 的注册连接和 Wire correlation id 处理。Scheme adapter 不应自行复制 Wire 编解码，而应调用已有 transport API。

## 8. Actor 生命周期和监督

### 8.1 状态机

```mermaid
stateDiagram-v2
    [*] --> Creating
    Creating --> Starting: actor spawned
    Starting --> Running: script initialized and ready
    Starting --> Failed: compile or init error
    Running --> Busy: message accepted
    Busy --> Waiting: async ask or timer
    Waiting --> Busy: pending completed
    Busy --> Running: handler returned
    Busy --> Restarting: restart policy
    Busy --> Stopping: stop policy
    Waiting --> Stopping: canceled by lifecycle
    Restarting --> Starting: new Engine session
    Running --> Draining: component drain
    Draining --> Stopping: pending empty or deadline
    Draining --> Aborted: deadline exceeded
    Stopping --> Stopped: PostStop completed
    Failed --> Stopped
    Aborted --> Stopped
```

### 8.2 监督策略

Scheme handler 的失败按错误代码分类。

| 错误 | 默认策略 | 说明 |
| --- | --- | --- |
| `assertion`、`unbound`、`arity` | `stop` | 脚本逻辑或部署错误 |
| `host-timeout` | `resume` | 单次外部调用超时，actor 状态可继续 |
| `overloaded` | `resume` | 调用方应看到有界容量失败 |
| `codec` | `resume` 或 `stop` | 由 actor 配置决定 |
| `resource`、`cancelled` | `stop` | 防止耗尽后继续运行 |
| 未知 Java `Throwable` | `restart` 或 `escalate` | 记录受限诊断，不输出 payload |

重启必须创建新的 `Engine` 和 `Interaction`，重新执行初始化。是否保留 durable state 由 Parrot 业务层决定，不能隐含地复用旧 Scheme heap。

### 8.3 部署和排空

复用 `ComponentSpi.parrotDrain`、`AdminPort` 和已有 route registry。

1. `Deploy` 先创建 classloader 和 Scheme actor runtime。
2. 运行脚本初始化和 readiness barrier。
3. readiness 成功后才调用 `ComponentRoutes.publish`。
4. `Drain` 从 route registry 摘除新请求，保留旧 mailbox。
5. runtime 等待 mailbox 和 pending operation 排空。
6. deadline 到期时取消 pending 并产生 `aborted` 状态。
7. `Stop` 关闭 runtime、actor subtree、classloader 和句柄。

## 9. 编解码和协议契约

### 9.1 Codec Registry

```java
public interface SchemeCodec<T> {
    String typeKey();
    Class<T> javaType();
    Value decode(byte[] payload, Source.Span source);
    byte[] encode(Value value, Source.Span source);
}

public interface CodecRegistry {
    Optional<SchemeCodec<?>> find(String typeKey);
    void register(SchemeCodec<?> codec);
}
```

建议首批 codec 如下。

* `bin:parrot.raw#v1`，无转换的 bytevector。
* `bin:parrot.text#v1`，严格 UTF-8。
* `bin:parrot.sexp#v1`，受资源限制的 canonical Scheme datum。
* 业务 protobuf 或 bincode codec，由业务 artifact 显式注册。

`BridgeActor` 已采用 `typeKey` 和 `Array[Byte]`。适配器应保持这个契约，避免把 Scheme 内部对象跨进程序列化。

### 9.2 请求和回复错误

错误结构建议统一为以下字段。

```text
SchemeActorError {
  code: assertion | codec | actor-not-found | overloaded | timeout |
        cancelled | resource | supervision | transport
  detail: bounded human-readable text
  source: file, line, column, byteOffset
  actorPath: bounded path
  correlationId: optional u64
  retryable: boolean
}
```

Wire `REPLY_ERR` 使用现有 `WireFrame.ErrCode`。Scheme `Source.Error` 的源码 span 只保留在 JVM 本地日志和诊断中，远端 detail 经过截断和脱敏。

## 10. Parrot 现有组件的接入点

| 现有组件 | 接入方式 |
| --- | --- |
| `BridgeActor` | Scheme `parrot-ask`、`parrot-tell` 的本地路由和请求 correlation |
| `ParrotTransportExtension` | 远端注册、Wire 读写、TLS、重连和 delivery completion |
| `ComponentSpi` | 让 Scheme actor artifact 作为 JVM component 被 AdminPort 加载 |
| `AdminPort` | deploy、drain、stop、status、实例上限和 classloader 关闭 |
| `ComponentRoutes` | 发布和摘除 `/user/...` 的 Scheme actor 路径 |
| `ReceptionistBridge` | `(actor-register)`、`(actor-find)` 和 Parrot 注册事件 |
| `CausalTrace` | 将 `TraceParent` 写入 `BridgeAsk`、`BridgeTell` 和 Wire prefix |
| `GatewayAskBudget` | 限制远端 ASK 数量和字节预算 |
| `GatewayMetrics` | 复用连接、请求、回复和错误计数 |

Parrot 侧的实际类型是 `ParrotSchemePort`（`parrot.protocol.jvm`），它在每个 ActorSystem 中通过 `SchemeGatewayBridge` 扩展保存 port 和本地 node id。组件由 AdminPort 反射实例化，没有构造参数，所以它从扩展读取这两项：

```scala
val port = new ParrotSchemePort(ctx.system, bridge, Some(ext), nodeId)
SchemeGatewayBridge(ctx.system).configure(port, nodeId)
```

部署 `SchemeComponentSpi` 后，AdminPort 的 `/user/<component>` 路由直接由 Scheme runtime 的 mailbox 处理。`SchemeComponentSpi` 只做三件事：把 `BridgeAsk`/`BridgeTell`/`BridgeDeliver` 转成 `AkkaInbound`、把完成结果翻回 `BridgeReply`、在 `PostStop`/`parrotDrain` 关闭 runtime。它不会绕过 owner thread 直接调用 `Engine`。

关闭顺序是 `port.close()` 先停止本地订阅发布者，再 `ext.shutdown()` 停止连接，最后 `system.terminate()`。反向顺序会让关闭中的组件收到无法完成的 ASK。

现有 `BridgeActor.StopAkka` 对外仍返回 `StopUnsupported`。Scheme 的 `(actor-stop)` 应只面向 runtime 自己拥有的 actor，并通过父级 supervisor 或 `AdminPort` 完成停止。这样不会把外部任意停止能力误加到 Parrot 路由协议。

## 11. 配置和资源限制

建议配置项如下。

```hocon
parrot.scheme.akka {
  enabled = true
  script-root = "./scheme"
  default-handler = "dispatch"
  mailbox-capacity = 1024
  max-payload-bytes = 1048576
  max-type-key-bytes = 256
  ask-timeout = 5s
  shutdown-timeout = 10s
  max-actors = 4096
  max-engines = 4096
  engine-instruction-budget = 10000000
  engine-resource-budget = 64MiB
  allow-reflection = false
  allow-filesystem = false
  allowed-codecs = ["bin:parrot.raw#v1", "bin:parrot.sexp#v1"]
}
```

每个 runtime 使用独立 `ResourceLimits`。队列、payload、type key、pending ask、脚本源码和编译单元都要在入队或编译前计费。runtime 不应依赖 JVM heap 作为唯一隔离手段。

## 12. 安全和类加载

* Scheme 只能使用注册的 native library，禁止通过字符串加载任意 Java class。
* Akka 和 Parrot 对象通过 capability handle 暴露，Scheme 不能读取对象内部字段。
* 部署 artifact 使用现有 child-first loader 规则。Akka、Scala、Parrot protocol、JDK 和 Scheme API 使用网关父加载器，业务脚本和业务 codec 使用子加载器。
* artifact 的 codec、type key、脚本 hash、版本和权限在 deploy 时校验并记录。
* 本地 actor 和远端 actor 的 handle 分开标记。远端 handle 只能执行协议允许的 ASK、TELL 和查询。
* TLS、peer identity、Wire handshake 和 trace capability 继续由 `ParrotTransportExtension` 负责。
* 诊断不得记录完整 payload、Scheme heap 或凭证。错误 detail 采用固定长度和 UTF-8 截断。

## 13. 关键流程

### 13.1 启动流程

```mermaid
flowchart TD
    A[读取配置和 artifact manifest] --> B[创建 ActorSystem binding]
    B --> C[创建 CodecRegistry and capability registry]
    C --> D[建立 SchemeActorRuntime]
    D --> E[Engine load libraries]
    E --> F[Interaction evaluate init]
    F --> G{readiness succeeded?}
    G -->|yes| H[publish ComponentRoutes]
    G -->|no| I[close Engine and classloader]
    H --> J[accept mailbox messages]
```

### 13.2 消息流程

```mermaid
flowchart TD
    A[Akka or Wire message] --> B[validate path type key payload]
    B -->|invalid| C[reply codec or dialect error]
    B -->|valid| D[attach trace parent]
    D --> E{mailbox capacity}
    E -->|full| F[reply overloaded or dead letter]
    E -->|available| G[enqueue]
    G --> H[pump Interaction]
    H --> I{Fiber state}
    I -->|WAITING| J[register completion callback]
    J --> H
    I -->|SUCCEEDED| K[send reply and release envelope]
    I -->|FAILED| L[classify and supervise]
    L --> M[resume, restart, stop or escalate]
```

### 13.3 停止流程

```mermaid
sequenceDiagram
    participant Admin as AdminPort
    participant Route as ComponentRoutes
    participant Runtime as SchemeActorRuntime
    participant Engine as Engine
    participant Akka as Actor subtree
    participant Loader as URLClassLoader

    Admin->>Route: remove route
    Route-->>Admin: new requests rejected
    Admin->>Runtime: drain deadline
    Runtime->>Runtime: stop accepting new mailbox entries
    Runtime->>Engine: cancel pending fibers
    Runtime->>Akka: stop owned children
    Runtime->>Engine: close Interaction and Engine
    Runtime->>Loader: close classloader
    Runtime-->>Admin: drained or aborted
```

## 14. Maven 和工程改造

### 14.1 Scheme 工程

根 `pom.xml` 增加两个可选模块。

```xml
<module>akka-api</module>
<module>akka-runtime</module>
```

`akka-api` 只依赖 `core` 和 `akka-actor-typed_2.13`。`akka-runtime` 依赖 `akka-api`、`core`、`akka-actor-typed_2.13`、`akka-actor-testkit-typed_2.13`（测试范围）和统一版本的 Scala library。Akka 版本必须由父 POM 统一管理，避免业务应用传入不同 Akka patch 版造成 `ActorRef` 二进制不兼容。

### 14.2 Parrot 工程

`interop/jvm/pom.xml` 增加 `parrot-scheme-jvm-akka` 依赖，并增加 `parrot.protocol.jvm.scheme` 包。该 artifact 继续复用现有 Akka 2.6.20、Scala 2.13 和 Java 21 构建约束。

建议将可复用 Java API放在 Scheme 仓库，将 `BridgeActor` 和 `ParrotTransportExtension` 的 Scala glue 放在 Parrot 仓库。两边通过 `SchemeParrotPort` 接口通信，避免 Scheme 仓库引用 Parrot 的内部 Scala 类型。

```java
public interface SchemeParrotPort {
    CompletionStage<SchemeMessage> ask(String path, SchemeMessage message,
                                       Duration timeout, Optional<TraceParent> trace);
    CompletionStage<Void> tell(String path, SchemeMessage message,
                               Optional<TraceParent> trace);
    CompletionStage<Void> deliver(String path, SchemeMessage message,
                                  Duration timeout, Optional<TraceParent> trace);
    Flow.Publisher<ReceptionEvent> subscribe(String key);
}
```

## 15. 测试和验收

### 15.1 单元测试

* `SchemeMessageCodec` 对空 payload、最大 payload、非法 UTF-8、未知 type key 和 canonical S-expression 做边界测试。
* capability registry 验证错误类型句柄、跨 actor 使用、退休后的句柄和重复 stop。
* `PendingToken` 验证成功、失败、超时、取消、late completion 和资源只关闭一次。
* runtime 验证不同 Akka dispatcher 线程连续投递时仍由同一 Engine owner thread 执行。
* supervision 验证 resume、restart、stop 和 escalate 的状态转移。

### 15.2 Akka TestKit 测试

* Scheme actor 回复 Akka typed ask。
* Scheme actor 向 Java actor tell 和 ask。
* Scheme actor 创建子 actor，并在父 actor停止时自动回收。
* mailbox 满时 ASK 得到 `Overloaded`，TELL 产生受控 dead letter。
* pending ask 超时、取消和 actor stop 不产生悬挂 future。
* Scheduler timer 在 actor drain 后取消。
* Receptionist 注册、快照、增量变化和注销。

### 15.3 Parrot 互操作测试

复用现有 `interop/jvm/src/test/scala/parrot/protocol/jvm` 测试基础设施。

* Rust Parrot actor ASK Scheme actor，检查 `REPLY`、`REPLY_ERR`、correlation id 和 payload。
* Rust Parrot actor TELL Scheme actor，检查 delivery completion capability。
* Scheme actor ASK Rust actor，检查 Wire timeout、connection loss 和 reconnect。
* `BridgeActor` 路径解析、动态 child route 和 actor-not-found。
* `CausalTrace.Parent` 在 Wire prefix、BridgeAsk 和 Scheme handler 中保持一致。
* Admin deploy、drain、stop、status 和 classloader close。
* TLS peer identity、最大 frame、最大 payload 和管理命令 admission。

### 15.4 压力和故障测试

* 1、16、256、4096 个 Scheme actor 的 mailbox 和 ask 延迟。
* 单个恶意脚本的 instruction、heap、payload、pending 和编译单元上限。
* actor handler 进入无限循环、频繁 restart、重复 reply 和 late completion。
* Parrot 连接断开、重连期间的 pending ask 和 delivery receipt。
* JDK 11 Scheme SDK 与 JDK 21 Parrot gateway 的跨版本运行。

验收条件应至少包括以下结果。

1. 所有 Scheme VM 操作只在 owner thread 执行。
2. 任意 pending operation 最终只产生一次终态，并释放一次资源。
3. Akka mailbox 不被 Scheme 执行阻塞。
4. 本地 Akka、Parrot Wire 和 Receptionist 的路径和 correlation 语义一致。
5. actor drain 后不再接收新 route 请求，旧请求在 deadline 内得到确定结果。
6. 现有 `parrot/interop/jvm` 测试和 `parrot-scheme-jvm` R6RS 测试全部通过。

## 16. 监控和运维

建议指标名称保持 Parrot JVM 现有命名风格。

| 指标 | 维度 |
| --- | --- |
| `scheme_actor_mailbox_depth` | actor path |
| `scheme_actor_mailbox_rejected_total` | actor path, reason |
| `scheme_actor_handler_duration` | actor path, outcome |
| `scheme_actor_fiber_waiting` | actor path |
| `scheme_actor_ask_inflight` | actor path, local or remote |
| `scheme_actor_ask_timeout_total` | actor path, type key |
| `scheme_actor_restart_total` | actor path, error code |
| `scheme_actor_resource_rejection_total` | actor path, resource |
| `scheme_parrot_wire_pending` | node, path |
| `scheme_parrot_codec_error_total` | type key |

日志至少带有 actor path、component version、type key、correlation id、trace id、Scheme source name 和错误 code。payload 和完整 Scheme value 不进入默认日志。

## 17. 分阶段实施计划

### 阶段一，通用 Akka 能力

新增 `akka-api` 和 `akka-runtime`，实现 capability、message codec、Scheme actor runtime、本地 tell、ask、reply、timer 和 supervision。完成 Akka TestKit 验收。

### 阶段二，Scheme actor 作为 JVM component

实现 `ComponentSpi` 适配器、readiness、route publish、drain、stop 和 classloader 生命周期。让 `AdminPort` 可以部署 Scheme actor artifact。

### 阶段三，Parrot 双向桥

实现 `SchemeParrotPort`、BridgeActor route、ParrotTransportExtension outbound delivery、Wire reply sink 和 CausalTrace 传播。完成 Rust-JVM 双向互操作测试。

### 阶段四，Receptionist 和运维能力

接入 `ReceptionistBridge`、metrics、status、诊断、限流和故障注入。重连、TLS 身份校验、持续负载准入和故障矩阵已在第 19 节记录。多小时资源曲线与跨进程 trace 属于后续增强。

### 阶段五，SDK 和兼容性

将 API、runtime、Parrot adapter、示例脚本和 Maven BOM 纳入 SDK。补充 Java 11 消费方、Parrot Java 21 网关和 JDK 21 运行测试。发布时固定 Akka、Scala、Scheme 和 Wire protocol 版本矩阵。

## 18. 关键设计决策

* VM 与 Akka 之间使用单 actor 单 owner thread，避免违反 `Engine` 的线程归属约束。
* 当前版本以每 actor 一个 owner 执行器作为隔离边界。JDK 21 及以上使用虚拟线程作为 owner，JDK 11 通过运行时探测回退到平台线程，Java 11 字节码不引用虚拟线程 API。虚拟线程把停放等待的线程成本降到接近零，实测 1 万个 Scheme actor 只占 25 条平台线程。
* 虚拟线程并未降低每个 actor 的 VM 内存成本。实测每个注入 Scheme 行为的 actor 约占 170 KB 堆内存，5000 个约 839 MB，1 万个约 1.8 GB。5 万个在 6 GB 堆下停在老年代和元空间饱和，当前瓶颈已经转移到每 actor 独立的 Engine 与 Interaction。
* mailbox 循环必须在该 actor 的 owner 线程上阻塞等待，不能占用 `ForkJoinPool.commonPool`。公共池线程被 mailbox 的 `take()` 阻塞会让池耗尽，造成其他 actor 无法获得空闲 worker。
* 以 typed capability handle 替代 Scheme 直接反射 Java 对象，保证 API 可审计和可限权。
* 使用显式 `typeKey + byte[]` 消息边界，兼容现有 BridgeActor 和 Wire 1.0。
* 将异步 Akka 和 Parrot 调用映射到 `PendingToken`，保证超时、取消和 late completion 的一致性。
* 保留 Akka Typed 的 mailbox 和 supervision，把 Scheme 只作为 actor 的行为实现。
* 让 Parrot 适配器复用现有 BridgeActor、ParrotTransportExtension、AdminPort、ReceptionistBridge 和 CausalTrace，不在 Scheme 仓库复制协议实现。
* 只允许 runtime 拥有的 actor 执行 stop，远端路由遵循现有 `StopUnsupported` 语义。

## 19. 已落地实现与验证边界

本节记录当前分支的真实状态，便于区分已交付能力和计划项。

### 19.1 已落地

两个独立仓库分支：`parrot-scheme-jvm` 的 `codex/scheme-akka-bidirectional`，`parrot` 的 `codex/parrot-scheme-akka-interop`。

| 能力 | 实现位置 |
| --- | --- |
| Java 11 stable API、消息和 capability | `akka-api/src/main/java/parrot/lang/scheme/akka` |
| owner thread、mailbox、生命周期 | `akka-runtime/.../SchemeActorRuntime.java`、`SchemeCallExecutor.java` |
| Akka Typed envelope、Receptionist、scheduler | `AkkaSchemeActorSystem.java`、`AkkaInbound.java` |
| Scheme native bindings | `SchemeHostLibrary.java`、`SchemeEngineBehavior.java` |
| 路径分类与本地/远程路由 | `parrot/interop/jvm/.../SchemePath.scala`、`SchemeParrotPort.scala` |
| Wire 出站 ASK/TELL 回执 | `RegisteredDelivery.scala`、`ParrotTransportExtension.scala` |
| AdminPort 组件部署 | `SchemeComponentSpi.scala`、`SchemeGatewayBridge.scala` |
| 每个 actor 的 capability 所有权 | `CapabilityRegistry.java`、`SchemeEngineBehavior.java` |
| actor 容量与 VM 资源额度 | `RuntimeSettings.java`、`AkkaSchemeActorSystem.java` |
| 受控排空与在途 handler 等待 | `SchemeActorRuntime.java`、`SchemeActorSystem.java` |
| Scheme 侧 trace 读取 | `SchemeHostLibrary.java` 的 `message-trace-id`、`message-trace-span-id` |

组件内 Scheme actor 的注册路径就是 AdminPort 发布的 `/user/<component>` 路由，Akka envelope 使用独立的内部名字。嵌套子 actor 路径（例如 `/user/service/worker`）不会把斜杠混入 Akka actor 名字。

### 19.2 测试证据

`parrot-scheme-jvm` 全量 `mvn test` 通过：core 1308 项，akka-api 6 项，akka-runtime 48 项，cli 67 项，合计 1429 项，BUILD SUCCESS。该结果在 JDK 21 虚拟线程 owner 下取得，JDK 11 示例在同一候选上输出 `total=42`。

`parrot/interop/jvm` 相关套件 50 项通过：`SchemeInteropSpec` 13 项、`SchemeWireSpec` 6 项、`SchemePathSpec` 2 项、`RegisteredDeliverySpec` 4 项、`BridgeAdminV2Spec` 24 项。

本轮补强的边界测试如下。`SchemeMessageBoundaryTest` 3 项固定消息大小、type key 和 trace 身份的精确边界。`BuiltinCodecBoundaryTest` 5 项固定 raw bytevector、UTF-8、未知 type key、canonical datum 和尾随数据行为。`CapabilityLifecycleTest` 4 项验证每 actor 独立的所有权，外来句柄、手写假句柄、registry 关闭和子 actor 退休都会失败。`SchemeResourceLimitTest` 5 项验证 actor 容量、失败启动不占额度、满载 TELL 进入 dead letter、ASK 返回 overloaded，以及 VM 分配额度与消息上限。`AkkaMailboxContractTest` 5 项验证阻塞 handler 不占用 Akka dispatcher、mailbox 循环停在 owner 线程而不占公共池、定时器随 actor 取消、Receptionist 注销和重复 stop 只执行一次 `onStop`。`SchemeDrainContractTest` 3 项验证排空期间新请求被拒绝、队列内工作完成、超时返回 TIMEOUT 且运行时退休。`SchemeActorScaleTest` 1 项验证 1、16、256 个 actor 的独立 mailbox。

Parrot 端新增的动态子路径、trace 身份对照、Receptionist 注销、drain 后再次 ASK 得到 `ActorNotFound`、断线时 ASK 与 delivery 只得到 `ConnectionLost`、断线后立即拒绝、ASK 超时后迟到回复不改变终态，均已纳入上述 50 项。

关键覆盖点：同一条消息的所有回调在同一 owner thread；启动失败不发布句柄，handler 失败后路径退休且 `onStop` 只执行一次；父 actor 停止回收自有子 actor；mailbox 满时 ask/deliver 返回 overloaded；handler 失败或 stop 会释放排队回复和 executor；scheduler 触发与取消；Receptionist 注册、查找和 `Flow.Publisher` 事件流；trace parent 到达 handler；重复 start 被拒绝；远程 ASK 的 `/reply` correlation 与 trace 前缀；远程 TELL 带 `TELL_ACK`；`REPLY_ERR` 映射；TELL completion 与 ASK reply 的帧类型互不混用；不存在的本地路径不会被伪造成远程句柄；组件 deliver 完成回执。

故障补充测试 `AkkaSchemeFaultTest` 6 项通过：ASK 超时后停止、退休句柄拒绝发送并从 runtime 快照异步移除、并发 ASK 每个只完成一次且回复归属唯一、无限 Scheme 循环由 instruction budget 终止、delivery receipt 恰好完成一次、持续 ASK 负载下每条请求都被准入。

持续负载测试发现并修复了一个真实缺陷。`SchemeActorRuntime.offer` 原先连续三次读取 volatile 状态字段来判断准入，生命周期迁移期间可能读到不一致的组合，把仍在运行的 actor 判为停止，返回 `cancelled:actor stopping`。修复改为一次快照判定。修复前两万条 ASK 负载下多次出现单条误拒，修复后连续 20 轮两万条消息全部通过，`akka-runtime` 新增回归测试 `sustainedAskLoadAdmitsEveryRequest`。

排空测试也暴露了一处超时收尾缺陷。drain 超时原先仍在 `whenComplete` 回调里继续等待卡住的 handler，导致 runtime 和 route 残留。现在成功路径停止 actor，超时路径异步关闭 runtime，并新增 `a timed-out drain must not leave a live runtime behind` 断言。

线程规模探针还发现 mailbox 循环原先通过 `CompletableFuture.runAsync` 运行，会在公共 `ForkJoinPool` 上永久阻塞一条线程。300 个 actor 时出现 300 条 owner 线程加 263 条公共池停放线程，只有 263 个 actor 完成。改为在 owner executor 上执行 mailbox 循环后，公共池阻塞消失，300、500、1000、2000、4000 个 actor 均全部完成，线程组只剩 owner 线程和 17 条 Akka、JVM 基础线程。

owner executor 现在优先创建虚拟线程。对比探针在相同的 `Condition.await` 停放路径下测得，2000 条平台线程占 65 MB 堆和 201 MB RSS，2000 条虚拟线程只占 10 MB 堆和 48 MB RSS。1 万条虚拟线程占 252 MB 堆和 352 MB RSS。`Object.wait`、`Condition.await` 与 `Thread.sleep` 在 JDK 21 都会卸载虚拟线程，只有持锁执行 CPU 代码会占用载体线程，`jdk.tracePinnedThreads` 没有报告 pin。

真实 Scheme actor 探针使用 `-Xmx4g`，1 万个 actor 全部完成，平台线程为 25，峰值线程为 25，堆占用约 1.85 GB。5000 个 actor 全部完成，堆占用约 1.07 GB。1 万个已经接近 4 GB 堆的可用上限，说明线程不再是大规模 actor 的主要限制，每个 actor 的 Engine 与 Interaction 内存才是。

本地负载探针 `SchemeAkkaLoadProbe` 在 Apple M2、8 核、macOS 14.6.1、OpenJDK 21 上测量。参数为 64 字节 payload、64 个并发 ASK、2 万条消息。五轮吞吐为 32037、33752、28829、30809、32313 条每秒，p50 为 1.05 至 1.18 毫秒，p95 为 3.35 至 4.68 毫秒，p99 为 5.2 至 13.41 毫秒。该数据仅描述这一台机器、这一消息形态下的本地 Akka 边界，不能外推为网络调用或生产容量。

本轮新增 `SchemeFanOutProbe`，在同一台机器、64 字节 payload、64 并发窗口和每种 3000 条消息下测量 actor 群体。1 个 actor 为 9683 条每秒，p50 3.32 毫秒。16 个 actor 为 12564 条每秒，p50 1.0 毫秒。256 个 actor 为 31379 条每秒，p50 1.57 毫秒，p99 2.59 毫秒。三种规模都保持独立 mailbox。

真实 Rust 进程端到端测试通过。测试 `real_rust_process_deploys_and_calls_a_scheme_component` 由独立 Rust 进程启动生产 `ProcessGatewayFactory` 网关，经 Wire 路径部署 Scheme 组件，Rust 侧 ASK 得到 Scheme 回复，TELL/Deliver 完成回执，组件状态为 `running`，`stop_gateway` 正常停止。该测试也覆盖了 Rust `ComponentSpec.config` 以 TOML 编码传入 Scheme 源码的路径。

真实 mTLS 链路由测试 `real_rust_mtls_gateway_deploys_and_calls_a_scheme_component` 覆盖。Rust 对端使用 CA 签发的证书作为管理员与调用方，JVM 网关以 `scheme-mtls` 身份注册并完成 Scheme 组件的部署、ASK、Deliver 和停止。同一测试把网关节点改为 `other-identity` 而证书 CN 仍为 `scheme-mtls`，部署被拒绝，证明证书身份校验实际生效。网关子进程通过 `with_jvm_environment` 接收 TLS 材料路径，通过 `with_node_id` 固定节点身份，证书 CN 必须与该身份一致。

断线恢复由 `SchemeWireSpec` 的 `the Scheme port recovers remote ASK after the peer connection is replaced` 覆盖。对端关闭第一条已握手的连接后，`ParrotTransportExtension` 的单一 owned reconnect chain 重新拨号并完成新握手，`ParrotSchemePort` 在替换后的连接上再次发出 ASK 并收到关联回复。

`parrot/interop/jvm` 全量测试还有 12 个失败，原因统一是 Git submodule `docs` 未检出：`../../docs/vectors/*` 缺失。匿名克隆该私有 submodule 失败，这些失败没有涉及本轮代码路径。

### 19.3 尚未验证

1 万个空载 Scheme actor 已完成，5 万个在 6 GB 堆下因老年代与元空间饱和未完成。并发活跃负载未覆盖到 1 万规模。多小时资源耗尽压测尚未验证。TLS 已由单次真实进程测试覆盖，包括证书身份不匹配被拒绝的负例。断线重连已由真实 Netty 连接替换测试覆盖，断线时 pending ASK 与 delivery 的终态也已在 Scheme 端口层验证。TLS 证书与 CRL 热轮换、长时间连接保持和长稳资源曲线仍属于独立工作项。跨独立 OS 进程的 trace 连续性只覆盖到真实 Wire 与 Scheme handler 的身份对照，未接入外部 collector 验证。
