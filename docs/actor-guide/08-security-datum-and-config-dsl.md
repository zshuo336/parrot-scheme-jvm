# 08 安全沙箱、字节码白名单、`+datum` 双协议与 Scheme 配置化

> **阅读时长**：15 分钟  
> **配套可运行示例**：[examples/security/](../../examples/security/README.md) · **底层设计规范**：[Engine 分层安全与数据协议设计](../ENGINE-SECURITY-AND-DATA-PROTOCOL.md)

前面 7 章我们学习了如何把 Scheme 作为 Actor 逻辑运行、如何编排本地/远端 Actor。  
本章将带你掌握 Lisp/Scheme 最具代表性的核心理念——**同像性（Homoiconicity：数据即代码，代码即数据）**——以及如何在生产环境中**安全地接收、解析甚至远程执行**外部传入的 Scheme 数据与程序。

---

## 1. 为什么在 JSON 之外引入 Scheme（S-Expr）？

JSON 是事实上的通用交换格式，我们**完全保留 JSON 兼容**；但在以下场景中，Scheme S-Expr（Datum）具有天然优势：

| 痛点场景 | JSON 的局限 | Scheme S-Expr 的优势 |
| --- | --- | --- |
| 配置文件含注释与说明 | 标准 JSON 不支持注释 | 原生支持 `;` 行注释与嵌套 `#\| ... \|#` 块注释 |
| 配置里嵌代码片段 | 代码必须塞进 JSON 字符串，双引号/反斜杠层层转义 | `scheme-ast` 直接写结构化 AST，零转义、可读可校验 |
| 金融/计量精确计算 | `0.1 + 0.2 = 0.30000000000000004` | 原生精确有理数 `1/10 + 2/10 = 3/10`、任意精度大整数 |
| 携带原始二进制 | 必须 Base64 膨胀 33% | 原生字节向量 `#vu8(0 127 255)` |
| 多区域/多模板重复配置 | 必须手写复制或引入外部模板引擎 | 在 `L1` 受限纯计算模式下用纯函数展开配置，并产出确定性 SHA-256 快照 |

---

## 2. 分层安全模型（L0 ~ L3）：从零求值到受控远程执行

当系统允许配置或网络消息里包含 Scheme 时，**绝对不能无保护地直接 `eval`**。`parrot-scheme-jvm` 在引擎内核（`core`）提供了可配置的 `EngineSecurityPolicy`，分为四个安全等级：

```mermaid
flowchart TD
    In["外部输入（配置文件 / Wire +datum / 远程程序）"]
    L0["L0 DATA_ONLY<br/>仅 Reader.readDatum，零编译、零求值"]
    L1E["L1-EXPR<br/>无闭包/无循环，纯表达式求值"]
    L1C["L1-COMPUTE (restrictedPure)<br/>纯函数 + 宏 + 局部递归，禁 I/O、禁 set!、禁 eval"]
    L2["L2 CAPABILITY_SANDBOX<br/>L1 + 显式宿主能力库白名单（如 (parrot actor)）"]
    L3["L3 TRUSTED_HOST<br/>完整 R6RS 宿主权限（仅限可信本地脚本）"]

    In -->|"静态配置 / 协议数据"| L0
    In -->|"风控规则表达式"| L1E
    In -->|"可计算配置 DSL / 远程安全求值"| L1C
    In -->|"受控插件 / Actor"| L2
    In -->|"本地可信应用"| L3
```

### 四层纵深防御（为什么宏走私也绕不过？）

即使攻击者写了一个宏，试图在宏展开后偷偷吐出被禁用的原语或指令，引擎仍按四道防线依次拦截：

1. **防线一（Reader 词法/语法边界）**：源码字节上限（默认 ≤ 64 KiB）与 AST 最大嵌套深度（默认 ≤ 64），防递归栈溢出与 OOM。
2. **防线二（Libraries 库与绑定白名单）**：编译前拦截未授权 `(import ...)` 库（如 `(rnrs files)`、`(rnrs eval)`）及高危绑定（如 `set!`、`call/cc`），报 `security:library-denied`。
3. **防线三（BytecodeVerifier 字节码指令白名单）**：在**宏全部展开并编译为 17 条 VM 指令之后、执行之前**，递归扫描主代码块与所有嵌套闭包常量池。只要出现不在 `allowedOpcodes` 白名单中的指令（例如 `L1-EXPR` 下通过 `define-syntax` 走私出来的 `CLOSURE` 指令），直接拒绝并报 `security:opcode-denied`。
4. **防线四（运行时配额、超时与纯数据输出）**：
   - `HostIO.discard()` 彻底切断标准输入/输出/错误流；
   - 精确指令预算（`maxInstructionBudget`）+ 独立看门狗墙钟超时（`maxWallTime`）双重防死循环；
   - `DatumVerifier` 校验返回值必须是无环纯数据（拒绝把内部闭包或可变句柄泄漏给宿主），否则报 `security:non-data-result`。

---

## 3. 快速上手：在 Java 中配置 `EngineSecurityPolicy`

### 3.1 L0 纯数据解析（零求值）

适用于 `.sexp` 静态配置和 Wire `+datum` 协议载荷：

```java
import parrot.lang.scheme.*;

String sexp = ";; 静态配置\n((service . \"pricing\") (tax-rate . 1/10) (enabled . #t))";
Value datum = Reader.readDatum(
        "pricing.sexp", sexp, EngineSecurityPolicy.dataOnly().resourceLimits());
System.out.println(Printer.render(datum, false));
```

