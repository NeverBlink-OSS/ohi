# ohi SDK for .NET

Search ontologies on [ohi.dev](https://ohi.dev), inspect their metadata, download selected files and save file selections.

Works with .NET 10 or later:

```sh
dotnet add package NeverBlink.Ohi
```

Search, inspect the first hit and download its first file:

```csharp
using NeverBlink.Ohi;

using var client = new CatalogClient();
var page = await client.SearchAsync(new() { Q = "sensors", PerPage = 10 });
if (page.Hits.Count > 0)
{
    var publication = await client.InspectAsync(page.Hits[0].BaseUrl);
    var artifact = publication.Artifacts[0];
    var content = await client.GetAsync(artifact.Url);
}
```

`InspectAsync` and `LatestAsync` also take an [ontology reference](https://ohi.dev/docs/reference/cli/#ontology-references-and-formats) such as `w3c/dcat@3`:

```csharp
var hit = await client.LatestAsync("w3c/dcat@3"); // search hit, or null
var publication = await client.InspectAsync("w3c/dcat@3");
```

Keep one client for your whole application rather than one per request.

See the [SDK documentation](https://ohi.dev/docs/reference/sdks/) for configuration, file selections, metadata and errors.
