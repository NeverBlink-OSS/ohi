using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Net;
using System.Text;
using System.Text.Json.Nodes;
using System.Threading;
using System.Threading.Tasks;
using Xunit;

namespace NeverBlink.Ohi.Tests;

public sealed class CatalogClientTests : IDisposable
{
    private const string SearchPath = "/search/collections/packages/documents/search";
    private const string LatestPath = "/search/collections/packages_latest/documents/search";
    private const string RevisionPath = "/search/collections/packages_latest_revision/documents/search";

    private readonly TestServer _server = new();
    private readonly CatalogClient _client;

    public CatalogClientTests() => _client = new(new CatalogConfig
    {
        SearchUrl = _server.Url + SearchPath,
        QueryBy = "name,description",
    });

    private static CancellationToken Token => TestContext.Current.CancellationToken;

    public void Dispose()
    {
        _client.Dispose();
        _server.Dispose();
    }

    private static JsonObject SearchBody(params IEnumerable<string> urls)
    {
        var hits = urls.Select(url => new JsonObject
        {
            ["document"] = new JsonObject
            {
                ["base_url"] = url,
                ["namespace"] = "example",
                ["name"] = "sensors",
                ["version"] = "1.2",
                ["title"] = "Sensors",
                ["description"] = "Sensor observations",
                ["published_at"] = "2026-10-14T10:20:30Z",
                ["formats"] = new JsonArray("owl-turtle"),
                ["licenses"] = new JsonArray(),
                ["keywords"] = new JsonArray(),
                ["authors"] = new JsonArray(new JsonObject { ["name"] = "Example Author" }),
                ["publishers"] = new JsonArray(new JsonObject { ["name"] = "Example Project" }),
                ["original_sources"] = new JsonArray("https://example.org/sensors/"),
            },
        }).ToArray<JsonNode?>();
        return new()
        {
            ["hits"] = new JsonArray(hits),
            ["found"] = hits.Length,
            ["page"] = 1,
            ["search_cutoff"] = false,
            ["request_params"] = new JsonObject { ["per_page"] = 10 },
        };
    }

    /// <summary>The document of a hit in a search body.</summary>
    private static JsonObject Document(JsonObject body, int hit = 0) =>
        body["hits"]![hit]!["document"]!.AsObject();

    private static SearchRequest Query(string q) => new() { Q = q };

    private void AddExample(string path) =>
        _server.Add(path, new Route(Examples.Bytes("sensors-package.json")));

    private static async Task<CatalogError> AssertFailure(
        Func<Task> action, CatalogErrorCode code, CatalogOperation operation, string? url, long? status = null)
    {
        var failure = await Assert.ThrowsAsync<CatalogException>(action);
        Assert.Equal(
            (code, operation, url, status),
            (failure.Error.Code, failure.Error.Operation, failure.Error.Url, failure.Error.Status));
        Assert.Equal(failure.Message, failure.Error.Message);
        return failure.Error;
    }

    // Configuration

    [Theory]
    [InlineData("http://host" + SearchPath, null)]
    [InlineData(null, "name")]
    [InlineData("http://host" + SearchPath + "?q=x", "name")]
    [InlineData("http://host" + SearchPath + "#x", "name")]
    [InlineData("http://host/search", "name")]
    [InlineData("ftp://host" + SearchPath, "name")]
    [InlineData(null, null, 0L)]
    public void RejectsInvalidSettings(string? url, string? queryBy, long? timeout = null)
    {
        var config = new CatalogConfig { SearchUrl = url, QueryBy = queryBy, TimeoutMs = timeout };
        var failure = Assert.Throws<CatalogException>(() => new CatalogClient(config));
        Assert.Equal(CatalogErrorCode.InvalidInput, failure.Error.Code);
        Assert.Equal(CatalogOperation.Configure, failure.Error.Operation);
        Assert.Equal(url, failure.Error.Url);
    }

    // Search

