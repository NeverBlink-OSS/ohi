<div align="center">

<img alt="ohi.dev" src="./ohi/docs/src/assets/ohi-logo-readme.webp" width="400">

<br>
<br>

[![CLI release](https://img.shields.io/github/v/release/NeverBlink-OSS/ohi?style=flat-square&logo=github&logoColor=white&label=release&color=blue)](https://github.com/NeverBlink-OSS/ohi/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/NeverBlink-OSS/ohi/test.yml?branch=main&style=flat-square&logo=githubactions&logoColor=white&label=CI)](https://github.com/NeverBlink-OSS/ohi/actions/workflows/test.yml)
[![License](https://img.shields.io/github/license/NeverBlink-OSS/ohi?style=flat-square&color=blue)](LICENSE)
[![GitHub stars](https://img.shields.io/github/stars/NeverBlink-OSS/ohi?style=flat-square&logo=github&logoColor=white&label=stars&color=yellow)](https://github.com/NeverBlink-OSS/ohi/stargazers)
[![Discord](https://img.shields.io/discord/1333391881404420179?style=flat-square&logo=discord&logoColor=white&label=Discord&color=5865F2)](https://discord.gg/HGksVAJ6ss)
<br>
[![PyPI](https://img.shields.io/pypi/v/ohi-sdk?style=flat-square&logo=pypi&logoColor=white&label=PyPI)](https://pypi.org/project/ohi-sdk/)
[![npm](https://img.shields.io/npm/v/@neverblink/ohi?style=flat-square&logo=npm&logoColor=white&label=npm)](https://www.npmjs.com/package/@neverblink/ohi)
[![crates.io](https://img.shields.io/crates/v/ohi-sdk?style=flat-square&logo=rust&logoColor=white&label=crates.io)](https://crates.io/crates/ohi-sdk)
[![Maven Central](https://img.shields.io/maven-central/v/eu.neverblink.ohi/ohi-sdk?style=flat-square&logo=apachemaven&logoColor=white&label=Maven%20Central)](https://central.sonatype.com/artifact/eu.neverblink.ohi/ohi-sdk)

**[Website](https://ohi.dev)** | **[Docs](https://ohi.dev/docs/)** | **[LinkML Docs](https://linkml.ohi.dev/docs/)** | **[Playground](https://linkml.ohi.dev/playground/)** | **[Contributing](CONTRIBUTING.md)** | **[Discord](https://discord.gg/HGksVAJ6ss)**

**The package manager for ontologies, and a fast LinkML toolkit, in one native command-line tool.**

</div>

---

ohi helps you find, download and manage ontologies. **ohi LinkML** helps you write, check and convert
[LinkML](https://linkml.ohi.dev/) schemas. Both ship as one native binary for Linux, macOS and Windows,
with libraries for Python, JavaScript/TypeScript, Rust, C/C++ and the JVM.

- 📚 **1000+ ontologies** in one catalog at [ohi.dev](https://ohi.dev), searchable by name, prefix or IRI
- 🧩 **Dependencies included:** ohi downloads the ontologies your ontology builds on
- 🔄 **Many formats:** OWL, RDFS, SHACL, LinkML, Apache Ossie and Neo4j ontology models
- 🛠️ **LinkML converters** to JSON Schema, SHACL, OWL, RDFS, JSON-LD, Pydantic, TypeScript, Java, Scala, Rust, GraphQL, Frictionless, Markdown, Mermaid, Apache Ossie and Neo4j, and from OWL, Apache Ossie and Neo4j
- 📦 **Libraries** for [Python, JavaScript/TypeScript, Java and other JVM languages, Rust, and C/C++](#libraries)
- 🤖 **Ready for AI agents:** a [plugin](.agents/README.md) for Claude Code and Codex, plus [llms.txt](https://ohi.dev/llms.txt)
- ⚡ **60–180x faster** than LinkML-Python ([benchmarks](https://linkml.ohi.dev/docs/benchmarks/))
- 🆓 **Free and open source** under the Apache 2.0 license

## Table of contents

For more, see the [documentation](https://ohi.dev/docs/).

1. [Install](#install)
2. [Getting started with ontologies](#getting-started-with-ontologies)
3. [Getting started with LinkML](#getting-started-with-linkml)
4. [Libraries](#libraries)
5. [Community integrations](#community-integrations)
6. [Contributing](#contributing)
7. [Support & contacts](#support--contacts)
8. [Show your support](#show-your-support)
9. [FAQ](#faq)
10. [License](#license)

## Install

On Linux, macOS, or Windows with Git Bash, MSYS2, Cygwin or WSL:

```shell
. <(curl -sSfL https://ohi.dev/install.sh)
ohi version
```

In PowerShell:

```powershell
irm https://ohi.dev/install.ps1 | iex
ohi version
```

With Homebrew:

```shell
brew install neverblink-oss/tap/ohi
```

Read the scripts before running them: [install.sh](cli/install.sh), [install.ps1](cli/install.ps1).
For other ways to install (mise, manual download, the JAR) and how to verify a download, see
**[the install guide](https://ohi.dev/docs/getting-started/install/)**.

## Getting started with ontologies

Find an ontology on [ohi.dev](https://ohi.dev) and download it:

```shell
ohi search foaf
ohi get foaf/foaf --format owl-turtle
```

Leaving out the version gets the latest one. To get an exact version, add it: `foaf/foaf@2014-01-14`.

Or record the ontologies your project depends on, so anyone can download the same files later:

```shell
ohi init
ohi add w3c/prov-o@2013 --format owl-turtle
ohi sync   # on another machine, after cloning
```

`ohi.yaml` lists what you asked for, and `ohi.lock.json` lists the exact files and their checksums.
Commit both. See **[the ohi docs](https://ohi.dev/docs/)** for the
[first-ontology walkthrough](https://ohi.dev/docs/getting-started/first-ontology/),
[projects](https://ohi.dev/docs/guides/projects/) and the [full CLI reference](https://ohi.dev/docs/reference/cli/).

## Getting started with LinkML

[LinkML](https://linkml.ohi.dev/) is a YAML-based language that lets you model your data or domain once:

```yaml
classes:
  Person:
    is_a: Agent
    slots:
      - name
      - email
```

ohi LinkML turns it into code, ontologies and schemas your tools already use:

```shell
ohi linkml validate model.yaml
ohi linkml to json-schema model.yaml
ohi linkml to shacl model.yaml
ohi linkml from owl ontology.ttl   # turn an OWL ontology into LinkML
```

It tells you exactly what is wrong with your schema, and where:

![LinkML schema validation in the CLI](./website/src/assets/validate.gif)

- **Runs everywhere.** Native binaries, the JVM, Node.js, the browser (no install – try the [playground](https://linkml.ohi.dev/playground/)), Python, and C, C++ or Rust.
- **Fast.** [60–180x faster](https://linkml.ohi.dev/docs/benchmarks/) than LinkML-Python, even on very large schemas.
- **Consistent.** Every generator is tested against the same [set of LinkML models](https://github.com/NeverBlink-OSS/ohi/tree/main/tests/resources/models).

Run `ohi linkml --help` for the full list of generators and importers, or read
**[the LinkML docs](https://linkml.ohi.dev/docs/)**.

## Libraries

| Language | ohi LinkML | ohi |
|---|---|---|
| Python | [`neverblink-linkml`](https://linkml.ohi.dev/docs/python-bindings/) | [`ohi-sdk`](https://ohi.dev/docs/reference/sdks/) |
| JavaScript / TypeScript | [`@neverblink/linkml`](generator/npm/README.md) | [`@neverblink/ohi`](https://ohi.dev/docs/reference/sdks/) |
| JVM (Scala, Java, Kotlin) | [Maven Central](https://central.sonatype.com/namespace/eu.neverblink.linkml), [Javadoc](https://javadoc.io/doc/eu.neverblink.linkml/generator_3/latest/index.html) | [`eu.neverblink.ohi:ohi-sdk`](https://ohi.dev/docs/reference/sdks/): [Maven Central](https://central.sonatype.com/artifact/eu.neverblink.ohi/ohi-sdk), [Javadoc](https://javadoc.io/doc/eu.neverblink.ohi/ohi-sdk/latest/index.html) |
| C, C++ | [Shared library](https://linkml.ohi.dev/docs/python-bindings/#how-it-works) from [Releases](https://github.com/NeverBlink-OSS/ohi/releases/latest) | – |
| Rust | [`neverblink-linkml`](https://linkml.ohi.dev/docs/rust-bindings/) | [`ohi-sdk`](https://ohi.dev/docs/reference/sdks/) |

## Community integrations

> Want to add your project? Open a pull request.

### AI and knowledge graphs

- [AWS Context](https://ohi.dev/docs/integrations/context/) – Give AWS Context business terms to describe your tables with
- [AWS Context Ontology Accelerator](https://ohi.dev/docs/integrations/context-ontology-accelerator/) – Load reference ontologies so COA reuses existing terms
- [Cognee](https://ohi.dev/docs/integrations/cognee/) – Give Cognee a fixed set of terms for the knowledge graphs it builds
- [NVIDIA Auto Ontology](https://ohi.dev/docs/integrations/auto-ontology/) – Match generated glossary terms to standard ontologies such as schema.org

### Graph databases

- [Neo4j (RDFLib)](https://ohi.dev/docs/integrations/neo4j/) – Load OWL ontologies into Neo4j with rdflib-neo4j

### Ontology tools

- [Open Ontologies](https://ohi.dev/docs/integrations/open-ontologies/) – Check and reason over standard OWL ontologies
- [Protégé](https://ohi.dev/docs/integrations/protege/) – Import standard ontologies into your own ontology

### CI and coding agents

- [GitHub Action](https://github.com/NeverBlink-OSS/linkml-scala-action) – Validate and generate LinkML schemas in CI
- [Agent plugin](.agents/README.md) – Teach Claude Code, Codex and other coding agents to use ohi

<!-- TODO: add integrations built by other people here as they come in. -->

## Contributing

Contributions are welcome and highly appreciated. To get started, check out the
[contributing guidelines](CONTRIBUTING.md). Contributors need to sign our
[Contributor License Agreement](CLA.md). The project follows our [Code of Conduct](CODE_OF_CONDUCT.md).

Missing an ontology? [Request it](https://github.com/NeverBlink-OSS/ohi-index/issues/new?template=ontology-request.yml)
or [contribute it](https://ohi.dev/docs/guides/contributing-ontologies/) to the
[ohi index](https://github.com/NeverBlink-OSS/ohi-index).

## Support & contacts

- 💬 Have questions? Join our [Discord](https://discord.gg/HGksVAJ6ss).
- 🐛 Found a bug or want a feature? Check the [existing issues](https://github.com/NeverBlink-OSS/ohi/issues) or [open a new one](https://github.com/NeverBlink-OSS/ohi/issues/new/choose).
- ✉️ Anything else? Email us at [contact@neverblink.eu](mailto:contact@neverblink.eu).

## Show your support

> [!NOTE]
> ⭐ If you like ohi, consider [giving it a star](https://github.com/NeverBlink-OSS/ohi) – it helps others find the project!

If you're using ohi, consider adding the ohi badge to your project's `README.md`:

[![ohi](https://img.shields.io/badge/ontologies-ohi.dev-FFCA28?style=flat-square)](https://ohi.dev)

```markdown
[![ohi](https://img.shields.io/badge/ontologies-ohi.dev-FFCA28?style=flat-square)](https://ohi.dev)
```

...or `README.rst`:

```rst
.. image:: https://img.shields.io/badge/ontologies-ohi.dev-FFCA28?style=flat-square
    :target: https://ohi.dev
    :alt: ohi
```

...or, as HTML:

```html
<a href="https://ohi.dev"><img src="https://img.shields.io/badge/ontologies-ohi.dev-FFCA28?style=flat-square" alt="ohi"></a>
```

## FAQ

**What is ohi?**

A free, open-source ontology package manager. It finds ontologies on [ohi.dev](https://ohi.dev),
downloads them in the format you need, and records the exact versions your project uses.

**How is ohi related to ohi LinkML?**

They ship in one command-line tool. ohi manages ontologies, and `ohi linkml` writes, checks and
converts LinkML schemas. ohi LinkML was formerly called LinkML-Scala.

**What platforms does ohi support?**

Linux, macOS and Windows, as a native binary. It also runs on the JVM, in Node.js and in the browser.
See the [install guide](https://ohi.dev/docs/getting-started/install/).

**Can a downloaded ontology change later?**

No. A file on ohi.dev never changes after it is published, so a project with a committed
`ohi.lock.json` gets the same files every time.

**Can I use the ontologies in my own project?**

Usually yes, but check each ontology's license first. Each ontology's page on ohi.dev shows its
license and how to credit its authors.

**Can AI agents use ohi?**

Yes. Install the [ohi plugin](.agents/README.md) for Claude Code or Codex, or point any assistant at
[ohi.dev/llms.txt](https://ohi.dev/llms.txt).

More answers in the [full FAQ](https://ohi.dev/docs/faq/).

## License

ohi is licensed under the Apache License 2.0. See [LICENSE](LICENSE) for details.

ohi is developed and maintained by [NeverBlink](https://neverblink.eu).

----

*This work has been supported by the HEDGE-IoT project grant number 101136216 funded by the European Commission as part of the Horizon Europe Framework Programme. However, views and opinions expressed are those of the authors only and do not necessarily reflect those of the European Union or the European Climate, Infrastructure and Environment Executive Agency. Neither the European Union nor the granting authority can be held responsible for them.*
