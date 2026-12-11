# Actor 双向集成可运行示例（`examples/actor/`）

本目录提供与 [Actor 双向集成使用指南](../../docs/actor-guide/README.md) 一一对应的可运行示例，涵盖**零 Java 纯 Scheme 启动**、**Scheme 调用 Java 写的 Actor** 以及 **Scheme Actor ↔ Java Actor 双向互调**。

## 前置构建

在 `parrot-scheme-jvm/` 根目录执行一次打包（生成 `actor-launcher/target/` 与 `target/lib/`）：

```bash
mvn package
```

## 示例清单

| 示例文件 | 场景说明 | 对应文档章节 |
|---|---|---|
| [pure-scheme-app.ss](pure-scheme-app.ss) | **零 Java 纯 Scheme 启动**：通过 `bin/parrot-scheme-actor` 直接启动系统，根 Scheme Actor 自动 `actor-spawn` 子 Worker 并转发 `actor-ask` | [第 3 章：零 Java 启动与 Actor 处理](../../docs/actor-guide/03-scheme-in-actor-handlers.md) · [第 4 章：Scheme 编排 Actor](../../docs/actor-guide/04-scheme-calling-actors.md) |
| [scheme-java-interop.ss](scheme-java-interop.ss) | **Scheme 调用 Java Actor**：Scheme Actor 通过 `actor-lookup` 查找宿主注册的 `/user/java-pricer` 并发起 `actor-ask` | [第 4 章：Scheme 与 Java Actor 互调](../../docs/actor-guide/04-scheme-calling-actors.md) |
| [JavaSchemeBidirectionalDemo.java](JavaSchemeBidirectionalDemo.java) | **Scheme ↔ Java 双向互调闭环**：演示 `Java Coordinator → Scheme Order Actor → Java Discount Actor` 完整往返 | [第 3 章](../../docs/actor-guide/03-scheme-in-actor-handlers.md) · [第 4 章](../../docs/actor-guide/04-scheme-calling-actors.md) |

## 快速运行

### 1. 零 Java 启动纯 Scheme Actor 系统（单次请求并退出）

```bash
bin/parrot-scheme-actor --entry examples/actor/pure-scheme-app.ss --ask "hello-parrot"
# 预期输出：worker:hello-parrot
```

### 2. 常驻运行纯 Scheme Actor 系统（`Ctrl+C` 优雅 `drain` 退出）

```bash
bin/parrot-scheme-actor --entry examples/actor/pure-scheme-app.ss --name app --max-actors 4096
```

### 3. 编译并运行 Java ↔ Scheme 双向互调示例

```bash
mkdir -p target/example-classes
javac --release 11 \
  -cp "actor-launcher/target/parrot-scheme-jvm-actor-launcher-0.2.8.jar:actor-launcher/target/lib/*" \
  -d target/example-classes \
  examples/actor/JavaSchemeBidirectionalDemo.java

java -cp "target/example-classes:actor-launcher/target/parrot-scheme-jvm-actor-launcher-0.2.8.jar:actor-launcher/target/lib/*" \
  JavaSchemeBidirectionalDemo
# 预期输出：java-coord[scheme[ORD-1001-10%]]
```
