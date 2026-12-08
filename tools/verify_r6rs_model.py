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


def read_model(archive, chez, output):
    if digest(archive) != ARCHIVE_SHA256:
        raise ValueError("参考模型归档 SHA-256 不符")
    with tarfile.open(archive, "r:gz") as bundle:
        source = bundle.extractfile(SOURCE).read().decode("utf-8")
    # 对官方源码的非嵌套块注释保留行数。输入归档版本已固定。
    source = re.sub(r"#\|.*?\|#", lambda m: "\n" * m[0].count("\n"), source, flags=re.S)
    reader = ["#!r6rs", "(import (rnrs))",
              "(define (emit expr expected) (write expr) (newline) (write expected) (newline))"]
    lines = []
    for match in re.finditer(r"^[ \t]*(\(make-r6test/([ve]))\s", source, re.M):
        start = match.start(1)
        lines.append((source.count("\n", 0, start) + 1, match[2]))
        reader.append("(emit" + source[match.end(1):list_end(source, start)])
    script = output / "read-model.ss"
    script.write_text("\n".join(reader) + "\n", encoding="utf-8")
    parsed = execute(chez + ["--program", str(script)], output)
    if parsed["exit_code"] or parsed["limit"] or parsed["stderr"] or not parsed["utf8_valid"]:
        raise ValueError("Chez 未能读取模型输入 " + parsed["stderr"])
    (output / "model-inputs.scm").write_text(parsed["stdout"], encoding="utf-8")
    terms = parsed["stdout"].splitlines()
    if Counter(kind for _, kind in lines) != {"v": 142, "e": 46} or len(terms) != 2 * len(lines):
        raise ValueError("上游输入数与固定清单不符")
    return [(line, kind, terms[2*i], terms[2*i+1]) for i, (line, kind) in enumerate(lines)]


def condition_result(expr):
    return f"""(guard (c ((non-continuable-violation? c) 'non-continuable)
                    ((syntax-violation? c) 'syntax)
                    ((assertion-violation? c) 'assertion)
                    ((implementation-restriction-violation? c) 'restriction)
                    (else 'other))
                (list 'returned {expr}))"""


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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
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
    cases = read_model(args.archive, chez, output)
    engines = {"jvm": [args.java, "-Xmx128m", "-jar", str(jar)], "chez": [*chez, "--program"]}
    report = {"archive_sha256": ARCHIVE_SHA256, "jar_sha256": digest(jar), "chez_sha256": digest(runtime/"manifest.json"),
              "complete_conformance": False, "cases": len(cases), "mismatches": {key: [] for key in engines}}
    infrastructure_ok = True
    for line, kind, expr, expected in cases:
        tested, answer = observation(line, kind, expr, expected)
        directory = output / str(line)
        directory.mkdir()
        script = directory / "program.ss"
        script.write_text(PRELUDE + f"(write {tested}) (newline)\n", encoding="utf-8")
        result = {"line": line, "kind": kind, "model_expected": expected, "expected": answer,
                  "program_sha256": digest(script), "runs": {}}
        for name, command in engines.items():
            run = execute([*command, str(script)], directory, timeout=30)
            completed = run["exit_code"] == 0 and run["limit"] is None and run["utf8_valid"]
            infrastructure_ok = infrastructure_ok and completed
            run["matched"] = completed and run["stdout"] == answer + "\n"
            if not run["matched"]:
                report["mismatches"][name].append(line)
            result["runs"][name] = run
        (directory/"report.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    report["passed"] = infrastructure_ok and not report["mismatches"]["jvm"]
    report["strict_reference_passed"] = not report["mismatches"]["chez"]
    (output/"report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
