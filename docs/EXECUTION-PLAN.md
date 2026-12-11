# 完整执行计划

本计划覆盖两个独立 Git 仓库。parrot-scheme-jvm 分支为 codex/scheme-akka-bidirectional，负责 Java 11 Scheme API、Akka runtime、codec、capability 和测试。parrot 分支为 codex/parrot-scheme-akka-interop，负责 Akka 2.6.20、Scala 2.13 的 Bridge、Wire、组件生命周期、Receptionist、trace 和 Parrot 互操作。跨仓库任务只有在两边候选版本都可定位时才进入完整验收。

### T00-01 需求、仓库和分支基线
状态：已验证
实现：确认工作区包含 /Users/error.d/work/parrot/parrot-scheme-jvm 和 /Users/error.d/work/parrot/parrot。在两个仓库分别创建 codex/scheme-akka-bidirectional 和 codex/parrot-scheme-akka-interop。记录用户四项需求、交付范围、版本边界和未授权的额外范围。
验证：执行 git -C ... status --short --branch、git -C ... branch --show-current 和 git -C ... log -1 --oneline，确认两个仓库分支独立存在。检查任务清单覆盖创建 actor、访问 Akka、Scheme handler 和双向 Parrot 集成。
退出：基线报告记录两个仓库路径、分支、HEAD、工作区状态和任务映射。

### T00-02 现有代码合同和技术约束盘点
状态：已验证
实现：以 parrot-scheme-jvm/core 的 Engine、Interaction、Fiber、NativeLibrary、HostCallContext、PendingToken 为 Scheme 边界。以 parrot/interop/jvm 的 BridgeActor、ParrotTransportExtension、ComponentSpi、AdminPort、ReceptionistBridge、CausalTrace 为 Parrot JVM 边界。
验证：确认 Scheme VM 的 owner thread 要求、Interaction 单次求值限制、pending completion 规则、Akka 2.6.20 和 Scala 2.13 版本、Parrot Wire binary type key、已有 route、admin 和 trace 语义。
退出：架构文档和任务清单引用真实类和路径，未将模拟接口当作现有能力。

### T01-01 Scheme Akka API 和 Maven 模块
状态：已验证
实现：
1. 在 parrot-scheme-jvm/pom.xml 增加 akka-api 和 akka-runtime 模块。
2. akka-api 使用 Java 11，定义 ActorHandle、SchemeMessage、SchemeActorSystem、SchemeBehavior、SpawnOptions、ReceptionSubscription 和 SchemeParrotPort。
3. akka-runtime 使用统一 Akka 和 Scala 版本，封装 ActorSystem、ActorRef、Scheduler 和 Receptionist。
4. 公开 Java API 不暴露 Parrot 工程内部 Scala case class。
验证：执行 Maven compile、API binary inspection 和独立 Java embedding 示例。检查模块边界和依赖树没有反向依赖。在 Corretto 11.0.20.1 上运行 `examples/akka/AkkaSchemeExample`，输出 `total=42`。
退出：普通 Java 应用可以创建、查询和关闭一个绑定，Parrot adapter 可以只依赖公开接口。

### T01-02 消息模型、codec 和 capability
状态：已验证
实现：实现 MessageEnvelope、SchemeMessageCodec、CodecRegistry、raw bytevector、UTF-8、canonical Scheme datum 和业务 codec 注册。用 Value.HostType 创建 actor、system、cancellable、context 和 reply capability。为每个句柄记录 owner、generation、local/remote、操作权限和退休状态。
验证：覆盖空值、最大长度、非法 type key、非法 UTF-8、未知 codec、codec exception、类型不匹配、跨 actor capability、重复 stop 和退休句柄。`SchemeMessageBoundaryTest` 3 项固定消息边界，`BuiltinCodecBoundaryTest` 5 项固定 codec 边界，`CapabilityLifecycleTest` 4 项固定每 actor registry 的所有权、手写假句柄和关闭失效。
退出：所有跨边界数据都有显式 type key 和大小限制，任意不合法输入产生确定的 Scheme 或协议错误。

### T01-03 SchemeActorRuntime 线程、mailbox 和 Fiber 驱动
状态：已验证
实现：实现 SchemeActorRuntime、单线程 owner executor、固定入口 handler、持久 Interaction、有界 mailbox 和 runtime 状态机。Akka receive 只完成校验、trace 捕获和入队。runtime executor 负责 Interaction.start、pump、awaitWork、pending 恢复和结果投递。
验证：使用 Akka TestKit 让连续消息跨 dispatcher thread 到达，记录 Engine owner thread。覆盖消息顺序、队列满、取消、Fiber WAITING、Fiber failure 和 executor shutdown。
退出：没有任何 Akka dispatcher 被 Scheme 求值阻塞，单 actor 内消息保持顺序，VM 操作不会跨 owner thread。

