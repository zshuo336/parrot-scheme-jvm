#!/usr/bin/env python3
"""在冻结的 Chez 与最终 JVM jar 上运行相同 R6RS 资产，严格比较预期输出。"""

import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import tempfile
import time

from freeze_chez_runtime import digest, verify


def load_cases(path):
    path = Path(path)
    if path.stat().st_size > 16_777_216:
        raise ValueError("差分资产超过总大小上限")
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"重复 JSON 字段: {key}")
            result[key] = value
        return result
    asset = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique)
    if not isinstance(asset, dict):
        raise ValueError("差分资产必须是 JSON 对象")
    if asset.get("schema_version") != 1 or asset.get("standard") != "R6RS":
        raise ValueError("需要版本 1 的 R6RS 资产")
    cases = asset.get("cases")
    if not isinstance(cases, list) or not 1 <= len(cases) <= 4096:
        raise ValueError("用例数量必须在 1 到 4096 之间")
    seen = set()
    for case in cases:
        if not isinstance(case, dict):
            raise ValueError("差分用例必须是 JSON 对象")
        name = case.get("id", "")
        if not isinstance(name, str) or not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,79}", name) or name in seen:
            raise ValueError("用例 ID 无效或重复")
        seen.add(name)
        for field in ("program", "stdout"):
            if not isinstance(case.get(field), str) or len(case[field].encode("utf-8")) > 1_048_576:
                raise ValueError(f"用例 {name} 的 {field} 无效")
        if not isinstance(case.get("sections"), list) or not case["sections"] or any(not isinstance(s, str) or not s for s in case["sections"]):
            raise ValueError(f"用例 {name} 缺少规范章节")
    return cases


def execute(command, directory, timeout=10, output_limit=1_048_576):
    directory = Path(directory)
    started = time.monotonic()
    with tempfile.TemporaryFile() as stdout, tempfile.TemporaryFile() as stderr:
        child = subprocess.Popen(command, cwd=directory, stdin=subprocess.DEVNULL, stdout=stdout, stderr=stderr,
                                 start_new_session=True)
        limit = None
        try:
            while child.poll() is None:
                if os.fstat(stdout.fileno()).st_size + os.fstat(stderr.fileno()).st_size > output_limit:
                    limit = "output"
                    break
                if time.monotonic() - started > timeout:
                    limit = "timeout"
                    break
                time.sleep(0.01)
        finally:
            if child.poll() is None:
                try:
                    os.killpg(child.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                except PermissionError as signal_error:
                    # Darwin may report EPERM before a just-exited child becomes waitable.
                    try:
                        child.wait(timeout=0.1)
                    except subprocess.TimeoutExpired:
                        child.kill()
                        child.wait(timeout=5)
                        raise signal_error
            child.wait(timeout=5)
        stdout.seek(0)
        stderr.seek(0)
        out, err = stdout.read(output_limit + 1), stderr.read(output_limit + 1)
        if len(out) + len(err) > output_limit:
            limit = "output"
        try:
            out.decode("utf-8")
            err.decode("utf-8")
            utf8_valid = True
        except UnicodeDecodeError:
            utf8_valid = False
        return {"command": command, "exit_code": child.returncode, "limit": limit, "utf8_valid": utf8_valid,
                "stdout": out.decode("utf-8", errors="replace"), "stderr": err.decode("utf-8", errors="replace"),
                "stdout_sha256": hashlib.sha256(out).hexdigest(), "stderr_sha256": hashlib.sha256(err).hexdigest()}


def run(cases_path, runtime, jar, java, destination):
    cases_path, runtime, jar = Path(cases_path).resolve(), Path(runtime).resolve(), Path(jar).resolve(strict=True)
    destination = Path(destination).resolve()
    manifest = verify(runtime)
    cases = load_cases(cases_path)
    destination.mkdir(parents=True, exist_ok=False)
    launcher = Path(__file__).with_name("reference_r6rs_program.ss")
    frozen_launcher = destination / launcher.name
    frozen_launcher.write_bytes(launcher.read_bytes())
    chez = [str(runtime / "scheme"), "-b", str(runtime / "petite.boot"), "-b", str(runtime / "scheme.boot")]
    report = {"created_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
              "standard": "R6RS", "complete": False, "reference_runtime": manifest,
              "reference_manifest_sha256": digest(runtime / "manifest.json"), "jar_sha256": digest(jar),
              "reference_mode": "R6RS load-program; leading libraries registered by Chez reader",
              "reference_launcher_sha256": digest(frozen_launcher),
              "asset_sha256": digest(cases_path), "results": [],
              "note": "逐案比较 Chez、JVM 和预期输出。覆盖范围由用例的规范章节标识。"}
    with tempfile.TemporaryDirectory(prefix="parrot-r6rs-") as temporary:
        directory = Path(temporary)
        report["reference_version"] = execute(chez + ["--version"], directory)
        report["java_version"] = execute([java, "-version"], directory)
        for case in cases:
            source = directory / (case["id"] + ".ss")
            source.write_text(case["program"], encoding="utf-8")
            strict_source = directory / (case["id"] + ".strict.ss")
            reference_source = directory / (case["id"] + ".program.ss")
            reference = execute(chez + ["--script", str(frozen_launcher), str(source),
                                       str(strict_source), str(reference_source)], directory)
            actual = execute([java, "-Xmx128m", "-jar", str(jar), str(source)], directory)
            passed = all(result["exit_code"] == 0 and result["limit"] is None and result["utf8_valid"] and result["stderr"] == ""
                         and result["stdout"] == case["stdout"] for result in (reference, actual))
            report["results"].append({"id": case["id"], "sections": case["sections"],
                                      "program_sha256": digest(source), "expected_stdout": case["stdout"],
                                      "reference_program_sha256": digest(reference_source) if reference_source.exists() else None,
                                      "reference": reference, "actual": actual, "passed": passed})
    if verify(runtime) != manifest or digest(runtime / "manifest.json") != report["reference_manifest_sha256"]:
        raise ValueError("差分期间 Chez 运行时清单发生变化")
    if digest(jar) != report["jar_sha256"] or digest(cases_path) != report["asset_sha256"]:
        raise ValueError("差分期间输入资产发生变化")
    if digest(launcher) != report["reference_launcher_sha256"] or digest(frozen_launcher) != report["reference_launcher_sha256"]:
        raise ValueError("差分期间参考程序入口发生变化")
    report["passed"] = all(result["passed"] for result in report["results"]) and all(
        report[key]["exit_code"] == 0 and report[key]["limit"] is None for key in ("reference_version", "java_version"))
    report["totals"] = {"cases": len(cases), "passed": sum(result["passed"] for result in report["results"])}
    (destination / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cases", type=Path, required=True)
    parser.add_argument("--chez-runtime", type=Path, required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--java", default="java")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = run(args.cases, args.chez_runtime, args.jar, args.java, args.output)
    print(json.dumps({"success": report["passed"], **report["totals"], "report": str(args.output / "report.json")}))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
