"""从当前 Git 提交构建独立的 Maven 仓库、源码归档和 Java SDK。"""
import argparse
from contextlib import contextmanager
import errno
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from xml.etree import ElementTree as ET
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
ARTIFACT = "parrot-scheme-jvm"
GROUP_PATH = Path("parrot/lang/scheme")


def checksum(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def pinned_version(path, version):
    if not version.endswith("-SNAPSHOT"):
        return version
    metadata = ET.parse(path / "maven-metadata.xml")
    pin = metadata.findtext(".//snapshotVersion[extension='jar']/value")
    if not pin or not re.fullmatch(re.escape(version[:-8]) + r"\d{8}\.\d{6}-\d+", pin):
        raise ValueError(f"Maven 时间戳快照版本错误：{path}")
    return pin


def seed_cache(seed, dest):
    if seed is None:
        dest.mkdir()
    else:
        def excluded(directory, names):
            return ["scheme"] if Path(directory) == seed / "parrot/lang" else []
        shutil.copytree(seed, dest, ignore=excluded)


def consumer(source, output, version, pin):
    example = output / "maven-example"
    shutil.copytree(source / "examples/embedding/src", example / "src")
    if version.endswith("-SNAPSHOT"):
        (example / ".mvn").mkdir()
        shutil.copyfile(source / "examples/embedding/.mvn/maven.config", example / ".mvn/maven.config")
    pom = ET.parse(source / "examples/embedding/pom.xml")
    ET.register_namespace("", "http://maven.apache.org/POM/4.0.0")
    root = pom.getroot()
    dependency = root.find("{*}dependencies/{*}dependency")
    if dependency.findtext("{*}artifactId") != ARTIFACT or dependency.findtext("{*}version") != version:
        raise ValueError("嵌入示例依赖与构建版本不同")
    dependency.find("{*}version").text = pin
    ET.SubElement(root.find("{*}properties"), "scheme.repository").text = "file://${project.basedir}/../maven-repository"
    repo = ET.SubElement(ET.SubElement(root, "repositories"), "repository")
    ET.SubElement(repo, "id").text = "parrot-scheme-release"
    ET.SubElement(repo, "url").text = "${scheme.repository}"
    for kind in ("releases", "snapshots"):
        ET.SubElement(ET.SubElement(repo, kind), "checksumPolicy").text = "fail"
    pom.write(example / "pom.xml", encoding="utf-8")


def remove_workspace(path):
    for attempt in range(3):
        try:
            shutil.rmtree(path)
            return
        except OSError as error:
            if error.errno != errno.ENOTEMPTY or attempt == 2:
                raise
            time.sleep(0.1 * (attempt + 1))


@contextmanager
def workspace(parent):
    path = Path(tempfile.mkdtemp(dir=parent, prefix=".scheme-release-"))
    try:
        yield path
    finally:
        remove_workspace(path)


def release(destination, seed):
    dest = destination.absolute()
    if os.path.lexists(dest):
        raise FileExistsError(f"发布目标已存在：{dest}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    if seed and dest.parent.resolve().is_relative_to(seed):
        raise ValueError("发布目录应位于 Maven 缓存之外")
    commit = subprocess.check_output(["git", "rev-parse", "--verify", "HEAD^{commit}"], cwd=ROOT, text=True).strip()
    with workspace(dest.parent) as scratch:
        output = scratch / "release"
        output.mkdir()
        archive = output / f"{ARTIFACT}-source.tar.gz"
        subprocess.run(["git", "archive", "--format=tar.gz", f"--prefix={ARTIFACT}/", "-o", archive, commit], cwd=ROOT, check=True)
        subprocess.run(["tar", "-xzf", archive], cwd=scratch, check=True)
        source = scratch / ARTIFACT
        version = ET.parse(source / "pom.xml").findtext("{*}version")
        repo = output / "maven-repository"
        cache = scratch / "build-cache"
        seed_cache(seed, cache)
        # Maven 从源码目录启动。相对仓库名避免文件传输器重复解码发行目录。
        deployment = Path(os.path.relpath(repo, source)).as_posix()
        subprocess.run(["mvn", "-B", "-ntp", f"-Dmaven.repo.local={cache}", "-DdeployAtEnd=true",
                        f"-DaltDeploymentRepository=local-delivery::file:{deployment}", "clean", "deploy"], cwd=source, check=True)
        sdk = output / f"{ARTIFACT}-sdk.zip"
        subprocess.run([sys.executable, "-B", source / "tools/package_sdk.py", sdk, "--repository", cache], cwd=source, check=True)
        artifact_path = repo / GROUP_PATH / ARTIFACT / version
        pin = pinned_version(artifact_path, version)
        with ZipFile(sdk) as data:
            vm_jar = data.read(f"lib/{ARTIFACT}-{version}.jar")
            if vm_jar != (artifact_path / f"{ARTIFACT}-{pin}.jar").read_bytes():
                raise ValueError("Maven 运行库与 SDK 不同")
            cli_dir = repo / GROUP_PATH / f"{ARTIFACT}-cli" / version
            cli_path = cli_dir / f"{ARTIFACT}-cli-{pinned_version(cli_dir, version)}.jar"
            if data.read("cli.jar") != cli_path.read_bytes():
                raise ValueError("Maven CLI 与 SDK 不同")
            extracted = scratch / "unpacked-sdk"
            data.extractall(extracted)
        subprocess.run([sys.executable, "-B", "examples/check.py"], cwd=extracted, check=True)
        consumer(source, output, version, pin)
        instructions = (source / "docs/MAVEN-RELEASE.md").read_text().replace("@VERSION@", pin)
        (output / "MAVEN.md").write_text(instructions, encoding="utf-8")
        (output / "release.json").write_text(json.dumps(dict(commit=commit, version=version,
            coordinate=f"parrot.lang.scheme:{ARTIFACT}:{pin}"), indent=2)+"\n", encoding="utf-8")
        (output / "SHA256SUMS").write_text("".join(f"{checksum(p)}  {p.name}\n" for p in (sdk, archive)), encoding="utf-8")
        files = [output/"MAVEN.md", output/"release.json", *sorted(repo.rglob("*")),
                 *sorted((output/"maven-example").rglob("*"))]
        (output / "maven-files.sha256").write_text("".join(f"{checksum(p)}  {p.relative_to(output).as_posix()}\n"
                                                 for p in files if p.is_file()), encoding="utf-8")
        if os.path.lexists(dest):
            raise FileExistsError(f"发布目标已存在：{dest}")
        output.rename(dest)
    print(f"{commit}\nparrot.lang.scheme:{ARTIFACT}:{pin}\n{dest}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path, help="尚不存在的本机版本目录")
    parser.add_argument("--seed-repository", type=Path, help="只读 Maven 缓存；仅复制外部依赖和插件")
    args = parser.parse_args()
    release(args.destination, args.seed_repository.resolve(strict=True) if args.seed_repository else None)
