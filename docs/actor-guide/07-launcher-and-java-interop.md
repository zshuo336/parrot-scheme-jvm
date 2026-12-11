# 07 · 通用引导壳（零 Java 启动）与 Java ↔ Scheme 双向互调

本章解答初学者最常遇到的四个实战问题，并提供**全部可直接运行的配套示例**（见 [examples/actor/README.md](../../examples/actor/README.md)）：

1. 如何**不写一行 Java 代码**，直接启动 Actor 系统并运行纯 Scheme 应用？
2. 启动后如何在纯 Scheme 中动态拉起整棵 Scheme Actor 树？
3. 如何让 Scheme Actor 调用 **Java 写的 Actor**？
4. 如何实现 **Scheme Actor ↔ Java Actor 双向互调闭环**？

---

## 一、为什么采用引擎中性的通用引导壳（`actor-launcher`）？

在架构设计上，我们选择**通用引导壳（`actor-launcher` / `bin/parrot-scheme-actor`）**作为主启动方案，而不是在业务 Actor 的 `(parrot actor)` 中暴露任意 `actor-system-start` 原语：

- **零 Java 体验**：纯 Scheme 用户只需一条命令 `bin/parrot-scheme-actor --entry app.ss` 即可启动整套系统，无需建 Maven 工程或写 Java `main`。
- **引擎中性命名**：对外 CLI 与启动器 API 统一使用 `actor` 命名（当前默认后端为 Akka Typed，未来可平滑替换为 Apache Pekko 或其他 Actor 引擎，Scheme 业务代码无需改动）。
- **沙箱边界清晰**：JVM 宿主进程唯一持有 `ActorSystem`、端口、HOCON 配置、资源预算与优雅停机钩子（`SIGINT`/`SIGTERM` → `drain`），所有 Scheme Actor 均在受控沙箱内运行。
- **天然支持 Java 混编**：同一套 `SchemeActorLauncher` 既可作为命令行独立运行，也可在 Java 宿主中通过 `.javaActor(...)` 注册自定义 Java Actor，实现无缝双向互调。

> 前置准备：在 `parrot-scheme-jvm/` 根目录执行一次 `mvn package`，即可生成 `actor-launcher/target/` 与 `bin/parrot-scheme-actor` 所需的全部依赖。

---

## 二、场景 1：零 Java 启动纯 Scheme Actor 系统

配套可运行脚本：[examples/actor/pure-scheme-app.ss](../../examples/actor/pure-scheme-app.ss)

```scheme
(import (rnrs)
        (parrot actor))

(define worker #f)

(define (actor-started!)
  ;; 启动后由纯 Scheme 动态创建子 Actor
  (set! worker
    (actor-spawn "worker"
      "(import (rnrs) (parrot actor))
       (define (handle-message msg)
         (message \"bin:parrot.text#v1\"
           (string->utf8
             (string-append \"worker:\" (utf8->string (message-payload msg))))))")))

(define (handle-message msg)
  ;; 将收到的请求转发给子 Worker Actor，并直接返回其应答
  (actor-ask worker msg 3000))
```

### 运行方式

1. **单次请求验证（发送一条 `--ask` 消息，打印应答后自动 `drain` 退出）**：

```bash
bin/parrot-scheme-actor \
  --entry examples/actor/pure-scheme-app.ss \
  --ask "hello-parrot"
# 预期输出：worker:hello-parrot
```

2. **常驻服务模式（按 `Ctrl+C` 或收到 `SIGTERM` 自动执行优雅排空）**：

```bash
bin/parrot-scheme-actor \
  --entry examples/actor/pure-scheme-app.ss \
  --system my-app \
  --name app \
  --max-actors 4096 \
  --mailbox-capacity 1024 \
  --instruction-budget 10000000
```

### `bin/parrot-scheme-actor` 常用参数速查

| 参数 | 默认值 | 说明 |
|---|---|---|
| `--entry <file.ss>` | 必填 | 入口 Scheme Actor 脚本（也可直接作为位置参数传入） |
| `--system <name>` | `parrot-actor` | Actor 系统名称 |
| `--name <actor-name>` | `root` | 根 Scheme Actor 名称（路径为 `/user/<name>`） |
| `--config <file.conf>` | 无 | 可选 HOCON 配置文件，覆盖默认运行时配置 |
| `--max-actors <n>` | `4096` | 最大活跃 Scheme Actor 数量（支持至 `1000000`） |
| `--mailbox-capacity <n>` | `1024` | 单个 Actor 邮箱容量（`1..65536`） |
| `--instruction-budget <n>` | `10000000` | 单条消息指令预算 |
| `--shutdown-timeout-ms <ms>` | `5000` | 退出时优雅 `drain` 超时时间 |
| `--ask <text>` | 无 | 启动后向根 Actor 发送一条 `ask` 消息、打印结果并退出 |
| `--ask-type <type-key>` | `bin:parrot.text#v1` | `--ask` 使用的消息类型键 |
| `--ask-timeout-ms <ms>` | `5000` | `--ask` 超时时间 |

---

## 三、场景 2：Scheme 调用 Java 写的 Actor

