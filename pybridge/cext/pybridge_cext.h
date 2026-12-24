/* The part of a generated CPython extension that does not depend on the schema. Every extension
 * that PyBridgeGenerator emits includes it once.
 *
 *   - Model: the base of the generated classes. It holds the handle of a Scala object and releases
 *     it when freed. Equality and hashing are those of the Scala object.
 *   - Seq and Map: lazy views of a Scala list or map, by element kind.
 *   - Argument conversion, including lists from numpy arrays and array.array through the buffer
 *     protocol.
 *   - Errors: a function's declared errors become their exception classes, anything else a
 *     BridgeError.
 *
 * Python subclasses these types (see linkml_bridge) and registers the subclasses with `_setup`,
 * so that the objects made here are of those classes.
 *
 * The GIL is held during every call, so the buffer that strings come back in is read before any
 * other call can overwrite it.
 */
#ifndef PYBRIDGE_CEXT_H
#define PYBRIDGE_CEXT_H

#define PY_SSIZE_T_CLEAN
#include <Python.h>
#include <stdint.h>
#include <string.h>

/* The exports of Bridge.scala */
extern void pybridge_release(int64_t h);
extern int64_t pybridge_live_handles(void);
extern int64_t pybridge_seq_len(int64_t h);
extern int64_t pybridge_seq_obj(int64_t h, int64_t i);
extern int64_t pybridge_seq_i64(int64_t h, int64_t i);
extern double pybridge_seq_f64(int64_t h, int64_t i);
extern int32_t pybridge_seq_bool(int64_t h, int64_t i);
extern const char *pybridge_seq_str(int64_t h, int64_t i, size_t *len);
extern void pybridge_seq_copy_f64(int64_t h, int64_t start, int64_t n, double *out);
extern void pybridge_seq_copy_i64(int64_t h, int64_t start, int64_t n, int64_t *out);
extern int64_t pybridge_seq_from_f64(const double *values, int64_t n);
extern int64_t pybridge_seq_from_i64(const int64_t *values, int64_t n);
extern int64_t pybridge_seq_from_bool(const int8_t *values, int64_t n);
extern int64_t pybridge_seq_from_handles(const int64_t *handles, int64_t n);
extern int64_t pybridge_seq_from_strs(const char *const *ptrs, const size_t *lens, int64_t n);
extern int64_t pybridge_map_from(int64_t keys, int64_t values);
extern int64_t pybridge_map_keys(int64_t h);
extern int64_t pybridge_map_values(int64_t h);
extern int64_t pybridge_map_index(int64_t h, const char *key, size_t len);
extern int32_t pybridge_equals(int64_t a, int64_t b);
extern int64_t pybridge_hash(int64_t h);
extern const char *pybridge_to_string(int64_t h, size_t *len);
extern const char *pybridge_error_message(int64_t h, size_t *len);
/* One argument of a constructor that takes them packed, for a class with many fields. */
typedef union {
    int64_t i;
    double d;
    size_t z;
    const char *p;
} PbWord;
_Static_assert(sizeof(PbWord) == 8, "a packed argument is 8 bytes");

/* The version of the runtime exports (pybridge_*) that this header expects: AbiVersion in
 * Bridge.scala, and RUNTIME_ABI_VERSION in linkml_bridge. */
#define PB_RUNTIME_ABI_VERSION 1
extern int32_t pybridge_abi_version(void);
extern int32_t *pybridge_error_flag(void);
extern int64_t pybridge_take_error(void);
typedef struct {
    uintptr_t scope;
    unsigned long thread;
    int64_t *deferred;
    int64_t deferred_len, deferred_cap;
} PybridgeScopeState;
extern PybridgeScopeState *pybridge_scope_state(void);
extern uintptr_t pybridge_enter_managed(void);
extern void pybridge_leave_managed(uintptr_t scope);

/* State set by _setup */

static PyTypeObject *pb_seq_class;  /* the Python subclass of Seq */
static PyTypeObject *pb_map_class;  /* the Python subclass of Map */
static PyObject *pb_bridge_error;   /* linkml_bridge.BridgeError */
static PyObject *pb_unset;          /* linkml_bridge.UNSET, the same as leaving an argument out */

/* Strings */

static PyObject *pb_str(const char *ptr, size_t len) {
    if (ptr == NULL)
        Py_RETURN_NONE;
    return PyUnicode_DecodeUTF8(ptr, (Py_ssize_t)len, NULL);
}

/* The managed scope of enter_scope(), and the thread that holds it, in the library, shared by
 * every extension that links it. While one thread holds the scope, a call into Scala from another
 * thread waits forever, and holds the GIL while it waits, so the holder can never leave the scope.
 *
 * So the scope is checked right before every call into Scala, with no Python API call in between:
 * Python code (a finalizer, an __index__, an allocation that runs the GC) can switch threads, and
 * another thread can enter the scope meanwhile. */
static PybridgeScopeState *pb_ss;

#define PB_SCOPE_BLOCKED() (pb_ss->scope != 0 && PyThread_get_thread_ident() != pb_ss->thread)

static void pb_scope_error(void) {
    PyErr_SetString(PyExc_RuntimeError,
                    "another thread holds the bridge's scope (enter_scope()): a call from this "
                    "thread would wait for it forever");
}

/* Fail with NULL or -1 when another thread holds the scope */
#define PB_SCOPE_CHECK(fail)       \
    do {                           \
        if (PB_SCOPE_BLOCKED()) {  \
            pb_scope_error();      \
            return fail;           \
        }                          \
    } while (0)

/* Raises RuntimeError and returns 1 if another thread holds the scope, or else returns 0. */
static int pb_scope_refuse(void) {
    if (!PB_SCOPE_BLOCKED())
        return 0;
    pb_scope_error();
    return 1;
}

/* Release `h` now, or, when another thread holds the scope, when it leaves it. */
static void pb_release_from_any_thread(int64_t h) {
    if (!PB_SCOPE_BLOCKED()) {
        pybridge_release(h);
        return;
    }
    if (pb_ss->deferred_len == pb_ss->deferred_cap) {
        int64_t cap = pb_ss->deferred_cap == 0 ? 64 : pb_ss->deferred_cap * 2;
        int64_t *grown = realloc(pb_ss->deferred, (size_t)cap * sizeof(int64_t));
        if (grown == NULL)
            return; /* Leak the value rather than wait forever */
        pb_ss->deferred = grown;
        pb_ss->deferred_cap = cap;
    }
    pb_ss->deferred[pb_ss->deferred_len++] = h;
}

/* Gets the scope state of the library. Raises RuntimeError and returns -1 while another thread
 * holds the scope. A module's PyInit calls it before any call into Scala. */
static int pb_init_scope(void) {
    pb_ss = pybridge_scope_state();
    return pb_scope_refuse() ? -1 : 0;
}

/* Errors */

static int pb_not_set_up(void) {
    PyErr_SetString(PyExc_RuntimeError, "the bridge module has not been set up");
    return -1;
}