### T01-04 本地 Akka tell、ask、reply 和 scheduler
状态：已验证
实现：注册 akka actor native library。actor-ask 使用 AskPattern 和 HostCallContext.pending。将 future、timeout、cancel、resource close 和 late completion 绑定到同一个 PendingToken。将当前消息和 reply target 置于 invocation context。
验证：Java actor 和 Scheme actor 互相 tell、ask、reply。覆盖成功、多值、timeout、cancel、actor stopped、unknown message、重复 reply 和 callback 线程。
退出：每个调用只产生一次 terminal completion，Scheme 可以继续处理下一个消息，超时和取消均释放底层资源。

### T01-05 本地 actor 创建和监督
状态：已验证
实现：实现 actor-spawn 和受管理子树。每个子 actor 绑定一个 SchemeActorRuntime。SpawnOptions 当前只接受 STOP，RESUME、RESTART 和 ESCALATE 在构造时明确拒绝。
验证：创建子 actor、父停止、子停止、初始化失败、handler assertion、handler 失败退休和 host timeout。
退出：创建的 actor、句柄、scheduler 和 pending operation 都有明确 owner 和生命周期，STOP 结果与配置一致。

### T02-01 Parrot adapter contract 和路径模型
状态：已验证
实现：在 parrot/interop/jvm 中增加 parrot.protocol.jvm.scheme 包和 SchemeParrotPort 实现。解析 parrot://node/jvm/user/...、本地 /user/...、ComponentRoutes path 和 remote Parrot path。将协议错误转换为公开 Java SchemeActorError。
验证：对合法和非法路径做表格驱动测试，确认 local route、remote route、unknown node、empty path 和 reserved segment 的行为。
退出：Scheme 仓库只看到 Java port，Parrot 仓库内部使用 BridgeActor 和 ParrotTransportExtension。

### T02-02 BridgeActor 和 Wire 双向消息桥
状态：已验证
实现：Scheme ask、tell、deliver 分别映射到 BridgeActor.Ask、Tell、BridgeDeliver。保留 correlation id、type key、payload、trace parent、deadline 和 reply path。复用现有 Wire handshake、frame limit 和 RegisteredDelivery。
验证：在 JVM 内和真实 Netty 回环中验证 Scheme ask、tell、deliver，覆盖 reply、reply error、actor-not-found、timeout、overloaded、delivery completion 和错误终帧隔离。
退出：JVM 本地桥和 Netty 回环双向调用在同一候选版本中成功，所有异常均能回到原始 correlation id。Rust 进程、TLS 和 reconnect 在 T03-03 验收。

### T02-03 ComponentSpi、AdminPort 和组件生命周期
状态：已验证
实现：新增 Scheme artifact manifest 和 ComponentSpi wrapper。启动时创建 classloader、codec registry、runtime 和 readiness barrier。复用 AdminPort 执行 deploy、drain、stop、status，复用 ComponentRoutes 做 route publish 和 retire。
验证：启动失败、版本替换、旧实例 drain、deadline、aborted、PostStop、classloader close、句柄撤销和 route collision。
退出：readiness 前不可路由，drain 后不可接收新 route 请求，停止后 VM、actor subtree、pending operation 和 classloader 都完成回收。

### T02-04 Receptionist、CausalTrace 和运行指标
状态：已验证
实现：复用 ReceptionistBridge 实现 register、find、snapshot 和 listing diff。复用 CausalTrace.Parent 写入 Bridge message 和 Wire prefix。RuntimeStats 提供 mailbox、accepted、rejected、completed 和 failed 计数快照。
验证：注册和注销事件、同一个 JVM 内的跨 actor trace、Netty 回环中的 trace 前缀、trace 缺失和指标边界。
退出：宿主侧订阅可以观察服务变化，JVM 内 trace parent 连续，指标维度有界。跨进程 trace、日志和连接指标留到 T03-03。