当系统中已有用 Java 编写的 Actor（例如接入数据库、RPC、硬件 SDK 或现有业务服务）时，只需两步即可让 Scheme 透明调用它：

1. **Java 侧**：让 Java Actor 接收 `AkkaInbound`（处理 `AkkaInbound.Ask` / `AkkaInbound.Tell` / `AkkaInbound.Deliver`），并在启动时通过 `SchemeActorLauncher.Builder#javaActor("java-discount", behavior)` 注册到 `/user/java-discount`（或在运行时调用 `launched.registerJavaActor("/user/...", ref)`）。
2. **Scheme 侧**：直接用 `(actor-lookup "/user/java-discount")` 拿到句柄，再用 `(actor-ask ...)` 或 `(actor-tell ...)` 调用。

配套可运行脚本：[examples/actor/scheme-java-interop.ss](../../examples/actor/scheme-java-interop.ss)

```scheme
(import (rnrs)
        (parrot actor))

(define (handle-message msg)
  (let* ((discount (actor-lookup "/user/java-discount"))
         (res      (actor-ask discount msg 3000)))
    (message "bin:parrot.text#v1"
      (string->utf8
        (string-append "scheme[" (utf8->string (message-payload res)) "]")))))
```

---

## 四、场景 3：Scheme Actor ↔ Java Actor 双向互调闭环

在真实业务中，常见模式是**混合编排**：Java 接入层 Actor 调用 Scheme 规则/编排 Actor，而 Scheme Actor 又反过来调用 Java 领域服务 Actor：

```mermaid
sequenceDiagram
    participant Caller as 调用方
    participant JCoord as Java Coordinator Actor<br/>(/user/java-coord)
    participant SOrder as Scheme Order Actor<br/>(/user/scheme-order)
    participant JDisc as Java Discount Actor<br/>(/user/java-discount)

    Caller->>JCoord: ask("ORD-1001")
    JCoord->>SOrder: schemeSystem.ask(schemeOrder, "ORD-1001")
    SOrder->>JDisc: (actor-ask "/user/java-discount" msg 3000)
    JDisc-->>SOrder: "ORD-1001-10%"
    SOrder-->>JCoord: "scheme[ORD-1001-10%]"
    JCoord-->>Caller: "java-coord[scheme[ORD-1001-10%]]"
```

配套完整可运行 Java 代码：[examples/actor/JavaSchemeBidirectionalDemo.java](../../examples/actor/JavaSchemeBidirectionalDemo.java)

核心装配代码仅需 ~20 行：

```java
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
    System.out.println(utf8(reply)); // => java-coord[scheme[ORD-1001-10%]]
}
```

### 编译与运行命令

```bash
mkdir -p target/example-classes
javac --release 11 \
  -cp "actor-launcher/target/parrot-scheme-jvm-actor-launcher-0.2.8.jar:actor-launcher/target/lib/*" \
  -d target/example-classes \
  examples/actor/JavaSchemeBidirectionalDemo.java

java -cp "target/example-classes:actor-launcher/target/parrot-scheme-jvm-actor-launcher-0.2.8.jar:actor-launcher/target/lib/*" \
  JavaSchemeBidirectionalDemo
```

> 对应的自动化单元测试见 [SchemeActorLauncherTest.java](../../actor-launcher/src/test/java/parrot/lang/scheme/actor/launcher/SchemeActorLauncherTest.java)。

---

## 五、重要认知与工程组织规范（避免共享内存误解）

初学者在第一次使用 `bin/parrot-scheme-actor` 启动纯 Scheme 应用，并在 `app.ss` 中调用 `(actor-spawn "worker" ...)` 时，最容易掉进以下 **三个认知误区**：

| 常见误区 | 真实情况 | 正确做法 |
|---|---|---|
| **误区 1**："我把子 Actor 写在 `app.ss` 同一个文件里，能不能直接把父作用域的 `lambda` 传给 `actor-spawn`？" | **不能。** `actor-spawn` 接收的是源码字符串，子 Actor 会在**独立的 Scheme 运行时实例与独立的 Owner 线程**中求值，完全看不到父作用域的闭包或局部变量。 | 把每个 Actor 视作独立的微进程（Share-Nothing），只通过 `SchemeMessage` 传递数据。 |
| **误区 2**："我在顶层 `(define cache (make-eq-hashtable))`，父子 Actor 能不能一起读写？" | **不能。** 每个 Actor 拥有各自独立的 `userGlobals.local` 可变状态空间（底层仅共享只读 R6RS 标准库与字节码）。父子对同名变量的 `set!` 互不可见。 | 共享状态必须收口到专门的**状态 Actor** 或 **Java 存储 Actor** 中，通过 `actor-ask`/`actor-tell` 访问。 |
| **误区 3**："那子 Actor 代码只能写成一大段带转义双引号的字符串吗？太难维护了！" | **不需要！** Demo 中写成字符串只是为了单文件演示方便。真实工程应采用**「一 Actor 一文件」**，启动时读取 `.ss` 文件内容传给 `actor-spawn`。 | 按目录拆分独立 `.ss` 文件，由根 Actor 在 `actor-started!` 中读取并加载。 |