    [Fact]
    public async Task SearchesTheLatestVersionsUnlessAllReleases()
    {
        _server.Add(LatestPath, SearchBody().ToJsonString());
        _server.Add(SearchPath, SearchBody().ToJsonString());
        await _client.SearchAsync(Query("*"), Token);
        await _client.SearchAsync(Query("*") with { AllReleases = false }, Token);
        await _client.SearchAsync(Query("*") with { AllReleases = true }, Token);
        Assert.Equal([LatestPath, LatestPath, SearchPath], _server.Paths);
        Assert.All(_server.Requests, r =>
        {
            Assert.Equal(
                [("q", "*"), ("query_by", "name,description"), ("page", "1"), ("per_page", "10")],
                r.Parameters);
            Assert.Equal("identity", r.Encoding);
        });
    }

    [Fact]
    public async Task DerivesTheOtherUrlsFromAPrefixedSearchUrl()
    {
        _server.Add("/hub" + LatestPath, SearchBody().ToJsonString());
        _server.Add("/hub" + RevisionPath, SearchBody().ToJsonString());
        _server.Add("/hub" + SearchPath, SearchBody().ToJsonString());
        AddExample("/hub/files/packages/w3c/dcat/2/");
        using var client = new CatalogClient(
            new CatalogConfig { SearchUrl = $"{_server.Url}/hub{SearchPath}", QueryBy = "name" });
        await client.SearchAsync(Query("*"), Token);
        await client.InspectAsync("w3c/dcat@2", Token);
        Assert.Equal(
            ["/hub" + LatestPath, "/hub" + RevisionPath, "/hub" + SearchPath, "/hub/files/packages/w3c/dcat/2/"],
            _server.Paths);
    }

    [Fact]
    public async Task EncodesParametersOnceAndKeepsTheOrderOfHits()
    {
        var body = SearchBody("urn:b", "urn:a", "urn:b");
        body["page"] = 2;
        body["request_params"]!["per_page"] = 3;
        _server.Add(LatestPath, body.ToJsonString());
        var result = await _client.SearchAsync(
            new SearchRequest
            {
                Q = "温度 + & sensors",
                Page = 2,
                PerPage = 3,
                FilterBy = "namespace:=[`a+b`,`c&d`]",
                SortBy = "published_at:desc,name:asc",
                FacetBy = "namespace,formats(sort_by:_alpha:asc),licenses(a+b&c)",
                MaxFacetValues = 30,
            },
            Token);
        Assert.Equal(["urn:b", "urn:a", "urn:b"], result.Hits.Select(h => h.BaseUrl));
        Assert.Equal(
            [
                ("q", "温度 + & sensors"),
                ("query_by", "name,description"),
                ("page", "2"),
                ("per_page", "3"),
                ("filter_by", "namespace:=[`a+b`,`c&d`]"),
                ("sort_by", "published_at:desc,name:asc"),
                ("facet_by", "namespace,formats(sort_by:_alpha:asc),licenses(a+b&c)"),
                ("max_facet_values", "30"),
            ],
            Assert.Single(_server.Requests).Parameters);
    }

    [Fact]
    public async Task KeepsEveryFieldThatTheModelDeclares()
    {
        var expected = Examples.Load("complete-search.json");
        var document = Document(expected);
        var facets = expected["facet_counts"]!;
        Assert.Equal(Examples.Declared<SearchHit>(), Examples.Keys(document));
        Assert.Equal(Examples.Declared<FacetCount>(), Examples.Keys(facets[0]));
        Assert.Equal(Examples.Declared<FacetValueCount>(), Examples.Keys(facets[0]!["counts"]![0]));
        _server.Add(LatestPath, expected.ToJsonString());
        var result = await _client.SearchAsync(Query("*"), Token);
        Examples.AssertJson(facets, result.FacetCounts);
        Examples.AssertJson(document, result.Hits[0]);
    }

