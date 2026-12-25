---
title: Using an ontology from ohi.dev
description: Download an ontology from ohi.dev as a LinkML schema, import it into your own schema and reuse its classes.
head:
  - tag: title
    content: 'Use an ontology from ohi.dev in a LinkML schema | ohi LinkML'
---

Build on an ontology from [ohi.dev](https://ohi.dev) instead of writing every class yourself.
This guide uses [DCAT 3](https://ohi.dev/o/w3c/dcat@3), which describes data catalogs.

## Download the ontology

```shell
ohi get w3c/dcat@3 --format linkml-yaml --to ontologies
```

This saves DCAT in LinkML YAML under `ontologies/w3c/dcat/`, in a folder named after its
[revision](https://ohi.dev/docs/reference/revisions/), such as `3-revision-2026-12-21`. Without
`--to`, it goes to `.ohi`, which ohi keeps out of Git. With `--to`, you can commit the file with
your schema.

## Import it

Add the file to `imports`, without the `.yaml` extension, and use its classes like your own:

```yaml title="catalog.yaml" {8,13}
id: https://example.org/catalog
name: catalog
description: Datasets published by a city.
prefixes:
  linkml: https://w3id.org/linkml/
imports:
  - linkml:types
  - ontologies/w3c/dcat/3-revision-2026-12-21/dcat.linkml

classes:
  CityDataset:
    description: A dataset published by a city.
    is_a: Dataset
    tree_root: true
    attributes:
      district:
        description: The district the dataset is about.
        range: string
```

Use your folder name in place of `3-revision-2026-12-21`. `CityDataset` inherits the slots of
DCAT's `Dataset`.

## Validate it

```shell
ohi linkml validate catalog.yaml
```