### 3.2 L1 远程/不可信程序受限求值

```java
EngineSecurityPolicy policy = EngineSecurityPolicy.restrictedPure();
Engine.Result ok = Engine.evaluateRestricted(
        "pricing-rule.ss",
        "(import (rnrs base)) (+ 100 (* 100 1/10))",
        policy);
System.out.println(Engine.write(ok.value)); // => 110
```

若传入恶意代码：
- `(import (rnrs files)) ...` → 抛出 `Source.Error`，错误码 `security:library-denied`；
- `(let loop () (loop))` → 命中指令预算或墙钟超时，抛出 `resource` / `cancelled`；
- `(lambda (x) x)` → 返回非纯数据对象，抛出 `security:non-data-result`。

### 3.3 自定义最小权限字节码与绑定白名单

你可以用 Builder 精确裁剪到“仅允许 `+`、`*`、常量与调用指令”：

```java
EngineSecurityPolicy mathOnly = EngineSecurityPolicy.builder(EngineSecurityPolicy.Mode.RESTRICTED_PURE)
        .allowedOpcodes(EnumSet.of(
                EngineSecurityPolicy.Opcode.CONST,
                EngineSecurityPolicy.Opcode.LOAD,
                EngineSecurityPolicy.Opcode.CALL,
                EngineSecurityPolicy.Opcode.TAILCALL,
                EngineSecurityPolicy.Opcode.RETURN))
        .allowedLibraries(Set.of(List.of("rnrs", "base")))
        .allowedBindings(List.of("rnrs", "base"), Set.of("+", "*"))
        .maxInstructionBudget(1_000L)
        .maxWallTime(Duration.ofMillis(20))
        .build();

Engine.Result res = Engine.evaluateRestricted("expr.ss", "(import (rnrs base)) (* (+ 2 3) 10)", mathOnly);
// => 50；任何未列出的绑定（如 -、/、lambda）均在编译/校验期被拒
```

完整可运行代码见 [examples/security/RestrictedEvalExample.java](../../examples/security/RestrictedEvalExample.java)。

---

## 4. Wire 1.0 `+datum` 双协议与多语言互通

在 Parrot Wire 1.0 跨语言通信中，现有 JSON 协议与新的 S-Expr 协议通过 **`typeKey` 后缀自动协商**：

- **JSON 通道（完全保持兼容）**：`bin:merak.graph.Run#v1` → 回复 `bin:merak.graph.RunResult#v1`
- **S-Expr Datum 通道**：`bin:merak.graph.Run#v1+datum` → 对称回复 `bin:merak.graph.RunResult#v1+datum`

### 跨语言 Parrot S-Expr 1.0 编解码器

在 Parrot 联邦中，四个运行时共享同一套 **Parrot S-Expr 1.0** 纯数据子集（`L0` 规范，深度 ≤ 64，禁止 `#0=` 环标签，并通过同一份 `golden-vectors.sexp` 校验）：

| 运行时 | 编解码器位置 | 主要 API |
| --- | --- | --- |
| JVM / Scheme | `parrot-scheme-jvm/core` | `Reader.readDatum(...)` / `Printer.render(...)` |
| Python | `parrot/interop/python/parrot_protocol/sexpr.py` | `sexpr.loads(...)` / `sexpr.dumps(...)` / `sexpr.to_python(...)` |
| Erlang / BEAM | `parrot/interop/erlang/parrot_sexpr.erl` | `parrot_sexpr:decode/1` / `parrot_sexpr:encode/1` / `parrot_sexpr:to_map/1` |
| Rust | `parrot/crates/parrot-remote/src/sexpr.rs` | `sexpr::parse(...)` / `sexpr::render(...)` |

---

## 5. 上层应用：配置 DSL 与 `/user/merak-eval` 安全远程执行

在 `merak` 与 `merak-fsm` 中，本语言级能力直接支撑了两大生产模式：

1. **Scheme-as-Config（L0 静态 + L1 可计算配置）**：
   - `SchemeGraphConfigLoader` / `SchemeFsmConfigLoader` 支持 `.sexp`（`loadDatum`）与 `.ss`（`evalConfig` + `snapshot` SHA-256 确定性审计）；
   - 通过 `scheme-ast` 直接内联节点/动作/条件 AST，彻底告别 JSON 字符串嵌套代码。
2. **远程安全执行组件 `/user/merak-eval`（`MerakEvalComponent`）**：
   - 接收 `bin:merak.eval.Run#v1`（JSON）或 `bin:merak.eval.Run#v1+datum`（支持直接传 AST 列表）；
   - 强制执行**服务端安全天花板夹紧（Profile Ceiling Clamp）**（调用方不能提权）与可选的 **SHA-256 程序哈希白名单**；
   - 所有安全违规映射为标准 Wire 错误码：`403 merak.eval.profile-denied` / `library-denied` / `opcode-denied` / `hash-denied`、`429 merak.eval.budget-exceeded`、`408 merak.eval.timeout`、`400 merak.eval.non-data-result`。

---

## 延伸阅读

- [Engine 分层安全与数据协议规范](../ENGINE-SECURITY-AND-DATA-PROTOCOL.md) — 完整 17 条指令表、红队绕过矩阵与 API 参考
- [安全模式可运行示例](../../examples/security/README.md) — 一键编译运行 L0 / L1 / 自定义白名单示例
- [返回教程目录](README.md) · [上一章：通用引导壳与 Java↔Scheme 双向互调](07-launcher-and-java-interop.md)
