---
title: Validating schemas in CI
description: Check LinkML schemas on every push and pull request with the GitHub Action or the ohi CLI, and fail the build when a schema has problems.
head:
  - tag: title
    content: 'Validate LinkML schemas in CI with GitHub Actions | ohi LinkML'
---

Validate your schemas on every push and pull request, so problems are found before they are
merged.

## Use the GitHub Action

Add this workflow to your repository, with `files` set to where your schemas are:

```yaml title=".github/workflows/linkml.yml"
name: linkml
on: [push, pull_request]
jobs:
  validate:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: NeverBlink-OSS/linkml-scala-action@v0.19.3
        with:
          files: "schemas/**/*.yaml"
```

The step fails if a schema has a fatal problem or an error, and shows the problems on the pull
request. To also fail on warnings, add `strict: true` under `with:`.

The action's version is the ohi LinkML version it runs. See the
[releases](https://github.com/NeverBlink-OSS/linkml-scala-action/releases) for the latest.

## Use another CI system

Install ohi and validate your schemas in the same step, since the installer adds `ohi` to the
`PATH` of that shell only:

```shell
. <(curl --proto '=https' --tlsv1.2 -sSfL https://ohi.dev/install.sh)
ohi linkml validate --strict schemas/*.yaml
```

To pin the version, set [`LINKML_SCALA_VERSION`](/docs/getting-started/install/#installer-settings),
such as `LINKML_SCALA_VERSION=v0.19.3`.
