# 项目总任务清单

这是跨 `parrot-scheme-jvm` 和 `parrot` 两个独立仓库的唯一任务状态来源。两个仓库分别使用 `codex/scheme-akka-bidirectional` 和 `codex/parrot-scheme-akka-interop` 分支。任务状态、依赖和验收条件以本文件为准。

## 当前：两仓库双向集成已完成，capability、资源额度、drain 和 256 actor 规模验证收口

两个仓库的功能分支均已实现并验证 Scheme 访问 Parrot actor、Scheme 创建 Akka actor、Scheme 作为 Akka 消息处理语言，以及 Scheme 与 Akka/Parrot 双向收发。真实 Rust 进程经生产 Wire 部署 Scheme 组件，明文与 mTLS 两条链路都完成 ASK、Deliver、状态查询和停止。本轮补齐每 actor capability 所有权、资源额度和受控 drain，验证满载 TELL 的 dead letter、断线终态、迟到回复、动态子路径和 1/16/256 actor 规模。

## 必需任务

### T00-01 需求、仓库和分支基线
状态：已验证
剩余人日：0-0
依赖：无
已做：将四项用户需求映射为 Scheme API、Akka actor runtime、Parrot 双向桥和交付验收范围。分别在两个仓库建立独立功能分支。
待做：无。
验收：两个仓库路径、当前分支、目标 artifact、需求范围、分支边界和不在本阶段交付的内容均已记录，并可由命令复核。
证据：plan-01

### T00-02 现有代码合同和技术约束盘点
状态：已验证
剩余人日：0-0
依赖：T00-01
已做：盘点 `Engine`、`Interaction`、`Fiber`、`NativeLibrary`、`HostCallContext`、`PendingToken`、`BridgeActor`、`ParrotTransportExtension`、`ComponentSpi`、`AdminPort`、`ReceptionistBridge` 和 `CausalTrace`。
待做：无。
验收：线程归属、异步完成、Wire 路径、组件生命周期、版本和构建约束已形成实现依据，并与架构设计文档一致。
证据：plan-01

### T01-01 Scheme Akka API 和 Maven 模块
状态：已验证
剩余人日：0-0
依赖：T00-02
已做：新增 Java 11 兼容的 `akka-api` 和 `akka-runtime` 模块，定义 `ActorHandle`、`SchemeMessage`、`SchemeActorSystem`、`SchemeBehavior`、`SchemeParrotPort`、`SpawnOptions` 和运行时限制对象。`parrot/interop/jvm` 作为独立消费方依赖 0.2.8 制品完成编译和运行。
待做：无。
验收：模块可以独立编译，公共 API 不暴露内部 Scala case class，依赖版本由父 POM 统一管理，普通 Java 应用可以创建和关闭绑定。
证据：runtime-01,parrot-01

### T01-02 消息模型、codec 和 capability
状态：已验证
剩余人日：0-0
依赖：T01-01
已做：实现 `SchemeMessage`、codec registry、raw、text 和 canonical Scheme datum codec、`Value.HostType` capability、消息和 actor 句柄转换，以及 type key 和 payload 边界检查。datum payload 经同一 R6RS reader 重新解析，拒绝空载荷、多 datum 和非法 UTF-8。每个 Scheme actor 持有独立 `CapabilityRegistry`，self、spawn、lookup 和 parrot-lookup 都经该 registry 签发句柄，外来句柄、手写假句柄、退休句柄和关闭后的句柄均被拒绝。
待做：无。跨加载器 capability 由 Parrot 父优先加载规则和组件 ASK 回归覆盖。
验收：合法消息可往返编解码，非法 type key、payload、UTF-8、超限数据、错误类型句柄和退休句柄均得到确定错误。
证据：runtime-01,runtime-06

### T01-03 SchemeActorRuntime 线程、mailbox 和 Fiber 驱动
状态：已验证
剩余人日：0-0
依赖：T01-02
已做：实现单 actor 单 owner thread、有界 mailbox、持久 `Interaction`、消息顺序、启动和停止状态、失败清理、停止时放弃排队回复，以及避免 owner 线程等待自身退出的退休路径。`onStop` 改为在 owner thread 排队执行，不再直接跑在 Akka dispatcher 上。
待做：无。
验收：Akka dispatcher 在线程迁移时，所有 VM 操作仍只在 owner thread 执行。mailbox 满时不阻塞 Akka dispatcher，并产生可识别的 admission 结果。
证据：runtime-01,runtime-05

