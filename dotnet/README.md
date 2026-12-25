# NeverBlink.LinkML

.NET bindings for [ohi LinkML](https://linkml.ohi.dev): load and lint LinkML schemas, and generate
JSON Schema, SHACL, OWL, RDFS, C#, TypeScript, Pydantic, Java, Rust and more from them. The package
runs the ohi LinkML shared library, so there is no JVM and no process per schema.

```shell
dotnet add package NeverBlink.LinkML
```

```csharp
using NeverBlink.LinkML;

using var schema = Schema.LoadFile("model.yaml");
Console.WriteLine(schema.JsonSchema());
Console.WriteLine(schema.Shacl(new() { Open = true }));
```

The package needs .NET 10 or later. It contains the shared library for Linux with glibc, macOS and
Windows, on x64 and arm64.

To use a library you built yourself, set `LINKML_SCALA_LIB` to it, or to the directory with it.

See <https://linkml.ohi.dev/docs/dotnet-bindings/> for more.

## License

Apache-2.0
