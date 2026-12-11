# 04 场景篇（二）：在 Scheme 中调用与编排 Actor

本章从 **Scheme 脚本视角** 出发，完整列出 `(parrot actor)` 库的全部 23 个原语，并通过 6 个常见并发编排实例展示如何在 Scheme 中查找、通信、创建、定时调度、服务发现以及容错降级。

---

## 1. `(parrot actor)` 全部 23 个原语完整速查表

在 `SchemeEngineBehavior` 运行的脚本顶部引入 `(import (rnrs) (parrot actor))` 即可使用以下全部原语：

### 1.1 消息与追踪操作

| 过程签名 | 参数类型 | 返回值 | 说明 |
| --- | --- | --- | --- |
| `(message type-key payload)` | `string`, `bytevector` | `SchemeMessage` 句柄 | 构造一条消息（`type-key` ≤ 256B 无空白；`payload` ≤ 1 MiB） |
| `(message-type-key msg)` | `SchemeMessage` | `string` | 读取消息的 `typeKey` |
| `(message-payload msg)` | `SchemeMessage` | `bytevector` | 读取消息的字节载荷（防御性拷贝） |
| `(message-trace-id msg)` | `SchemeMessage` | `string` 或 `#f` | 读取 `TraceParent.traceId`，无追踪时返回 `#f` |
| `(message-trace-span-id msg)` | `SchemeMessage` | `string` 或 `#f` | 读取 `TraceParent.spanId`，无追踪时返回 `#f` |
| `(current-message)` | 无 | `SchemeMessage` | 获取当前正在处理的入站消息（仅在 `handle-message` 内有效） |

### 1.2 本地 Actor 身份、查找与生命周期

| 过程签名 | 参数类型 | 返回值 | 说明 |
| --- | --- | --- | --- |
| `(actor-self)` | 无 | `ActorHandle` | 返回当前 Actor 自身句柄 |
| `(actor-path handle)` | `ActorHandle` | `string` | 返回 Actor 路径（如 `"/user/worker"`） |
| `(actor-local? handle)` | `ActorHandle` | `boolean` | 本地句柄返回 `#t`，远端 Parrot 句柄返回 `#f` |
| `(actor-lookup path)` | `string` | `ActorHandle` 或 `#f` | 按本地路径查找已注册 Actor，不存在返回 `#f` |
| `(actor-spawn name source)` | `string`, `string` | `ActorHandle` | 动态创建子 Scheme Actor（使用默认 `SpawnOptions`，由父 Actor 托管生命周期） |
| `(actor-stop handle)` | `ActorHandle` | unspecified | 停止目标本地 Actor 并立刻退休其句柄 |

### 1.3 本地通信与定时调度

| 过程签名 | 参数类型 | 返回值 | 异步挂起 | 说明 |
| --- | --- | --- | :---: | --- |
| `(actor-tell handle msg)` | `ActorHandle`, `SchemeMessage` | unspecified | 否 | 单向异步投递（不等待处理结果） |
| `(actor-ask handle msg timeout-ms)` | `ActorHandle`, `SchemeMessage`, 精确正整数毫秒 | `SchemeMessage` | **是** | 请求-回复；若目标为远端句柄且配置了 ParrotPort 则自动走远端 ASK |
| `(actor-reply msg)` | `SchemeMessage` | `boolean` | 否 | 回复当前入站 ASK；若当前消息无回复目标安全返回 `#f` |
| `(actor-schedule delay-ms handle msg)` | 精确正整数毫秒, `ActorHandle`, `SchemeMessage` | `CancellableHandle` | 否 | 延迟 `delay-ms` 毫秒后向 `handle` 投递一次 `msg` |
| `(actor-cancel cancellable)` | `CancellableHandle` | `boolean` | 否 | 取消尚未触发的定时器，返回是否成功取消 |

### 1.4 Akka Receptionist 服务发现

| 过程签名 | 参数类型 | 返回值 | 异步挂起 | 说明 |
| --- | --- | --- | :---: | --- |
| `(actor-register key handle)` | `string`, `ActorHandle` | unspecified | 否 | 把 `handle` 注册到服务键 `key`（Actor 关闭时自动注销） |
| `(actor-find key timeout-ms)` | `string`, 精确正整数毫秒 | `ActorHandle` 列表 | **是** | 查询当前注册在服务键 `key` 下的所有句柄列表 |