/* A declared error of a function: how to wrap its value, and the exception class to raise. */
typedef struct {
    PyObject *(*wrap)(int64_t h);
    PyObject **exception;
} PbError;

/* Raise what a constructor or function reported: `code` is 0 for success, the position of a
 * declared error counted from 1, or -1 for any other exception, whose message is raised as a
 * BridgeError. */
static int pb_check(int32_t code, int64_t error, const PbError *errors, int count) {
    if (code == 0)
        return 0;
    if (code > 0 && code <= count) {
        PyObject *exception = *errors[code - 1].exception;
        PyObject *value = errors[code - 1].wrap(error);
        if (value == NULL)
            return -1;
        if (exception == NULL) {
            Py_DECREF(value);
            return pb_not_set_up();
        }
        PyObject *raised = PyObject_CallOneArg(exception, value);
        Py_DECREF(value);
        if (raised != NULL) {
            PyErr_SetObject((PyObject *)Py_TYPE(raised), raised);
            Py_DECREF(raised);
        }
        return -1;
    }
    size_t len = 0;
    const char *message = pybridge_error_message(error, &len);
    PyObject *text = PyUnicode_DecodeUTF8(message, (Py_ssize_t)len, "replace");
    pb_release_from_any_thread(error);
    if (text == NULL)
        return -1;
    PyErr_SetObject(pb_bridge_error != NULL ? pb_bridge_error : PyExc_RuntimeError, text);
    Py_DECREF(text);
    return -1;
}

/* When an export without error parameters, such as a getter, fails, it sets the calling thread's
 * error flag and returns a zero value. Check PB_FAILED() right after every call of such an export:
 * raising the error is a call into Scala too. */
#define PB_FAILED() (*pybridge_error_flag() != 0)

/* Raise the exception of the failed export, and clear the flag. */
static PyObject *pb_raise_pending(void) {
    pb_check(-1, pybridge_take_error(), NULL, 0);
    return NULL;
}

/* Model */

typedef struct {
    PyObject_HEAD
    int64_t h;
} PbModel;

#define PB_H(self) (((PbModel *)(self))->h)

/* Python subclasses free through subtype_dealloc, which also drops the reference to their type,
 * so this does not. */
static void pb_model_dealloc(PyObject *self) {
    int64_t h = PB_H(self);
    if (h != 0)
        pb_release_from_any_thread(h);
    Py_TYPE(self)->tp_free(self);
}

static PyObject *pb_model_richcompare(PyObject *a, PyObject *b, int op);
static Py_hash_t pb_model_hash(PyObject *self);

static PyObject *pb_model_get_h(PyObject *self, void *closure) {
    return PyLong_FromLongLong(PB_H(self));
}

static PyObject *pb_model_scala_string(PyObject *self, PyObject *unused) {
    PB_SCOPE_CHECK(NULL);
    size_t len = 0;
    const char *ptr = pybridge_to_string(PB_H(self), &len);
    if (PB_FAILED())
        return pb_raise_pending();
    return pb_str(ptr, len);
}

static PyGetSetDef pb_model_getset[] = {
    {"_h", pb_model_get_h, NULL, "The handle of the Scala object.", NULL},
    {NULL},
};

static PyMethodDef pb_model_methods[] = {
    {"scala_string", pb_model_scala_string, METH_NOARGS, "The toString of the Scala object."},
    {NULL},
};

static PyTypeObject pb_model_type = {
    PyVarObject_HEAD_INIT(NULL, 0)
    .tp_basicsize = sizeof(PbModel),
    .tp_dealloc = pb_model_dealloc,
    .tp_richcompare = pb_model_richcompare,
    .tp_hash = pb_model_hash,
    .tp_getset = pb_model_getset,
    .tp_methods = pb_model_methods,
    .tp_new = PyType_GenericNew,
    .tp_flags = Py_TPFLAGS_DEFAULT | Py_TPFLAGS_BASETYPE,
    .tp_doc = "A Python view of a Scala object, which it holds by its handle.",
};

static PyObject *pb_model_richcompare(PyObject *a, PyObject *b, int op) {
    if ((op != Py_EQ && op != Py_NE) || !PyObject_TypeCheck(a, &pb_model_type) ||
        !PyObject_TypeCheck(b, &pb_model_type))
        Py_RETURN_NOTIMPLEMENTED;
    PB_SCOPE_CHECK(NULL);
    int32_t result = pybridge_equals(PB_H(a), PB_H(b));
    if (PB_FAILED())
        return pb_raise_pending();
    int equal = result == 1;
    return PyBool_FromLong(op == Py_EQ ? equal : !equal);
}

static Py_hash_t pb_model_hash(PyObject *self) {
    PB_SCOPE_CHECK(-1);
    Py_hash_t hash = (Py_hash_t)pybridge_hash(PB_H(self));
    if (PB_FAILED()) {
        pb_raise_pending();
        return -1;
    }
    return hash == -1 ? -2 : hash;
}

/* Returns a new object of `type`, a registered Python class, that owns the handle `h`. If the
 * export that returned `h` failed, raises its exception instead. */
static PyObject *pb_wrap(PyTypeObject *type, int64_t h) {
    if (PB_FAILED())
        return pb_raise_pending();
    if (type == NULL) {
        pybridge_release(h);
        pb_not_set_up();
        return NULL;
    }
    PyObject *obj = type->tp_alloc(type, 0);
    if (obj == NULL) {
        pb_release_from_any_thread(h);
        return NULL;
    }
    PB_H(obj) = h;
    return obj;
}

/* Called from a generated __init__ once the Scala object exists. */
static void pb_set_handle(PyObject *self, int64_t h) {
    int64_t old = PB_H(self);
    PB_H(self) = h;
    if (old != 0)
        pb_release_from_any_thread(old);
}

/* Kinds of values in a list or map */

typedef enum { PB_STR, PB_INT, PB_FLOAT, PB_BOOL, PB_ENUM, PB_OBJ, PB_OTHER } PbTag;

/* An enum of the schema. Its values cross as their position among the permissible values. */
typedef struct {
    PyObject *cls;      /* the Python Enum class */
    PyObject *members;  /* tuple of its members, by position */
    PyObject *ordinals; /* dict of member to position */
    int32_t (*seq_get)(int64_t h, int64_t i);
    int64_t (*seq_from)(const int64_t *ordinals, int64_t n);
} PbEnum;

typedef struct {
    PbTag tag;
    PbEnum *e;                    /* PB_ENUM */
    PyTypeObject **cls;           /* PB_OBJ: the registered Python class of the range */
    PyObject *(*wrap)(int64_t h); /* PB_OBJ: the object of the right class for a handle */
    int text;                     /* PB_STR: the text kind, see below, or 0 for plain strings */
} PbKind;

/* Text kinds: values that cross as strings, such as dates, decimals and unions of types, with an
 * encode and a decode function on the Python side. Their positions are those of
 * linkml_bridge.TEXT_KINDS, which _setup reads. 0 is plain strings, with neither. */
