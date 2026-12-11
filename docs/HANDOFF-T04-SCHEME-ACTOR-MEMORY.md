# parrot-scheme-jvm 与 Parrot Akka 双向集成：交接文档

> 生成时间：2026-12-11
> 用途：在新任务中继续 T04（Scheme actor 内存改造与 10% 活跃规模验证）
> **状态更新（2026-12-11）**：**T04 已完成审校、修正与全量验证（证据 `runtime-07`）**

---

## 0A. T04 计划审校结论与最终验收结果（2026-12-11 更新）

按源码逐项审校本文后，保留了“只读共享层 + 分层 COW Globals + 10% 活跃规模探针”的合理方向，并修正了原计划中 5 处不合理/高危设计：

1. **修正第 5.1 / 14 节关于虚拟线程的误判**：当前 `SchemeActorRuntime` 与 `SchemeCallExecutor` 是每 actor 独立 owner 线程阻塞于 `ActorMailbox.take()`，并非在 Akka dispatcher 上运行；因此 **JDK 21 虚拟线程是万级 actor 的必需前提，必须保留**。
2. **修正 `Records.identities` 并发泄漏缺陷**：`2496674` 已将 `Records.install` 放入 `Primitives.SHARED`，但 `Records` 持有非线程安全的可变 `HashMap<String, Type> identities`。已拆分为无状态 `Records.installStateless` 与每 Fiber 懒初始化的 `Records.installPerFiber`。
3. **修正 P4/P6 破坏严格 R6RS 与 `%` 隐藏的问题**：严格程序（`strict == true`）不可对 `String` 键回落到 `globals`；非严格程序必须通过 `hideInternal` 屏蔽 `%` 前缀内部辅助绑定（如 `%hashtable-find`、`%set-current-input-port!`）。
4. **修正 `DEFINE` 误写共享 Cell 隐患并加入只读防护**：`DEFINE` 改为 `Globals.define()`、`SET` 改为 `Env.writable()`，并为 `Engine.STATIC_GLOBALS` 的所有 `Cell` 加上 `readOnly` 防写断言。
5. **基于 1,000 actor 堆剖析补齐两项主要热点优化**：单靠静态原语 + COW 仅降到 56.6 KB/actor（未达 <50 KB）；进一步将 44 个纯 `bootstrap.scm` 过程沉入 `Engine.STATIC_GLOBALS`、拆分无状态/会话端口并懒初始化标准端口、省略 `ImportScope` 零相位 `LinkedHashSet` 分配、将 `(parrot actor)` 直接作为 `NativeLibrary` 注册免除每 actor 解析 `<akka-host>` 后，降至 **28.3–34.2 KB/actor**。

最终实测结果（Apple M5 Pro 15 核、24 GB、macOS 26.7.1、Temurin OpenJDK 21.0.9）：
- **回归验证**：`parrot-scheme-jvm` 全量 **1,438 项**（含 `SharedGlobalsIsolationTest` V1–V9）0 失败；`parrot/interop/jvm` 跨仓库互操作 **50 项** 0 失败。
- **10% 活跃人口规模矩阵**（64B payload、64 并发、每活跃 actor 10 条消息）：
  - 10,000 / 1,000 活跃（`-Xmx12g`）：创建 1.87s，空闲堆 312.9 MB（**30.1 KB/actor**），72,932 msg/s，p50 0.48 ms / p99 1.97 ms，0 失败 / 0 GC。
  - 20,000 / 2,000 活跃（`-Xmx12g`）：创建 2.15s，空闲堆 595.9 MB（**28.9 KB/actor**），110,372 msg/s，p50 0.12 ms / p99 0.84 ms，0 失败 / 0 GC。
  - 50,000 / 5,000 活跃（`-Xmx12g`）：创建 4.97s，空闲堆 1.48 GB（**28.7 KB/actor**），147,559 msg/s，p50 0.19 ms / p99 0.79 ms，0 失败 / 0 GC。
  - 50,000 / 5,000 活跃（`-Xmx6g` 对照改造前失败基线）：创建 4.44s，空闲堆 1.45 GB（**28.3 KB/actor**），141,633 msg/s，p50 0.14 ms / p99 0.93 ms，平台线程 54 条，0 失败 / 0 GC。
