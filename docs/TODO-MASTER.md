# 项目追踪入口

- [文档总导航](README.md)，整合后的全部使用指南、语言手册、架构设计、性能报告与进度追踪入口。
- [Actor 集成使用指南](actor-guide/README.md)，面向初学者的 Scheme ↔ Akka/Parrot 完整使用手册与场景实例。
- [总任务清单](TASKS.md)，唯一任务状态、实现、缺口、依赖与退出条件。
- [完整执行计划](EXECUTION-PLAN.md)，两个仓库的实现顺序、验证命令和退出条件。
- [当前范围](progress/scope.json)，活动任务和移除记录。
- [当前执行说明](progress/current.json)，当前任务、队列、交付分组、证据批次和限制。
- [项目配置](progress/config.json)，两个仓库映射、阶段和允许浏览文档。
- [Scheme 架构设计](AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md)，Akka 双向集成的详细架构、API、时序、生命周期和验证边界。
- [静态设计图](design-diagrams/README.md)，11 张架构、模块、线程、路由、状态、部署和处理流程图的 SVG 与 PNG，以及本轮 runtime-06 与 parrot-06 的测试证据。
- [T04 性能报告](PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md)，Scheme actor 三阶段堆内存优化演进、1,000 actor 堆剖析对比与 10 万–100 万（10% 活跃）规模基准报告。

工作区根目录执行以下命令（追踪数据已整合至 `parrot-scheme-jvm/docs/`）：

```sh
python3 tools/progress_tracker.py --root parrot-scheme-jvm check
python3 tools/progress_tracker.py --root parrot-scheme-jvm sync-plan
python3 tools/progress_tracker.py --root parrot-scheme-jvm serve
python3 tools/progress_tracker.py --root parrot-scheme-jvm checkpoint --note "当前结果、未完成内容及下一动作"
python3 tools/progress_tracker.py --root parrot-scheme-jvm export --output parrot-scheme-jvm/docs/progress/PROJECT_TODO_OFFLINE_22.html
```

服务只监听本机，启动命令会输出实际 URL。保存点只保存追踪文件和证据摘要，不代替两个 Git 仓库的源码提交或远程备份。
