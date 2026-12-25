using System.Text.Json;
using System.Text.Json.Nodes;
using Xunit;

namespace NeverBlink.LinkML.Tests;

/// <summary>
/// Checks that every call reaches the shared library and comes back with plausible output, and that
/// failures become exceptions. The output itself is tested with the generators.
/// </summary>
public sealed class SchemaTests : IDisposable
{
    private const string Ossie = """
        version: 0.3.0.dev0
        name: flights
        ontology:
          - concept: Airport
            type: EntityType
            identify_by: [code]
            relationships:
              - name: code
                roles: [{concept: String}]
                multiplicity: OneToOne
                verbalizes: ['{Airport} is identified by {String}']
        """;

    private const string Owl = """
        <https://example.org/Person> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Class> .
        <https://example.org/name> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#DatatypeProperty> .
        <https://example.org/name> <http://www.w3.org/2000/01/rdf-schema#domain> <https://example.org/Person> .
        <https://example.org/name> <http://www.w3.org/2000/01/rdf-schema#range> <http://www.w3.org/2001/XMLSchema#string> .
        <https://example.org/name> <http://www.w3.org/2002/07/owl#propertyChainAxiom> _:list .

        """;

    private static readonly string Person = Yaml("person", """
        classes:
          Person:
            tree_root: true
            attributes:
              name:
                required: true
              pet:
                range: Animal
          Animal:
            attributes:
              species:
        """);

    private static readonly string Shapes = Yaml("shapes", """
        classes:
          Square:
            attributes:
              side:
        """);

    private readonly string _directory = Directory.CreateTempSubdirectory("ohi-linkml-").FullName;

    public void Dispose() => Directory.Delete(_directory, recursive: true);

    private static string Yaml(string name, string body, params string[] imports) =>
        $"id: https://example.org/{name}\nname: {name}\nprefixes:\n  shapes: https://example.org/shapes/\n"
            + "  ex: https://example.org/\ndefault_range: string\n"
            + string.Concat(imports.Prepend("linkml:types").Prepend("imports:").Select((i, n) => n == 0 ? i + "\n" : $"  - {i}\n"))
            + body + "\n";

    /// <summary>A schema that uses <c>Square</c> of another schema.</summary>
    private static string Drawing(string import) => Yaml("root", """
        classes:
          Drawing:
            attributes:
              shape:
                range: Square
        """, import);

    private static JsonNode Parse(string json) => JsonNode.Parse(json)!;

    // Loading

    [Fact]
    public void LoadsAFile()
    {
        var path = Path.Combine(Repository.Root, "tests", "resources", "models", "basic", "model.yaml");
        using var schema = Schema.LoadFile(path);
        Assert.Contains("SomeClass", schema.JsonSchema());
        Assert.Equal(path, schema.Report.GetProperty("validation_run_id").GetString());
        Assert.Null(schema.NotImported);
    }

    [Theory]
    [InlineData("shapes.yaml")]
    [InlineData("shapes")]
    public void LoadsAStringWithImports(string key)
    {
        using var schema = Schema.LoadString(
            Drawing("shapes"), new() { Imports = new Dictionary<string, string> { [key] = Shapes } });
        var generated = schema.JsonSchema();
        Assert.Contains("Drawing", generated);
        Assert.Contains("Square", generated);
    }

    [Fact]
    public void LoadsAPathInAnImportCycle()
    {
        using var schema = Schema.LoadPath("root.yaml", new()
        {
            Imports = new Dictionary<string, string>
            {
                ["root.yaml"] = Drawing("other"),
                ["other.yaml"] = Yaml("other", "classes:\n  Square:\n", "root"),
            },
        });
        Assert.Contains("Drawing", schema.JsonSchema());
    }

    [Theory]
    [InlineData("https://example.org/shapes/core", "deps/core.yaml")]
    [InlineData("shapes:core", "deps/core.yaml")]
    [InlineData("shapes:", "deps")]
    public void LoadsImportsFromOtherLocations(string key, string location)
    {
        using var schema = Schema.LoadPath("root.yaml", new()
        {
            Imports = new Dictionary<string, string>
            {
                ["root.yaml"] = Drawing("shapes:core"),
                ["deps/core.yaml"] = Shapes,
            },
            ImportMap = new Dictionary<string, string> { [key] = location },
        });
        Assert.Contains("Square", schema.JsonSchema());
    }

