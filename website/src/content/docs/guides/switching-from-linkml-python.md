---
title: Switching from LinkML-Python
description: Find the ohi LinkML command for each LinkML-Python command, such as linkml-lint, gen-json-schema and gen-pydantic.
head:
  - tag: title
    content: 'Switch from LinkML-Python | ohi LinkML'
---

ohi LinkML reads the same LinkML schemas as LinkML-Python, so only the commands change. For
example, instead of `gen-json-schema person.yaml`, run:

```shell
ohi linkml to json-schema person.yaml
```

Like the `gen-*` commands, it prints the output. Add `--to` to write it to a file.

## Commands

| LinkML-Python | ohi LinkML |
| --- | --- |
| `linkml-lint` | [`ohi linkml validate`](/docs/guides/validation/) |
| `gen-json-schema` | [`ohi linkml to json-schema`](/docs/generators/json-schema/) |
| `gen-graphql` | [`ohi linkml to graphql`](/docs/generators/graphql/) |
| `gen-shacl` | [`ohi linkml to shacl`](/docs/generators/shacl/) |
| `gen-jsonld-context` | [`ohi linkml to jsonld-context`](/docs/generators/jsonld-context/) |
| `gen-owl` | [`ohi linkml to owl`](/docs/generators/owl/) |
| `gen-ossie` | [`ohi linkml to ossie`](/docs/generators/ossie/) |
| `gen-pydantic` | [`ohi linkml to pydantic`](/docs/generators/pydantic/) |
| `gen-typescript` | [`ohi linkml to typescript`](/docs/generators/typescript/) |
| `gen-java` | [`ohi linkml to java`](/docs/generators/java/) |
| `gen-rust` | [`ohi linkml to rust`](/docs/generators/rust/) |
| `gen-doc` | [`ohi linkml to docs`](/docs/generators/docs/) |
| `gen-erdiagram` | [`ohi linkml to er-diagram`](/docs/generators/er-diagram/) |
| `gen-linkml` | [`ohi linkml to linkml`](/docs/generators/linkml/) |
| `schemauto import-owl` | [`ohi linkml from owl`](/docs/importers/owl/) |
| `schemauto import-shacl` | [`ohi linkml from shacl`](/docs/importers/shacl/) |

The options are different. They are on each command's page.

ohi LinkML doesn't check data, so it has no `linkml-validate`. See
[Validating data](/docs/guides/validating-data/).

## What isn't supported yet

ohi LinkML doesn't support every feature yet, such as arrays or rules. See
[Implementation differences](/docs/implementation-differences/).