### 1.5 Parrot 跨节点桥接（详见第 05 章）

| 过程签名 | 参数类型 | 返回值 | 异步挂起 | 说明 |
| --- | --- | --- | :---: | --- |
| `(parrot-lookup path)` | `string` | `ActorHandle` 或 `#f` | 否 | 先查本地，若以 `"parrot://"` 开头且已配置 ParrotPort 则签发远端句柄 |
| `(parrot-tell path msg)` | `string`, `SchemeMessage` | unspecified | 否 | 向本地或远端 Parrot 路径单向发送 |
| `(parrot-ask path msg timeout-ms)` | `string`, `SchemeMessage`, 精确正整数毫秒 | `SchemeMessage` | **是** | 向本地或远端 Parrot 路径发起 ASK 并等待回复 |
| `(parrot-deliver path msg timeout-ms)` | `string`, `SchemeMessage`, 精确正整数毫秒 | unspecified | **是** | 可靠投递并等待远端处理完成回执（`BridgeCompleted` / `TELL_ACK`） |

---

## 实例 1：点对点通信（`actor-lookup` + `actor-tell` / `actor-ask`）

假设系统中已有两个 Actor：`/user/audit`（单向记录日志）和 `/user/pricing`（计价服务），下面这个 `/user/gateway` Scheme Actor 收到请求后，先异步 `ask` 计价服务，再单向 `tell` 审计服务，最后把结果回复给上游：

```scheme
(import (rnrs) (parrot actor))

(define (handle-message msg)
  (let ((pricing (actor-lookup "/user/pricing"))
        (audit   (actor-lookup "/user/audit")))
    (cond
      ((not pricing)
       (message "err.business.v1" (string->utf8 "pricing service unavailable")))
      (else
       ;; 1. 挂起等待 /user/pricing 回复（超时 2000 毫秒），不阻塞 Akka Dispatcher
       (let ((quote-reply (actor-ask pricing
                                     (message "price.quote.v1" (message-payload msg))
                                     2000)))
         ;; 2. 旁路单向通知审计 Actor（若存在）
         (when audit
           (actor-tell audit (message "audit.quote.v1" (message-payload quote-reply))))
         ;; 3. 把计价结果直接返回给原调用方
         quote-reply)))))
```

---

## 实例 2：动态创建与管理子 Actor（父子监督树）

Scheme 可以在运行期动态 `actor-spawn` 新的子 Scheme Actor。子 Actor 独立运行在自己的 Owner 线程与邮箱中，且受父 Actor 生命周期托管——**父 Actor 停止时会自动回收所有自有子 Actor**。

```scheme
(import (rnrs) (parrot actor))

;; 子 Actor 的源码（一个只负责把输入数字翻倍的无状态 Worker）
(define worker-source
  "(import (rnrs) (parrot actor))
   (define (handle-message msg)
     (let ((n (string->number (utf8->string (message-payload msg)))))
       (message \"math.doubled.v1\" (string->utf8 (number->string (* n 2))))))")

(define worker #f)

(define (actor-started!)
  ;; 启动时创建一个名为 math-worker 的子 Actor（注册路径为 /user/math-worker）
  (set! worker (actor-spawn "math-worker" worker-source)))

(define (handle-message msg)
  (cond
    ((string=? (message-type-key msg) "math.double.v1")
     ;; 转发给子 Actor 求值
     (actor-ask worker msg 1500))
    ((string=? (message-type-key msg) "admin.retire-worker.v1")
     ;; 显式停止子 Actor（停止后该句柄立即退休，再次使用会报 capability 错误）
     (when worker
       (actor-stop worker)
       (set! worker #f))
     (message "admin.ok.v1" (string->utf8 "worker stopped")))
    (else #f)))
```

> **提示**：检查句柄属性时，可用 `(actor-path worker)` 获取路径字符串，用 `(actor-local? worker)` 判断是否为本地句柄。

---

## 实例 3：定时调度与心跳循环（`actor-schedule` + `actor-cancel`）

`actor-schedule` 是一次性延迟投递。在 Actor 内部实现**可控周期心跳**的标准模式是：在收到每次心跳消息后重新调度下一次，并保存最新的 `CancellableHandle` 以便随时取消或停机清理：

