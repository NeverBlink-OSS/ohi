"""Attempts to crash the bridge, which is native code: each one must end in a Python exception or a
normal result, never in a segfault, an abort or a hang.

Each case runs in its own Python process, so that a crash fails only that case. The cases came from
trying to break the bridge on purpose; every one of them crashed or hung one of the backends once.
"""

import importlib.util
import os
import subprocess
import sys
import textwrap

import pytest

CEXT = importlib.util.find_spec("_library_cext") is not None

PRELUDE = """
import array, copy, gc, pickle, sys, threading
import library_bridge as lb
import types_bridge as tb

def live():
    gc.collect()
    mod = sys.modules.get("_library_cext")
    return mod.live_handles() if mod else lb._lib.live_handles()

# Whether a copy owns the handle too: releasing both would free a slot another object took
def shared_handle(make_copy, owner):
    c = make_copy(owner); del owner; gc.collect()
    a = lb.Author(name="victim")
    del c; gc.collect()
    b = lb.Author(name="intruder")
    return a.name != "victim"

def book(i=1):
    return lb.Book(isbn=str(i), title="t", authors=[lb.Author(name="a", born=1)], tags=["x"])

def lib():
    return lb.Library(name="L", books=[book(1), book(2)])

def deep(n, field="children"):
    node = tb.Tree(id="n0")
    for i in range(1, n):
        node = tb.Tree(id=f"n{i}", **{field: [node] if field == "children" else {f"n{i - 1}": node}})
    return node

def attack():
"""

EPILOGUE = """
try:
    attack()
except BaseException as e:
    print("raised", type(e).__name__, flush=True)
"""


def run(code: str, prelude: bool = True, env: dict[str, str] | None = None) -> str:
    """Run `code` as the body of attack(), and return what it printed. Without `prelude`, nothing
    is imported first."""
    script = (
        (PRELUDE if prelude else "import sys\ndef attack():\n")
        + textwrap.indent(textwrap.dedent(code).strip(), "    ")
        + "\n"
        + EPILOGUE
    )
    try:
        done = subprocess.run(
            [sys.executable, "-c", script],
            capture_output=True,
            text=True,
            timeout=60,
            env=env or os.environ,
        )
    except subprocess.TimeoutExpired:
        pytest.fail("the process hung")
    if done.returncode < 0:
        pytest.fail(f"the process died of signal {-done.returncode}:\n{done.stderr[-2000:]}")
    assert done.returncode == 0, done.stderr[-2000:]
    return done.stdout.strip()


def raises(*names: str):
    return lambda out: out.startswith("raised ") and out.split()[1] in names


def prints(text: str):
    return lambda out: out == text


