# neverblink-linkml

Rust bindings for [ohi LinkML](https://linkml.ohi.dev): load and lint LinkML schemas, and generate
JSON Schema, SHACL, OWL, RDFS, Pydantic, TypeScript, Java, Scala, Rust and more from them. It runs
the ohi LinkML shared library, so there is no JVM and no process per schema.

```rust
let schema = ohi_linkml::load_file("model.yaml", &Default::default())?;
println!("{}", schema.json_schema(&Default::default())?);
let shacl = schema.shacl(&ohi_linkml::ShaclGeneratorOptions {
    open: true,
    ..Default::default()
})?;
```

## The shared library

The build downloads the library of this release from GitHub and checks its SHA-256. It needs a
glibc Linux, macOS or Windows target, on x86_64 or arm64.

The crate finds the library at run time in this order:

1. `LINKML_SCALA_LIB`: the library, or the directory holding it.
2. Next to the executable. The build copies it next to the binaries in `target/`, so ship it
   beside your binary.
3. Where the build downloaded it.

To use a library you already have, or to build offline, set `LINKML_SCALA_LIB` when building and
turn off the `download` feature.

The library takes calls from one thread only, so the crate makes them all from a thread of its own.
Every function can be called from any thread, but the calls run one at a time.

See <https://linkml.ohi.dev/docs/rust-bindings/> for more.

## License

Apache-2.0
