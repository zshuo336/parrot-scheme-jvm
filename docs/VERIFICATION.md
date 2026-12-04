# 独立语言工程的验证

在项目根目录执行以下命令。JDK 11 和 21 分别通过 `JAVA_HOME` 选择。Maven 首次解析依赖需要可用的 Maven 仓库，已有本地依赖时可增加 `-o`。

```sh
mvn clean install
python3 -B examples/check.py
JAR="$PWD/cli/target/parrot-scheme-jvm-cli-0.2.0-SNAPSHOT.jar"
python3 -B tools/run_public_r6rs_cases.py --jar "$JAR" --java "$JAVA_HOME/bin/java" --output target/public-r6rs
```

公开用例逐个启动 CLI，并核对输出、错误流、退出码和输入摘要。每次验证选择新的输出目录。

## 文件打开选项

在独立源码根目录指定待测 CLI 的绝对路径和一个新证据目录。驱动在临时目录准备真实文件，按 R6RS 库报告 8.2.2 核对八组选项、三种端口方向和两种文件初态。每一项都比较 Scheme 的打开结果、错误类型或初始位置，并从操作系统读取最终字节。可将 `--` 后面的命令换成其他 R6RS 实现的程序入口，运行同一份 Scheme 源码。

```sh
python3 -B tools/verify_file_options.py --output target/file-options -- java -jar "$PWD/cli/target/parrot-scheme-jvm-cli-0.2.0-SNAPSHOT.jar"
```

## 仓外 Java 调用方升级与回退

在 Linux 或 macOS 上，将选定 JDK 的 `bin` 加入 `PATH`。指定两个独立发布目录和一个尚不存在的证据目录，运行以下命令。

```sh
bash tools/verify_sdk_upgrade.sh /path/to/old-release /path/to/new-release /path/to/evidence
```

工具从两个 SDK 解压并核对校验和，只用旧 SDK 编译一次 Java 调用方。三个独立进程按旧版、新版、旧版的顺序启动，每步核对加载的 VM JAR、原调用方字节和持久化记录。最后一个旧版进程读回新版写出的全部历史。证据目录保存 VM 与调用方摘要、三个阶段的实际输出和数据文件。

## 核对 R6RS 条文与测试方法

完成一次 `mvn clean verify` 后，在同一份源码中执行以下命令。工具使用 Python 3.9+，报告文件名应为新路径。

```sh
python3 -B tools/verify_r6rs_obligations.py \
  --reports core/target/surefire-reports cli/target/surefire-reports cli/target/failsafe-reports \
  --output target/r6rs-obligations.json
```

工具核对 223 节正文、748 个声明形式、404 条已整理的义务及其实现和测试方法。每个映射使用的 Java 方法都必须出现在本次成功的 XML 中。报告保留原文章节地址、测试方法和 JDK 版本。此检查能发现规范清单、源码和测试证据之间的漂移。完整符合性另需核对实现覆盖范围和每个测试的实际断言。

## Chez 与外部套件

已通过公开 CLI 程序的发布版本，可以复用该批 JVM 原始记录，与冻结 Chez 逐项比对。参数须指向同一发布 JAR、对应的公开程序报告和新的输出目录。每项记录包含源码摘要、章节、双方输出及参考进程退出状态。存在任何差异时命令返回非零。输出差异还需区分规范要求、实现允许的取值、诊断与参考进程运行失败。

```sh
python3 -B tools/compare_public_chez.py --public-report target/public-r6rs/report.json \
  --jar "$JAR" --chez-runtime "$CHEZ_RUNTIME" --output target/public-chez
```

用 `tools/freeze_chez_runtime.py` 的 `--executable`、`--petite`、`--scheme` 和 `--source-root` 指定同一份 Chez 构建及其 Git 源码，`--output` 指向空的新目录。将生成的目录赋给 `CHEZ_RUNTIME`。外部 Racket R6RS 套件、上游许可证和输入摘要随源码交付。

```sh
python3 -B tools/run_r6rs_differential.py --jar "$JAR" --java "$JAVA_HOME/bin/java" \
  --chez-runtime "$CHEZ_RUNTIME" --cases testkit/r6rs/differential.json --output target/chez-diff
python3 -B tools/run_external_r6rs.py --jar "$JAR" --java "$JAVA_HOME/bin/java" \
  --chez-runtime "$CHEZ_RUNTIME" --suite testkit/upstream/racket-r6rs --output target/external
python3 -B tools/run_r6rs_differential.py --jar "$JAR" --java "$JAVA_HOME/bin/java" \
  --chez-runtime "$CHEZ_RUNTIME" --cases testkit/r6rs/upstream-portability.json --output target/portable-ports
```

原样套件的主聚合在本版本报告 8,901 项中的 7 项失败。1 项要求特定实现的报错文字，4 项要求自定义文本端口位置是整数，另 2 项源于上游回调把字符数量作为子串结束下标。两个上游入口还引用了缺失的库或过程。原样运行器保留这些失败并返回非零。可移植用例分别验证词法条件、错误消息、端口位置往返、写回调起始位置和数量。完整符合性还需逐条核对 R6RS 主报告和库报告的义务。
