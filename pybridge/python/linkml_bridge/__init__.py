"""Runtime of the Python bridge to Scala Native classes generated from a LinkML schema.

The generated module of a schema builds on this. Scala values stay in Scala: a Python object holds a
handle, a number that stands for the Scala value, and reads its fields one call at a time. Lists and
maps are lazy views. Passing an object or a list that came from Scala back into it passes only its
handle.

Calls go through ``ctypes.PyDLL``, which keeps the GIL, so two Python threads never run Scala code at
once. Scala Native is built single-threaded, so no Scala code runs in parallel. Free-threaded Python
is not supported.
"""

from __future__ import annotations

import array
import ctypes
import datetime
import decimal
import enum
import json
import operator
import os
import threading
from collections.abc import Iterable, Iterator, Mapping, Sequence
from ctypes import POINTER, byref, c_char_p, c_double, c_int, c_int64, c_size_t, c_void_p
from typing import Any, Callable, ClassVar, TypeVar

__all__ = [
    "UNSET",
    "BridgeError",
    "BridgeModel",
    "Kind",
    "LazyMap",
    "LazySeq",
    "Library",
]


class _Unset:
    """The value of an argument that was not given, so that Scala uses its default."""

    _instance: _Unset | None = None

    def __new__(cls) -> _Unset:
        if cls._instance is None:
            cls._instance = super().__new__(cls)
        return cls._instance

    def __repr__(self) -> str:
        return "UNSET"

    def __bool__(self) -> bool:
        return False


UNSET: Any = _Unset()

# The version of the runtime exports (pybridge_*) that this package expects: AbiVersion in
# Bridge.scala
RUNTIME_ABI_VERSION = 1

# States of an optional argument, as the generated Scala expects them
STATE_UNSET = 0
STATE_NONE = 1
STATE_VALUE = 2


class BridgeError(RuntimeError):
    """An exception thrown in Scala that the function does not declare in its ``errors``."""


_RUNTIME_SIGNATURES: dict[str, tuple[list[Any], Any]] = {
    "pybridge_release": ([c_int64], None),
    "pybridge_live_handles": ([], c_int64),
    "pybridge_seq_len": ([c_int64], c_int64),
    "pybridge_seq_obj": ([c_int64, c_int64], c_int64),
    "pybridge_seq_i64": ([c_int64, c_int64], c_int64),
    "pybridge_seq_f64": ([c_int64, c_int64], c_double),
    "pybridge_seq_bool": ([c_int64, c_int64], c_int),
    "pybridge_seq_str": ([c_int64, c_int64, POINTER(c_size_t)], c_void_p),
    "pybridge_seq_copy_f64": ([c_int64, c_int64, c_int64, c_void_p], None),
    "pybridge_seq_copy_i64": ([c_int64, c_int64, c_int64, c_void_p], None),
    "pybridge_seq_from_f64": ([c_void_p, c_int64], c_int64),
    "pybridge_seq_from_i64": ([c_void_p, c_int64], c_int64),
    "pybridge_seq_from_bool": ([c_void_p, c_int64], c_int64),
    "pybridge_seq_from_handles": ([c_void_p, c_int64], c_int64),
    "pybridge_seq_from_strs": ([c_void_p, c_void_p, c_int64], c_int64),
    "pybridge_map_from": ([c_int64, c_int64], c_int64),
    "pybridge_map_keys": ([c_int64], c_int64),
    "pybridge_map_values": ([c_int64], c_int64),
    "pybridge_map_index": ([c_int64, c_char_p, c_size_t], c_int64),
    "pybridge_equals": ([c_int64, c_int64], c_int),
    "pybridge_hash": ([c_int64], c_int64),
    "pybridge_to_string": ([c_int64, POINTER(c_size_t)], c_void_p),
    "pybridge_error_message": ([c_int64, POINTER(c_size_t)], c_void_p),
    "pybridge_error_flag": ([], POINTER(c_int)),
    "pybridge_take_error": ([], c_int64),
}

# Functions that never fail, so their calls need no check of the error flag
_NEVER_FAIL = {
    "pybridge_release",
    "pybridge_live_handles",
    "pybridge_error_message",
    "pybridge_error_flag",
    "pybridge_take_error",
}


