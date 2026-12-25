package linkml

import (
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"sync"
)

// abiVersion is the version of the C API that this package calls. It is the same as
// LinkMlNativeApi.abiVersion in the library.
const abiVersion = 8

// result has what a function of the library returned. Strings are nil where it returned NULL.
type result struct {
	handle int64
	// text is the document
	text *string
	// report is the validation report of a loaded schema, as JSON
	report *string
	// extra is what a generator could not express, or a loader could not import, as JSON
	extra *string
	// failure is the error message, or nil if the call succeeded
	failure *string
}

// calls is locked during each call. The library also runs one call at a time, but a goroutine that
// waits inside the library keeps an operating system thread, and one that waits here doesn't.
var calls sync.Mutex

// started finds and loads the library on the first call.
var started = sync.OnceValue(func() error {
	if err := openLibrary(); err != nil {
		return err
	}
	if found := libraryABIVersion(); found != abiVersion {
		return fmt.Errorf(
			"the ohi LinkML library %s has ABI version %d, but this package needs %d: use the "+
				"library of the same release as the package",
			libraryPath, found, abiVersion,
		)
	}
	return nil
})

// call calls the library, and returns the error if the call failed. The inputs are the strings
// that the call passes to the library, other than JSON.
func call(function func() result, inputs ...string) (result, error) {
	for _, input := range inputs {
		if strings.Contains(input, "\x00") {
			return result{}, errors.New("a text passed to the library has a NUL character")
		}
	}
	calls.Lock()
	defer calls.Unlock()
	if err := started(); err != nil {
		return result{}, err
	}
	out := function()
	if out.failure != nil {
		return result{}, failure(*out.failure)
	}
	return out, nil
}

// release releases a loaded schema.
func release(handle int64) {
	calls.Lock()
	defer calls.Unlock()
	closeHandle(handle)
}

// failure returns the error for a message of the library. A schema or document that can't be
// converted has a report in JSON as its message, with one issue.
func failure(message string) error {
	if strings.HasPrefix(message, "{") {
		var report Report
		if json.Unmarshal([]byte(message), &report) == nil {
			issues := report.Issues()
			if len(issues) > 0 && issues[0].text("issue_type") == "SchemaConversionError" {
				return &ConversionError{Issue: issues[0]}
			}
		}
	}
	return errors.New(message)
}
