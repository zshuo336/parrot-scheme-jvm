# Java 业务嵌入

最低运行环境为 Java 11。业务依赖的 groupId 为 `parrot.lang.scheme`，artifactId 为 `parrot-scheme-jvm`。在完整发行目录中查看 `release.json` 的 `coordinate`。单独取得 SDK 时，在解压目录执行以下命令即可读取本包实际包含的 Maven 版本。

```sh
unzip -p lib/parrot-scheme-jvm-*.jar META-INF/maven/parrot.lang.scheme/parrot-scheme-jvm/pom.properties
```

在独立语言源码根目录执行 `mvn install` 会安装父 POM、运行库和 CLI。另一台构建机需要安装同一源码，或者从组织的 Maven 仓库解析这些制品。运行库通过 Maven 引入 ICU4J 和 Commons Numbers Complex。

Java 字符串含有未配对的 UTF-16 代理项时，`Source.Error.span` 指向第一个非法码元之前的 UTF-8 字节边界。超过 1 MiB 源码上限时，位置指向第一个放不下的 Unicode 标量。行和列从 1 开始，列按 Unicode 标量计数。

从发行仓库使用时间戳快照时，锁定发布目录内 `release.json` 的坐标。若多个业务项目共用 Maven 缓存，请在每个项目的 `.mvn/maven.config` 增加一行 `-Daether.artifactResolver.snapshotNormalization=false`。Maven 生成的类路径会保留版本文件名。已生成的旧类路径需要在启用选项后重新生成。直接使用二进制 SDK 的项目以各自解压目录中的 `lib/*` 运行。

## 从模块路径嵌入 Scheme

已有 `module-info.java` 的 Java 项目可以声明 `requires parrot.scheme.jvm;`。Java 包名为 `parrot.lang.scheme`。JDK 从发行 JAR 文件名推导自动模块名，部署时保留 SDK 的 `lib/` 中三个 JAR 的原名。业务只需发布自己的模块和这三个运行库。

在解压后的 SDK 目录，用 JDK 11 或以上在 Linux 运行下列命令。示例在临时目录创建一个定价模块，用 Scheme 精确有理数计算含税金额。

```sh
sdk_dir="$PWD"
client_dir=$(mktemp -d)
cd "$client_dir"
mkdir -p src/example.business/example/pricing
cat > src/example.business/module-info.java <<'JAVA'
module example.business {
    requires parrot.scheme.jvm;
}
JAVA
cat > src/example.business/example/pricing/Quote.java <<'JAVA'
package example.pricing;

import parrot.lang.scheme.Engine;

public final class Quote {
    public static void main(String[] args) {
        String program = "(import (rnrs)) "
                + "(define (gross n) (* n 6/5)) "
                + "(map gross '(20 25/2 0))";
        try (Engine engine = new Engine(System.out::print)) {
            System.out.println(Engine.write(engine.evaluate("price.ss", program).value));
        }
    }
}
JAVA
javac --release 11 --module-path "$sdk_dir/lib" --module-source-path src \
  -d classes --module example.business
jar --create --file business.jar -C classes/example.business .
java --module-path "$sdk_dir/lib:business.jar" --module example.business/example.pricing.Quote
```

输出为 `(24 15 0)`。升级时把启动参数中的 `$sdk_dir/lib` 切换到新版 SDK 的完整库目录。

## 升级和回退现有 Java 业务

给两个版本各建一个目录并解压 SDK。停止旧业务进程，用原业务 JAR 和新版完整的 `lib/*` 启动新进程。需要回退时，停止新进程并将运行类路径切回旧版目录。使用 Maven 的项目可以分别保存两次解析的完整运行类路径。

业务可先用两个 SDK ZIP 演练上述操作。用发行介质的 SHA256SUMS 核对下载的 ZIP，再进入解压后的新版 SDK 目录运行以下命令。环境需提供 JDK 11 或以上、Bash 及 SHA-256 命令。最后一个参数是新建的证据目录。

```sh
bash tools/verify_sdk_upgrade.sh /media/old/parrot-scheme-jvm-sdk.zip \
  /media/new/parrot-scheme-jvm-sdk.zip ./upgrade-result
```

