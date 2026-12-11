# parrot-scheme-jvm 文档中心

本目录已将原顶层 `docs/` 与 `parrot-scheme-jvm/docs/` 统一整合，涵盖 **Scheme × Akka/Parrot 双向 Actor 使用指南**、**R6RS 语言手册**、**Java SDK 与构建验证**、**架构设计图谱**、**百万级 Actor 性能报告** 以及 **跨仓库项目追踪与验收证据**。

---

## 一、快速导航（按角色推荐）

| 你想做什么 | 推荐入口 |
|---|---|
| 第一次接触 Scheme Actor / 想快速上手写代码 | [Actor 双向集成使用指南](actor-guide/README.md)（30 分钟新手路线图） |
| 在 Akka Actor 中嵌入 Scheme 处理消息 | [第 3 章：在 Actor 中用 Scheme 处理消息](actor-guide/03-scheme-in-actor-handlers.md) |
| 从 Scheme 调用 / 编排 Akka Actor（`tell`/`ask`/`spawn`/定时器/服务发现） | [第 4 章：从 Scheme 调用与编排 Actor](actor-guide/04-scheme-calling-actors.md) |
| 通过 Parrot 跨节点双向互调与动态部署 Scheme 组件 | [第 5 章：Parrot 跨节点双向互调与动态部署](actor-guide/05-parrot-bidirectional-and-deployment.md) |
| 配置 L0–L3 安全沙箱、字节码白名单、`+datum` 协议与安全远程求值 | [第 8 章：安全沙箱、`+datum` 与配置化](actor-guide/08-security-datum-and-config-dsl.md) · [Engine 安全规范](ENGINE-SECURITY-AND-DATA-PROTOCOL.md) |
| 查询 R6RS 语法、标准库与过程声明 | [R6RS 中文手册](R6RS-LANGUAGE-REFERENCE.md) · [官方声明索引](reference/R6RS-DECLARATIONS.md) |
| 作为普通 Java 嵌入式脚本引擎接入 / 离线打包 | [Java SDK 接入指南](JAVA-SDK.md) · [离线源码构建](OFFLINE-BUILD.md) |
| 深入了解架构设计与线程/内存模型 | [Akka 双向集成架构设计](AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md) · [设计图谱（11 张图）](design-diagrams/README.md) |
| 查看 1 万到 100 万 Scheme Actor 实测数据 | [T04 性能基准报告（100 万规模）](PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md) |
| 跟踪跨仓库任务进度与历史验收证据 | [跨仓库项目总入口 TODO-MASTER](TODO-MASTER.md) · [任务清单 TASKS](TASKS.md) |

---

## 二、目录结构总览

### 1. Actor 双向集成使用指南（`actor-guide/`）

面向初学者的完整教程与实战手册，从底层原理、设计方法论到可运行示例与排错清单：

- [actor-guide/README.md](actor-guide/README.md) — 学习路线图、能力全景与 Maven 依赖
- [01-architecture-and-principles.md](actor-guide/01-architecture-and-principles.md) — 总体架构、线程模型、`PendingToken` 挂起恢复、安全边界与 T04 7.18 KB/Actor 内存模型
- [02-methodology-and-best-practices.md](actor-guide/02-methodology-and-best-practices.md) — 三种接入模式选型、5 步设计法、`BuiltinCodecs`、生命周期、错误码与生产预算建议
- [03-scheme-in-actor-handlers.md](actor-guide/03-scheme-in-actor-handlers.md) — 7 个渐进式示例：Echo、有状态聚合、生命周期钩子、自定义运行时配置、链路追踪、Datum 编解码、背压与优雅停机
- [04-scheme-calling-actors.md](actor-guide/04-scheme-calling-actors.md) — `(parrot actor)` 全部 23 个原语速查表 + 6 个编排实战（点对点、父子监督树、定时心跳、Receptionist 服务发现、扇出汇总、R6RS `guard` 容错降级）
- [05-parrot-bidirectional-and-deployment.md](actor-guide/05-parrot-bidirectional-and-deployment.md) — `SchemePath` 路由、`.withParrot(...)` 宿主装配、JSON/TOML/Raw Scheme 动态部署与 Wire 错误映射
- [06-faq-and-troubleshooting.md](actor-guide/06-faq-and-troubleshooting.md) — 12 个高频踩坑排错清单与完整文档速查
- [07-launcher-and-java-interop.md](actor-guide/07-launcher-and-java-interop.md) — 通用引导壳 `bin/parrot-scheme-actor`（零 Java 启动纯 Scheme）与 Java ↔ Scheme 双向互调闭环（配套可运行示例：[examples/actor/README.md](../examples/actor/README.md)）
- [08-security-datum-and-config-dsl.md](actor-guide/08-security-datum-and-config-dsl.md) — L0–L3 分级安全模式、`EngineSecurityPolicy` 字节码/库白名单防宏走私、`+datum` 双协议与 Scheme 配置化实战（配套可运行示例：[examples/security/README.md](../examples/security/README.md)）

