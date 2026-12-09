"""用 R6RS 官方 Redex 套件的值和异常用例，在固定 Chez 与指定 JVM 上运行同一份程序。"""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import tarfile

from freeze_chez_runtime import digest, verify
from run_r6rs_differential import execute


ARCHIVE_SHA256 = "39aa5debb2f86866468b3201f8bb8e6e590c8c4e7a4b3734f285f426b024dd34"
SOURCE = "r6rs-plt-redex-model/r6rs-tests.scm"
PRELUDE = """#!r6rs
(import (rnrs) (rnrs eval) (rnrs mutable-pairs))
(define null '())
(define make-cond make-message-condition)
(define-syntax begin0
  (syntax-rules ()
    ((_ first rest ...)
     (call-with-values (lambda () first)
       (lambda results rest ... (apply values results))))))
"""


def list_end(text, start):
    """在固定的模型源中定位测试构造器。跳过字符串和注释里的括号。"""
    depth = 0
    for token in re.finditer(r';[^\n]*|"(?:[^"\\]|\\.)*"|[()]', text[start:]):
        if token[0] == "(":
            depth += 1
        elif token[0] == ")":
            depth -= 1
            if depth == 0:
                return start + token.end()
    raise ValueError("上游测试表达式未闭合")


def model_source(archive):
    if digest(archive) != ARCHIVE_SHA256:
        raise ValueError("参考模型归档 SHA-256 不符")
    with tarfile.open(archive, "r:gz") as bundle:
        source = bundle.extractfile(SOURCE).read().decode("utf-8")
    # 对官方源码的非嵌套块注释保留行数。输入归档版本已固定。
    return re.sub(r"#\|.*?\|#", lambda m: "\n" * m[0].count("\n"), source, flags=re.S)


def run_reader(reader, chez, output):
    script = output / "read-model.ss"
    script.write_text("\n".join(reader) + "\n", encoding="utf-8")
    parsed = execute(chez + ["--program", str(script)], output)
    if parsed["exit_code"] or parsed["limit"] or parsed["stderr"] or not parsed["utf8_valid"]:
        raise ValueError("Chez 未能读取模型输入 " + parsed["stderr"])
    (output / "model-inputs.scm").write_text(parsed["stdout"], encoding="utf-8")
    return parsed["stdout"].splitlines()


def read_values(source, chez, output):
    reader = ["#!r6rs", "(import (rnrs))",
              "(define (emit expr expected) (write expr) (newline) (write expected) (newline))"]
    lines = []
    for match in re.finditer(r"^[ \t]*(\(make-r6test/([ve]))\s", source, re.M):
        start = match.start(1)
        lines.append((source.count("\n", 0, start) + 1, match[2]))
        reader.append("(emit" + source[match.end(1):list_end(source, start)])
    terms = run_reader(reader, chez, output)
    if Counter(kind for _, kind in lines) != {"v": 142, "e": 46} or len(terms) != 2 * len(lines):
        raise ValueError("上游输入数与固定清单不符")
    cases = []
    for i, (line, kind) in enumerate(lines):
        expr, expected = terms[2*i:2*i+2]
        tested, answer = observation(line, kind, expr, expected)
        cases.append((line, kind, tested, expected, answer))
    return cases


def read_wind(source, chez, output):
    section = source.index("(define dw-tests")
    stop = list_end(source, section)
    conv = source.index("(define (conv-base ")
    helper = Path(__file__).with_name("reference_r6rs_wind.ss").read_text(encoding="utf-8")
    reader = ["#!r6rs", "(import (rnrs))", source[conv:list_end(source, conv)], helper]
    lines = []
    for match in re.finditer(r"\(make-r6test(?=\s|;)", source[section:stop]):
        start = section + match.start()
        number = source.count("\n", 0, start) + 1
        lines.append(number)
        form = source[start:list_end(source, start)]
        # 原测试在构造预期值时使用自求值的向量。R6RS 表达式位置要求引用向量。
        form = re.sub(r"(\(conv-base \d+ )(#\([0-9 ]+\))", r"\1'\2", form)
        reader.append(form.replace("(make-r6test", f"(emit {number}", 1))
    terms = iter(run_reader(reader, chez, output))
    cases = []
    divergent = []
    for number in lines:
        if next(terms, None) != str(number):
            raise ValueError("模型生成结果行号不同")
        expr = next(terms)
        if expr == "diverges":
            divergent.append(number)
        else:
            tested = "(let ((observe (lambda (v) (if (procedure? v) 'procedure v)))) " + expr + ")"
            cases.append((number, "store", tested, next(terms), next(terms)))
    if divergent != [1077] or len(cases) != 24 or next(terms, None) is not None:
        raise ValueError("动态环境用例与固定归档不符")
    return cases