#define PB_TEXT_COUNT 5
/* linkml_bridge.same_class */
static PyObject *pb_same_class;
static PyObject *pb_text_encode[PB_TEXT_COUNT];
static PyObject *pb_text_decode[PB_TEXT_COUNT];

/* The Python value of a string of text kind `text`. Steals `s`, which may be NULL or None. */
static PyObject *pb_text_out(int text, PyObject *s) {
    if (s == NULL || s == Py_None || pb_text_decode[text] == NULL)
        return s;
    PyObject *value = PyObject_CallOneArg(pb_text_decode[text], s);
    Py_DECREF(s);
    return value;
}

/* The text of `value` for text kind `text`, or a new reference to `value` itself. */
static PyObject *pb_text_in(int text, PyObject *value) {
    if (pb_text_encode[text] == NULL)
        return Py_NewRef(value);
    return PyObject_CallOneArg(pb_text_encode[text], value);
}

static int pb_enum_setup(PbEnum *e, PyObject *cls) {
    PyObject *members = PySequence_Tuple(cls);
    if (members == NULL)
        return -1;
    PyObject *ordinals = PyDict_New();
    if (ordinals == NULL) {
        Py_DECREF(members);
        return -1;
    }
    for (Py_ssize_t i = 0; i < PyTuple_GET_SIZE(members); i++) {
        PyObject *position = PyLong_FromSsize_t(i);
        if (position == NULL || PyDict_SetItem(ordinals, PyTuple_GET_ITEM(members, i), position) < 0) {
            Py_XDECREF(position);
            Py_DECREF(members);
            Py_DECREF(ordinals);
            return -1;
        }
        Py_DECREF(position);
    }
    Py_XSETREF(e->cls, Py_NewRef(cls));
    Py_XSETREF(e->members, members);
    Py_XSETREF(e->ordinals, ordinals);
    return 0;
}

/* The member at `ordinal`, or None for a negative one, which stands for no value. */
static PyObject *pb_enum_member(PbEnum *e, int32_t ordinal) {
    if (ordinal < 0)
        Py_RETURN_NONE;
    if (e->members == NULL) {
        pb_not_set_up();
        return NULL;
    }
    if (ordinal >= PyTuple_GET_SIZE(e->members)) {
        PyErr_SetString(PyExc_IndexError, "enum value out of range");
        return NULL;
    }
    return Py_NewRef(PyTuple_GET_ITEM(e->members, ordinal));
}

/* Arguments */

/* Fill `values` with the keyword arguments named `names`, NULL for those left out or UNSET. */
static int pb_match(PyObject *key, PyObject *value, PyObject *const *names, int count,
                    PyObject **values, const char *where) {
    for (int i = 0; i < count; i++)
        if (key == names[i]) {
            values[i] = value == pb_unset ? NULL : value;
            return 0;
        }
    for (int i = 0; i < count; i++)
        if (PyUnicode_Compare(key, names[i]) == 0) {
            values[i] = value == pb_unset ? NULL : value;
            return 0;
        }
    if (PyErr_Occurred())
        return -1;
    PyErr_Format(PyExc_TypeError, "%s() got an unexpected keyword argument '%U'", where, key);
    return -1;
}

static int pb_parse_kwargs(PyObject *args, PyObject *kwargs, PyObject *const *names, int count,
                           PyObject **values, const char *where) {
    for (int i = 0; i < count; i++)
        values[i] = NULL;
    if (args != NULL && PyTuple_GET_SIZE(args) > 0) {
        PyErr_Format(PyExc_TypeError, "%s() takes keyword arguments only", where);
        return -1;
    }
    if (kwargs == NULL)
        return 0;
    Py_ssize_t pos = 0;
    PyObject *key, *value;
    while (PyDict_Next(kwargs, &pos, &key, &value))
        if (pb_match(key, value, names, count, values, where) < 0)
            return -1;
    return 0;
}

static int pb_parse_fastcall(PyObject *const *args, Py_ssize_t nargs, PyObject *kwnames,
                             PyObject *const *names, int count, PyObject **values,
                             const char *where) {
    for (int i = 0; i < count; i++)
        values[i] = NULL;
    if (PyVectorcall_NARGS(nargs) > 0) {
        PyErr_Format(PyExc_TypeError, "%s() takes keyword arguments only", where);
        return -1;
    }
    Py_ssize_t n = kwnames == NULL ? 0 : PyTuple_GET_SIZE(kwnames);
    for (Py_ssize_t j = 0; j < n; j++)
        if (pb_match(PyTuple_GET_ITEM(kwnames, j), args[j], names, count, values, where) < 0)
            return -1;
    return 0;
}

static int pb_intern(PyObject **names, const char *const *strings, int count) {
    for (int i = 0; i < count; i++)
        if ((names[i] = PyUnicode_InternFromString(strings[i])) == NULL)
            return -1;
    return 0;
}

static int pb_missing(const char *where, const char *name) {
    PyErr_Format(PyExc_TypeError, "%s() missing argument '%s'", where, name);
    return -1;
}

/* The state of an optional argument: left out (0), None (1) or a value (2). */
static int32_t pb_state(PyObject *value) {
    return value == NULL ? 0 : value == Py_None ? 1 : 2;
}

typedef struct {
    const char *ptr;
    Py_ssize_t len;
} PbStr;

static int pb_arg_str(PyObject *value, const char *name, PbStr *out) {
    if (!PyUnicode_Check(value)) {
        PyErr_Format(PyExc_TypeError, "%s: expected a string, got %s", name, Py_TYPE(value)->tp_name);
        return -1;
    }
    out->ptr = PyUnicode_AsUTF8AndSize(value, &out->len);
    return out->ptr == NULL ? -1 : 0;
}

/* A string argument of text kind `text`. `*keep` owns the encoded text until after the call. */
static int pb_arg_text(PyObject *value, int text, const char *name, PyObject **keep, PbStr *out) {
    *keep = pb_text_in(text, value);
    if (*keep == NULL)
        return -1;
    return pb_arg_str(*keep, name, out);
}

/* An argument that the bridge cannot send to Scala: only leaving it out, None or an empty list or
 * map is allowed, as model_dump() gives for a field without a value. */
static int pb_unsendable(PyObject *value, const char *name) {
    if (value == NULL || value == Py_None || value == pb_unset)
        return 0;
    if (!PyUnicode_Check(value) && (PySequence_Check(value) || PyMapping_Check(value))) {
        Py_ssize_t n = PyObject_Length(value);
        if (n == 0)
            return 0;
        if (n < 0)
            PyErr_Clear();
    }
    PyErr_Format(PyExc_TypeError, "the bridge cannot send `%s` to Scala yet", name);
    return -1;
}