    [Fact]
    public void LoadsAFileWithImportsFromMemory()
    {
        var root = Path.Combine(_directory, "root.yaml");
        File.WriteAllText(root, Drawing("core"));
        Assert.Throws<SchemaLoadException>(() => Schema.LoadFile(root));
        using var schema = Schema.LoadFile(root, new()
        {
            Imports = new Dictionary<string, string> { [Path.Combine(_directory, "core.yaml")] = Shapes },
        });
        Assert.Contains("Square", schema.JsonSchema());
    }

    [Fact]
    public void LoadsAStringWithImportsFromADirectory()
    {
        File.WriteAllText(Path.Combine(_directory, "core.yaml"), Shapes);
        using var schema = Schema.LoadString(Drawing("core"), new() { BaseDir = _directory });
        Assert.Contains("Square", schema.JsonSchema());
    }

    [Fact]
    public void AMissingImportIsReported()
    {
        var e = Assert.Throws<SchemaLoadException>(() => Schema.LoadString(Drawing("nowhere")));
        Assert.Contains("nowhere", e.Report.ToString());
    }

    [Fact]
    public void FatalProblemsFailWithAReport()
    {
        var e = Assert.Throws<SchemaLoadException>(() => Schema.LoadString(Drawing("linkml:types")));
        Assert.StartsWith("Could not load the schema: ", e.Message);
        Assert.Contains("Square", e.Report.ToString());
        Assert.All(
            e.Report.GetProperty("issues").EnumerateArray(),
            i => Assert.Equal("FATAL", i.GetProperty("severity").GetString()));
    }

    [Fact]
    public void InvalidYamlFails() =>
        Assert.Throws<SchemaLoadException>(() => Schema.LoadString("this: is: not: a: schema:"));

    [Fact]
    public void ANulCharacterIsRejected()
    {
        Assert.Throws<ArgumentException>(() => Schema.LoadString("id: \0"));
        var imports = new Dictionary<string, string> { ["a.yaml"] = "id: a", ["b.yaml"] = "id: \0" };
        var failure = Assert.Throws<ArgumentException>(
            () => Schema.LoadString("id: x", new() { Imports = imports }));
        Assert.Contains("b.yaml", failure.Message);
    }

    // Loading other formats

    [Fact]
    public void LoadsAnOssieOntology()
    {
        using var schema = Schema.LoadOssie(Ossie);
        Assert.Empty(schema.NotImported!.Warnings);
        Assert.Contains("concept: Airport", schema.Ossie());
        Assert.Contains("- linkml:types", schema.Serialize());
        Assert.Equal(
            "flights", (string?)Parse(schema.Serialize(new() { Format = JsonOutputFormat.Json }))["name"]);
    }

    [Fact]
    public void LoadsAnOwlOntology()
    {
        // The options for the text of a schema are ignored
        using var schema = Schema.LoadOwl(
            Owl, new() { InputFormat = RdfFormat.Nt, Format = JsonOutputFormat.Json, FullUris = true });
        Assert.NotEmpty(schema.NotImported!.Warnings);
        Assert.NotEmpty(schema.NotImported.Report.GetProperty("warnings").EnumerateArray());
        Assert.Contains("sh:path", schema.Shacl());
    }

    [Fact]
    public void LoadsAnOwlOntologyWithMappedImports()
    {
        const string ontology = Owl + """
            <https://example.org/onto> <http://www.w3.org/1999/02/22-rdf-syntax-ns#type> <http://www.w3.org/2002/07/owl#Ontology> .
            <https://example.org/onto> <http://www.w3.org/2002/07/owl#imports> <https://other.example.com/onto> .
            <https://example.org/Person> <http://www.w3.org/2000/01/rdf-schema#subClassOf> <https://other.example.com/Agent> .
            """;
        const string imported = """
            id: https://other.example.com/schema
            name: other
            prefixes:
              other: https://other.example.com/
            default_prefix: other
            classes:
              Agent: {}
            """;
        using var schema = Schema.LoadOwl(ontology, new()
        {
            Config = JsonSerializer.Deserialize<OwlImportConfig>(
                """{"imports": {"https://other.example.com/onto": "other.yaml"}}"""),
            Schemas = new Dictionary<string, File_>
            {
                ["other.yaml"] = new() { Path = "other.yaml", Content = imported },
            },
        });
        Assert.Contains("is_a: Agent", schema.Serialize());
    }

