---
title: Welcome to ohi LinkML
description: A fast, cross-platform LinkML implementation - validate schemas and generate code, ontologies and more.
---

[ohi LinkML](https://github.com/NeverBlink-OSS/ohi) is a fast implementation of [LinkML](https://linkml.io/) that can be run from the terminal, used as library or tried in your browser.

Open the [playground](https://linkml.ohi.dev/playground/) to try it without installing anything or [install ohi LinkML](/docs/getting-started/install/).

## Basic concepts

### Schema

A LinkML schema defines the structure of your data: its classes (such as `Person`), their slots (the fields of a class, such as `name` and `age`) and
the types those slots accept. You write it in YAML.

```yaml title="person.yaml"
id: https://example.org/person
name: person
prefixes:
  linkml: https://w3id.org/linkml/
imports:
  - linkml:types

classes:
  Person:
    attributes:
      name:
        range: string
        required: true
      age:
        range: integer
```

ohi LinkML [validates](/docs/guides/validation/) schemas for structural and logical problems before you
generate anything from them.

### Generator

A generator turns a LinkML schema into another format. For example, you can turn the schema above
into a JSON Schema, Python classes, TypeScript types, an OWL ontology or a SHACL shapes graph -
all from the same source.

```shell
ohi linkml to json-schema person.yaml
ohi linkml to pydantic person.yaml
ohi linkml to owl person.yaml
```

See [all generators](/docs/generators/).

### Importer

An importer turns an existing ontology or schema into a LinkML schema.
You can bring in OWL, SHACL, Apache Ossie and Neo4j ontology models.
See [all importers](/docs/importers/).

## Choose where to start

- **[Schemas](/docs/guides/validation/)** - validation, CURIEs, imports, slot inheritance and more.
- **[Generators](/docs/generators/)** - JSON Schema, OWL, Pydantic, TypeScript, Java, Kotlin, Rust and more.
- **[Importers](/docs/importers/)** - bring in OWL, SHACL, Ossie and Neo4j ontologies as LinkML.
- **[Python bindings](/docs/python-bindings/)** - use ohi LinkML from Python, C and C++.
- **[Implementation differences](/docs/implementation-differences/)** - where ohi LinkML differs from LinkML-Python.
- **[Benchmarks](/docs/benchmarks/)** - how fast ohi LinkML is compared to LinkML-Python.
