# 独立语言工程的验证

在项目根目录执行以下命令。JDK 11 和 21 分别通过 `JAVA_HOME` 选择。Maven 首次解析依赖需要可用的 Maven 仓库，已有本地依赖时可增加 `-o`。

```sh
mvn clean install
python3 -B examples/check.py
JAR="$PWD/cli/target/parrot-scheme-jvm-cli-0.2.8-rc.1.jar"
python3 -B tools/run_public_r6rs_cases.py --jar "$JAR" --java "$JAVA_HOME/bin/java" --output target/public-r6rs
```

公开用例逐个启动 CLI，并核对输出、错误流、退出码和输入摘要。每次验证选择新的输出目录。

公开清单 `testkit/r6rs/report-derived-forms.json` 包含 15 个由 R6RS 示例构成的完整程序。附录 B 的八个派生形式覆盖命名循环、递归初始化、同时和顺序多值绑定、辅助关键字及卫生宏。库报告 §12.6 至 §12.8 的七个程序覆盖受控捕获、生成临时变量、过程宏及跨库展开；`identifier-syntax` 使用官方勘误中的修订定义。报告用 `<undefined>` 表示实现内部的未初始化位置；这些示例仅在初始化结束后读取，测试中将占位符绑定为 `#f`。可使用下文的 Chez 差分工具单独运行该清单。[附录 B](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-16.html) · [库报告第 12 章](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-13.html) · [官方勘误](https://www.r6rs.org/r6rs-errata.html)

## 在断网环境重建 R6RS 原文索引

独立源码仓随附 38 页用于提取声明的主报告与标准库正文、正文引用的 42 幅插图，以及两份含复制授权的页面。每个文件的官方 URL 和 SHA-256 记录在[原文清单](../testkit/standard/official/sources.json)。两份报告均允许免费复制全文或节选，并允许实现者据此修改文档。[主报告授权原文](../testkit/standard/official/r6rs-Z-H-1.html) · [标准库报告授权原文](../testkit/standard/official/r6rs-lib.html)

在源码根目录用 Python 3 执行以下命令。前两份索引从冻结的 HTML 重新提取。追踪工具再按原文章节解析，核对声明位置、插图、授权页和逐文件摘要。

```sh
out=$(mktemp -d)
python3 -B tools/build_r6rs_reference.py --output "$out" &&
cmp "$out/R6RS-DECLARATIONS.md" docs/reference/R6RS-DECLARATIONS.md &&
cmp "$out/r6rs-declarations.json" docs/reference/r6rs-declarations.json &&
python3 -B tools/build_r6rs_traceability.py --reference "$out/r6rs-declarations.json" --output testkit/standard/index.json --check
```

预期为 38 页、223 节、748 个声明形式。各项语义的实现情况见相应语言用例和验收记录。

## 精确角度约化

实数三角函数与极坐标对精确整数或有理数先约化角度。JDK 运行时从核心 JAR 读取定点 π/2，生成器以两个反正切级数的整数上下界确定其全部位，不需要额外的运行时库。内置表保存 133,120 个二进制小数位。超过表精度时，VM 使用 Chudnovsky 级数和整数平方根计算 π/2 的上下界，直到两端给出同一个定点整数。近极点的有理角会按需增加精度，精确半径可在转为双精度前放大极小分量。计算使用当前 Engine 的工作和存储额度。

从源码根目录可重新生成并比对内置表。

```sh
python3 -B tools/generate_half_pi.py /tmp/parrot-scheme-half-pi.bin
cmp /tmp/parrot-scheme-half-pi.bin core/src/main/resources/parrot/lang/scheme/half-pi.bin
```

## Unicode 15.1 验收

在独立源码仓准备 Python 3.9+、JDK 11 或 21 及 Bash。下载官方 [UCD.zip](https://www.unicode.org/Public/15.1.0/ucd/UCD.zip)，使用生成工具核对发布数据的 SHA-256。下面的 `cli.jar` 来自待验证的 SDK，两个输出目录使用新路径。

```sh
python3 -B tools/prepare_unicode_checks.py /path/to/UCD.zip target/ucd-inputs
bash tools/verify_unicode.sh target/ucd-inputs /path/to/cli.jar target/ucd-results
```

词法验收复用 Unicode 15.1 的分类原件。对全部 1,112,064 个标量，按 R6RS §4.1 和 §4.2.1 分别检查空白、词法分隔符、字符串续行空白和物理行尾。每个 ASCII 字符以及 Unicode 类别或属性变化两侧的标量，还会通过 Reader 读取标识符首字符、后续字符和相邻整数。运行结果写入 `Reader.stdout`，失败时报告具体码点和规则。

生成器从 Unicode 数据独立计算预期，JVM 测试直接调用该 JAR 的读取器分类及字符、字符串原语。检查覆盖全部 1,112,064 个 Unicode 标量、19,074 行正规化测试、894 个大小写上下文和 1,826 行词边界样例。270,317 个已分配且未列入正规化 Part 1 的标量另行检查四种形式的恒等性质。

发布 CLI 还会通过 `(rnrs unicode)` 运行生成的 Scheme 程序，对每一行官方正规化数据检查 20 个关系，对每一行词边界数据检查大写、小写、标题大小写和折叠结果。每组保存实际输出、错误流及处理行数，失败报告会指向官方数据行。原语检查与 CLI 检查覆盖相同输入时分别计数。

## 文件打开选项

在独立源码根目录指定待测 CLI 的绝对路径和一个新证据目录。驱动在临时目录准备真实文件，按 R6RS 库报告 8.2.2 核对八组选项、三种端口方向和两种文件初态。每一项都比较 Scheme 的打开结果、错误类型或初始位置，并从操作系统读取最终字节。可将 `--` 后面的命令换成其他 R6RS 实现的程序入口，运行同一份 Scheme 源码。

```sh
python3 -B tools/verify_file_options.py --output target/file-options -- java -jar "$PWD/cli/target/parrot-scheme-jvm-cli-0.2.8-rc.1.jar"
```

## UTF-8 与 UTF-16 的输入错误

在解压或构建 CLI 后运行以下命令，输出目录使用新路径。驱动只依赖 Python 标准库。它在临时工作目录中准备字节，使用直接转换、内存端口、磁盘和每次只返回一个字节的回调读取同一输入。包装其他 Scheme 实现或容器的启动命令时，需让 Scheme 进程以探针文件所在目录为当前工作目录，以便读取 `cases.scm`。

```sh
python3 -B tools/verify_stream_decoding.py --output target/stream-decoding -- java -jar "$PWD/cli/target/parrot-scheme-jvm-cli-0.2.8-rc.1.jar"
```

31 种输入覆盖起始标记和正文 U+FEFF、代理对、过长 UTF-8 序列、孤代理、截断及有效后缀。389 项观测逐项核对 Unicode 标量、错误模式以及 `raise` 后从同一端口继续读取的结果。UTF-8 使用 Python 的严格解码错误边界。UTF-16 将最后一个不完整码元作为单独错误处理，反映本 VM 的分组选择。原始输出、每一条预期与实际值以及比较失败均写入结果目录。

## 仓外 Java 调用方升级与回退

在 Linux 或 macOS 上，将选定 JDK 的 `bin` 加入 `PATH`。指定两个独立发布目录或两个 SDK ZIP，以及一个尚不存在的证据目录，运行以下命令。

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

工具核对 223 节、748 个声明形式及当前检出版本中整理的义务。正式标签 `v0.2.5` 包含 473 项义务，后续主线提交 `b147fad` 纳入基础类型和第一章的条文映射后共有 493 项。可从生成报告的 `obligations` 对象读取该次实际核对的条目。每个映射使用的 Java 方法都必须出现在本次成功的 XML 中。报告保留原文章节地址、测试方法和 JDK 版本。此检查能发现规范清单、源码和测试证据之间的漂移。完整符合性另需核对实现覆盖范围和每个测试的实际断言。

## Chez 与外部套件

要核对待交付 CLI 中实际包含的标准库，可以从独立源码目录运行以下命令。将 `JAR` 指向发行 SDK 解压后的 `cli.jar`，将 `CHEZ_RUNTIME` 指向冻结的 Chez 目录，输出参数使用新的目录。

```sh
python3 -B tools/verify_r6rs_exports.py --jar "$JAR" --java "$JAVA_HOME/bin/java" \
  --chez-runtime "$CHEZ_RUNTIME" --output target/standard-exports
```

工具从 Chez 的版本 6 环境独立枚举每个绑定，并区分过程和语法。它读取 JAR 内的 `libraries.properties` 核对导出名称和类别，再由两个解释器分别运行生成的 R6RS 程序。程序按前缀导入同一个库两次，使用 `free-identifier=?` 核对绑定身份，并在运行期、展开期和 `eval` 环境对每个过程执行 `procedure?`。RC6 的 26 个库共含 1,466 个“库名、标识符”组合。输出目录保存 Chez 枚举原件、54 个可重放程序、逐程序输出和汇总；任一差异使命令返回非零。过程本身的计算结果由下文的行为测试覆盖。

### 逐个调用标准库过程

在同一个源码目录使用发行 CLI 和冻结 Chez 运行下列命令。两个运行时分别执行普通导入、带前缀导入和显式环境的 `eval`。每个程序拥有独立工作目录，文件、端口及可变数据的操作均检查可观察的效果。

```sh
python3 -B tools/verify_r6rs_calls.py --jar "$JAR" --java "$JAVA_HOME/bin/java" \
  --chez-runtime "$CHEZ_RUNTIME" --output target/standard-procedure-calls
```

[调用清单](../testkit/standard/procedure-calls.json)用 `subject` 标出每条表达式中的被测过程。614 个不同的过程名对应各子库 667 个导出项及复合库 600 个导出项。每个运行时执行 3,801 个导出与入口组合，另有 6 个异常退出检查。正常退出采用 `(exit)`，异常退出采用 `(exit #f)`。每次独立进程都检查退出码、错误流、退出前标记及后续语句是否执行。

输出目录包含整份可运行程序、逐过程预期与实测值、进程输出、退出状态和摘要。汇总在 `report.json`，出现任一失败时工具返回非零。每个过程至少覆盖一种有效调用，完整语义还要结合参数变体、错误条件、数值边界及控制流的专项测试。

### 标准库阶段与外部套件

可先单独检查 26 个自带的 R6RS 标准库。每个库有一个程序分别在运行期、宏展开期和 `eval` 环境使用其代表绑定，另一个程序检查显式请求本发行未提供的版本 7 时的异常。共 52 个完整程序。运行以下命令时将 `JAR` 指向待测 CLI，将 `CHEZ_RUNTIME` 指向本机冻结的 Chez 运行时目录。

```sh
python3 -B tools/run_r6rs_differential.py --cases testkit/r6rs/standard-library-phases.json \
  --java "$JAVA_HOME/bin/java" --jar "$JAR" --chez-runtime "$CHEZ_RUNTIME" \
  --output target/library-phases
```

逐案报告记录两个解释器的输出、诊断和退出码。全量公开用例入口也会自动读取该清单。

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

给上面的 `run_external_r6rs.py` 命令增加 `--portable-io`，并使用新的输出目录，可在完整套件中复核相同的读写行为。此模式需要系统的 `patch` 命令。驱动向结果目录复制冻结清单中的文件，应用随源码提供的 `testkit/standard/racket-portable-io.patch`。报告中的 `variant` 标明运行模式，`changed_files` 给出两个测试库在改动前后的 SHA-256。

读取测试分别检查 `&lexical` 和 `&i/o-read`。文本输出测试每次最多消费一个字符，保存位置、写入额外字符，再恢复原位置并检查两次可见内容。全部 29 个入口均运行，包括上游缺少库或过程的两个入口。汇总的 `passed` 会因这些失败为假，脚本返回 1。核对 `completed`、每个入口的 `reported` 和 `totals` 下两个实现各自的结果；直接聚合、eval 聚合和独立运行分别计数。

## 固定版异机复建

候选版的清单使用 `prerelease_check: true`，构建机检出清单中的源码提交。正式版使用对应的 Git 标签，并核对它指向同一个提交。

维护者将发行版本、提交、测试数和发行 JAR 的 SHA-256 写入 `.github/rebuild.json` 后，GitHub Actions 会在 Ubuntu x86-64 的 JDK 11 和 21 上分别复建。每个任务从空 Maven 缓存构建，执行标准库测试、独立 CLI 示例及仓外 Java 调用方。使用发行 JDK 的任务还逐字节核对核心库和 CLI 的 SHA-256。任务附件包含环境、输出、制品摘要及 JUnit XML。可在仓库的 Actions 页面重新运行“固定版异机复建”。

## 业务嵌入的两小时长稳

在 Linux 上准备同版的源码归档、二进制 SDK 和 `SHA256SUMS`。选择 JDK 11 或 21，使 `java`、`jar` 和 `javac` 均来自该 JDK。从发行目录执行下面的命令，每次运行都会创建独立的测试目录。

```sh
set -eu
release_dir="$PWD"
sha256sum -c SHA256SUMS
result_dir=$(mktemp -d)
cd "$result_dir"
jar xf "$release_dir/parrot-scheme-jvm-sdk.zip"
sha256sum -c SHA256SUMS
tar -xzf "$release_dir/parrot-scheme-jvm-source.tar.gz" parrot-scheme-jvm/testkit/stress
mkdir classes
javac -encoding UTF-8 --release 11 -cp 'lib/*' -d classes \
  parrot-scheme-jvm/testkit/stress/java/parrot/lang/scheme/testkit/LanguageSoak.java
java -Xms64m -Xmx64m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError \
  -cp 'classes:lib/*' parrot.lang.scheme.testkit.LanguageSoak 7200 36000 \
  > observations.jsonl 2> stderr.log
tail -n 1 observations.jsonl
```

探针通过公共 SDK 运行加载库、尾调用、多纤程轮转、取消、异步回调及资源耗尽后的再次求值。约每十秒记录一行堆、线程和文件描述符采样。成功运行至少持续 7,200 秒、完成至少 36,000 轮，最后输出带有 `"event":"complete"` 和 `"passed":true` 的 JSON。用另一个 JDK 在新的测试目录执行同一批输入可核对两个运行环境。

## 复验 R6RS 附录 A 的参考模型用例

从 R6RS 网站下载 PLT Redex 模型归档。工具校验归档的 SHA-256，从上游源码读取 142 个返回值用例和 46 个异常用例，经冻结的 Chez 读取方言记法，在 CLI 和 Chez 中运行同一份 R6RS 程序。[官方归档](https://www.r6rs.org/refimpl/r6rs-plt-redex-model.tar.gz)

```sh
python3 -B tools/verify_r6rs_model.py --archive /path/to/r6rs-plt-redex-model.tar.gz \
  --chez-runtime /path/to/frozen-chez --jar /path/to/cli.jar --output target/redex-model
```

指定新的输出目录。每项均按上游行号保存源码、预期、退出码、标准输出和诊断。参数错误按 R6RS 条件类型核对，过程值通过实际调用观察。第 688 行在原环境中产生未绑定变量的语法条件，补齐绑定后再验证过程参数数量。第 434 行的 producer 需要一个参数，违反 §11.15 的零实参约定，模型期望参数错误。JVM 结果在 passed 字段，Chez 的逐项差异在 mismatches.chez。附录 A 是非规范性参考模型，本命令覆盖上述两类用例，完整标准的验收另按条文和库进行。

在同一命令中增加 `--suite dynamic-wind`，并指定另一空输出路径，可运行动态环境组的 24 个有终态的状态用例。程序核对返回值的数量与次序、可见变量的终值，以及跳入和跳出嵌套动态环境时回调记录的顺序。最终绑定为过程时观察其类型。上游第 1077 行没有终态，生成的输入清单保留其行号和 `diverges` 标记。

使用 `--suite letrec` 可以复验递归绑定组。该组共有 26 个程序，24 个指定可观察终态，覆盖互递归、初始化前读取和写入、顺序初始化以及重入初始化续体。每个程序分别核对返回值或断言条件，并保存模型列出的所有合法终态。模型将另两个在单值初始化位置返回多值的程序记为 unknown，工具将它们保存在 unspecified.json。两个实现都符合模型时，仍有可能选择不同的合法结果。different_stdout_lines 列出实际输出有差异的源文件行号。

使用 `--suite exceptions` 运行异常处理分组的全部 40 个程序。21 个值用例和 6 个错误用例也收录在默认组，其余 13 个用例给出允许的终态。工具核对零个或多个返回值、处理器再次抛出的对象、不可继续异常，以及恢复续体后仍可访问的局部绑定。第 1800 行还会核对嵌套 `dynamic-wind` 前后回调的十步次序。

使用 `--suite multiple-values` 检查多值分组的 37 个源程序。35 个程序给出可检验的终态，覆盖零值、单值、多值的传递、返回过程的实际调用、续体传值和返回值的次序。其中一个程序在源表达式返回后继续调用捕获局部变量的生产者，核对调用前后的计数和产生的两个值。第 1001 和 1010 行在单值位置收到多个值，模型给出的 unknown 原文单列于 `unspecified.json`。

使用 `--suite all` 可一次核对官方归档中 13 个分组的 338 个源程序。工具按源行执行 315 个有可核对终态的程序，另在 `coverage.json` 逐行记录 22 个允许未指定结果的程序和 1 个发散程序。部分程序允许多种结果，匹配其中任一种即可。每个执行目录包含测试程序、模型允许的结果、CLI 和 Chez 的实际输出。汇总报告的 `source_counts` 给出三类数量，`mismatches` 给出各实现偏离模型的源行。

```sh
python3 -B tools/verify_r6rs_model.py --suite all \
  --archive "$MODEL_ARCHIVE" --chez-runtime "$CHEZ_RUNTIME" \
  --jar "$JAR" --java "$JAVA_HOME/bin/java" --output target/model-all
```