    [Fact]
    public void ADocumentThatIsNotAnOntologyIsAConversionError()
    {
        var e = Assert.Throws<SchemaConversionException>(() => Schema.LoadOssie("- not\n- an ontology\n"));
        Assert.Contains("Not a readable Ossie ontology", e.Message);
        Assert.Equal("SchemaConversionError", e.Issue.GetProperty("issue_type").GetString());
    }

    // Generators

    [Fact]
    public void PassesOptions()
    {
        using var schema = Schema.LoadString(Person);
        Assert.Equal("#/$defs/Person", (string?)Parse(schema.JsonSchema())["$ref"]);
        Assert.Equal("#/$defs/Animal", (string?)Parse(schema.JsonSchema(new() { TreeRoot = "Animal" }))["$ref"]);
        Assert.Contains("sh:closed true", schema.Shacl());
        var triples = schema.Shacl(new() { Format = RdfFormat.Nt, Open = true });
        Assert.All(triples.TrimEnd().Split('\n'), line => Assert.EndsWith(".", line));
        Assert.DoesNotContain("shacl#closed> \"true\"", triples);
    }

    [Fact]
    public void GeneratesDocuments()
    {
        using var schema = Schema.LoadString(Person);
        Assert.Contains("record Person", schema.CSharp());
        Assert.Contains("string? species", schema.ErDiagram());
        Assert.Contains("type Person", schema.GraphQl());
        Assert.Contains("\"@version\": 1.1", schema.JsonLdContext());
        Assert.Contains("data class Person(", schema.Kotlin());
        Assert.Contains("attributes:", schema.LinkMl());
        Assert.Contains("Person", schema.Neo4jOntology());
        Assert.Contains("concept: Person", schema.Ossie());
        Assert.Contains("a owl:Class", schema.Owl());
        Assert.Contains("class Person(LinkMLModel):", schema.Pydantic());
        Assert.Contains("a rdfs:Class", schema.Rdfs());
        Assert.Contains("Person", schema.Translation());
        Assert.Contains("export interface Person {", schema.TypeScript());
        Assert.Equal(
            2, schema.Stats().GetProperty("elements").GetProperty("classes").GetProperty("count").GetInt32());
    }

    [Fact]
    public void GeneratesFiles()
    {
        using var schema = Schema.LoadString(Person);
        Assert.Contains("index.md", schema.Docs());
        Assert.Contains("classes/person.md", schema.Okf());
        Assert.NotNull(Parse(schema.Frictionless()["datapackage.json"])["resources"]);
        Assert.Contains("public class Person {", schema.Java()["Person.java"]);
        Assert.Contains(
            "package com.example", schema.Scala(new() { Package = "com.example" })["Person.scala"]);
        Assert.Contains("pub struct Person {", schema.Rust(new() { CrateName = "people" })["src/lib.rs"]);
    }

    [Fact]
    public void ReturnsWarnings()
    {
        using var schema = Schema.LoadString(Yaml("warns", """
            classes:
              Thing:
                tree_root: true
                attributes:
                  dropped:
                    alias: "nope:dropped"
            """));
        var generated = schema.JsonLdContextWithWarnings();
        Assert.Equal(schema.JsonLdContext(), generated.Document);
        var warning = Assert.Single(generated.Warnings);
        Assert.Equal("Key that isn't a valid term", warning.Kind);
        Assert.Equal(["Thing.dropped ('nope:dropped')"], warning.Places);
    }

    [Fact]
    public void AnInvalidOptionFails()
    {
        using var schema = Schema.LoadString(Person);
        var e = Assert.Throws<LinkMLException>(() => schema.JsonSchema(new() { TreeRoot = "Nobody" }));
        Assert.Contains("Nobody", e.Message);
    }

