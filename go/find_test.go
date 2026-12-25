//go:build !ohi_linkml_cgo

package linkml

import (
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"testing"
)

// TestMain runs the tests with an empty cache, so that they don't write to the cache of the user.
func TestMain(m *testing.M) {
	dir, err := os.MkdirTemp("", "ohi-linkml-test-")
	if err != nil {
		panic(err)
	}
	os.Setenv(cacheVariable(), dir)
	code := m.Run()
	// Windows can't remove a library that is loaded
	os.RemoveAll(dir)
	os.Exit(code)
}

// embed makes the package have a library with this content, for one test.
func embed(t *testing.T, content string) {
	t.Helper()
	before := embeddedLibrary
	t.Cleanup(func() { embeddedLibrary = before })
	var compressed bytes.Buffer
	writer := gzip.NewWriter(&compressed)
	writer.Write([]byte(content))
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256([]byte(content))
	embeddedLibrary.gzip = compressed.Bytes()
	embeddedLibrary.sha256 = hex.EncodeToString(sum[:])
	t.Setenv(environmentVariable, "")
}

// cacheVariable is the environment variable that [os.UserCacheDir] uses.
func cacheVariable() string {
	switch runtime.GOOS {
	case "windows":
		return "LocalAppData"
	case "darwin":
		return "HOME"
	default:
		return "XDG_CACHE_HOME"
	}
}

func checkLibrary(t *testing.T, content string) string {
	t.Helper()
	path, loaded, err := findLibrary()
	if err != nil {
		t.Fatal(err)
	}
	defer loaded()
	if got, err := os.ReadFile(path); err != nil || string(got) != content {
		t.Fatalf("%s has %q, %v", path, got, err)
	}
	return path
}

func TestExtractToCache(t *testing.T) {
	cache := t.TempDir()
	t.Setenv(cacheVariable(), cache)
	embed(t, "library")
	path := checkLibrary(t, "library")
	if !strings.HasPrefix(path, cache) {
		t.Errorf("%s is not in the cache", path)
	}
	before, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if again := checkLibrary(t, "library"); again != path {
		t.Errorf("got %s, then %s", path, again)
	}
	if after, err := os.Stat(path); err != nil || !os.SameFile(before, after) {
		t.Errorf("the library was written again: %v", err)
	}
	if files, err := os.ReadDir(filepath.Dir(path)); err != nil || len(files) != 1 {
		t.Errorf("files left: %v, %v", files, err)
	}
	embed(t, "other version")
	if other := checkLibrary(t, "other version"); other == path {
		t.Error("two versions have the same file")
	}
}

func TestExtractReplacesAChangedFile(t *testing.T) {
	t.Setenv(cacheVariable(), t.TempDir())
	embed(t, "library")
	path := checkLibrary(t, "library")
	if err := os.WriteFile(path, []byte("changed"), 0o600); err != nil {
		t.Fatal(err)
	}
	checkLibrary(t, "library")
}

func TestExtractWithoutACache(t *testing.T) {
	// A file, so no directory can be made in it
	file := filepath.Join(t.TempDir(), "file")
	if err := os.WriteFile(file, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	t.Setenv(cacheVariable(), file)
	embed(t, "library")
	path := checkLibrary(t, "library")
	if _, err := os.Stat(path); err == nil && runtime.GOOS != "windows" {
		t.Errorf("%s was not removed", path)
	}
}

func TestExtractInParallel(t *testing.T) {
	t.Setenv(cacheVariable(), t.TempDir())
	embed(t, strings.Repeat("library", 100_000))
	var group sync.WaitGroup
	for range 20 {
		group.Add(1)
		go func() {
			defer group.Done()
			if path, _, err := findLibrary(); err != nil || !isEmbeddedLibrary(path) {
				t.Errorf("%s, %v", path, err)
			}
		}()
	}
	group.Wait()
}

func TestDamagedLibrary(t *testing.T) {
	t.Setenv(cacheVariable(), t.TempDir())
	embed(t, "library")
	embeddedLibrary.sha256 = strings.Repeat("0", 64)
	if path, _, err := findLibrary(); err == nil || !strings.Contains(err.Error(), "is damaged") {
		t.Errorf("%s, %v", path, err)
	}
}

func TestGivenLibrary(t *testing.T) {
	embed(t, "library")
	dir := t.TempDir()
	file := filepath.Join(dir, libraryName())
	t.Setenv(environmentVariable, dir)
	if path, _, err := findLibrary(); err == nil {
		t.Errorf("found %s in an empty directory", path)
	}
	if err := os.WriteFile(file, []byte("given"), 0o600); err != nil {
		t.Fatal(err)
	}
	for _, given := range []string{dir, file} {
		t.Setenv(environmentVariable, given)
		if path := checkLibrary(t, "given"); path != file {
			t.Errorf("%s gives %s", given, path)
		}
	}
}

func TestPlatformWithoutALibrary(t *testing.T) {
	embed(t, "library")
	embeddedLibrary.gzip = nil
	if path, _, err := findLibrary(); err == nil || !strings.Contains(err.Error(), environmentVariable) {
		t.Errorf("%s, %v", path, err)
	}
}
