# linkml

Go bindings for [ohi LinkML](https://linkml.ohi.dev): load and lint LinkML schemas, and generate
JSON Schema, SHACL, OWL, RDFS, Pydantic, TypeScript, Java, Scala, Rust, Go and more from them. The
package calls the ohi LinkML shared library, so there is no JVM and no process per schema.

```go
schema, err := linkml.LoadFile("model.yaml", nil)
if err != nil {
	return err
}
defer schema.Close()
jsonSchema, err := schema.JsonSchema(nil)
shacl, err := schema.Shacl(&linkml.ShaclGeneratorOptions{Open: linkml.Ptr(true)})
```

The package uses cgo, and finds the library with pkg-config. See
<https://linkml.ohi.dev/docs/go-bindings/> for how to set that up, and for more about the API.

## License

Apache-2.0