### T01-04 本地 Akka tell、ask、reply 和 scheduler
状态：已验证
剩余人日：0-0
依赖：T01-03
已做：实现 `(actor-tell)`、`(actor-ask)`、`(actor-reply)`、`(actor-schedule)`、`(actor-cancel)`、当前消息和 self 的 native bindings，并通过 `PendingToken` 映射异步完成。
已做补充：覆盖 owner thread 注册、ask 超时单终态、scheduler 触发与取消、mailbox 满载 overloaded、deliver 完成后回执，以及无回复目标时 `actor-reply` 返回 `#f` 而不终止 actor。
待做：无。
验收：Scheme 可以向 Java actor 和 Scheme actor 发送消息、等待回复、处理超时和取消，并且每个 pending operation 只完成一次。
证据：runtime-01,parrot-01,runtime-05

### T01-05 本地 actor 创建和监督
状态：已验证
剩余人日：0-0
依赖：T01-04
已做：实现 `(actor-spawn)`、`(actor-lookup)`、`(actor-stop)`、启动和停止回调、runtime 回收和 `(actor-register)`、`(actor-find)`。父 actor 停止会回收自有的 Scheme 子 actor。启动失败会作为 SUPERVISION 错误从 spawn 返回且不留下句柄。`SpawnOptions` 对未实现的 RESUME、RESTART、ESCALATE 在构造时明确拒绝，避免静默退化为 STOP。
待做：无。
验收：Scheme 创建的 actor 能处理消息并返回结果，父 actor 或 runtime 停止后子 actor、句柄、pending ask 和 scheduler 均被回收。
证据：runtime-01,parrot-01

### T02-01 Parrot adapter contract 和路径模型
状态：已验证
剩余人日：0-0
依赖：T01-02
已做：在 `parrot/interop/jvm` 实现 `ParrotSchemePort`、`SchemePath`、local/remote 分类、本地 BridgeActor ASK/TELL 和远程注册连接的 ASK/TELL。
已做补充：用真实 Netty 注册连接和手写 Wire 对端验证远程 ASK/TELL/deliver 的路径、`/reply` 前缀、trace 前缀、回执和 `REPLY_ERR` 映射。
待做：无。
验收：`parrot://{node}/jvm/user/{path}`、本地 `/user/...` 和远程 Parrot path 的分类规则稳定，Java API 不依赖内部 Scala 类型。
证据：parrot-01

### T02-02 BridgeActor 和 Wire 双向消息桥
状态：已验证
剩余人日：0-0
依赖：T01-04,T02-01
已做：接入 BridgeActor ASK/TELL、BridgeAsk/BridgeTell/BridgeDeliver、注册连接的出站 ASK correlation、REPLY/REPLY_ERR、delivery completion 和资源记账。补上 ASK 与 TELL 终帧类型的严格匹配、超时和取消的单一终态，以及在 `ParrotGatewayMain` 中创建并配置运行期 Scheme port。
待做：无。真实 Rust 进程、TLS、重连和持续负载验证已在 T03-03 完成，跨进程 trace 与多小时资源曲线列为后续增强。
验收：Parrot 可以 ASK/TELL Scheme actor，Scheme 可以 ASK/TELL Parrot actor。actor-not-found、codec error、timeout、connection loss 和 overloaded 都能得到确定结果。
证据：parrot-01,parrot-02,parrot-05

### T02-03 ComponentSpi、AdminPort 和组件生命周期
状态：已验证
剩余人日：0-0
依赖：T01-05,T02-01
已做：实现 `SchemeComponentSpi`、`SchemeGatewayBridge`、Scheme runtime 接入、readiness、AdminPort deploy/drain、组件 ASK/TELL/Deliver 和父加载器类型身份规则。组件内 Scheme actor 注册路径与 AdminPort 发布的 `/user/<component>` 路由一致。
待做：无。
验收：组件只有 readiness 成功后才发布路由。drain 摘除新请求，旧请求按 deadline 完成或变为 aborted，停止后 classloader 和 VM 都已关闭。
证据：parrot-01,parrot-02,parrot-05