    [Fact]
    public async Task IgnoresFieldsAndFormatsAddedLater()
    {
        _server.Add(LatestPath, new Route(Examples.Bytes("future-search.json")));
        var result = await _client.SearchAsync(Query("*"), Token);
        Assert.Equal(["sensors", "units"], result.Hits.Select(h => h.Name));
        Assert.Equal([Format.OwlTurtle, Format.LinkmlYaml], result.Hits[0].Formats);
        Assert.Equal([Format.OwlTurtle], result.Hits[1].Formats);
        Assert.Equal(3, result.Total);
        Assert.Equal(["owl-jsonld", "owl-turtle"], result.FacetCounts![0].Counts.Select(c => c.Value));
        Assert.Null(result.Hits[0].ExtraProperties);
        Assert.Null(result.FacetCounts[0].ExtraProperties);
    }

    [Fact]
    public async Task KeepsAbsentAndEmptyFacets()
    {
        var body = SearchBody();
        _server.Add(LatestPath, body.ToJsonString());
        Assert.Null((await _client.SearchAsync(Query("*"), Token)).FacetCounts);
        body["facet_counts"] = new JsonArray();
        _server.Add(LatestPath, body.ToJsonString());
        Assert.Empty((await _client.SearchAsync(Query("*"), Token)).FacetCounts!);
    }

    [Fact]
    public async Task RejectsInvalidSearchResponses()
    {
        JsonObject Changed(Action<JsonObject> change)
        {
            var body = SearchBody("urn:a");
            change(body);
            return body;
        }

        var bodies = new List<string> { "{", "[]", "null", "\"\\ud800\"" };
        bodies.AddRange(
            from field in new[] { "found", "page", "request_params", "search_cutoff", "hits" }
            select Changed(b => b.Remove(field)).ToJsonString());
        bodies.AddRange(
            from field in SearchBody("urn:a")["hits"]![0]!["document"]!.AsObject().Select(p => p.Key)
            select Changed(b => Document(b).Remove(field)).ToJsonString());
        bodies.AddRange(
            from change in new Action<JsonObject>[]
            {
                b => b["grouped_hits"] = new JsonArray(),
                b => b["hits"]!.AsArray().Add(new JsonObject { ["document"] = new JsonArray() }),
                b => Document(b)["formats"]!.AsArray().Add(1),
                b => Document(b)["published_at"] = "2026-02-30T10:20:30Z",
                b => b["facet_counts"] = new JsonObject(),
                b => b["page"] = 2,
                b => b["request_params"]!["per_page"] = 3,
            }
            select Changed(change).ToJsonString());
        bodies.Add(SearchBody(Enumerable.Range(0, 11).Select(i => $"urn:{i}")).ToJsonString());
        foreach (var body in bodies)
        {
            var url = _server.Add(LatestPath, body);
            await AssertFailure(
                () => _client.SearchAsync(Query("*"), Token),
                CatalogErrorCode.InvalidResponse,
                CatalogOperation.Search,
                url,
                200);
        }
    }

    // Latest and inspect

    [Fact]
    public async Task LatestSkipsLookAlikes()
    {
        var body = SearchBody("urn:a", "urn:b", "urn:c");
        Document(body, 0)["name"] = "SENSORS";
        Document(body, 1)["namespace"] = "EXAMPLE";
        _server.Add(LatestPath, body.ToJsonString());
        Assert.Equal("urn:c", (await _client.LatestAsync("example/sensors", Token))?.BaseUrl);
        var request = Assert.Single(_server.Requests);
        Assert.Equal("*", request["q"]);
        Assert.Equal("namespace:=`example` && name:=`sensors`", request["filter_by"]);
        Assert.Null(await _client.LatestAsync("example/Sensors", Token));
    }

    [Fact]
    public async Task LatestOfAVersionIsItsLatestRevision()
    {
        var body = SearchBody("urn:a", "urn:b", "urn:c");
        Document(body, 0)["original_version"] = "1.2.0";
        Document(body, 2)["original_version"] = "1.2";
        _server.Add(RevisionPath, body.ToJsonString());
        Assert.Equal("urn:c", (await _client.LatestAsync("example/sensors@1.2", Token))?.BaseUrl);
        Assert.Equal(
            "namespace:=`example` && name:=`sensors` && original_version:=`1.2`",
            Assert.Single(_server.Requests)["filter_by"]);
    }

