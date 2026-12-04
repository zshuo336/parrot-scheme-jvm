#!/usr/bin/env python3
"""运行冻结 Racket R6RS 原样入口，保留失败，不合计聚合与独立测试数。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from freeze_chez_runtime import verify
from run_r6rs_differential import execute

ROOT = Path(__file__).resolve().parents[1]
PORTABLE_PATCH = ROOT / "testkit/standard/racket-portable-io.patch"


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def verify_suite(suite):
    manifest = json.loads((suite / "manifest.json").read_text(encoding="utf-8"))
    if not manifest.get("passed"):
        raise ValueError("测试集冻结未通过")
    for name, item in manifest["files"].items():
        path = (suite / name).resolve(strict=True)
        path.relative_to(suite)
        if digest(path) != item["sha256"] or path.stat().st_size != item["bytes"]:
            raise ValueError("测试集文件摘要不匹配: " + name)
    for name in manifest["libraries"] + manifest["programs"]:
        if name not in manifest["files"]:
            raise ValueError("测试入口不在冻结清单: " + name)
    return manifest


def outcome(value):
    success = re.search(r"^([0-9]+) tests passed\s*$", value["stdout"], re.MULTILINE)
    failed = re.search(r"^([0-9]+) of ([0-9]+) tests failed\.\s*$", value["stdout"], re.MULTILINE)
    value["reported"] = ({"tests": int(success[1]), "failures": 0} if success and not failed else
                         {"tests": int(failed[2]), "failures": int(failed[1])} if failed else None)
    value["passed"] = bool(success and not failed and value["exit_code"] == 0 and value["limit"] is None
                           and value["utf8_valid"] and value["stderr"] == "")
    return value


def classification(name):
    relative = name.split("/tests/r6rs/", 1)[-1]
    if relative in ("run/run.sps", "run/test.sps"):
        return "upstream-invalid"
    if relative in ("run.sps", "run-via-eval.sps"):
        return "aggregate"
    return "independent"


def portable_source(suite, manifest, output):
    source = output / "portable-suite"
    for name in manifest["files"]:
        copy = source / name
        copy.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(suite / name, copy)
    patch = output / PORTABLE_PATCH.name
    shutil.copyfile(PORTABLE_PATCH, patch)
    subprocess.run(["patch", "-f", "-F", "0", "-p1", "-i", str(patch)], cwd=source, check=True)
    hashes = {name: digest(source / name) for name in manifest["files"]}
    edits = {name: {"original": item["sha256"], "portable": hashes[name]}
             for name, item in manifest["files"].items() if hashes[name] != item["sha256"]}
    if set(edits) != {"source/tests/r6rs/exceptions.sls", "source/tests/r6rs/io/ports.sls"}:
        raise ValueError("可移植补丁修改的测试库与预期不同")
    return source, hashes, edits


def run(suite, chez, jar, java, output, portable_io=False):
    suite, chez, jar, java = (Path(p).resolve(strict=True) for p in (suite, chez, jar, java))
    output = Path(output).resolve()
    manifest, reference = verify_suite(suite), verify(chez)
    output.mkdir(parents=True, exist_ok=False)
    (output / "driver.py").write_bytes(Path(__file__).read_bytes())
    inputs = {str(p): digest(p) for p in (suite / "manifest.json", chez / "manifest.json", jar, java,
                                         Path(__file__).resolve(), ROOT / "tools/run_r6rs_differential.py",
                                         ROOT / "tools/freeze_chez_runtime.py")}
    source = suite
    source_hashes = {}
    edits = {}
    if portable_io:
        source, source_hashes, edits = portable_source(suite, manifest, output)
        inputs[str(PORTABLE_PATCH)] = digest(output / PORTABLE_PATCH.name)
    report = {"completed": False, "passed": False, "suite_commit": manifest["commit"], "inputs": inputs,
              "variant": "portable-io" if portable_io else "upstream", "changed_files": edits,
              "results": [], "note": "保留全部29个入口及失败。聚合计数与独立入口分别报告。"}

    def save():
        (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    actual = [str(java), "-Xmx128m", "-jar", str(jar)]
    for name in manifest["libraries"]:
        actual.extend(["--library", str(source / name)])
    oracle = [str(chez / "scheme"), "-b", str(chez / "petite.boot"), "-b", str(chez / "scheme.boot"),
              "--libdirs", str(source / "source"), "--program"]
    try:
        with tempfile.TemporaryDirectory(prefix="parrot-external-r6rs-") as temporary:
            for index, name in enumerate(manifest["programs"]):
                item = {"program": name, "program_sha256": digest(source / name),
                        "classification": classification(name), "results": {}}
                for side, command in (("reference", oracle), ("actual", actual)):
                    directory = Path(temporary) / str(index) / side
                    directory.mkdir(parents=True)
                    item["results"][side] = outcome(execute(command + [str(source / name)], directory,
                                                           timeout=45, output_limit=4_194_304))
                report["results"].append(item)
                save()
                print(json.dumps({"program": name, **{s: v["reported"] for s, v in item["results"].items()}}), flush=True)
        if verify_suite(suite) != manifest or verify(chez) != reference or any(digest(p) != sha for p, sha in inputs.items()):
            raise ValueError("执行期间输入变化")
        if any(digest(source / name) != identity for name, identity in source_hashes.items()):
            raise ValueError("执行期间可移植套件发生变化")
        report["totals"] = {group: {"programs": sum(i["classification"] == group for i in report["results"]),
                                    **{side + "_passed": sum(i["results"][side]["passed"] for i in report["results"]
                                                              if i["classification"] == group)
                                       for side in ("reference", "actual")}}
                            for group in ("independent", "aggregate", "upstream-invalid")}
        report["completed"] = True
        report["passed"] = all(v["passed"] for i in report["results"] for v in i["results"].values())
    except Exception as error:
        report["error"] = str(error)
        raise
    finally:
        save()
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("suite", "chez-runtime", "jar", "java", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--portable-io", action="store_true", help="在副本中核对读取异常类型和文本端口位置往返")
    args = parser.parse_args()
    report = run(args.suite, args.chez_runtime, args.jar, args.java, args.output, args.portable_io)
    print(json.dumps({"completed": report["completed"], "passed": report["passed"], "totals": report["totals"]}))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