```scheme
(import (rnrs) (parrot actor))

(define running? #t)
(define ticks 0)
(define next-timer #f)

(define (schedule-next!)
  (when running?
    (set! next-timer
          (actor-schedule 500 (actor-self) (message "heartbeat.tick.v1" #vu8())))))

(define (actor-started!)
  (schedule-next!))

(define (handle-message msg)
  (let ((kind (message-type-key msg)))
    (cond
      ((string=? kind "heartbeat.tick.v1")
       (set! ticks (+ ticks 1))
       (schedule-next!)
       #t)
      ((string=? kind "heartbeat.pause.v1")
       (set! running? #f)
       (when next-timer
         (actor-cancel next-timer)
         (set! next-timer #f))
       (actor-reply (message "heartbeat.paused.v1" (string->utf8 (number->string ticks))))
       #t)
      ((string=? kind "heartbeat.count.v1")
       (message "heartbeat.count.v1" (string->utf8 (number->string ticks))))
      (else #f))))

(define (actor-stopped!)
  (set! running? #f)
  (when next-timer
    (actor-cancel next-timer)))
```

---

## 实例 4：基于 Receptionist 的动态服务发现（`actor-register` + `actor-find`）

当下游 Worker 动态扩缩容、调用方不想硬编码 `/user/worker-1` 路径时，使用 Akka Receptionist 服务发现：

**提供方 Worker 脚本（可 spawn 多份）：**

```scheme
(import (rnrs) (parrot actor))

(define (actor-started!)
  (actor-register "pool/risk-evaluator" (actor-self)))

(define (handle-message msg)
  (message "risk.ok.v1" (string->utf8 (string-append "handled-by:" (actor-path (actor-self))))))
```

**调用方路由器脚本（按发现列表轮询或广播）：**

```scheme
(import (rnrs) (parrot actor))

(define cursor 0)

(define (handle-message msg)
  (let ((workers (actor-find "pool/risk-evaluator" 1000)))
    (if (null? workers)
        (message "risk.err.v1" (string->utf8 "no active workers"))
        (let* ((count (length workers))
               (picked (list-ref workers (mod cursor count))))
          (set! cursor (+ cursor 1))
          (actor-ask picked msg 2000)))))
```

---

## 实例 5：多下游聚合编排（Aggregator / Pipeline 模式）

在业务编排中，一个 Scheme 协调器可以顺序串联多个下游 Actor（例如先校验库存、再算优惠、最后组装结果）：

```scheme
(import (rnrs) (parrot actor))

(define (utf8-reply actor type-key text timeout-ms)
  (let ((resp (actor-ask actor (message type-key (string->utf8 text)) timeout-ms)))
    (utf8->string (message-payload resp))))

(define (handle-message msg)
  (let* ((sku (utf8->string (message-payload msg)))
         (inventory (actor-lookup "/user/inventory"))
         (discount  (actor-lookup "/user/discount")))
    (let* ((stock (utf8-reply inventory "inv.check.v1" sku 1000))
           (price (utf8-reply discount  "disc.calc.v1" (string-append sku ":" stock) 1000))
           (result (string-append "sku=" sku ",stock=" stock ",price=" price)))
      (message "checkout.summary.v1" (string->utf8 result)))))
```

---

## 实例 6：Scheme 侧容错与降级（用 R6RS `guard` 捕获宿主异常）

**牢记一条重要原则**：未捕获的宿主异常（如 `actor-ask` 超时、目标已停机、下游异常）会让当前 Actor 触发 `STOP` 监督并永久退休。如果希望 Actor **容错降级并保持存活**，务必用 R6RS `guard` 包裹外部调用：

```scheme
(import (rnrs) (parrot actor))

(define (safe-ask target msg timeout-ms fallback-text)
  (guard (ex
           (else
            ;; 捕获超时 / 过载 / 目标已停等所有异常，返回降级响应而不杀死当前 Actor
            (message "fallback.v1" (string->utf8 fallback-text))))
    (actor-ask target msg timeout-ms)))

(define (handle-message msg)
  (let ((slow-peer (actor-lookup "/user/slow-recommender")))
    (if slow-peer
        (safe-ask slow-peer msg 300 "default-recommendations")
        (message "fallback.v1" (string->utf8 "recommender-missing")))))
```

---

下一步：[05 场景篇（三）：与 Parrot 双向集成与网关部署](05-parrot-bidirectional-and-deployment.md) — 打通 Rust Parrot ↔ Wire 1.0 / mTLS ↔ JVM Gateway ↔ Scheme Actor 完整链路。