static int pb_arg_i64(PyObject *value, const char *name, int64_t *out) {
    PyObject *index = PyNumber_Index(value);
    if (index == NULL) {
        if (PyErr_ExceptionMatches(PyExc_TypeError)) {
            PyErr_Clear();
            PyErr_Format(PyExc_TypeError, "%s: expected an integer, got %s", name, Py_TYPE(value)->tp_name);
        }
        return -1;
    }
    *out = PyLong_AsLongLong(index);
    Py_DECREF(index);
    if (*out == -1 && PyErr_Occurred()) {
        if (PyErr_ExceptionMatches(PyExc_OverflowError)) {
            PyErr_Clear();
            PyErr_Format(PyExc_OverflowError, "%s: the integer does not fit in 64 bits", name);
        }
        return -1;
    }
    return 0;
}

static int pb_arg_f64(PyObject *value, const char *name, double *out) {
    if (PyFloat_Check(value)) {
        *out = PyFloat_AS_DOUBLE(value);
        return 0;
    }
    *out = PyFloat_AsDouble(value);
    if (*out == -1.0 && PyErr_Occurred()) {
        if (PyErr_ExceptionMatches(PyExc_TypeError)) {
            PyErr_Clear();
            PyErr_Format(PyExc_TypeError, "%s: expected a number, got %s", name, Py_TYPE(value)->tp_name);
        }
        return -1;
    }
    return 0;
}

static int pb_arg_bool(PyObject *value, const char *name, int32_t *out) {
    if (!PyBool_Check(value)) {
        PyErr_Format(PyExc_TypeError, "%s: expected a boolean, got %s", name, Py_TYPE(value)->tp_name);
        return -1;
    }
    *out = value == Py_True;
    return 0;
}

/* The position of a member of the enum, or of the member with that value. */
static int pb_arg_enum(PyObject *value, PbEnum *e, int32_t *out) {
    if (e->cls == NULL)
        return pb_not_set_up();
    PyObject *member = Py_IS_TYPE(value, (PyTypeObject *)e->cls)
                           ? Py_NewRef(value)
                           : PyObject_CallOneArg(e->cls, value);
    if (member == NULL)
        return -1;
    PyObject *ordinal = PyDict_GetItemWithError(e->ordinals, member);
    Py_DECREF(member);
    if (ordinal == NULL) {
        if (!PyErr_Occurred())
            PyErr_SetString(PyExc_ValueError, "not a member of the enum");
        return -1;
    }
    *out = (int32_t)PyLong_AsLong(ordinal);
    return 0;
}

/* The handle of an object of the class `cls`: the object's own, or that of an object built from
 * a mapping of its fields with `model_validate`, which `*keep` then owns until after the call. */
static int pb_arg_obj(PyObject *value, PyTypeObject *cls, PyObject **keep, int64_t *out) {
    if (cls == NULL)
        return pb_not_set_up();
    if (PyObject_TypeCheck(value, cls)) {
        *out = PB_H(value);
        return 0;
    }
    /* An object of this extension, so of this library, whose class has the name of `cls` but is
     * not it: one made before importlib.reload() of the module. Scala checks its class. */
    if (PyObject_TypeCheck(value, &pb_model_type) && pb_same_class != NULL) {
        PyObject *same = PyObject_CallFunctionObjArgs(pb_same_class, value, (PyObject *)cls, NULL);
        if (same == NULL)
            return -1;
        int yes = PyObject_IsTrue(same);
        Py_DECREF(same);
        if (yes < 0)
            return -1;
        if (yes) {
            *out = PB_H(value);
            return 0;
        }
    }
    if (!PyUnicode_Check(value) && PyObject_HasAttrString(value, "keys")) {
        PyObject *built = PyObject_CallMethod((PyObject *)cls, "model_validate", "O", value);
        if (built == NULL)
            return -1;
        if (!PyObject_TypeCheck(built, &pb_model_type)) {
            Py_DECREF(built);
            PyErr_Format(PyExc_TypeError, "%s.model_validate did not build a bridge object", cls->tp_name);
            return -1;
        }
        *keep = built;
        *out = PB_H(built);
        return 0;
    }
    PyErr_Format(PyExc_TypeError, "expected %s or a mapping, got %s", cls->tp_name, Py_TYPE(value)->tp_name);
    return -1;
}

/* Seq: a lazy view of a Scala list */

typedef struct {
    PyObject_HEAD
    int64_t h;
    Py_ssize_t len;
    const PbKind *kind;
} PbSeq;

static PyTypeObject pb_seq_type;
static PyTypeObject pb_map_type;

static PyObject *pb_seq_new(int64_t h, const PbKind *kind) {
    PbSeq *seq = (PbSeq *)pb_wrap(pb_seq_class, h);
    if (seq == NULL)
        return NULL;
    seq->kind = kind;
    if (pb_scope_refuse()) {
        Py_DECREF(seq);
        return NULL;
    }
    seq->len = (Py_ssize_t)pybridge_seq_len(h);
    if (PB_FAILED()) {
        pb_raise_pending();
        Py_DECREF(seq);
        return NULL;
    }
    return (PyObject *)seq;
}

static PyObject *pb_read(int64_t h, Py_ssize_t i, const PbKind *kind) {
    PB_SCOPE_CHECK(NULL);
    size_t len = 0;
    switch (kind->tag) {
    case PB_STR: {
        const char *ptr = pybridge_seq_str(h, i, &len);
        if (PB_FAILED())
            return pb_raise_pending();
        return pb_text_out(kind->text, pb_str(ptr, len));
    }
    case PB_INT: {
        int64_t value = pybridge_seq_i64(h, i);
        return PB_FAILED() ? pb_raise_pending() : PyLong_FromLongLong(value);
    }
    case PB_FLOAT: {
        double value = pybridge_seq_f64(h, i);
        return PB_FAILED() ? pb_raise_pending() : PyFloat_FromDouble(value);
    }
    case PB_BOOL: {
        int32_t value = pybridge_seq_bool(h, i);
        return PB_FAILED() ? pb_raise_pending() : PyBool_FromLong(value);
    }
    case PB_ENUM: {
        int32_t value = kind->e->seq_get(h, i);
        return PB_FAILED() ? pb_raise_pending() : pb_enum_member(kind->e, value);
    }
    case PB_OBJ:
        return kind->wrap(pybridge_seq_obj(h, i));
    default: {
        int64_t value = pybridge_seq_obj(h, i);
        if (PB_FAILED())
            return pb_raise_pending();
        const char *ptr = pybridge_to_string(value, &len);
        PyObject *text = PB_FAILED() ? pb_raise_pending() : pb_str(ptr, len);
        pb_release_from_any_thread(value);
        return text;
    }
    }
}

static Py_ssize_t pb_seq_len(PyObject *self) { return ((PbSeq *)self)->len; }

static PyObject *pb_seq_item(PyObject *self, Py_ssize_t i) {
    PbSeq *seq = (PbSeq *)self;
    if (i < 0 || i >= seq->len) {
        PyErr_SetString(PyExc_IndexError, "list index out of range");
        return NULL;
    }
    return pb_read(seq->h, i, seq->kind);
}

