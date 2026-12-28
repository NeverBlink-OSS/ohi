---
title: Write your first schema
description: Write a small LinkML schema, validate it, and generate a JSON Schema and Python classes from it.
---

We will write a schema for people, check it for problems, and generate a JSON Schema and Python
classes from it. You need [ohi installed](/docs/getting-started/install/).

## Write a schema

Save this as `person.yaml`. It is the schema from the [Welcome page](/docs/), with descriptions
and a tree root added:

```yaml title="person.yaml" ins={3,11,12,15,19}
id: https://example.org/person
name: person
description: People and their ages.
prefixes:
  linkml: https://w3id.org/linkml/
imports:
  - linkml:types

classes:
  Person:
    description: A person.
    tree_root: true
    attributes:
      name:
        description: The person's full name.
        range: string
        required: true
      age:
        description: The person's age in years.
        range: integer
```

It has one class, `Person`, with two slots: a required `name` and an optional `age`.
`linkml:types` brings in the built-in types, such as `string` and `integer`. `tree_root: true`
marks `Person` as the class of the top object in a document.

## Validate it

```shell
ohi linkml validate person.yaml
```

It prints `Schema is valid.` If the schema has problems, it lists them instead. See
[Validating schemas](/docs/guides/validation/) for more.

## Generate a JSON Schema

```shell
ohi linkml to json-schema person.yaml
```

This prints the JSON Schema. Each slot becomes a property:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "$id": "https://example.org/person",
  "$ref": "#/$defs/Person",
  "$defs": {
    "Person": {
      "title": "Person",
      "description": "A person.",
      "type": "object",
      "required": [
        "name"
      ],
      "properties": {
        "name": {
          "title": "name",
          "description": "The person's full name.",
          "type": "string"
        },
        "age": {
          "title": "age",
          "description": "The person's age in years.",
          "type": "integer"
        }
      },
      "additionalProperties": false
    }
  },
  "title": "person",
  "description": "People and their ages."
}
```

Use `--to person.schema.json` to save it to a file instead.

## Generate Python classes

```shell
ohi linkml to pydantic --to person.py person.yaml
```

This saves `person.py`, with a [pydantic](https://docs.pydantic.dev/) class for each class in the
schema. After the imports and the `LinkMLModel` base class, it has:

```python title="person.py"
class Person(LinkMLModel):
    """A person."""

    age: StrictInt | None = None
    """The person's age in years."""
    name: str
    """The person's full name."""
```

It needs Python 3.10 or later and pydantic 2.11 or later. Use it to load and check data:

```python
from person import Person

ada = Person.model_validate_json('{"name": "Ada", "age": 36}')
print(ada.name)  # Ada

Person.model_validate_json('{"age": "old"}')  # raises pydantic.ValidationError
```

The last call fails because `name` is missing and `age` isn't an integer.

## Next steps

- Generate other formats from the same schema, such as TypeScript, OWL or SHACL. See
  [all generators](/docs/generators/).
- Turn an existing ontology, such as OWL or SHACL, into a LinkML schema. See
  [all importers](/docs/importers/).
- Use ohi LinkML from code with the [Python bindings](/docs/python-bindings/) or
  [Rust bindings](/docs/rust-bindings/).
- Try schemas in the [playground](https://linkml.ohi.dev/playground/), with nothing to install.
