//go:build !ohi_linkml_cgo

package linkml

import (
	"fmt"
	"runtime"
	"unsafe"

	"github.com/ebitengine/purego"
)

// The functions of nativelib/include/ohi_linkml.h. A *byte is a C string, which is NULL for nil.
var (
	linkmlABIVersion func() int32
	linkmlBuildInfo  func(failure **byte) *byte
	linkmlLoadFile   func(path, options *byte, report, failure **byte) int64
	linkmlLoadString func(
		path, schema *byte, names, bodies **byte, count int32, options *byte, report, failure **byte,
	) int64
	linkmlClose func(handle int64)
	linkmlFree  func(text *byte)
)

// libraryPath is the file that the library was loaded from.
var libraryPath string

// libraryHandle is the handle that the operating system returned for the library.
var libraryHandle uintptr

// openLibrary finds and loads the library.
func openLibrary() error {
	path, loaded, err := findLibrary()
	if err != nil {
		return err
	}
	defer loaded()
	libraryPath = path
	if libraryHandle, err = loadLibrary(path); err != nil {
		return fmt.Errorf("could not load the ohi LinkML library %s: %w", path, err)
	}
	for name, function := range map[string]any{
		"linkml_abi_version": &linkmlABIVersion,
		"linkml_build_info":  &linkmlBuildInfo,
		"linkml_load_file":   &linkmlLoadFile,
		"linkml_load_string": &linkmlLoadString,
		"linkml_close":       &linkmlClose,
		"linkml_free":        &linkmlFree,
	} {
		if err := bind(function, name); err != nil {
			return err
		}
	}
	return nil
}

// bind sets a function variable to a function of the library.
func bind(function any, name string) error {
	symbol, err := findSymbol(libraryHandle, name)
	if err != nil {
		return fmt.Errorf("the ohi LinkML library %s has no function %s: %w", libraryPath, name, err)
	}
	purego.RegisterFunc(function, symbol)
	return nil
}

func libraryABIVersion() int { return int(linkmlABIVersion()) }

func buildInfo() result {
	var failure *byte
	text := linkmlBuildInfo(&failure)
	return result{text: take(text), failure: take(failure)}
}

func loadFile(path string, options *string) result {
	var report, failure *byte
	handle := linkmlLoadFile(cString(&path), cString(options), &report, &failure)
	return result{handle: handle, report: take(report), failure: take(failure)}
}

func loadString(path, schema *string, names, bodies []string, options *string) result {
	// The arrays have pointers to Go memory, which must be pinned while C reads them
	var pinner runtime.Pinner
	defer pinner.Unpin()
	var report, failure *byte
	handle := linkmlLoadString(
		cString(path), cString(schema), cStrings(names, &pinner), cStrings(bodies, &pinner),
		int32(len(names)), cString(options), &report, &failure,
	)
	return result{handle: handle, report: take(report), failure: take(failure)}
}

func loadDocument(function, document string, options *string) result {
	var load func(document, options *byte, notImported, report, failure **byte) int64
	if err := bind(&load, function); err != nil {
		return failed(err)
	}
	var notImported, report, failure *byte
	handle := load(cString(&document), cString(options), &notImported, &report, &failure)
	return result{
		handle: handle, extra: take(notImported), report: take(report), failure: take(failure),
	}
}

func generate(function string, handle int64, options *string, withWarnings bool) result {
	var text, warnings, failure *byte
	if withWarnings {
		var generate func(handle int64, options *byte, warnings, failure **byte) *byte
		if err := bind(&generate, function); err != nil {
			return failed(err)
		}
		text = generate(handle, cString(options), &warnings, &failure)
	} else {
		var generate func(handle int64, options *byte, failure **byte) *byte
		if err := bind(&generate, function); err != nil {
			return failed(err)
		}
		text = generate(handle, cString(options), &failure)
	}
	return result{text: take(text), extra: take(warnings), failure: take(failure)}
}

func closeHandle(handle int64) { linkmlClose(handle) }

func failed(err error) result {
	message := err.Error()
	return result{failure: &message}
}

// take copies a string that the library returned, and releases it. NULL is nil.
func take(text *byte) *string {
	if text == nil {
		return nil
	}
	defer linkmlFree(text)
	length := 0
	for *(*byte)(unsafe.Add(unsafe.Pointer(text), length)) != 0 {
		length++
	}
	value := string(unsafe.Slice(text, length))
	return &value
}

// cString returns a copy of a string for C, or NULL for nil.
func cString(text *string) *byte {
	if text == nil {
		return nil
	}
	return &append([]byte(*text), 0)[0]
}

// cStrings returns an array of strings for C, or NULL for none.
func cStrings(texts []string, pinner *runtime.Pinner) **byte {
	if len(texts) == 0 {
		return nil
	}
	array := make([]*byte, len(texts))
	for i := range texts {
		array[i] = cString(&texts[i])
		pinner.Pin(array[i])
	}
	return &array[0]
}
