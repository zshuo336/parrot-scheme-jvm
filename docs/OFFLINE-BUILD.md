# 离线复建独立 Scheme JVM

复建包内含指定版本的发布源码、第三方 Maven 依赖、插件及校验清单。在目标机器预先安装 JDK 11 或 21、Maven 3.9、Bash、tar 和 SHA-256 命令。解压发布的 `parrot-scheme-jvm-offline-build.zip` 后，在解压目录执行以下命令。输出目录须尚未创建。

```sh
bash rebuild.sh ../scheme-build
```

构建会向输出目录复制包内依赖并在 Maven 离线模式下运行核心单元测试、CLI 单元测试和 CLI 集成测试。随后运行尾递归求和示例，检查实际输出。源码、复建的 JAR、Maven 日志、测试 XML 和工具链版本均保存在输出目录。命令从系统 PATH 选择 Maven 和 Java，请将其配置为同一 JDK。

若复建包内包含 `published-sdk.sha256`，可以从同一源码和仓库重建完整的业务 SDK。另需 Python 3.9 或以上。执行 `bash rebuild.sh ../scheme-build --sdk`，得到 `../scheme-build/parrot-scheme-jvm-sdk.zip`。这条命令同时执行上述 Maven 测试，并从独立的嵌入示例解析运行依赖。输出目录内的 `sdk-byte-comparison.txt` 给出整个 ZIP 与原发行件的 SHA-256 比对结果。要重现某个发行包的全部字节，请使用该发行包的 Maven 和 JDK 版本。

`byte-comparison.txt` 分别记录核心 JAR 和 CLI JAR 与发布版的 SHA-256 比对结果。不同版本的编译器可能生成不同字节。要求逐字节一致的发行复核，还需在输出目录的 `parrot-scheme-jvm` 子目录用 `sha256sum -c /解压目录/published-jars.sha256` 检查退出码；macOS 可用 `shasum -a 256 -c`。完整标准验收另有公开程序、外部套件和差分报告。

部分老版本的 Maven POM 在发布时移除了原文件头。复建包引用 `org.sonatype.forge:forge-parent:5` 时，可在 `build-notices/forge-parent-5/` 查看 Sonatype 的授权原件、许可全文与逐字节核对依据。RC9 和 RC10 在发行目录提供相同的伴随文件。[来源说明](../licenses/build/forge-parent-5/README.md)

在独立源码主仓中可用下列命令生成配套复建包。工具使用一个空 Maven 缓存执行验收，只打包该次解析到的第三方 POM 和 JAR。使用只读文件镜像时可追加 `--mirror /镜像绝对路径`。

复建包的 `BUILD-DEPENDENCIES.json` 列出每个构建用 JAR 的 SHA-256、对应 POM 和内含的 LICENSE、NOTICE、COPYING 文件位置与摘要。POM 条目保留自身声明、父链以及有声明的来源文件。路径相对于解压后的 `repository/`。空的声明或文件列表表示需要查阅该依赖的其他来源。RC9 的清单单独放在发行目录中；可用当前源码的 `python3 -B tools/build_dependency_inventory.py /解压目录/repository /新文件.json` 从实际随包依赖重新生成。

```sh
python3 -B tools/package_offline_build.py /发布目录 /输出目录/parrot-scheme-jvm-offline-build.zip
```

工具同时生成同名的 `.zip.sha256` 文件。接收方取得两个文件后，在其所在目录运行 `sha256sum -c parrot-scheme-jvm-offline-build.zip.sha256`，校验通过后再解压。