    [Fact]
    public async Task LatestOfAVersionIsTheVersionItselfWhenTheHubHasNoRevisions()
    {
        _server.Add(RevisionPath, "", 404);
        var body = SearchBody("urn:a", "urn:b");
        Document(body, 0)["version"] = "1.2.0";
        _server.Add(SearchPath, body.ToJsonString());
        Assert.Equal("urn:b", (await _client.LatestAsync("example/sensors@1.2", Token))?.BaseUrl);
        Assert.Equal([RevisionPath, SearchPath], _server.Paths);
        Assert.Null(await _client.LatestAsync("example/sensors@1.3", Token));
    }

    [Theory]
    [InlineData("1.2-revision-1", "1.2-revision-1")]
    [InlineData("1.2-no-revision", "1.2")]
    public async Task LatestOfAnExactReleaseDoesNotLookForRevisions(string version, string release)
    {
        var body = SearchBody("urn:a", "urn:b");
        Document(body, 0)["version"] = "1.2-revision-2";
        Document(body, 1)["version"] = release;
        _server.Add(SearchPath, body.ToJsonString());
        Assert.Equal("urn:b", (await _client.LatestAsync($"example/sensors@{version}", Token))?.BaseUrl);
        var request = Assert.Single(_server.Requests);
        Assert.Equal(SearchPath, request.Path);
        Assert.Equal($"namespace:=`example` && name:=`sensors` && version:=`{release}`", request["filter_by"]);
    }

    [Fact]
    public async Task LatestOfAVersionKeepsOtherFailures()
    {
        var url = _server.Add(RevisionPath, "", 503);
        await AssertFailure(
            () => _client.LatestAsync("example/sensors@1.2", Token),
            CatalogErrorCode.HttpError,
            CatalogOperation.Search,
            url,
            503);
    }

    [Fact]
    public async Task InspectsAnExactUrl()
    {
        AddExample("/opaque/a%2fb/%7Ec");
        var url = _server.Url + "/opaque/a%2fb/%7Ec?token=a%2Bb%2E";
        using var client = new CatalogClient();
        Assert.Equal("sensors", (await client.InspectAsync(url + "#part", Token)).Name);
        Assert.Equal([new Request("/opaque/a%2fb/%7Ec?token=a%2Bb%2E", "identity")], _server.Requests);
    }

    [Fact]
    public async Task InspectsTheLatestVersion()
    {
        _server.Add(LatestPath, SearchBody(_server.Url + "/b/").ToJsonString());
        AddExample("/b/");
        await _client.InspectAsync("example/sensors", Token);
        Assert.Equal([LatestPath, "/b/"], _server.Paths);
    }

    [Theory]
    [InlineData("v1.0é-revision-2026-12-31", "v1.0%C3%A9-revision-2026-12-31")]
    [InlineData("1.2-no-revision", "1.2")]
    public async Task InspectsAnExactReleaseWithoutSearching(string version, string encoded)
    {
        var path = $"/files/packages/team%3Aa/model%25x/{encoded}/";
        AddExample(path);
        await _client.InspectAsync($"team:a/model%x@{version}", Token);
        Assert.Equal([path], _server.Paths);
    }

    [Fact]
    public async Task InspectsAVersionByItsPathWhenTheCatalogDoesNotKnowIt()
    {
        const string path = "/files/packages/example/sensors/1.2/";
        _server.Add(RevisionPath, "", 404);
        _server.Add(SearchPath, SearchBody().ToJsonString());
        AddExample(path);
        await _client.InspectAsync("example/sensors@1.2", Token);
        Assert.Equal([RevisionPath, SearchPath, path], _server.Paths);
    }

