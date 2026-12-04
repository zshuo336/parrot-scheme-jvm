"""用候选的实际 CLI 执行其源码清单中的全部公开 R6RS 程序。"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import shutil
import tempfile

from run_r6rs_differential import digest, execute, load_cases

ROOT = Path(__file__).resolve().parents[1]


def run(jar, java, output, workers):
    assets = {str(path.relative_to(ROOT)): digest(path)
              for path in sorted((ROOT / "testkit/r6rs").glob("*.json"))}
    if not assets:
        raise ValueError("候选缺少公共用例")
    cases, owners = {}, {}
    for name in sorted(assets):
        for case in load_cases(ROOT / name):
            key = case["id"]
            if key in cases and any(case[k] != cases[key][k] for k in ("program", "stdout")):
                raise ValueError("同名用例内容冲突：" + key)
            cases[key] = case
            owners.setdefault(key, []).append(name)
    output.mkdir(parents=True, exist_ok=False)
    shutil.copyfile(__file__, output / "driver.py")
    report = dict(passed=False, complete_conformance=False, scope="全部公开用例的打包 CLI 输出",
                  jar_sha256=digest(jar), java_sha256=digest(java),
                  assets=assets, entries=sum(map(len, owners.values())), results=[])

    def exercise(case):
        with tempfile.TemporaryDirectory(prefix="public-r6rs-") as tmp:
            source = Path(tmp) / (case["id"] + ".ss")
            source.write_text(case["program"], encoding="utf-8")
            actual = execute([str(java), "-Xmx128m", "-jar", str(jar), str(source)], tmp, timeout=30)
            passed = (actual["exit_code"] == 0 and actual["limit"] is None and actual["utf8_valid"]
                      and actual["stdout"] == case["stdout"] and actual["stderr"] == "")
            return dict(id=case["id"], sources=owners[case["id"]], program_sha256=digest(source),
                        expected=case["stdout"], actual=actual, passed=passed)

    try:
        with ThreadPoolExecutor(max_workers=workers) as pool, (output / "rows.jsonl").open("x") as rows:
            for row in pool.map(exercise, cases.values()):
                rows.write(json.dumps(row, ensure_ascii=False) + "\n")
                rows.flush()
                report["results"].append(row)
                if not row["passed"]:
                    print("未通过 " + row["id"], flush=True)
        report["totals"] = {"programs": len(cases), "passed": sum(r["passed"] for r in report["results"])}
        report["passed"] = (report["totals"]["passed"] == len(cases)
                            and digest(jar) == report["jar_sha256"] and digest(java) == report["java_sha256"]
                            and all(digest(ROOT / name) == sha for name, sha in assets.items()))
    finally:
        (output / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    print(json.dumps(report["totals"]), flush=True)
    return report["passed"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--java", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--workers", type=int, choices=range(1, 9), default=3)
    args = parser.parse_args()
    raise SystemExit(0 if run(args.jar.resolve(strict=True), args.java.resolve(strict=True),
                              args.output.resolve(), args.workers) else 1)
