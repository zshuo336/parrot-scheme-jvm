# parrot-scheme-jvm

独立 JVM Scheme 解释器与 Akka/Parrot 双向 Actor 运行时。最低运行环境为 Java 11（推荐 JDK 21 以启用虚拟线程承载高并发 Scheme Actor），构建使用 JDK 和 Maven。根项目包含 `core`、`akka-api`、`akka-runtime`、`actor-launcher` 和 `cli` 五个模块。

- **文档总入口**：[文档中心](docs/README.md)（已整合原顶层 `docs/` 与本仓库 `docs/`）
- **Actor 双向集成教程**：[Scheme × Akka/Parrot 使用指南](docs/actor-guide/README.md)（含总体原理、方法论、零 Java 启动 `bin/parrot-scheme-actor`、Java↔Scheme 双向互调、[安全沙箱与 `+datum` 协议教程](docs/actor-guide/08-security-datum-and-config-dsl.md) 及可运行示例 [examples/actor/](examples/actor/README.md) · [examples/security/](examples/security/README.md)）
- **架构与安全**：[Engine 分层安全与数据协议设计](docs/ENGINE-SECURITY-AND-DATA-PROTOCOL.md) · [Akka 双向集成架构设计](docs/AKKA-BIDIRECTIONAL-INTEGRATION-DESIGN.md) · [设计图谱](docs/design-diagrams/README.md) · [百万级 Scheme Actor 性能报告](docs/PERFORMANCE-REPORT-T04-SCHEME-ACTOR-SCALE.md) · [跨仓库任务总览](docs/TODO-MASTER.md)

从闭包、宏和多值入手，再运行词频统计、表达式求值器和多库账本。[分级示例与运行方式](examples/README.md)

在已安装 JDK 和 Maven 的机器上复建发布版本，可使用配套的[离线源码构建包说明](docs/OFFLINE-BUILD.md)。

语法、标准库和导入规则见[R6RS 中文手册](docs/R6RS-LANGUAGE-REFERENCE.md)。按过程名称查询参数形式见[官方声明索引](docs/reference/R6RS-DECLARATIONS.md)。

运行完整 Maven 测试、公开 R6RS 程序、Chez 差分及外部原样套件的命令见[独立验证](docs/VERIFICATION.md)。

## 0.2.8 的变更

当复数底数接近 1 且精确指数超出双精度范围时，`expt` 会在乘以指数后对中间值舍入。例如，取 `n = 2^1050` 和 `z = 1.0 + i·2^-1050`，`(expt z n)` 的结果约为 `0.5403023058681398+0.8414709848078965i`。0.2.7 在该输入上返回 NaN。浮点指数也支持此类缩放。例如当指数为 `0.0 + i·2^900`、底数为 `1.0 + i·2^-900` 时，可保留约 `2.1761028856184312e-272` 的虚部。

## 0.2.7 的变更

修复复数换底对数在接近 1 时提前下溢的问题。令 `z` 为 `(make-rectangular 1 (expt 10 -400))`，`(log z z)` 的结果为 `1.0+0.0i`。[可运行的 R6RS 示例](testkit/r6rs/complex-log-change-of-base.json)

对于接近 1 的复数，两个不同底数也可以分别得到 0.5 和 2。候选 SDK 的公开用例覆盖两个新增程序。JDK 11、21 的 CLI 和仓外 Java 嵌入入口均通过 70 组 GNU MPC 高精度数值对照。

固定版通过 Linux JDK 11、21 各 1,446 项 Maven 测试。发行 CLI 和两份仓外 Java 客户各通过 961 个公开程序。与从源码构建的冻结 Chez 对照，866 个程序的输出和退出状态严格一致。版本和使用范围见[验证方法](docs/VERIFICATION.md)。

## 0.2.6 的变更