/* The whole list as a Python list. Numbers come in one call. */
static PyObject *pb_seq_to_list(PyObject *self, PyObject *unused) {
    PbSeq *seq = (PbSeq *)self;
    PyObject *list = PyList_New(seq->len);
    if (list == NULL || seq->len == 0)
        return list;
    PbTag tag = seq->kind->tag;
    if (tag == PB_FLOAT || tag == PB_INT) {
        void *buffer = PyMem_Malloc(seq->len * 8);
        if (buffer == NULL) {
            Py_DECREF(list);
            return PyErr_NoMemory();
        }
        if (pb_scope_refuse()) {
            PyMem_Free(buffer);
            Py_DECREF(list);
            return NULL;
        }
        if (tag == PB_FLOAT)
            pybridge_seq_copy_f64(seq->h, 0, seq->len, buffer);
        else
            pybridge_seq_copy_i64(seq->h, 0, seq->len, buffer);
        if (PB_FAILED()) {
            PyMem_Free(buffer);
            Py_DECREF(list);
            return pb_raise_pending();
        }
        for (Py_ssize_t i = 0; i < seq->len; i++) {
            PyObject *value = tag == PB_FLOAT ? PyFloat_FromDouble(((double *)buffer)[i])
                                              : PyLong_FromLongLong(((int64_t *)buffer)[i]);
            if (value == NULL) {
                PyMem_Free(buffer);
                Py_DECREF(list);
                return NULL;
            }
            PyList_SET_ITEM(list, i, value);
        }
        PyMem_Free(buffer);
        return list;
    }
    for (Py_ssize_t i = 0; i < seq->len; i++) {
        PyObject *value = pb_read(seq->h, i, seq->kind);
        if (value == NULL) {
            Py_DECREF(list);
            return NULL;
        }
        PyList_SET_ITEM(list, i, value);
    }
    return list;
}

static PyObject *pb_seq_subscript(PyObject *self, PyObject *key) {
    PbSeq *seq = (PbSeq *)self;
    if (PySlice_Check(key)) {
        Py_ssize_t start, stop, step;
        if (PySlice_Unpack(key, &start, &stop, &step) < 0)
            return NULL;
        Py_ssize_t n = PySlice_AdjustIndices(seq->len, &start, &stop, step);
        PyObject *list = PyList_New(n);
        for (Py_ssize_t i = 0; list != NULL && i < n; i++) {
            PyObject *value = pb_read(seq->h, start + i * step, seq->kind);
            if (value == NULL) {
                Py_CLEAR(list);
                break;
            }
            PyList_SET_ITEM(list, i, value);
        }
        return list;
    }
    Py_ssize_t i = PyNumber_AsSsize_t(key, PyExc_IndexError);
    if (i == -1 && PyErr_Occurred())
        return NULL;
    if (i < 0)
        i += seq->len;
    return pb_seq_item(self, i);
}

/* Iteration copies the list first, which for numbers takes one call. */
static PyObject *pb_seq_iter(PyObject *self) {
    PyObject *list = pb_seq_to_list(self, NULL);
    if (list == NULL)
        return NULL;
    PyObject *it = PyObject_GetIter(list);
    Py_DECREF(list);
    return it;
}

/* Copy the `n` numbers from `start` into `target`, a writable, contiguous buffer of 8-byte items
 * (an array.array or a numpy array) with room for them, for to_numpy() and to_array(). */
static PyObject *pb_seq_copy_into(PyObject *self, PyObject *const *args, Py_ssize_t nargs) {
    PbSeq *seq = (PbSeq *)self;
    if (nargs != 3) {
        PyErr_SetString(PyExc_TypeError, "_copy_into(target, start, n)");
        return NULL;
    }
    Py_ssize_t start = PyLong_AsSsize_t(args[1]);
    Py_ssize_t n = PyLong_AsSsize_t(args[2]);
    if (PyErr_Occurred())
        return NULL;
    if (start < 0 || n < 0 || start > seq->len || n > seq->len - start) {
        PyErr_SetString(PyExc_IndexError, "copy out of range");
        return NULL;
    }
    if (seq->kind->tag != PB_FLOAT && seq->kind->tag != PB_INT) {
        PyErr_SetString(PyExc_TypeError, "only lists of numbers can be copied in bulk");
        return NULL;
    }
    Py_buffer view;
    if (PyObject_GetBuffer(args[0], &view, PyBUF_WRITABLE | PyBUF_C_CONTIGUOUS) < 0)
        return NULL;
    if (view.itemsize != 8 || view.len < n * 8) {
        PyBuffer_Release(&view);
        PyErr_SetString(PyExc_ValueError, "the target is not a buffer of n 8-byte numbers");
        return NULL;
    }
    if (n > 0) {
        if (pb_scope_refuse()) {
            PyBuffer_Release(&view);
            return NULL;
        }
        if (seq->kind->tag == PB_FLOAT)
            pybridge_seq_copy_f64(seq->h, start, n, view.buf);
        else
            pybridge_seq_copy_i64(seq->h, start, n, view.buf);
        if (PB_FAILED()) {
            pb_raise_pending();
            PyBuffer_Release(&view);
            return NULL;
        }
    }
    PyBuffer_Release(&view);
    Py_RETURN_NONE;
}

/* "f64", "i64" or None: whether the list can be copied in bulk, and as what. */
static PyObject *pb_seq_get_bulk(PyObject *self, void *closure) {
    PbTag tag = ((PbSeq *)self)->kind->tag;
    if (tag == PB_FLOAT)
        return PyUnicode_FromString("f64");
    if (tag == PB_INT)
        return PyUnicode_FromString("i64");
    Py_RETURN_NONE;
}

static PySequenceMethods pb_seq_as_sequence = {
    .sq_length = pb_seq_len,
    .sq_item = pb_seq_item,
};

static PyMappingMethods pb_seq_as_mapping = {
    .mp_length = pb_seq_len,
    .mp_subscript = pb_seq_subscript,
};

static PyMethodDef pb_seq_methods[] = {
    {"to_list", pb_seq_to_list, METH_NOARGS, "The whole list as a Python list."},
    {"_copy_into", (PyCFunction)(void (*)(void))pb_seq_copy_into, METH_FASTCALL, NULL},
    {NULL},
};

static PyGetSetDef pb_seq_getset[] = {
    {"_h", pb_model_get_h, NULL, NULL, NULL},
    {"_bulk", pb_seq_get_bulk, NULL, NULL, NULL},
    {NULL},
};

static PyTypeObject pb_seq_type = {
    PyVarObject_HEAD_INIT(NULL, 0)
    .tp_basicsize = sizeof(PbSeq),
    .tp_dealloc = pb_model_dealloc,
    .tp_as_sequence = &pb_seq_as_sequence,
    .tp_as_mapping = &pb_seq_as_mapping,
    .tp_iter = pb_seq_iter,
    .tp_methods = pb_seq_methods,
    .tp_getset = pb_seq_getset,
    .tp_flags = Py_TPFLAGS_DEFAULT | Py_TPFLAGS_BASETYPE | Py_TPFLAGS_SEQUENCE,
    .tp_doc = "A Scala list, read one value at a time.",
};

