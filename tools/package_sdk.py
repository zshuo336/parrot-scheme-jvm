"""从已安装的 Maven 制品组装可离线运行的 Java 嵌入包。"""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
from xml.etree import ElementTree
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]


def package(out, repository, offline):
    version = ElementTree.parse(ROOT / "pom.xml").findtext("{*}version")
    name = f"parrot-scheme-jvm-{version}.jar"
    core = ROOT / "core/target" / name
    cli = ROOT / "cli/target" / f"parrot-scheme-jvm-cli-{version}.jar"
    example = ROOT / "examples/embedding"
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as temp:
        scratch = Path(temp)
        cp = scratch / "classpath.txt"
        mvn = ["mvn", "-B", "-f", str(example / "pom.xml")]
        if repository:
            mvn.append(f"-Dmaven.repo.local={repository.resolve()}")
        if offline:
            mvn.append("-o")
        subprocess.run([*mvn, "org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath",
                        "-DincludeScope=runtime", f"-Dmdep.outputFile={cp}"], check=True)
        jars = [Path(p) for p in cp.read_text().strip().split(os.pathsep)]
        matching = [jar for jar in jars if jar.name == name]
        if len(matching) != 1 or matching[0].read_bytes() != core.read_bytes():
            raise ValueError("业务消费者解析的 VM 与当前构建不同，请先执行 mvn install")
        if len({jar.name for jar in jars}) != len(jars):
            raise ValueError("运行依赖的文件名冲突")
        files = {"lib/" + jar.name: jar for jar in jars}
        files.update({"cli.jar": cli, "README.md": ROOT / "docs/JAVA-SDK.md",
                      "licenses/gson/LICENSE": ROOT / "licenses/gson/LICENSE",
                      "examples/README.md": ROOT / "examples/README.md",
                      "examples/check.py": ROOT / "examples/check.py"})
        for pattern in ("*", "libraries/**/*", "small/**/*", "medium/**/*", "large/**/*"):
            for path in (ROOT / "examples").glob(pattern):
                if path.suffix in {".ss", ".sps", ".sls", ".scm", ".dat"} and path.is_file():
                    files[path.relative_to(ROOT).as_posix()] = path
        for path in sorted((example / "src/main/java").glob("*.java")):
            files["examples/" + path.name] = path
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
            store("SHA256SUMS", ("\n".join(checks) + "\n").encode())
        os.replace(archive, out)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--repository", type=Path, help="Maven 本地仓库")
    parser.add_argument("--offline", action="store_true")
    options = parser.parse_args()
    package(options.output.resolve(), options.repository, options.offline)