- **仓库卫生提示**：`parrot-scheme-jvm` 在 `2496674` 提交中误将 `.mvn-central-settings.xml` 纳入版本跟踪（仅含 Maven Central mirror 配置，无凭据），已在后续整理提交中通过 `git rm --cached` 移出跟踪。
- **Phase 3 极限扩展（10 万至 100 万）**：进一步将全部 48 个 `bootstrap.scm`、会话端口、`Records.Registry` 与 `command-line` 移入 `STATIC_GLOBALS`（`ACTIVE_FIBER` 路由），共享只读 `NativeLibrary` 与 `CompiledProgram` 交互字节码，放宽 `RuntimeSettings.maxActors` 至 `1,000,000`，并修复 100 万压测暴露的 `AkkaSchemeActorSystem.spawnActor` 竞态。单 actor 净堆占用降至 **7.18 KB/actor**，成功跑通 **10 万 / 20 万 / 30 万 / 40 万 / 50 万 / 100 万**（10% 活跃）六档压测（100 万 `-Xmx16g` 空闲堆 7.35 GB、100 万条消息吞吐 227,376 msg/s、p50 0.10 ms / p99 0.84 ms、53 平台线程、0 失败）。详见完整报告 [PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md](PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md)（证据 `runtime-08`）。

---

## 0. 怎么读这份文档

先看第 2 节（仓库状态）和第 8 节（编译错误），再执行第 9 节的补丁清单。
第 5 节解释为什么要做这次改造，第 6 节是目标架构，第 10、11 节是验收方式。
只想知道"现在卡在哪"，直接跳到第 8 节。

---

## 1. 项目目标

parrot-scheme-jvm 是 Parrot 框架的 JVM 侧扩展语言实现。目标是让它与 Parrot 的 Akka actor 体系双向集成。

四条需求，前三条已完成并有测试覆盖：

1. Scheme 代码可以调用、访问 Parrot 中 JVM 侧的 actor 系统（Akka 相关 API）。
2. Scheme 代码可以创建 Akka actor。
3. Scheme 可以作为 Akka actor 的消息处理语言嵌入，即 actor 收到消息时用 Scheme 求值。
4. 上述三点构成双向集成，使 Scheme 嵌入 Parrot 体系。

第四条是前三条的合成结果，不需要额外实现，但需要端到端用例证明。

---

## 2. 仓库与分支状态

| 仓库 | 路径 | 分支 | HEAD | 状态 |
|---|---|---|---|---|
| parrot-scheme-jvm | /Users/error.d/work/parrot/parrot-scheme-jvm | codex/scheme-akka-bidirectional | b8f812f4 | 有未提交改动 |
| parrot | /Users/error.d/work/parrot/parrot | codex/parrot-scheme-akka-interop | 7d933b4a | 干净 |

Scheme 仓库当前 git status --short：

    M core/src/main/java/parrot/lang/scheme/Engine.java
    M core/src/main/java/parrot/lang/scheme/Primitives.java
    ?? .mvn-central-settings.xml

.mvn-central-settings.xml 禁止提交。它是本地 Maven 镜像凭据配置。提交时用 git add 指定具体文件，不要用 git add -A。

两个分支都已配置上游跟踪分支。推送前用 git remote -v 确认远端地址，用户提到过 zshuo336.github.com，实际以 remote 配置为准。

---

## 3. 运行环境

| 项 | 值 |
|---|---|
| JDK（编译与测试） | /opt/homebrew/Cellar/openjdk/21/libexec/openjdk.jdk/Contents/Home |
| JDK 11（备用） | /Users/error.d/Library/Java/JavaVirtualMachines/corretto-11.0.20.1/Contents/Home |
| Maven 配置 | parrot-scheme-jvm/.mvn-central-settings.xml |
| Parrot 侧 Maven 配置 | parrot/interop/jvm/settings-central.xml |
| 系统 | macOS，Apple Silicon |

编译命令：

    export JAVA_HOME=/opt/homebrew/Cellar/openjdk/21/libexec/openjdk.jdk/Contents/Home
    export PATH="$JAVA_HOME/bin:$PATH"
    cd /Users/error.d/work/parrot/parrot-scheme-jvm
    mvn -B -s .mvn-central-settings.xml -q -pl core -DskipTests compile

---

## 4. 已完成的阶段

### 4.1 T01/T02：双向集成实现

- Scheme 侧提供对 Akka actor 的调用与创建能力。
- Scheme 可作为 actor 的消息处理语言。
- Parrot 侧提供对应的 JVM 互操作入口，位于 parrot/interop/jvm。

### 4.2 T03：测试与推送

改造前的全量测试基线，全部通过：