class Library:
    """The loaded shared library, with the signatures of its functions set.

    The generated module passes the signatures of its own functions to ``declare``.
    """

    def __init__(self, path: str) -> None:
        self.path = path
        self.dll = ctypes.PyDLL(path)
        check_runtime_abi(path, self.dll)
        # A string comes back in one buffer that the next call overwrites, so reading one takes
        # the call and the copy together.
        self.lock = threading.RLock()
        # An export without error parameters, such as a getter, sets an error flag when it fails.
        # Each thread has its own flag, so each thread keeps the address of its own here.
        self._flags = threading.local()
        self.declare(_RUNTIME_SIGNATURES)
        self.release = self.dll.pybridge_release

    def declare(self, signatures: Mapping[str, tuple[list[Any], Any]]) -> None:
        for name, (argtypes, restype) in signatures.items():
            fn = getattr(self.dll, name)
            fn.argtypes = argtypes
            fn.restype = restype
            if name not in _NEVER_FAIL:
                fn.errcheck = self._errcheck

    def _errcheck(self, result: Any, fn: Any, args: Any) -> Any:
        """Raise the exception of a call that failed in Scala, which returned a zero value."""
        flag = getattr(self._flags, "flag", None)
        if flag is None:
            flag = self._flags.flag = self.dll.pybridge_error_flag()
        if flag[0]:
            raise BridgeError(self.error_message(self.dll.pybridge_take_error()))
        return result

    def fn(self, name: str) -> Any:
        return getattr(self.dll, name)

    def string(self, fn: Callable[..., Any], *args: Any) -> str | None:
        """Call a function that returns a string through the shared buffer."""
        n = c_size_t()
        with self.lock:
            ptr = fn(*args, byref(n))
            if ptr is None:
                return None
            return ctypes.string_at(ptr, n.value).decode("utf-8")

    def live_handles(self) -> int:
        """Returns the number of live handles, to check that nothing leaks."""
        return self.dll.pybridge_live_handles()

    # Errors

    def error_message(self, handle: int) -> str:
        try:
            return self.string(self.dll.pybridge_error_message, handle) or ""
        finally:
            self.release(handle)

    def check(self, code: c_int, error: c_int64, errors: Sequence[Any] = ()) -> None:
        """Raise the error that a constructor or function reported, if any.

        ``errors`` are the wrappers of the function's error classes and their exceptions, in the
        order of its ``errors``.
        """
        c = code.value
        if c == 0:
            return
        if c > 0:
            wrapper, exception = errors[c - 1]
            raise exception(wrapper._wrap(error.value))
        raise BridgeError(self.error_message(error.value))


def check_runtime_abi(path: str, dll: Any) -> None:
    """Refuse a library whose runtime exports differ from those this package expects."""
    try:
        fn = dll.pybridge_abi_version
    except AttributeError:
        version = None
    else:
        fn.argtypes = []
        fn.restype = c_int
        version = fn()
    if version != RUNTIME_ABI_VERSION:
        has = "is an older build, without a version" if version is None else f"has version {version}"
        raise ImportError(
            f"{path} {has} of the bridge runtime ABI, but this linkml_bridge expects version "
            f"{RUNTIME_ABI_VERSION}. Build the library and the Python package together."
        )


def check_fingerprint(lib: Library, symbol: str, expected: int, schema: str) -> None:
    """Refuse a library whose exports for ``schema`` are not the ones the module was generated for:
    calling them would pass the wrong arguments, or read the wrong results."""
    try:
        fn = getattr(lib.dll, symbol)
    except AttributeError:
        actual = None
    else:
        fn.argtypes = []
        fn.restype = c_int64
        actual = fn()
    if actual != expected:
        found = "no exports for it" if actual is None else f"exports with fingerprint {actual & (2**64 - 1):016x}"
        raise ImportError(
            f"{lib.path} has {found}, but the Python module of the `{schema}` schema was generated "
            f"for {expected & (2**64 - 1):016x}. Generate and build the library and the module "
            "together."
        )


_libraries: dict[str, Library] = {}


def load_library(env_var: str, default: str) -> Library:
    """Load the library from the path in ``env_var``, or else ``default``. Modules that load the
    same file share one ``Library``."""
    path = os.path.realpath(os.environ.get(env_var) or default)
    lib = _libraries.get(path)
    if lib is None:
        lib = _libraries[path] = Library(path)
    return lib


# Kinds of values in a list, so a LazySeq knows how to read and build them


class Kind:
    """How to read the values of a list from Scala, and how to send a Python list to it."""

    name = "any"
    bulk = False

    def read(self, lib: Library, h: int, i: int) -> Any:
        raise NotImplementedError

    def build(self, lib: Library, values: Any) -> int:
        """Returns a new handle for a Scala list of ``values``."""
        raise NotImplementedError

    def dump(self, value: Any) -> Any:
        return value


