# 01 总体原理与架构设计

在开始写代码前，花 10 分钟理解这套架构的底层原理，可以帮你避开 90% 的并发、线程、生命周期和性能坑。

---

## 1. 为什么要把 Scheme 嵌入 Akka / Parrot？

在分布式 Actor 系统里，宿主框架（Rust Parrot + JVM Akka Typed）擅长高吞吐路由、网络协议、mTLS、背压与组件生命周期管理；但在业务规则编排、动态策略、工作流胶水等场景下，硬编码 Java/Scala/Rust 往往迭代重、隔离弱。

将自研 R6RS Scheme 解释器（`parrot-scheme-jvm`）嵌入 Akka / Parrot 带来四项核心收益：

1. **受控沙箱与硬预算**：每个 Scheme Actor 都可以配置精确的指令步数上限（`instructionBudget`，默认 1,000 万步）与 VM 内存分配配额（`ResourceLimits`），死循环或超大数组分配会在 VM 边界被干净终止，不会拖垮整个 JVM。
2. **显式能力模型（Capability），无任意反射**：Scheme 脚本默认不能任意调用 Java 反射、文件系统或网络；只能通过受控的 `(parrot actor)` 宿主原语操作由系统签发的句柄。
3. **显式异步挂起（`PendingToken`）**：Scheme 调用 `actor-ask`、`parrot-ask`、`actor-find` 时，解释器 Fiber 会把当前求值状态挂起并释放调度资源，等远端/下游回复到达后再恢复执行，**不会阻塞 Akka Dispatcher 线程**。
4. **极致轻量的常驻开销**：静态共享只读原语与字节码，配合 JDK 21 虚拟线程，单个空闲 Scheme Actor 仅占约 **7.18 KB 堆**，单机可同时驻留 **100 万个存活 Actor**。

---

## 2. 分层模块与单向依赖

整个系统严格划分为四层，依赖方向完全单向，保证每一层都可以独立演进与复用：

```mermaid
flowchart TB
    subgraph scheme_repo["parrot-scheme-jvm 仓库"]
        core["core (parrot-scheme-jvm)<br/>R6RS VM: Engine / Interaction / Fiber<br/>NativeLibrary / PendingToken / ResourceLimits"]
        api["akka-api (parrot-scheme-jvm-akka-api)<br/>Java 11 稳定接口<br/>SchemeActorSystem / ActorHandle / SchemeMessage<br/>SchemeBehavior / SpawnOptions / SchemeParrotPort"]
        runtime["akka-runtime (parrot-scheme-jvm-akka-runtime)<br/>Akka Typed 实现<br/>AkkaSchemeActorSystem / SchemeActorRuntime<br/>SchemeEngineBehavior / SchemeHostLibrary / CapabilityRegistry"]
    end
    subgraph parrot_repo["parrot 仓库 (interop/jvm)"]
        bridge["parrot-protocol-jvm<br/>BridgeActor / ParrotTransportExtension / AdminPort<br/>SchemePath / SchemeParrotPort / SchemeComponentSpi"]
    end

    api --> core
    runtime --> api
    runtime --> core
    bridge --> runtime
    bridge --> api
```

| 模块 | 职责 | 对使用者的意义 |
| --- | --- | --- |
| `core` | 纯 R6RS 解释器与 VM 扩展点 | 不含任何 Akka/Parrot 依赖，可独立用于脚本与 CLI |
| `akka-api` | 纯 Java 11 公共接口与值对象 | 业务代码只面对稳定 Java 接口，看不到 Scala 内部类 |
| `akka-runtime` | Akka Typed 运行时与 Scheme 行为包装 | 普通 Java/Akka 应用引入它即可运行 Scheme Actor |
| `parrot/interop/jvm` | Parrot Wire 1.0、AdminPort、Receptionist、CausalTrace 适配 | 需要与 Rust Parrot 节点双向互通或动态组件部署时启用 |

---

## 3. 核心执行模型：为什么需要 Owner 线程与有界邮箱？