| 模块 | 用例数 |
|---|---|
| core | 1308 |
| akka-api | 6 |
| akka-runtime | 48 |
| cli | 67 |
| 合计 | 1429，失败 0 |

Parrot 侧 Scheme 互操作相关 50 项用例：

    cd /Users/error.d/work/parrot/parrot/interop/jvm
    mvn -B -s settings-central.xml \
      -Dsuites=parrot.protocol.jvm.SchemeInteropSpec,parrot.protocol.jvm.SchemeWireSpec,parrot.protocol.jvm.SchemePathSpec,parrot.protocol.jvm.RegisteredDeliverySpec,parrot.protocol.jvm.BridgeAdminV2Spec \
      scalatest:test

两个仓库已提交并推送过一次。


---

## 5. 当前阶段 T04：Scheme actor 内存改造

### 5.1 用户提出的问题与结论

问题：每个 Scheme actor 里的 VM 是每个 actor 一个吗，它们运行在 Akka actor 的线程里吗？

结论：

- 每个 Scheme actor 持有一个独立的 Fiber（VM 实例），状态包括 globals、userGlobals、栈、端口、调度队列。
- VM 的求值发生在调用 eval 的那个线程上，也就是 Akka dispatcher 线程。VM 是解释执行的状态机，不阻塞、不常驻。
- 因此平台线程数由 Akka dispatcher 决定，与 actor 数量无关。实测 5000 与 10000 个 actor 都只有 25 个平台线程。
- 之前"海量 actor 就要海量线程"的担心，源于把 VM 与线程一一对应。实际一一对应的是 VM 与 actor，线程仍然共享。
- 虚拟线程对此不是必需项。VM 求值不阻塞，占用 dispatcher 线程的时间是 CPU 时间片。虚拟线程能降低阻塞成本，但本次瓶颈在堆内存，不在线程。

结论对应的改造方向：降低单个 Fiber 的堆占用，而不是换线程模型。

### 5.2 内存画像

1000 个空闲 Scheme actor，jcmd GC.class_histogram 采样：

| 对象 | 实例数 | 字节 |
|---|---:|---:|
| java.util.HashMap$Node | 1,420,035 | 45,441,120 |
| Engine$Cell | 1,409,000 | 33,816,000 |
| Primitives$Native | 552,005 | 13,248,120 |
| java.lang.String | 474,783 | 11,394,792 |
| java.util.LinkedHashMap$Entry | 141,683 | 5,667,320 |
| Compiler$Code | 5,346 | 513,216 |
| Engine$Fiber | 1,000 | 176,000 |

单个 Fiber 的规模统计：

    globals      size=698  natives=590
    userGlobals  size=665  natives=567
    knownUnits   =2

三个浪费来源：

1. 每个 actor 重建约 590 个 primitives 过程，每个过程是 Primitives$Native 对象，还带自己的闭包捕获。
2. 每个导入或原生绑定在 globals 里复制一个 Cell 别名。
3. StartUser 把约 665 个可见名字整表复制进 userGlobals，导致 HashMap$Node 与 Cell 双份。

按 1000 actor 折算，单个 actor 约 1.1 MB，其中绝大部分是可共享的只读数据被复制了。

### 5.3 规模基线

无改造前的实测：

| actor 数 | 堆参数 | 完成数 | 平台线程 | 已用堆 |
|---:|---|---:|---:|---:|
| 5,000 | -Xmx4g | 5,000 | 25 | 约 1.07 GB |
| 10,000 | -Xmx4g | 10,000 | 25 | 约 1.85 GB |
| 50,000 | -Xmx6g | 未完成 | 25 | 老年代 100% |

50000 失败时的 GC 统计：

    O 100.00 / M 97.91 / FGC 66 / FGCT 270.125

含义：老年代占满、元空间 97.91%、Full GC 66 次、累计停顿 270 秒。属于典型的存活对象过多导致的 GC 抖动，不是单次分配峰值。

因此目标是先把单个 actor 的常驻内存降一个数量级，再谈 5 万到 10 万规模。


---

## 6. 目标架构

### 6.1 核心思路

把"每个 actor 一份 VM"改成"每个 actor 一份薄覆盖层"。
只读数据（编译器产物、原语过程、bootstrap 导出）在 JVM 级共享一份，可写状态按 actor 分流，写入时才复制。