> 关于 Share-Nothing 隔离模型背后的线程安全、故障隔离、位置透明与 `CapabilityRegistry` 原理，详见 [第 1 章 · 第 7 节](01-architecture-and-principles.md#7-share-nothing-执行隔离模型为什么父子-scheme-actor-不能共享内存)。

### 5.1 推荐工程目录：「一 Actor 一文件」

真实项目建议将入口编排、各个业务 Actor 与公共纯函数库清晰分层：

```text
my-app/
├── app.ss                  # 根编排 Actor（由 bin/parrot-scheme-actor --entry app.ss 启动）
├── actors/
│   ├── order-worker.ss     # 订单处理 Actor（独立文件，无需任何字符串转义）
│   ├── pricing-worker.ss   # 计价 Actor
│   └── audit-worker.ss     # 审计日志 Actor
└── shared/
    └── protocol.ss         # 公共协议编解码与纯函数工具（只读代码复用，不含可变状态）
```

在 `app.ss` 中编写一个 4 行的 `read-file-utf8` 辅助函数，即可优雅加载所有子 Actor：

```scheme
(import (rnrs)
        (parrot actor))

(define order-worker #f)
(define audit-worker #f)

(define (read-file-utf8 path)
  (call-with-port
    (open-file-input-port path (file-options) (buffer-mode block) (native-transcoder))
    get-string-all))

(define (actor-started!)
  (set! order-worker (actor-spawn "order-worker" (read-file-utf8 "actors/order-worker.ss")))
  (set! audit-worker (actor-spawn "audit-worker" (read-file-utf8 "actors/audit-worker.ss"))))

(define (handle-message msg)
  ;; 异步记录审计日志，同步等待订单处理结果
  (actor-tell audit-worker msg)
  (actor-ask order-worker msg 3000))
```

### 5.2 多 Actor 需要「共享状态」时的两种标准架构模式

当多个 Scheme Actor 确实需要读写同一份共享数据时，**绝对不要试图绕过隔离去共享内存**，而应按并发规模选择以下两种标准模式：

```mermaid
flowchart TB
    W1["Scheme Worker 1"]
    W2["Scheme Worker 2"]
    W3["Scheme Worker N"]

    subgraph Mode1["模式 A：纯 Scheme 状态 Actor（中小并发 / 逻辑内聚）"]
        SStore["/user/session-store<br/>(Scheme Actor)<br/>单线程串行读写 hashtable<br/>天然无锁、零 Java 代码"]
    end

    subgraph Mode2["模式 B：Java 存储 Actor（高并发 / 外部 I/O）"]
        JStore["/user/java-store<br/>(Java Actor)<br/>封装 ConcurrentHashMap /<br/>Redis / JDBC 连接池"]
    end

    W1 & W2 & W3 -->|"actor-ask / actor-tell"| SStore
    W1 & W2 & W3 -->|"actor-ask / actor-tell"| JStore
```

| 选型维度 | 模式 A：纯 Scheme 状态 Actor | 模式 B：Java 存储 Actor（通过 `SchemeActorLauncher#javaActor` 注册） |
|---|---|---|
| **适用场景** | 会话状态机、内存计数器、规则表、轻量聚合缓存 | 极高并发共享缓存、数据库连接池、Redis/Kafka/RPC 外部 I/O |
| **并发安全** | 单 Owner 线程天然串行，零锁竞争 | 由 Java 侧并发容器或异步 I/O 保证 |
| **调用方式** | `(actor-ask (actor-lookup "/user/session-store") ...)` | `(actor-ask (actor-lookup "/user/java-store") ...)` |
| **代码形态** | 纯 `.ss` 零 Java | 少量 Java 适配器 + 纯 Scheme 业务编排 |

> **黄金法则**：**只读代码可以复用，可变状态严禁跨 Actor 共享；所有跨 Actor 的状态协作，一律收敛为显式的消息协议。**

---

## 六、章节关联导航

- 想了解底层线程模型、`PendingToken` 挂起恢复与 7.18 KB/Actor 内存优化 → [第 1 章：总体架构与核心原理](01-architecture-and-principles.md)
- 想了解 `BuiltinCodecs`、生命周期返回值语义、预算与错误码 → [第 2 章：方法论与最佳实践](02-methodology-and-best-practices.md)
- 想看更多在 Actor 内用 Scheme 处理消息的 7 个渐进示例 → [第 3 章：在 Actor 中用 Scheme 处理消息](03-scheme-in-actor-handlers.md)
- 想查 `(parrot actor)` 全部 23 个原语与父子监督树/定时器/Receptionist 编排 → [第 4 章：从 Scheme 调用与编排 Actor](04-scheme-calling-actors.md)
- 想进一步跨节点通过 Parrot 双向互调与动态部署 → [第 5 章：Parrot 跨节点双向互调与动态部署](05-parrot-bidirectional-and-deployment.md)
- 遇到问题快速排查 → [第 6 章：常见问题与排错指南](06-faq-and-troubleshooting.md)