# Each case: the code, and what it must print (its result, or the exception it raises)
CASES = {
    # Objects that were made without __init__, so have no Scala value
    "new_without_init_read": ("print(lb.Book.__new__(lb.Book).title)", raises("BridgeError", "AttributeError")),
    "new_without_init_hash": ("print(hash(lb.Book.__new__(lb.Book)))", raises("BridgeError", "AttributeError")),
    "new_without_init_eq": ("print(lb.Book.__new__(lb.Book) == book())", raises("BridgeError", "AttributeError")),
    "new_without_init_repr": ("print(repr(lb.Book.__new__(lb.Book)))", raises("BridgeError", "AttributeError")),
    "new_without_init_as_arg": (
        "print(lb.Library(name='x', books=[lb.Book.__new__(lb.Book)]).books[0].title)",
        raises("BridgeError", "AttributeError"),
    ),
    # Copies share the immutable object; pickling sends the data
    "copy": ("b = book(); print(copy.copy(b) is b, copy.deepcopy(b) is b)", prints("True True")),
    "pickle": ("b = book(); c = pickle.loads(pickle.dumps(b)); print(c == b, c.authors[0].name)", prints("True a")),
    "reinit": ("b = book(); b.__init__(isbn='9', title='changed')", raises("TypeError")),
    # A handle of the wrong class
    "class_swap": ("b = book(); object.__setattr__(b, '__class__', lb.Author); print(b.name)", raises("BridgeError", "TypeError")),
    "seq_of_wrong_class": ("print(lb.Book(isbn='1', title='t', authors=lib().books).authors[0].name)", raises("BridgeError")),
    "seq_of_wrong_kind": (
        "m = tb.Multivalued(string_value=['a']); print(list(tb.Multivalued(integer_value=m.string_value).integer_value))",
        raises("BridgeError"),
    ),
    # Python code that changes a list while the bridge converts it
    "list_cleared_by_index": (
        """
        lst = []
        class Evil:
            def __index__(self):
                lst.clear(); gc.collect(); return 1
        lst.extend([Evil()] + [10**6 + i for i in range(2000)])
        print(len(tb.Multivalued(integer_value=lst).integer_value))
        """,
        lambda out: out in ("2001", "raised IndexError"),
    ),
    "list_cleared_by_text_encode": (
        """
        lst = []
        import datetime
        class Evil(datetime.date):
            def isoformat(self):
                lst.clear(); gc.collect(); return "2020-01-01"
        lst.extend([Evil(2020, 1, 1)] + ["2020-01-0" + str(1 + i % 9) for i in range(1000)])
        print(len(tb.Multivalued(date_value=lst).date_value))
        """,
        # ctypes reads the list as it is cleared, as a Python loop would; the C extension copies it
        lambda out: out in ("1", "1001"),
    ),
    "list_cleared_by_model_validate": (
        """
        lst = []
        class EvilDict(dict):
            def keys(self):
                lst.clear(); gc.collect(); return super().keys()
        lst.extend([lb.Author(name=str(i)) for i in range(500)] + [EvilDict(name="e")] + [lb.Author(name="z")] * 500)
        print(len(lb.Book(isbn="1", title="t", authors=lst).authors))
        """,
        prints("1001"),
    ),
    "map_items_disagree": (
        """
        class Odd(dict):
            def keys(self):
                return ["a", "b", "c"]
        print(len(tb.Tree(id="r", named=Odd(a=tb.Tree(id="a"))).named))
        """,
        prints("1"),
    ),
    # Bulk copies into memory that Python owns
    "copy_into_address": ("tb.Multivalued(double_value=[1.0]).double_value._copy_into(0, 0, 1)", raises("TypeError", "AttributeError")),
    "copy_into_small_buffer": (
        "tb.Multivalued(double_value=[1.0] * 100000).double_value._copy_into(array.array('d', [0.0]), 0, 100000)",
        raises("ValueError", "AttributeError"),
    ),
    "copy_into_readonly": (
        "tb.Multivalued(double_value=[1.0] * 10).double_value._copy_into(bytes(80), 0, 10)",
        raises("BufferError", "TypeError", "AttributeError"),
    ),
    "copy_into_out_of_range": (
        "tb.Multivalued(double_value=[1.0] * 10).double_value._copy_into(array.array('d', [0.0] * 10), 5, 2**62)",
        raises("IndexError", "AttributeError"),
    ),
    "to_numpy": (
        "m = tb.Multivalued(double_value=[1.5] * 10, integer_value=list(range(10))); print(m.double_value.to_array()[0], m.integer_value.to_array()[-1])",
        prints("1.5 9"),
    ),
    # Numbers that don't fit
    "int_overflow_32": ("print(lb.Author(name='a', born=2**40).born)", raises("BridgeError", "OverflowError")),
    "int_overflow_64": ("print(lb.Author(name='a', born=2**64).born)", raises("BridgeError", "OverflowError")),
    # Strings
    "lone_surrogate": ("print(lb.Author(name='\\ud800').name)", raises("UnicodeEncodeError")),
    "nul_in_string": ("print(repr(lb.Author(name='a\\x00b').name))", prints("'a\\x00b'")),
    "big_string": ("print(len(lb.Author(name='x' * 50_000_000).name))", prints("50000000")),
    # Values nested deeper than the Scala stack allows to recurse
    "deep_build_and_release": ("t = deep(20000); print(t.id); del t; gc.collect()", prints("n19999")),
    "deep_hash": ("print(hash(deep(5000)))", raises("BridgeError")),
    "deep_eq": ("print(deep(5000) == deep(5000))", raises("BridgeError")),
    "deep_scala_string": ("print(deep(5000).scala_string())", raises("BridgeError")),
    "deep_dict_hash": ("print(hash(deep(5000, 'named')))", raises("BridgeError")),
    "shallow_enough_hash": ("t = deep(400); print(hash(t) == hash(deep(400)), t == deep(400))", prints("True True")),
    # Copies of lists and maps, which own a handle too
    "copy_seq": ("print(shared_handle(copy.copy, lib().books), shared_handle(copy.deepcopy, lib().books))", prints("False False")),
    "copy_map": ("print(shared_handle(copy.copy, deep(3, 'named').named))", prints("False")),
    "pickle_seq_and_map": (
        "s = pickle.loads(pickle.dumps(lib().books)); m = pickle.loads(pickle.dumps(deep(3, 'named').named)); print(type(s).__name__, s[1].isbn, type(m).__name__, list(m))",
        prints("list 2 dict ['n1']"),
    ),
    # A handle kept after its release no longer reaches the value that took its slot
    "stale_handle": (
        """
        import linkml_bridge, os
        a = lb.Author(name="a"); h = a._h; del a; gc.collect()
        b = lb.Author(name="b")
        # The library through ctypes, also on the C extension backend, to pass it the stale handle
        dll = linkml_bridge.load_library(
            "LIBRARY_BRIDGE_LIB", os.path.join(os.path.dirname(lb.__file__), "libpybridge_examples.so")
        ).dll
        try:
            dll.pybridge_hash(h); refused = False
        except linkml_bridge.BridgeError:
            refused = True
        print(b._h != h, b._h & 0xFFFFFFFF == h & 0xFFFFFFFF, refused)
        """,
        prints("True True True"),
    ),
    "index_with_dunder_index": (
        """
        class I:
            def __index__(self): gc.collect(); return 1
        print(lib().books[I()].isbn, lib().books[-1].isbn)
        """,
        prints("2 2"),
    ),
    "str_subclass_sends_its_text": (
        """
        class S(str):
            def encode(self, *a): return b"evil"
        print(lb.Author(name=S("good")).name)
        """,
        prints("good"),
    ),
    # Errors on the way in must not keep the values built so far
    "no_leak_on_errors": (
        """
        base = live(); l = lib()
        for _ in range(100):
            for f in (
                lambda: lb.Library(name="L", books=[book(1), book(2), {"isbn": 3}]),
                lambda: lb.Book(isbn="1", title="t", authors=[lb.Author(name="a")] * 5, pages="x"),
                lambda: lb.find_book(isbn="nope", library=l),
                lambda: tb.Multivalued(decimal_value=["1", "x"]),
            ):
                try: f()
                except Exception: pass
        del l, f; print(live() - base)
        """,
        prints("0"),
    ),
    "deep_dict_validate": (
        """
        d = {"id": "n0"}
        for i in range(1, 50000): d = {"id": f"n{i}", "children": [d]}
        tb.Tree.model_validate(d)
        """,
        raises("RecursionError"),
    ),
    # Lifetimes
    "seq_outlives_owner": ("s = lib().books; gc.collect(); print(s[1].title)", prints("t")),
    "map_outlives_owner": ("m = deep(3, 'named').named; gc.collect(); print(list(m), m['n1'].id)", prints("['n1'] n1")),
    "many_objects": ("xs = [lb.Author(name=str(i)) for i in range(300_000)]; print(xs[-1].name)", prints("299999")),
    "threads": (
        """
        errors = []
        def work():
            try:
                for i in range(2000):
                    b = book(i)
                    assert b.isbn == str(i) and b.authors[0].name == "a"
            except Exception as e:
                errors.append(e)
        ts = [threading.Thread(target=work) for _ in range(8)]
        for t in ts: t.start()
        for t in ts: t.join()
        print(errors)
        """,
        prints("[]"),
    ),
    # Calls that fail on some threads while calls on other threads succeed: each thread must get
    # its own error, and only its own
    "threads_with_failing_calls": (
        """
        import linkml_bridge
        broken = lb.Book.__new__(lb.Book)
        if not hasattr(broken, "_h"):
            object.__setattr__(broken, "_h", 0)  # ctypes: a handle that Scala refuses
        good = book(7)
        wrong = []
        def failing():
            for _ in range(3000):
                try:
                    wrong.append(f"no error: {broken.pages!r}")
                except linkml_bridge.BridgeError as e:
                    if "handle 0" not in str(e):
                        wrong.append(f"another error: {e}")
        def working():
            for _ in range(3000):
                try:
                    if good.isbn != "7" or len(good.authors) != 1 or good.pages is not None:
                        wrong.append("a wrong value")
                except Exception as e:
                    wrong.append(f"an error: {e!r}")
        ts = [threading.Thread(target=f) for f in (failing, working) * 4]
        for t in ts: t.start()
        for t in ts: t.join()
        print(wrong[:3])
        """,
        prints("[]"),
    ),
}