static PbKind pb_str_kind;

/* Sets `*out` to `call`, a call into Scala that returns a new list, and `result` to 0. On failure,
 * raises and leaves `result` alone. The scope is checked right before the call and the error flag
 * right after it. */
#define PB_BUILD(call)              \
    do {                            \
        if (!pb_scope_refuse()) {   \
            *out = (call);          \
            if (PB_FAILED())        \
                pb_raise_pending(); \
            else                    \
                result = 0;         \
        }                           \
    } while (0)

/* The handle of a new Scala list of `value`.
 *
 * The values are read from a tuple copy of `value`. Converting a value can run Python code (an
 * __index__, a model_validate, an encode function), which could change a list that is read in
 * place, and free the values that the loop or the strings it has sent still point to. */
static int pb_build_seq(PyObject *value, const PbKind *kind, int64_t *out) {
    if (PyUnicode_Check(value) || PyBytes_Check(value)) {
        PyErr_SetString(PyExc_TypeError, "expected a list, got a string");
        return -1;
    }
    if (kind->tag == PB_STR && pb_text_encode[kind->text] != NULL) {
        /* Encode every value first, then send the strings */
        PyObject *fast = PySequence_Tuple(value);
        if (fast == NULL)
            return -1;
        Py_ssize_t n = PySequence_Fast_GET_SIZE(fast);
        PyObject *encoded = PyList_New(n);
        for (Py_ssize_t i = 0; encoded != NULL && i < n; i++) {
            PyObject *text = pb_text_in(kind->text, PySequence_Fast_GET_ITEM(fast, i));
            if (text == NULL)
                Py_CLEAR(encoded);
            else
                PyList_SET_ITEM(encoded, i, text);
        }
        Py_DECREF(fast);
        if (encoded == NULL)
            return -1;
        int result = pb_build_seq(encoded, &pb_str_kind, out);
        Py_DECREF(encoded);
        return result;
    }
    if ((kind->tag == PB_FLOAT || kind->tag == PB_INT) && PyObject_CheckBuffer(value)) {
        Py_buffer view;
        if (PyObject_GetBuffer(value, &view, PyBUF_FORMAT | PyBUF_C_CONTIGUOUS) == 0) {
            const char *format = view.format == NULL ? "B" : view.format;
            while (*format == '@' || *format == '=' || *format == '<')
                format++;
            int matches = view.ndim == 1 && view.itemsize == 8 &&
                          (kind->tag == PB_FLOAT ? strcmp(format, "d") == 0
                                                 : strcmp(format, "q") == 0 || strcmp(format, "l") == 0);
            if (matches) {
                int64_t n = view.len / 8;
                int result = -1;
                PB_BUILD(kind->tag == PB_FLOAT ? pybridge_seq_from_f64(view.buf, n)
                                               : pybridge_seq_from_i64(view.buf, n));
                PyBuffer_Release(&view);
                return result;
            }
            PyBuffer_Release(&view);
        } else
            PyErr_Clear();
    }
    PyObject *fast = PySequence_Tuple(value);
    if (fast == NULL)
        return -1;
    Py_ssize_t n = PyTuple_GET_SIZE(fast);
    PyObject **items = PySequence_Fast_ITEMS(fast);
    int result = -1;
    switch (kind->tag) {
    case PB_FLOAT: {
        double *values = PyMem_Malloc(n * sizeof(double) + 1);
        if (values == NULL) {
            PyErr_NoMemory();
            break;
        }
        Py_ssize_t i = 0;
        for (; i < n && pb_arg_f64(items[i], "value", &values[i]) == 0; i++)
            ;
        if (i == n)
            PB_BUILD(pybridge_seq_from_f64(values, n));
        PyMem_Free(values);
        break;
    }
    case PB_INT: {
        int64_t *values = PyMem_Malloc(n * sizeof(int64_t) + 1);
        if (values == NULL) {
            PyErr_NoMemory();
            break;
        }
        Py_ssize_t i = 0;
        for (; i < n && pb_arg_i64(items[i], "value", &values[i]) == 0; i++)
            ;
        if (i == n)
            PB_BUILD(pybridge_seq_from_i64(values, n));
        PyMem_Free(values);
        break;
    }
    case PB_BOOL: {
        int8_t *values = PyMem_Malloc(n + 1);
        if (values == NULL) {
            PyErr_NoMemory();
            break;
        }
        Py_ssize_t i = 0;
        for (; i < n; i++) {
            int32_t b;
            if (pb_arg_bool(items[i], "value", &b) < 0)
                break;
            values[i] = (int8_t)b;
        }
        if (i == n)
            PB_BUILD(pybridge_seq_from_bool(values, n));
        PyMem_Free(values);
        break;
    }
    case PB_STR: {
        const char **ptrs = PyMem_Malloc(n * sizeof(char *) + 1);
        size_t *lens = PyMem_Malloc(n * sizeof(size_t) + 1);
        if (ptrs == NULL || lens == NULL) {
            PyMem_Free(ptrs);
            PyMem_Free(lens);
            PyErr_NoMemory();
            break;
        }
        Py_ssize_t i = 0;
        for (; i < n; i++) {
            PbStr s;
            if (pb_arg_str(items[i], "value", &s) < 0)
                break;
            ptrs[i] = s.ptr;
            lens[i] = (size_t)s.len;
        }
        if (i == n)
            PB_BUILD(pybridge_seq_from_strs(ptrs, lens, n));
        PyMem_Free(ptrs);
        PyMem_Free(lens);
        break;
    }
    case PB_ENUM: {
        int64_t *values = PyMem_Malloc(n * sizeof(int64_t) + 1);
        if (values == NULL) {
            PyErr_NoMemory();
            break;
        }
        Py_ssize_t i = 0;
        for (; i < n; i++) {
            int32_t ordinal;
            if (pb_arg_enum(items[i], kind->e, &ordinal) < 0)
                break;
            values[i] = ordinal;
        }
        if (i == n)
            PB_BUILD(kind->e->seq_from(values, n));
        PyMem_Free(values);
        break;
    }
    case PB_OBJ: {
        /* Scala keeps the objects themselves, so the ones built here can go after the call */
        int64_t *handles = PyMem_Malloc(n * sizeof(int64_t) + 1);
        PyObject **kept = PyMem_Calloc(n + 1, sizeof(PyObject *));
        if (handles == NULL || kept == NULL) {
            PyMem_Free(handles);
            PyMem_Free(kept);
            PyErr_NoMemory();
            break;
        }
        Py_ssize_t i = 0;
        for (; i < n && pb_arg_obj(items[i], *kind->cls, &kept[i], &handles[i]) == 0; i++)
            ;
        if (i == n)
            PB_BUILD(pybridge_seq_from_handles(handles, n));
        for (Py_ssize_t j = 0; j < n; j++)
            Py_XDECREF(kept[j]);
        PyMem_Free(handles);
        PyMem_Free(kept);
        break;
    }
    default:
        PyErr_SetString(PyExc_TypeError, "the bridge cannot send these values to Scala yet");
    }
    Py_DECREF(fast);
    return result;
}

