package linkml

import (
	"runtime"
	"testing"
	"time"
)

func TestSchemaThatIsNeverClosed(t *testing.T) {
	schema, err := LoadString("id: https://example.org/a\nname: a\n", nil)
	if err != nil {
		t.Fatal(err)
	}
	handle := schema.handle.Load()
	// The library returns an error for a handle that is released
	for deadline := time.Now().Add(10 * time.Second); time.Now().Before(deadline); {
		runtime.GC()
		_, err := call(func() result { return generate("linkml_graphql", handle, nil, false) })
		if err != nil {
			return
		}
		time.Sleep(time.Millisecond)
	}
	t.Error("the schema was not released")
}
