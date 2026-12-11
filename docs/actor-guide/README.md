# Parrot Scheme × Akka / Parrot Actor 完整使用指南

欢迎阅读 `parrot-scheme-jvm` 的 Actor 集成使用指南。本手册面向初次接触 **Scheme 与 Akka / Parrot 双向集成** 的开发者，从整体原理、设计方法论到各类真实代码实例，帮助你快速掌握两种核心能力：

1. **在 Actor 中使用 Scheme 处理消息**：用 R6RS Scheme 编写 Akka Typed Actor（或 Parrot 动态组件）的消息处理逻辑，同时享受有界邮箱、指令预算、内存配额、受控排空（`drain`）与百万级轻量常驻能力。
2. **在 Scheme 中调用与编排 Actor**：在 Scheme 代码里通过 `(parrot actor)` 宿主库，主动查找、创建、停止 Akka Actor，执行 `tell` / `ask` / `reply` / 定时调度 / Receptionist 服务发现，以及跨进程访问远端 Parrot（Rust / JVM）Actor。

---

## 30 分钟学习路线图

| 阶段 | 阅读章节 | 你将掌握 |
| --- | --- | --- |
| **第 1 步：建立心智模型**（10 分钟） | [01 总体原理与架构设计](01-architecture-and-principles.md) | 三层模块依赖、单 Actor 单 Owner 线程、有界邮箱、`PendingToken` 异步挂起恢复、`CapabilityRegistry` 句柄隔离与百万级内存模型 |
| **第 2 步：掌握设计套路**（10 分钟） | [02 整体使用方法论](02-methodology-and-best-practices.md) | 三种典型接入模式、编写 Scheme Actor 的五步法、消息契约与编解码选型、返回值语义、10 种标准错误码与生产边界 |
| **第 3 步：动手写 Handler**（15 分钟） | [03 场景篇（一）：在 Actor 中使用 Scheme 处理消息](03-scheme-in-actor-handlers.md) | 最小 Echo、有状态订单累加器、完整生命周期钩子、挂载到现有 Akka 系统、链路追踪读取、`BuiltinCodecs`、背压与 `drain` |
| **第 4 步：动手编排 Actor**（15 分钟） | [04 场景篇（二）：在 Scheme 中调用与编排 Actor](04-scheme-calling-actors.md) | `(parrot actor)` 23 个原语全表、`lookup`/`tell`/`ask`、父子 `spawn`/`stop`、定时器、Receptionist 服务发现、聚合编排与 `guard` 异常处理 |
| **第 5 步：接入 Parrot 集群**（10 分钟） | [05 场景篇（三）：与 Parrot 双向集成与网关部署](05-parrot-bidirectional-and-deployment.md) | 本地/远端 `parrot://` 路径规则、`parrot-ask`/`tell`/`deliver`、`.withParrot(...)` 配置、`SchemeComponentSpi` 动态部署（原始源码/JSON/TOML） |
| **第 6 步：零 Java 启动与 Java 互调**（10 分钟） | [07 通用引导壳与 Java ↔ Scheme 双向互调](07-launcher-and-java-interop.md) | 零 Java 命令行 `bin/parrot-scheme-actor` 启动纯 Scheme 树、Scheme 调用 Java Actor、Java↔Scheme 双向互调闭环（配套可运行示例 [examples/actor/](../../examples/actor/README.md)） |
| **第 7 步：安全沙箱与同像性协议**（15 分钟） | [08 安全沙箱、字节码白名单、`+datum` 双协议与 Scheme 配置化](08-security-datum-and-config-dsl.md) | L0–L3 分层安全模型、`EngineSecurityPolicy` 字节码/库白名单、防宏走私、`+datum` 双协议与远程受限求值（配套可运行示例 [examples/security/](../../examples/security/README.md)） |
| **第 8 步：排错速查**（随时查阅） | [06 常见问题与避坑指南](06-faq-and-troubleshooting.md) | 新手高频 12 坑（毫秒超时、`string->utf8`、无回复目标、句柄越权、`STOP` 监督等）与全仓文档导航 |

---

## 一眼看懂双向集成

```mermaid
flowchart LR
    Java["Java / Scala / Akka 应用"]
    Rust["Parrot Rust 节点 (Wire 1.0 / mTLS)"]
    Gateway["Parrot JVM Gateway<br/>BridgeActor + SchemeComponentSpi"]
    System["AkkaSchemeActorSystem<br/>(akka-api / akka-runtime)"]
    Runtime["SchemeActorRuntime<br/>有界 Mailbox + Owner 线程"]
    VM["Scheme VM (Engine / Fiber)<br/>(import (rnrs) (parrot actor))"]

    Java <-->|"spawn / tell / ask / drain"| System
    Rust <-->|"Parrot Wire 1.0"| Gateway
    Gateway <-->|"SchemeParrotPort / AkkaInbound"| System
    System <-->|"非阻塞入队 & 异步回复"| Runtime
    Runtime <-->|"单线程求值 & PendingToken"| VM
```

---

## 环境与坐标速查

- **最低运行环境**：Java 11（字节码目标 `--release 11`）
- **推荐生产/高并发环境**：JDK 21+（自动反射启用虚拟线程 Owner，100 万存活 Actor 仅需约 53 条平台线程与 7.35 GB 堆）
- **Maven 坐标**（版本 `0.2.8`）：
  - `parrot.lang.scheme:parrot-scheme-jvm:0.2.8`（纯 Scheme 解释器核心，无 Akka 依赖）
  - `parrot.lang.scheme:parrot-scheme-jvm-akka-api:0.2.8`（Java 11 稳定公共接口）
  - `parrot.lang.scheme:parrot-scheme-jvm-akka-runtime:0.2.8`（Akka Typed 2.6.20 / Scala 2.13 运行时实现）
- **现成可运行示例**：仓库内 [examples/akka](../../examples/akka)（输出 `total=42`）。

---

## 相关深度文档

- [文档总目录](../README.md) — 全部语言手册、SDK 指南、架构设计图、性能报告与任务进度
- [R6RS 中文语言手册](../R6RS-LANGUAGE-REFERENCE.md) — Scheme 语法、标准库与导入规则
- [Akka 双向集成架构设计](../AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md) — 完整设计契约、11 张设计图与验证边界
- [T04 百万规模性能报告](../PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md) — 7.18 KB/actor 内存优化与 100 万 Actor 实测数据