/* The handle of a Scala list: the list's own when it came from Scala, or else a new one. The caller
 * releases it after the call if `*owned` is 1. */
static int pb_arg_seq(PyObject *value, const PbKind *kind, int64_t *out, int *owned) {
    if (PyObject_TypeCheck(value, &pb_seq_type)) {
        *out = ((PbSeq *)value)->h;
        *owned = 0;
        return 0;
    }
    if (pb_build_seq(value, kind, out) < 0)
        return -1;
    *owned = 1;
    return 0;
}

/* Map: a lazy view of a Scala map with string keys */

typedef struct {
    PyObject_HEAD
    int64_t h;
    const PbKind *kind;
    PyObject *keys;   /* Seq of the keys */
    PyObject *values; /* Seq of the values, made when first needed */
} PbMap;

static PbKind pb_str_kind = {PB_STR, NULL, NULL, NULL, 0};

static PyObject *pb_map_new(int64_t h, const PbKind *kind) {
    PbMap *map = (PbMap *)pb_wrap(pb_map_class, h);
    if (map == NULL)
        return NULL;
    map->kind = kind;
    map->values = NULL;
    map->keys = NULL;
    if (pb_scope_refuse()) {
        Py_DECREF(map);
        return NULL;
    }
    map->keys = pb_seq_new(pybridge_map_keys(h), &pb_str_kind);
    if (map->keys == NULL) {
        Py_DECREF(map);
        return NULL;
    }
    return (PyObject *)map;
}

static void pb_map_dealloc(PyObject *self) {
    PbMap *map = (PbMap *)self;
    Py_CLEAR(map->keys);
    Py_CLEAR(map->values);
    pb_model_dealloc(self);
}

static Py_ssize_t pb_map_len(PyObject *self) {
    PbMap *map = (PbMap *)self;
    return map->keys == NULL ? 0 : ((PbSeq *)map->keys)->len;
}

static PyObject *pb_map_subscript(PyObject *self, PyObject *key) {
    PbMap *map = (PbMap *)self;
    PbStr s;
    if (pb_arg_str(key, "key", &s) < 0)
        return NULL;
    PB_SCOPE_CHECK(NULL);
    int64_t i = pybridge_map_index(map->h, s.ptr, (size_t)s.len);
    if (PB_FAILED())
        return pb_raise_pending();
    if (i < 0) {
        PyErr_SetObject(PyExc_KeyError, key);
        return NULL;
    }
    if (map->values == NULL && (map->values = pb_seq_new(pybridge_map_values(map->h), map->kind)) == NULL)
        return NULL;
    return pb_seq_item(map->values, (Py_ssize_t)i);
}

static PyObject *pb_map_iter(PyObject *self) {
    return PyObject_GetIter(((PbMap *)self)->keys);
}

static PyGetSetDef pb_map_getset[] = {
    {"_h", pb_model_get_h, NULL, NULL, NULL},
    {NULL},
};

static PyMappingMethods pb_map_as_mapping = {
    .mp_length = pb_map_len,
    .mp_subscript = pb_map_subscript,
};

static PyTypeObject pb_map_type = {
    PyVarObject_HEAD_INIT(NULL, 0)
    .tp_basicsize = sizeof(PbMap),
    .tp_dealloc = pb_map_dealloc,
    .tp_as_mapping = &pb_map_as_mapping,
    .tp_iter = pb_map_iter,
    .tp_getset = pb_map_getset,
    .tp_flags = Py_TPFLAGS_DEFAULT | Py_TPFLAGS_BASETYPE | Py_TPFLAGS_MAPPING,
    .tp_doc = "A Scala map with string keys, for a slot inlined as a dict.",
};

/* The handle of a Scala map: the map's own when it came from Scala, or else a new one. The caller
 * releases it after the call if `*owned` is 1. */
static int pb_arg_map(PyObject *value, const PbKind *kind, int64_t *out, int *owned) {
    if (PyObject_TypeCheck(value, &pb_map_type)) {
        *out = ((PbMap *)value)->h;
        *owned = 0;
        return 0;
    }
    /* Keys and values from one list of items, so that they are as many even if the mapping changes
     * or its keys() and values() disagree */
    PyObject *items = PyMapping_Items(value);
    if (items == NULL)
        return -1;
    Py_ssize_t n = PyList_GET_SIZE(items);
    PyObject *keys = PyList_New(n), *values = PyList_New(n);
    for (Py_ssize_t i = 0; keys != NULL && values != NULL && i < n; i++) {
        PyObject *item = PyList_GET_ITEM(items, i);
        if (!PyTuple_Check(item) || PyTuple_GET_SIZE(item) != 2) {
            PyErr_SetString(PyExc_TypeError, "items() did not give pairs");
            Py_CLEAR(keys);
            break;
        }
        PyList_SET_ITEM(keys, i, Py_NewRef(PyTuple_GET_ITEM(item, 0)));
        PyList_SET_ITEM(values, i, Py_NewRef(PyTuple_GET_ITEM(item, 1)));
    }
    Py_DECREF(items);
    if (keys == NULL || values == NULL) {
        Py_XDECREF(keys);
        Py_XDECREF(values);
        return -1;
    }
    int64_t k = 0, v = 0;
    int result = -1;
    if (pb_build_seq(keys, &pb_str_kind, &k) == 0) {
        if (pb_build_seq(values, kind, &v) == 0) {
            if (!pb_scope_refuse()) {
                *out = pybridge_map_from(k, v);
                if (PB_FAILED())
                    pb_raise_pending();
                else {
                    *owned = 1;
                    result = 0;
                }
            }
            pb_release_from_any_thread(v);
        }
        pb_release_from_any_thread(k);
    }
    Py_DECREF(keys);
    Py_DECREF(values);
    return result;
}

/* Module functions every extension has */

static PyObject *pb_live_handles(PyObject *module, PyObject *unused) {
    PB_SCOPE_CHECK(NULL);
    return PyLong_FromLongLong(pybridge_live_handles());
}

/* Leave the scope, if this thread holds it */
static void pb_scope_leave(void) {
    if (pb_ss->scope == 0 || PyThread_get_thread_ident() != pb_ss->thread)
        return;
    for (int64_t i = 0; i < pb_ss->deferred_len; i++)
        pybridge_release(pb_ss->deferred[i]);
    pb_ss->deferred_len = 0;
    pybridge_leave_managed(pb_ss->scope);
    pb_ss->scope = 0;
}

/* A thread that ends while it holds the scope makes Scala Native abort the process. So entering
 * puts a capsule in the thread's state dict, which Python clears when the thread ends, before
 * Scala Native's own thread-exit check: freeing the capsule leaves the scope. */
static void pb_scope_guard_free(PyObject *capsule) {
    pb_scope_leave();
}