def condition_result(expr):
    return f"""(guard (c ((non-continuable-violation? c) 'non-continuable)
                    ((syntax-violation? c) 'syntax)
                    ((assertion-violation? c) 'assertion)
                    ((implementation-restriction-violation? c) 'restriction)
                    (else 'other))
                (list 'returned {expr}))"""


def read_multiple_values(source, chez, output):
    """对多值分组核对结果数量、次序、过程调用及闭包的局部状态。"""
    start = source.index("(define mv-tests")
    group = source[start:list_end(source, start)]
    reader = [Path(__file__).with_name("reference_r6rs_multiple_values.ss").read_text(encoding="utf-8")]
    inputs = []
    for match in re.finditer(r"\(make-r6test(?:/([ve]))?\s", group):
        kind = match[1] or "store"
        line = source.count("\n", 0, start + match.start()) + 1
        form = group[match.start():list_end(group, match.start())]
        inputs.append((line, kind, form))
        emitter = "emit-store" if kind == "store" else "emit-ordinary"
        reader.append(f"({emitter} {line} " + group[match.end():list_end(group, match.start())])
    terms = iter(run_reader(reader, chez, output))
    cases, unspecified = [], []
    for number, kind, form in inputs:
        if next(terms, None) != str(number):
            raise ValueError("多值组源文件行号不符")
        tested, expected = next(terms), next(terms)
        if kind == "store" and tested == "unknown":
            unspecified.append(dict(line=number, form=form, outcome=expected))
            continue
        if kind in ("v", "e"):
            tested, expected = observation(number, kind, tested, expected)
        cases.append((number, kind, tested, form, expected))
    if len(cases) != 35 or [row["line"] for row in unspecified] != [1001, 1010] or next(terms, None) is not None:
        raise ValueError("多值组的指定终态及未指定程序与固定归档不符")
    (output / "unspecified.json").write_text(json.dumps(unspecified, indent=2) + "\n", encoding="utf-8")
    return cases


def read_exceptions(source, chez, output):
    section_start = source.index("(define exn-tests")
    section = source[section_start:list_end(source, section_start)]
    helper = Path(__file__).with_name("reference_r6rs_exceptions.ss")
    reader = [helper.read_text(encoding="utf-8")]
    kinds = {"": "store", "/v": "value", "/e": "error"}
    inputs = []
    for match in re.finditer(r"\(make-r6test(/v|/e|)\s", section):
        line = source.count("\n", 0, section_start + match.start()) + 1
        kind = kinds[match[1]]
        form_end = list_end(section, match.start())
        inputs.append((line, kind, section[match.start():form_end]))
        reader.append(f"(emit-{kind} {line} " + section[match.end():form_end])
    if Counter(kind for _, kind, _ in inputs) != {"value": 21, "error": 6, "store": 13}:
        raise ValueError("异常处理用例与固定归档不符")
    rows = iter(run_reader(reader, chez, output))
    cases = []
    for line, kind, form in inputs:
        if next(rows, None) != str(line):
            raise ValueError("异常处理用例行号不符")
        body = next(rows)
        answers = [next(rows) for _ in range(int(next(rows)))]
        tested = f"""(guard (e (else (list 'raised
                                 (cond ((non-continuable-violation? e) 'non-continuable)
                                       ((assertion-violation? e) 'assertion)
                                       ((integer? e) e) (else 'unexpected)))))
                      (call-with-values (lambda () {body}) (lambda vs (cons 'returned vs))))"""
        cases.append((line, kind, tested, form, answers))
    if next(rows, None) is not None:
        raise ValueError("异常处理清单有多余行")
    return cases


