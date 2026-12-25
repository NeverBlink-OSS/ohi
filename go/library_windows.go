//go:build !ohi_linkml_cgo

package linkml

import (
	"os"
	"syscall"
)

func libraryName() string { return "libohi_linkml.dll" }

func loadLibrary(path string) (uintptr, error) {
	library, err := syscall.LoadLibrary(path)
	return uintptr(library), err
}

func findSymbol(library uintptr, name string) (uintptr, error) {
	return syscall.GetProcAddress(syscall.Handle(library), name)
}

// extractToTemp writes the embedded library to the user's directory for temporary files. Windows
// can't remove a loaded library, so all programs use the same file.
func extractToTemp() (path string, loaded func(), err error) {
	path, err = extractTo(versionDir(os.TempDir()))
	return path, func() {}, err
}
