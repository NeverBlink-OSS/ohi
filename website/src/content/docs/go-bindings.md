---
title: Go bindings
description: The linkml Go package, which calls the ohi LinkML shared library from Go.
---

The Go package `linkml` calls the same native library as the [Python bindings](/docs/python-bindings/), so there's no JVM and no process per schema. It needs Go 1.24 or later.

To generate Go code from a schema, see the [Go generator](/docs/generators/go/) instead.

## Installation

```shell
go get github.com/NeverBlink-OSS/ohi-go/linkml
```

The versions are those of the ohi [releases](https://github.com/NeverBlink-OSS/ohi/releases).

## The library

The package includes the library for these platforms, so building your program doesn't need a C compiler. `CGO_ENABLED=0` and compiling for another platform work too.

| OS                          | Architectures        |
|-----------------------------|----------------------|
| Linux (glibc 2.28 or later) | x86-64, ARM64        |
| macOS 13 or later           | Apple silicon, Intel |
| Windows                     | x86-64, ARM64        |

On Linux, your program always needs glibc, even with `CGO_ENABLED=0`. It doesn't start on Alpine or in an image without a C library, such as `scratch`.

The library makes your program 4 to 7 MB larger. On the first call, the package writes it to `ohi-linkml` in the [user's cache directory](https://pkg.go.dev/os#UserCacheDir), with a folder for each version. Later runs use the same file, after checking its SHA-256. If the package can't write there, such as for a user without a home directory, it writes a temporary file on every run.

To use another library, such as one you built yourself, set `LINKML_SCALA_LIB` to the library file or its directory. It must be of the same release as the package. The first call fails if their versions of the C API differ.

### Linking with cgo

With the build tag `ohi_linkml_cgo`, the package links to an installed library instead. Use this if your program can't write or load files at run time, or if you install the library with your system. It needs a C compiler and pkg-config:

1. Download `ohi-linkml-lib-<platform>` from the [releases](https://github.com/NeverBlink-OSS/ohi/releases) and unpack it.
2. Set `PKG_CONFIG_PATH` to the unpacked folder, which has `ohi-linkml.pc`.
3. Build with the tag:

```shell
export PKG_CONFIG_PATH=$PWD/libohi-linkml-<version>-<platform>
CGO_LDFLAGS="-Wl,-rpath,$PKG_CONFIG_PATH/lib" go build -tags ohi_linkml_cgo
```

Your program then loads the library when it starts, from the folder given with `-rpath`. Leave that out if the library is in a folder that your system searches.

## Usage

```go
package main

import (
	"fmt"
	"log"

	"github.com/NeverBlink-OSS/ohi-go/linkml"
)

func main() {
	schema, err := linkml.LoadFile("model.yaml", nil)
	if err != nil {
		log.Fatal(err)
	}
	defer schema.Close()

	shacl, err := schema.Shacl(&linkml.ShaclGeneratorOptions{Open: linkml.Ptr(true)})
	if err != nil {
		log.Fatal(err)
	}
	fmt.Println(shacl)

	for _, issue := range schema.Report().Issues(linkml.SeverityWarning) {
		fmt.Println(issue.Message())
	}
}
```

The API follows the [Python bindings](/docs/python-bindings/#the-api):

- `LoadFile`, `LoadString` and `LoadPath` load a schema.
- `LoadOwl`, `LoadOssie` and `LoadNeo4jOntology` import an ontology, and `LoadShacl` SHACL shapes. `NotImported` returns what could not be imported.
- Each generator is a method of `Schema` with its own options struct, such as `JsonSchemaGeneratorOptions`. Pass `nil` for the defaults.
- The options structs are made by the [Go generator](/docs/generators/go/) from [`model/converter`](https://github.com/NeverBlink-OSS/ohi/tree/main/model/converter). Optional fields are pointers, which `linkml.Ptr` makes from a value. A field without a value has the default of the option.
- Generators that write several files return a map of file name to content.
- `Close` releases a schema. A schema that is never closed is released after the garbage collector finds it.

Reports and build info are maps, and `Stats` returns `any`, in the shape of the LinkML models in [`model/`](https://github.com/NeverBlink-OSS/ohi/tree/main/model).

### Errors

A schema with fatal problems gives a `*LoadError`, which has the validation report. A schema or document that can't be converted gives a `*ConversionError`, which has the issue. Get them with `errors.As`:

```go
var failure *linkml.LoadError
if errors.As(err, &failure) {
	for _, issue := range failure.Report.Issues() {
		fmt.Println(issue.Severity(), issue.Message())
	}
}
```

### Goroutines

All functions and methods can be called from several goroutines at once. The calls into the library run one at a time.

## Building it yourself

You need JDK 17+, clang and Go. Then:

```shell
./mill-native nativelib.native.goTest
```

That builds the library and runs the tests in `go/` against it. `nativelib.native.goCgoTest` does the same with cgo, and also needs pkg-config.
