# The Python bridge on the test model catalogue

The bridge, both backends, run on every model of the test model catalogue
(`tests/resources/models/`): the 99 models that `ModelCatalogue.all` returns. The 8 opt-in models,
`kitchenSink` among them, are not included.

```bash
PYBRIDGE_PYTHON=/path/to/venv/bin/python ./mill-native pybridge.catalog.native.catalogTest --tb=no
```

`pybridge.catalog.gen` generates the Scala classes, the Scala side of the bridge, and both Python
backends for each model, with the prefix `cat_<path>`, so that all 99 can share one library,
`libpybridge_catalog.so`. `catalog/tests/test_catalog.py` then checks, for each model and on each
backend:

- the generated module imports;
- each valid JSON instance builds with `model_validate` on the tree root class, `model_dump()` gives
  the same data back, building again from that dump gives an equal object with the same hash, and no
  handle leaks. In the comparison, None, `[]` and `{}` count as absent, decimals as floats, and a
  `false` that the data doesn't have is dropped (see "Optional booleans" below);
- each invalid JSON instance is rejected. If it is accepted, the test is reported as xfail.

## Summary

| Stage | Result |
|---|---|
| Generate (Scala, ctypes Python, C extension) | 99 of 99 |
| Compile the C extensions (`-Wall`) | 99 of 99, no warnings |
| Compile the generated Scala with Scala Native | 99 of 99, after one fix (below) |
| Link one library with all 99 | 39 s, 1.2 GB peak, 4 MB `.so` |
| Import the module | 99 of 99 |
| Valid instances that round trip | 113 of 139 (52 before the changes below) |
| Invalid instances rejected | 69 of 128 (59 accepted) |

**ctypes and the C extension give the same result for every one of the 366 tests.**

## Fixed along the way

- **Imports in the generated Scala hid schema classes.** `<Schema>Bridge.scala` had
  `import scala.scalanative.unsafe.*`. A wildcard import takes precedence over classes of the same
  package in other files, so the enum `Size` of `booleanExpressions/anyOfEnums` resolved to
  `scala.scalanative.unsafe.Size` and the model didn't compile. The explicit import of `Bridge` had
  the same problem for a schema class named `Bridge`. Both are now aliased: `sn.CInt`,
  `@sn.exported`, `pb.handle`. The runtime classes the bridge uses (`Uri`, `LinkmlDate`, ...) are
  written with their full name, for the same reason.
- `PyBridgeOptions.prefix`, so that schemas with the same name can share a library.
- **Types the bridge could only read** (56 instances). Fields of types other than strings, numbers,
  booleans, enums and classes now cross the bridge as text, with a conversion on each side:

  | LinkML | Scala | Python reads | Python sends |
  |---|---|---|---|
  | `uri`, `curie`, `uriorcurie` | `Uri`, `Curie`, `UriOrCurie` | `str` | `str` |
  | a reference to an object | `Reference[X]` | its id, `str` or `int` | the id |
  | `date`, `time`, `datetime` | `LinkmlDate`, ... | `str` (ISO 8601) | `str`, or a `datetime` value |
  | `decimal` | `BigDecimal` | `Decimal` | `Decimal`, `int`, `float` or `str` |
  | `langstring` | `LocalizedText` | `str`, or a dict by language | the same |
  | a `union_of` of types | `String \| Int`, ... | the value | the value, which Scala checks against the union |
  | `linkml:Any` | `LinkmlAny` | any JSON value | any JSON value |

  A type derived with `typeof` is a Scala alias of its base, so it is now bridged as its base.
  Before, it was read-only. `float` fields now read back as the shortest decimal of the Scala
  `Float`, so `1.2` stays `1.2` instead of `1.2000000476837158`.
- **`model_copy()` and `None`.** A field the bridge still can't send (now only a type with no known base,
  or a union with a member that isn't a string, number or boolean)
  takes `None`, `[]` and `{}` as "left out", which is what `model_dump()` gives for it. Before,
  `model_copy()` failed on any class with such a field.
