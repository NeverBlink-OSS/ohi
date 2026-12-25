---
title: .NET bindings
description: The NeverBlink.LinkML NuGet package, which calls the ohi LinkML shared library from C# and other .NET languages.
---

The `NeverBlink.LinkML` package calls the same native library as the [Python bindings](/docs/python-bindings/), so there's no JVM and no process per schema.

## Installation

```shell
dotnet add package NeverBlink.LinkML
```

It needs .NET 10 or later, and contains the native library for:

| OS            | Architectures        |
|---------------|----------------------|
| Linux (glibc) | x64, ARM64           |
| macOS         | Apple silicon, Intel |
| Windows       | x64, ARM64           |

To use a library you built yourself, set `LINKML_SCALA_LIB` to it, or to the directory with it.

## Usage

```csharp
using NeverBlink.LinkML;

using var schema = Schema.LoadFile("model.yaml");
Console.WriteLine(schema.JsonSchema());
Console.WriteLine(schema.Shacl(new() { Open = true }));
foreach (var issue in schema.Issues(Severity.Warning))
{
    Console.WriteLine(issue.GetProperty("message"));
}
```

The API follows the [Python bindings](/docs/python-bindings/#the-api):

- `Schema.LoadFile`, `LoadString` and `LoadPath` load a schema.
- `Schema.LoadOwl`, `LoadOssie` and `LoadNeo4jOntology` import an ontology, and `LoadShacl` SHACL shapes. `NotImported` has what could not be imported.
- Each generator is a method of `Schema` that takes its own options record, such as `JsonSchemaGeneratorOptions`. The records are made by the [C# generator](/docs/generators/csharp/).
- `Report` has the validation report as JSON, and `Issues` returns the issues in it.

Dispose a schema to free its memory.

## Errors

| Exception                   | When                                                                        |
|-----------------------------|-----------------------------------------------------------------------------|
| `SchemaLoadException`       | The schema has fatal problems. `Report` has the validation report.          |
| `SchemaConversionException` | The schema can't be written, or the document can't be imported. `Issue` has the reason. |
| `LinkMLException`           | Another failure of the library, such as an invalid option. The other two are subclasses of it. |
| `ObjectDisposedException`   | The schema was disposed.                                                    |
| `ArgumentException`         | A text has a NUL character.                                                 |

## Threads

Any thread can call the library. The calls run one at a time, on the stack of the calling thread. A very deep `is_a` chain can need more stack than a thread has by default, and running out ends the process. For such a schema, start a thread with a larger stack: `new Thread(work, maxStackSize)`.