### 2. R6RS 语言手册与参考（`reference/`、`examples/`）

- [R6RS-LANGUAGE-REFERENCE.md](R6RS-LANGUAGE-REFERENCE.md) — R6RS 语法、标准库、导入规则与数值语义中文手册
- [reference/R6RS-DECLARATIONS.md](reference/R6RS-DECLARATIONS.md) — 按过程名称索引的官方声明与参数形式（源数据：[r6rs-declarations.json](reference/r6rs-declarations.json)）
- [reference/R6RS-ERRATA.md](reference/R6RS-ERRATA.md) — R6RS 勘误对照（原文：[r6rs-errata.html](reference/r6rs-errata.html)）
- [examples/library-versions/](examples/library-versions/) 与 [examples/port-read/](examples/port-read/) — 库版本与端口读取文档示例（更多分级示例见仓库根目录 [examples/README.md](../examples/README.md)）

### 3. Java SDK、构建、发布与语言验证

- [JAVA-SDK.md](JAVA-SDK.md) — 独立 Java 业务嵌入、二进制 SDK、离线 Maven 消费与版本升级回退
- [MAVEN-RELEASE.md](MAVEN-RELEASE.md) — Maven 发布包生成、校验与消费说明
- [OFFLINE-BUILD.md](OFFLINE-BUILD.md) — 断网环境下复建发布版本的步骤
- [VERIFICATION.md](VERIFICATION.md) — 完整 Maven 测试、公开 R6RS 程序、Chez 差分及外部套件复验说明

### 4. 架构设计与可视化图谱（`design-diagrams/`）

- [ENGINE-SECURITY-AND-DATA-PROTOCOL.md](ENGINE-SECURITY-AND-DATA-PROTOCOL.md) — **语言与 VM 级安全架构**：L0–L3 分级安全模式、可配置白名单 `EngineSecurityPolicy`（字节码指令 Verifier + 库/原语白名单）与 Parrot S-Expr 1.0 Datum 数据协议
- [AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md](AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md) — Scheme 与 Akka/Parrot 双向集成完整架构规格书
- [design-diagrams/README.md](design-diagrams/README.md) — 11 张架构与时序图总览（均提供 `.mmd` / `.svg` / `.png` 三种格式：总体架构、模块依赖、线程模型、本地/Parrot `ask`、入站处理、路由、生命周期、动态部署、消息流、优雅排空）

### 5. 性能基准与内存改造

- [PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md](PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md) — T04 内存改造实测报告：每 Actor 堆内存由 ~170 KB 降至 **7.18 KB**，单 JVM 实测达 **1,000,000 活跃 Scheme Actor**（7.35 GB 静默堆、227,376 msg/s、p50 0.10 ms / p99 0.84 ms、0 失败）
- [HANDOFF-T04-SCHEME-ACTOR-MEMORY.md](HANDOFF-T04-SCHEME-ACTOR-MEMORY.md) — T04 阶段原始分析、根因诊断与交接背景

### 6. 跨仓库项目追踪与验收证据（`evidence/`、`progress/`）

- [TODO-MASTER.md](TODO-MASTER.md) — 跨仓库（`parrot-scheme-jvm` 与 `../parrot`）总入口与进度检查命令
- [TASKS.md](TASKS.md) — 21 项主线任务（T00–T04）明细清单与状态
- [EXECUTION-PLAN.md](EXECUTION-PLAN.md) — 分阶段完整执行计划与验收口径
- [progress/current.json](progress/current.json) · [progress/config.json](progress/config.json) · [progress/scope.json](progress/scope.json) — 进度追踪器数据源与离线看板（`progress/PROJECT_TODO_OFFLINE_*.html`）
- [evidence/](evidence/) — 各里程碑任务（`plan-01`、`runtime-01..08`、`parrot-01..06`）的结构化测试报告与日志证据

---

## 三、常用校验命令

在包含 `parrot-scheme-jvm/` 与 `parrot/` 的父级工作区根目录执行：

```bash
# 校验跨仓库任务状态、证据文件与文档索引一致性
python3 tools/progress_tracker.py --root parrot-scheme-jvm check

# 启动本地进度看板
python3 tools/progress_tracker.py --root parrot-scheme-jvm serve
```
