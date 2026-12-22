"""Compare the ctypes backend and the C extension backend on the same calls.

Both backends name their modules ``library_bridge`` and ``ndarray_bridge``, so each runs in its own
process:

    ./mill-native pybridge.native.pythonPackage pybridge.native.cextPackage
    python pybridge/bench/bench_backends.py \\
        out/pybridge/native/pythonPackage.dest out/pybridge/native/cextPackage.dest

Each operation is measured twice: as is, and with the thread held inside Scala Native's managed
state between calls (``enter_scope()``), which saves about 200 ns a call.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import timeit
from collections.abc import Callable
from typing import Any


def measure(fn: Callable[[], Any]) -> float:
    """The best time of one call, in ns."""
    fn()
    timer = timeit.Timer(fn)
    number, _ = timer.autorange()
    number = max(number, 1)
    return min(timer.repeat(repeat=5, number=number)) / number * 1e9


def run() -> None:
    import ctypes

    import numpy as np

    import library_bridge as lb
    import ndarray_bridge as nd

    if hasattr(lb, "enter_scope"):
        enter, leave = lb.enter_scope, lb.leave_scope
    else:
        dll = lb._lib.dll
        dll.pybridge_enter_managed.restype = ctypes.c_void_p
        dll.pybridge_leave_managed.argtypes = [ctypes.c_void_p]
        scope: list[int] = []
        enter = lambda: scope.append(dll.pybridge_enter_managed())  # noqa: E731
        leave = lambda: dll.pybridge_leave_managed(scope.pop())  # noqa: E731

    author = lb.Author(name="Frank Herbert", born=1920)
    library = lb.Library(
        name="City",
        books=[
            {"isbn": str(i), "title": f"Book {i}", "pages": i, "authors": [author], "tags": ["a", "b"]}
            for i in range(100)
        ],
        loans=[lb.BookLoan(borrower="Ann", book={"isbn": "1", "title": "T"}), lb.RoomLoan(borrower="Bo", room="A")],
    )
    small = nd.arange(n=1000)
    small_values = small.values
    big = nd.arange(n=1_000_000)
    big_numpy = np.arange(1_000_000, dtype=np.float64)

    def read_each() -> float:
        values = small.values
        total = 0.0
        for i in range(len(values)):
            total += values[i]
        return total

    cases: list[tuple[str, Callable[[], Any]]] = [
        ("read a string field (author.name)", lambda: author.name),
        ("read an optional int (author.born)", lambda: author.born),
        ("read one list value (values[500])", lambda: small_values[500]),
        ("field, then value (arr.values[500])", lambda: small.values[500]),
        ("build Author(name=..., born=...)", lambda: lb.Author(name="A", born=1)),
        ("call arange(n=10)", lambda: nd.arange(n=10)),
        ("call sum(a=arr), n = 1000", lambda: nd.sum(a=small)),
        ("call search(...) with a dict argument", lambda: lb.search(library={"name": "L"}, query="x")),
        ("read 1000 values one at a time", read_each),
        ("list(values), n = 1000", lambda: list(small_values)),
        ("values.to_numpy(), n = 1M", lambda: big.values.to_numpy()),
        ("NdArray(values=numpy array), n = 1M", lambda: nd.NdArray(values=big_numpy)),
        ("call sum(a=arr), n = 1M", lambda: nd.sum(a=big)),
        ("library.model_dump(), 100 books", lambda: library.model_dump()),
        ("loans[0], a polymorphic value", lambda: library.loans[0]),
    ]
    results: dict[str, list[float]] = {}
    for name, fn in cases:
        results[name] = [measure(fn)]
    enter()
    for name, fn in cases:
        results[name].append(measure(fn))
    leave()
    json.dump(results, sys.stdout)


def fmt(ns: float) -> str:
    if ns >= 1e6:
        return f"{ns / 1e6:.2f} ms"
    if ns >= 1e4:
        return f"{ns / 1e3:.1f} µs"
    return f"{ns:.0f} ns"


def main(ctypes_package: str, cext_package: str) -> None:
    def results(package: str) -> dict[str, list[float]]:
        env = dict(os.environ, PYTHONPATH=os.path.abspath(package))
        out = subprocess.run([sys.executable, __file__, "--run"], env=env, check=True, capture_output=True)
        return json.loads(out.stdout)

    py, cx = results(ctypes_package), results(cext_package)
    print("| operation | ctypes | C ext | ctypes, scope held | C ext, scope held |")
    print("|---|---:|---:|---:|---:|")
    for name in py:
        a, c = py[name]
        b, d = cx[name]
        print(f"| {name} | {fmt(a)} | {fmt(b)} | {fmt(c)} | {fmt(d)} |")


if __name__ == "__main__":
    if sys.argv[1:] == ["--run"]:
        run()
    else:
        main(*sys.argv[1:])
