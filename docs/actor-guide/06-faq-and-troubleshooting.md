# 06 常见问题与避坑指南

本章汇总初学者在实际开发和调试 Scheme × Akka/Parrot 时最容易踩到的 12 个问题与直接解法，并给出整合后 `parrot-scheme-jvm/docs/` 的完整文档地图。

---

## 一、新手高频 12 坑速查

### 1. 报错：`Unbound identifier: cond` 或 `string=?` / `utf8->string` 未定义
- **原因**：脚本头部只写了 `(import (parrot actor))`，没有导入 R6RS 标准库。
- **解法**：在第一行同时导入 `(rnrs)` 与 `(parrot actor)`：
  ```scheme
  (import (rnrs) (parrot actor))
  ```

### 2. 报错：`timeout must be an exact integer of milliseconds`
- **原因**：给 `actor-ask`、`actor-schedule`、`actor-find`、`parrot-ask` 或 `parrot-deliver` 传了浮点数（如 `1.5`）、0 或负数，或误以为单位是秒。
- **解法**：所有超时与延迟参数必须是 **`1 .. 2147483647` 的精确正整数毫秒**（例如 2 秒写 `2000`）。

### 3. 报错：`message has no reply target` 且 Actor 意外停止
- **原因**：收到一条单向 `tell` 消息（没有回复地址），但 `handle-message` 直接把 `(message ...)` 作为返回值返回了。
- **解法**：
  - 纯通知处理完毕返回 `#t`；
  - 若同一个分支既可能收到 `tell` 又可能收到 `ask`，请使用显式 `(actor-reply (message ...))`（无回复目标时安全返回 `#f` 不会终止 Actor），并在分支末尾返回 `#t`。

### 4. 同一个 ASK 调用了 `(actor-reply msg)` 又返回了 `msg`，导致报错
- **原因**：一条 ASK 只能回复一次。既显式调用 `actor-reply` 又把 `SchemeMessage` 当返回值返回，会触发二次回复错误。
- **解法**：二选一——要么直接返回 `(message ...)`，要么调用 `(actor-reply (message ...))` 后返回 `#t`。

### 5. `payload` 和字符串互转报错：`payload must be a bytevector`
- **原因**：`(message type-key payload)` 的第二个参数必须是 **bytevector**，不能直接传字符串。
- **解法**：用 R6RS 内置 UTF-8 转换过程：
  - 字符串 → 字节向量：`(string->utf8 "hello")`
  - 字节向量 → 字符串：`(utf8->string (message-payload msg))`
  - 字面量字节向量：`#vu8(1 2 3)` 或空载荷 `#vu8()`。

### 6. 报错：`capability: ...`（外来句柄 / 退休句柄被拒绝）
- **原因**：每个 Actor 都有独立的 `CapabilityRegistry`。把 Actor A 的句柄通过某种方式给 Actor B 使用，或对已经 `(actor-stop target)` / 已关闭的句柄继续发消息，都会被拒绝。
- **解法**：每个 Actor 只使用自己通过 `(actor-self)`、`(actor-spawn ...)`、`(actor-lookup ...)`、`(actor-find ...)`、`(parrot-lookup ...)` 获取的句柄；`actor-stop` 后及时把本地变量置为 `#f`。

### 7. 报错：`only STOP supervision is implemented`
- **原因**：构造 `SpawnOptions` 时传入了 `RESUME`、`RESTART` 或 `ESCALATE`。
- **解法**：当前版本明确只实现 `SpawnOptions.Supervision.STOP`。若需要业务级容错不死，在 Scheme 的 `handle-message` 中用 R6RS `(guard (ex (else ...)) ...)` 捕获可预期异常；若需要重启，在父 Actor 或外部管理层显式重新 `spawn`。

### 8. 报错：`SchemeEngineBehavior must be bound to its actor system`
- **原因**：创建 `new SchemeEngineBehavior(...)` 后忘记调用 `.withSystem(system)` 就直接传给了 `system.spawn(...)`。
- **解法**：始终链式调用：
  ```java
  new SchemeEngineBehavior("demo.ss", source, RuntimeSettings.defaults()).withSystem(system)
  ```

