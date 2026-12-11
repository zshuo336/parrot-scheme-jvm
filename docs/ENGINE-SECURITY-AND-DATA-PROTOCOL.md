# parrot-scheme-jvm 安全执行分级、可配置白名单 Engine 与 Datum 数据协议设计

- **所属仓库**：`parrot-scheme-jvm`（语言与 VM 内核级能力）
- **目标版本**：`0.2.8+`（Java 11+）
- **定位**：定义 `parrot-scheme-jvm` 内核的 **同像性（Homoiconicity）纯数据协议**、**四级可配置安全模式（L0 – L3）** 以及 **面向远程代码/策略受限执行的强保护 `Engine`（字节码指令白名单 Verifier + 库/原语精细白名单 + 逻辑资源硬熔断）**。
- **应用层落地**：Merak / Merak-FSM / Parrot 业务层的 `+datum` Wire 双协议、配置 DSL 与 `/user/merak-eval` 组件设计见 `merak/docs/SCHEME-DATA-AND-CONFIG-DESIGN.md`。

---

## 1. 背景与核心原则

Lisp / Scheme 的核心理念是**数据即代码、代码即数据（Homoiconicity）**：
- 作为**纯数据格式（S-Expression / R6RS Datum）**，它天然支持原生注释（`;`、`#|...|#`、`#;(...)`）、符号（Symbol）、精确大整数与有理数（`1/3`、`10^100`）、原生字节向量（`#vu8(...)`），且 `parrot-scheme-jvm` 已内置有界无求值的 `Reader.readDatum(name, text, ResourceLimits)` 与 `Printer.render(value, false)`。
- 作为**可传输、可远程执行的安全移动代码（Mobile Code）**，业务方（如动态风控规则、查询过滤/投影函数、路由谓词、可计算配置求值）需要在不可信或半可信边界传输 Scheme 程序并在执行侧安全运行。

为避免把同像性误做成远程代码执行（RCE）漏洞，内核强制贯彻两条铁律：
1. **安全模式显式分级（Fail-Closed）**：纯数据解析与受限代码执行严格隔离；远程代码执行必须显式配置安全策略，默认拒绝高危能力。
2. **字节码与导入双重白名单**：不能仅依赖源码级 AST 扫描（可能被卫生宏或 `rename` 绕过），必须在**库导入解析层（`Libraries`）**与**编译后字节码层（`Compiler.Code`）**实施不可绕过的双层白名单强保护。

---

## 2. 四级分级安全模式（Tiered Security Profiles）

| 安全等级 | Profile 名称 | 是否允许求值 | 字节码指令白名单 | 库与原语白名单 | 典型场景 |
|---|---|---|---|---|---|
| **L0** | `DATA_ONLY` | **禁止**（仅 `Reader.readDatum`） | 无（不创建 `Engine`） | 无 | 网络报文交换（`bin:parrot.datum#v1` / `+datum`）、静态 `.sexp` 配置 |
| **L1** | `RESTRICTED_PURE` | **允许（强保护受限执行）** | **严格白名单**（仅纯计算/分支/局部调用指令，禁全局写、禁 `call/cc`、禁动态 `eval`） | **严格白名单**（仅纯计算标准子集，禁全部 I/O、文件、进程、网络、`eval`、`exit`） | **远程传输程序并执行**（动态风控规则、过滤/投影函数、可计算配置求值） |
| **L2** | `CAPABILITY_SANDBOX` | **允许（能力沙箱）** | 标准计算指令（仍禁无约束动态 `eval`） | R6RS 纯库 + 宿主显式注入的受控 `NativeLibrary` | 经鉴权部署的 Scheme Actor、Merak `SchemeTask`、FSM `SchemeActionHandler` |
| **L3** | `TRUSTED_HOST` | **允许（宿主全权）** | 完整 VM 指令集 | 完整 R6RS 标准库 + 宿主本地受控 I/O | 本地 CLI、开发调试、可信启动脚本 |

---

## 3. 可配置强保护 `Engine` 核心设计（`EngineSecurityPolicy`）

### 3.1 策略配置模型

在 `parrot.lang.scheme` 包中新增不可变配置对象 `EngineSecurityPolicy`（向后兼容：现有无策略构造器维持原行为；受限执行场景显式传入策略对象）：

