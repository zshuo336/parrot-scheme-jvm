"""用 Python 标准解码器逐项核对 Scheme 的公开转码入口。"""
import argparse
import codecs
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile


PROBE = Path(__file__).resolve().parents[1] / "testkit/ports/stream-decoding.sps"
ERROR = "\udc00"  # A valid input scalar can never produce this marker.


def inputs():
    for index, hex_bytes in enumerate((
        "", "41", "efbbbfefbbbf41", "ff41", "c241", "e0808041", "eda08041", "f490808041",
        "c0af41", "f09f9841", "f09f", "e282", "c2", "41f09f9880ff42f09f",
    )):
        yield f"utf8-{index}", "utf8", bytes.fromhex(hex_bytes)
    for order, signature in (("big", codecs.BOM_UTF16_BE), ("little", codecs.BOM_UTF16_LE)):
        for index, (units, tail) in enumerate((
            ([], b""), ([0xfeff, 65], b""), ([0xd800, 65], b""), ([0xdc00, 65], b""),
            ([0xd800], b"A"), ([0xd800, 0xd800, 0xdc00, 65], b""),
            ([0xfeff, 0xd83d, 0xde00, 0xd800, 65], b"\xd8"),
        )):
            data = b"".join(unit.to_bytes(2, order) for unit in units)
            yield f"utf16-{order}-{index}", "utf16", signature + data + tail
    yield "utf16-odd-fe", "utf16", b"\xfe"
    yield "utf16-odd-ff", "utf16", b"\xff"
    yield "utf16-default", "utf16", b"\x00A\x00B"


def marked(codec, data):
    if codec == "utf8":
        return data.decode("utf-8-sig", "scheme-invalid")
    little = data.startswith(codecs.BOM_UTF16_LE)
    if little or data.startswith(codecs.BOM_UTF16_BE):
        data = data[2:]
    # The JVM handles a final incomplete code unit separately from a preceding high surrogate.
    end = len(data) - len(data) % 2
    return data[:end].decode("utf-16-le" if little else "utf-16-be", "scheme-invalid") + (ERROR if end < len(data) else "")


def expected(text, mode, source):
    if mode == "raise" and source == "direct" and ERROR in text:
        return ["decoding-error"]
    return [str(ord(ch) if ch != ERROR else -1 if mode == "raise" else 0xfffd)
            for ch in text if ch != ERROR or mode != "ignore"]


def verify(output, command):
    codecs.register_error("scheme-invalid", lambda exc: (ERROR, exc.end))
    cases = list(inputs())
    output.mkdir(parents=True, exist_ok=False)
    fixture = "(" + "\n".join(
        f"({name} {codec} #vu8({' '.join(map(str, data))}))" for name, codec, data in cases) + ")\n"
    (output / "cases.scm").write_text(fixture, encoding="ascii")
    predictions = {}
    for name, codec, data in cases:
        text = marked(codec, data)
        for mode in ("ignore", "replace", "raise"):
            for source in ("direct", "memory", "file", "callback"):
                predictions[name, mode, source] = expected(text, mode, source)
        if codec == "utf16":
            predictions[name, "replace", "bytevector-library"] = expected(text, "replace", "direct")
    with tempfile.TemporaryDirectory(dir=output) as scratch:
        work = Path(scratch)
        shutil.copy2(PROBE, work)
        shutil.copy2(output / "cases.scm", work)
        run = subprocess.run([*command, str(work / PROBE.name)], cwd=work, capture_output=True, timeout=120)
    (output / "stdout.txt").write_bytes(run.stdout)
    (output / "stderr.txt").write_bytes(run.stderr)
    observed = {}
    for line in run.stdout.decode("utf-8").splitlines():
        if not line.startswith("(") or not line.endswith(")"):
            raise ValueError(line)
        parts = line[1:-1].split()
        key = tuple(parts[:3])
        if key not in predictions or key in observed:
            raise ValueError(key)
        observed[key] = parts[3:]
    rows = [{"id": key[0], "mode": key[1], "source": key[2], "expected": values,
             "observed": observed.get(key), "matched": observed.get(key) == values}
            for key, values in predictions.items()]
    (output / "rows.json").write_text(json.dumps(rows, indent=2) + "\n")
    matched = sum(row["matched"] for row in rows)
    report = {"passed": matched == len(rows) and run.returncode == 0 and not run.stderr,
              "command": command, "exit_code": run.returncode, "inputs": len(cases),
              "expected_rows": len(rows), "observed_rows": len(observed), "matched": matched,
              "probe_sha256": hashlib.sha256(PROBE.read_bytes()).hexdigest(),
              "driver_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
              "fixture_sha256": hashlib.sha256(fixture.encode()).hexdigest()}
    (output / "report.json").write_text(json.dumps(report, indent=2) + "\n")
    print(f"{matched}/{len(rows)}")
    return report["passed"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if not command:
        parser.error("请指定 Scheme 程序启动命令")
    raise SystemExit(0 if verify(args.output.resolve(), command) else 1)
