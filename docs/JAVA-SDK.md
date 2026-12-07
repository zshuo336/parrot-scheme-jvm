# Java 业务嵌入

最低运行环境为 Java 11。Maven 项目依赖 `parrot.lang.scheme:parrot-scheme-jvm:0.2.0-SNAPSHOT`。
在独立语言源码根目录执行 `mvn install` 会安装父 POM、运行库和 CLI。另一台构建机需要安装同一源码，或者从组织的 Maven 仓库解析这些制品。运行库通过 Maven 引入 ICU4J 和 Commons Numbers Complex。

从发行仓库使用时间戳快照时，锁定发布目录内 `release.json` 的坐标。若多个业务项目共用 Maven 缓存，请在每个项目的 `.mvn/maven.config` 增加一行 `-Daether.artifactResolver.snapshotNormalization=false`。Maven 生成的类路径会保留版本文件名。已生成的旧类路径需要在启用选项后重新生成。直接使用二进制 SDK 的项目以各自解压目录中的 `lib/*` 运行。

## 离线使用二进制包

解压 ZIP，在解压目录运行下面的命令。Java 业务的编译和运行类路径使用 `lib/*`。CLI 自带依赖，可单独运行。

```sh
shasum -a 256 -c SHA256SUMS
mkdir -p classes
javac --release 11 -encoding UTF-8 -cp 'lib/*' -d classes examples/*.java
java -cp 'classes:lib/*' EmbeddingExample
java -cp 'classes:lib/*' EmbeddingContracts
java -cp 'classes:lib/*' NativeCatalogExample
java -jar cli.jar examples/tail-sum-display.ss
```

解压后打开 `docs/R6RS-LANGUAGE-REFERENCE.md` 可离线查阅中文语法、标准库语义及实现限制。手册链接的声明索引、用例及多库程序均随包提供。

SDK 含小型语法示例、中型用法示例和大型多库程序。解压后，按 `examples/README.md` 中的说明可运行各个程序；安装了 Python 3 的环境也可以直接执行 `python3 examples/check.py` 核对输出。运行 Scheme 示例只需要 Java。

包内 `THIRD-PARTY.json` 列出运行依赖的 Maven 坐标、原始 JAR 的 SHA-256、使用范围和许可文件位置。Java 嵌入依赖 ICU4J 和 Commons Numbers Complex；CLI 还使用 Gson。SDK 的 `licenses/` 目录集中附上这些依赖的许可及 Commons 的 NOTICE，单独分发的 CLI 也带有对应原文。

Windows 的 Java 类路径分隔符为分号。第一个 Java 示例输出 `(42 "strasse" #t)`。第二个示例展示应用提供库源码、接收输出、读取多值、捕获带源码位置的 Scheme 条件以及出错后重新求值。CLI 脚本输出 `Hello World` 和 `5000050000`。

## Scheme 调用 Java 业务函数

`NativeCatalogExample.java` 把 Java 商品目录作为带版本的 Scheme 库注册到一个引擎。库名参数 `"shop catalog"`、版本 `List.of(BigInteger.ONE)` 对应脚本中的 `(import (shop catalog (1)))`。脚本随后可以像调用普通 Scheme 过程一样调用 `(unit-price "tea")`。

每个导出项由 `NativeLibrary.Function` 声明最少和最多参数个数。示例回调接收一个 `Value.Str`，返回一个只含单价的 `List<Value>`，用 `Value.FALSE` 表示找不到商品。传入非字符串时，回调使用调用点的 `Source.Span` 抛出 `Source.Error("assertion", ..., source)`，Scheme 用 `guard` 处理它。完整程序输出 `(250 240 unknown invalid-sku)`。同步回调在引擎求值线程执行，完成业务计算后应直接返回给引擎。

## 生命周期

需要处理二进制输入输出时，使用 `new HostIO(input, output, error)` 传入三个 Java 流。
使用 `new Engine(io, libraries, nativeLibraries, ResourceLimits.DEFAULT, workingDirectory)` 可为实例指定相对文件名的解析目录，宏展开和运行时使用同一目录。

用 `try (Engine engine = new Engine(...))` 管理引擎。首次执行后在所属线程上求值和关闭。每次 `evaluate` 都提供来源文件名，诊断通过 `Source.Error` 返回；需要跨次保留交互定义时使用引擎的 `Interaction` 接口。Scheme 文件 I/O 使用宿主进程的权限，业务需要授权、事务和隔离时由调用方提供。

在同一 `Interaction` 中可将库声明、导入和首次调用一并提交。提交在登记、导入或编译期间被拒绝时，可以修改库源码后用相同库名和版本重试。此前成功加载的库继续使用原有状态。已开始执行的库初始化器若抛错，该会话会记录初始化失败，后续导入会继续报告错误。此时需要重新初始化库的应用可创建新会话。宏展开期间的宿主输出、文件写入等外部效果由应用管理。