class _Str(Kind):
    name = "str"
    encode: Callable[[Any], str] | None = None
    decode: Callable[[str], Any] | None = None

    def read(self, lib: Library, h: int, i: int) -> Any:
        return lib.string(lib.dll.pybridge_seq_str, h, i)

    def build(self, lib: Library, values: Any) -> int:
        encoded = [str_arg(v) for v in values]
        n = len(encoded)
        ptrs = (c_char_p * n)(*encoded)
        lens = (c_size_t * n)(*(len(b) for b in encoded))
        return lib.dll.pybridge_seq_from_strs(ptrs, lens, n)


def _numeric_buffer(values: Any, fmt: str) -> tuple[Any, int]:
    """Returns ``values`` as a C buffer, and its length. A writable, contiguous buffer of format
    ``fmt``, such as a numpy array or an ``array.array``, is used as is. Anything else is first
    converted to an ``array.array``, in C. Scala copies the buffer during the call.
    """
    try:
        view = memoryview(values)
    except TypeError:
        view = None
    if view is not None and view.format == fmt and view.ndim == 1 and view.c_contiguous:
        n = len(view)
        if n == 0:
            return None, 0
        if not view.readonly:
            return (ctypes.c_char * view.nbytes).from_buffer(view), n
        return (ctypes.c_char * view.nbytes).from_buffer_copy(view), n
    converted = array.array(fmt, values)
    n = len(converted)
    if n == 0:
        return None, 0
    return (ctypes.c_char * (n * converted.itemsize)).from_buffer(converted), n


class _Int(Kind):
    name = "int"
    bulk = True

    def read(self, lib: Library, h: int, i: int) -> Any:
        return lib.dll.pybridge_seq_i64(h, i)

    def build(self, lib: Library, values: Any) -> int:
        buffer, n = _numeric_buffer(values, "q")
        return lib.dll.pybridge_seq_from_i64(buffer, n)


class _Float(Kind):
    name = "float"
    bulk = True

    def read(self, lib: Library, h: int, i: int) -> Any:
        return lib.dll.pybridge_seq_f64(h, i)

    def build(self, lib: Library, values: Any) -> int:
        buffer, n = _numeric_buffer(values, "d")
        return lib.dll.pybridge_seq_from_f64(buffer, n)


class _Bool(Kind):
    name = "bool"

    def read(self, lib: Library, h: int, i: int) -> Any:
        return lib.dll.pybridge_seq_bool(h, i) != 0

    def build(self, lib: Library, values: Any) -> int:
        data = bytes(1 if v else 0 for v in values)
        return lib.dll.pybridge_seq_from_bool(data, len(data))


STR: Kind = _Str()
INT: Kind = _Int()
FLOAT: Kind = _Float()
BOOL: Kind = _Bool()


# Values that cross as text, such as dates, decimals and unions of types


def iso_text(value: Any) -> str:
    """Returns the ISO 8601 text of a date, a time or a date and time, given as text or as a
    ``datetime`` value."""
    if isinstance(value, str):
        return value
    if isinstance(value, (datetime.date, datetime.time)):
        return value.isoformat()
    raise TypeError(f"expected a string, a date or a time, got {type(value).__name__}")


def decimal_text(value: Any) -> str:
    """Returns the text of a decimal, given as a ``Decimal``, an int, a float or text."""
    if isinstance(value, bool):
        raise TypeError("expected a number, got bool")
    if isinstance(value, (int, decimal.Decimal)):
        return str(value)
    if isinstance(value, float):
        return repr(value)
    if isinstance(value, str):
        try:
            return str(decimal.Decimal(value))
        except decimal.InvalidOperation:
            raise ValueError(f"{value!r} is not a number") from None
    raise TypeError(f"expected a number, got {type(value).__name__}")


def int_id_text(value: Any) -> str:
    """The identifier of an object whose identifier is an integer."""
    if isinstance(value, int) and not isinstance(value, bool):
        return str(value)
    if isinstance(value, str):
        try:
            return str(int(value))
        except ValueError:
            raise ValueError(f"{value!r} is not an integer") from None
    raise TypeError(f"expected an integer, got {type(value).__name__}")


def json_text(value: Any) -> str:
    return json.dumps(_dump(value), ensure_ascii=False, default=_json_default)


