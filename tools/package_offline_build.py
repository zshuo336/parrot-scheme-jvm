"""从发布源码和一次空缓存 Maven 构建制作可搬移的离线复建包。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo
from xml.etree import ElementTree as ET
from build_dependency_inventory import encoded_inventory

TOOLS = Path(__file__).resolve().parent
SOURCE = "parrot-scheme-jvm-source.tar.gz"
SDK = "parrot-scheme-jvm-sdk.zip"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def package(release, output, mirror):
    if os.path.lexists(output):
        raise FileExistsError(output)
    expected = dict(line.split(maxsplit=1)[::-1] for line in (release / "SHA256SUMS").read_text().splitlines())
    for name in (SOURCE, SDK):
        if digest((release / name).read_bytes()) != expected[name]:
            raise ValueError("发布输入摘要不一致：" + name)
    version = json.loads((release / "release.json").read_text())["version"]
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]*", version):
        raise ValueError("版本无效")
    with ZipFile(release / SDK) as sdk:
        core_name = "parrot-scheme-jvm-" + version + ".jar"
        published = (digest(sdk.read("lib/" + core_name)) + "  core/target/" + core_name + "\n"
                     + digest(sdk.read("cli.jar")) + "  cli/target/parrot-scheme-jvm-cli-" + version + ".jar\n")
    with tempfile.TemporaryDirectory(dir=output.parent) as directory:
        work = Path(directory)
        cache = work / "cache"
        subprocess.run(["tar", "-xzf", release / SOURCE], cwd=work, check=True)
        settings = ET.Element("settings")
        if mirror:
            item = ET.SubElement(ET.SubElement(settings, "mirrors"), "mirror")
            for key, value in [("id", "offline-build-inputs"), ("mirrorOf", "*"), ("url", mirror.as_uri())]:
                ET.SubElement(item, key).text = value
        settings_path = work / "resolve.xml"
        ET.ElementTree(settings).write(settings_path, encoding="utf-8")
        subprocess.run(["mvn", "-B", "-ntp", "-s", settings_path, "-gs", settings_path,
                        f"-Dmaven.repo.local={cache}", "clean", "install",
                        "org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath",
                        "-DincludeScope=runtime", "-Dmdep.outputFile=target/runtime-classpath.txt"],
                       cwd=work / "parrot-scheme-jvm", check=True)
        # install 同时解析重建业务 SDK 所需的插件。移除本次安装的三个本项目制品，
        # 交付的仓库只含第三方输入，复建时再从源码生成核心库及 CLI。
        shutil.rmtree(cache / "parrot/lang/scheme")
        inputs = {SOURCE: release / SOURCE, "rebuild.sh": TOOLS / "rebuild_offline.sh",
                  "README.md": TOOLS.parent / "docs/OFFLINE-BUILD.md", "release.json": release / "release.json"}
        for path in cache.rglob("*"):
            if path.is_file() and path.suffix in {".jar", ".pom"}:
                rel = path.relative_to(cache)
                if rel.parts[:3] == ("parrot", "lang", "scheme"):
                    raise ValueError("复建缓存意外包含本项目制品：" + str(rel))
                inputs["repository/" + rel.as_posix()] = path
        forge_pom = "repository/org/sonatype/forge/forge-parent/5/forge-parent-5.pom"
        if forge_pom in inputs:
            notices = TOOLS.parent / "licenses/build/forge-parent-5"
            source_pom = (notices / "source.pom").read_bytes()
            if source_pom[source_pom.index(b"<project"):] != inputs[forge_pom].read_bytes():
                raise ValueError("forge-parent:5 随包 POM 与上游授权文件的正文不同")
            for name in ("source.pom", "LICENSE.txt", "README.md"):
                inputs["build-notices/forge-parent-5/" + name] = notices / name
        payload = work / "bundle.zip"
        with ZipFile(payload, "w") as archive:
            hashes = []

            def add(name, data):
                info = ZipInfo(name)
                info.compress_type = ZIP_DEFLATED
                archive.writestr(info, data)
                hashes.append(f"{digest(data)}  {name}\n")

            for name, path in sorted(inputs.items()):
                add(name, path.read_bytes())
            add("BUILD-DEPENDENCIES.json", encoded_inventory(cache))
            add("settings.xml", b"<settings/>\n")
            add("published-jars.sha256", published.encode("ascii"))
            add("published-sdk.sha256", f"{expected[SDK]}  {SDK}\n".encode("ascii"))
            add("SHA256SUMS", "".join(hashes).encode("utf-8"))
        # 先准备整包摘要。仅当相邻清单已就绪才让最终 ZIP 可见。
        manifest = output.with_name(output.name + ".sha256")
        filename = output.name.replace("\\", "\\\\").replace("\n", "\\n")
        prefix = "\\" if filename != output.name else ""
        checksum_file = work / "bundle.sha256"
        checksum_file.write_text(f"{prefix}{digest(payload.read_bytes())}  {filename}\n", encoding="utf-8")
        try:
            os.link(checksum_file, manifest)
        except FileExistsError:
            if manifest.is_symlink() or not manifest.is_file() or manifest.read_bytes() != checksum_file.read_bytes():
                raise
        os.link(payload, output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("release", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--mirror", type=Path, help="只读 Maven 文件仓库，省略时从公共仓库解析")
    args = parser.parse_args()
    package(args.release.resolve(strict=True), args.output.absolute(),
            args.mirror.resolve(strict=True) if args.mirror else None)
