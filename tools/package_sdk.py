"""从已安装的 Maven 制品组装可离线运行的 Java 嵌入包。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
from xml.etree import ElementTree
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]

NOTICES = {
    ("com.ibm.icu", "icu4j"): ["LICENSE"],
    ("org.apache.commons", "commons-numbers-complex"): ["META-INF/LICENSE", "META-INF/NOTICE"],
    ("com.google.code.gson", "gson"): ["META-INF/licenses/gson/LICENSE"],
    # Akka publishes its Apache-2.0 text at the release root rather than
    # inside the binary JAR. The bundled copy is pinned to Akka 2.6.20.
    ("com.typesafe.akka", "akka-actor_2.13"): ["@licenses/akka/LICENSE"],
    ("com.typesafe.akka", "akka-actor-typed_2.13"): ["@licenses/akka/LICENSE"],
    ("com.typesafe.akka", "akka-slf4j_2.13"): ["@licenses/akka/LICENSE"],
    ("com.typesafe", "config"): ["@licenses/config/LICENSE-2.0.txt"],
    ("org.scala-lang", "scala-library"): ["LICENSE", "NOTICE"],
    ("org.scala-lang.modules", "scala-java8-compat_2.13"): ["@licenses/scala-java8-compat/LICENSE"],
    ("org.slf4j", "slf4j-api"): ["@licenses/slf4j/LICENSE.txt"],
}


def runtime_classpath(pom, classpath, repository, offline):
    mvn = ["mvn", "-B", "-f", str(pom)]
    maven_settings = os.environ.get("PARROT_SCHEME_MVN_SETTINGS")
    if maven_settings:
        mvn.extend(["-s", maven_settings])
    if repository:
        mvn.append(f"-Dmaven.repo.local={repository.resolve()}")
    if offline:
        mvn.append("-o")
    subprocess.run([*mvn, "org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath",
                    "-DincludeScope=runtime", f"-Dmdep.outputFile={classpath}"], check=True)
    return [Path(p) for p in classpath.read_text().strip().split(os.pathsep)]


def third_party(cli, jars, embedded, akka):
    records = []
    notices = {}
    with ZipFile(cli) as shaded:
        for jar in sorted(jars):
            artifact = jar.parent.parent.name
            version = jar.parent.name
            if artifact.startswith("parrot-scheme-jvm"):
                # SDK 自身的 Akka API/runtime 没有第三方来源或许可。
                continue
            with ZipFile(jar) as dependency:
                owners = [(group, name) for group, name in NOTICES if name == artifact
                          and f"META-INF/maven/{group}/{name}/pom.properties" in dependency.namelist()]
                if not owners:
                    # Akka and Scala artifacts omit Maven metadata from their
                    # binary JAR. Match those configured coordinates by file name.
                    owners = [(group, name) for group, name in NOTICES
                              if jar.name.startswith(name + "-")]
                if len(owners) != 1 or jar.name != f"{artifact}-{version}.jar":
                    raise ValueError(f"缺少该运行依赖的来源或许可配置：{jar.name}")
                owner = owners[0]
                paths = []
                for entry in NOTICES[owner]:
                    if entry.startswith("@"):
                        source = ROOT / entry[1:]
                        data = source.read_bytes()
                    else:
                        data = ((ROOT / "licenses/gson/LICENSE").read_bytes() if artifact == "gson"
                                else dependency.read(entry))
                    if entry.startswith("@"):
                        path = f"licenses/{artifact}/{Path(entry).name}"
                    else:
                        path = f"licenses/{artifact}/{Path(entry).name}"
                    notices[path] = data
                    paths.append(path)
            records.append(dict(coordinate=":".join((*owner, version)),
                                scope=("core-and-cli" if jar in embedded
                                       else "akka-and-cli" if jar in akka else "cli-only"),
                                sha256=hashlib.sha256(jar.read_bytes()).hexdigest(), license_files=paths))
    notices["THIRD-PARTY.json"] = (json.dumps(records, indent=2, sort_keys=True) + "\n").encode()
    return notices


def package(out, repository, offline):
    version = ElementTree.parse(ROOT / "pom.xml").findtext("{*}version")
    name = f"parrot-scheme-jvm-{version}.jar"
    core = ROOT / "core/target" / name
    cli = ROOT / "cli/target" / f"parrot-scheme-jvm-cli-{version}.jar"
    example = ROOT / "examples/embedding"
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as temp:
        scratch = Path(temp)
        jars = runtime_classpath(example / "pom.xml", scratch / "embedding.txt", repository, offline)
        akka_jars = runtime_classpath(ROOT / "examples/akka/pom.xml", scratch / "akka.txt", repository, offline)
        cli_jars = sorted(set(runtime_classpath(ROOT / "cli/pom.xml", scratch / "cli.txt",
                                                repository, offline)) | set(akka_jars))
        matching = [jar for jar in jars if jar.name == name]
        if len(matching) != 1 or matching[0].read_bytes() != core.read_bytes():
            raise ValueError("业务消费者解析的 VM 与当前构建不同，请先执行 mvn install")
        if len({jar.name for jar in jars}) != len(jars):
            raise ValueError("运行依赖的文件名冲突")
        if not set(jars).issubset(akka_jars):
            raise ValueError("Akka 示例没有解析到 Scheme 运行库")
        akka = [jar for jar in akka_jars if jar.name.startswith(("parrot-scheme-jvm-akka-", "akka-",
                                                               "scala-", "config-", "slf4j-api-"))]
        files = {"lib/" + jar.name: jar for jar in jars}
        files.update({"lib-akka/" + jar.name: jar for jar in akka})
        notices = third_party(cli, set(cli_jars) - set(matching), set(jars), set(akka))
        files.update({"cli.jar": cli, "README.md": ROOT / "docs/JAVA-SDK.md",
                      "examples/README.md": ROOT / "examples/README.md",
                      "examples/check.py": ROOT / "examples/check.py",
                      "tools/prepare_offline_maven.py": ROOT / "tools/prepare_offline_maven.py"})
        for path in ("tools/verify_sdk_upgrade.sh", "testkit/java/parrot/lang/scheme/testkit/SdkUpgradeClient.java"):
            files[path] = ROOT / path
        files["docs/R6RS-LANGUAGE-REFERENCE.md"] = ROOT / "docs/R6RS-LANGUAGE-REFERENCE.md"
        files["docs/reference/r6rs-errata.html"] = ROOT / "docs/reference/r6rs-errata.html"
        for pattern in ("docs/reference/*.md", "docs/reference/*.json", "docs/examples/**/*.sps",
                        "docs/examples/**/*.sls", "testkit/r6rs/**/*.ss", "testkit/r6rs/**/*.json"):
            for path in ROOT.glob(pattern):
                files[path.relative_to(ROOT).as_posix()] = path
        for pattern in ("*", "libraries/**/*", "small/**/*", "medium/**/*", "large/**/*"):
            for path in (ROOT / "examples").glob(pattern):
                if path.suffix in {".ss", ".sps", ".sls", ".scm", ".dat"} and path.is_file():
                    files[path.relative_to(ROOT).as_posix()] = path
        for path in sorted((example / "src/main/java").glob("*.java")):
            files["examples/" + path.name] = path
        akka_example = ROOT / "examples/akka"
        files["examples/AkkaSchemeExample.java"] = (
            akka_example / "src/main/java/AkkaSchemeExample.java")
        files["examples/akka/orders.ss"] = akka_example / "src/main/resources/orders.ss"
        archive = scratch / "sdk.zip"
        with ZipFile(archive, "x") as sdk:
            def store(path, data):
                entry = ZipInfo(path)
                entry.compress_type = ZIP_DEFLATED
                entry.external_attr = 0o100644 << 16
                sdk.writestr(entry, data)

            checks = []
            for path, source in sorted(files.items()):
                data = source.read_bytes()
                store(path, data)
                checks.append(f"{hashlib.sha256(data).hexdigest()}  {path}")
            for path, data in sorted(notices.items()):
                store(path, data)
                checks.append(f"{hashlib.sha256(data).hexdigest()}  {path}")
            store("SHA256SUMS", ("\n".join(checks) + "\n").encode())
        os.replace(archive, out)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--repository", type=Path, help="Maven 本地仓库")
    parser.add_argument("--offline", action="store_true")
    options = parser.parse_args()
    package(options.output.resolve(), options.repository, options.offline)