class TextKind(_Str):
    """Values that cross as strings, with ``encode`` and ``decode`` on the Python side."""

    def __init__(
        self, name: str, encode: Callable[[Any], str], decode: Callable[[str], Any] | None
    ) -> None:
        self.name = name
        self.encode = encode  # type: ignore[assignment]
        self.decode = decode  # type: ignore[assignment]

    def arg(self, value: Any, name: str = "value") -> bytes:
        return str_arg(self.encode(value), name)  # type: ignore[misc]

    def out(self, text: str | None) -> Any:
        if text is None or self.decode is None:
            return text
        return self.decode(text)

    def read(self, lib: Library, h: int, i: int) -> Any:
        return self.out(super().read(lib, h, i))

    def build(self, lib: Library, values: Any) -> int:
        return super().build(lib, [self.encode(v) for v in values])  # type: ignore[misc]


TEXT_ISO = TextKind("iso", iso_text, None)
TEXT_DECIMAL = TextKind("decimal", decimal_text, decimal.Decimal)
TEXT_INT_ID = TextKind("int_id", int_id_text, int)
TEXT_JSON = TextKind("json", json_text, json.loads)

#: By position, as ``PyText`` in the generator and the C extension number them.
TEXT_KINDS: tuple[_Str, ...] = (STR, TEXT_ISO, TEXT_DECIMAL, TEXT_INT_ID, TEXT_JSON)


class ObjKind(Kind):
    """Values of a class. ``wrap`` turns a handle into the Python object of the right class."""

    name = "obj"

    def __init__(self, cls: type[BridgeModel], wrap: Callable[[int], Any]) -> None:
        self.cls = cls
        self.wrap = wrap

    def read(self, lib: Library, h: int, i: int) -> Any:
        return self.wrap(lib.dll.pybridge_seq_obj(h, i))

    def build(self, lib: Library, values: Any) -> int:
        objects = [obj_arg(v, self.cls) for v in values]
        n = len(objects)
        handles = (c_int64 * n)(*(o._h for o in objects))
        return lib.dll.pybridge_seq_from_handles(handles, n)

    def dump(self, value: Any) -> Any:
        return value.model_dump()


class EnumKind(Kind):
    """Values of an enum, which cross as their position among the permissible values."""

    name = "enum"

    def __init__(self, cls: type[enum.Enum], read_fn: Any, build_fn: Any) -> None:
        self.cls = cls
        self.members = list(cls)
        self.read_fn = read_fn
        self.build_fn = build_fn

    def read(self, lib: Library, h: int, i: int) -> Any:
        return self.members[self.read_fn(h, i)]

    def build(self, lib: Library, values: Any) -> int:
        ordinals = [enum_arg(v, self.cls) for v in values]
        n = len(ordinals)
        return self.build_fn((c_int64 * n)(*ordinals), n)

    def dump(self, value: Any) -> Any:
        return value.value


class _Other(Kind):
    """Values the bridge cannot send yet, such as a type with no known base. Read as their Scala
    ``toString``."""

    name = "other"

    def read(self, lib: Library, h: int, i: int) -> Any:
        obj = lib.dll.pybridge_seq_obj(h, i)
        try:
            return lib.string(lib.dll.pybridge_to_string, obj)
        finally:
            lib.release(obj)

    def build(self, lib: Library, values: Any) -> int:
        raise TypeError("the bridge cannot send these values to Scala yet")


OTHER: Kind = _Other()


# Lazy views of Scala collections


_H = TypeVar("_H", bound="_Handle")


class _Handle:
    """Owns one handle, and releases it when garbage collected."""

    __slots__ = ("_lib", "_h", "__weakref__")

    _lib: Library
    _h: int

    def __del__(self) -> None:
        h = getattr(self, "_h", 0)
        if h:
            try:
                self._lib.release(h)
            except Exception:  # The library may be gone at interpreter shutdown
                pass

    # The Scala value is immutable, so a copy is the object itself. A copy that took the handle
    # along would release it a second time.

    def __copy__(self: _H) -> _H:
        return self

    def __deepcopy__(self: _H, memo: dict[int, Any]) -> _H:
        return self


_CHUNK = 65536