- **Type designators** (4 instances). `model_validate` reads the designator and builds the class it
  names, by name, URI or CURIE, as the designator's range says. So `Thing.model_validate({"type":
  "IntThing", "value": 123})` builds an `IntThing`, and a list of `Shape` dicts builds `Circle`s
  and `Rectangle`s. An unknown value, or a value naming a class that isn't the class or one of its
  subclasses, is a `ValueError`. A required designator that is missing is a `ValueError` too.

## What doesn't work

The 26 failed valid instances, by cause:

| Cause | Instances | Models |
|---|---:|---|
| 1. `any_of` slots, which the Scala generator types as `String` | 14 | `booleanExpressions/*` |
| 2. Dicts in compact or simple form | 12 | `inlines/*`, `listCardinality`, `treeRootAs/*Dict` |

### 1. `any_of` slots typed as `String` (14)

For `any_of` ranges (integer or boolean, a type or a class, several enums, ...), the Scala
generator types the field as `String`. The bridge follows the Scala type, so `{"value": 5}` fails
with "expected a string, got int", and `{"target": {"command": "stop"}}` with "expected a string,
got dict". This comes from the Scala generator, not the bridge. Converting `5` to `"5"` on the way
in would build the object, but `model_dump()` would then give `"5"` back.

### 2. Dicts in compact or simple form (12)

A slot inlined as a dict is a `Map[String, X]` in Scala. The bridge builds each value with
`X.model_validate(value)`. In the compact form, the identifier is the key and is not repeated in
the value, so the build fails with "missing argument 'id'". In the simple form, the value is a
single scalar rather than a dict ("expected X or a mapping, got str"). The bridge would need to know
the identifier slot of `X`, and, for the simple form, the one other slot, and fill them in from the
key. The same goes for `model_dump()` in the other direction.

`treeRootAs/compactDict` and `treeRootAs/simpleDict` are the same problem one level up: the whole
instance is a dict of roots. The bridge has no function to load a collection of roots, but the test
gets around that for `treeRootAs/list` and `treeRootAs/optional`.

### Optional booleans read as `false`

The Scala generator makes an optional `boolean` slot a `Boolean` with the default `false`, not an
`Option[Boolean]`. So the bridge can't tell "absent" from `false`: a field left out reads back as
`False`, and `model_dump()` has `false` where the data had nothing. The bridge takes `None` for such
a field as "left out", so data with `null` still loads. The catalogue test drops a `false` that the
data doesn't have before comparing.

### Invalid instances that are accepted (59)

The bridge checks Python types, required fields, unions of types, language strings, integer
references and type designators. The Scala case classes check nothing else. Patterns, lengths,
minimum and maximum values, date formats, `equals_string_in`, list cardinality, the boolean
expressions (`any_of`, `all_of`, `exactly_one_of`, `none_of`) and `slot_usage` changes to `required`
aren't enforced, so these instances build without an error:

| Models | Accepted | What isn't checked |
|---|---:|---|
| `booleanExpressions/*` | 29 | the boolean expressions |
| `constraints`, `constraintsOnTypes`, `typeDerivation` | 9 | patterns, minimum and maximum values |
| `equalsStringIn`, `cardinalityExplicit` | 8 | `equals_string_in`, list cardinality |
| `langString`, `identifiedLangString` | 4 | string length, also per language |
| `slotUsage/*` | 5 | `slot_usage` overrides |
| `unionOf` | 2 | patterns and minimum values on union members |
| `typed` | 1 | the date format (`"lastyear"` for a date) |
| `unionRange` | 1 | `any_of` on a slot of range `Any`, which Scala types as `LinkmlAny` |

43 were accepted before these changes. The number went up because instances that used to fail with
"cannot send" now reach Scala, which doesn't check their constraints either. pydantic would reject
most of these. The bridge would need to run the ohi validator, in Scala, on the object after
building it.

## Found in the Scala generator, outside the catalogue

`pybridge/example/types.yaml` uses every type of `linkml:types`. Two of them don't compile:
`objectidentifier` and `nodeidentifier` become the Scala types `ElementIdentifier` and
`NodeIdentifier`, which nothing defines. `ScalaGenerator.nonUnionTypeToRuntime` uses the LinkML
`base` as the Scala type when it doesn't know the runtime type. The example leaves these two out.

## Not covered

- **Functions.** 3 catalogue models declare functions. Their functions aren't bridged, as the
  catalogue has no Scala implementations for them.
- **Turtle and CSV instances.** Only the JSON instances are used.
- **The 8 opt-in models**, including `kitchenSink`.
