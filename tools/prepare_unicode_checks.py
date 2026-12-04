"""用冻结的 Unicode 官方发布数据生成 JVM 原语及公开 Scheme 接口的测试输入。"""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile

import ucd_oracles as ucd


def scheme_string(text):
    return '"' + ''.join(f'\\x{ord(char):x};' for char in text) + '"'


def public_programs(directory, name, vectors, check):
    for start in range(0, len(vectors), 192):
        group = vectors[start:start+192]
        rows = [f"({line} " + " ".join(map(scheme_string, fields)) + ")" for line, fields in group]
        program = directory / f"{name}-{start:05}.ss"
        program.write_text("(import (rnrs base) (rnrs control) (rnrs unicode) (rnrs io simple))\n"
            "(define rows '(\n" + "\n".join(rows) + "))\n" + check +
            "\n(for-each (lambda (row) (apply check-row row)) rows)\n(write (length rows)) (newline)\n",
            encoding="ascii")
        program.with_suffix(".expected").write_text(f"{len(group)}\n", encoding="ascii")


def public_words(directory, cases):
    lines = {}
    for line, operation, source, expected in cases:
        text, results = lines.setdefault(line, (source, {}))
        if operation in results or text != source:
            raise ValueError(f"官方词边界第 {line} 行重复或输入不一致")
        results[operation] = expected
    vectors = [(line, [source] + [results[op] for op in range(4)])
               for line, (source, results) in lines.items()]
    public_programs(directory, "words", vectors, """(define (check-row line s . expected)
  (let ((actual (list (string-upcase s) (string-downcase s) (string-titlecase s) (string-foldcase s))))
    (unless (equal? actual expected) (error 'word-break "mismatch" line actual expected))))""")
    return len(lines)


def prepare(archive, output):
    checksum = hashlib.sha256(archive.read_bytes()).hexdigest()
    if checksum != ucd.UCD_SHA256:
        raise ValueError("Unicode 15.1.0 官方归档摘要不一致")
    output.mkdir(parents=True, exist_ok=False)
    names = set(ucd.SCALAR_FILES) | {"SpecialCasing.txt", "NormalizationTest.txt", ucd.WORD_TEST}
    with ZipFile(archive) as source:
        files = {name: source.read(name).decode("utf-8") for name in names}
    scalars = output / "scalars.bin"
    ucd.scalar_oracle(files, scalars)
    normal = files["NormalizationTest.txt"]
    (output / "NormalizationTest.txt").write_bytes(normal.encode("utf-8"))
    vectors, part_one = ucd.parse_rows(normal)
    count = len(vectors)
    public = output / "public"
    public.mkdir()
    public_programs(public, "normalization", vectors, """(define (check-row line c1 c2 c3 c4 c5)
  (define cols (list c1 c2 c3 c4 c5))
  (define (verify form proc expected)
    (let ((actual (map proc cols)))
      (unless (equal? actual expected) (error form "mismatch" line actual expected))))
  (verify 'nfc string-normalize-nfc (list c2 c2 c2 c4 c4))
  (verify 'nfd string-normalize-nfd (list c3 c3 c3 c5 c5))
  (verify 'nfkc string-normalize-nfkc (list c4 c4 c4 c4 c4))
  (verify 'nfkd string-normalize-nfkd (list c5 c5 c5 c5 c5)))""")
    untouched = ucd.outside_part_one(scalars, part_one)
    _, contexts = ucd.casing_oracle(files, output / "casing.bin")
    cases = ucd.words_oracle(files, files[ucd.WORD_TEST], output / "words.bin")
    word_rows = public_words(output / "public", cases)
    checks = {"scalar": ucd.SCALARS * 14, "normalization": count * 20 + untouched * 4,
              "casing": ucd.SCALARS * 4 + contexts, "words": len(cases)}
    expected = {
        "Scalar": f"unicode-scalars: {ucd.SCALARS} scalars, {checks['scalar']} checks",
        "Normalization": f"unicode-normalization: {count} rows, {untouched} assigned scalars outside Part1, {checks['normalization']} checks",
        "Casing": f"unicode-casing: {ucd.SCALARS} singleton strings, {contexts} contexts, {checks['casing']} checks",
        "Words": f"unicode-words: {len(cases)} checks",
    }
    for name, line in expected.items():
        (output / (name + ".expected")).write_text(line + ", 0 mismatches\n", encoding="ascii")
    info = dict(ucd_url=ucd.UCD_URL, ucd_sha256=checksum, scalars=ucd.SCALARS,
                normalization_rows=count, casing_contexts=contexts, word_break_rows=word_rows, primitive_checks=checks)
    (output / "inputs.json").write_text(json.dumps(info, indent=2) + "\n", encoding="utf-8")
    manifest = []
    for path in sorted(output.rglob("*")):
        if path.is_file():
            manifest.append(f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.relative_to(output).as_posix()}\n")
    (output / "SHA256SUMS").write_text("".join(manifest), encoding="ascii")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ucd_zip", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    prepare(args.ucd_zip, args.output)
