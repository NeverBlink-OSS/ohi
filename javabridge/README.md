# Java API for Scala classes generated from LinkML (experiment)

The Scala generator turns a LinkML schema into case classes. They work from Java, but not nicely:
you have to pass every constructor argument, wrap values in `scala.Option`, convert collections, and
write `Genre.Fiction$.MODULE$` for an enum value. This applies to the metamodel and the generator
options too, which custom generators in Java use.

`JavaBridgeDerivation` generates two things from the same schema. Builders make Scala values:

```java
import example.library.javaapi.BookBuilder;
import example.library.javaapi.Genre;

example.library.Book dune = BookBuilder.create()
    .isbn("1")
    .title("Dune")
    .genre(Genre.FICTION)
    .published(LocalDate.of(1965, 8, 1))
    .tags("desert", "spice")
    .build();

var sequel = BookBuilder.from(dune).isbn("2").title("Dune Messiah").sequelOf("1").build();
```

Wrappers read and change them, and look like the classes of the Java generator:

```java
import example.library.javaapi.Book;
import example.library.javaapi.Library;

Library library = Library.of(scalaLibrary);
for (Book book : library.getBooks().values()) {
  String kind = switch (book.getGenre()) {
    case FICTION -> "made up";
    case NON_FICTION, HISTORY -> "real";
  };
}
library.getBooks().get("1").getTags().add("classic");
scalaLibrary = library.toScala();         // has the new tag
```

It is an experiment. It is not part of the CLI or the published libraries, and it may change or be
removed. It also tries out generating code from a LinkML schema that would otherwise need macros or
other tools.

## What is generated

Everything is in the package `javaapi` next to the Scala classes, so that the wrappers can have the
same names as the Scala classes.

### Builders

`BookBuilder.create()` starts from the defaults of the schema, and `from(book)` from an existing
Scala value. `build()` returns a Scala value, and `buildWrapped()` returns it in its wrapper. Both
fail if a required field is not set.

- Setters take convenient types next to the Scala ones: `String` for texts, references, URIs and
  CURIEs, `java.time` for dates, `java.math.BigDecimal` for decimals, and the Java enums.
- A `union_of` type takes any `Object`, as in the wrappers. It becomes the first type of the union
  that it fits, and anything else is an error.
- A null or an empty `Optional` clears an optional field, and a null list or map is an empty one.
  Write `Optional.empty()` rather than a literal `null`, which doesn't say which overload is meant.
- Lists take a `Collection` or varargs, and `addTags` adds one element. Null elements are an error.
- Maps take a `Map`, or a `Collection`, which is then keyed by identifier. `addBooks(book)` adds one
  entry. Where the schema allows simple dicts, `addPrefixes("ex", "https://example.org/")` works too.
- A name that Java or the builder already uses gets an underscore at the end, as in `abstract_`.
- Objects inside other objects are Scala values, so pass `wrapper.toScala()` for a wrapper.

### Wrappers and enums

Names, getters, setters and types are those of the
[Java generator](../website/src/content/docs/generators/java.mdx). A field without a value is null,
lists and maps included. On top of that, there are two methods:

- `Book.of(scalaBook)` wraps a Scala value. For a class with subclasses it returns the right
  subclass. For a mixin that isn't abstract, the class to make new objects with has `Impl` at the
  end of its name. An enum has `of` too.
- `toScala()` returns the Scala value. It fails if a required field is null, or if the Scala class
  can't hold a value, such as a `Long` that is too big for an `Int`. The message has the path to the
  field, such as `Library.books: Book.pages: …`.

A wrapper converts a field when you first ask for it. The Scala value itself never changes.
`toScala()` returns the same value if you have changed nothing and read no texts, lists, maps or
objects. Otherwise it returns a new one, which reuses the parts that you haven't looked at.

In a map, an object whose key is null is converted with the key of its entry, so you don't have to
set it twice. This works for keys that are a `String` or a `Long`.

## Differences to the Java generator

These are differences of the wrappers. They come from the Scala classes:

- A new object has the defaults of the schema (`ifabsent`), which the Java generator doesn't support.
- An optional boolean is false instead of null, as the Scala classes don't keep the difference.
- A mixin is an interface, so that a field can hold any class with the mixin. The metamodel's
  `EnumExpression` is an interface too. Use `new EnumExpressionImpl()` to make one.
- Every class that is abstract in the schema is abstract in Java.
- The Scala classes don't look at `any_of`, so such a slot has the type of its `range`, not `Object`.
- If a class gives an inherited slot another alias, the getter and setter keep their names.
- There is nothing for reading and writing JSON, no `getExtraProperties()`, and there are no classes
  for whole documents or for the functions of a schema.

## Speed

Nanoseconds per operation with JDK 25 on an Intel i5-11400F, for lists, maps and arrays of 100
elements. "By hand" is Java code that uses the Scala classes and `CollectionConverters` directly.

| | Builder | Wrapper | Plain Scala | By hand |
|---|---:|---:|---:|---:|
| Build an object with 7 fields | 9.6 ± 0.1 | 35 ± 1 | 8.5 ± 0.3 | 8.8 ± 0.1 |
| Build a `SlotDefinition` | 163 ± 4 | 876 ± 8 | 157 ± 5 | |
| Change one field of a `SlotDefinition` | 170 ± 4 | 1113 ± 21 | 134 ± 4 | |
| Set a list | 41 ± 1 | 447 ± 6 | | 302 ± 3 |
| Set a map | 753 ± 8 | 1618 ± 23 | 5406 ± 210 | 4142 ± 54 |
| Read a list | | 575 ± 11 | 176 ± 1 | 138 ± 1 |
| Read a field of each object in a map | | 3681 ± 51 | 1224 ± 16 | |
| Wrap each object and read an integer | | 1084 ± 22 | 135 ± 2 | |
| Wrap each object and switch on an enum | | 1474 ± 25 | 75 ± 1 | |

- A builder holds Scala values, so building an object costs about the same as in plain Scala.
  Changing one field of a large class takes about a quarter longer. Maps are faster because
  they keep the order of the entries with Java's `LinkedHashMap`. Scala's `VectorMap` is slower to
  build.
- A wrapper is an extra object with an array of its fields, and converts them one by one. That makes
  it slower, most of all for a class with many fields, but it takes about a microsecond for a
  `SlotDefinition`. Use a builder where that matters.

## Running it

```bash
# Tests in Java, on two example schemas, the metamodel and the generator options
./mill javabridge.example.test

# For each model of the test model catalogue: converts an object of each class, and compares the
# getters and setters with those of the Java generator
./mill javabridge.catalog.test

# The benchmark, about three and a half minutes
./mill javabridge.bench.runJmh -prof gc
```

To generate the classes for another schema, call
`ScalaDeriveGenerator().generate(options, Seq(JavaBridgeDerivation))` with the same options as for
`ScalaGenerator`. `gen` has a small program that does it. The generated code needs
`javabridge.runtime`, and runs on the JVM only.

The generated code is Scala, not Java. This way it uses the types and defaults of the Scala classes
as they are, and can read fields whose names are Java keywords, such as `abstract`.

## Limits

- Loading a schema with `SchemaView`, and reading or writing data with a codec, are not generated
  from a schema, so they are as awkward as before.
- A wrapper is not thread-safe, even if you only read from it.
- Dates and times are text in Scala. A getter fails if the text isn't a valid date, or if a time has
  no offset. After a change to a list of times, all of its times are written in the same way, so
  `03:00:00.000Z` becomes `03:00:00Z`.
- Some concrete classes have subclasses but no type designator to tell them apart. A field for such a
  class takes only the class itself. A builder needs its case class there, such as `BoxImpl`, and
  `toScala()` of a wrapper fails for a subclass.
- Arrays passed to a builder as varargs are not copied, so don't change them afterwards.
- When you build a schema, write URIs in full: CURIEs are expanded when a schema is read, not when it
  is built in code.