### T03-01 Core、Akka API 和 runtime 测试
状态：已验证
实现：在 Scheme 仓库增加 codec、capability、PendingToken、runtime、Akka TestKit 和 embedding tests。为每个测试批次固定仓库 HEAD、JDK、Akka、Scala、Maven 和命令。
验证：运行 core 现有测试、Akka 模块测试、独立 Java 示例和错误边界测试。保留报告原件和摘要。
退出：测试覆盖线程归属、顺序、异步恢复、STOP 监督、生命周期、资源边界和 API 合同。

### T03-02 Parrot JVM 双向互操作测试
状态：已验证
实现：在 Parrot 分支增加 Scheme actor fixture、手写 Wire 对端 fixture、真实 Netty 回环和管理 fixture。复用现有 interop/jvm/src/test/scala/parrot/protocol/jvm 基础设施。
验证：执行 Parrot 到 Scheme、Scheme 到 Parrot、本地 route、Netty 回环 remote route、REPLY、REPLY_ERR、delivery、Receptionist、Admin、trace 前缀和对端连接替换后的远程 ASK 场景，共 44 项相关套件。
退出：每个 JVM 和 Netty 用户流程与同一候选版本、测试环境和原始报告关联。真实 Rust 对端、TLS 和 reconnect 在 T03-03 验收。

### T03-03 故障、资源、重连和性能验证
状态：已验证
实现：在 `AkkaSchemeFaultTest` 建立故障矩阵，覆盖 ASK 超时、退休句柄、并发 ASK、无限循环、delivery receipt 和两万条持续 ASK 准入。用真实 Rust 进程验证明文与 mTLS 两条部署链路，mTLS 增加证书 CN 与节点身份不一致的负例。用真实 Netty 对端关闭连接验证 owned reconnect chain 的恢复。用 `SchemeAkkaLoadProbe` 采样本地吞吐和延迟分位。
验证：执行完整 Scheme 全量测试、Parrot 相关套件、两个真实 Rust 进程测试和五轮负载探针。最终 Scheme 全量 1429 项，Parrot 相关套件 50 项。持续负载早期发现 `SchemeActorRuntime.offer` 三次读取 volatile 状态导致偶发误拒，改为单次快照后连续 20 轮两万条零失败。资源与生命周期补充 `SchemeResourceLimitTest` 5 项、`AkkaMailboxContractTest` 5 项、`SchemeDrainContractTest` 3 项和 `SchemeActorScaleTest` 1 项。drain 超时残留缺陷修复后，超时路径异步关闭 runtime。mailbox 循环从公共 ForkJoinPool 移回 owner 线程后，300、500、1000、2000、4000 个 actor 均完成。owner 在 JDK 21 上改为虚拟线程，1 万个 Scheme actor 全部完成且平台线程为 25，每个 actor 仍约占 170 KB 堆，5 万个在 6 GB 堆下未完成。`SchemeFanOutProbe` 在 1、16、256 actor 规模下记录吞吐和延迟，256 actor 为 31379 条每秒。
退出：故障、TLS 身份、断线重连和持续负载均有明确结果与回归测试。性能数据限定为 Apple M2、8 核、macOS 14.6.1、OpenJDK 21、64 字节 payload、64 并发下两万条消息的单机短时基线。

### T03-04 SDK、示例、安装和升级回滚
状态：已验证
实现：SDK 拆分为 `lib/` 与 `lib-akka/`，新增 `examples/akka` 可运行示例，`THIRD-PARTY.json` 记录 core、Akka 和 CLI 三种依赖 scope，补齐 Akka、config、scala-java8-compat、slf4j 许可。更新 `docs/JAVA-SDK.md`、`examples/README.md`、`tools/package_sdk.py`、`tools/prepare_offline_maven.py` 和 `examples/check.py`。
验证：从当前提交重建 SDK ZIP 并校验 SHA256SUMS，在干净解压目录运行 14 项示例检查。用 v0.2.7 标签真实构建旧版 SDK，执行 0.2.7 → 0.2.8 → 0.2.7 升级回退，三个阶段数据逐条累积且可读回。
退出：SDK、示例、许可清单、安装说明和跨版本升级回退均可由解压目录和固定摘要复核，Parrot gateway 已通过真实 Rust 进程部署同一 Scheme 组件。

### T03-05 最终需求审计和发布收口
状态：已验证
实现：把四项用户需求映射到实现类、Scheme binding、Wire 流程、测试批次和文档，写入架构设计第 19 节。审计两个分支的提交、远程推送状态、未提交文件、证据报告、摘要和已知限制。
验证：运行 tracker check、Scheme 全量 1428 项、Parrot 相关套件 50 项、真实 Rust 明文与 mTLS 进程测试 2 项和 JDK 11 示例，导出离线进度页并复核证据 SHA-256。
退出：全部必需任务已验证，TLS、重连、性能和未覆盖边界分别记录，发布候选由两个最终 HEAD 与证据批次固定。

