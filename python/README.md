# neverblink-linkml

Fast and robust [LinkML](https://linkml.ohi.dev/) schema validation and code generation for Python, backed by [ohi LinkML](https://github.com/NeverBlink-OSS/ohi) compiled to a native shared library.

## Install

```shell
pip install neverblink-linkml
```

## Usage

```python
import ohi_linkml

with ohi_linkml.load_file("model.yaml") as schema:
    print(schema.json_schema())
    print(schema.shacl())
    for issue in schema.issues(ohi_linkml.WARNING):
        print(issue["severity"], issue["message"])
```

`load_file()` will automatically resolve imports and parse the schema. You can reuse the `Schema` object for multiple generator calls, and it will automatically cache the parsed form of any imported schemas.

Generators available on a `Schema`: `json_schema()`, `shacl()`, `shacl_with_warnings()`, `rdfs()`, `jsonld_context()`,
`jsonld_context_with_warnings()`, `linkml()`,
`frictionless()`, `graphql()`, `typescript()`, `pydantic()`, `java()`, `kotlin()`, `csharp()`, `rust()`, `er_diagram()`, `docs()`, `okf()`, `translation()`,
`ossie()`, `neo4j_ontology()`, `neo4j_ontology_with_warnings()`, `owl()`, `scala()` and `stats()`,
plus `lint()` for validation. For how to use the classes
`pydantic()`, `java()`, `kotlin()`, `csharp()` and `rust()` generate, see the
[Pydantic](https://linkml.ohi.dev/docs/generators/pydantic/), [Java](https://linkml.ohi.dev/docs/generators/java/), [Kotlin](https://linkml.ohi.dev/docs/generators/kotlin/), [C#](https://linkml.ohi.dev/docs/generators/csharp/) and [Rust](https://linkml.ohi.dev/docs/generators/rust/) guides.

Going the other way, `ohi_linkml.load_ossie()` reads an Apache Ossie (incubating) ontology, `ohi_linkml.load_neo4j_ontology()` a Neo4j Ontology Graph Specification model, `ohi_linkml.load_owl()` an OWL ontology in Turtle or N-Triples, and `ohi_linkml.load_shacl()` SHACL shapes in Turtle or N-Triples. Each returns a `Schema`, the same as `load_file()`, and `schema.serialize()` writes it as LinkML. What could not be imported is in `schema.not_imported`: as lines in `"warnings"`, and as an `ImportReport` with one entry for each thing in `"report"`. The older `from_ossie()` and `from_owl()`, which return the schema as text, are deprecated.

To work from memory instead of the file system, use `load_string()` for a single schema or
`load_path()` when imports are involved:

```python
schema = ohi_linkml.load_path("model.yaml", {
    "model.yaml": "...",
    "person.yaml": "...",  # referenced via `imports: - person`
})
```

To load an import from another location without changing the schema, pass `import_map=`, a
mapping or the path of a JSON file:

```python
schema = ohi_linkml.load_file(
    "model.yaml",
    import_map={"https://example.org/units/": "deps/units/"},
)
schema = ohi_linkml.load_file("model.yaml", import_map="imports.json")
```

See [Import maps](https://linkml.ohi.dev/docs/import-maps/).

## Supported platforms

We provide both sdist (source distribution) and pre-built wheels for popular platforms (Linux, macOS, Windows, x86-64 and ARM64).

To build the package from source (sdist) you must have Java 17+ and Clang installed on your system. Please [open an issue](https://github.com/NeverBlink-OSS/ohi/issues/new) if you encounter any issues with the installation process.

## Documentation

- [Python bindings guide](https://linkml.ohi.dev/docs/python-bindings/)
  – all the options, and how the C ABI underneath works
- [ohi LinkML README](https://github.com/NeverBlink-OSS/ohi) – the CLI, the JVM library
  and the JavaScript library
- [Online playground](https://linkml.ohi.dev/playground/)

## License

Apache 2.0.
