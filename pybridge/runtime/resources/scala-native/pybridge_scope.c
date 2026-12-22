// Lets the host keep the calling thread inside Scala Native's managed state between calls.
//
// Every @exported function enters and leaves the managed state. When the thread was not managed
// before, entering binds it to the runtime (ownership lock, GC registration) and leaving unbinds
// it again. With an outer scope held, each call only nests, which costs a few atomic operations.
//
// Single-threaded runtime only: while one thread holds the scope, a call from another thread waits
// for the ownership forever.

#include <stdint.h>

uintptr_t scalanative_enter_managed_automatic(void);
void scalanative_leave_managed(uintptr_t scope);

__attribute__((visibility("default"))) uintptr_t pybridge_enter_managed(void) {
    return scalanative_enter_managed_automatic();
}

__attribute__((visibility("default"))) void pybridge_leave_managed(uintptr_t scope) {
    scalanative_leave_managed(scope);
}