### T04-01 计划审校、并发安全与只读共享原语层
状态：已验证
实现：审校 T04 交接计划并修正并发与架构偏差：保留 JDK 21 虚拟线程 owner；拆分 `Records.identities` 为每 Fiber 懒初始化表；拆分 `Ports`/`PortOperations` 无状态与会话原语并懒初始化标准端口；在 `Engine.STATIC_GLOBALS` 中以 `Cell.readOnly` 冻结所有无状态原语和 15 个 `ControlProcedure`。
验证：确认无状态原语无可变共享状态，只读 `Cell` 拒绝写操作，`core` 及全量 5 个模块编译通过。
退出：共享原语层线程安全且不可变，单个 Fiber 不再复制无状态原语表。

### T04-02 分层 Globals、写时复制与严格可见性隔离
状态：已验证
实现：修复 `Globals.computeIfAbsent` 签名冲突并增加 `fallback` 与 `hideInternal`；区分严格 R6RS 程序与非严格脚本的可见性并隐藏 `%` 内部名；`DEFINE` 走 `Globals.define()`、`SET` 走 `Env.writable()`、`eval` 走 `userGlobals.snapshot()`；删除 `StartUser` 与 `installGlobals` 的全表复制。
验证：新增 `SharedGlobalsIsolationTest` 9 项（V1–V9）并通过 `parrot-scheme-jvm` 全量 1,438 项与 `parrot/interop/jvm` 50 项互操作测试。
退出：所有隔离、写时复制、严格可见性与跨仓库互操作契约全绿。

### T04-03 全量 Bootstrap/NativeLibrary 静态共享与字节码复用
状态：已验证
实现：完成 Phase 2 与 Phase 3 优化：全部 48 个 `bootstrap.scm` 过程、会话端口、`Records.Registry` 与 `command-line` 迁入只读 `Engine.STATIC_GLOBALS`（`ACTIVE_FIBER` 路由）；懒初始化 `Ports.Session` 与 `Debugger`；`ImportScope` 省略默认 `{0}` 相位集合；`SchemeHostLibrary.SHARED_ACTOR_LIBRARY` + `NativeLibrary` 缓存只读 `Binding`/`Cell`；新增 `Engine.compile` 共享交互式 `CompiledProgram` 字节码，并将 `RuntimeSettings.maxActors` 上限放宽至 `1,000,000`。
验证：重跑 Scheme 全量 1,513 项（1,438 单元 + 75 CLI 集成）、Parrot 50 项与 1,000 actor 堆剖析，单 actor 堆占用从 56.6 KB 降至 12.6 KB（50 万规模净增量 7.22 KB/actor）。
退出：单 actor 堆占用较目标 50 KB 再降 7 倍，且不破坏任何 R6RS 或 Parrot 行为。

### T04-04 10 万至 100 万（10% 活跃）规模与延迟解耦验证
状态：已验证
实现：运行 `SchemeActivePopulationProbe`，覆盖 100k / 200k / 300k / 400k / 500k（`-Xmx14g`）与 1,000,000（`-Xmx16g`）六档总规模（10% 活跃、每活跃 actor 10 条 64B 消息、64 并发），修复 100 万压测暴露的 `AkkaSchemeActorSystem.spawnActor` 竞态，并保留 Phase 2 的 10k/20k/50k（`-Xmx12g` & `-Xmx6g`）对照记录。
验证：1,000,000 actor（100,000 活跃）61.51s 完成创建，空闲堆 7.35 GB（7.18 KB/actor），1,000,000 条消息吞吐 227,376 msg/s，p50 0.10 ms / p99 0.84 ms，平台线程 53 条，2 次年轻代 GC（202 ms），0 失败。
退出：10 万至 100 万六档全量无 OOM 完成，堆呈线性扩展、延迟与总规模完全解耦。

### T04-05 性能报告、证据与进度收口
状态：已验证
实现：撰写 `docs/PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md`，归档 `runtime-07`/`runtime-08` 证据，更新任务清单、执行计划、交接文档与进度元数据。
验证：执行 `progress_tracker.py sync-plan`、`check` 并导出 `docs/progress/PROJECT_TODO_OFFLINE_22.html`。
退出：追踪校验零告警，性能报告与证据 SHA-256 完整对应。