class LazySeq(_Handle, Sequence[Any]):
    """A Scala list, read one value at a time. ``list(seq)`` or ``seq.to_list()`` copies it.

    Numeric lists also have ``to_numpy()`` and ``to_array()``, and iterate in chunks, so reading
    all of one costs a few calls instead of one per value.
    """

    __slots__ = ("_kind", "_len")

    def __init__(self, lib: Library, h: int, kind: Kind) -> None:
        self._lib = lib
        self._h = h
        self._kind = kind
        self._len = lib.dll.pybridge_seq_len(h)

    @classmethod
    def build(cls, lib: Library, values: Any, kind: Kind) -> LazySeq:
        """Returns a Scala list of ``values``, or ``values`` itself if it already is one."""
        # A list of another library is copied: its handle means nothing to this one
        if isinstance(values, LazySeq) and getattr(values, "_lib", None) is lib:
            return values
        if isinstance(values, (str, bytes)):
            raise TypeError("expected a list, got a string")
        return cls(lib, kind.build(lib, values), kind)

    def __len__(self) -> int:
        return self._len

    def __getitem__(self, index: Any) -> Any:
        if isinstance(index, slice):
            return [self[i] for i in range(*index.indices(self._len))]
        index = operator.index(index)
        if index < 0:
            index += self._len
        if not 0 <= index < self._len:
            raise IndexError("list index out of range")
        return self._kind.read(self._lib, self._h, index)

    def __iter__(self) -> Iterator[Any]:
        if self._kind.bulk:
            for start in range(0, self._len, _CHUNK):
                yield from self._copy(start, min(_CHUNK, self._len - start))
        else:
            for i in range(self._len):
                yield self._kind.read(self._lib, self._h, i)

    def _copy(self, start: int, n: int) -> array.array:
        if self._kind is FLOAT:
            out = array.array("d", bytes(8 * n))
            if n:
                self._lib.dll.pybridge_seq_copy_f64(self._h, start, n, out.buffer_info()[0])
        else:
            out = array.array("q", bytes(8 * n))
            if n:
                self._lib.dll.pybridge_seq_copy_i64(self._h, start, n, out.buffer_info()[0])
        return out

    def to_array(self) -> array.array:
        """Copies the whole numeric list into an ``array.array``, in one call."""
        if not self._kind.bulk:
            raise TypeError("only lists of numbers can be copied in bulk")
        return self._copy(0, self._len)

    def to_numpy(self) -> Any:
        """Copies the whole numeric list into a numpy array, in one call."""
        import numpy as np

        if not self._kind.bulk:
            raise TypeError("only lists of numbers can be copied in bulk")
        dtype = np.float64 if self._kind is FLOAT else np.int64
        out = np.empty(self._len, dtype=dtype)
        if self._len:
            fn = (
                self._lib.dll.pybridge_seq_copy_f64
                if self._kind is FLOAT
                else self._lib.dll.pybridge_seq_copy_i64
            )
            fn(self._h, 0, self._len, out.ctypes.data)
        return out

    def to_list(self) -> list[Any]:
        if self._kind.bulk:
            return self._copy(0, self._len).tolist()
        return list(self)

    def __eq__(self, other: object) -> bool:
        if isinstance(other, LazySeq) and getattr(other, "_lib", None) is self._lib:
            return self._lib.dll.pybridge_equals(self._h, other._h) == 1
        if isinstance(other, Sequence) and not isinstance(other, (str, bytes)):
            return len(self) == len(other) and all(a == b for a, b in zip(self, other))
        return NotImplemented

    __hash__ = None  # type: ignore[assignment]

    def __repr__(self) -> str:
        return repr(self.to_list())


    def __reduce__(self) -> tuple[Any, ...]:
        return (list, (self.to_list(),))


class LazyMap(_Handle, Mapping[str, Any]):
    """A Scala map with string keys, for a slot inlined as a dict."""

    __slots__ = ("_kind", "_keys", "_values")

    def __init__(self, lib: Library, h: int, kind: Kind) -> None:
        self._lib = lib
        self._h = h
        self._kind = kind
        self._keys = LazySeq(lib, lib.dll.pybridge_map_keys(h), STR)
        self._values: LazySeq | None = None

    @classmethod
    def build(cls, lib: Library, values: Any, kind: Kind) -> LazyMap:
        if isinstance(values, LazyMap) and getattr(values, "_lib", None) is lib:
            return values
        # Keys and values from one list of items, so that they are as many
        items = list(values.items())
        keys = LazySeq.build(lib, [k for k, _ in items], STR)
        vals = LazySeq.build(lib, [v for _, v in items], kind)
        return cls(lib, lib.dll.pybridge_map_from(keys._h, vals._h), kind)

    def _vals(self) -> LazySeq:
        if self._values is None:
            self._values = LazySeq(self._lib, self._lib.dll.pybridge_map_values(self._h), self._kind)
        return self._values

    def __len__(self) -> int:
        return len(self._keys)

    def __iter__(self) -> Iterator[str]:
        return iter(self._keys)

    def __getitem__(self, key: str) -> Any:
        encoded = str_arg(key, "key")
        i = self._lib.dll.pybridge_map_index(self._h, encoded, len(encoded))
        if i < 0:
            raise KeyError(key)
        return self._vals()[i]

    def __repr__(self) -> str:
        return repr(dict(self.items()))

    def __reduce__(self) -> tuple[Any, ...]:
        return (dict, (dict(self.items()),))