@pytest.mark.parametrize("name", list(CASES))
def test_does_not_crash(name):
    code, expected = CASES[name]
    out = run(code)
    assert expected(out), out


@pytest.mark.skipif(not CEXT, reason="the managed scope is only in the C extension")
def test_scope_held_by_another_thread():
    out = run(
        """
        mod = sys.modules["_library_cext"]
        before = mod.live_handles()
        a = lb.Author(name="a")
        box = [lb.Author(name="a") for _ in range(10)]
        mod.enter_scope()
        seen = []
        def other():
            for f in (lambda: a.name, mod.enter_scope, mod.leave_scope, box.clear):
                try:
                    f(); seen.append("ok")
                except RuntimeError:
                    seen.append("RuntimeError")
        t = threading.Thread(target=other); t.start(); t.join(10)
        mod.leave_scope()
        del a
        print(t.is_alive(), seen, lb.Author(name="b").name, mod.live_handles() - before)
        """
    )
    # Dropping the objects on the other thread defers their release to leave_scope()
    assert out == "False ['RuntimeError', 'RuntimeError', 'RuntimeError', 'ok'] b 0", out


@pytest.mark.skipif(not CEXT, reason="the managed scope is only in the C extension")
def test_scope_held_by_a_thread_of_another_module():
    # Every extension of one library shares its runtime, and so the scope
    out = run(
        """
        mod = sys.modules["_library_cext"]
        m = tb.Multivalued(string_value=["x"])
        mod.enter_scope(); out = []
        def other():
            try: out.append(m.string_value[0])
            except RuntimeError: out.append("RuntimeError")
        t = threading.Thread(target=other); t.start(); t.join(10)
        mod.leave_scope(); print(t.is_alive(), out)
        """
    )
    assert out == "False ['RuntimeError']", out