### 9. 为什么 `actor-ask` 返回了 `typeKey = "err:scheme.actor#v1"` 而不是抛异常？
- **原因**：在 **Java 侧**调用 `system.ask(...)` 时，像邮箱满载（`overloaded:mailbox full`）或正在停止（`cancelled:actor stopping`）这类由信封 Actor 快速拒收的错误，会以 `typeKey = "err:scheme.actor#v1"` 的错误消息快速返回，避免长时间等待超时。
- **解法**：Java 调用方在解析 `reply` 时先检查 `"err:scheme.actor#v1".equals(reply.typeKey())`（详见第 03 章实例 7）；Parrot 网关侧（`SchemeComponentSpi`）会自动把该错误帧转换为 `BridgeReplyErr` / Wire `REPLY_ERR`。

### 10. 邮箱满载时为什么 `tell` 不报错而 `ask` 返回 overloaded？
- **原因**：设计语义如此。`tell` 是单向“尽力投递”，邮箱满时会记入 `RuntimeStats.deadLettered` 与 `rejected` 计数；`ask` 和 `deliver` 则立刻向调用方返回 `OVERLOADED` 错误以便上游限流或重试。

### 11. 启动上万个 Actor 时报 `actor capacity exhausted: 4096`
- **原因**：`RuntimeSettings.defaults()` 的默认 `maxActors` 是 `4096`。
- **解法**：使用 6 参数构造函数调大 `maxActors`（最高支持 `1,000,000`），并推荐运行在 JDK 21+ 上以启用虚拟线程 Owner（实测 100 万 Actor 约需 7.35 GB 堆与 53 条平台线程）。

### 12. 为什么自定义 `ResourceLimits` 后大量 Actor 内存变大？
- **原因**：当使用 `ResourceLimits.DEFAULT` 且多个 Actor 共享相同源码时，`SchemeEngineBehavior` 会命中共享只读 `CompiledProgram` 字节码缓存（单 Actor 仅约 7.2 KB 堆）；传入非默认 `ResourceLimits` 时会按 Actor 独立编译，以确保编译期内存/源码上限检查准确生效。

---

## 二、整合后文档导航地图（`parrot-scheme-jvm/docs/`）

顶层 `docs/` 已整体合并至 `parrot-scheme-jvm/docs/`，按需求直达：

| 你想了解什么 | 直达文档 |
| --- | --- |
| **全部文档总入口** | [docs/README.md](../README.md) |
| **Actor 使用指南（本手册）** | [docs/actor-guide/README.md](README.md) |
| **R6RS Scheme 语法与标准库** | [docs/R6RS-LANGUAGE-REFERENCE.md](../R6RS-LANGUAGE-REFERENCE.md) · [官方声明索引](../reference/R6RS-DECLARATIONS.md) |
| **纯 Java SDK 嵌入、分包与升级回退** | [docs/JAVA-SDK.md](../JAVA-SDK.md) · [MAVEN-RELEASE.md](../MAVEN-RELEASE.md) · [OFFLINE-BUILD.md](../OFFLINE-BUILD.md) |
| **Akka 双向集成深度架构与 11 张设计图** | [docs/AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md](../AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md) · [design-diagrams/README.md](../design-diagrams/README.md) |
| **100 万 Actor 内存优化与性能基准报告** | [docs/PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md](../PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md) |
| **语言与套件独立验证方法** | [docs/VERIFICATION.md](../VERIFICATION.md) |
| **项目任务清单、执行计划与进度追踪** | [docs/TODO-MASTER.md](../TODO-MASTER.md) · [docs/TASKS.md](../TASKS.md) · [docs/EXECUTION-PLAN.md](../EXECUTION-PLAN.md) · [docs/HANDOFF-T04-SCHEME-ACTOR-MEMORY.md](../HANDOFF-T04-SCHEME-ACTOR-MEMORY.md) |