### T02-04 Receptionist、CausalTrace 和运行指标
状态：已验证
剩余人日：0-0
依赖：T02-02,T02-03
已做：`ParrotSchemePort` 已接入 ReceptionistBridge 的 `Flow.Publisher` 事件流和 CausalTrace parent 转换，Akka runtime 已有 mailbox、ask、完成、失败和 dead letter 计数。Scheme 库新增 `message-trace-id` 与 `message-trace-span-id`，handler 可以直接读取当前消息的 trace 身份。
待做：无。JVM 内与真实进程链路的 trace 前缀和负载指标已在 T03-03 覆盖，跨进程 CausalTrace 传播列为后续增强。
验收：注册快照和增量事件可通过宿主 `Flow.Publisher` 订阅，JVM 内 trace parent 保持一致，Netty 回环请求保留 trace 前缀，指标维度有界且无 payload 泄露。
证据：parrot-02,runtime-02,runtime-06

### T03-01 Core、Akka API 和 runtime 测试
状态：已验证
剩余人日：0-0
依赖：T01-05
已做：最终 core 1308 项、Akka API 6 项、Akka runtime 48 项和 cli 67 项全部通过，合计 1429 项。覆盖 owner thread、mailbox 满、handler 失败清理与路径退休、启动失败不发布句柄、父 actor 停止回收子 actor、重复 start、ask 超时、scheduler、Receptionist、deliver 回执、trace 透传、消息边界、capability 所有权、资源额度、drain、mailbox 循环线程归属、虚拟线程 owner 和 1/16/256 actor 规模。
已修复：mailbox 循环原先运行在公共 ForkJoinPool 上并阻塞 `take()`，300 个 actor 时公共池被占满，只有 263 个 actor 完成。现在循环运行在 actor 自己的 owner 线程，300、500、1000、2000、4000 个 actor 均完成。
规模验证：JDK 21 下 owner 改为虚拟线程，1 万个 Scheme actor 全部完成且只有 25 条平台线程，5000 个约 1.07 GB 堆，1 万个约 1.85 GB 堆。JDK 11 通过运行时探测回退平台线程。5 万个 actor 在 6 GB 堆下因老年代与元空间饱和未完成，内存成为下一个瓶颈。
待做：无。
验收：约定单元测试和 Akka TestKit 测试全部通过，保留原始报告、候选身份和覆盖范围。
证据：runtime-01,runtime-02,runtime-05,runtime-06

### T03-02 Parrot JVM 双向互操作测试
状态：已验证
剩余人日：0-0
依赖：T02-04,T03-01
已做：50 项相关套件通过。`SchemeInteropSpec` 覆盖本地 ASK/TELL、组件 ASK、Admin deploy/drain/status/stop、drain 后新 ASK 被拒绝、动态子路径解析、trace 身份、Receptionist 注册与注销、组件 deliver 回执和缺失本地路径边界；`SchemeWireSpec` 用真实 Netty 连接验证远程 ASK 的 `/reply` correlation、trace 前缀、TELL 回执、`REPLY_ERR`、断线终态和迟到回复；`RegisteredDeliverySpec` 验证 ASK 与 TELL 的终帧类型隔离。
待做：无。真实 Rust 进程、TLS 和重连已在 T03-03 验证。
验收：同一候选版本下完成 Parrot 到 Scheme、Scheme 到 Parrot、本地 route、远程 route 和管理生命周期的实际运行证据。
证据：parrot-01,parrot-02,parrot-06

