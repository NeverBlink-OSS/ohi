//go:build !ohi_linkml_cgo && !windows

package linkml

import (
	"os"
	"runtime"

	"github.com/ebitengine/purego"
)

func libraryName() string {
	if runtime.GOOS == "darwin" {
		return "libohi_linkml.dylib"
	}
	return "libohi_linkml.so"
}

func loadLibrary(path string) (uintptr, error) {
	return purego.Dlopen(path, purego.RTLD_NOW|purego.RTLD_LOCAL)
}

func findSymbol(library uintptr, name string) (uintptr, error) {
	return purego.Dlsym(library, name)
}

// extractToTemp writes the embedded library to a new temporary directory. The directory is only
// needed until the library is loaded.
func extractToTemp() (path string, loaded func(), err error) {
	dir, err := os.MkdirTemp("", "ohi-linkml-")
	if err != nil {
		return "", nil, err
	}
	remove := func() { os.RemoveAll(dir) }
	if path, err = extractTo(dir); err != nil {
		remove()
		return "", nil, err
	}
	return path, remove, nil
}
