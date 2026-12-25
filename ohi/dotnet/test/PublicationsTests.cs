using System;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Nodes;
using Xunit;

namespace NeverBlink.Ohi.Tests;

public class PublicationsTests
{
    private readonly JsonObject _data = Examples.Load("sensors-package.json");

    private static Publication Decode(JsonNode data) => Publications.Decode(data.ToJsonString());

    private static void Reject(JsonNode data) => Assert.Throws<FormatException>(() => Decode(data));

    private JsonObject Artifact(int index) => _data["artifacts"]![index]!.AsObject();

    [Fact]
    public void KeepsEveryFieldThatTheModelDeclares()
    {
        var complete = Examples.Load("complete-package.json");
        Assert.Equal(Examples.Declared<Publication>(), Examples.Keys(complete));
        Assert.Equal(Examples.Declared<Artifact>(), Examples.Keys(complete["artifacts"]![0]));
        Assert.Equal(Examples.Declared<Dependency>(), Examples.Keys(complete["dependencies"]![0]));
        foreach (var field in new[] { "authors", "publishers", "contributors", "maintainers" })
        {
            Assert.Equal(Examples.Declared<Agent>(), Examples.Keys(complete[field]![0]));
        }
        Assert.Equal(Examples.Declared<Citation>(), Examples.Keys(complete["publications"]![0]));
        Assert.Equal(Examples.Declared<License>(), Examples.Keys(complete["licensing"]![0]));
        Examples.AssertJson(complete, Decode(complete));
    }

    [Fact]
    public void MapsPublicationFields()
    {
        var publication = Decode(_data);
        Assert.Equal(2, publication.SchemaVersion);
        Assert.Equal("https://example.org/packages/sensors/1.0.0/", publication.BaseUrl);
        Assert.Equal("1.0.0", publication.Version);
        Assert.Equal("example", publication.Namespace);
        Assert.Equal("sensors", publication.Name);
        Assert.Equal("Sensors", publication.Title);
        Assert.Equal(new DateTimeOffset(2026, 10, 13, 12, 30, 0, TimeSpan.Zero), publication.PublishedAt);
        Assert.Equal("Example Project", publication.Publishers[0].Name);
        Assert.Equal(["Apache-2.0"], publication.Licenses);
        Assert.Equal("https://example.org/sensors#", publication.NamespaceIri);
        Assert.Equal("sensors", publication.PreferredPrefix);
        Assert.Equal(["sensors", "observations"], publication.Keywords);
        var first = publication.Artifacts[0];
        Assert.Equal(Format.OwlTurtle, first.Format);
        Assert.Equal(ArtifactOrigin.Upstream, first.Origin);
        Assert.Equal("https://example.org/packages/sensors/1.0.0/sensors.ttl", first.Url);
        Assert.Equal(["https://example.org/packages/sensors/1.0.0/sensors.ttl"], first.Roots);
        Assert.Equal(42, first.SizeBytes);
        Assert.Equal(string.Concat(Enumerable.Repeat("0123456789abcdef", 4)), first.Sha256);
        Assert.Equal(Format.LinkmlYaml, publication.Artifacts[1].Format);
        Assert.Equal(ArtifactOrigin.Generated, publication.Artifacts[1].Origin);
        Assert.Equal(
            ["https://example.org/packages/units/2.0.0/"],
            publication.Dependencies.Select(d => d.BaseUrl));
    }

    [Fact]
    public void AcceptsNoDependenciesAndEmptyKeywords()
    {
        var publication = Decode(Examples.Load("units-package.json"));
        Assert.Empty(publication.Dependencies);
        Assert.Empty(publication.Keywords);
        Assert.Null(publication.NamespaceIri);
        Assert.Null(publication.PreferredPrefix);
    }

    [Theory]
    [InlineData("namespace")]
    [InlineData("keywords")]
    [InlineData("dependencies")]
    [InlineData("title")]
    [InlineData("published_at")]
    [InlineData("licenses")]
    [InlineData("authors")]
    [InlineData("publisher")]
    [InlineData("publishers")]
    [InlineData("original_sources")]
    public void RequiresPublicationFields(string field)
    {
        _data.Remove(field);
        Reject(_data);
    }

    [Theory]
    [InlineData("roots")]
    [InlineData("size_bytes")]
    [InlineData("sha256")]
    public void RequiresArtifactFields(string field)
    {
        Artifact(0).Remove(field);
        Reject(_data);
    }

    [Theory]
    [InlineData("name")]
    [InlineData("url")]
    public void RequiresLicenseNameAndUrl(string field)
    {
        var complete = Examples.Load("complete-package.json");
        complete["licensing"]![0]!.AsObject().Remove(field);
        Reject(complete);
    }

