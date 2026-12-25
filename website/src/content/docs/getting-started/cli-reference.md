---
title: CLI reference
description: Every ohi LinkML command, with its arguments and shared options.
---

Run `ohi linkml --help` for the command overview, or `ohi linkml <command> --help` for a
command's options. You need [ohi installed](/docs/getting-started/install/).

| Command | Purpose |
| --- | --- |
| [`validate`](#validate) | Check schemas for problems. |
| [`to <generator>`](#generators) | Turn a schema into another format. |
| [`from <importer>`](#importers) | Turn another format into a schema. |
| [`version`](#version) | Print the installed version. |

## validate

`ohi linkml validate [options] <input-file>...`

Checks one or more schemas for problems. `lint` is another name for the same command.

```shell
ohi linkml validate person.yaml
```

| Option | Effect |
| --- | --- |
| `--format <terminal\|plain\|json>` | Report format. Default `terminal`. |
| `--strict` | Also fail on warnings. |
| `--import-map <file>` | Load imported schemas from other locations. See [Import maps](/docs/guides/import-maps/). |

The command fails if a schema has a fatal problem or an error. See
[Validating schemas](/docs/guides/validation/).

## Generators

`ohi linkml to <generator> [options] <input-file>`

Turns one schema into another format.

```shell
ohi linkml to json-schema --to person.schema.json person.yaml
```

Every generator has these options:

| Option | Effect |
| --- | --- |
| `-o`, `--to <path>` | Write to this file or folder. Without it, the output is printed. |
| `--import-map <file>` | Load imported schemas from other locations. See [Import maps](/docs/guides/import-maps/). |

The other options are on each generator's page.

`scala`, `java` and `okf` write several files, so `--to` is a folder. Without `--to`, they print
each file after a `// FILE <name>` line. `frictionless`, `rust` and `docs` write a folder unless
`--to` ends in `.json`, `.rs` or `.md`.

### Schemas

| Command | Output |
| --- | --- |
| [`to json-schema`](/docs/generators/json-schema/) | A JSON Schema |
| [`to graphql`](/docs/generators/graphql/) | A GraphQL schema |
| [`to frictionless`](/docs/generators/frictionless/) | A Frictionless Data Package |
| [`to shacl`](/docs/generators/shacl/) | SHACL shapes |
| [`to jsonld-context`](/docs/generators/jsonld-context/) | A JSON-LD context |

### Ontologies

| Command | Output |
| --- | --- |
| [`to owl`](/docs/generators/owl/) | An OWL 2 ontology |
| [`to rdfs`](/docs/generators/rdfs/) | An RDF Schema (RDFS) vocabulary |
| [`to ossie`](/docs/generators/ossie/) | An Apache Ossie ontology |
| [`to neo4j-ontology`](/docs/generators/neo4j-ontology/) | A Neo4j ontology model |
| [`to okf`](/docs/generators/okf/) | An Open Knowledge Format (OKF) bundle |

### Code

| Command | Output |
| --- | --- |
| [`to pydantic`](/docs/generators/pydantic/) | Python classes based on pydantic |
| [`to typescript`](/docs/generators/typescript/) | TypeScript types |
| [`to java`](/docs/generators/java/) | Java classes, one file per class and enum |
| [`to kotlin`](/docs/generators/kotlin/) | Kotlin data classes, in one file |
| [`to rust`](/docs/generators/rust/) | A Rust crate |
| [`to scala`](/docs/generators/scala/) | Scala classes |

### Docs

| Command | Output |
| --- | --- |
| [`to docs`](/docs/generators/docs/) | Markdown documentation |
| [`to er-diagram`](/docs/generators/er-diagram/) | A Mermaid entity relationship diagram |

### Schema tools

| Command | Output |
| --- | --- |
| [`to linkml`](/docs/generators/linkml/) | The materialized, derived LinkML schema |
| [`to stats`](/docs/generators/stats/) | Statistics about the schema |
| [`to translation`](/docs/generators/translation/) | Translation dictionaries in JSON |

## Importers

`ohi linkml from <importer> [options] <input-file>`

Turns one file in another format into a LinkML schema.

```shell
ohi linkml from owl ontology.ttl --to schema.yaml
```

| Command | Input |
| --- | --- |
| [`from owl`](/docs/importers/owl/) | An OWL ontology or RDFS vocabulary |
| [`from shacl`](/docs/importers/shacl/) | SHACL shapes |
| [`from ossie`](/docs/importers/ossie/) | An Apache Ossie ontology |
| [`from neo4j-ontology`](/docs/importers/neo4j-ontology/) | A Neo4j ontology model |

Every importer has these options:

| Option | Effect |
| --- | --- |
| `-o`, `--to <file>` | Write to this file. Without it, the schema is printed. |
| `--format <yaml\|json>` | Format of the schema. Default `yaml`. |
| `--full-uris` | Write URIs in full, instead of as CURIEs. |
| `--schema-id <uri>` | The `id` of the schema. The default depends on the importer. |
| `--list-not-imported` | List what could not be imported. |
| `--import-report <file>` | Write what could not be imported to this file, as JSON. |

The other options are on each importer's page.

### Import and generate in one step

Add `to <generator>` after the input file. Options before `to` go to the importer, options after
it to the generator:

```shell
ohi linkml from owl ontology.ttl --schema-id https://example.org/s to shacl -o shapes.ttl
```

`--to`, `--format` and `--full-uris` only work after `to`, and `--import-map` doesn't work at
all. See [Chaining converters](/docs/guides/chaining/).

## version

`ohi linkml version [--format <terminal|json>]`

Prints the installed ohi version and the versions of its key components. It's the same as
`ohi version`. Default format is `terminal`.

## Exit code

Every command exits with `0` when it succeeds and `1` when it fails.
