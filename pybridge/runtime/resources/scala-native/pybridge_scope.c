// Lets the host keep the calling thread inside Scala Native's managed state between calls.
//
// Every @exported function enters and leaves the managed state. When the thread was not managed
// before, entering binds it to the runtime (ownership lock, GC registration) and leaving unbinds
// it again. With an outer scope held, each call only nests, which costs a few atomic operations.
//
// Single-threaded runtime only: while one thread holds the scope, a call from another thread waits
// for the ownership forever, and a thread that ends while holding it aborts the process. The C
// extensions check for both (pybridge_cext.h).

#include <stdint.h>

uintptr_t scalanative_enter_managed_automatic(void);
void scalanative_leave_managed(uintptr_t scope);

// The thread that holds the scope. It is stored here, not in each C extension, because every
// extension that links this library shares one runtime. Only the extensions read and write it,
// under the GIL.
typedef struct {
    uintptr_t scope;      // What enter_managed returned, or 0 when no thread holds the scope
    unsigned long thread; // The thread that holds it (PyThread_get_thread_ident)
    int64_t *deferred;    // Handles that other threads let go of meanwhile, released on leaving
    int64_t deferred_len, deferred_cap;
} PybridgeScopeState;

static PybridgeScopeState scope_state;

__attribute__((visibility("default"))) PybridgeScopeState *pybridge_scope_state(void) {
    return &scope_state;
}

__attribute__((visibility("default"))) uintptr_t pybridge_enter_managed(void) {
    return scalanative_enter_managed_automatic();
}

__attribute__((visibility("default"))) void pybridge_leave_managed(uintptr_t scope) {
    scalanative_leave_managed(scope);
}

// The error of the last failed export without error parameters (Bridge.guard). Each thread has its
// own, so a call never raises the error of a call on another thread.
static _Thread_local int32_t error_flag;   // 1 after an export failed, until pybridge_error_take
static _Thread_local int64_t error_handle; // A handle for the exception, or 0

// Returns the address of the calling thread's error flag.
__attribute__((visibility("default"))) int32_t *pybridge_error_flag(void) {
    return &error_flag;
}

// Stores `h` as the calling thread's error and sets its flag. Returns the handle it replaces, or 0.
int64_t pybridge_error_store(int64_t h) {
    int64_t old = error_handle;
    error_handle = h;
    error_flag = 1;
    return old;
}

// Returns the calling thread's error handle, or 0, and clears it and the flag.
int64_t pybridge_error_take(void) {
    int64_t h = error_handle;
    error_handle = 0;
    error_flag = 0;
    return h;
}
