//go:build ohi_linkml_cgo

package linkml

/*
#cgo pkg-config: ohi-linkml
#include <stdlib.h>
#include <ohi_linkml.h>

typedef char *(*linkml_generator)(long long, const char *, char **);
typedef char *(*linkml_generator_with_warnings)(long long, const char *, char **, char **);
typedef long long (*linkml_loader)(const char *, const char *, char **, char **, char **);

static char *generate(void *f, long long handle, const char *options, char **error) {
	return ((linkml_generator)f)(handle, options, error);
}

static char *generate_with_warnings(void *f, long long handle, const char *options,
                                    char **warnings, char **error) {
	return ((linkml_generator_with_warnings)f)(handle, options, warnings, error);
}

static long long load_document(void *f, const char *document, const char *options,
                               char **not_imported, char **report, char **error) {
	return ((linkml_loader)f)(document, options, not_imported, report, error);
}
*/
import "C"

import "unsafe"

// libraryPath describes the library in error messages.
const libraryPath = "that this program is linked to"

// openLibrary does nothing, because the program is linked to the library.
func openLibrary() error { return nil }

func libraryABIVersion() int { return int(C.linkml_abi_version()) }

func buildInfo() result {
	var failure *C.char
	text := C.linkml_build_info(&failure)
	return result{text: take(text), failure: take(failure)}
}

func loadFile(path string, options *string) result {
	cPath, cOptions := C.CString(path), cString(options)
	defer C.free(unsafe.Pointer(cPath))
	defer C.free(unsafe.Pointer(cOptions))
	var report, failure *C.char
	handle := C.linkml_load_file(cPath, cOptions, &report, &failure)
	return result{handle: int64(handle), report: take(report), failure: take(failure)}
}

func loadString(path, schema *string, names, bodies []string, options *string) result {
	cPath, cSchema, cOptions := cString(path), cString(schema), cString(options)
	defer C.free(unsafe.Pointer(cPath))
	defer C.free(unsafe.Pointer(cSchema))
	defer C.free(unsafe.Pointer(cOptions))
	cNames, freeNames := cStrings(names)
	defer freeNames()
	cBodies, freeBodies := cStrings(bodies)
	defer freeBodies()
	var report, failure *C.char
	handle := C.linkml_load_string(
		cPath, cSchema, cNames, cBodies, C.int(len(names)), cOptions, &report, &failure,
	)
	return result{handle: int64(handle), report: take(report), failure: take(failure)}
}

func loadDocument(function, document string, options *string) result {
	cDocument, cOptions := C.CString(document), cString(options)
	defer C.free(unsafe.Pointer(cDocument))
	defer C.free(unsafe.Pointer(cOptions))
	var notImported, report, failure *C.char
	handle := C.load_document(
		functions[function], cDocument, cOptions, &notImported, &report, &failure,
	)
	return result{
		handle: int64(handle), extra: take(notImported), report: take(report), failure: take(failure),
	}
}

func generate(function string, handle int64, options *string, withWarnings bool) result {
	cOptions := cString(options)
	defer C.free(unsafe.Pointer(cOptions))
	var text, warnings, failure *C.char
	if withWarnings {
		text = C.generate_with_warnings(
			functions[function], C.longlong(handle), cOptions, &warnings, &failure,
		)
	} else {
		text = C.generate(functions[function], C.longlong(handle), cOptions, &failure)
	}
	return result{text: take(text), extra: take(warnings), failure: take(failure)}
}

func closeHandle(handle int64) { C.linkml_close(C.longlong(handle)) }

// take copies a string that the library returned, and releases it. NULL is nil.
func take(text *C.char) *string {
	if text == nil {
		return nil
	}
	defer C.linkml_free(text)
	value := C.GoString(text)
	return &value
}

// cString returns a copy of a string for C, or NULL for nil. The caller frees it.
func cString(text *string) *C.char {
	if text == nil {
		return nil
	}
	return C.CString(*text)
}

// cStrings returns an array of strings for C, or NULL for none, and the function that frees it.
func cStrings(texts []string) (**C.char, func()) {
	if len(texts) == 0 {
		return nil, func() {}
	}
	array := (**C.char)(C.malloc(C.size_t(len(texts)) * C.size_t(unsafe.Sizeof((*C.char)(nil)))))
	items := unsafe.Slice(array, len(texts))
	for i, text := range texts {
		items[i] = C.CString(text)
	}
	return array, func() {
		for _, item := range items {
			C.free(unsafe.Pointer(item))
		}
		C.free(unsafe.Pointer(array))
	}
}
