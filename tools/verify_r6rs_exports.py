"""从指定 CLI 制品和冻结 Chez 核对标准库导出，实测绑定身份和三个求值阶段。"""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile

from freeze_chez_runtime import digest, verify
from run_r6rs_differential import execute, run


LIB_REPORT = "https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-16.html#node_chap_15"
COMPOSITE_EXCLUSIONS = {"(rnrs eval)", "(rnrs r5rs)", "(rnrs mutable-pairs)", "(rnrs mutable-strings)"}
CATALOG = "parrot/lang/scheme/libraries.properties"


def jar_catalog(content):
    entries = {}
    for line in content.decode("utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        key, names = line.split("=", 1)
        library, kind = key.rsplit(".", 1)
        if kind not in {"values", "syntax"}:
            raise ValueError("未知导出类别 " + key)
        library = "(rnrs " + library.replace(".", " ") + ")"
        for name in names.split():
            pair = (library, name)
            if pair in entries:
                raise ValueError("重复导出 " + str(pair))
            entries[pair] = kind
    composite = {}
    for (library, name), kind in entries.items():
        if library in COMPOSITE_EXCLUSIONS:
            continue
        if composite.setdefault(("(rnrs)", name), kind) != kind:
            raise ValueError("复合库导出类别冲突 " + name)
    entries.update(composite)
    return entries


def reference_catalog(text):
    entries = {}
    for line in text.splitlines():
        library, name, kind = line.split("\t")
        if (library, name) in entries or kind not in {"values", "syntax"}:
            raise ValueError("无效的 Chez 导出行 " + line)
        entries[library, name] = kind
    if "(rnrs)" not in {library for library, _ in entries}:
        raise ValueError("Chez 缺少复合库导出")
    return entries


def programs(entries):
    by_library = {}
    for (library, name), kind in sorted(entries.items()):
        by_library.setdefault(library, []).append((name, kind))
    cases = []
    for library, names in by_library.items():
        versioned = library[:-1] + " (6))"
        for offset in range(0, len(names), 40):
            chunk = names[offset:offset + 40]
            predicates = " ".join("(procedure? a:" + name + ")" for name, kind in chunk if kind == "values")
            identities = " ".join(f"(same-binding a:{name} b:{name})" for name, _ in chunk)
            source = f"""#!r6rs
(import (rnrs) (rnrs eval) (for (rnrs) expand)
        (for (prefix {versioned} a:) run expand) (prefix {versioned} b:))
(define-syntax same-binding
  (lambda (stx)
    (syntax-case stx ()
      ((_ a b) (if (free-identifier=? #'a #'b) #'#t #'#f)))))
(define-syntax expand-values
  (lambda (stx) (datum->syntax #'expand-values (list 'quote (list {predicates})))))
(write (list {identities})) (newline)
(write (list {predicates})) (newline)
(write (expand-values)) (newline)
(write (eval '(list {predicates}) (environment '(rnrs) '(prefix {versioned} a:)))) (newline)
"""
            count = sum(kind == "values" for _, kind in chunk)
            output = "".join("(" + " ".join(["#t"] * n) + ")\n" for n in [len(chunk), count, count, count])
            name = library[1:-1].replace(" ", "-") + "-" + str(offset)
            cases.append(dict(id=name, sections=[LIB_REPORT], program=source, stdout=output))
    return cases


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def check(jar, java, runtime, output):
    manifest = verify(runtime)
    output.mkdir(parents=True, exist_ok=False)
    jar_hash = digest(jar)
    with ZipFile(jar) as bundle:
        content = bundle.read(CATALOG)
    candidate = jar_catalog(content)
    source = Path(__file__).with_name("reference_r6rs_exports.ss")
    command = [str(runtime / "scheme"), "-b", str(runtime / "petite.boot"), "-b", str(runtime / "scheme.boot"),
               "--script", str(source)]
    observation = execute(command, output)
    write_json(output / "reference.json", observation)
    if observation["exit_code"] or observation["limit"] or observation["stderr"] or not observation["utf8_valid"]:
        raise ValueError("参考运行时枚举失败，详见 reference.json")
    reference = reference_catalog(observation["stdout"])
    differences = [dict(library=lib, name=name, jar=candidate.get((lib, name)), chez=reference.get((lib, name)))
                   for lib, name in sorted(candidate.keys() | reference.keys())
                   if candidate.get((lib, name)) != reference.get((lib, name))]
    cases = programs(reference)
    assets = output / "cases.json"
    write_json(assets, dict(schema_version=1, standard="R6RS", cases=cases))
    evidence = run(assets, runtime, jar, str(java), output / "execution")
    if evidence["jar_sha256"] != jar_hash or verify(runtime) != manifest:
        raise ValueError("枚举和执行时使用的制品不同")
    result = dict(passed=not differences and evidence["passed"], complete_conformance=False,
                  libraries=len({lib for lib, _ in reference}), exported_bindings=len(reference),
                  distinct_names=len({name for _, name in reference}), procedures=list(reference.values()).count("values"),
                  syntax=list(reference.values()).count("syntax"), differences=differences, programs=evidence["totals"],
                  jar_sha256=evidence["jar_sha256"], catalog_sha256=hashlib.sha256(content).hexdigest(),
                  reference_commit=manifest["source_commit"], reference_sha256=digest(output / "reference.json"),
                  execution_sha256=digest(output / "execution/report.json"), cases_sha256=digest(assets))
    write_json(output / "report.json", result)
    print(json.dumps(result, ensure_ascii=False))
    return result["passed"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for field in ("jar", "java", "chez-runtime", "output"):
        parser.add_argument("--" + field, type=Path, required=True)
    args = parser.parse_args()
    raise SystemExit(0 if check(args.jar.resolve(strict=True), args.java.resolve(strict=True),
                                args.chez_runtime.resolve(strict=True), args.output.resolve()) else 1)