脚本用旧版编译一次示例客户。三个 Java 进程依次用旧版、新版、旧版打开同一个数据目录。每步检查实际加载的运行库，写下一条 Scheme 数据并读回前面各阶段的记录。证据中的 `data/state-3.ss` 保存了回退后的三条记录。业务自定义的数据库迁移和外部服务状态需要使用业务自己的数据进行验收。

## 离线使用二进制包

### 用 Maven 构建仓外 Java 项目

准备 Python 3.9 以上、Maven 3.9.16、JDK 11 或 21。将同一发行版的 `parrot-scheme-jvm-sdk.zip` 和 `parrot-scheme-jvm-offline-build.zip` 放在同一目录。使用发行目录中的 `SHA256SUMS` 核对 SDK，用 `parrot-scheme-jvm-offline-build.zip.sha256` 核对复建包。

解压 SDK，在包含本说明和 `cli.jar` 的目录运行下列命令。新构建的 SDK 自带 `tools/prepare_offline_maven.py`。已发行的 0.2.2、0.2.3 和 0.2.4-rc.5 使用当前源码仓中同名的 Python 单文件工具，第一条命令指向该文件即可。

```sh
python3 -B tools/prepare_offline_maven.py "/介质/发行包" "./业务示例"
cd "./业务示例"
mvn clean package
java -cp 'target/scheme-embedding-1.0.jar:lib/*' EmbeddingExample
java -cp 'target/scheme-embedding-1.0.jar:lib/*' EmbeddingContracts
java -cp 'target/scheme-embedding-1.0.jar:lib/*' NativeCatalogExample
```

三个程序依次输出 `(42 "strasse" #t)`、`嵌入验证通过` 和 `(250 240 unknown invalid-sku)`。Windows 请将类路径中的冒号换为分号，并使用双引号。请将第二个参数指向尚未创建的目录，其父目录须存在。Linux 上的项目路径含中文时，运行 JDK 11 的终端应使用已安装的 UTF-8 locale。例如在 Ubuntu 中可先执行 `export LC_ALL=C.UTF-8`。

工具按包内清单校验全部文件，将发行版 VM、父 POM、已测试的插件和传递依赖放入项目的 `.mvn/repository`。从项目根目录执行 Maven 会读取 `.mvn/maven.config` 并离线构建。可以替换 `src/main/java` 中的业务代码。移动项目时一并复制隐藏的 `.mvn` 目录。运行时需一起分发业务 JAR 和 `lib/`，归属和许可信息在 `THIRD-PARTY.json` 和 `licenses/`。

### 用 javac 直接编译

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

## 运行 Scheme Actor 的 Akka 示例

SDK 同时在 `lib-akka/` 提供 `parrot-scheme-jvm-akka-api`、`parrot-scheme-jvm-akka-runtime`、Akka Typed 2.6.20、Scala 2.13.16 及其运行依赖。只运行纯 Scheme 业务时使用 `lib/*`。需要创建 Scheme actor、处理 Akka 消息或向 Akka actor 发消息时，把两个目录都加入类路径。

解压 SDK 后执行以下命令。`orders.ss` 的 `handle-message` 在连续 ASK 之间保留总数，示例输出 `total=42`。

```sh
mkdir -p classes
javac --release 11 -encoding UTF-8 -cp 'lib/*:lib-akka/*' -d classes examples/AkkaSchemeExample.java
java -cp 'classes:lib/*:lib-akka/*' AkkaSchemeExample examples/akka/orders.ss
```

Windows 的类路径分隔符为分号，引号使用双引号。Maven 项目可直接依赖 `parrot.lang.scheme:parrot-scheme-jvm-akka-runtime:0.2.8`，示例工程位于源码的 `examples/akka`。`examples/akka/src/main/resources/orders.ss` 给出完整脚本，`AkkaSchemeExample.java` 负责创建 `AkkaSchemeActorSystem`、spawn、ASK、关闭。

Akka actor 的消息处理由 `SchemeEngineBehavior` 在独立的 owner thread 执行。业务代码在消息回调里再发起 ASK 时使用异步宿主调用，不能阻塞 Akka dispatcher。`SpawnOptions` 当前只支持 `STOP`，`RESUME`、`RESTART` 和 `ESCALATE` 会在构造时被拒绝。

