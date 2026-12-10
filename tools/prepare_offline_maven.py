"""使用同版 SDK 和离线复建包生成可独立编译的 Maven 业务示例。"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import tarfile
import tempfile
from xml.etree import ElementTree as ET
from zipfile import BadZipFile, ZipFile


def sha(data):
    return hashlib.sha256(data).hexdigest()


def checksums(data):
    result = {}
    for row in data.decode("utf-8").splitlines():
        digest, name = row.split("  ", 1)
        if not re.fullmatch(r"[0-9a-f]{64}", digest) or name in result:
            raise ValueError("无效或重复的校验条目 " + name)
        result[name] = digest
    return result


def check_archive(archive):
    expected = checksums(archive.read("SHA256SUMS"))
    names = archive.namelist()
    if len(names) != len(set(names)) or set(names) != set(expected) | {"SHA256SUMS"}:
        raise ValueError("压缩包文件与 SHA256SUMS 不一致")
    for name, digest in expected.items():
        path = PurePosixPath(name)
        if path.is_absolute() or ".." in path.parts or path.as_posix() != name or "\\" in name or ":" in name:
            raise ValueError("无效的包内路径 " + name)
        if sha(archive.read(name)) != digest:
            raise ValueError("文件摘要不符 " + name)
    return expected


def put_file(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("xb") as stream:
        stream.write(data)


def write_example(project, kit, sdk):
    kit_files = check_archive(kit)
    sdk_files = check_archive(sdk)
    release = json.loads(kit.read("release.json"))
    version = release["version"]
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]*", version):
        raise ValueError("发行版本无效")
    core = "parrot-scheme-jvm-" + version + ".jar"
    published = checksums(kit.read("published-jars.sha256"))
    if (sdk_files.get("lib/" + core) != published["core/target/" + core] or
            sdk_files["cli.jar"] != published["cli/target/parrot-scheme-jvm-cli-" + version + ".jar"]):
        raise ValueError("SDK 与复建包属于不同的制品")

    library_names = {"lib/" + core}
    akka_names = set()
    for dependency in json.loads(sdk.read("THIRD-PARTY.json")):
        if dependency["scope"] == "cli-only":
            continue
        group_id, artifact, number = dependency["coordinate"].split(":")
        filename = f"{artifact}-{number}.jar"
        sdk_name = ("lib-akka/" if dependency["scope"] == "akka-and-cli" else "lib/") + filename
        maven_name = "/".join(("repository", group_id.replace(".", "/"), artifact, number, filename))
        expected_hash = dependency["sha256"]
        if sdk_files.get(sdk_name) != expected_hash or kit_files.get(maven_name) != expected_hash:
            raise ValueError("SDK 与 Maven 运行库摘要不同 " + filename)
        if dependency["scope"] == "akka-and-cli":
            akka_names.add(sdk_name)
        else:
            library_names.add(sdk_name)
    if library_names != {name for name in sdk_files if name.startswith("lib/")}:
        raise ValueError("SDK 的 lib 目录与运行库清单不同")
    if akka_names != {name for name in sdk_files if name.startswith("lib-akka/")}:
        raise ValueError("SDK 的 lib-akka 目录与运行时依赖清单不同")

    cache = project / ".mvn/repository"
    for name in kit_files:
        if name.startswith("repository/"):
            put_file(project / ".mvn" / name, kit.read(name))
    # 两份 POM 取自与发布 JAR 绑定的源码。普通业务的 POM 保持独立。
    with tarfile.open(fileobj=io.BytesIO(kit.read("parrot-scheme-jvm-source.tar.gz")), mode="r:gz") as source:
        def source_file(name):
            entry = source.getmember("parrot-scheme-jvm/" + name)
            if not entry.isfile():
                raise ValueError("发行源码中缺少普通文件 " + name)
            return source.extractfile(entry).read()

        group = cache / "parrot/lang/scheme"
        parent = source_file("pom.xml")
        for artifact, pom in [("parrot-scheme-jvm-parent", parent), ("parrot-scheme-jvm", source_file("core/pom.xml"))]:
            put_file(group / artifact / version / f"{artifact}-{version}.pom", pom)
        example = ET.fromstring(source_file("examples/embedding/pom.xml"))
        managed = ET.fromstring(parent).find("{*}build/{*}pluginManagement")
        if managed is None or example.findtext("{*}dependencies/{*}dependency/{*}version") != version:
            raise ValueError("源码缺少匹配的业务依赖或 Maven 插件版本")
        example.find("{*}build").insert(0, managed)
        ET.register_namespace("", "http://maven.apache.org/POM/4.0.0")
        ET.indent(example, space="  ")
        ET.ElementTree(example).write(project / "pom.xml", encoding="utf-8", xml_declaration=True)

    put_file(group / "parrot-scheme-jvm" / version / core, sdk.read("lib/" + core))
    put_file(project / ".mvn/maven.config", b"-o\n-Dmaven.repo.local=.mvn/repository\n")
    for name in sdk_files:
        if name.startswith("examples/") and name.count("/") == 1 and name.endswith(".java"):
            put_file(project / "src/main/java" / PurePosixPath(name).name, sdk.read(name))
        if name.startswith(("lib/", "lib-akka/", "licenses/")) or name == "THIRD-PARTY.json":
            put_file(project / name, sdk.read(name))
    for name in kit_files:
        if name.startswith("build-notices/") or name == "BUILD-DEPENDENCIES.json":
            put_file(project / name, kit.read(name))
    put_file(project / "release.json", kit.read("release.json"))
    return version


def prepare(packages, destination):
    if os.path.lexists(destination):
        raise FileExistsError(destination)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temporary:
        project = Path(temporary) / "client"
        project.mkdir()
        with ZipFile(packages / "parrot-scheme-jvm-offline-build.zip") as kit, ZipFile(packages / "parrot-scheme-jvm-sdk.zip") as sdk:
            version = write_example(project, kit, sdk)
        if os.path.lexists(destination):
            raise FileExistsError(destination)
        project.rename(destination)
    return version


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packages", type=Path, help="存放 SDK ZIP 和离线复建 ZIP 的目录")
    parser.add_argument("destination", type=Path, help="新业务目录，其父目录须存在")
    args = parser.parse_args()
    try:
        version = prepare(args.packages, args.destination.absolute())
    except FileExistsError as error:
        parser.exit(1, f"目标或包内文件已存在：{error}\n")
    except (OSError, BadZipFile, tarfile.TarError, ET.ParseError, ValueError, KeyError) as error:
        parser.exit(1, f"无法准备 Maven 项目：{error}\n")
    print(f"已准备 Maven 业务项目 {args.destination}（Scheme {version}），请进入项目根目录执行 mvn clean package。")
