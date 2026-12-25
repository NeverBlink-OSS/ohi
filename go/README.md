# linkml

Go bindings for [ohi LinkML](https://linkml.ohi.dev): load and lint LinkML schemas, and generate
JSON Schema, SHACL, OWL, RDFS, Pydantic, TypeScript, Java, Scala, Rust, Go and more from them. The
package calls the ohi LinkML shared library, so there is no JVM and no process per schema.

```shell
go get github.com/NeverBlink-OSS/ohi-go/linkml
```

```go
schema, err := linkml.LoadFile("model.yaml", nil)
if err != nil {
	return err
}
defer schema.Close()
jsonSchema, err := schema.JsonSchema(nil)
shacl, err := schema.Shacl(&linkml.ShaclGeneratorOptions{Open: linkml.Ptr(true)})
```

The package includes the library for Linux (glibc), macOS and Windows on x86-64 and ARM64, so you
don't need a C compiler. To link to an installed library with cgo instead, use the build tag
`ohi_linkml_cgo`.

See <https://linkml.ohi.dev/docs/go-bindings/> for more.

## License

Apache-2.0