# Arguments


def str_arg(value: Any, name: str = "value") -> bytes:
    if not isinstance(value, str):
        raise TypeError(f"{name}: expected a string, got {type(value).__name__}")
    # str.encode, not value.encode: a subclass may override encode()
    return str.encode(value, "utf-8")


_I64_MIN, _I64_MAX = -(2**63), 2**63 - 1


def int_arg(value: Any, name: str = "value") -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        try:
            value = operator.index(value)
        except TypeError:
            raise TypeError(f"{name}: expected an integer, got {type(value).__name__}") from None
    # ctypes would silently keep the low 64 bits
    if not _I64_MIN <= value <= _I64_MAX:
        raise OverflowError(f"{name}: {value} does not fit in 64 bits")
    return value


def float_arg(value: Any, name: str = "value") -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        try:
            return float(value)
        except (TypeError, ValueError):
            raise TypeError(f"{name}: expected a number, got {type(value).__name__}") from None
    return float(value)


def bool_arg(value: Any, name: str = "value") -> bool:
    if not isinstance(value, bool):
        raise TypeError(f"{name}: expected a boolean, got {type(value).__name__}")
    return value


E = TypeVar("E", bound=enum.Enum)


def enum_arg(value: Any, cls: type[enum.Enum]) -> int:
    """Returns the position of ``value`` among the permissible values of the enum."""
    member = value if isinstance(value, cls) else cls(value)
    return cls._ordinals[member]  # type: ignore[attr-defined]


def packed_args(name: str, types: Sequence[Any]) -> type:
    """Returns a ctypes Structure for the arguments of a packed constructor, one 8-byte word each.
    ``types`` are the ctypes types the arguments would have as parameters; a ``c_int`` takes a whole
    word too. An instance holds the packed arguments and keeps their strings alive."""
    fields = [(f"a{i}", c_int64 if t is c_int else t) for i, t in enumerate(types)]
    return type(name, (ctypes.Structure,), {"_fields_": fields or [("a0", c_int64)]})


def same_class(value: Any, cls: type) -> bool:
    """Returns True if ``value`` is of a class with the module and name of ``cls``, such as one made before
    ``importlib.reload()`` of its module. The caller checks that it comes from the same library."""
    key = (cls.__module__, cls.__qualname__)
    return any((c.__module__, c.__qualname__) == key for c in type(value).__mro__)


def obj_arg(value: Any, cls: type[BridgeModel]) -> BridgeModel:
    """Returns ``value`` if it is a ``cls``, or else a ``cls`` built from a mapping of its fields."""
    if isinstance(value, cls):
        return value
    # An object of the same library, of the class before a reload: Scala checks its class
    if isinstance(value, BridgeModel) and value._lib is cls._lib and same_class(value, cls):
        return value
    if isinstance(value, Mapping):
        return cls.model_validate(value)
    raise TypeError(f"expected {cls.__name__} or a mapping, got {type(value).__name__}")


def unsendable(value: Any, name: str) -> None:
    """Check an argument that the bridge cannot send to Scala: only leaving it out, ``None`` or an
    empty list or map is allowed, as ``model_dump()`` gives for a field without a value."""
    if value is UNSET or value is None:
        return
    if isinstance(value, (Sequence, Mapping)) and not isinstance(value, str) and len(value) == 0:
        return
    raise TypeError(f"the bridge cannot send `{name}` to Scala yet")


def state(value: Any) -> int:
    if value is UNSET:
        return STATE_UNSET
    if value is None:
        return STATE_NONE
    return STATE_VALUE


def number_enum(cls: type[E]) -> type[E]:
    """Record the position of each member, for ``enum_arg``."""
    cls._ordinals = {m: i for i, m in enumerate(cls)}  # type: ignore[attr-defined]
    return cls


# Models


