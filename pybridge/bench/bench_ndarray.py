"""Compare numeric work through the Scala Native bridge with pure Python and numpy.

Run against the package that `./mill-native pybridge.native.pythonPackage` builds:

    PYTHONPATH=out/pybridge/native/pythonPackage.dest python pybridge/bench/bench_ndarray.py

Each row is the best time per call over several runs. "bridge" works on an `NdArray` whose values
already live in Scala, the way a value returned by a Scala function does.
"""

from __future__ import annotations

import argparse
import ctypes
import math
import sys
import time
from typing import Any, Callable

import numpy as np

import ndarray_bridge as nd


def best(fn: Callable[[], Any], budget: float = 0.3, repeats: int = 5) -> float:
    """Seconds per call: the best of `repeats` runs, each sized to last about budget / repeats."""
    fn()
    n = 1
    while True:
        start = time.perf_counter()
        for _ in range(n):
            fn()
        elapsed = time.perf_counter() - start
        if elapsed > budget / repeats / 4 or n > 10_000_000:
            break
        n *= 4
    times = []
    for _ in range(repeats):
        start = time.perf_counter()
        for _ in range(n):
            fn()
        times.append((time.perf_counter() - start) / n)
    return min(times)


def fmt(seconds: float | None) -> str:
    if seconds is None:
        return "–"
    for unit, scale in (("s", 1), ("ms", 1e-3), ("µs", 1e-6), ("ns", 1e-9)):
        if seconds >= scale:
            return f"{seconds / scale:.3g} {unit}"
    return f"{seconds / 1e-9:.3g} ns"


def run(n: int) -> list[tuple[str, float | None, float | None, float | None, str]]:
    py_a = [float(i) for i in range(n)]
    py_b = [float(2 * i) for i in range(n)]
    np_a = np.array(py_a)
    np_b = np.array(py_b)
    br_a = nd.NdArray(values=np_a)
    br_b = nd.NdArray(values=np_b)
    br_values = br_a.values
    mid = n // 2

    # Each row: operation, pure Python, numpy, bridge, note
    rows: list[tuple[str, float | None, float | None, float | None, str]] = []

    def row(name: str, py: Callable | None, npf: Callable | None, br: Callable | None, note: str = "") -> None:
        rows.append(
            (
                name,
                best(py) if py else None,
                best(npf) if npf else None,
                best(br) if br else None,
                note,
            )
        )

    # Results agree before anything is timed
    # Summing in another order rounds differently, so large sums agree only closely
    assert math.isclose(nd.sum(a=br_a), np_a.sum(), rel_tol=1e-9)
    assert math.isclose(nd.dot(a=br_a, b=br_b), float(np.dot(np_a, np_b)), rel_tol=1e-9)
    assert np.array_equal(nd.add(a=br_a, b=br_b).values.to_numpy(), np_a + np_b)

    row("build from a Python list", lambda: list(py_a), lambda: np.array(py_a), lambda: nd.NdArray(values=py_a))
    row("build from a numpy array", None, lambda: np_a.copy(), lambda: nd.NdArray(values=np_a), "bridge copies the buffer once")
    row("sum", lambda: sum(py_a), lambda: np_a.sum(), lambda: nd.sum(a=br_a))
    row("dot", lambda: sum(x * y for x, y in zip(py_a, py_b)), lambda: np.dot(np_a, np_b), lambda: nd.dot(a=br_a, b=br_b))
    row("scale by 2", lambda: [x * 2.0 for x in py_a], lambda: np_a * 2.0, lambda: nd.scale(a=br_a, factor=2.0))
    row(
        "sum(a + 2a), chained",
        lambda: sum([x + y for x, y in zip(py_a, [x * 2.0 for x in py_a])]),
        lambda: (np_a + np_a * 2.0).sum(),
        lambda: nd.sum(a=nd.add(a=br_a, b=nd.scale(a=br_a, factor=2.0))),
        "bridge: intermediate arrays never leave Scala",
    )
    row("read one value", lambda: py_a[mid], lambda: np_a[mid], lambda: br_values[mid], "bridge: one foreign call")
    row("read one value via the field", None, None, lambda: br_a.values[mid], "bridge: + a handle for the list")
    row(
        "read all values, one call each",
        None,
        None,
        lambda: [br_values[i] for i in range(n)],
        "bridge: the per-element path",
    )
    row("read all values to a list", lambda: list(py_a), lambda: np_a.tolist(), lambda: br_values.to_list(), "bridge: one call into an array.array, then tolist()")
    row("read all values to numpy", lambda: np.array(py_a), lambda: np_a.copy(), lambda: br_values.to_numpy(), "bridge: one call, one memcpy")
    return rows


def call_costs() -> None:
    """What one foreign call costs, without the bridge's Python layer."""
    libc = ctypes.PyDLL(None)
    lib = ctypes.PyDLL(nd._lib.path)
    cases = []
    for name, dll, symbol, argtypes in (
        ("C function (libc `labs`), no argtypes", libc, "labs", None),
        ("C function (libc `labs`), with argtypes", libc, "labs", [ctypes.c_long]),
        ("empty Scala Native export, no argtypes", lib, "pybridge_probe_noop", None),
        ("empty Scala Native export, with argtypes", lib, "pybridge_probe_noop", [ctypes.c_long]),
    ):
        fn = getattr(ctypes.PyDLL(dll._name) if argtypes is None else dll, symbol)
        if argtypes is not None:
            fn.argtypes = argtypes
        fn.restype = ctypes.c_long
        cases.append((name, best(lambda fn=fn: fn(5))))
    print("### Cost of one call through ctypes\n")
    print("| call | time |")
    print("|---|---:|")
    for name, t in cases:
        print(f"| {name} | {fmt(t)} |")
    print()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("sizes", nargs="*", type=int, default=[10, 1_000, 1_000_000])
    args = parser.parse_args()
    print(f"Python {sys.version.split()[0]}, numpy {np.__version__}\n")
    call_costs()
    for n in args.sizes:
        print(f"### n = {n:,}\n")
        print("| operation | pure Python | numpy | bridge | note |")
        print("|---|---:|---:|---:|---|")
        for name, py, npt, br, note in run(n):
            print(f"| {name} | {fmt(py)} | {fmt(npt)} | {fmt(br)} | {note} |")
        print()


if __name__ == "__main__":
    main()
