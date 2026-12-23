---
title: Find and inspect ontologies
description: Search ohi.dev, check a publication's files and download the format you need.
---

Use `ohi search` to find an ontology, then `ohi inspect` to see its files and dependencies.

## Search by name or topic

```sh
ohi search dcat
```

This finds DCAT, an ontology for data catalogs. Search shows each ontology once, at its latest
version. Each result shows its name, version, description and a link to its page on ohi.dev. Add
`--all-releases` to search every release. Put multiword queries in quotes, such as `"data catalog"`.

To browse a particular namespace, use a filter:

```sh
ohi search '*' --filter-by 'namespace:=w3c'
```

To browse a thematic area, filter by its domain. `ohi domains` lists the domains and their ids:

```sh
ohi domains
ohi search '*' --filter-by 'domains:=health-and-medicine'
```

Search shows five results per page. For more results, request another page, or more results per
page. This browses the second page of the catalog, with 20 results per page:

```sh
ohi search '*' --per-page 20 --page 2
```

## Inspect a publication

Use the ontology name and version from a search result:

```sh
ohi inspect w3c/dcat@3
```

Omit `@3` to inspect the latest version. You can also pass the publication URL shown by `search`.

Under **Versions**, `w3c/dcat@3 (latest)` comes first, followed by `w3c/dcat@2` and `w3c/dcat@1`.
Under **Files**, you'll find each artifact's filename, format and download URL. For example,
`dcat3.owl.ttl` contains OWL in Turtle (`owl-turtle`). Under **Dependencies**, you'll see
Dublin Core Terms, SKOS and PROV-O.

## Download a file

Use the ontology name and version from the result, with your chosen format:

```sh
ohi get w3c/dcat@3 --format owl-turtle
```

Without a project in the current directory, this saves
`.ohi/w3c/dcat/3-revision-2026-12-21/dcat.owl.ttl`. The folder name ends with the
[revision](/docs/reference/revisions/) you got, so yours may have a later date.
If `ohi.yaml` is present there, `get` uses its `download_dir`. Add `--to ./ontologies` to save
it under `ontologies/` instead. Omit `@3` to select the latest version.

To record this choice in a project and download its dependencies, follow
[Manage ontology projects](/docs/guides/projects/).