class FieldInfo:
    """What the bridge knows about a field, in the spirit of pydantic's ``FieldInfo``."""

    __slots__ = ("name", "annotation", "required", "description", "kind")

    def __init__(
        self, name: str, annotation: str, required: bool, description: str | None, kind: Kind
    ) -> None:
        self.name = name
        self.annotation = annotation
        self.required = required
        self.description = description
        self.kind = kind

    def __repr__(self) -> str:
        return f"FieldInfo(annotation={self.annotation}, required={self.required})"


def _dump(value: Any, exclude_none: bool = False) -> Any:
    """Converts a value read from a model to plain Python: objects to dicts, enums to their values."""
    if isinstance(value, ModelMixin):
        return value.model_dump(exclude_none=exclude_none)
    if isinstance(value, enum.Enum):
        return value.value
    if isinstance(value, (str, bytes)) or value is None:
        return value
    if isinstance(value, Mapping):
        return {k: _dump(v, exclude_none) for k, v in value.items()}
    if isinstance(value, Sequence):
        return [_dump(v, exclude_none) for v in value]
    return value


def _json_default(value: Any) -> Any:
    """Converts a Decimal to an int or a float, for JSON."""
    if isinstance(value, decimal.Decimal):
        return int(value) if value == value.to_integral_value() else float(value)
    raise TypeError(f"{type(value).__name__} is not JSON serializable")


Model = TypeVar("Model", bound="ModelMixin")


class ModelMixin:
    """Adds the methods of a frozen pydantic model to a bridged class: ``model_fields``,
    ``model_dump()``, ``model_dump_json()``, ``model_validate()``, ``model_validate_json()`` and
    ``model_copy(update=...)``. Both backends use it: ``BridgeModel`` for ctypes, and the classes
    of a generated C extension. It holds nothing itself.
    """

    __slots__ = ()

    model_fields: ClassVar[dict[str, FieldInfo]] = {}

    #: The type designator: the field, the class that each of its values refers to, and whether the
    #: field is required. ``model_validate`` builds the class that the value refers to.
    _designator: ClassVar[tuple[str, dict[str, type], bool] | None] = None

    def __setattr__(self, name: str, value: Any) -> None:
        raise TypeError(f"{type(self).__name__} is frozen, use model_copy(update=...)")

    @classmethod
    def model_validate(cls: type[Model], data: Any) -> Model:
        if isinstance(data, cls):
            return data
        if not isinstance(data, Mapping):
            raise TypeError(f"expected a mapping for {cls.__name__}")
        designator = cls._designator
        if designator is not None:
            field, members, required = designator
            value = data.get(field)
            if value is None:
                if required:
                    raise ValueError(f"{cls.__name__}: the type designator `{field}` is missing")
            else:
                key = value.value if isinstance(value, enum.Enum) else value
                target = members.get(key) if isinstance(key, str) else None
                if target is None:
                    raise ValueError(
                        f"{cls.__name__}: {value!r} is not the type designator of {cls.__name__} "
                        f"or a subclass, which are {', '.join(map(repr, members))}"
                    )
                if target is not cls:
                    return target(**data)  # type: ignore[return-value]
        return cls(**data)

    @classmethod
    def model_validate_json(cls: type[Model], text: str | bytes) -> Model:
        return cls.model_validate(json.loads(text))

    def model_dump(self, exclude_none: bool = False) -> dict[str, Any]:
        """Returns the whole object as plain Python values, reading every field from Scala."""
        out: dict[str, Any] = {}
        for name in self.model_fields:
            value = _dump(getattr(self, name), exclude_none)
            if exclude_none and value is None:
                continue
            out[name] = value
        return out

    def model_dump_json(self, exclude_none: bool = False, indent: int | None = None) -> str:
        return json.dumps(
            self.model_dump(exclude_none=exclude_none), indent=indent, default=_json_default
        )

    def model_copy(self: Model, update: Mapping[str, Any] | None = None) -> Model:
        """Returns a new Scala object with the fields in ``update`` changed. The other fields are
        passed as handles, so only the handles are read from Scala."""
        fields = {name: getattr(self, name) for name in self.model_fields}
        fields.update(update or {})
        return type(self)(**fields)

    def __repr__(self) -> str:
        fields = ", ".join(f"{name}={getattr(self, name)!r}" for name in self.model_fields)
        return f"{type(self).__name__}({fields})"

    # The objects are immutable, so a copy is the object itself. Pickling sends the data.

    def __copy__(self: Model) -> Model:
        return self

    def __deepcopy__(self: Model, memo: dict[int, Any]) -> Model:
        return self

    def __reduce__(self) -> tuple[Any, ...]:
        return (_rebuild, (type(self), self.model_dump()))


