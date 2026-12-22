# Python bindings for Scala classes generated from LinkML (experiment)

An experiment in the style of PyO3. A LinkML schema becomes Scala case classes (the existing Scala
generator). Those classes are compiled with Scala Native into a shared library. Python then uses
them through generated classes that look like frozen pydantic models. The functions of the schema
(`functions:` in the ohi metamodel) are written in Scala and can be called from Python.

The main point: **values stay in Scala**. A Python object holds a handle, a number that stands for
the Scala object. Reading a field is one foreign call. Lists and maps come back as lazy views. A
value that came from Scala goes back into a Scala function as its handle, so nothing gets copied
in either direction.

```python
import library_bridge as lb

library = lb.Library(name="City library", books=[
    lb.Book(isbn="1", title="Dune", pages=412, genre=lb.Genre.fiction),
    {"isbn": "2", "title": "A Brief History of Time", "genre": "science"},  # dicts work too
])
result = lb.search(library=library, query="histor")   # runs LibraryImpl.search in Scala
result.total                  # 1: one call, reads an Int
result.matches[0].title       # a few calls; nothing else is copied
lb.Library(name="Subset", books=result.matches)       # the Scala list goes back as a handle
lb.find_book(library=library, isbn="nope")            # raises lb.NotFoundError(NotFound(...))
library.model_dump()          # copy the whole object to plain Python, only when you ask
```

## Layout

| Path | What it is |
|---|---|
| `generator/.../pybridge/PyBridgeGenerator.scala` | The generator. Emits `<Schema>Bridge.scala` (the C ABI) and `<schema>_bridge.py` (the Python classes). It reads the case classes from `ScalaGenerator.model`, so it uses exactly the field types that the Scala generator emits. |
| `pybridge/runtime/` | The Scala side that is the same for every schema: the handle table, strings, sequences, maps, errors. |
| `pybridge/python/linkml_bridge/` | The Python side that is the same for every schema: loading, `BridgeModel`, `LazySeq`, `LazyMap`, argument checks. |
| `pybridge/gen/` | A small JVM program that runs the Scala generator and the bridge generator on a schema. |
| `pybridge/example/` | Two schemas (`library.yaml`, `ndarray.yaml`) and their functions, written by hand in Scala. |
| `pybridge/tests/`, `pybridge/bench/` | pytest tests and the numeric benchmark. |

## Running it

```bash
# Generate, link the shared library (about a minute), and run the tests.
# The Python needs pytest and numpy.
PYBRIDGE_PYTHON=/path/to/venv/bin/python ./mill-native pybridge.native.pythonTest

# The benchmark, against the package that the build lays out
PYTHONPATH=out/pybridge/native/pythonPackage.dest python pybridge/bench/bench_ndarray.py
```

## How it works

**Handles.** `Bridge.handle(value)` puts a Scala value in a table and returns its index. Python
calls `pybridge_release` from `__del__`. `Bridge.get[T](h)` casts back. A handle of the wrong
class fails with a `ClassCastException`, which Python sees as an error, not a crash.

**Generated C ABI, per concrete class.** There is a getter per field and one constructor. They are
typed, so nothing goes through JSON:

| Field | Getter returns | Constructor takes |
|---|---|---|
| `string` | pointer + length (in a shared buffer that Python copies right away) | pointer + length, so NUL bytes survive |
| `integer`, `float`, `double` | `int64` / `double`, plus a "present" flag when optional | the value |
| `boolean`, enum | `int` (an enum as its position; -1 means absent) | the same |
| inlined class | a new handle (0 means absent) | a handle |
| list or dict | a handle to a list or map view | a handle |

An argument that may be left out also carries a state: *left out*, *None* or *a value*. When it is
left out, the generated Scala uses the field's own default (for example, `ifabsent: int(10)`
becomes `Some(10)`). Python never needs to know the default.

**Functions.** The Scala generator already turns `functions:` into a trait
(`LibraryFunctions`). You write an `object` that implements it and name it in the options
(`example.library.LibraryImpl`). Each function gets an export that takes its parameters as above
and returns `(code, error)`. The code is the position of the error class in the function's
`errors:`, so Python raises `NotFoundError(NotFound)` with the error object still in Scala.
Any other exception becomes a `BridgeError` with the message.

**Python classes.** They are frozen and keyword-only: `model_fields`, `model_dump()`,
`model_dump_json()`, `model_validate()`, `model_validate_json()` and `model_copy(update=...)`.
`__eq__` and `__hash__` are those of the Scala case class. Abstract classes and `is_a` turn into a
Python class hierarchy. When a value's range is abstract or has subclasses, Python asks Scala which
concrete class it is (`library_class_of`) and wraps it in the matching class.

**Bulk numeric path.** A `LazySeq` of numbers also has `to_numpy()`, `to_array()` and
`to_list()`, each one call that copies with `memcpy` when Scala holds an unboxed
`ArraySeq.ofDouble`. Building a list from a numpy array or `array.array` passes its buffer
address directly. A Python list is converted with `array.array` first (in C).

## Benchmark

A 1-D array of doubles (`ndarray.yaml`) with `sum`, `dot`, `add`, `scale` and `arange` written as
plain `while` loops in Scala. Each number is the best time per call. "bridge" works on an
`NdArray` whose values are already in Scala, as when a Scala function returned it. This was on the
development VM (8 cores), Python 3.13.5, numpy 2.5.5, Scala Native 0.5.14 in release-fast mode with
thin LTO.

**n = 1,000,000**

