# 项目总任务清单

这是跨 `parrot-scheme-jvm` 和 `parrot` 两个独立仓库的唯一任务状态来源。两个仓库分别使用 `codex/scheme-akka-bidirectional` 和 `codex/parrot-scheme-akka-interop` 分支。任务状态、依赖和验收条件以本文件为准。

## 当前：Akka runtime 与 Parrot 本地双向桥已实现，进入完整回归和远程链路验证

两个仓库的功能分支都已落地 Akka API、owner-thread runtime、显式 host library、Parrot 路径与 BridgeActor 适配、ComponentSpi 包装，以及注册连接上的出站 ASK/TELL。下一步补齐完整互操作回归、故障与资源验收，再收口文档和发布。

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
已做：实现 `SchemeMessage`、codec registry、raw、text 和 canonical Scheme datum codec、`Value.HostType` capability、消息和 actor 句柄转换，以及 type key 和 payload 边界检查。datum payload 经同一 R6RS reader 重新解析，拒绝空载荷、多 datum 和非法 UTF-8。
待做：无。跨加载器 capability 由 Parrot 父优先加载规则和组件 ASK 回归覆盖。
验收：合法消息可往返编解码，非法 type key、payload、UTF-8、超限数据、错误类型句柄和退休句柄均得到确定错误。
证据：runtime-01

### T01-03 SchemeActorRuntime 线程、mailbox 和 Fiber 驱动
状态：已验证
剩余人日：0-0
依赖：T01-02
已做：实现单 actor 单 owner thread、有界 mailbox、持久 `Interaction`、消息顺序、启动和停止状态、失败清理、停止时放弃排队回复，以及避免 owner 线程等待自身退出的退休路径。`onStop` 改为在 owner thread 排队执行，不再直接跑在 Akka dispatcher 上。
待做：无。
验收：Akka dispatcher 在线程迁移时，所有 VM 操作仍只在 owner thread 执行。mailbox 满时不阻塞 Akka dispatcher，并产生可识别的 admission 结果。
证据：runtime-01

### T01-04 本地 Akka tell、ask、reply 和 scheduler
状态：已验证
剩余人日：0-0
依赖：T01-03
已做：实现 `(actor-tell)`、`(actor-ask)`、`(actor-reply)`、`(actor-schedule)`、`(actor-cancel)`、当前消息和 self 的 native bindings，并通过 `PendingToken` 映射异步完成。
已做补充：覆盖 owner thread 注册、ask 超时单终态、scheduler 触发与取消、mailbox 满载 overloaded、deliver 完成后回执，以及无回复目标时 `actor-reply` 返回 `#f` 而不终止 actor。
待做：无。
验收：Scheme 可以向 Java actor 和 Scheme actor 发送消息、等待回复、处理超时和取消，并且每个 pending operation 只完成一次。
证据：runtime-01,parrot-01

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
待做：无。真实 Rust 进程、TLS、重连、跨进程 trace 和压力验证属于 T03-03 的范围。
验收：Parrot 可以 ASK/TELL Scheme actor，Scheme 可以 ASK/TELL Parrot actor。actor-not-found、codec error、timeout、connection loss 和 overloaded 都能得到确定结果。
证据：parrot-01,parrot-02

### T02-03 ComponentSpi、AdminPort 和组件生命周期
状态：已验证
剩余人日：0-0
依赖：T01-05,T02-01
已做：实现 `SchemeComponentSpi`、`SchemeGatewayBridge`、Scheme runtime 接入、readiness、AdminPort deploy/drain、组件 ASK/TELL/Deliver 和父加载器类型身份规则。组件内 Scheme actor 注册路径与 AdminPort 发布的 `/user/<component>` 路由一致。
待做：无。
验收：组件只有 readiness 成功后才发布路由。drain 摘除新请求，旧请求按 deadline 完成或变为 aborted，停止后 classloader 和 VM 都已关闭。
证据：parrot-01,parrot-02

### T02-04 Receptionist、CausalTrace 和运行指标
状态：已验证
剩余人日：0-0
依赖：T02-02,T02-03
已做：`ParrotSchemePort` 已接入 ReceptionistBridge 的 `Flow.Publisher` 事件流和 CausalTrace parent 转换，Akka runtime 已有 mailbox、ask、完成和失败计数。
待做：无。跨进程 trace 和压力指标属于 T03-03。
验收：注册快照和增量事件可通过宿主 `Flow.Publisher` 订阅，JVM 内 trace parent 保持一致，Netty 回环请求保留 trace 前缀，指标维度有界且无 payload 泄露。
证据：parrot-02,runtime-02

