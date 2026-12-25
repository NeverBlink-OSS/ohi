---
title: Validating data
description: Check JSON, YAML, Python or RDF data against a LinkML schema with a generated JSON Schema, Pydantic classes or SHACL shapes.
head:
  - tag: title
    content: 'Validate data against a LinkML schema | ohi LinkML'
---

`ohi linkml validate` checks schemas, not data. To check data, generate a validator from your
schema. The examples use `person.yaml` from
[Write your first schema](/docs/getting-started/first-steps/).

## Check JSON and YAML files

Generate a JSON Schema, then check a file with any JSON Schema validator, such as
[check-jsonschema](https://check-jsonschema.readthedocs.io/):

```shell
ohi linkml to json-schema --to person.schema.json person.yaml
pip install check-jsonschema
check-jsonschema --schemafile person.schema.json bob.json
```

For a `bob.json` with `{"age": "old"}`, it reports that `name` is a required property and that
`old` is not of type `integer`.

## Check Python objects

Generate Pydantic classes. Loading data checks it:

```shell
ohi linkml to pydantic --to person.py person.yaml
```

```python
from person import Person

ada = Person.model_validate_json('{"name": "Ada", "age": 36}')
print(ada.name)  # Ada

Person.model_validate_json('{"age": "old"}')  # raises pydantic.ValidationError
```

## Check RDF data

Generate SHACL shapes, then check RDF data with any SHACL validator, such as
[pySHACL](https://github.com/RDFLib/pySHACL):

```shell
ohi linkml to shacl --to person.shacl.ttl person.yaml
pip install pyshacl
pyshacl -s person.shacl.ttl bob.ttl
```

For this `bob.ttl`, it prints `Conforms: False`, with a message for the missing `name` and one for
the `age` that isn't an integer:

```turtle title="bob.ttl"
PREFIX person: <https://example.org/person/>

person:bob a person:Person ;
  person:age "old" .
```

## What isn't checked

The JSON Schema and the Pydantic classes don't check every constraint, such as `rules` or
`unique_keys`. See the
[Pydantic limitations](/docs/generators/pydantic/#limitations).