    [Fact]
    public async Task InspectingAnUnknownOntologyIsHttp404()
    {
        _server.Add(LatestPath, SearchBody().ToJsonString());
        await AssertFailure(
            () => _client.InspectAsync("w3c/nope", Token),
            CatalogErrorCode.HttpError,
            CatalogOperation.Inspect,
            "w3c/nope",
            404);
    }

    [Fact]
    public async Task RejectsInvalidTargetsWithoutARequest()
    {
        await AssertFailure(
            () => _client.InspectAsync("w3c", Token),
            CatalogErrorCode.InvalidInput,
            CatalogOperation.Inspect,
            "w3c");
        await AssertFailure(
            () => _client.LatestAsync("w3c/dcat/2", Token),
            CatalogErrorCode.InvalidInput,
            CatalogOperation.Search,
            "w3c/dcat/2");
        Assert.Empty(_server.Requests);
    }

    [Fact]
    public async Task AnInvalidPublicationIsAnInvalidResponse()
    {
        var url = _server.Add("/publication", "{}");
        await AssertFailure(
            () => _client.InspectAsync(url, Token),
            CatalogErrorCode.InvalidResponse,
            CatalogOperation.Inspect,
            url,
            200);
    }

    // Domains

    [Fact]
    public async Task GetsTheDomainList()
    {
        _server.Add("/files/domains_v1.json", new Route(Examples.Bytes("domains.json")));
        var result = await _client.DomainsAsync(Token);
        Assert.Equal(["technology", "cross-domain"], result.Groups.Select(g => g.Id));
        Assert.Equal(
            ["internet-of-things", "units-and-measurement", "sensor-networks"],
            result.Domains.Select(d => d.Id));
        Assert.Equal("technology", result.Domains[0].Group);
        Assert.Equal("Use internet-of-things", result.Domains[2].Deprecated);
        Assert.Null(result.Domains[2].Group);
        Assert.All(result.Domains, d => Assert.Null(d.ExtraProperties));
    }

    [Fact]
    public async Task AnInvalidDomainListIsAnInvalidResponse()
    {
        var url = _server.Add(
            "/files/domains_v1.json", "{\"groups\": [], \"domains\": [{\"id\": \"energy\"}]}");
        await AssertFailure(
            () => _client.DomainsAsync(Token),
            CatalogErrorCode.InvalidResponse,
            CatalogOperation.Domains,
            url,
            200);
    }

    // Get

    [Fact]
    public async Task GetsTheBytes()
    {
        byte[] content = [0, 0xff, 0x80, (byte)'\n'];
        var url = _server.Add("/file", new Route(content));
        Assert.Equal(content, await _client.GetAsync(url, Token));
        Assert.Empty(await _client.GetAsync(_server.Add("/empty", ""), Token));
    }

    [Fact]
    public async Task EscapesCharactersOutsideAscii()
    {
        _server.Add("/caf%C3%A9", "x");
        await _client.GetAsync(_server.Url + "/café", Token);
        Assert.Equal(["/caf%C3%A9"], _server.Paths);
    }

    [Theory]
    [InlineData("", "/")]
    [InlineData("#part", "/")]
    [InlineData("?x=1", "/?x=1")]
    public async Task AddsAMissingPath(string end, string sent)
    {
        _server.Add("/", "x");
        await _client.GetAsync(_server.Url + end, Token);
        Assert.Equal(sent, Assert.Single(_server.Requests).Url);
    }

    [Theory]
    [InlineData("urn:ohi:one")]
    [InlineData("/relative")]
    [InlineData("http://user:secret@localhost/a")]
    [InlineData("https:///a")]
    [InlineData("http://host/a b")]
    [InlineData("http://host/a\r\nHost: b")]
    public async Task RejectsUnsupportedUrls(string url) => await AssertFailure(
        () => _client.GetAsync(url, Token), CatalogErrorCode.InvalidInput, CatalogOperation.Get, url);

