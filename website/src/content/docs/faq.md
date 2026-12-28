---
title: Frequently asked questions
description: 'Answers to common questions about ohi LinkML: installing it, validating LinkML schemas, generating code, converting OWL to LinkML and using it with AI agents.'
sidebar:
  label: FAQ
head:
  - tag: title
    content: 'FAQ: ohi LinkML, a fast LinkML toolkit | ohi LinkML'
---

Short answers to common questions about ohi LinkML. Each answer links to the page with the
details. If your question is not answered here, ask on [Discord](https://discord.gg/HGksVAJ6ss).

## About ohi LinkML

### What is ohi LinkML?

ohi LinkML is a free, open-source implementation of [LinkML](https://linkml.io/). It checks LinkML
schemas for problems and turns them into code, schemas and ontologies, such as JSON Schema,
Pydantic, TypeScript, OWL and SHACL. It can also turn OWL, SHACL, Apache Ossie and Neo4j
ontologies into LinkML. You can use ohi LinkML from the command line as `ohi linkml`, from code
through its [libraries](#can-i-use-ohi-linkml-from-code), in the
[playground](https://linkml.ohi.dev/playground/) or through an
[AI agent](#how-can-an-ai-agent-use-ohi-linkml).

### What is LinkML?

LinkML, the Linked Data Modeling Language, is a way to describe the structure of your data in
YAML: its classes, their slots and the types those slots accept. You write the schema once, and
generators turn it into the formats your tools read. See [Basic concepts](/docs/#basic-concepts)
for an example.

### Do I need Python to use ohi LinkML?

No. ohi LinkML is a single native binary for Linux, macOS and Windows. It also runs on the JVM, in
Node.js and in the browser. If you work in Python, the [Python bindings](/docs/python-bindings/)
call the same native library, so you don't need the `linkml` Python package either.

### How is ohi LinkML different from LinkML-Python?

LinkML-Python is the reference implementation of LinkML. ohi LinkML is an alternative that needs no
Python, runs in more places and is much faster. It handles some features better, such as
`union_of`, language strings and imports, but doesn't support a few others yet, such as arrays and
rules. See [Implementation differences](/docs/implementation-differences/).

### How fast is ohi LinkML?

On 11 real-world schemas, ohi LinkML generated SHACL and JSON Schema 64.6 to 181.2 times faster
than LinkML-Python on average. The exact speedup depends on the generator, and on whether the
process was started for each run or kept running. See [Benchmarks](/docs/benchmarks/).

### Is ohi LinkML free and open source?

Yes. ohi LinkML is open source under the Apache 2.0 license, and the code is on
[GitHub](https://github.com/NeverBlink-OSS/ohi). If ohi LinkML is useful to you,
[give it a star on GitHub](https://github.com/NeverBlink-OSS/ohi) so others can find it too.

### Who makes ohi LinkML?

ohi LinkML is built and maintained by [NeverBlink](https://neverblink.eu), who also make
[ohi](https://ohi.dev/docs/) and [ohi.dev](https://ohi.dev).

### How is ohi LinkML related to ohi?

They are packaged into one command-line tool. ohi helps you find, download and manage ontologies,
and ohi LinkML, under `ohi linkml`, helps you write, check and convert LinkML schemas. ohi has its
own docs at [ohi.dev/docs](https://ohi.dev/docs/).

### What happened to LinkML-Scala?

LinkML-Scala is the old name of ohi LinkML. The `linkml-scala` command and `linkml-scala.jar` are
deprecated and will be removed in 0.20. Use `ohi linkml` instead: `linkml-scala validate model.yaml`
becomes `ohi linkml validate model.yaml`, and `linkml-scala generate json-schema model.yaml`
becomes `ohi linkml to json-schema model.yaml`.

## Getting started

### How do I install ohi LinkML?

ohi LinkML comes with ohi. On macOS, Linux, or Windows with Git Bash or WSL, run
`. <(curl --proto '=https' --tlsv1.2 -sSfL https://ohi.dev/install.sh)`. In PowerShell, run
`irm https://ohi.dev/install.ps1 | iex`. With Homebrew, run `brew install neverblink-oss/tap/ohi`.
Then run `ohi version` to check that it worked. [Install ohi LinkML](/docs/getting-started/install/)
covers other ways to install, such as mise, a manual download or the Java JAR.

### How do I update ohi LinkML?

If you installed ohi with the install command, run it again. It downloads the latest release,
checks its checksum and replaces your current `ohi`. If you installed it with Homebrew, run
`brew upgrade ohi`. If your scripts or code depend on ohi's commands, read the
[release notes](https://github.com/NeverBlink-OSS/ohi/releases) before you update.

### Can I try ohi LinkML without installing anything?

Yes. The [playground](https://linkml.ohi.dev/playground/) runs ohi LinkML in your browser. You can
write a schema, check it and generate other formats from it, or turn an ontology into LinkML.

### How do I validate a LinkML schema?

Run `ohi linkml validate schema.yaml`. It lists every problem it finds, each marked as fatal, error
or warning. The command fails if the schema has a fatal problem or an error. Add `--strict` to fail
on warnings too. See [Validating schemas](/docs/guides/validation/).

### How do I generate code from a LinkML schema?

Run `ohi linkml to <generator> schema.yaml`, for example `ohi linkml to pydantic schema.yaml` for
Python classes or `ohi linkml to json-schema schema.yaml` for a JSON Schema. The output is printed,
or saved to a file with `--to <file>`. See [all generators](/docs/generators/), or
[Write your first schema](/docs/getting-started/first-steps/) for a walkthrough.

### How do I convert an OWL ontology to LinkML?

For an ontology on [ohi.dev](https://ohi.dev), you usually don't need to convert anything: download
it as LinkML, such as `ohi get w3c/dcat@3 --format linkml-yaml`. To convert your own OWL ontology
or RDFS vocabulary, in Turtle or N-Triples, run `ohi linkml from owl --to schema.yaml ontology.ttl`.
Add `--list-not-imported` to see what couldn't be converted. See the
[OWL importer](/docs/importers/owl/) and [all importers](/docs/importers/).

### Can I use ohi LinkML from code?

Yes. ohi LinkML has libraries for:

- Python: [`neverblink-linkml`](/docs/python-bindings/) on PyPI
- JavaScript and TypeScript: [`@neverblink/linkml`](https://www.npmjs.com/package/@neverblink/linkml) on npm
- Java, Scala, Kotlin and other JVM languages: [`eu.neverblink.linkml`](https://central.sonatype.com/namespace/eu.neverblink.linkml) on Maven Central
- Rust: [`neverblink-linkml`](/docs/rust-bindings/) on crates.io
- C and C++: the [shared library](/docs/python-bindings/#how-it-works) from
  [GitHub Releases](https://github.com/NeverBlink-OSS/ohi/releases/latest)

### How do I check that a download is genuine?

Release files on GitHub come with SHA-256 checksums and build provenance. npm packages have
provenance, and Maven Central artifacts are signed with PGP. See
[Verifying downloads](/docs/getting-started/verifying-downloads/) for the commands.

## Schemas

### Do my LinkML-Python schemas work with ohi LinkML?

ohi LinkML reads the same LinkML schemas as LinkML-Python, but doesn't support a few features yet:
arrays, rules, enum inheritance and dynamic enums. Default values and computed values are only
partly supported. Run `ohi linkml validate` on your schema to find any problems. See
[Implementation differences](/docs/implementation-differences/).

### How do I load imported schemas from local files?

Use an import map: a JSON file that says where to load each import from, such as
`{"https://example.org/units/": "deps/units/"}`. Pass it with `--import-map`, for example
`ohi linkml validate --import-map imports.json schema.yaml`. You don't need to change the schema.
See [Import maps](/docs/guides/import-maps/).

### How do I check my LinkML schemas in CI?

Run `ohi linkml validate --strict schema.yaml`. It exits with code `1` if the schema has any
problem, including warnings, so the build fails. On GitHub, you can also use the
[GitHub Action](https://github.com/NeverBlink-OSS/linkml-scala-action) to validate and generate
LinkML schemas.

### Which commands and options does ohi LinkML have?

See the [CLI reference](/docs/getting-started/cli-reference/) for every command, or run
`ohi linkml --help`. Each generator and importer page lists its own options.

## AI agents

### How can an AI agent use ohi LinkML?

Install the [ohi plugin](https://github.com/NeverBlink-OSS/ohi/tree/main/.agents), which teaches
coding agents such as Claude Code and Codex to write, validate, import and generate LinkML schemas
with `ohi linkml`. In Claude Code, run `claude plugin marketplace add NeverBlink-OSS/ohi` and then
`claude plugin install ohi@ohi`. In Codex, run `codex plugin marketplace add NeverBlink-OSS/ohi`
and then `codex plugin add ohi@ohi`. The plugin only contains instructions, so you need `ohi`
0.18.7 or newer installed. Then ask the agent in plain words, for example to write a schema for
your data and generate Pydantic classes from it.

### How can I give an AI assistant up-to-date information about ohi LinkML?

Point it at [linkml.ohi.dev/docs/llms.txt](https://linkml.ohi.dev/docs/llms.txt) for an overview,
and at [linkml.ohi.dev/docs/llms-full.txt](https://linkml.ohi.dev/docs/llms-full.txt) for the full
docs as plain text. [llms-small.txt](https://linkml.ohi.dev/docs/llms-small.txt) is a shorter
version of the docs, for assistants that can only read a little.

## Help

### Where can I get help or report a problem?

Ask questions on [Discord](https://discord.gg/HGksVAJ6ss). To report a bug or ask for a feature,
use the [issue templates on GitHub](https://github.com/NeverBlink-OSS/ohi/issues/new/choose). For
other questions, email [contact@neverblink.eu](mailto:contact@neverblink.eu).

### How do I cite ohi LinkML?

Cite the paper
[LinkML-Scala: a Robust, Fast, and Portable Implementation of LinkML](https://arxiv.org/abs/2607.22335),
along with the software itself, using the metadata in
[CITATION.cff](https://github.com/NeverBlink-OSS/ohi/blob/main/CITATION.cff).

### How can I support ohi LinkML?

The easiest way is to [star ohi on GitHub](https://github.com/NeverBlink-OSS/ohi). You can also
report bugs, or send code changes as described in
[CONTRIBUTING.md](https://github.com/NeverBlink-OSS/ohi/blob/main/CONTRIBUTING.md). And
[join our Discord](https://discord.gg/HGksVAJ6ss) to share feedback and become part of our
community.