三层结构：

    ┌─────────────────────────────────────────────┐
    │ JVM 级静态层（只读，全进程一份）             │
    │  - Primitives.shared() 原语过程表            │
    │  - Bootstrap 导出名（map / filter / ...）    │
    │  - Compiler 编译产物（Code 单元）            │
    └─────────────────────────────────────────────┘
                        ▲ 只读引用
    ┌─────────────────────────────────────────────┐
    │ Fiber 级基础层（每 actor 一份，很小）        │
    │  - 端口过程（in / out / current-input ...）  │
    │  - command-line、arguments                   │
    │  - 该 actor 的 session 相关绑定              │
    └─────────────────────────────────────────────┘
                        ▲ 只读引用
    ┌─────────────────────────────────────────────┐
    │ userGlobals 覆盖层（写时复制）               │
    │  - 用户 define 的新绑定                      │
    │  - 被 set! 提升上来的 Cell                   │
    └─────────────────────────────────────────────┘

### 6.2 Globals 的查找与写入语义

查找顺序，先命中先返回：

    local → shared → fallback → primitiveScope(Binding.primitive)

- local：本层新增或提升的绑定
- shared：静态只读表，直接引用，不复制
- fallback：下一层 Globals，用于 userGlobals 落到 Fiber 基础层
- primitiveScope：把 Binding 的 primitive 名解析成过程

写入语义：

- define 新名字 → 写 local
- set! 已有名字 → 先 writable(key)，若命中下层则把一个新 Cell 复制到 local 再改
- 因此两个 actor 对同名变量 set! 互不影响

### 6.3 与改造前的对比

| 维度 | 改造前 | 改造后 |
|---|---|---|
| 原语过程 | 每 actor 重建 590 个 | 全进程一份 |
| 原语 HashMap 节点 | 每 actor 约 590 组 | 一份 |
| 可见名复制 | 每 actor 复制 665 个 Cell | 不再复制，按层回退 |
| Cell 别名 | 每 actor 一份 | 共享，写时才建新 Cell |
| 单 actor 常驻 | 约 1.1 MB | 目标 50 KB 以内 |

### 6.4 分阶段落地顺序

1. 先修类型，让 core 编译通过（第 9 节）。
2. 跑隔离测试，确认语义没坏（第 10 节）。
3. 再引入静态原语表，消除剩下的 590 次复制。
4. 最后做 10% 活跃规模探针（第 11 节）。

第 3 步风险最高，因为要改 Ports.install 的入参类型。前两步先保证正确性。

---

## 7. 代码现状

以下行号对应"HEAD b8f812f4 + 未提交改动"的文件，编辑后会整体偏移，按内容锚点定位。

### 7.1 Primitives.java（已改完）

    private static final Map<String, Value.Procedure> SHARED =
            new Primitives().bindings;

    static Map<String, Value.Procedure> shared() { return SHARED; }

    static Map<String, Value.Procedure> create(Ports.Session io) {
        Map<String, Value.Procedure> result = new HashMap<>(SHARED);
        Ports.install(result, io);
        return result;
    }

构造函数已改为无参 Primitives()，不再安装端口过程。

注意：create 仍然 new HashMap<>(SHARED)，每条 entry 是一个 Node。这是第 6.4 节第 3 步要消除的部分。

### 7.2 Globals（Engine.java，第 133 至 197 行）