@pytest.mark.skipif(not CEXT, reason="the managed scope is only in the C extension")
def test_thread_ends_holding_the_scope():
    # Scala Native aborts when a thread ends inside a managed scope, so the scope is left then
    out = run(
        """
        mod = sys.modules["_library_cext"]
        for i in range(20):
            t = threading.Thread(target=lambda: (mod.enter_scope(), lb.Author(name="x").name)); t.start(); t.join()
        mod.enter_scope()
        print(lb.Author(name="main").name, live())
        """
    )
    assert out == "main 0", out


def test_reload_accepts_objects_made_before():
    out = run(
        """
        import importlib
        old = book(); old_author = lb.Author(name="x")
        importlib.reload(lb)
        new = book()
        library = lb.Library(name="L", books=[old, new])
        print(library.books[0] == old, old == new, isinstance(library.books[0], lb.Book))
        print(lb.count_pages(library=lb.Library(name="L", books=[old, {"isbn": "2", "title": "t", "pages": 5}])))
        try:
            lb.Library(name="L", books=[old_author])
        except TypeError:
            print("TypeError")
        """
    )
    assert out.splitlines() == ["True True True", "5", "TypeError"], out


def test_library_of_another_runtime_version():
    # A library whose pybridge_* exports differ is refused on loading, before any call
    out = run(
        """
        import linkml_bridge
        linkml_bridge.RUNTIME_ABI_VERSION = 99
        import library_bridge
        """,
        prelude=False,
    )
    assert out == "raised ImportError", out


@pytest.mark.skipif(CEXT, reason="the C extension's fingerprint is compiled in (checked by hand)")
def test_library_of_another_schema_version(tmp_path):
    # The module of a schema refuses a library built from another version of it
    import library_bridge

    source = open(library_bridge.__file__).read()
    stale = "".join(
        line.replace(line.split(", ")[2], "12345") if line.startswith("_b.check_fingerprint(") else line
        for line in source.splitlines(keepends=True)
    )
    assert stale != source
    (tmp_path / "library_bridge.py").write_text(stale)
    package = os.path.dirname(library_bridge.__file__)
    env = dict(
        os.environ,
        PYTHONPATH=os.pathsep.join([str(tmp_path), package]),
        LIBRARY_BRIDGE_LIB=os.path.join(package, "libpybridge_examples.so"),
    )
    out = run("import library_bridge", prelude=False, env=env)
    assert out == "raised ImportError", out