### T03-01 Core、Akka API 和 runtime 测试
状态：已验证
剩余人日：0-0
依赖：T01-05
已做：core 1308 项、Akka API 3 项、Akka runtime 19 项和 cli 67 项全部通过。覆盖 owner thread、mailbox 满、handler 失败清理与路径退休、启动失败不发布句柄、父 actor 停止回收子 actor、重复 start、ask 超时、scheduler、Receptionist、deliver 回执和 trace 透传。
待做：无。
验收：约定单元测试和 Akka TestKit 测试全部通过，保留原始报告、候选身份和覆盖范围。
证据：runtime-01,runtime-02

### T03-02 Parrot JVM 双向互操作测试
状态：已验证
剩余人日：0-0
依赖：T02-04,T03-01
已做：42 项相关套件通过。`SchemeInteropSpec` 覆盖本地 ASK/TELL、组件 ASK、Admin deploy/drain/status/stop、组件 deliver 回执、Receptionist 事件流和缺失本地路径边界；`SchemeWireSpec` 用真实 Netty 连接验证远程 ASK 的 `/reply` correlation、trace 前缀、TELL 回执和 `REPLY_ERR`；`RegisteredDeliverySpec` 验证 ASK 与 TELL 的终帧类型隔离。
待做：无。真实 Rust 进程、TLS 和重连属于 T03-03 的范围。
验收：同一候选版本下完成 Parrot 到 Scheme、Scheme 到 Parrot、本地 route、远程 route 和管理生命周期的实际运行证据。
证据：parrot-01,parrot-02

### T03-03 故障、资源、重连和性能验证
状态：进行中
剩余人日：3-7
依赖：T03-02
已做：停止时清理排队回复、失败时释放 executor、出站请求取消和断开时失败传播；启动失败不重复执行 stop，handler 失败也执行一次 onStop，退休时移除 runtime registry；已覆盖 ASK/TELL 错误终帧与 mailbox overload。
待做：验证无限循环、资源耗尽、重复 reply、late completion、mailbox overflow、连接断开、actor restart、drain 和多 actor 负载。
验收：每个故障场景均有预期状态、错误码、资源回收和报告。未覆盖的环境明确列出，不以局部测试替代端到端验收。
证据：无

### T03-04 SDK、示例、安装和升级回滚
状态：进行中
剩余人日：2-4
依赖：T03-02
已做：架构文档已经列出 API、模块、配置和分阶段计划；父 POM 和 interop POM 已统一 Akka、Scala 和 Scheme runtime 版本。文档内 11 张 Mermaid 图已通过解析并生成 SVG/PNG，Scheme handler 和 actor-spawn 示例已与实现签名对齐。
待做：补充仓库内可运行示例、Maven 使用说明、兼容矩阵和升级回滚验证。
验收：干净环境可以按文档构建和运行示例，升级和回滚路径至少各完成一次实际验证，制品摘要可追踪。
证据：无

### T03-05 最终需求审计和发布收口
状态：进行中
剩余人日：1-3
依赖：T03-03,T03-04
已做：需求和架构映射已经写入架构文档和任务清单。
已做补充：已完成四项用户需求的逐条实现映射、两仓库分支提交审计、最终 JVM/Wire 回归复核、缺陷修复说明、未验证边界和进度保存点。
待做：补齐 T03-03 和 T03-04 的剩余验收后，生成最终发布快照和运行手册。
验收：全部必需任务已验证，原始报告和 SHA-256 固定，剩余风险、未支持能力和后续增强明确记录。
证据：runtime-02,parrot-02

## 限定成果收据

- [x] C01 已建立跨仓库计划、两个独立功能分支和架构设计文档，证据为 `plan-01`。

## 可选增强

- [ ] O01 增加 Scheme 对 protobuf、bincode 和业务 codec 的自动生成工具，不抵扣当前必需范围。
- [ ] O02 增加 Scheme actor 热更新和版本化状态迁移，不抵扣当前必需范围。