    [Fact]
    public void AUriThatCanNotBeWrittenIsAConversionError()
    {
        var other = Yaml("other", "classes:\n  Imported:\n    class_uri: ex:Imported\n")
            .Replace("  ex: https://example.org/\n", "");
        using var schema = Schema.LoadString(
            Yaml("root", "classes:\n  Root:\n    class_uri: ex:Root\n", "other"),
            new() { Imports = new Dictionary<string, string> { ["other.yaml"] = other } });
        var e = Assert.Throws<SchemaConversionException>(() => schema.LinkMl());
        Assert.Contains("'ex:Imported' can't be written", e.Issue.GetProperty("reason").GetString());
    }

    // Linting

    [Fact]
    public void WarningsDoNotStopASchemaFromLoading()
    {
        using var schema = Schema.LoadString(Shapes);
        Assert.NotEmpty(schema.Issues(Severity.Warning));
        Assert.Empty(schema.Issues(Severity.Fatal));
        Assert.All(schema.Issues(), i => Assert.True(i.TryGetProperty("message", out _)));
        Assert.True(JsonElement.DeepEquals(schema.Report, schema.Lint()));
        Assert.All(
            schema.Lint(inferMessages: false).GetProperty("issues").EnumerateArray(),
            i => Assert.False(i.TryGetProperty("message", out _)));
        using var terse = Schema.LoadString(Shapes, new() { InferMessages = false });
        Assert.All(terse.Issues(), i => Assert.False(i.TryGetProperty("message", out _)));
    }

    // Runtime

    [Fact]
    public void BuildInfoDescribesTheLibrary()
    {
        var info = Schema.BuildInfo();
        Assert.Equal("SCALA_NATIVE", info.GetProperty("platform").GetString());
        Assert.Equal(8, info.GetProperty("abi_version").GetInt32());
    }

    [Fact]
    public void ADisposedSchemaCanNotBeUsed()
    {
        var schema = Schema.LoadString(Person);
        schema.Dispose();
        schema.Dispose();
        Assert.Throws<ObjectDisposedException>(() => schema.JsonSchema());
        Assert.Throws<ObjectDisposedException>(() => schema.ShaclWithWarnings());
    }

    [Fact]
    public void AnyThreadCanCall()
    {
        using var shared = Schema.LoadString(Person);
        var expected = shared.JsonSchema();
        var results = new string[8];
        var threads = results.Select((_, i) => new Thread(() =>
        {
            for (var n = 0; n < 10; n++)
            {
                using var own = Schema.LoadString(Person);
                results[i] = own.JsonSchema() == shared.JsonSchema() ? own.JsonSchema() : "different";
            }
        })).ToList();
        threads.ForEach(t => t.Start());
        threads.ForEach(t => t.Join());
        Assert.All(results, r => Assert.Equal(expected, r));
    }

    [Fact]
    public void DotNetStillHandlesItsOwnFaultsAfterACall()
    {
        using var schema = Schema.LoadString(Person);
        string? nothing = null;
        // .NET finds a null reference with a signal handler, which the library must leave in place
        Assert.Throws<NullReferenceException>(() => nothing!.Length);
        GC.Collect();
        Assert.Contains("Person", schema.JsonSchema());
    }

    [Fact]
    public void KeepsNonAsciiText()
    {
        using var schema = Schema.LoadString(Yaml("unicode", """
            classes:
              Terrarium:
                tree_root: true
                attributes:
                  wąż🐍:
                    description: "grzegorz brzęczyszczykiewicz 🐍"
            """));
        Assert.Contains("wąż🐍", schema.LinkMl());
        Assert.Contains("grzegorz brzęczyszczykiewicz 🐍", schema.TypeScript());
    }

    [Fact]
    public void ReturnsALargeOutputWhole()
    {
        const int count = 1000;
        var classes = Enumerable.Range(0, count).Select(i => $"""
              Class{i}:
                attributes:
                  a{i}:
                  b{i}:
                    range: Class{(i + 1) % count}

            """);
        using var schema = Schema.LoadString(Yaml("big", "classes:\n" + string.Concat(classes)));
        var triples = schema.Shacl(new() { Format = RdfFormat.Nt });
        Assert.InRange(triples.Length, 1_000_000, int.MaxValue);
        Assert.EndsWith(" .", triples.TrimEnd());
    }
}