```java
public final class EngineSecurityPolicy {
    public enum Mode { DATA_ONLY, RESTRICTED_PURE, CAPABILITY_SANDBOX, TRUSTED_HOST }

    /** 1. 字节码指令白名单（Compile-time Verifier 与 VM 双重校验） */
    public Set<Opcode> allowedOpcodes();

    /** 2. 允许导入的库白名单（精确匹配库名；L1 禁止全集 (rnrs) 伞库） */
    public Set<List<String>> allowedLibraries();

    /** 3. 库内符号级精细白名单（为空表示该白名单库全量导出；非空则仅导出白名单符号） */
    public Map<List<String>, Set<String>> allowedBindings();

    /** 4. 高危语言特性显式开关 */
    public boolean allowDynamicEval();        // L1=false, L2=false
    public boolean allowCallCC();             // L1=false（禁止续体捕获与逃逸）
    public boolean allowTopLevelMutation();   // L1=false（禁止 set! 修改顶层绑定）
    public boolean allowMutableContainers();  // L1-EXPR 可关闭（强制纯函数无副作用）
    public boolean allowUserLibraries();      // L1=false（禁止载荷内 define-library）
    public boolean allowHostIO();             // L1=false（强制 NullHostIO）

    /** 5. 硬资源配额（复用并收紧现有 ResourceLimits） */
    public ResourceLimits resourceLimits();   // allocationBytes / sourceBytes / snapshotBytes / workUnits
    public long maxInstructionBudget();       // 精确 VM 指令数上限
    public Duration maxWallTime();            // 墙钟超时，到期强制 Engine.cancel()
    public int maxAstDepth();                 // Reader 最大嵌套深度
    public int maxCallDepth();                // VM 最大调用栈深度
}
```

### 3.2 内核四道纵深防线

```mermaid
flowchart TB
    Raw["输入 Scheme 源码 / Datum 字节流"]
    D1["防线 1 · Reader 词法与结构审查<br/>• 拒绝循环 Datum (#0= / #0#)<br/>• 强制 sourceBytes 与 maxAstDepth 上限<br/>• 严格 UTF-8 校验"]
    D2["防线 2 · Libraries.reference() 库与绑定级白名单<br/>• 拦截所有非 allowedLibraries 导入<br/>• 按 allowedBindings 裁剪 Exports<br/>• 彻底屏蔽 (rnrs files)/(rnrs io *)/(rnrs programs)/(rnrs eval)"]
    D3["防线 3 · Compiler.Code 字节码指令白名单 Verifier<br/>• 编译产出字节码后、执行第 1 条指令前全量扫描<br/>• 出现任意非 allowedOpcodes 指令直接拒绝<br/>• 宏展开与 rename 别名均无法绕过"]
    D4["防线 4 · Engine.run 运行期硬熔断 + 输出纯度校验<br/>• instructionBudget + ResourceLimits (allocation/workUnits/snapshot=0)<br/>• wallTimeout 触发 Engine.cancel() + NullHostIO<br/>• DatumVerifier 校验返回值仅为纯可序列化数据（禁 Closure/HostRef）"]

    Raw --> D1 --> D2 --> D3 --> D4
```

#### 关键实现点（对应 `parrot-scheme-jvm/core` 源码位置）

1. **`Reader.java`（防线 1）**：
   - 增加 `maxAstDepth` 递归深度计数与 `allowCyclicDatum` 开关（L0/L1 默认 `false`，遇 `#n=` / `#n#` 立即报错）。
2. **`Libraries.java`（防线 2）**：
   - 在 `Libraries.reference(Datum, Resolution)` 解析原生库、标准库与用户库之前，统一校验 `policy.isLibraryAllowed(name)`；
   - 在 `exports(...)` 返回前按 `policy.allowedBindings().get(name)` 裁剪导出集合；
   - 当 `policy.allowUserLibraries() == false` 时，直接拒绝顶层 `(library ...)` 定义。
3. **`Compiler.java` + `BytecodeVerifier.java`（防线 3）**：
   - `Compiler.Code` 编译完成后调用 `BytecodeVerifier.verify(code, policy)`，递归扫描主代码段及所有嵌套闭包体（`Lambda` 常量池中的 `Code`），凡出现不在 `policy.allowedOpcodes()` 中的指令立即抛出 `SecurityPolicyException(CODE_OPCODE_DENIED)`；
   - 预置两档 L1 指令集：
     - **`L1-EXPR`（超严格规则子集）**：仅允许常量加载、局部变量读取、条件分支、纯原语调用、受限尾调用；禁用 `SET_GLOBAL`、`SET_LOCAL`、`SET_BOX`、`CAPTURE_CONTINUATION`、`DYNAMIC_EVAL`；
     - **`L1-COMPUTE`（受限纯计算子集）**：在 `L1-EXPR` 基础上允许局部闭包/递归与局部容器构造，仍禁止 `SET_GLOBAL`、`CAPTURE_CONTINUATION`、`DYNAMIC_EVAL` 及任何非白名单 `NATIVE_CALL`。
