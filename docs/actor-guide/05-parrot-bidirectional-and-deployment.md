# 05 场景篇（三）：与 Parrot 双向集成与网关部署

当你不仅限于单 JVM 内的 Akka Actor，而是希望 **Scheme Actor 与 Parrot（Rust / 其他 JVM 节点）经生产 Wire 1.0 / mTLS 双向互通，或作为动态组件部署到 Parrot JVM 网关** 时，请按本章操作。

---

## 1. 路径模型：本地路由 vs 远端 Parrot 路由

`parrot/interop/jvm` 中的 `SchemePath` 将 Scheme 中使用的路径统一分类为三种合法形态（长度 ≤ 1024 字符）：

| 路径示例 | 归类结果 | 底层路由机制 |
| --- | --- | --- |
| `"/user/orders"` 或 `"/user/billing/worker"` | **本地路由（Local）** | 直连本地 `AkkaSchemeActorSystem` 或本地 `BridgeActor` |
| `"parrot://jvm-1/jvm/user/orders"`（当 `localNode == "jvm-1"`） | **本地路由（Local）** | 识别为本节点，不走网络，直接本地分发 |
| `"parrot://rust-edge/jvm/user/ingestor"`（当 `localNode != "rust-edge"`） | **远端路由（Remote）** | 经 `ParrotTransportExtension` + `RegisteredDelivery` 走 Parrot Wire 1.0 发出（保留 `correlationId`、`/reply` 前缀与 `TraceParent`） |

> **安全边界**：如果查一个不存在的本地路径（如 `"/user/missing"`），`parrot-lookup` 会严格返回 `#f`，**绝不会**把它伪造成远端句柄；只有以 `"parrot://"` 开头且已配置 `SchemeParrotPort` 时才签发远端 `RemoteActorHandle`。

---

## 2. 实例 1：在 Scheme 中调用远端 Parrot Actor

在 Scheme 中访问远端 Parrot Actor 有两种等价写法：

### 方式 A：直接使用路径字符串（`parrot-ask` / `parrot-tell` / `parrot-deliver`）

```scheme
(import (rnrs) (parrot actor))

(define (handle-message msg)
  (let ((kind (message-type-key msg)))
    (cond
      ;; 1. 远端 ASK：等待 Rust/远端节点回复，保留 traceParent 与 correlationId
      ((string=? kind "proxy.query.v1")
       (parrot-ask "parrot://rust-core/jvm/user/ledger"
                   (message "ledger.query.v1" (message-payload msg))
                   3000))

      ;; 2. 远端 TELL：单向发往远端节点
      ((string=? kind "proxy.notify.v1")
       (parrot-tell "parrot://rust-core/jvm/user/events"
                    (message "event.recorded.v1" (message-payload msg)))
       (actor-reply (message "proxy.accepted.v1" #vu8()))
       #t)

      ;; 3. 远端 DELIVER：等待远端处理完成回执（TELL_ACK / BridgeCompleted）后再继续
      ((string=? kind "proxy.commit.v1")
       (parrot-deliver "parrot://rust-core/jvm/user/journal"
                       (message "journal.append.v1" (message-payload msg))
                       5000)
       (message "proxy.committed.v1" (string->utf8 "ok")))

      (else #f))))
```

### 方式 B：用 `parrot-lookup` 拿到远端句柄后复用 `actor-ask`

```scheme
(import (rnrs) (parrot actor))

(define (handle-message msg)
  (let ((remote (parrot-lookup "parrot://rust-core/jvm/user/ledger")))
    (if (and remote (not (actor-local? remote)))
        ;; actor-ask 检测到 RemoteActorHandle 时自动通过 SchemeParrotPort 走远端 Wire
        (actor-ask remote (message "ledger.query.v1" (message-payload msg)) 3000)
        (message "err.v1" (string->utf8 "remote peer unavailable")))))
```

> **提示**：对远端连接断线场景，在途的 `parrot-ask` 与 `parrot-deliver` 会精确结算一次 `ConnectionLost` / `TRANSPORT` 失败；待 `ParrotTransportExtension` 的单一 owned reconnect chain 完成重新握手后，后续 `parrot-ask` 会自动在新连接上恢复正常。

---

## 3. 实例 2：在 Java / Scala 宿主中为 Scheme Actor 绑定 Parrot 桥

若你在自定义 JVM 网关中手工创建 `SchemeEngineBehavior`，调用 `.withParrot(port, localNodeId)` 即可开启 `parrot-*` 全部能力：

