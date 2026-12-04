"""生成精确角度约化使用的二进制定点 π/2 下界。只依赖 Python 标准库。"""
import argparse
from pathlib import Path

BITS = 133120


def atan_interval(inverse, scale):
    power = scale // inverse
    total, terms = 0, 0
    while power:
        term = power // (2 * terms + 1)
        total += -term if terms % 2 else term
        terms += 1
        power //= inverse * inverse
    # Each retained term was rounded down by less than one unit.
    # The alternating tail is bounded by its first omitted term.
    error = terms + 1
    return total - error, total + error


def half_pi():
    guard = 64
    scale = 1 << (BITS + guard)
    a, b = atan_interval(5, scale)
    c, d = atan_interval(239, scale)
    lower, upper = (8 * a - 2 * d) >> guard, (8 * b - 2 * c) >> guard
    if lower != upper:
        raise ArithmeticError("π/2 定点上下界不能确定最后一位")
    return lower.to_bytes(BITS // 8 + 1, "big")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.write_bytes(half_pi())
