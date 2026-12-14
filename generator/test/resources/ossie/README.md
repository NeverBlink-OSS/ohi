# Apache Ossie ontology schema

`ontology.json` is the JSON Schema for Apache Ossie ontology definitions, taken verbatim from
[apache/ossie](https://github.com/apache/ossie) (`ontology/ontology.json`, spec version
`0.3.0.dev0`), at commit
[`c1a3318`](https://github.com/apache/ossie/commit/c1a33181c815852f059ce7986729612332240ff8).

`v0_3_0_dev0_2/` has the same two files from
[apache/ossie#850](https://github.com/apache/ossie/pull/850), at commit
[`66125f7`](https://github.com/apache/ossie/commit/66125f7a296bbb7a80796ebae24b9ab4b7d36be6). It
renames the `ontology` list to `concepts`, and a concept's `concept` key to `name`, but keeps the
version `0.3.0.dev0`.

Distributed under the Apache License 2.0, see `LICENSE`.

To update, replace both files and refresh the commit reference above:

```bash
base=https://raw.githubusercontent.com/apache/ossie/main
curl -fL $base/ontology/ontology.json -o generator/test/resources/ossie/ontology.json
curl -fL $base/core-spec/ossie-schema.json -o generator/test/resources/ossie/ossie-schema.json
```
