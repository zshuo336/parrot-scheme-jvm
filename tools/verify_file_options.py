"""从系统文件和 R6RS 进程输出核对文件打开选项。"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

PROGRAM = Path(__file__).resolve().parents[1] / "testkit/io/file-options.sps"


def expected(direction, bits, present):
    no_create, no_fail, no_truncate = (bool(bits & mask) for mask in (1, 2, 4))
    original = b"ABC" if present else None
    if not present and (direction == "input" or no_create):
        return "(missing #t)", None
    if present and direction != "input" and not (no_create or no_fail):
        return "(exists #t)", original
    preserved = present and (direction == "input" or no_truncate)
    before = "(65 66 67)" if preserved else "()"
    final = original if direction == "input" else (b"ZBC" if preserved else b"Z")
    return f"(opened 0 {before})", final


def run(command, output):
    output.mkdir(parents=True, exist_ok=False)
    cases = [(d, i, s) for d in ("input", "output", "duplex") for i in range(8)
             for s in ("missing", "present")]
    with tempfile.TemporaryDirectory(prefix="r6rs-file-options-") as scratch:
        root = Path(scratch)
        for d, i, s in cases:
            if s == "present":
                (root / f"{d}-{i}-{s}").write_bytes(b"ABC")
        process = subprocess.run([*command, str(PROGRAM)], cwd=root, capture_output=True, timeout=60)
        (output / "stdout.txt").write_bytes(process.stdout)
        (output / "stderr.txt").write_bytes(process.stderr)
        lines = process.stdout.decode("utf-8").splitlines()
        rows = []
        for index, (d, i, s) in enumerate(cases):
            name = f"{d}-{i}-{s}"
            outcome, data = expected(d, i, s == "present")
            target = root / name
            observed = target.read_bytes() if target.exists() else None
            want = f"({d} {i} {s} {outcome})"
            got = lines[index] if index < len(lines) else None
            rows.append(dict(file=name, expected=want, actual=got,
                             expected_hex=data.hex() if data is not None else None,
                             actual_hex=observed.hex() if observed is not None else None,
                             passed=(got == want and observed == data)))
    ok = process.returncode == 0 and not process.stderr and len(lines) == len(cases) and all(r["passed"] for r in rows)
    report = dict(section="R6RS libraries 8.2.2", command=command, exit_code=process.returncode,
                  program_sha256=hashlib.sha256(PROGRAM.read_bytes()).hexdigest(), results=rows, passed=ok)
    (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"{sum(r['passed'] for r in rows)}/{len(rows)} 项匹配，进程退出码 {process.returncode}")
    return ok


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("command", nargs="+", help="在 -- 后提供运行 R6RS 程序的完整命令")
    args = parser.parse_args()
    raise SystemExit(0 if run(args.command, args.output.resolve()) else 1)
