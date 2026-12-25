# Scala classes generated from LinkML, in JS (experiment)

The Scala generator turns a LinkML schema into Scala case classes, and Scala.js compiles them to
JS. This bridge lets JS code read these objects, create new ones, and call functions written in
Scala. The LinkML metamodel is a schema too, so JS code can also create and change schemas.

This is an experiment to improve how LinkML works with JS. LinkML is a good code generation
framework, so the bridge is generated from the schema, without another code generator. It is not
part of the CLI or the published npm package, and it may change or be removed.

## Your own schema

`example/library.yaml` is a complete example, with functions written in Scala. This writes its JS
package to `out/jsbridge/example/jsPackage.dest`:

```bash
./mill jsbridge.example.jsPackage
```

```js
import * as lb from "example-bridge/library";

const library = new lb.Library({ name: "City library", books: [{ isbn: "1", title: "Dune" }] });
lb.search({ library, query: "dune" }).matches[0].title;
lb.findBook({ library, isbn: "2" }); // throws a NotFoundException, with the NotFound in `error`
```

For another schema, add a module like `example` to `package.mill`. It runs this command, which
writes the Scala classes, `<Schema>Bridge.scala` with the Scala side of the bridge, and
`<module>.d.ts` with the TypeScript types:

```bash
./mill jsbridge.gen.run schema.yaml out/bridge my.pkg my_module my.pkg.MyFunctions generate
```

The arguments are the schema, the output directory, the Scala package, the name of the JS module,
the Scala object with the functions (or `-` for none), and `generate` to write the Scala classes
too.

## Creating and copying objects

The objects are the Scala objects themselves, and cannot be changed. `copy` makes a changed copy.
This example uses the classes of the metamodel, from `./mill jsbridge.metamodel.jsPackage`:

```js
import { ClassDefinition, SchemaDefinition } from "linkml-bridge/metamodel";

const person = new ClassDefinition({
  name: "Person",
  attributes: { id: { identifier: true }, age: { range: "integer" } },
});
const schema = new SchemaDefinition({
  id: "https://example.org/people",
  name: "people",
  prefixes: { linkml: "https://w3id.org/linkml/" },
  imports: ["linkml:types"],
  classes: [person],
});
const changed = schema.copy({ classes: [person.copy({ description: "A person" })] });
console.log(JSON.stringify(changed, null, 2)); // JSON is also YAML, so this is a schema file
```

- An object in a field can be an instance or a plain object with its fields.
- A field that is left out or `undefined` gets its default, or keeps its value in `copy`. `null`
  removes the value of an optional field.
- A wrong name or type throws a `TypeError` that states the field:
  `Book.pages: expected a 32-bit integer, got "3"`.
- `x instanceof Loan` works for abstract classes and mixins too.
- `x.equals(y)` compares the fields, and `x === y` whether they are the same object.
- `JSON.stringify(x)` writes LinkML data, and `Book.fromJSON(JSON.parse(text))` reads it.

| LinkML | JS value | Also accepted |
|---|---|---|
| `string`, `integer`, `float`, `double`, `boolean` | the same | |
| `decimal` | string, so that no digits are lost | number |
| URIs, CURIEs, dates and times | string | |
| enum | string, such as `"fiction"`, which is also the constant `Genre.fiction` | |
| reference to an object | its identifier | |
| `langstring` | string, or an object from language to text | |
| `linkml:Any` | plain JS value, as in JSON | |
| multivalued slot | frozen array | any iterable |
| slot inlined as a dict | read-only `Map` | `Map`, plain object, or any iterable of the objects |
| slot without a value | `undefined`, or `false` for a boolean | `null` |

## How it works

Scala.js compiles a case class to a JS class, and Scala and JS share one heap. So there is nothing
to wrap or copy, and no handles to release. When the module loads, the bridge adds a getter for each
field to the prototype of the compiled class.

Other designs were tried first:

- `@JSExport` on the fields of the generated classes. It would change the classes for everyone who
  uses them, and JS code would get a Scala `Option`, `Seq` or `Map` from most fields.
- A wrapper object around each Scala object. It needs a `WeakMap` for `===` to work, which made
  reading about twice as slow.
- A JS `Proxy` around each Scala object. It was more than ten times as slow.

A list or dict becomes an array or a `Map` when JS first reads it. Scala collections can't change,
so later reads return the same array or `Map`. When JS passes it back, Scala gets the original
collection.

The Scala.js linker can shorten the names of Scala members, for example to `r`, which could also be
the name of a slot. It never uses a name that a class exports with `@JSExport`, so the generated
code exports the name of each slot. When the module loads, the bridge checks for clashes and throws
an error if it finds one.

## Benchmark

`bench/bench.js` on a machine with 8 cores, with Node 24.22:

| Operation | Bridge | Plain JS objects |
|---|---|---|
| Read 3 fields of a slot definition | 11 ns | 3 ns |
| Read a list field | 14 ns | 1 ns |
| Make a `Book` of 5 fields, with checks | 0.7 µs | |
| `copy` a `SlotDefinition` (more than 100 fields) | 1.4 µs | |
| Write a `Book` to JSON / read it | 1.1 µs / 0.7 µs | |
| Import the metamodel | 0.1 s | |

The metamodel is 0.34 MB gzipped, and the package of the example schemas 0.29 MB.

## Limits

- Only types are checked, not a `pattern`, a `minimum_value` or the format of a date.
- `Object.keys(x)` and `{...x}` give the internal fields of Scala.js. Use `x.toObject()`.
- A class of the bridge cannot be extended in JS.
- Classes of two schemas can only be used together if they are linked together, as modules of one
  package.
- The Scala generator gives a slot with `any_of` ranges the type `String`, so the bridge does too.
  Objects and numbers in such a slot are refused.
- If a class has subclasses but no type designator, a field with that class as its range doesn't
  accept objects of the subclasses.
- JSON has decimals as numbers, so `toJSON` can lose digits.
- `fromJSON` ignores the extra keys of a class with `extra_slots`, and they are not written back.
- The keys of a dict are always strings, also when the identifier is an integer.
- `SchemaView` is not bridged. JS code gets a schema as it is written, without imports, inherited
  slots and `slot_usage` applied, and cannot read YAML.

## Layout

| Path | What it is |
|---|---|
| `generator/.../jsbridge/` | `JsBridgeGenerator` and the names it uses, `JsBridgeRenamer`. |
| `jsbridge/runtime/` | The Scala code that is the same for every schema. |
| `jsbridge/js/bridge.d.ts` | The TypeScript types that every package uses. |
| `jsbridge/gen/` | A small JVM program that runs the generators on a schema. |
| `jsbridge/example/` | Example schemas, and functions written in Scala. |
| `jsbridge/tests/` | Tests for Node, and `usage.ts`, which is checked with `tsc`. |
| `jsbridge/catalog/` | The bridge of the models of the test model catalogue. |
| `jsbridge/bench/` | The benchmark above. |

```bash
./mill jsbridge.test           # needs Node.js 24 and npm
./mill jsbridge.catalog.test   # every catalogue model without `opt_in`
```