SDK 的 `THIRD-PARTY.json` 把 Akka 运行依赖标为 `akka-and-cli`。升级时同时替换 `lib/` 和 `lib-akka/`，回退时切回旧 SDK 的两个目录。只替换其中一个目录会造成 Scheme 核心与 Akka runtime 版本不一致。

Windows 的 Java 类路径分隔符为分号。第一个 Java 示例输出 `(42 "strasse" #t)`。第二个示例展示应用提供库源码、接收输出、读取多值、捕获带源码位置的 Scheme 条件以及出错后重新求值。CLI 脚本输出 `Hello World` 和 `5000050000`。

## Scheme 调用 Java 业务函数

`NativeCatalogExample.java` 把 Java 商品目录作为带版本的 Scheme 库注册到一个引擎。库名参数 `"shop catalog"`、版本 `List.of(BigInteger.ONE)` 对应脚本中的 `(import (shop catalog (1)))`。脚本随后可以像调用普通 Scheme 过程一样调用 `(unit-price "tea")`。

每个导出项由 `NativeLibrary.Function` 声明最少和最多参数个数。示例回调接收一个 `Value.Str`，返回一个只含单价的 `List<Value>`，用 `Value.FALSE` 表示找不到商品。传入非字符串时，回调使用调用点的 `Source.Span` 抛出 `Source.Error("assertion", ..., source)`，Scheme 用 `guard` 处理它。完整程序输出 `(250 240 unknown invalid-sku)`。同步回调在引擎求值线程执行，完成业务计算后应直接返回给引擎。

## 生命周期

需要处理二进制输入输出时，使用 `new HostIO(input, output, error)` 传入三个 Java 流。
使用 `new Engine(io, libraries, nativeLibraries, ResourceLimits.DEFAULT, workingDirectory)` 可为实例指定相对文件名的解析目录，宏展开、运行时与 eval 通过该 Path 的文件系统解析名称。例如，传入打开的 JDK ZIP 文件系统中的目录后，脚本可以从该归档读取资源。宿主应保持文件系统打开直到引擎关闭。

用 `try (Engine engine = new Engine(...))` 管理引擎。首次执行后在所属线程上求值和关闭。每次 `evaluate` 都提供来源文件名，诊断通过 `Source.Error` 返回；需要跨次保留交互定义时使用引擎的 `Interaction` 接口。Scheme 文件 I/O 使用宿主进程的权限，业务需要授权、事务和隔离时由调用方提供。

在同一 `Interaction` 中可将库声明、导入和首次调用一并提交。提交在登记、导入或编译期间被拒绝时，可以修改库源码后用相同库名和版本重试。此前成功加载的库继续使用原有状态。已开始执行的库初始化器若抛错，该会话会记录初始化失败，后续导入会继续报告错误。此时需要重新初始化库的应用可创建新会话。宏展开期间的宿主输出、文件写入等外部效果由应用管理。

## 在 Java 工作线程上运行多个引擎

业务可以在当前线程直接调用 `Engine.evaluate`。构造器只创建引擎，首次求值、打开交互会话或执行其它要求所属线程的操作时，引擎绑定该线程。之后在所属线程求值和关闭。同一线程可以轮流使用多个引擎。并行求值时，让各个工作线程分别持有自己的引擎。需要从另一线程取消时，调用对应的 `Fiber.cancel()`，随后由所属线程推进执行并取得终态。

每个 `Interaction` 保留自己的变量和端口。为各引擎传入各自的库源码、宿主库、输出流和工作目录，可让它们使用相同的 Scheme 库名和相对文件名。工作目录用于解析相对路径。各引擎仍处于同一个 JVM，业务传入的共享流、Java 对象和同一文件路径仍是共享资源。

在含有 `EmbeddedIsolation.java` 的 SDK 解压目录中运行下面的示例。它先在同一线程操作两个引擎，再让八个工作线程各执行一个 Scheme 程序。每个程序加载自己的同名库，进入宿主回调，并写入自己目录的 `result.txt`。结果保留在命令创建的临时目录。

```sh
run_dir=$(mktemp -d)
javac --release 11 -encoding UTF-8 -cp 'lib/*' -d "$run_dir" examples/EmbeddedIsolation.java
set -- lib/parrot-scheme-jvm-*.jar
java -cp "$run_dir:lib/*" EmbeddedIsolation "$run_dir" "$1"
```
