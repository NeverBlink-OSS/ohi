---
title: ohi LinkML documentation
description: Guides for ohi LinkML, a LinkML implementation for the JVM, browsers, Python and native code.
---

[ohi LinkML](https://github.com/NeverBlink-OSS/ohi) is a cross-platform implementation of [LinkML](https://linkml.io/).
It validates LinkML schemas and generates JSON Schema, SHACL, OWL, Pydantic, TypeScript and more from them.
It runs as a native command-line tool, on the JVM, in Node.js and the browser, and from Python, C, C++, Rust and .NET.

To try it without installing anything, open the [playground](https://linkml.ohi.dev/playground/).
To install the CLI, see the [install guide](https://ohi.dev/docs/getting-started/install/). For the libraries, see the [README](https://github.com/NeverBlink-OSS/ohi/blob/main/README.md#libraries).

## Schemas

- [Validating schemas](/docs/validation/): severity levels, exit codes and the JSON report.
- [URIs and CURIEs](/docs/curies/): how prefixes and CURIEs are resolved.
- [Import maps](/docs/import-maps/): loading imported schemas from somewhere else.
- [Inherited slots and `slot_usage`](/docs/slot-usage-inheritance/): how metaslots from several places are combined.
- [Property graph modeling (LPG)](/docs/property-graphs/): modeling a property graph, and generating Neo4j and Ossie models from it.

## Using ohi LinkML

- [Python bindings](/docs/python-bindings/): the Python package, and the C ABI for C and C++.
- [Rust bindings](/docs/rust-bindings/): the Rust crate.
- [.NET bindings](/docs/dotnet-bindings/): the NuGet package.
- [Chaining converters](/docs/chaining/): importing a document and generating another format from it in one step.
- [Verifying downloads](/docs/verifying-downloads/): checking checksums and build provenance of releases.

## Generators and importers

- [All generators](/docs/generators/) and [all importers](/docs/importers/).
- [OWL generator](/docs/generators/owl/) and [OWL importer](/docs/importers/owl/).
- [SHACL generator](/docs/generators/shacl/) and [SHACL importer](/docs/importers/shacl/).
- [Pydantic](/docs/generators/pydantic/): Python classes for your data.
- [TypeScript](/docs/generators/typescript/): TypeScript types for your data.
- [Java](/docs/generators/java/): Java classes for your data.
- [Kotlin](/docs/generators/kotlin/): Kotlin data classes for your data, on every Kotlin platform.
- [C#](/docs/generators/csharp/): C# records for your data, without NuGet packages.
- [Rust](/docs/generators/rust/): a Rust crate for your data, with optional Python bindings.
- [Ossie generator](/docs/generators/ossie/) and [Ossie importer](/docs/importers/ossie/): how LinkML and Apache Ossie map to each other.
- [Neo4j ontology generator](/docs/generators/neo4j-ontology/) and [Neo4j ontology importer](/docs/importers/neo4j-ontology/): how LinkML and Neo4j's Ontology Graph Specification map to each other.
- [OKF](/docs/generators/okf/): the schema as an Open Knowledge Format bundle for agents.

## Reference

- [Implementation differences](/docs/implementation-differences/): where ohi LinkML differs from LinkML-Python.
- [Benchmarks](/docs/benchmarks/): how fast ohi LinkML is compared to LinkML-Python.
