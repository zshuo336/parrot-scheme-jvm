# 02 整体使用方法论

理解原理之后，本章总结出一套可直接落地的工程方法论：帮你决定什么时候用哪种集成模式、怎么设计 Scheme Actor 的协议与状态、如何处理错误与背压，以及上线前必须清楚的能力边界。

---

## 1. 三种接入模式怎么选？

| 接入模式 | 适用场景 | 宿主入口 | 依赖模块 |
| --- | --- | --- | --- |
| **模式 A：独立 Java/Akka 应用嵌入 Scheme Actor** | 只需本地 JVM Akka Typed 系统，用 Scheme 写规则/状态机/插件 | `AkkaSchemeActorSystem.create("name")` 或 `.attach(existingAkkaSystem)` | `core` + `akka-api` + `akka-runtime` |
| **模式 B：Scheme 主动编排本地多 Actor 协作** | 业务主流程由 Scheme 脚本驱动，动态 `spawn` 子 Actor、定时调度、Receptionist 发现与聚合 | 同模式 A，在 Scheme 中 `(import (rnrs) (parrot actor))` 组合原语 | `core` + `akka-api` + `akka-runtime` |
| **模式 C：Parrot 分布式跨语言网关集成** | 需要与 Rust Parrot 节点经 Wire 1.0 / mTLS 双向通信，或通过 AdminPort 动态部署/排空 Scheme 组件 | `SchemeEngineBehavior.withParrot(port, nodeId)` 或部署 `SchemeComponentSpi` | 以上 + `parrot/interop/jvm` |

> **最佳实践**：先用**模式 A/B** 在本地纯 JVM 单元测试里把 Scheme 行为与消息协议跑通，再无缝挂到**模式 C** 的 Parrot 网关上——Scheme 业务代码几乎不需要改动。

---

## 2. 设计一个 Scheme Actor 的五步法

### 第 1 步：先定消息协议（`typeKey` + 载荷格式）

在写第一行 Scheme 之前，先约定消息的 `typeKey` 和 `payload` 编解码方式：

- **命名建议**：`<领域>.<动作>.v<版本>` 或 `bin:<命名空间>.<类型>#v<版本>`（例如 `"order.add.v1"`、`"risk.score.reply.v1"`），注意 ≤ 256 字节、无空格和控制字符。
- **内置三种通用编解码器**（位于 `BuiltinCodecs`）：

| `typeKey` 常量 | 类型键字符串 | 适用场景 | Scheme 侧处理方式 |
| --- | --- | --- | --- |
| `BuiltinCodecs.RAW` | `"bin:parrot.raw#v1"` | 任意二进制字节（Protobuf / Bincode / 图片切片） | 直接操作 bytevector（`bytevector-u8-ref` 等） |
| `BuiltinCodecs.TEXT` | `"bin:parrot.text#v1"` | 严格合法的 UTF-8 文本 / JSON 字符串 | `(utf8->string (message-payload msg))` / `(string->utf8 text)` |
| `BuiltinCodecs.DATUM` | `"bin:parrot.datum#v1"` | 规范 R6RS S-expression 数据（列表、符号、数字、向量等） | Java 侧 `BuiltinCodecs.datum(val)` / `datumValue(msg)` 严格单 datum 往返校验 |
| 自定义业务 `typeKey` | 如 `"order.add.v1"` | 业务专用协议，区分消息路由分支 | 在 `handle-message` 中按 `(message-type-key msg)` 用 `cond` 分发，载荷常用 UTF-8 文本或自定义二进制 |

### 第 2 步：约定 Scheme 脚本骨架与三个生命周期绑定

`SchemeEngineBehavior` 识别以下三个顶层过程绑定：

| 顶层过程名 | 是否必需 | 调用时机 | 典型用途 |
| --- | --- | --- | --- |
| `(define (handle-message msg) ...)` | **必需** | 每收到一条入站消息时 | 路由分发、更新 Actor 私有状态、调用下游 Actor、返回回复 |
| `(define (actor-started!) ...)` | 可选 | Actor 启动完成、对外发布句柄**之前** | 初始化状态、`(actor-register ...)` 注册服务、启动首次心跳定时器 |
| `(define (actor-stopped!) ...)` | 可选 | Actor 停止或排空收尾时（最多执行一次） | 释放业务状态、取消自定义定时器、发送最后通知 |

