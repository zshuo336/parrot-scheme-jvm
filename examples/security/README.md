# 安全分级执行与白名单 Engine 语言级示例（`examples/security/`）

本目录演示 `parrot-scheme-jvm` 内核的 **L0–L3 分级安全模式** 与 **可配置白名单 `EngineSecurityPolicy`**（详见 [ENGINE-SECURITY-AND-DATA-PROTOCOL.md](../../docs/ENGINE-SECURITY-AND-DATA-PROTOCOL.md)）：

- [RestrictedEvalExample.java](RestrictedEvalExample.java) — 演示：
  1. **L0 `DATA_ONLY`**：零求值解析带注释的 S-Expr 纯数据配置（含精确有理数与 `#vu8(...)`）；
  2. **L1 `RESTRICTED_PURE`**：安全执行远程下发的 Scheme 计算程序，同时拦截 `(rnrs files)`、宏偷渡 `CLOSURE`、死循环与返回闭包；
  3. **自定义原语白名单**：仅放行 `(rnrs base)` 中的 `+` 与 `*`。

## 运行方式

先在 `parrot-scheme-jvm/` 根目录执行 `mvn install`，再编译运行：

```bash
mkdir -p target/security-examples
javac --release 11 \
  -cp "core/target/parrot-scheme-jvm-0.2.8.jar:actor-launcher/target/lib/*" \
  -d target/security-examples \
  examples/security/RestrictedEvalExample.java

java -cp "target/security-examples:core/target/parrot-scheme-jvm-0.2.8.jar:actor-launcher/target/lib/*" \
  RestrictedEvalExample
```
