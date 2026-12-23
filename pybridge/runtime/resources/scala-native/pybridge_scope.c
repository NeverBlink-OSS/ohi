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

// Who holds the scope, kept here rather than in each C extension, since every extension that
// links this library shares its one runtime. Only the extensions read and write it, under the GIL.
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