### T03-03 故障、资源、重连和性能验证
状态：已验证
剩余人日：0-0
依赖：T03-02
已做：`AkkaSchemeFaultTest` 6 项覆盖 ASK 超时后停止、退休句柄拒绝发送并从 runtime 快照异步移除、并发 ASK 单终态与回复唯一归属、无限 Scheme 循环由 instruction budget 终止、delivery receipt 恰好一次、两万条持续 ASK 全部准入。真实 Rust 进程的明文与 mTLS 部署均完成 ASK、Deliver、状态和停止，mTLS 还验证证书 CN 与节点身份不一致时拒绝部署。`SchemeWireSpec` 验证对端断开后 owned reconnect chain 重新握手，替换连接上的远程 ASK 仍得到关联回复。
已修复：持续负载探针发现 `SchemeActorRuntime.offer` 连续读取 volatile 状态三次导致生命周期迁移期间误判，运行中的 actor 偶发返回 `cancelled:actor stopping`。改为一次快照判定后连续 20 轮两万条消息零失败。
已修复：Rust `ComponentSpec.config` 以 TOML 编码传入 Scheme 源码时组件无法启动，现已支持原始源码、JSON、单个 TOML `source` 赋值和多行字符串。
已修复：drain 超时原先继续等待卡住的 handler，runtime 与 route 可能残留。现在超时路径异步关闭 runtime，并断言运行时退休。
已修复：满载 TELL 原先忽略 mailbox 准入结果。现在记录 `deadLettered`，ASK 继续返回 overloaded。
资源验证：`RuntimeSettings` 携带 `ResourceLimits` 与 `maxActors`，失败启动和退休路径归还容量，超出额度的 actor 在发布前失败。
性能基线：Apple M2、8 核、macOS 14.6.1、OpenJDK 21，64 字节 payload、64 并发 ASK、两万条消息，五轮吞吐 28829 至 33752 条每秒，p50 1.05 至 1.18 毫秒，p95 3.35 至 4.68 毫秒，p99 5.2 至 13.41 毫秒。
规模基线：同一台机器、64 字节 payload、64 并发窗口、每种 3000 条消息，1 个 actor 为 9683 条每秒，16 个 actor 为 12564 条每秒，256 个 actor 为 31379 条每秒，p50 分别为 3.32、1.0、1.57 毫秒。
待做：无必需项。跨进程 CausalTrace 传播、多小时资源曲线、TLS 证书与 CRL 热轮换属于后续增强。
验收：故障矩阵、断线重连、TLS 身份校验、持续负载准入和单机性能基线均有原始报告与明确环境说明，未覆盖边界在报告和架构文档中列出。
证据：runtime-05,parrot-05,runtime-06

### T03-04 SDK、示例、安装和升级回滚
状态：已验证
剩余人日：0-0
依赖：T03-02
已做：SDK 拆分为 `lib/`（Scheme VM 与基础依赖）和 `lib-akka/`（Akka API、runtime、Akka 与 Scala 依赖），纯 Scheme 业务的类路径不再携带 Akka。新增可运行示例 `examples/akka`，输出 `total=42`。`THIRD-PARTY.json` 标记 `core-and-cli`、`akka-and-cli`、`cli-only` 三种 scope，并补齐 Akka、config、scala-java8-compat、slf4j 的许可文件。`docs/JAVA-SDK.md`、`examples/README.md` 和打包脚本同步更新。
验证：从当前提交重建 SDK ZIP，校验 SHA256SUMS 后在干净解压目录运行 `examples/check.py`，14 项全部通过。用 git 标签 v0.2.7 真实构建旧版 SDK，执行 0.2.7 → 0.2.8 → 0.2.7 三阶段升级回退，每一阶段都读到此前写入的全部记录，回退后数据为三条。
待做：无。
验收：SDK 制品摘要、解压校验、示例输出和跨版本升级回退证据均已固定，版本差异和许可清单可复核。
证据：runtime-05

### T03-05 最终需求审计和发布收口
状态：已验证
剩余人日：0-0
依赖：T03-03,T03-04
已做：四项用户需求逐条映射到 API、runtime、Scheme binding、Parrot Wire 与组件部署路径，写入 `AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md` 第 19 节。两个仓库分别在 `codex/scheme-akka-bidirectional` 和 `codex/parrot-scheme-akka-interop` 分支完成提交并推送到 zshuo336 的两个远程仓库，工作区除本地 Maven 镜像设置外干净。最终 Scheme 全量 1429 项、Parrot 相关套件 50 项、真实 Rust 明文与 mTLS 进程测试 2 项全部通过，JDK 11 示例运行输出 `total=42`，JDK 21 虚拟线程 owner 已实测 1 万 actor。
已修复：真实部署暴露的 TOML 配置缺陷、Rust 测试 trait 导入、生命周期状态读取竞态。
待做：无必需项。
验收：全部必需任务已验证，原始测试日志、SDK 摘要和 SHA-256 固定，TLS、重连、性能的实际覆盖范围与未覆盖边界分别记录，发布候选可由两个 HEAD 复核。
证据：runtime-05,parrot-05,runtime-06,parrot-06

## 限定成果收据

- [x] C01 已建立跨仓库计划、两个独立功能分支和架构设计文档，证据为 `plan-01`。

## 可选增强

- [ ] O01 增加 Scheme 对 protobuf、bincode 和业务 codec 的自动生成工具，不抵扣当前必需范围。
- [ ] O02 增加 Scheme actor 热更新和版本化状态迁移，不抵扣当前必需范围。