static PyObject *pb_scope_key(void) {
    return PyUnicode_FromFormat("pybridge_scope_%p", (void *)pb_ss);
}

static PyObject *pb_enter_scope(PyObject *module, PyObject *unused) {
    PB_SCOPE_CHECK(NULL);
    if (pb_ss->scope != 0)
        Py_RETURN_NONE;
    PyObject *dict = PyThreadState_GetDict();
    PyObject *key = pb_scope_key();
    PyObject *guard = PyCapsule_New((void *)pb_ss, "pybridge_scope", pb_scope_guard_free);
    if (dict == NULL || key == NULL || guard == NULL || pb_scope_refuse()) {
        Py_XDECREF(key);
        Py_XDECREF(guard);
        if (!PyErr_Occurred())
            PyErr_SetString(PyExc_RuntimeError, "no thread state dict");
        return NULL;
    }
    pb_ss->thread = PyThread_get_thread_ident();
    pb_ss->scope = pybridge_enter_managed();
    int failed = PyDict_SetItem(dict, key, guard);
    Py_DECREF(key);
    Py_DECREF(guard);
    if (failed) {
        pb_scope_leave();
        return NULL;
    }
    Py_RETURN_NONE;
}

static PyObject *pb_leave_scope(PyObject *module, PyObject *unused) {
    PB_SCOPE_CHECK(NULL);
    pb_scope_leave();
    PyObject *dict = PyThreadState_GetDict();
    PyObject *key = pb_scope_key();
    if (dict != NULL && key != NULL && PyDict_DelItem(dict, key) < 0)
        PyErr_Clear();
    Py_XDECREF(key);
    if (PyErr_Occurred())
        return NULL;
    Py_RETURN_NONE;
}

#define PB_RUNTIME_METHODS                                                                     \
    {"live_handles", pb_live_handles, METH_NOARGS,                                             \
     "How many Scala values Python holds, for checking that nothing leaks."},                  \
        {"enter_scope", pb_enter_scope, METH_NOARGS,                                           \
         "Keep this thread inside Scala Native's managed state between calls, which makes "    \
         "every call much cheaper. Until leave_scope(), a call from another thread raises "     \
         "RuntimeError."},                                                                     \
        {"leave_scope", pb_leave_scope, METH_NOARGS, "Leave the scope that enter_scope() entered."}

/* _setup's part that is the same for every schema: the Python subclasses of Seq and Map, the
 * BridgeError class and the UNSET sentinel. */
static int pb_setup_runtime(PyObject *seq_class, PyObject *map_class, PyObject *bridge_error,
                            PyObject *unset) {
    if (!PyType_Check(seq_class) || !PyType_IsSubtype((PyTypeObject *)seq_class, &pb_seq_type) ||
        !PyType_Check(map_class) || !PyType_IsSubtype((PyTypeObject *)map_class, &pb_map_type)) {
        PyErr_SetString(PyExc_TypeError, "_setup needs subclasses of Seq and Map");
        return -1;
    }
    Py_XSETREF(pb_seq_class, (PyTypeObject *)Py_NewRef(seq_class));
    Py_XSETREF(pb_map_class, (PyTypeObject *)Py_NewRef(map_class));
    Py_XSETREF(pb_bridge_error, Py_NewRef(bridge_error));
    Py_XSETREF(pb_unset, Py_NewRef(unset));
    /* The encode and decode functions of the text kinds */
    PyObject *runtime = PyImport_ImportModule("linkml_bridge");
    if (runtime == NULL)
        return -1;
    PyObject *version = PyObject_GetAttrString(runtime, "RUNTIME_ABI_VERSION");
    long v = version == NULL ? -1 : PyLong_AsLong(version);
    Py_XDECREF(version);
    if (v != PB_RUNTIME_ABI_VERSION) {
        Py_DECREF(runtime);
        PyErr_Clear();
        PyErr_Format(PyExc_ImportError,
                     "linkml_bridge has bridge runtime ABI version %ld, but the C extension was "
                     "built for %d",
                     v, PB_RUNTIME_ABI_VERSION);
        return -1;
    }
    Py_XSETREF(pb_same_class, PyObject_GetAttrString(runtime, "same_class"));
    PyObject *kinds = pb_same_class == NULL ? NULL : PyObject_GetAttrString(runtime, "TEXT_KINDS");
    Py_DECREF(runtime);
    if (kinds == NULL)
        return -1;
    if (!PyTuple_Check(kinds) || PyTuple_GET_SIZE(kinds) != PB_TEXT_COUNT) {
        Py_DECREF(kinds);
        PyErr_SetString(PyExc_TypeError, "linkml_bridge.TEXT_KINDS does not match the C extension");
        return -1;
    }
    for (Py_ssize_t i = 0; i < PB_TEXT_COUNT; i++) {
        PyObject *kind = PyTuple_GET_ITEM(kinds, i);
        PyObject *encode = PyObject_GetAttrString(kind, "encode");
        PyObject *decode = encode == NULL ? NULL : PyObject_GetAttrString(kind, "decode");
        if (decode == NULL) {
            Py_XDECREF(encode);
            Py_DECREF(kinds);
            return -1;
        }
        if (encode == Py_None)
            Py_CLEAR(encode);
        if (decode == Py_None)
            Py_CLEAR(decode);
        Py_XSETREF(pb_text_encode[i], encode);
        Py_XSETREF(pb_text_decode[i], decode);
    }
    Py_DECREF(kinds);
    return 0;
}

/* Get the runtime types ready and add them to the module, named after it. */
static int pb_add_runtime_types(PyObject *module, const char *module_name) {
    if (pb_scope_refuse())
        return -1;
    int32_t version = pybridge_abi_version();
    if (version != PB_RUNTIME_ABI_VERSION) {
        PyErr_Format(PyExc_ImportError,
                     "%s: the library has bridge runtime ABI version %d, but the extension was "
                     "built for %d. Build the library and the extension together.",
                     module_name, (int)version, PB_RUNTIME_ABI_VERSION);
        return -1;
    }
    static char model_name[128], seq_name[128], map_name[128];
    PyOS_snprintf(model_name, sizeof model_name, "%s.Model", module_name);
    PyOS_snprintf(seq_name, sizeof seq_name, "%s.Seq", module_name);
    PyOS_snprintf(map_name, sizeof map_name, "%s.Map", module_name);
    pb_model_type.tp_name = model_name;
    pb_seq_type.tp_name = seq_name;
    pb_map_type.tp_name = map_name;
    if (PyType_Ready(&pb_model_type) < 0 || PyType_Ready(&pb_seq_type) < 0 ||
        PyType_Ready(&pb_map_type) < 0)
        return -1;
    if (PyModule_AddObjectRef(module, "Model", (PyObject *)&pb_model_type) < 0 ||
        PyModule_AddObjectRef(module, "Seq", (PyObject *)&pb_seq_type) < 0 ||
        PyModule_AddObjectRef(module, "Map", (PyObject *)&pb_map_type) < 0)
        return -1;
    return 0;
}

#endif