> **关键规则**：
> - 脚本第一行通常写 `(import (rnrs) (parrot actor))`（若只需基础语法与 Actor 原语，至少写 `(import (parrot actor))`；引入 `(rnrs)` 可获得 `cond`、`string=?`、`utf8->string`、`guard` 等完整标准库）。
> - 如果 `actor-started!` 抛错或未定义合法过程 `handle-message`，`spawn` 会立刻失败并抛出 `SUPERVISION` 错误，**不会对外发布半初始化的 Actor 句柄，也不占用容量额度**。

### 第 3 步：明确 `handle-message` 的返回值与 `actor-reply` 语义

这是初学者最容易混淆的地方，务必牢记这 4 种返回/回复规则：

| `handle-message` 的做法 | 含义 | 适用场景 |
| --- | --- | --- |
| 直接返回一个 `(message type-key payload)` | 等价于 `BehaviorDecision.reply(msg)`，自动回复给 ASK 调用方 | **推荐用于 ASK 请求-回复**（简洁清晰，如 `orders.ss`） |
| 在函数体中显式调用 `(actor-reply (message ...))` 后返回 `#t` | 手动回复调用方，再继续后续收尾工作（如打点、发 `actor-tell`） | 需要“先回复再做旁路动作”，或同一 handler 同时兼容 TELL 与 ASK 时 |
| 返回 `#t`（或任意非 `#f` 非消息的值） | 等价于 `BehaviorDecision.same()`，表示消息已处理完毕，无隐式回复 | 处理单向 `tell` / `deliver` 通知，或已调用过 `actor-reply` |
| 返回 `#f` | 等价于 `BehaviorDecision.unhandled()`，表示无法识别该消息类型 | `cond` 的 `(else #f)` 分支 |

> **重要避坑**：
> 1. **不要同时调用 `(actor-reply msg)` 又返回 `msg`**！同一个 ASK 只能回复一次，重复回复会触发断言错误并终止 Actor。如果显式调用了 `(actor-reply ...)`，最后请返回 `#t`。
> 2. 当入站消息是单向 `tell`（没有回复目标）时：
>    - 显式调用 `(actor-reply ...)` 会安全返回 **`#f`**，**不会**导致 Actor 崩溃；
>    - 但若直接把 `(message ...)` 作为 `handle-message` 的返回值返回给一个无回复目标的 `tell`，运行时会因 `message has no reply target` 报 `ASSERTION` 错误并停止该 Actor。因此**兼容 TELL 和 ASK 的 handler 建议用 `(actor-reply ...)` + `#t`**。

### 第 4 步：合理配置资源边界与超时

不要用“无限制”参数跑生产脚本，利用运行时提供的四道防线：

| 配置项 | 所在类 | 默认值 | 允许范围 | 作用 |
| --- | --- | --- | --- | --- |
| `mailboxCapacity` | `RuntimeSettings` / `SpawnOptions` | `1024` | `1 .. 65,536` | 有界邮箱深度；满载时 ASK 返回 `overloaded`，TELL 进 `deadLettered` |
| `instructionBudget` | `RuntimeSettings` / `SpawnOptions` | `10,000,000` | `1 .. 1,000,000,000` | 单次求值最大字节码指令步数，防止死循环卡死 |
| `resourceLimits` | `RuntimeSettings` | `ResourceLimits.DEFAULT` | 自定义内存/分配额度 | 限制单个 Actor 的 VM 分配量与源码规模 |
| `maxActors` | `RuntimeSettings` | `4096` | `1 .. 1,000,000` | 系统最大存活 Actor 容量，超限时拒绝 `spawn` 返回 `RESOURCE` |
| `askTimeout` / `shutdownTimeout` | `RuntimeSettings` | `5s` / `10s` | 正数 `Duration` | 默认询问与关闭等待超时 |

> **性能提示**：如果同一份 Scheme 源码要实例化成千上万个 Actor，保持 `ResourceLimits.DEFAULT` 会自动命中 `SchemeEngineBehavior` 的只读 `CompiledProgram` 字节码缓存，单 Actor 堆占用仅约 **7.2 KB**；使用自定义 `ResourceLimits` 时会自动回退为按 Actor 独立编译以执行精确编译期配额检查。

### 第 5 步：设计优雅退场（`drain`）与错误处理