| operation | pure Python | numpy | bridge |
|---|---:|---:|---:|
| build from a Python list | 5.62 ms | 19.6 ms | 13 ms |
| build from a numpy array | – | 330 µs | 639 µs |
| sum | 6.09 ms | 212 µs | 980 µs |
| dot | 29.5 ms | 192 µs | 1.05 ms |
| scale by 2 | 27 ms | 519 µs | 1.03 ms |
| sum(a + 2a), chained | 73.8 ms | 1.33 ms | 3.47 ms |
| read all values, one call each | – | – | 845 ms |
| read all values to a list | 5.56 ms | 17.7 ms | 18.2 ms |
| read all values to numpy | 19.7 ms | 345 µs | 360 µs |

**n = 10** (fixed costs dominate)

| operation | pure Python | numpy | bridge |
|---|---:|---:|---:|
| sum | 122 ns | 523 ns | 1.39 µs |
| read one value | 29 ns | 67 ns | 800 ns |
| build from a numpy array | – | 193 ns | 5.9 µs |

**What one foreign call costs**, measured with the probe exports in `Bridge.scala`:

| call | time |
|---|---:|
| C function (libc `labs`), no argtypes | 148 ns |
| C function (libc `labs`), with argtypes | 255 ns |
| empty Scala Native export, no argtypes | 410 ns |
| empty Scala Native export, with argtypes | 516 ns |

### What the numbers say

- **Big arrays:** the Scala loops are 6–30× faster than pure Python and 2–5× slower than numpy.
  numpy uses SIMD and pairwise summation. The Scala loops are scalar, and LLVM won't vectorise a
  floating-point sum without fast-math, because that changes the result.
- **Copying out in bulk works.** `to_numpy()` on a million doubles costs the same as numpy's own
  copy (360 µs vs 345 µs). Reading one element at a time is about 2000× slower (845 ms). Code that
  loops over a large list from Python must use the bulk path.
- **Each call has a fixed cost of about 0.5–1 µs.** It splits into roughly 120 ns for ctypes
  itself, 100 ns for converting arguments with `argtypes`, and 215 ns for Scala Native's
  `scalanative_enter_managed_automatic` / `scalanative_leave_managed`, which every `@exported`
  function calls. The rest is the Python wrapper code. Looking up a handle costs almost nothing.
- So this design suits coarse calls (a function over a whole object graph, or bulk copies). It does
  not suit chatty access, such as walking a large tree field by field from Python.

## A CPython extension instead of ctypes

To measure what a C extension would gain, a CPython extension was written by hand, shaped like
generated code (it is not in the repository). It covered `Author` (constructor, `name`, `born`),
`NdArray.values` as a lazy list, and the functions `arange` and `sum`. It called the same Scala
exports as the ctypes module, so the Scala side doesn't change. The numbers below come from it.

**The managed scope.** Every `@exported` function enters and leaves Scala Native's managed state
(`externalThreads.c` in Scala Native 0.5.14). In a single-threaded build, the outermost entry
takes an ownership lock and registers the thread with the GC, and leaving undoes both. That costs
about 200 ns per call, whoever the caller is. Nested calls skip it. `pybridge_scope.c` exports
`pybridge_enter_managed` / `pybridge_leave_managed`, so the host can hold one outer scope, and then
each call costs only a few atomic operations. The GC keeps working while the scope is held. The
catch: no other thread can call the library until the scope is released (it would wait forever).

| operation | ctypes | C ext | ctypes, scope held | C ext, scope held |
|---|---:|---:|---:|---:|
| read a string field (author.name) | 1655 ns | 264 ns | 1326 ns | 80 ns |
| read an optional int (author.born) | 919 ns | 240 ns | 649 ns | 58 ns |
| read one list value (values[500]) | 779 ns | 234 ns | 562 ns | 53 ns |
| field, then value (arr.values[500]) | 2713 ns | 832 ns | 1686 ns | 124 ns |
| build Author(name=..., born=...) | 3005 ns | 734 ns | 2389 ns | 295 ns |
| call sum(a=arr), n = 1000 | 2345 ns | 1211 ns | 2036 ns | 1027 ns |
| call arange(n=10) | 2484 ns | 563 ns | 1919 ns | 191 ns |

The C extension alone is 3–4× faster. With the scope held, it is 10–20× faster. Reading a field
then costs 50–80 ns, close to a pydantic attribute. (`sum` stays around 1 µs because the Scala loop
over 1000 doubles takes most of that.)

**ScalaPy** (github.com/scalapy/scalapy) goes the other way: Scala starts an embedded CPython and
calls it. It can't run inside a Python process, and it can't build extension modules. Its last
commit was in September 2024, and the Scala Native 0.5 builds are snapshots only. Two small pieces
are worth borrowing if the extension were written in Scala Native instead of C: its ~75 hand-written
`@extern` CPython declarations, and its trick of handing `CFuncPtr`s to CPython as `PyMethodDef`s.
Its handle table for Scala objects held by Python is the same idea as ours.

## Not done / next steps


- **Field types.** Fields of strings, integers, floats, doubles, booleans, enums and inlined
  classes work both ways. Dates, URIs, decimals, references to other objects and `linkml:Any` can
  only be read, as their Scala `toString`. A class with such a field that is required can't be
  built from Python.
- **Threads.** The library is single-threaded Scala Native. `PyDLL` keeps the GIL during a call,
  and string results take a lock, so concurrent Python threads don't corrupt anything. But no Scala
  code runs in parallel. Calling from many threads isn't tested, and free-threaded Python isn't
  handled.
- **Scala calling Python.** Implementing the functions trait in Python, with Scala calling back
  through C function pointers, would also work. Not tried.
- **Hooking into the CLI** (`linkml to python-bridge`) would need generator options in
  `model/converter/` and the usual regeneration. Not done, as this is still an experiment.
- Field reads aren't cached. The objects are immutable, so caching would be safe.
- The probe exports in `Bridge.scala` are only there for the benchmark.
