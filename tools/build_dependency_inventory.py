"""从离线 Maven 仓库读取随包的 POM 声明、父链和 JAR 内许可文件。"""
import argparse
from hashlib import sha256
import json
from pathlib import Path
from xml.etree import ElementTree as ET
from zipfile import ZipFile


def inventory(repository):
    poms = {}
    parents = {}
    coordinates = {}
    for path in sorted(repository.rglob("*.pom")):
        relative = path.relative_to(repository)
        group = ".".join(relative.parts[:-3])
        artifact, version = relative.parts[-3:-1]
        key = relative.as_posix()
        raw = path.read_bytes()
        pom = ET.fromstring(raw)
        if pom.tag not in ("project", "{http://maven.apache.org/POM/4.0.0}project"):
            raise ValueError("无法识别 POM 根元素：" + key)
        declarations = [{"name": item.findtext("{*}name", "").strip(),
                         "url": item.findtext("{*}url", "").strip()}
                        for item in pom.findall("{*}licenses/{*}license")]
        coordinate = ":".join((group, artifact, version))
        coordinates[relative.parent] = key
        poms[key] = dict(coordinate=coordinate, sha256=sha256(raw).hexdigest(), licenses=declarations)
        parent = pom.find("{*}parent")
        if parent is not None:
            g, a, v = (parent.findtext("{*}" + field, "").strip()
                       for field in ("groupId", "artifactId", "version"))
            parents[key] = f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.pom"

    for path, record in poms.items():
        chain = []
        current = path
        while current in poms:
            if current in chain:
                raise ValueError("POM 父链循环：" + current)
            chain.append(current)
            current = parents.get(current)
        record["parent_poms"] = chain[1:]
        record["license_source_poms"] = [entry for entry in chain if poms[entry]["licenses"]]
        if current is not None:
            record["unresolved_parent"] = current

    jars = {}
    for path in sorted(repository.rglob("*.jar")):
        relative = path.relative_to(repository)
        with ZipFile(path) as archive:
            notices = {}
            for entry in archive.infolist():
                if not entry.is_dir() and Path(entry.filename).name.upper().startswith(("LICENSE", "NOTICE", "COPYING")):
                    notices[entry.filename] = sha256(archive.read(entry)).hexdigest()
        jars[relative.as_posix()] = dict(sha256=sha256(path.read_bytes()).hexdigest(),
                                        pom=coordinates.get(relative.parent), notices=notices)
    return dict(format_version=1, poms=poms, jars=jars)


def encoded_inventory(repository):
    return (json.dumps(inventory(repository), ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("repository", type=Path, help="解压复建包后的 repository 目录")
    parser.add_argument("output", type=Path, help="写入新的清单")
    args = parser.parse_args()
    if not args.repository.is_dir():
        parser.error("仓库目录不存在")
    contents = encoded_inventory(args.repository)
    with args.output.open("xb") as stream:
        stream.write(contents)