第 133 行：

    static final class Globals extends java.util.AbstractMap<Object, Cell> {

字段：

    private final Map<Object, Cell> shared;
    private final Globals primitiveScope;
    private final Map<Object, Cell> local = new HashMap<>();

构造：

    Globals(Map<Object, Cell> shared) { this(shared, null); }
    Globals(Map<Object, Cell> shared, Globals primitiveScope) { ... }

查找（第 153 至 163 行）：

    @Override public Cell get(Object key) {
        Cell cell = local.get(key);
        if (cell != null) return cell;
        cell = shared.get(key);
        if (cell != null) return cell;
        if (primitiveScope != null && key instanceof Binding) {
            String primitive = ((Binding) key).primitive;
            if (primitive != null) return primitiveScope.get(primitive);
        }
        return null;
    }

写时复制（第 181 至 191 行）：

    Cell writable(Object key) {
        Cell cell = local.get(key);
        if (cell != null) return cell;
        Cell inherited = get(key);
        if (inherited == null) return null;
        Cell promoted = inherited.initialized
                ? new Cell(inherited.value) : new Cell();
        local.put(key, promoted);
        return promoted;
    }

entrySet（第 192 至 197 行）只合并 shared 与 local，没有 fallback。

### 7.3 Env（Engine.java，第 198 行起）

    private static final class Env {
        final Cell[] locals;
        final Env parent;
        final Globals globals;
        Env(Globals globals) { this.parent = null; this.globals = globals; locals = new Cell[0]; }
        Env(Env parent, int count) {
            ResourceBudget.allocate(32); ResourceBudget.array(count,8);
            this.parent = parent; globals = parent.globals; locals = new Cell[count];
            for (int i = 0; i < count; i++) locals[i] = new Cell();
        }

Env 已经接受 Globals，第 221 行的 global(name) 走的是 globals.writable(name)。


### 7.4 StartUser / StartCode（第 282 至 297 行）

    private static final class StartUser implements Target {
        final Libraries.Program program;
        final Map<Object, Cell> bootstrap;
        final java.util.Set<String> visible;
        StartUser(Libraries.Program program, Map<Object, Cell> bootstrap) {
            this.program = program; this.bootstrap = bootstrap; visible = new java.util.HashSet<>();
            for (Object key : bootstrap.keySet()) if (!((String)key).startsWith("%")) visible.add((String) key);
            visible.addAll(Bootstrap.EXPORTS);
        }
    }

    private static final class StartCode implements Target {
        final Compiler.Code code;
        final Map<Object, Cell> globals;
        final boolean library;
        StartCode(Compiler.Code code, Map<Object, Cell> globals) { this(code,globals,false); }
        StartCode(Compiler.Code code,Map<Object, Cell> globals,boolean library) { ... }
    }

visible 在整个文件里只在第 1126 行被使用一次，用于整表复制。第 998 行的 visible 是 snapshot() 里的局部变量，同名但无关。

### 7.5 Fiber（第 795 行起）

第 802 行，两个字段都是 Map：

    private final Map<Object,Cell> globals=new HashMap<>(), userGlobals=new HashMap<>();

第 825 至 829 行是构造重载，第 829 行开始是主构造：

    private Fiber(Libraries.Program program,long budget,AtomicBoolean cancelled,List<String> commandLine,
                  java.util.function.LongSupplier clock,
                  boolean retainExpansionResources,boolean interactive) {
        if (budget <= 0) throw new IllegalArgumentException("Instruction budget must be positive");
        this.resources = ResourceBudget.current()==null
              ? new ResourceBudget(resourceLimits,new Source.Span("<expansion>",0,0,1,1)) : ResourceBudget.current();
        this.budget=budget; this.cancelled=Objects.requireNonNull(cancelled); this.clock=Objects.requireNonNull(clock);
        List<String> arguments=commandLine;
        this.program=program; this.retainExpansionResources=retainExpansionResources; this.interactive=interactive;
        code = program.code;

第 838 至 880 行是原语、端口、command-line 写入 globals 的部分，本次未能完整读取。
接手时先执行：

    sed -n '838,900p' core/src/main/java/parrot/lang/scheme/Engine.java

关注三件事：

1. globals.put 写入的键是 String 还是 Binding。
2. Primitives.create(session) 的返回值如何并入。
3. Ports.install 或等价调用接收的是 Map 还是别的类型。

这三处的结论决定第 9 节 P4 的具体写法。


---

## 8. 编译状态：当前不通过

编译命令：

    export JAVA_HOME=/opt/homebrew/Cellar/openjdk/21/libexec/openjdk.jdk/Contents/Home
    export PATH="$JAVA_HOME/bin:$PATH"
    cd /Users/error.d/work/parrot/parrot-scheme-jvm
    mvn -B -s .mvn-central-settings.xml -q -pl core -DskipTests compile

编译器报 4 处错误：

| 行 | 错误 |
|---|---|
| 173 | computeIfAbsent 与非泛型 AbstractMap 默认方法擦除冲突 |
| 867 | new Env(globals) 参数类型不匹配 |
| 1309 | new Env(evaluationGlobals) 参数类型不匹配 |
| 1545 | new Env(start.globals) 参数类型不匹配 |

根因只有一个：Globals 类已经成形，但 Fiber 仍用 Map 存 globals，StartUser 与 StartCode 仍声明为 Map。
把这三处统一成 Globals，4 个错误一起消失。

第 173 行的冲突要单独处理，原因是声明成了 Function<Object, Cell>，与 Map 接口默认方法的签名擦除后不一致。

---

## 9. 实施补丁清单

按顺序做，每步只改一处，改完整体编译一次。

### P1 修 computeIfAbsent 签名（第 173 行）

把

    @Override public Cell computeIfAbsent(Object key, java.util.function.Function<Object, Cell> mapping) {

改成

    @Override public Cell computeIfAbsent(
            Object key,
            java.util.function.Function<? super Object, ? extends Cell> mapping) {

方法体保持不变：

    Cell existing = get(key);
    return existing != null ? existing : local.computeIfAbsent(key, mapping);

### P2 Globals 增加 fallback 层

字段：

    private final Globals fallback;

构造函数改为三个：

    Globals(Map<Object, Cell> shared) { this(shared, null, null); }
    Globals(Map<Object, Cell> shared, Globals primitiveScope) { this(shared, primitiveScope, null); }
    Globals(Map<Object, Cell> shared, Globals primitiveScope, Globals fallback) {
        this.shared = shared;
        this.primitiveScope = primitiveScope;
        this.fallback = fallback;
    }

snapshot 保留 fallback：

    Globals snapshot() {
        Globals copy = new Globals(shared, primitiveScope, fallback);
        copy.local.putAll(local);
        return copy;
    }

get 增加一层，位置在 shared 之后、primitiveScope 之前：

    cell = shared.get(key);
    if (cell != null) return cell;
    if (fallback != null) {
        cell = fallback.get(key);
        if (cell != null) return cell;
    }

注意 fallback 链只有一层，globals.fallback 为 null，不会递归。

### P3 entrySet 支持 fallback

用私有递归收集，保证优先级 local > shared > fallback：

    private void collect(Map<Object, Cell> into) {
        if (fallback != null) fallback.collect(into);
        into.putAll(shared);
        into.putAll(local);
    }

    @Override public java.util.Set<Entry<Object, Cell>> entrySet() {
        Map<Object, Cell> merged = new java.util.LinkedHashMap<>();
        collect(merged);
        return merged.entrySet();
    }

entrySet 只在调试快照和 procedureName 里用，不在热路径。

### P4 Fiber 字段与构造

第 802 行改为：

    private Globals globals;
    private Globals userGlobals;

注意去掉 final，因为构造末尾才赋值。

构造体内第 838 至 880 行的写法，按现场读到的内容二选一：

方案 A，最小改动，保留原逻辑：

    Map<Object, Cell> seed = new HashMap<>();
    ...原来的 globals.put 全部改成 seed.put...
    this.globals = new Globals(Map.copyOf(seed));
    this.userGlobals = new Globals(this.globals.shared, this.globals, this.globals);
    targets.push(new StartUser(program, this.globals));
    current = new Frame(Bootstrap.CODE, new Env(this.globals));

方案 B，彻底去掉复制，推荐：

    this.globals = Engine.STATIC_GLOBALS;      // 静态只读层，见 P10
    this.globals.localPutAll(perFiberEntries);  // 只放端口、command-line 等
    this.userGlobals = new Globals(this.globals.shared, this.globals, this.globals);

方案 A 先让编译和语义通过，方案 B 在第 6.4 节第 3 步做。

userGlobals 的三个实参含义：shared 与基础层共用同一张静态表，primitiveScope 指向基础层，fallback 也指向基础层。

### P5 StartUser 与 StartCode 改用 Globals

StartUser 去掉 visible：

    private static final class StartUser implements Target {
        final Libraries.Program program;
        final Globals bootstrap;
        StartUser(Libraries.Program program, Globals bootstrap) {
            this.program = program;
            this.bootstrap = bootstrap;
        }
    }

StartCode：

    final Globals globals;
    StartCode(Compiler.Code code, Globals globals) { this(code, globals, false); }
    StartCode(Compiler.Code code, Globals globals, boolean library) {
        this.code = code; this.globals = globals; this.library = library;
    }

### P6 删除可见名整表复制（第 1121 至 1129 行）

删掉这两行：

    Map<Object, Cell> user = userGlobals;
    for (String nameToCopy : start.visible) user.put(nameToCopy, new Cell(start.bootstrap.get(nameToCopy).get(span)));

保留：

    installGlobals(units, userGlobals, start.bootstrap, span);
    for (int i = units.size() - 1; i >= 1; i--) targets.push(new StartCode(units.get(i), userGlobals, true));
    enterCode(new StartCode(units.get(0), userGlobals, units.size() > 1));

严格程序仍能读到导出名，靠 userGlobals 的 fallback 层回落到基础层，不需要复制。

### P7 installGlobals 改签名（第 1568 行）

    private static void installGlobals(
            List<Compiler.Code> units,
            Globals user,
            Globals bootstrap,
            Source.Span span) {

        for (Compiler.Code unit : units)
            for (Binding binding : unit.globals.values()) {
                if (binding.primitive == null
                        && binding.syntax == null
                        && binding.transformer == null)
                    user.putIfAbsent(binding, new Cell());
            }
    }

原来的 primitive 分支删掉。Binding 的 primitive 解析由 Globals.get 的 primitiveScope 完成，不需要提前拷 Cell。

bootstrap 参数保留，避免改动全部调用点，实际不再使用。

### P8 eval 环境复制（第 1305 行）

    Globals evaluationGlobals = userGlobals.snapshot();
    installGlobals(List.of(evaluated), evaluationGlobals, globals, span);
    if (dependencies.isEmpty())
        current = new Frame(evaluated, new Env(evaluationGlobals));

### P9 校验 SET 指令走写时复制

第 1384、1391、1397 行都有 cell.set(...)。
确认取 cell 的语句是 current.env.global(name) 或等价的 writable 路径。
如果是直接 env.globals.get(name)，改成：

    Cell cell = current.env.writable(instruction.arg, span);

写时复制是这套设计正确性的关键。漏一处，两个 actor 的全局变量就会互相污染。

### P10 静态原语层（可选，第二阶段）

目标是把 Primitives.create 的整表复制也去掉。

    static final Map<Object, Cell> STATIC_GLOBALS = buildStatic();

    private static Map<Object, Cell> buildStatic() {
        Map<Object, Cell> result = new HashMap<>();
        for (Map.Entry<String, Value.Procedure> entry : Primitives.shared().entrySet())
            result.put(entry.getKey(), new Cell(entry.getValue()));
        return Map.copyOf(result);
    }

端口过程仍然每 Fiber 一份，写到 globals.local。


---

## 10. 验证计划

### 10.1 隔离性用例（必须新增）

放在 core 模块测试目录，覆盖改造引入的每一处语义变化。

| 编号 | 用例 | 断言 |
|---|---|---|
| V1 | 两个 actor 对同名全局变量 set! | 各自读到自己的值，互不影响 |
| V2 | 两个 actor 的端口 | current-input 与 current-output 互不串 |
| V3 | eval 复制环境 | 子环境修改不回流父环境 |
| V4 | command-line | 每个 actor 读到自己的参数 |
| V5 | 导出名可见性 | map、filter、fold-left 在严格程序里仍可调用 |
| V6 | 原语共享后行为 | 同一原语在多个 actor 并发调用结果一致 |
| V7 | 写时复制身份 | set! 之后 local 里的 Cell 与原共享 Cell 不是同一个对象 |

V1 和 V7 是本次改造的核心，失败即说明写时复制没接对。
V5 是删除可见名复制后最容易回归的点。

### 10.2 全量回归

    cd /Users/error.d/work/parrot/parrot-scheme-jvm
    mvn -B -s .mvn-central-settings.xml test

通过标准：core 1308、akka-api 6、akka-runtime 48、cli 67，合计 1429，失败 0。

### 10.3 Parrot 侧回归

    cd /Users/error.d/work/parrot/parrot-scheme-jvm
    mvn -B -s .mvn-central-settings.xml -q -DskipTests install
    cd /Users/error.d/work/parrot/parrot/interop/jvm
    mvn -B -s settings-central.xml \
      -Dsuites=parrot.protocol.jvm.SchemeInteropSpec,parrot.protocol.jvm.SchemeWireSpec,parrot.protocol.jvm.SchemePathSpec,parrot.protocol.jvm.RegisteredDeliverySpec,parrot.protocol.jvm.BridgeAdminV2Spec \
      scalatest:test

通过标准：50 项全绿。这一步同时验证了需求 1 到 4 的端到端路径没有被内存改造破坏。

---

## 11. 10% 活跃容量探针

### 11.1 探针位置

    parrot-scheme-jvm/akka-runtime/src/test/java/parrot/lang/scheme/akka/runtime/SchemeActivePopulationProbe.java

### 11.2 参数

| 参数 | 含义 |
|---|---|
| totalActors | 创建总数 |
| activePercent | 活跃比例，默认 10 |
| messagesPerActiveActor | 每个活跃 actor 的消息数 |
| payloadBytes | 消息负载大小 |
| concurrency | 投递并发度 |
| -Xmx | 堆上限 |

### 11.3 指标

创建阶段：

- actor 创建耗时
- 空闲态已用堆、committed heap、RSS
- 平台线程数

活跃阶段：

- 完成数、失败数、拒绝数
- 吞吐（消息/秒）
- p50、p95、p99、max 延迟
- GC 次数、GC 总时间
- 峰值堆、结束时堆

### 11.4 规模矩阵

| 总 actor | 活跃 | 消息/活跃 | 建议堆 |
|---:|---:|---:|---|
| 10,000 | 1,000 | 10 | -Xmx12g |
| 20,000 | 2,000 | 10 | -Xmx12g |
| 50,000 | 5,000 | 10 | -Xmx12g |

每轮记录实际 JVM 参数、机器负载、是否出现 OOM、是否触发 Full GC 风暴。

### 11.5 判定标准

- 5 万总规模、5 千活跃要能跑完，无 OOM。
- 单 actor 空闲常驻目标 50 KB 以内。
- p99 延迟不因总数增加而线性劣化，说明活跃集合与总量解耦。

做到这三条，再向 10 万二分探顶。

---

## 12. 进度跟踪

项目跟踪文件，均是人工维护的 JSON 与 Markdown：

    docs/TASKS.md
    docs/EXECUTION-PLAN.md
    docs/progress/config.json
    docs/progress/current.json
    docs/progress/scope.json

T04 建议拆成五项：

- T04-01 内存画像与共享原语层
- T04-02 分层 globals 与写时复制
- T04-03 共享编译产物与延迟 VM 激活
- T04-04 10% 活跃容量与性能验证
- T04-05 文档、证据与进度收口

收口命令：

    cd /Users/error.d/work/parrot
    python3 tools/progress_tracker.py --root . sync-plan
    python3 tools/progress_tracker.py --root . check
    python3 tools/progress_tracker.py --root . checkpoint --note "T04 内存改造"
    python3 tools/progress_tracker.py --root . export \
      --output docs/progress/PROJECT_TODO_OFFLINE_20.html

---

## 13. 工具环境现状

新任务如果拿到 exec 或 shell 工具，直接用，不要看本节。

如果拿不到，只能走 computer use，实测结论：

- 系统终端 app（com.apple.Terminal）被 computer use 权限策略拒绝，报 not allowed for safety reasons。
- VS Code 集成终端可用，是唯一能跑命令的通道。
- 用法：cua.getApp("com.microsoft.VSCode")，点击终端区域坐标，再 paste 命令，最后 pressKey("Return")。
- paste 多行文本可靠，但结尾需要再补一次 Return 才会真正执行，判断依据是出现新的提示符。
- 屏幕输出用 getScreenshot 读取，长输出建议 clear 后分段 sed -n 打印。

---

## 14. 未验证与风险

| 项 | 状态 |
|---|---|
| core 能否编译 | 当前不能，见第 8 节 |
| Fiber 构造第 838 至 880 行 | 未完整读取，方案 A 与 B 需要现场定 |
| Ports.install 入参类型 | 未确认，影响 P10 |
| SET 是否已走 writable | 未确认，影响正确性 |
| 共享原语后并发安全 | 未验证，Cell 本身可变，需确认原语过程无内部可变状态 |
| 5 万规模 | 改造前失败，改造后未测 |
| 虚拟线程方案 | 已排除，瓶颈在堆不在线程 |

风险最高的是共享原语层的并发安全。原语过程是 Value.Procedure，如果某个 Native 内部持有可变状态，共享会引入跨 actor 干扰。P10 落地前要先扫一遍 Primitives 里带状态的实现。

---

## 15. 新任务启动检查清单

1. cd 到 parrot-scheme-jvm，确认分支是 codex/scheme-akka-bidirectional，git status 里只有 Engine.java 与 Primitives.java 被修改。
2. 执行第 8 节的编译命令，复现 4 个错误。
3. 读 838 至 900 行，确定 Fiber 构造写法。
4. 按 P1 到 P9 顺序打补丁，每步编译。
5. 编译通过后新增 V1 到 V7 用例。
6. 跑全量 1429。
7. install 后跑 Parrot 侧 50 项。
8. 做第 11 节探针，记录三档规模数据。
9. 更新第 12 节进度文件，导出离线页面。
10. 提交两个仓库，显式排除 .mvn-central-settings.xml。

---

文档结束。第 8 节的 4 个编译错误是唯一的硬阻塞，其余都在等这一步。

