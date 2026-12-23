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
| `generator/.../pybridge/PyBridgeGenerator.scala` | The generator. Emits `<Schema>Bridge.scala` (the C ABI) and `<schema>_bridge.py` (the Python classes). With `generateCext`, it emits `_<schema>_cext.c` (a CPython extension) and a `<schema>_bridge.py` built on it instead. It reads the case classes from `ScalaGenerator.model`, so it uses exactly the field types that the Scala generator emits. |
| `pybridge/runtime/` | The Scala side that is the same for every schema: the handle table, strings, sequences, maps, errors. |
| `pybridge/python/linkml_bridge/` | The Python side that is the same for every schema: loading, `BridgeModel`, `LazySeq`, `LazyMap`, argument checks. `ModelMixin` (`model_dump` and friends) is shared by both backends. |
| `pybridge/cext/pybridge_cext.h` | The C side of the extension backend that is the same for every schema: the `Model` base type, lazy `Seq` and `Map` types, argument conversion, errors. |
| `pybridge/gen/` | A small JVM program that runs the Scala generator and the bridge generator on a schema. |
| `pybridge/example/` | Three schemas: `library.yaml` and `ndarray.yaml` with their functions, written by hand in Scala, and `types.yaml` with every type of `linkml:types`. |
| `pybridge/tests/`, `pybridge/bench/` | pytest tests, run against both backends, and the benchmarks. |
| `pybridge/catalog/` | The bridge on every model of the test model catalogue. `catalog/REPORT.md` lists what doesn't work. |

## Running it

