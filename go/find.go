//go:build !ohi_linkml_cgo

package linkml

import (
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"runtime"
)

// environmentVariable is the library to load instead of the embedded one: the file or its directory.
const environmentVariable = "LINKML_SCALA_LIB"

// embeddedLibrary is the library compressed with gzip, and the SHA-256 of the uncompressed library
// in hexadecimal. A released package has a file for each platform that sets them. They are empty in
// a checkout of the ohi repository and on other platforms.
var embeddedLibrary struct {
	gzip   []byte
	sha256 string
}

// findLibrary returns the path of the library, and a function to call after loading it. If it is
// the embedded library, it is written to disk first.
func findLibrary() (path string, loaded func(), err error) {
	if given := os.Getenv(environmentVariable); given != "" {
		path, err = givenLibrary(given)
		return path, func() {}, err
	}
	if len(embeddedLibrary.gzip) == 0 {
		return "", nil, fmt.Errorf(
			"this package has no ohi LinkML library for %s/%s: set %s to the library file or its "+
				"directory",
			runtime.GOOS, runtime.GOARCH, environmentVariable,
		)
	}
	if path, loaded, err = extractLibrary(); err != nil {
		return "", nil, fmt.Errorf("could not write the ohi LinkML library to disk: %w", err)
	}
	return path, loaded, nil
}

func givenLibrary(given string) (string, error) {
	path, err := filepath.Abs(given)
	if err != nil {
		return "", err
	}
	info, err := os.Stat(path)
	if err == nil && info.IsDir() {
		path = filepath.Join(path, libraryName())
		_, err = os.Stat(path)
	}
	if err != nil {
		return "", fmt.Errorf("%s does not point to an ohi LinkML library: %w", environmentVariable, err)
	}
	return path, nil
}

// extractLibrary writes the embedded library to the user's cache directory, unless it is there
// already. If that directory can't be used, it writes to the directory for temporary files.
func extractLibrary() (path string, loaded func(), err error) {
	cache, err := os.UserCacheDir()
	if err == nil {
		if path, err = extractTo(versionDir(cache)); err == nil {
			return path, func() {}, nil
		}
	}
	path, loaded, tempErr := extractToTemp()
	if tempErr != nil {
		return "", nil, errors.Join(err, tempErr)
	}
	return path, loaded, nil
}

// versionDir returns the directory for the embedded library. Its name has the hash, so programs
// with different versions of the library don't share a file.
func versionDir(parent string) string {
	return filepath.Join(parent, "ohi-linkml", embeddedLibrary.sha256)
}

// extractTo writes the embedded library to a directory, unless it is there already.
func extractTo(dir string) (string, error) {
	path := filepath.Join(dir, libraryName())
	if isEmbeddedLibrary(path) {
		return path, nil
	}
	// Other users can't write to a new directory, because this program runs the code in it
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return "", err
	}
	reader, err := gzip.NewReader(bytes.NewReader(embeddedLibrary.gzip))
	if err != nil {
		return "", err
	}
	file, err := os.CreateTemp(dir, "*.tmp")
	if err != nil {
		return "", err
	}
	defer os.Remove(file.Name())
	_, err = io.Copy(file, reader)
	if err = errors.Join(err, file.Close()); err != nil {
		return "", err
	}
	if !isEmbeddedLibrary(file.Name()) {
		return "", errors.New("the embedded library is damaged")
	}
	// Other programs see either no library or the whole one
	if err := os.Rename(file.Name(), path); err != nil && !isEmbeddedLibrary(path) {
		// Windows can't replace a library that another program has loaded
		return "", err
	}
	return path, nil
}

// isEmbeddedLibrary returns whether a file has the same content as the embedded library.
func isEmbeddedLibrary(path string) bool {
	file, err := os.Open(path)
	if err != nil {
		return false
	}
	defer file.Close()
	hash := sha256.New()
	if _, err := io.Copy(hash, file); err != nil {
		return false
	}
	return hex.EncodeToString(hash.Sum(nil)) == embeddedLibrary.sha256
}