def read_letrec(source, chez, output):
    """按模型接受多个合法终态，保留每个程序的原始返回值或条件类型。"""
    section = source.index("(define letrec-tests")
    stop = list_end(source, section)
    helper = Path(__file__).with_name("reference_r6rs_letrec.ss").read_text(encoding="utf-8")
    reader = ["#!r6rs", "(import (rnrs))", helper]
    numbers = []
    for match in re.finditer(r"\(make-r6test\s", source[section:stop]):
        start = section + match.start()
        number = source.count("\n", 0, start) + 1
        numbers.append(number)
        form = source[start:list_end(source, start)]
        reader.append(form.replace("(make-r6test", f"(emit {number}", 1))
    rows = iter(run_reader(reader, chez, output))
    cases = []
    unspecified = []
    for number in numbers:
        if next(rows, None) != str(number):
            raise ValueError("递归绑定用例行号不符")
        expression, expected = next(rows), next(rows)
        answers = [next(rows) for _ in range(int(next(rows)))]
        if answers == ["unknown-values"]:
            unspecified.append({"line": number, "program": expression, "model_expected": expected})
            continue
        tested = f"""(guard (condition
                             ((assertion-violation? condition) 'assertion)
                             (else 'unexpected-condition))
                        (call-with-values (lambda () {expression})
                          (lambda results (cons 'returned results))))"""
        cases.append((number, "letrec", tested, expected, answers))
    if len(cases) != 24 or len(unspecified) != 2 or next(rows, None) is not None:
        raise ValueError("递归绑定用例与固定归档不符")
    (output / "unspecified.json").write_text(json.dumps(unspecified, indent=2) + "\n", encoding="utf-8")
    return cases


def observation(line, kind, expr, expected):
    # 模型的变长形式参数用 dot 表示。只转换 lambda 形参位置。
    expr = re.sub(r"(\(lambda\s+\([^()]*?)\s+dot\s+", r"\1 . ", expr)
    if kind == "e":
        if line == 688:
            # 原程序的过程体引用了三个自由变量。分别观察展开与封闭环境中的调用。
            unbound = condition_result(f"(eval '{expr} (environment '(rnrs)))")
            closed = condition_result(f"(let ((x 0) (y 0) (z 0)) {expr})")
            return f"(list {unbound} {closed})", "(syntax assertion)"
        return condition_result(expr), "non-continuable" if expected == '"handler returned"' else "assertion"
    if line == 480:
        return f"(map {expr} (list -2 0 4))", "(-4 0 8)"
    if line == 730:
        return f"(assertion-violation? {expr})", "#t"
    if line == 1026:
        return f"(call-with-values (lambda () ({expr} 1 2 3)) list)", "(1 2 3)"
    if expected.startswith("(quote ") or expected.startswith("(cons ") or expected == "null":
        return f"(equal? {expr} {expected})", "#t"
    if not re.fullmatch(r"#t|#f|-?\d+(?:/\d+)?", expected):
        raise ValueError(f"第 {line} 行需要定义返回值的观测方式 {expected}")
    return expr, expected


def model_inventory(source):
    """按官方分组和构造器位置索引源程序，保留相同表达式的不同源行。"""
    start = source.index("(define the-sets")
    groups = re.findall(r'\(list "([^"]+)" ([\w-]+)\)', source[start:list_end(source, start)])
    inventory = {}
    for name, variable in groups:
        start = source.index("(define " + variable + "\n")
        section = source[start:list_end(source, start)]
        for match in re.finditer(r"^[ \t]*(\(make-r6test(?:/[ve])?)(?=\s|;)", section, re.M):
            offset = start + match.start(1)
            number = source.count("\n", 0, offset) + 1
            if number in inventory:
                raise ValueError(f"重复的源行 {number}")
            inventory[number] = (name, source[offset:list_end(source, offset)])
    if len(groups) != 13 or len(inventory) != 338:
        raise ValueError("模型分组或源程序数量与固定归档不符")
    return inventory


def read_remaining(inventory, lines, chez, output):
    reader = [Path(__file__).with_name("reference_r6rs_store.ss").read_text(encoding="utf-8")]
    for number in lines:
        form = inventory[number][1]
        if not re.match(r"\(make-r6test(?=\s|;)", form):
            raise ValueError(f"第 {number} 行需要值或异常观测")
        reader.append(form.replace("(make-r6test", f"(emit {number}", 1))
    records = iter(run_reader(reader, chez, output))
    cases = []
    unknown = {}
    for number in lines:
        if next(records, None) != str(number):
            raise ValueError("状态用例源行与模型不符")
        outcomes, expr = next(records), next(records)
        if expr == "unscored":
            unknown[number] = outcomes
        else:
            answers = [next(records) for _ in range(int(next(records)))]
            cases.append((number, "store", expr, outcomes, answers))
    if next(records, None) is not None:
        raise ValueError("状态用例读取到多余记录")
    return cases, unknown


