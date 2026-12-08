"""核对各版本 6 标准库的过程导出，并通过三个导入和求值入口实际调用。"""
import argparse
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from zipfile import ZipFile
import json

from freeze_chez_runtime import digest, verify
from run_r6rs_differential import execute
from verify_r6rs_exports import CATALOG, jar_catalog, reference_catalog, write_json

TOOLS = Path(__file__).resolve().parent
CASES = TOOLS.parent / "testkit/standard/procedure-calls.json"
HELPERS = ["(rnrs)", "(rnrs eval)", "(rnrs r5rs)", "(rnrs mutable-pairs)",
           "(rnrs mutable-strings)", "(for (rnrs) expand)"]
MODES = ("direct", "prefix", "eval")


def source_for(library, mode, expressions, abnormal):
    versioned = library[:-1] + " (6))"
    target = versioned if mode == "direct" else f"(prefix {versioned} target:)"
    imports = HELPERS + [f"(for {target} run expand)"]
    lines = ["#!r6rs", "(import " + " ".join(imports) + ")"]
    if mode == "eval":
        arguments = " ".join("'" + library_spec for library_spec in imports)
        lines.append(f"(define test-env (environment {arguments}))")
    for name, expression in expressions:
        binding = name if mode == "direct" else "target:" + name
        if abnormal:
            expression = "(subject #f)"
        call = expression.replace("(subject", "(" + binding)
        if mode == "eval":
            call = f"(eval '{call} test-env)"
        if name == "exit":
            lines.extend(['(display "before-exit") (newline)', call, '(display "after-exit") (newline)'])
        else:
            lines.extend([f'(display "{name} ")',
                          "(write (guard (c (else (list 'exception (if (message-condition? c) "
                          f"(condition-message c) #f)))) {call})) (newline)"])
    return "\n".join(lines) + "\n"


def groups(entries, cases):
    names_by_library = defaultdict(list)
    for (library, name), kind in sorted(entries.items()):
        if kind == "values":
            names_by_library[library].append(name)
    expected = set().union(*names_by_library.values())
    if expected != cases.keys():
        raise ValueError(f"实际调用清单与导出名称存在差异 {sorted(expected ^ cases.keys())}")
    for name, expression in cases.items():
        if not isinstance(expression, str) or "(subject" not in expression:
            raise ValueError(f"{name} 缺少目标调用")
    # exit 单独运行，以退出状态和退出前后的输出判断控制是否确已转移。
    for library, names in names_by_library.items():
        ordinary = [name for name in names if name != "exit"]
        for mode in MODES:
            for index in range(0, len(ordinary), 18):
                yield library, mode, index, [(n, cases[n]) for n in ordinary[index:index + 18]], False
            if "exit" in names:
                for abnormal in (False, True):
                    label = "exit-false" if abnormal else "exit"
                    yield library, mode, label, [("exit", cases["exit"])], abnormal


def run_group(output, runtime, command, group):
    library, mode, label, expressions, abnormal = group
    directory = output / runtime / f"{library[1:-1].replace(' ', '-')}-{mode}-{label}"
    directory.mkdir(parents=True)
    (directory / "input.txt").write_bytes(b"A\n")
    source = directory / "program.sps"
    source.write_text(source_for(library, mode, expressions, abnormal), encoding="utf-8")
    argv = command + [str(source)]
    raw = execute(argv, directory, timeout=60)
    expected = ["before-exit"] if expressions[0][0] == "exit" else [n + " #t" for n, _ in expressions]
    observed = raw["stdout"].splitlines()
    code = raw["exit_code"]
    exit_ok = code is not None and code > 0 if abnormal else code == 0
    process_ok = exit_ok and raw["limit"] is None and raw["utf8_valid"] and raw["stderr"] == ""
    rows = []
    for i, (name, _) in enumerate(expressions):
        actual = observed[i] if i < len(observed) else None
        rows.append(dict(procedure=name, expected=expected[i], actual=actual,
                         passed=process_ok and len(observed) == len(expected) and expected[i] == actual))
    passed = all(row["passed"] for row in rows) and raw["stdout"] == "\n".join(expected) + "\n"
    report = dict(library=library, mode=mode, abnormal_exit=abnormal, passed=passed, command=argv,
                  source_sha256=digest(source), observation=raw, rows=rows)
    path = directory / "result.json"
    write_json(path, report)
    return dict(runtime=runtime, file=str(path.relative_to(output)), sha256=digest(path),
                passed=passed, checks=len(rows), successful=sum(row["passed"] for row in rows))


def check(jar, java, runtime, output, jobs):
    manifest = verify(runtime)
    files = [jar, CASES, TOOLS / "reference_r6rs_exports.ss", Path(__file__), runtime / "manifest.json"]
    hashes = {path.name: digest(path) for path in files}
    output.mkdir(parents=True, exist_ok=False)
    with ZipFile(jar) as archive:
        candidate = jar_catalog(archive.read(CATALOG))
    chez = [str(runtime / "scheme"), "-b", str(runtime / "petite.boot"), "-b", str(runtime / "scheme.boot")]
    reference = execute(chez + ["--script", str(TOOLS / "reference_r6rs_exports.ss")], output)
    write_json(output / "reference.json", reference)
    if reference["exit_code"] or reference["limit"] or reference["stderr"] or not reference["utf8_valid"]:
        raise ValueError("Chez 标准库枚举失败，详见 reference.json")
    entries = reference_catalog(reference["stdout"])
    if candidate != entries:
        raise ValueError("发行 JAR 的库导出或类别与冻结 Chez 不一致")
    cases = json.loads(CASES.read_text(encoding="utf-8"))
    commands = {"chez": chez + ["--program"], "jvm": [str(java), "-Xmx256m", "-jar", str(jar)]}
    with ThreadPoolExecutor(max_workers=jobs) as pool:
        tasks = [pool.submit(run_group, output, name, command, group)
                 for group in groups(entries, cases) for name, command in commands.items()]
        batches = [task.result() for task in tasks]
    if verify(runtime) != manifest or any(digest(path) != hashes[path.name] for path in files):
        raise ValueError("运行期间测试输入发生变化")
    procedures = {key for key, kind in entries.items() if kind == "values"}
    totals = {}
    for name in commands:
        rows = [r for r in batches if r["runtime"] == name]
        totals[name] = dict(programs=len(rows), checks=sum(r["checks"] for r in rows),
                            passed=sum(r["successful"] for r in rows))
    report = dict(passed=all(r["passed"] for r in batches), complete_conformance=False,
                  unique_procedures=len(cases), sublibrary_exports=sum(lib != "(rnrs)" for lib, _ in procedures),
                  composite_exports=sum(lib == "(rnrs)" for lib, _ in procedures), modes=MODES,
                  reference_commit=manifest["source_commit"], reference_sha256=digest(output / "reference.json"),
                  inputs=hashes, java_version=execute([str(java), "-version"], output), totals=totals, batches=batches)
    write_json(output / "report.json", report)
    return report["passed"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for field in ("jar", "java", "chez-runtime", "output"):
        parser.add_argument("--" + field, type=Path, required=True)
    parser.add_argument("--jobs", type=int, default=2)
    args = parser.parse_args()
    if args.jobs < 1:
        parser.error("--jobs 必须是正整数")
    passed = check(args.jar.resolve(strict=True), args.java.resolve(strict=True),
                   args.chez_runtime.resolve(strict=True), args.output.resolve(), args.jobs)
    raise SystemExit(0 if passed else 1)