    [Theory]
    [InlineData("null")]
    [InlineData("[]")]
    [InlineData("{")]
    [InlineData("{} {}")]
    [InlineData("\"\\ud800\"")]
    [InlineData("{\"\\ud800\": 1}")]
    public void RejectsWhatIsNotOneJsonObject(string text) =>
        Assert.Throws<FormatException>(() => Publications.Decode(text));

    [Theory]
    [InlineData("artifacts", "[null]")]
    [InlineData("dependencies", "[\"units\"]")]
    [InlineData("dependencies", "[{\"url\": \"https://example.org/units.ttl\"}]")]
    [InlineData("keywords", "\"sensors\"")]
    [InlineData("published_at", "\"2026-02-30T12:30:00Z\"")]
    public void RejectsInvalidValues(string field, string value)
    {
        _data[field] = JsonNode.Parse(value);
        Reject(_data);
    }

    [Fact]
    public void IgnoresFieldsAndArtifactsAddedLater() => Examples.AssertJson(
        Examples.Normalized(Decode(_data)),
        Decode(Examples.Load("future-package.json")));

    [Fact]
    public void RejectsAPublicationWithOnlyNewFormatsAndOrigins()
    {
        Artifact(0)["format"] = "owl-jsonld";
        Artifact(1)["origin"] = "MIRRORED";
        var e = Assert.Throws<FormatException>(() => Decode(_data));
        Assert.Equal("The publication has no artifacts that this SDK version supports.", e.Message);
    }

    [Theory]
    [InlineData("format")]
    [InlineData("origin")]
    public void RejectsANumberAsFormatOrOrigin(string field)
    {
        Artifact(0)[field] = 1;
        Reject(_data);
    }

    [Fact]
    public void KeepsTheOffsetOfATimestamp()
    {
        _data["published_at"] = "2026-10-13T12:30:00.1234567+02:00";
        var expected = new DateTimeOffset(2026, 10, 13, 12, 30, 0, TimeSpan.FromHours(2)).AddTicks(1234567);
        Assert.True(expected.EqualsExact(Decode(_data).PublishedAt));
    }

    [Fact]
    public void RequiresNamespaceIriForAPreferredPrefix()
    {
        _data.Remove("namespace_iri");
        Reject(_data);
    }

    [Fact]
    public void DiscardsExtrasAtEachRecordLevel()
    {
        _data["package"] = "obsolete";
        Artifact(0)["dependencies"] = "obsolete";
        _data["dependencies"]![0]!["url"] = "obsolete";
        _data["authors"] = JsonNode.Parse("[{\"name\": \"Ada\", \"age\": 36}]");
        var publication = Decode(_data);
        Assert.Null(publication.ExtraProperties);
        Assert.Null(publication.Artifacts[0].ExtraProperties);
        Assert.Null(publication.Dependencies[0].ExtraProperties);
        Assert.Null(publication.Authors[0].ExtraProperties);
    }

    [Theory]
    [InlineData("urn:ohi:sensors:1")]
    [InlineData("https://Example.org/publication?revision=1#entry")]
    [InlineData("http://localhost:8080/")]
    public void KeepsUrlsAsSpelled(string url)
    {
        _data["base_url"] = url;
        Assert.Equal(url, Decode(_data).BaseUrl);
    }

    [Fact]
    public void RejectsDuplicateArtifactUrls()
    {
        Artifact(1)["url"] = Artifact(0)["url"]!.DeepClone();
        Reject(_data);
    }

    [Theory]
    [InlineData("https://example.org/packages/units/2.0.0/")]
    // The publication itself
    [InlineData("https://example.org/packages/sensors/1.0.0/")]
    public void RejectsDuplicateDependenciesAndADependencyOnItself(string url)
    {
        _data["dependencies"]!.AsArray().Add(new JsonObject { ["base_url"] = url });
        Reject(_data);
    }

    [Fact]
    public void KeepsTheOrderOfDependenciesAndRoots()
    {
        string[] bases = ["https://example.org/units", "https://Example.org/units"];
        string[] roots = ["https://example.org/b.ttl", "https://example.org/a.ttl", "https://example.org/b.ttl"];
        _data["dependencies"] = new JsonArray([.. bases.Select(b => new JsonObject { ["base_url"] = b })]);
        Artifact(0)["roots"] = new JsonArray([.. roots.Select(r => JsonValue.Create(r))]);
        var publication = Decode(_data);
        Assert.Equal(bases, publication.Dependencies.Select(d => d.BaseUrl));
        Assert.Equal(roots, publication.Artifacts[0].Roots);
    }
}
