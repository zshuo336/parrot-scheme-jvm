# Maven 业务接入

运行库坐标为 `parrot.lang.scheme:parrot-scheme-jvm:@VERSION@`。业务项目可直接复制示例 POM 的依赖及仓库配置，把 `scheme.repository` 指向发布仓库的绝对文件 URI 或企业 Maven 仓库地址。第三方运行依赖和编译插件由 Maven Central 或现有镜像提供。

多个业务项目共用 Maven 本地仓库并锁定不同时间戳快照时，在各项目根目录的 `.mvn/maven.config` 增加一行 `-Daether.artifactResolver.snapshotNormalization=false`。此项让 Maven 在运行类路径中保留带时间戳的 JAR 文件名。默认设置下，一个项目更新快照可能改变另一个项目先前生成的类路径所指向的文件。随包 Maven 示例已包含该配置。

在解压的发布目录执行以下命令。Linux 和 macOS 使用冒号分隔类路径。

```sh
shasum -a 256 -c SHA256SUMS
shasum -a 256 -c maven-files.sha256
cd maven-example
mvn -B -C compile org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath -Dmdep.outputFile=target/classpath.txt
java -cp "target/classes:$(cat target/classpath.txt)" EmbeddingExample
java -cp "target/classes:$(cat target/classpath.txt)" EmbeddingContracts
```

两个程序分别输出 `(42 "strasse" #t)` 和 `嵌入验证通过`。离线项目可直接使用 SDK 内的 `lib/`。本版的 Git 提交和运行库坐标见 `release.json`。
