# Akka 双向集成设计图

本目录保存架构设计文档中的 11 张 Mermaid 图。每张图同时提供可编辑的 `.mmd`、矢量 `.svg` 和 `.png` 文件。

| 文件前缀 | 图类型 | 内容 |
| --- | --- | --- |
| `01-architecture` | 总体架构图 | Rust Parrot、Wire、BridgeActor、Akka Typed、Scheme runtime 和扩展库的分层关系 |
| `02-modules` | 模块关系图 | 两个仓库的 Maven 模块、adapter 和依赖方向 |
| `03-threading` | 线程模型图 | Akka mailbox、Scheme mailbox、owner thread、Interaction 和 pending completion |
| `04-local-ask` | 时序图 | Scheme 对本地 Akka actor 的 ASK 和 Fiber 恢复 |
| `05-parrot-ask` | 时序图 | Scheme 到本地 Parrot route 或远程 Wire actor 的 ASK |
| `06-inbound-handler` | 时序图 | Akka 或 Wire 消息进入 Scheme handler、回复和失败处理 |
| `07-routing` | 路由图 | `parrot://`、本地 `/user/...` 和 ComponentRoutes 的路由选择 |
| `08-lifecycle` | 状态图 | 创建、运行、等待、重启、排空、停止和失败状态 |
| `09-deploy` | 部署流程图 | 组件加载、readiness、route 发布和失败回滚 |
| `10-message-flow` | 消息处理流程图 | 校验、trace、mailbox admission、Interaction pump 和监督 |
| `11-drain` | 排空时序图 | AdminPort、route、runtime、Engine、actor 和 classloader 的关闭顺序 |

设计正文位于 [`../AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md`](../AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md)。

重新生成静态图时，先安装 Mermaid CLI，再在本目录执行以下命令。

```sh
for f in *.mmd; do mmdc -i "$f" -o "${f%.mmd}.svg" -b white; done
```

当前静态图已由 Mermaid CLI 12.2.0 生成。设计文档中的 11 个 Mermaid 块均已通过 Mermaid 11 语法解析。