```java
SchemeParrotPort parrotPort = ...; // 由 parrot/interop/jvm 的 ParrotSchemePort 提供
SchemeEngineBehavior behavior = new SchemeEngineBehavior(
        "bridge-worker.ss", script, RuntimeSettings.defaults())
        .withSystem(schemeSystem)
        .withParrot(parrotPort, "jvm-gateway-1");

ActorHandle handle = schemeSystem.spawnAt("/user/bridge-worker", behavior, new SpawnOptions());
```

在标准 Parrot JVM 网关进程（`ParrotGatewayMain`）中，`SchemeGatewayBridge` 会自动创建并安装运行时 `SchemeParrotPort`，部署在该网关上的所有 `SchemeComponentSpi` 组件会自动获得该桥接能力，无需手动组装。

---

## 4. 实例 3：作为 `SchemeComponentSpi` 动态部署到 Parrot 网关

Parrot 控制面（`AdminPort` V2 / Rust `ProcessGatewayFactory`）可以直接把 Scheme 源码作为一个组件动态部署到运行中的 JVM 网关，路由路径即为 `/user/<component>`：

### 4.1 支持的 3 种组件配置格式（`ComponentSpec.config`）

`SchemeComponentSpi.source(...)` 按以下优先级解析 UTF-8 配置字节：

1. **JSON 格式**（以 `{` 开头，读取 `"source"` 字段）：
   ```json
   {
     "source": "(import (rnrs) (parrot actor))\n(define (handle-message m) (actor-reply (message \"out.echo\" (message-payload m))) #t)"
   }
   ```
2. **TOML 格式**（Rust `ComponentSpec.config` 标准编码，支持单行/多行三引号 `"""..."""` 或 `'''...'''`）：
   ```toml
   source = """
   (import (rnrs) (parrot actor))
   (define (handle-message m)
     (actor-reply (message "out.echo" (message-payload m)))
     #t)
   """
   ```
3. **原始 Scheme 源码**（直接传入脚本文本）：
   ```scheme
   (import (rnrs) (parrot actor))
   (define (handle-message m)
     (actor-reply (message "out.echo" (message-payload m)))
     #t)
   ```

### 4.2 端到端双向链路与运维生命周期

```mermaid
sequenceDiagram
    participant Rust as Rust 控制面 / 业务节点
    participant Admin as JVM AdminPort V2
    participant SPI as SchemeComponentSpi
    participant Bridge as BridgeActor
    participant Scheme as Scheme Actor (Owner 线程)

    Rust->>Admin: Deploy(path=/user/orders, spi=SchemeComponentSpi, config=TOML)
    Admin->>SPI: 启动并等待 readiness barrier
    SPI->>Scheme: spawnAt("/user/orders") + 执行 actor-started!
    Admin-->>Rust: Deployed（readiness 通过后才发布路由）

    Rust->>Bridge: Wire ASK /user/orders (typeKey, payload, traceParent)
    Bridge->>SPI: BridgeAsk
    SPI->>Scheme: AkkaInbound.Ask（透传 TraceParent）
    Scheme-->>SPI: 回复 SchemeMessage
    SPI-->>Bridge: BridgeReplyOk / BridgeReplyErr
    Bridge-->>Rust: Wire REPLY / REPLY_ERR

    Rust->>Admin: Drain(/user/orders, deadline)
    Admin->>SPI: parrotDrain()（立刻撤下路由，排空在途请求）
    SPI->>Scheme: system.drain(...)
    Admin-->>Rust: Drained（此后新 ASK 直接返回 ActorNotFound）
```

### 4.3 Wire 错误码自动映射

当 Scheme Actor 返回 `err:scheme.actor#v1` 运行时错误或抛错时，`SchemeComponentSpi` 会自动映射为标准 Parrot Wire 错误码，绝不会把内部错误伪装成业务成功回复：

| Scheme 运行时错误码 | Parrot Wire 错误码 |
| --- | --- |
| `actor-not-found` | `WireFrame.ErrCode.ActorNotFound` |
| `timeout` | `WireFrame.ErrCode.Timeout` |
| `overloaded` | `WireFrame.ErrCode.Overloaded` |
| `codec` | `WireFrame.ErrCode.CodecError` |
| `cancelled` | `WireFrame.ErrCode.Stopped` |
| `capability` | `WireFrame.ErrCode.Forbidden` |
| 其他 | `WireFrame.ErrCode.RouteUnreachable` |

### 4.4 mTLS 生产安全提示

在 mTLS 网关模式下，JVM 网关通过环境参数加载 CA/证书/私钥并通过节点 ID 固定身份，**证书 CN 必须与节点 ID 严格一致**；若证书身份与声明节点不匹配，控制面部署会被拒绝。

---

下一步：[06 常见问题与避坑指南](06-faq-and-troubleshooting.md) — 新手高频 12 坑排查与全仓文档导航地图。