初学最常问的问题是：**“Akka Actor 本身就有邮箱和串行保证，为什么 `SchemeActorRuntime` 还要再包一层有界 `ActorMailbox` 和 Owner 线程？”**

答案来自两个底层约束的碰撞：

1. **Scheme `Engine` 的单线程归属约束**：`Engine` 内部 `checkOwner()` 要求所有 VM 操作（求值、恢复、关闭）必须始终在同一个 `dispatcher` 线程上执行，且同一个 `Interaction` 不允许并发求值。
2. **Akka Dispatcher 的线程漂移与非阻塞要求**：Akka Typed 在处理连续消息时，消息 1 可能跑在 `dispatcher-worker-3`，消息 2 可能跑在 `dispatcher-worker-7`；而且绝不能在 Akka Dispatcher 线程里同步等待一个慢求值或 `PendingToken`。

因此运行时采用了 **“Akka 轻薄信封 + 有界 `ActorMailbox` + 每 Actor 专属 Owner 线程”** 的桥接设计：

```mermaid
sequenceDiagram
    participant Caller as 调用方 (Java / Akka / Parrot)
    participant Env as Akka 信封 Actor<br/>(跑在 Akka Dispatcher)
    participant MB as ActorMailbox<br/>(有界 FIFO)
    participant Owner as SchemeCallExecutor<br/>(专属 Owner 线程)
    participant VM as Scheme Engine / Interaction

    Caller->>Env: AkkaInbound.Ask(msg, replyTo)
    Env->>MB: runtime.offer(msg, replyTarget)
    Note over Env,MB: 非阻塞 O(1) 准入判断<br/>满载立刻返回 OVERLOADED
    Env-->>Env: 立即归还 Akka Dispatcher 线程
    MB->>Owner: processLoop() 取出下一条消息
    Owner->>VM: interaction.apply(handle-message, msg)
    VM-->>Owner: 返回 BehaviorDecision / 回复消息
    Owner->>Caller: replyTo.tell(reply)
```

关键特性：
- **Akka Dispatcher 永远不被阻塞**：信封 Actor 收到消息后只做快照状态校验与 `mailbox.offer(...)`，毫秒级返回；邮箱满时，ASK 立刻得到 `overloaded:mailbox full`，TELL 记入 `deadLettered` 指标。
- **严格的消息顺序与线程归属**：`onStart`、每一条 `onMessage` 和 `onStop` 都在该 Actor 唯一的 Owner 线程上串行执行。
- **JDK 21 自动切换虚拟线程**：`NamedOwnerThread.create` 通过反射探测 `Thread.ofVirtual()`。JDK 21+ 上每个 Actor 使用一条轻量虚拟线程，`mailbox.take()` 阻塞等待时自动卸载载体线程，**100 万个 Actor 仅占约 53 条平台线程**；JDK 11 自动回退为守护平台线程（代码保持 Java 11 字节码兼容）。

---

## 4. 异步调用原理：`PendingToken` 如何让 Scheme 无痛等待外部回复？

当 Scheme 代码里写下：

```scheme
(define reply (actor-ask peer (message "ping.v1" #vu8(1)) 2000))
```

底层发生了什么？

1. **发起异步操作**：`SchemeHostLibrary` 收到 `actor-ask` 调用，通过 `HostCallContext.pending(timeout, onCancel, onCleanup)` 申请一个带唯一身份（`engineId + fiberId + generation + operationSequence`）的 `PendingToken`，并调用 Akka `AskPattern`（或 `SchemeParrotPort.ask`）发出异步请求，返回 `HostOutcome.pending(token)`。
2. **Fiber 挂起**：`Engine.Fiber` 收到 `Pending` 后状态转为 `WAITING`，Owner 线程通过 `awaitCompletion()` 进入带超时的等待（在 JDK 21 虚拟线程上会释放载体 CPU 线程）。
3. **单一终态收敛**：无论下游先回复、还是超时先到、还是 Actor 被外部 `stop`/`cancel`，`PendingToken` 的原子状态机保证**只产生一次终态完成**（成功返回结果，或失败抛出可被 Scheme `guard` 捕获的 `host` 错误），迟到的回复会被安全忽略，底层取消回调会被自动调用。
4. **恢复求值**：Owner 线程被唤醒，把回复的 `SchemeMessage` 压回 Scheme 求值栈，继续执行 `define reply` 之后的逻辑。