Java 传入不完整的 UTF-16 代理项或超过 1 MiB 的源码时，Reader 与 Engine 报告第一个无法接收字符的字节偏移、行和列。SDK 附带升级回退脚本及 Java 示例客户，可直接使用两个版本的 SDK ZIP 演练进程重启后的数据往返。[业务接入与升级](docs/JAVA-SDK.md#升级和回退现有-java-业务)

## 0.2.6 正式版的验证范围

发行版在 Linux 的 JDK 11 和 21 各通过 1,444 项 Maven 测试，并分别完成两小时运行。发行 CLI 和两个在源码仓外编译的 Java 客户各自运行 959 个公开 Scheme 程序，全部得到预期结果。第三方套件的 25 个有效独立入口中，原样运行通过 23 个，使用可移植断言后通过全部 25 个。[构建、仓外程序与第三方套件复验](docs/VERIFICATION.md)

冻结 Chez 与发行 VM 在 959 个程序中有 866 个严格一致，93 个存在输出、诊断、退出状态或运行超时差异。逐库实测覆盖 26 个标准库的 1,466 个导出绑定和 614 个不同过程。完整 R6RS 符合性仍在按条文审查。[R6RS 语言手册](docs/R6RS-LANGUAGE-REFERENCE.md) · [差分与标准过程复验](docs/VERIFICATION.md#chez-与外部套件)

## 业务项目使用发行包

需要在断网的业务项目执行 `mvn clean package` 时，可以用同版 SDK 和离线复建包生成带独立依赖缓存的 Java 工程。[离线 Maven 接入步骤](docs/JAVA-SDK.md#用-maven-构建仓外-java-项目)

Java 11 及以上的项目可以直接消费发行目录。使用 Maven 时，读取该目录的 `MAVEN.md`，复制其中示例 POM 的仓库配置和固定版本依赖。坐标的 groupId 为 `parrot.lang.scheme`，artifactId 为 `parrot-scheme-jvm`。发行目录的 `release.json` 可用于确认所选版本的源码提交。

使用二进制 SDK 时，解压 `parrot-scheme-jvm-sdk.zip`，在解压目录运行以下命令。第一条直接运行 Scheme，后三条编译并运行一个独立 Java 调用方。

```sh
java -jar cli.jar examples/tail-sum-display.ss
mkdir -p classes
javac --release 11 -cp 'lib/*' -d classes examples/EmbeddingExample.java
java -cp 'classes:lib/*' EmbeddingExample
```

Linux 与 macOS 使用上述类路径。Windows 的最后一条使用 `java -cp "classes;lib/*" EmbeddingExample`。Java 程序的预期输出是 `(42 "strasse" #t)`。

## 从 GitHub 构建固定版本

以下命令检出固定版本 0.2.7，构建本机 Maven 依赖并实际运行一个 Scheme 脚本。首次构建需要 JDK、Maven 和可用的依赖仓库。

```sh
git clone --branch v0.2.7 --depth 1 https://github.com/zshuo336/parrot-scheme-jvm.git
cd parrot-scheme-jvm
mvn install
bin/parrot-scheme examples/tail-sum-display.ss
```

完成后，其它 Java 项目可从本机 Maven 仓库引用 `parrot.lang.scheme:parrot-scheme-jvm:0.2.7`。

## 构建与运行

```sh
mvn install
bin/parrot-scheme examples/tail-sum-display.ss
```

示例先输出 `Hello World`，再输出 `5000050000`。也可以将 `cli/target/parrot-scheme-jvm-cli-0.2.8.jar` 复制到其它目录，用 `java -jar` 启动。交互终端运行 `bin/parrot-scheme --repl`。已缓存构建依赖时，`mvn -o install` 可离线运行。

## 嵌入 Java

从本版源码执行 `mvn install` 时，Maven 坐标为 `parrot.lang.scheme:parrot-scheme-jvm:0.2.8`。应用创建 `parrot.lang.scheme.Engine`，调用 `evaluate`，读取返回的 `Result.value`，最后关闭引擎。第三方库由 Maven 传递解析。

```java
try (Engine engine = new Engine(System.out::print)) {
    Engine.Result result = engine.evaluate("demo.ss", "(import (rnrs)) (+ 40 2)");
    System.out.println(Engine.write(result.value));
}
```

独立消费示例自带 POM。先在根目录运行 `mvn install`，再执行以下命令。

```sh
cd examples/embedding
mvn compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
java -cp "target/classes:$(cat target/classpath.txt)" EmbeddingExample
```

示例输出 `(42 "strasse" #t)`。

## 历史版本记录

候选版 `0.2.4-rc.1` 修复了宽哈希键。当哈希表使用 `equal-hash` 与 `equal?` 时，用 262,144 字节的字节向量或含 262,144 个元素的向量作为键，均可用独立分配的等价键查回值。语言改动在 JDK 11、21 各通过 1,409 项测试。924 个公开程序通过，836 个与冻结 Chez 的输出严格一致。[复验命令](docs/VERIFICATION.md)

候选版 `0.2.4-rc.4` 支持用大精度参数输出并读回数值。例如 `(number->string 1.5 10 1048576)` 返回 `"1.5|1048576"`。读取精确数 `#e1.25|2147483648` 得到 `5/4`。[公开回归程序](testkit/r6rs/base-numeric-contract.json)

候选版 `0.2.4-rc.3` 修复了长列表查找。`memq`、`memv`、`member` 和三个关联表查找过程现在可以返回第 1,048,577 个数对处的匹配结果。查找按顺序读取，命中后保留原尾链或关联项。[公开回归程序](testkit/r6rs/list-utility-contract.json)

候选版 `0.2.4-rc.2` 还支持对循环链使用超出 64 位的精确下标。`list-ref` 返回元素，`list-tail` 保留原链中对应的数对身份。JDK 11 和 21 各通过 1,410 项单元与集成测试。独立整数模型核对了 588 组前缀、周期和下标组合。[列表使用说明](docs/R6RS-LANGUAGE-REFERENCE.md)

固定版 0.2.3 的 923 个公开程序全部通过，835 个与 Chez 严格一致，88 个差异已逐项记录。该版本在第三方套件的 25 个有效独立入口中原样通过 23 个，采用可移植断言后通过 25 个。

## 生成独立发布包

在源码仓库运行 `python3 -B tools/release.py ../releases/版本目录`。入口使用 Git 的当前提交、Python 3.9+、Maven、JDK 及 tar；需要随包发布的修改应先提交。可通过 `--seed-repository /路径/Maven缓存` 复制已有第三方依赖和插件以加快构建。构建在临时缓存中安装和部署项目制品。

目标目录包含源码归档、SDK、Maven 文件仓库、固定版本消费示例、Git 提交和校验和。业务接入说明为包内的 `MAVEN.md`。发布完成后可将整个版本目录移动到交付位置。

需要无 Maven 的 Java 运行环境时，先执行 `mvn install`，再执行 `python3 tools/package_sdk.py target/parrot-scheme-jvm-sdk.zip`。已预热依赖的构建机可加入 `--offline`。解压后即可编译并运行独立 Java 示例。[二进制包与嵌入约定](docs/JAVA-SDK.md)