def _rebuild(cls: type[Model], data: dict[str, Any]) -> Model:
    return cls.model_validate(data)


class BridgeModel(_Handle, ModelMixin):
    """A frozen Python view of a Scala object, through ctypes. Reading a field calls into Scala.
    Equality and hashing are those of the Scala case class.
    """

    __slots__ = ()

    _lib: ClassVar[Library]  # type: ignore[misc]

    @classmethod
    def _wrap(cls: type[Model], h: int) -> Model:
        obj = object.__new__(cls)
        object.__setattr__(obj, "_h", h)
        return obj

    def _set_handle(self, h: int) -> None:
        if getattr(self, "_h", 0):
            self._lib.release(h)
            raise TypeError(f"{type(self).__name__} is frozen, use model_copy(update=...)")
        object.__setattr__(self, "_h", h)

    def __eq__(self, other: object) -> bool:
        # An object of another library: its handle means nothing to this one
        if not isinstance(other, BridgeModel) or other._lib is not self._lib:
            return NotImplemented
        return self._lib.dll.pybridge_equals(self._h, other._h) == 1

    def __hash__(self) -> int:
        return self._lib.dll.pybridge_hash(self._h)

    def __repr__(self) -> str:
        fields = ", ".join(f"{name}={getattr(self, name)!r}" for name in self.model_fields)
        return f"{type(self).__name__}({fields})"

    def scala_string(self) -> str | None:
        """Returns the ``toString`` of the Scala object."""
        return self._lib.string(self._lib.dll.pybridge_to_string, self._h)


# The C extension backend: Python sides of the types in pybridge_cext.h


class SeqMixin(Sequence[Any]):
    """Mixed into the list type of a generated C extension, which reads the values itself."""

    __slots__ = ()

    _h: int
    _bulk: str | None

    def _copy_into(self, target: Any, start: int, n: int) -> None:
        raise NotImplementedError

    def to_list(self) -> list[Any]:
        raise NotImplementedError

    def to_array(self) -> array.array:
        """Copies the whole numeric list into an ``array.array``, in one call."""
        if self._bulk is None:
            raise TypeError("only lists of numbers can be copied in bulk")
        n = len(self)
        out = array.array("d" if self._bulk == "f64" else "q", bytes(8 * n))
        if n:
            self._copy_into(out, 0, n)
        return out

    def to_numpy(self) -> Any:
        """Copies the whole numeric list into a numpy array, in one call."""
        import numpy as np

        if self._bulk is None:
            raise TypeError("only lists of numbers can be copied in bulk")
        n = len(self)
        out = np.empty(n, dtype=np.float64 if self._bulk == "f64" else np.int64)
        if n:
            self._copy_into(out, 0, n)
        return out

    def __eq__(self, other: object) -> bool:
        if isinstance(other, Sequence) and not isinstance(other, (str, bytes)):
            return len(self) == len(other) and all(a == b for a, b in zip(self, other))
        return NotImplemented

    __hash__ = None  # type: ignore[assignment]

    def __repr__(self) -> str:
        return repr(self.to_list())

    # Immutable, so a copy is the list itself. Pickling sends a plain list.

    def __copy__(self) -> Any:
        return self

    def __deepcopy__(self, memo: dict[int, Any]) -> Any:
        return self

    def __reduce__(self) -> tuple[Any, ...]:
        return (list, (self.to_list(),))


class MapMixin(Mapping[str, Any]):
    """Mixed into the map type of a generated C extension."""

    __slots__ = ()

    def __repr__(self) -> str:
        return repr(dict(self.items()))

    def __copy__(self) -> Any:
        return self

    def __deepcopy__(self, memo: dict[int, Any]) -> Any:
        return self

    def __reduce__(self) -> tuple[Any, ...]:
        return (dict, (dict(self.items()),))


def register_cext(seq_class: type, map_class: type) -> None:
    """Registers the list and map types of a C extension as virtual subclasses of ``LazySeq`` and
    ``LazyMap``."""
    LazySeq.register(seq_class)
    LazyMap.register(map_class)


class CextLibrary:
    """The parts of ``Library`` that tests and tools use, for a module built on a C extension."""

    def __init__(self, module: Any) -> None:
        self._module = module

    def live_handles(self) -> int:
        return self._module.live_handles()


