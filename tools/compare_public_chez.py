"""用冻结的 Chez 对照同一发布 JAR 已记录的全部公开程序。"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import tempfile

from freeze_chez_runtime import verify
from run_r6rs_differential import digest, execute, load_cases

ROOT = Path(__file__).resolve().parents[1]


def compare(public_path, jar, runtime, output):
    public_hash = digest(public_path)
    public = json.loads(public_path.read_text(encoding="utf-8"))
    vm_hash = digest(jar)
    if public["jar_sha256"] != vm_hash or not public["passed"]:
        raise ValueError("JAR 与已通过的公开测试报告不匹配")
    assets = {p.relative_to(ROOT).as_posix(): digest(p) for p in sorted((ROOT / "testkit/r6rs").glob("*.json"))}
    if not assets or assets != public["assets"]:
        raise ValueError("公开程序清单或文件摘要已变化")
    cases = {}
    owners = {}
    for name in assets:
        for case in load_cases(ROOT / name):
            key = case["id"]
            if key in cases and any(cases[key][k] != case[k] for k in ("program", "stdout")):
                raise ValueError(f"同名用例内容冲突 {key}")
            cases[key] = case
            owners.setdefault(key, []).append(name)
    jvm = {r["id"]: r for r in public["results"]}
    if len(jvm) != len(public["results"]) or jvm.keys() != cases.keys():
        raise ValueError("公开程序和 JVM 实测条目不一一对应")
    launcher = ROOT / "tools/reference_r6rs_program.ss"
    launcher_hash = digest(launcher)
    manifest = verify(runtime)
    manifest_hash = digest(runtime / "manifest.json")
    command = [str(runtime/"scheme"), "-b", str(runtime/"petite.boot"), "-b", str(runtime/"scheme.boot")]
    output.mkdir(parents=True, exist_ok=False)
    def exercise(key):
        case, row = cases[key], jvm[key]
        actual = row["actual"]
        if not (row["passed"] and row["sources"] == owners[key] and row["expected"] == case["stdout"]
                and actual["exit_code"] == 0 and actual["limit"] is None and actual["utf8_valid"]
                and actual["stderr"] == "" and actual["stdout"] == case["stdout"]
                and actual["stdout_sha256"] == hashlib.sha256(actual["stdout"].encode()).hexdigest()):
            raise ValueError(f"JVM 原件不匹配 {key}")
        with tempfile.TemporaryDirectory(prefix="public-chez-") as work:
            source = Path(work) / (key + ".ss")
            source.write_bytes(case["program"].encode("utf-8"))
            if digest(source) != row["program_sha256"]:
                raise ValueError(f"程序摘要不匹配 {key}")
            reference = execute(command + ["--script", str(launcher), str(source),
                                            str(source.with_suffix(".strict.ss")), str(source.with_suffix(".program.ss"))],
                                work, timeout=30)
        match = (reference["exit_code"] == 0 and reference["limit"] is None and reference["utf8_valid"]
                 and reference["stderr"] == "" and reference["stdout"] == actual["stdout"])
        return dict(id=key, sections=case["sections"], sources=owners[key], program_sha256=row["program_sha256"],
                    vm_stdout=actual["stdout"], reference=reference, matched=match)

    with (output/"rows.jsonl").open("x", encoding="utf-8") as rows, ThreadPoolExecutor(max_workers=3) as pool:
        unmatched = []
        for item in pool.map(exercise, cases):
            rows.write(json.dumps(item, ensure_ascii=False) + "\n")
            if not item["matched"]:
                unmatched.append(item["id"])
    if (verify(runtime) != manifest or digest(runtime/"manifest.json") != manifest_hash
            or digest(public_path) != public_hash or digest(jar) != vm_hash or digest(launcher) != launcher_hash
            or any(digest(ROOT/name) != h for name, h in assets.items())):
        raise ValueError("比对期间输入发生变化")
    report = dict(completed=True, passed=not unmatched, complete_conformance=False, verified_task_ids=[],
                  programs=len(cases), matched=len(cases)-len(unmatched), unmatched=unmatched,
                  jvm_report_sha256=public_hash, jar_sha256=vm_hash, chez_manifest_sha256=manifest_hash,
                  launcher_sha256=launcher_hash, driver_sha256=digest(Path(__file__)),
                  rows_sha256=digest(output/"rows.jsonl"))
    (output/"report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")
    print(f"{report['matched']}/{len(cases)} 个程序一致，{len(unmatched)} 个需核对。")
    return not unmatched


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    for field in ("public-report", "jar", "chez-runtime", "output"):
        p.add_argument("--"+field, type=Path, required=True)
    args = p.parse_args()
    raise SystemExit(0 if compare(args.public_report.resolve(), args.jar.resolve(),
                                  args.chez_runtime.resolve(), args.output.resolve()) else 1)
