#!/usr/bin/env python3
"""从已冻结的 R6RS 声明生成标准库导出目录；不表示接口已实现。"""
import hashlib
import argparse
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "docs/reference/r6rs-declarations.json"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="只核对目录是否为最新，不写文件")
    args = parser.parse_args()
    chapters = json.loads(SOURCE.read_text(encoding="utf-8"))
    libraries = {name: [] for name in (
        "base", "unicode", "bytevectors", "lists", "sorting", "control", "records.syntactic",
        "records.procedural", "records.inspection", "exceptions", "conditions", "io.ports", "io.simple",
        "files", "programs", "arithmetic.fixnums", "arithmetic.flonums", "arithmetic.bitwise", "syntax-case",
        "hashtables", "enums", "eval", "mutable-pairs", "mutable-strings", "r5rs")}
    direct = {"Base library": "base", "Unicode": "unicode", "Bytevectors": "bytevectors", "List utilities": "lists",
              "Sorting": "sorting", "Control structures": "control", "File system": "files",
              "Command-line access and exit values": "programs", "syntax-case": "syntax-case", "Hashtables": "hashtables",
              "Enumerations": "enums", "eval": "eval", "Mutable pairs": "mutable-pairs", "Mutable strings": "mutable-strings",
              "R5RS compatibility": "r5rs"}
    for chapter in chapters:
        title = re.sub(r"^Chapter \d+ ", "", chapter["chapter"])
        section = None
        for declaration in chapter["declarations"]:
            name = re.match(r"\(?([^\s()]+)", declaration).group(1)
            syntax = (" syntax" in declaration and not declaration.endswith("procedure")) or declaration.endswith("condition type")
            if title in direct:
                section = direct[title]
            elif title == "Records":
                if name == "define-record-type": section = "records.syntactic"
                if name == "make-record-type-descriptor": section = "records.procedural"
                if name == "record?": section = "records.inspection"
            elif title == "Exceptions and conditions":
                if name == "with-exception-handler": section = "exceptions"
                if name == "&condition": section = "conditions"
            elif title == "I/O":
                if section is None: section = "io.ports"
                if name == "call-with-input-file": section = "io.simple"
            elif title == "Arithmetic":
                if name == "fixnum?": section = "arithmetic.fixnums"
                if name == "flonum?": section = "arithmetic.flonums"
                if name == "bitwise-not": section = "arithmetic.bitwise"
            if section is not None:
                libraries[section].append((name, syntax))
    # The report abbreviates the c[ad]r family with an ellipsis in prose.
    for depth in range(2, 5):
        for bits in range(1 << depth):
            name = "c" + "".join("d" if bits & (1 << i) else "a" for i in range(depth)) + "r"
            libraries["base"].append((name, False))
    # 库报告 §8.1 的全部条件绑定同时属于 ports、simple 和 files。
    index = json.loads((ROOT / "testkit/standard/index.json").read_text(encoding="utf-8"))
    conditions = next(section["id"] for section in index["sections"]
                      if section["url"].endswith("r6rs-lib-Z-H-9.html#node_sec_8.1"))
    for declaration in index["declarations"]:
        if declaration["section"] == conditions:
            signature = declaration["signature"]
            name = re.match(r"\(?([^\s()]+)", signature).group(1)
            entry = (name, signature.endswith("condition type"))
            libraries["io.simple"].append(entry)
            libraries["files"].append(entry)
    # Simple I/O explicitly re-exports these port operations.
    for name in ("eof-object", "eof-object?", "input-port?", "output-port?", "current-input-port", "current-output-port", "current-error-port"):
        libraries["io.simple"].append((name, False))
    output = ["# 由 tools/build_library_catalog.py 生成；接口存在不代表实现完成。",
              "# 声明索引 SHA-256: " + hashlib.sha256(SOURCE.read_bytes()).hexdigest()]
    for library, entries in libraries.items():
        for kind in (False, True):
            names = sorted({name for name, syntax in entries if syntax == kind})
            output.append(library + (".syntax=" if kind else ".values=") + " ".join(names))
    destination = ROOT / "core/src/main/resources/parrot/lang/scheme/libraries.properties"
    content = "\n".join(output) + "\n"
    if args.check:
        if not destination.exists() or destination.read_text(encoding="utf-8") != content:
            raise SystemExit("标准库目录已过期，请重新生成并检查差异")
    else:
        destination.write_text(content, encoding="utf-8")
    print(f"生成 {len(libraries) + 1} 个标准库身份的导出目录：{destination}")


if __name__ == "__main__":
    main()