---

## 5. 消息模型与 Capability 安全边界

### 5.1 显式二进制消息契约：`SchemeMessage`

跨 Scheme / Akka / Parrot 边界的每条消息都是不可变值对象 `SchemeMessage`：

- **`typeKey`**（非空 UTF-8 字符串，≤ **256 字节**，禁止空白和控制字符）：显式标识业务协议与版本，例如 `"order.add.v1"`、`"bin:parrot.text#v1"`。
- **`payload`**（`byte[]`，防御性拷贝，≤ **1 MiB**）：二进制消息体。
- **`traceParent`**（`Optional<TraceParent>`）：可选的 W3C/Parrot 因果追踪上下文（`traceId` + `spanId`）。

### 5.2 每 Actor 独立的句柄注册表：`CapabilityRegistry`

在 Scheme 中，Actor 句柄、消息对象和定时器取消句柄都是不透明的 `Value.HostReference`（`Value.HostType`），**永远不暴露底层 `ActorRef<?>` 或 `ActorSystem<?>`**。

每个 `SchemeEngineBehavior` 拥有独立的 `CapabilityRegistry`：
- 只有通过当前 Actor 自己的 `(actor-self)`、`(actor-spawn ...)`、`(actor-lookup ...)`、`(actor-find ...)`、`(parrot-lookup ...)` 签发的句柄，才允许被当前 Actor 使用。
- **跨 Actor 传递原始句柄、手写假值、对已 `actor-stop` 或已关闭 Actor 的退休句柄发起操作**，都会被明确拒绝并抛出 `capability` 错误。

---

## 6. 百万级常驻内存模型（T04 架构）

为了让数十万乃至百万级 Scheme Actor 轻量常驻，VM 采用 **三层只读共享 + 写时复制（COW）** 内存模型：

```text
┌────────────────────────────────────────────────────────────────┐
│  JVM 级静态只读层（全进程唯一一份，Cell.readOnly 防篡改）         │
│  • 全部 R6RS 原语 + 15 个 ControlProcedure + 48 个 bootstrap    │
│  • 动态 Fiber 路由的会话端口 / Records / command-line 入口       │
│  • 共享只读 NativeLibrary (parrot actor) 与 CompiledProgram 缓存 │
└────────────────────────────────────────────────────────────────┘
                              ▲ 只读查找（不复制）
┌────────────────────────────────────────────────────────────────┐
│  每 Actor 极薄覆盖层（~0.9 KB Scheme 运行时状态）                │
│  • userGlobals.local（仅存本 Actor define 或 set! 写时复制的槽位）│
│  • 懒初始化的 Ports.Session / Records.Registry / Debugger       │
│  • 独立的 CapabilityRegistry / ResourceBudget / ActorMailbox    │
└────────────────────────────────────────────────────────────────┘
```

- **绝对隔离**：两个 Actor 同时对同名全局变量（甚至对 `+`、`car` 等内置名）执行 `set!` 或 `define` 时，`Globals.writable` / `Globals.define` 只会在各自的 `local` 覆盖层创建新 `Cell`，绝不互相污染；非生成式 Record UID 与当前 I/O 端口也按 Fiber 严格隔离。
- **极致轻量**：100 万存活 Scheme Actor 实测空闲堆仅 **7.35 GB（7.18 KB/actor）**，其中 Scheme 运行时仅约 0.9 KB，其余主要为虚拟线程 `StackChunk`（~4.3 KB）和 Akka `ActorCell`（~1.8 KB）。详见 [T04 百万规模性能报告](../PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md)。

---

下一步：[02 整体使用方法论](02-methodology-and-best-practices.md) — 学习如何系统化设计、编码、调试和运维 Scheme Actor。
