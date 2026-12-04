#!/usr/bin/env python3
"""只读采集 Chez 可执行文件和启动堆，建立独立、可校验的本地参考运行时。"""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def freeze(executable, petite, scheme, source_root, destination):
    source_root = Path(source_root).resolve(strict=True)
    destination = Path(destination).resolve()
    if destination == source_root or source_root in destination.parents:
        raise ValueError("参考快照不能写入原始源码目录")
    inputs = {"scheme": Path(executable).resolve(strict=True),
              "petite.boot": Path(petite).resolve(strict=True),
              "scheme.boot": Path(scheme).resolve(strict=True),
              "LICENSE": source_root / "LICENSE"}
    for path in inputs.values():
        if not path.is_file():
            raise ValueError(f"需要普通文件: {path}")
    commit = subprocess.run(["git", "-C", str(source_root), "rev-parse", "HEAD"],
                            capture_output=True, text=True, timeout=10, check=True).stdout.strip()
    status = subprocess.run(["git", "-C", str(source_root), "status", "--porcelain"],
                            capture_output=True, text=True, timeout=10, check=True).stdout
    before = {name: digest(path) for name, path in inputs.items()}
    destination.mkdir(parents=True, exist_ok=False)
    files = {}
    for name, path in inputs.items():
        target = destination / name
        shutil.copy2(path, target)
        if digest(path) != before[name] or digest(target) != before[name]:
            raise ValueError(f"参考文件在采集期间变化: {path}")
        target.chmod(0o555 if name == "scheme" else 0o444)
        files[name] = {"source": str(path), "sha256": before[name], "bytes": target.stat().st_size}
    manifest = {"schema_version": 1, "implementation": "Chez Scheme", "source_commit": commit,
                "source_root": str(source_root), "source_git_status": status, "files": files,
                "note": "冻结现有本地构建，未复现编译；仍依赖操作系统动态库，不是密闭工具链或全部 R6RS 验收。"}
    (destination / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return manifest


def verify(directory):
    directory = Path(directory).resolve(strict=True)
    manifest = json.loads((directory / "manifest.json").read_text(encoding="utf-8"))
    if manifest.get("schema_version") != 1 or set(manifest.get("files", {})) != {"scheme", "petite.boot", "scheme.boot", "LICENSE"}:
        raise ValueError("无效的 Chez 运行时清单")
    for name, entry in manifest["files"].items():
        path = directory / name
        if path.is_symlink() or not path.is_file() or path.stat().st_size != entry["bytes"] or digest(path) != entry["sha256"]:
            raise ValueError(f"Chez 运行时校验失败: {name}")
    return manifest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--executable", type=Path, required=True)
    parser.add_argument("--petite", type=Path, required=True)
    parser.add_argument("--scheme", type=Path, required=True)
    parser.add_argument("--source-root", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    manifest = freeze(args.executable, args.petite, args.scheme, args.source_root, args.output)
    verify(args.output)
    print(json.dumps({"runtime": str(args.output), "source_commit": manifest["source_commit"], "verified": True}))


if __name__ == "__main__":
    main()