def read_all(source, chez, output):
    inventory = model_inventory(source)
    cases = {}
    unscored = {}
    # 同一源行优先保留专题读者的观测（例如过程调用、返回多值或可见绑定）。
    for label, reader in (("values", read_values), ("wind", read_wind), ("letrec", read_letrec),
                          ("exceptions", read_exceptions), ("multiple-values", read_multiple_values)):
        folder = output / label
        folder.mkdir()
        cases.update((row[0], row) for row in reader(source, chez, folder))
        skipped = folder / "unspecified.json"
        if skipped.exists():
            for row in json.loads(skipped.read_bytes()):
                unscored[row["line"]] = row.get("outcome") or row["model_expected"]
    # read_wind 已校验此行的预期终态集合为空。
    divergent = {1077}
    remaining = sorted(inventory.keys() - cases.keys() - unscored.keys() - divergent)
    folder = output / "store"
    folder.mkdir()
    extra, unknown = read_remaining(inventory, remaining, chez, folder)
    cases.update((row[0], row) for row in extra)
    unscored.update(unknown)
    if (len(cases), len(unscored)) != (315, 22) or set(inventory) != cases.keys() | unscored.keys() | divergent:
        raise ValueError("逐行清单没有完整覆盖固定归档")
    coverage = []
    for number, (group, form) in sorted(inventory.items()):
        row = {"line": number, "group": group, "form": form}
        if number in cases:
            row.update(status="scored", observation=cases[number][1])
        elif number in divergent:
            row.update(status="diverges")
        else:
            row.update(status="unspecified", outcomes=unscored[number])
        coverage.append(row)
    (output / "coverage.json").write_text(json.dumps(coverage, indent=2) + "\n", encoding="utf-8")
    return [cases[line] for line in sorted(cases)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    readers = {"values": read_values, "dynamic-wind": read_wind, "letrec": read_letrec,
               "exceptions": read_exceptions, "multiple-values": read_multiple_values, "all": read_all}
    parser.add_argument("--suite", choices=readers, default="values",
                        help="选择一个专题，或以 all 逐行运行完整模型清单")
    parser.add_argument("--archive", type=Path, required=True)
    parser.add_argument("--chez-runtime", type=Path, required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--java", default="java")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    runtime = args.chez_runtime.resolve(strict=True)
    verify(runtime)
    jar = args.jar.resolve(strict=True)
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    chez = [str(runtime/"scheme"), "-b", str(runtime/"petite.boot"), "-b", str(runtime/"scheme.boot")]
    source = model_source(args.archive)
    cases = readers[args.suite](source, chez, output)
    engines = {"jvm": [args.java, "-Xmx128m", "-jar", str(jar)], "chez": [*chez, "--program"]}
    report = {"suite": args.suite, "archive_sha256": ARCHIVE_SHA256, "jar_sha256": digest(jar), "chez_sha256": digest(runtime/"manifest.json"),
              "complete_conformance": False, "cases": len(cases), "mismatches": {key: [] for key in engines},
              "different_stdout_lines": []}
    if args.suite == "all":
        coverage = json.loads((output / "coverage.json").read_bytes())
        report["source_counts"] = dict(Counter(row["status"] for row in coverage))
        report["coverage_sha256"] = digest(output / "coverage.json")
    infrastructure_ok = True
    for line, kind, tested, expected, answer in cases:
        directory = output / str(line)
        directory.mkdir()
        script = directory / "program.ss"
        script.write_text(PRELUDE + f"(write {tested}) (newline)\n", encoding="utf-8")
        result = {"line": line, "kind": kind, "model_expected": expected, "expected": answer,
                  "program_sha256": digest(script), "runs": {}}
        allowed = answer if isinstance(answer, list) else [answer]
        for name, command in engines.items():
            run = execute([*command, str(script)], directory, timeout=30)
            completed = run["exit_code"] == 0 and run["limit"] is None and run["utf8_valid"]
            infrastructure_ok = infrastructure_ok and completed
            run["matched"] = completed and any(run["stdout"] == item + "\n" for item in allowed)
            if not run["matched"]:
                report["mismatches"][name].append(line)
            result["runs"][name] = run
        if result["runs"]["jvm"]["stdout"] != result["runs"]["chez"]["stdout"]:
            report["different_stdout_lines"].append(line)
        (directory/"report.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    report["passed"] = infrastructure_ok and not report["mismatches"]["jvm"]
    report["strict_reference_passed"] = not report["mismatches"]["chez"]
    (output/"report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