4. **`Engine.java`（防线 4）**：
   - `Engine.compile` 与 `CompiledProgram` 缓存键必须包含 `EngineSecurityPolicy` 指纹，防止不同安全策略命中错误的已编译缓存；
   - 当 `policy.allowHostIO() == false` 时强制绑定 `NullHostIO`（丢弃输出、拒绝打开端口）；
   - 当 `policy.allowDynamicEval() == false` 时，`Engine.run` 对 `DynamicEval` 做二次运行时守卫；
   - 提供 `DatumVerifier.requirePureData(Value, maxDepth)` 校验执行返回值（仅允许标量、`Pair` 非环列表、`Vec`、`Bytes`，拒绝 `Procedure`、`HostReference`、`Port`）。

### 3.3 `L1 · RESTRICTED_PURE` 默认白名单与配额

| 项目 | 默认值 | 说明 |
|---|---|---|
| 允许库 | `(rnrs base)`（裁剪子集）、`(rnrs lists)`、`(rnrs control)`、`(rnrs unicode)`、`(rnrs bytevectors)`、`(rnrs arithmetic fixnums)`、`(rnrs sorting)` | 禁止 `(rnrs)` 伞库、`(rnrs files)`、`(rnrs io *)`、`(rnrs programs)`、`(rnrs eval)`、`(rnrs mutable-*)` |
| 禁止指令 | `DYNAMIC_EVAL`、`CAPTURE_CONTINUATION`、`SET_GLOBAL`、非白名单宿主调用 | 编译期 Verifier 静态拦截 |
| 资源配额 | `sourceBytes=64 KiB`、`allocationBytes=4 MiB`、`snapshotBytes=0`、`instructionBudget=100_000`、`maxWallTime=200 ms`、`maxAstDepth=64`、`maxCallDepth=128` | 所有配额均可按业务场景通过 Builder 自定义 |

---

## 4. 纯数据交换规范：Parrot S-Expr 1.0（L0 Datum 子集）

`parrot-scheme-jvm` 现有 `BuiltinCodecs.DATUM`（`bin:parrot.datum#v1`）已具备规范编码能力。为便于跨语言（Java / Scheme / Rust / Python / Erlang）统一实现，正式约定 **Parrot S-Expr 1.0** 纯数据子集：

- **允许类型**：UTF-8 字符串、Symbol（含 `null`）、Boolean（`#t`/`#f`）、精确整数（含大整数）、IEEE-754 浮点、有理数（跨语言可选退化为浮点或精确串）、Proper List / Alist `((k . v) ...)`、Vector `#(...)`、Bytevector `#vu8(...)`、注释（`;`、`#|...|#`）。
- **禁止结构**：循环引用标签（`#0=` / `#0#`）、过程/闭包、端口、不透明句柄、尾随多余 Datum。
- **体积与深度**：默认载荷 ≤ `1 MiB - 28 B`（对齐 Parrot Wire 1.0 帧上限）、嵌套深度 ≤ `64`。

---

## 5. 语言层验证矩阵（E1 必测防绕过用例）

实现 `EngineSecurityPolicy` 时，必须在 `parrot-scheme-jvm/core` 中通过以下红队/对抗测试集：

1. **库导入拦截**：尝试 `(import (rnrs files))`、`(import (rnrs io simple))`、`(import (rnrs programs))`、`(import (rnrs eval))`、`(import (rnrs))` → 全部在编译期被 `library-denied` 拒绝。
2. **别名与宏绕过拦截**：通过 `(import (rename (rnrs base) (set! s!)))` 或 `syntax-rules` 宏展开生成 `set!` / `call/cc` → 经编译后被 `BytecodeVerifier` 以 `opcode-denied` / `binding-denied` 拦截。
3. **资源 DoS 拦截**：
   - 死循环 `(let loop () (loop))` → 触发 `instructionBudget` 熔断；
   - 内存炸弹 `(let loop ((x '(1))) (loop (cons x x)))` → 触发 `allocationBytes` 熔断；
   - 深度嵌套源码 `((((...))))`（> 64 层）→ Reader 阶段直接拒绝；
   - 循环 Datum `#0=(1 . #0#)` → Reader 阶段直接拒绝。
4. **输出逃逸拦截**：程序返回 `(lambda (x) x)` → 被 `DatumVerifier` 拒绝（`non-data-result`）。
5. **缓存隔离测试**：同一段源码先后在 `L1` 与 `L3` 策略下编译，验证 `CompiledProgram` 缓存绝不串用。