- **优雅下线优先用 `drain(handle, timeout)` 而非直接 `stop(handle)`**：
  - `drain` 会立刻撤下路由（新请求立刻被拒，返回 `ACTOR_NOT_FOUND` 或拒绝准入），等待当前在途 handler 和邮箱里已准入的消息全部处理完毕后再关闭 Actor；
  - 若在 `timeout` 内未能排空，返回 `TIMEOUT` 错误并在后台异步关闭运行时，避免句柄与路由残留。
- **在 Scheme 中用 R6RS `guard` 处理可预期故障**：
  - 下游 `actor-ask` 超时、目标不存在或网络断开会作为 R6RS 条件异常抛回 Scheme；
  - **如果 `handle-message` 不捕获异常**，异常会冒泡出 VM，触发 `STOP` 监督策略——该 Actor 会标记为 `FAILED`、向当前调用方返回失败、执行清理并永久退休；
  - **如果用 `guard` 捕获异常**，Actor 可以记录降级响应并保持存活，继续处理下一条消息！

---

## 3. 10 种标准错误码速查（`SchemeActorError.Code`）

Java API、Scheme 边界和 Parrot Wire 错误帧共享同一套稳定的错误词汇表：

| 枚举名 | `wireName` | 常见触发场景 | 建议处理方式 |
| --- | --- | --- | --- |
| `ASSERTION` | `assertion` | 重复注册同名路径、重复 `drain`、向无回复目标的 `tell` 返回回复消息 | 修复调用逻辑，不可重试 |
| `CODEC` | `codec` | 非法 UTF-8、未知 `typeKey`、非法 datum 载荷、超限载荷 | 检查编解码协议与载荷边界 |
| `ACTOR_NOT_FOUND` | `actor-not-found` | 目标路径不存在、已被 `stop` 或正在 `drain` | 重新 `lookup`/`find` 或降级 |
| `OVERLOADED` | `overloaded` | 目标 Actor 有界邮箱已满（背压生效） | 退避重试或限流，可重试 |
| `TIMEOUT` | `timeout` | `actor-ask` / `parrot-ask` / `drain` 超时 | 结合业务幂等性决定是否重试 |
| `CANCELLED` | `cancelled` | Actor 正在停止、系统已关闭、请求被取消 | 停止重试，清理上下文 |
| `RESOURCE` | `resource` | 超出 `maxActors` 容量、指令预算耗尽、VM 分配超额 | 检查死循环或调大预算/扩容 |
| `SUPERVISION` | `supervision` | `onStart` 失败、`handle-message` 未捕获异常、重复 `start` | 查看 cause 日志定位脚本错误 |
| `TRANSPORT` | `transport` | 远端 Parrot 连接断开、未配置注册传输通道 | 等待 `ParrotTransportExtension` 自动重连后重试 |
| `CAPABILITY` | `capability` | 使用了外来 Actor 的句柄、已退休句柄或伪造句柄 | 仅使用当前 Actor 自己获取的活句柄 |

---

## 4. 必须知晓的当前能力边界

1. **监督策略仅支持 `STOP`**：`SpawnOptions` 构造时若传入 `RESUME`、`RESTART` 或 `ESCALATE` 会直接抛出 `IllegalArgumentException`（不会静默退化）。需要自愈重启时，请在父 Actor 或外部管理层显式重建。
2. **所有 Scheme 时间参数均为精确整数毫秒**：`actor-ask`、`actor-schedule`、`actor-find`、`parrot-ask`、`parrot-deliver` 的超时/延迟参数都必须是 `1 .. 2147483647` 的精确整数毫秒，传小数或 `<= 0` 会抛 `host-argument` 错误。
3. **父子生命周期绑定**：在 Scheme 中通过 `actor-spawn` 创建的子 Actor 由父 Actor 跟踪，父 Actor 关闭时会自动停止其所有自有子 Actor。
4. **单 Actor 内严格串行**：同一时刻一个 Actor 只执行一条消息；若 `handle-message` 里执行耗时的同步计算，会拉长该 Actor 自身邮箱的排队延迟（但不会阻塞其他 Actor 或 Akka Dispatcher）。

---

下一步：[03 场景篇（一）：在 Actor 中使用 Scheme 处理消息](03-scheme-in-actor-handlers.md) — 用 7 个循序渐进的完整实例掌握 Java/Akka 宿主侧接入。
