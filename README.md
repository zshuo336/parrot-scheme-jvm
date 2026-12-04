# parrot-scheme-jvm

独立 JVM Scheme 解释器。最低运行环境为 Java 11，构建使用 JDK 和 Maven。根项目包含 `core` 和 `cli` 两个模块。

从闭包、宏和多值入手，再运行词频统计、表达式求值器和多库账本。[分级示例与运行方式](examples/README.md)

语法、标准库和导入规则见[R6RS 中文手册](docs/R6RS-LANGUAGE-REFERENCE.md)。按过程名称查询参数形式见[官方声明索引](docs/reference/R6RS-DECLARATIONS.md)。

运行完整 Maven 测试、公开 R6RS 程序、Chez 差分及外部原样套件的命令见[独立验证](docs/VERIFICATION.md)。

## 构建与运行

```sh
mvn install
bin/parrot-scheme examples/tail-sum-display.ss
```

示例先输出 `Hello World`，再输出 `5000050000`。也可以将 `cli/target/parrot-scheme-jvm-cli-0.2.0-SNAPSHOT.jar` 复制到其它目录，用 `java -jar` 启动。交互终端运行 `bin/parrot-scheme --repl`。已缓存构建依赖时，`mvn -o install` 可离线运行。

## 嵌入 Java

Maven 坐标为 `parrot.lang.scheme:parrot-scheme-jvm:0.2.0-SNAPSHOT`。应用创建 `parrot.lang.scheme.Engine`，调用 `evaluate`，读取返回的 `Result.value`，最后关闭引擎。第三方库由 Maven 传递解析。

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

示例输出 `(42 "strasse" #t)`。当前拆分制品使用开发版本号，完整 R6RS 符合性仍在验收。

需要无 Maven 的 Java 运行环境时，先执行 `mvn install`，再执行 `python3 tools/package_sdk.py target/parrot-scheme-jvm-sdk.zip`。已预热依赖的构建机可加入 `--offline`。解压后即可编译并运行独立 Java 示例。[二进制包与嵌入约定](docs/JAVA-SDK.md)