    [Theory]
    [InlineData(404)]
    [InlineData(206)]
    // With a Location, which the client doesn't follow
    [InlineData(302)]
    public async Task AnyStatusOtherThan200IsAFailure(int status)
    {
        var url = _server.Add("/file", new Route([], status, ("Location", _server.Url + "/target")));
        await AssertFailure(
            () => _client.GetAsync(url, Token),
            CatalogErrorCode.HttpError,
            CatalogOperation.Get,
            url,
            status);
        Assert.Equal(["/file"], _server.Paths);
    }

    [Fact]
    public async Task KeepsTheJsonOfAnHttpFailure()
    {
        const string body = "{\"code\":\"FUTURE\",\"details\":{\"x\":[null,1]}}";
        var url = _server.Add("/unavailable", body, 503);
        var error = await AssertFailure(
            () => _client.GetAsync(url, Token), CatalogErrorCode.HttpError, CatalogOperation.Get, url, 503);
        Examples.AssertJson(JsonNode.Parse(body), error.ResponseJson);
    }

    [Fact]
    public async Task KeepsTheHttpFailureWhenItsBodyIsNotAJsonObject()
    {
        foreach (var body in new[] { "not JSON"u8.ToArray(), "{"u8.ToArray(), "[]"u8.ToArray(), [0xff], "{\"\\ud800\": 1}"u8.ToArray() })
        {
            var url = _server.Add("/error", new Route(body, 503));
            var error = await AssertFailure(
                () => _client.GetAsync(url, Token), CatalogErrorCode.HttpError, CatalogOperation.Get, url, 503);
            Assert.Null(error.ResponseJson);
        }
    }

    [Theory]
    [InlineData(200, CatalogErrorCode.ConnectionError)]
    [InlineData(503, CatalogErrorCode.HttpError)]
    public async Task ACutOffBodyKeepsTheStatusOfAFailure(int status, CatalogErrorCode code)
    {
        var url = _server.Add("/cut", new Route("partial"u8.ToArray(), status, Cut: true));
        await AssertFailure(() => _client.GetAsync(url, Token), code, CatalogOperation.Get, url, status);
    }

    [Fact]
    public async Task ARefusedConnectionHasNoStatus()
    {
        using var stopped = new TestServer();
        var url = stopped.Url + "/refused";
        stopped.Dispose();
        await AssertFailure(
            () => _client.GetAsync(url, Token), CatalogErrorCode.ConnectionError, CatalogOperation.Get, url);
    }

    [Fact]
    public async Task RejectsAContentEncoding()
    {
        var url = _server.Add("/compressed", new Route("x"u8.ToArray(), Header: ("Content-Encoding", "gzip")));
        await AssertFailure(
            () => _client.GetAsync(url, Token),
            CatalogErrorCode.InvalidResponse,
            CatalogOperation.Get,
            url,
            200);
    }

    [Theory]
    [InlineData(200, CatalogErrorCode.Timeout)]
    [InlineData(503, CatalogErrorCode.HttpError)]
    public async Task AStalledBodyEndsAtTheTimeout(int status, CatalogErrorCode code)
    {
        var url = _server.Add("/stall", new Route("partial"u8.ToArray(), status, Stall: true));
        // Long enough for the status to arrive on a slow machine
        using var client = new CatalogClient(new CatalogConfig { TimeoutMs = 1000 });
        var time = Stopwatch.StartNew();
        await AssertFailure(() => client.GetAsync(url, Token), code, CatalogOperation.Get, url, status);
        Assert.InRange(time.Elapsed, TimeSpan.FromSeconds(0.5), TimeSpan.FromSeconds(30));
    }

    [Fact]
    public async Task CancellingIsNotACatalogFailure()
    {
        var url = _server.Add("/stall", new Route("partial"u8.ToArray(), Stall: true));
        using var cancel = new CancellationTokenSource(TimeSpan.FromMilliseconds(200));
        var cancelled = await Assert.ThrowsAnyAsync<OperationCanceledException>(
            () => _client.GetAsync(url, cancel.Token));
        Assert.Equal(cancel.Token, cancelled.CancellationToken);
    }
}