```bash
# Generate, link the shared library (about a minute), and run the tests.
# The Python needs pytest and numpy.
PYBRIDGE_PYTHON=/path/to/venv/bin/python ./mill-native pybridge.native.pythonTest

# The same tests against the C extension backend. Needs a C compiler and the Python headers
# (python3-dev on Debian).
PYBRIDGE_PYTHON=/path/to/venv/bin/python ./mill-native pybridge.native.cextTest

# The numeric benchmark, against the package that the build lays out
PYTHONPATH=out/pybridge/native/pythonPackage.dest python pybridge/bench/bench_ndarray.py

# Every model of the test model catalogue, on both backends. See catalog/REPORT.md.
PYBRIDGE_PYTHON=/path/to/venv/bin/python ./mill-native pybridge.catalog.native.catalogTest --tb=no

# ctypes against the C extension, on the same calls
python pybridge/bench/bench_backends.py \
    out/pybridge/native/pythonPackage.dest out/pybridge/native/cextPackage.dest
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

A class with so many fields that its constructor would pass the limit of 254 parameter slots of a
Scala method takes them packed instead: an array of 8-byte words, one per parameter, in the same
order. That happens for more than 100 C parameters, so for `slot_definition` and a few other
classes of the metamodel. ctypes packs them with a `Structure` per class, made when the module is
imported, and the C extension with an array of `PbWord`.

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
concrete class it is (`library_class_of`) and wraps it in the matching class. In the other
direction, `model_validate` reads the type designator, if the class has one, and builds the class
it names.

**Field types.** Strings, integers, floats, doubles, booleans, enums and inlined classes cross as
themselves. URIs, CURIEs, references, dates, decimals, language strings, unions of types and
`linkml:Any` cross as text, with a conversion on each side: `Uri(s)` and `.original` in Scala,
`Decimal` or `json.loads` in Python, for example. A type derived with `typeof` is bridged as its
base. `catalog/REPORT.md` has the table.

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

## The C extension backend

The ctypes module pays for ctypes on every call: argument conversion, `byref`, and a Python
function around each getter. The C extension backend replaces that layer. `generateCext` emits:

- `_<schema>_cext.c`: a C type per concrete class, with a getter per field (C getsets) and a
  constructor (`tp_init`), and a C function per schema function (`METH_FASTCALL`, keyword-only).
  They call the same Scala exports as the ctypes module, so the Scala side doesn't change. The
  shared code is in `cext/pybridge_cext.h`.
- `<schema>_bridge.py`: Python subclasses of those types, mixed with `linkml_bridge.ModelMixin`
  for `model_dump`, `model_copy` and the rest. It also holds the enums, the exception classes, type
  annotations for editors, and a `_setup` call that tells the extension which Python classes to
  create objects of.

Abstract classes and `is_a` work as before: `BookLoan` subclasses both `_library_cext.BookLoan` and
the Python `Loan`, and a polymorphic value asks Scala for its class. The same tests pass on both
backends. Look at `out/pybridge/exampleGenerated.dest/cext/` after a build to see the generated
code.

`cextPackage` compiles each extension with `cc` against the headers of `PYBRIDGE_PYTHON`, links it
to `libpybridge_examples.so` with an `$ORIGIN` rpath, and lays out a package like `pythonPackage`.

**The managed scope.** Every `@exported` function enters and leaves Scala Native's managed state
(`externalThreads.c` in Scala Native 0.5.14). In a single-threaded build, the outermost entry
takes an ownership lock and registers the thread with the GC, and leaving undoes both. That costs
about 200 ns per call, whoever the caller is. Nested calls skip it. `pybridge_scope.c` exports
`pybridge_enter_managed` / `pybridge_leave_managed`, so the host can hold one outer scope, and then
each call costs only a few atomic operations. The GC keeps working while the scope is held. The
catch: no other thread can call the library until the scope is released. Such a call would wait
forever, holding the GIL, so the whole process would hang. Every entry point of the extension
therefore checks the thread first, and a call from another thread raises `RuntimeError`. Objects
that another thread lets go of in the meantime are released at `leave_scope()`. Who holds the
scope is kept in the library, not in each extension, since every extension of one library shares
its runtime. A thread that ends while holding the scope would make Scala Native abort the process,
so the scope is also left when the thread ends.

Measured with `bench/bench_backends.py`, on the generated code of both backends:

| operation | ctypes | C ext | ctypes, scope held | C ext, scope held |
|---|---:|---:|---:|---:|
| read a string field (author.name) | 1653 ns | 310 ns | 1387 ns | 86 ns |
| read an optional int (author.born) | 942 ns | 286 ns | 638 ns | 57 ns |
| read one list value (values[500]) | 811 ns | 289 ns | 552 ns | 52 ns |
| field, then value (arr.values[500]) | 2721 ns | 1056 ns | 1629 ns | 140 ns |
| build Author(name=..., born=...) | 3019 ns | 666 ns | 2385 ns | 221 ns |
| call arange(n=10) | 2521 ns | 656 ns | 1960 ns | 222 ns |
| call sum(a=arr), n = 1000 | 2395 ns | 1245 ns | 2022 ns | 1043 ns |
| call search(...) with a dict argument | 7089 ns | 1927 ns | 5670 ns | 1015 ns |
| read 1000 values one at a time | 804 µs | 279 µs | 528 µs | 42 µs |
| list(values), n = 1000 | 23.8 µs | 11.5 µs | 23.1 µs | 11.2 µs |
| values.to_numpy(), n = 1M | 397 µs | 576 µs | 381 µs | 467 µs |
| NdArray(values=numpy array), n = 1M | 706 µs | 836 µs | 703 µs | 894 µs |
| call sum(a=arr), n = 1M | 1.00 ms | 1.01 ms | 987 µs | 1.02 ms |
| library.model_dump(), 100 books | 2.53 ms | 954 µs | 1.99 ms | 515 µs |
| loans[0], a polymorphic value | 4243 ns | 1527 ns | 2627 ns | 186 ns |

The C extension alone is 3–4× faster on small calls. With the scope held, it is 10–20× faster:
reading a field costs 50–90 ns, close to a pydantic attribute, and `model_dump()` of 100 books is 5×
faster. Bulk copies of a million values don't change, because the Scala-side copy is all of their
cost. The gaps in those rows are noise: the bare Scala call alone varies between 835 and 945 µs
from one run to the next.

**ScalaPy** (github.com/scalapy/scalapy) goes the other way: Scala starts an embedded CPython and
calls it. It can't run inside a Python process, and it can't build extension modules. Its last
commit was in September 2024, and the Scala Native 0.5 builds are snapshots only. Two small pieces
are worth borrowing if the extension were written in Scala Native instead of C: its ~75 hand-written
`@extern` CPython declarations, and its trick of handing `CFuncPtr`s to CPython as `PyMethodDef`s.
Its handle table for Scala objects held by Python is the same idea as ours.

## Trying to break it

The bridge is native code, so a mistake is a segfault, not an exception. `tests/test_safety.py`
holds the attempts to crash it, each in its own process, run on both backends. Every case there
crashed or hung at least one backend before these fixes:

| attempt | was | now |
|---|---|---|
| `Book.__new__(Book)` (no `__init__`), then read, hash, compare or pass it | abort (C ext) | `BridgeError` |
| a list of `Book` where a list of `Author` is expected; a list of strings as ints | abort | `BridgeError` |
| `object.__setattr__(book, "__class__", Author)` | abort (ctypes) | `BridgeError` |
| `__index__`, `isoformat()` or a dict's `keys()` that clears the list being converted | segfault, or values read from freed memory (C ext) | the C ext converts a copy of the list |
| a mapping whose `keys()` and `values()` disagree in length | abort | keys and values come from `items()` |
| `_copy_into` with address 0 or a buffer that is too small | segfault (C ext) | it takes a writable buffer and checks its size |
| hashing, comparing or `scala_string()` of a tree 5,000 levels deep | segfault (Scala stack) | `BridgeError` past 1,000 levels |
| a call from another thread while `enter_scope()` is held | hang (C ext) | `RuntimeError` |
| `2**64` as an integer | stored as 0 (ctypes) | `OverflowError` |
| `book.__init__(...)` again | changed the "frozen" object | `TypeError` |
| `copy.copy`, `copy.deepcopy`, `pickle` of a model | `TypeError` | the object itself; pickling sends `model_dump()` |
| `copy.copy` of a list or a map | two owners of one handle: after both were released, an `Author` read another object's name (ctypes) | the object itself; pickling sends a `list` or `dict` |
| a thread that calls `enter_scope()` and ends without `leave_scope()` | abort (C ext) | the scope is left when the thread ends |
| `enter_scope()` in one extension, a call through another extension of the same library from another thread | hang (C ext) | `RuntimeError` |
| a `str` subclass that overrides `encode()` | its `encode()` was sent (ctypes) | its text is sent |

What made most of them possible: a generated getter has no error parameters, and a Scala exception
that leaves an `@exported` function aborts the process. Now every export that can fail catches its
exception, keeps it, sets a flag and returns a zero value (`Bridge.guard`). The C extension reads the
flag after every call into Scala and raises the exception as a `BridgeError`. The ctypes backend
does the same in an `errcheck` hook, which costs about 150 ns a call (ctypes calls take 1–9 µs). On
the C extension, the checks cost about 10–30 ns a call.

**ABI versions.** A library and a Python module built apart must match exactly: if the exports
take other arguments or return other values, a call reads garbage, with no error. Two checks
refuse such a pair with an `ImportError` when the module is imported:

- The runtime exports (`pybridge_*`) have a version, `AbiVersion` in `Bridge.scala`, bumped by hand
  with every change that breaks a caller. `linkml_bridge` (`RUNTIME_ABI_VERSION`) and
  `pybridge_cext.h` (`PB_RUNTIME_ABI_VERSION`) check it when they load the library, and the C
  extension also checks that it matches `linkml_bridge`.
- The exports of each schema have a fingerprint: a 64-bit FNV-1a hash of their generated Scala code,
  which has their names, signatures and what they mean (the order of enum values and of classes).
  The library returns it from `<prefix>_abi_fingerprint`, and the generated module, or the C
  extension, compares it with the one it was generated with. A schema change that leaves the
  exports alone, such as a new description, keeps the fingerprint.

**Handles carry a generation.** A handle is an index into the table in its low 32 bits and the
generation of that entry in the high bits, which goes up each time the entry is released. A handle
kept after its release, by a bug like the list copies above, is refused (`BridgeError`), instead of
reaching the value that took its entry. Releasing a handle twice frees nothing.

The C extension also converts a Python list from a tuple copy (`PySequence_Tuple`), because
converting a value can run Python code (`__index__`, `model_validate`, an encode function) that
changes the list and frees the values that the loop, or the strings already sent, still point to.
The JSON reader, `equals`, `hashCode` and `toString` refuse values nested deeper than 1,000 levels;
building such a value and releasing it work at any depth.

Tried and fine before any fix: strings with NUL characters or lone surrogates, 50 MB strings, NaN
and infinities, integers too big for 32 bits, lists and maps that outlive their owner, 300,000 live
objects, `fork()` (also with the scope held), eight threads, and the interpreter exiting with
objects alive or the scope held. Two libraries, and so two Scala Native runtimes, in one process,
also from six threads. Odd indexes and slices, odd numbers (`10**400`, `Decimal('sNaN')`, numpy
scalars), numpy arrays that are empty, strided or big-endian. No handle leaks when a constructor or
a function fails halfway, in Python or in Scala. Reloading a module, or calling a C extension's
`_setup` again with wrong arguments. `model_validate` of a dict nested 50,000 deep raises
`RecursionError`, even with the recursion limit raised.

After `importlib.reload` of a module, its classes are new Python classes. An argument may still be
an object of the class of the same name from before, if it comes from the same library; Scala
checks its class as for any other.

Not handled: `repr()` and `model_dump()` of a very deep tree raise Python's own `RecursionError`.
A C extension object can't be weakly referenced.

## Not done / next steps

`catalog/REPORT.md` has the details of what fails on the test model catalogue: `any_of` slots
(which the Scala generator types as `String`), dicts in compact or simple form, and constraints,
which aren't checked.

- **Field types.** A type with no known base, and a union with a member that isn't a string, number
  or boolean, can still only be read, as their Scala `toString`. Dates are passed as text without
  checking their format.
- **Packaging the C extension.** It is built for one Python version, with `cc`, on Linux only. A
  wheel would need the Limited API (abi3) or one build per version, and Windows and macOS linking.
  `pybridge_cext.h` uses a few calls outside the Limited API (`PyTuple_GET_ITEM`, static types).
- **Threads.** The library is single-threaded Scala Native. `PyDLL` keeps the GIL during a call,
  and string results take a lock, so concurrent Python threads don't corrupt anything. But no Scala
  code runs in parallel. Eight threads reading and building objects at once work
  (`tests/test_safety.py`), and free-threaded Python isn't handled.
- **Scala calling Python.** Implementing the functions trait in Python, with Scala calling back
  through C function pointers, would also work. Not tried.
- **Hooking into the CLI** (`linkml to python-bridge`) would need generator options in
  `model/converter/` and the usual regeneration. Not done, as this is still an experiment.
- Field reads aren't cached. The objects are immutable, so caching would be safe.
- The probe exports in `Bridge.scala` are only there for the benchmark.
