# Maven 业务接入

运行库坐标为 `parrot.lang.scheme:parrot-scheme-jvm:@VERSION@`。业务项目可直接复制示例 POM 的依赖及仓库配置，把 `scheme.repository` 指向发布仓库的绝对文件 URI 或企业 Maven 仓库地址。第三方运行依赖和编译插件由 Maven Central 或现有镜像提供。

固定版本使用普通 Maven 配置，各版本的制品存放在各自的版本目录。使用时间戳快照且多个业务共用 Maven 本地缓存时，在各项目的 `.mvn/maven.config` 增加一行 `-Daether.artifactResolver.snapshotNormalization=false`，以便保留带时间戳的 JAR 文件名。时间戳快照的发布示例已包含该配置。

在解压的发布目录执行以下命令。Linux 和 macOS 使用冒号分隔类路径。

```sh
shasum -a 256 -c SHA256SUMS
shasum -a 256 -c maven-files.sha256
cd maven-example
mvn -B -C compile org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath -Dmdep.outputFile=target/classpath.txt
java -cp "target/classes:$(cat target/classpath.txt)" EmbeddingExample
java -cp "target/classes:$(cat target/classpath.txt)" EmbeddingContracts
java -cp "target/classes:$(cat target/classpath.txt)" NativeCatalogExample
```

三个程序分别输出 `(42 "strasse" #t)`、`嵌入验证通过` 和 `(250 240 unknown invalid-sku)`。离线项目可直接使用 SDK 内的 `lib/`。本版的 Git 提交和运行库坐标见 `release.json`。
