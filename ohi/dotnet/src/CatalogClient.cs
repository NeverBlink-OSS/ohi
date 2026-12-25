using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace NeverBlink.Ohi;

/// <summary>
/// Searches the ohi catalog, inspects publications and downloads their files, over HTTP. Without
/// search settings, it uses the catalog of ohi.dev. A client can be shared between threads.
/// </summary>
public sealed class CatalogClient : IDisposable
{
    private const string SearchPath = "/search/collections/packages/documents/search";
    private const string DefaultSearchUrl = "https://api.ohi.dev" + SearchPath;
    private const string DefaultQueryBy = "title,name,description,namespace";
    private const long DefaultTimeoutMs = 30000;

    private static readonly Regex Reference =
        new(@"\A([^/@\s`]+)/([^/@\s`]+)(?:@([^/@\s+`]+))?\z", RegexOptions.CultureInvariant);

    private readonly string _searchUrl;
    private readonly string _latestUrl;
    private readonly string _latestRevisionUrl;
    private readonly string _filesUrl;
    private readonly string _domainsUrl;
    private readonly string _queryBy;
    private readonly TimeSpan _timeout;
    private readonly HttpClient _http;

    /// <summary>
    /// Creates a client with the given settings, or a client of the catalog of ohi.dev.
    /// <c>SearchUrl</c> and <c>QueryBy</c> go together: supply both, or neither for ohi.dev.
    /// </summary>
    /// <exception cref="CatalogException">The settings are invalid.</exception>
    public CatalogClient(CatalogConfig? config = null)
    {
        var url = config?.SearchUrl;
        if (url is null != config?.QueryBy is null)
        {
            throw InvalidInput(
                CatalogOperation.Configure, url, "Supply both SearchUrl and QueryBy, or omit both.");
        }
        if (url is not null)
        {
            HttpUrl(url, CatalogOperation.Configure);
            if (url.Contains('?') || url.Contains('#'))
            {
                throw InvalidInput(
                    CatalogOperation.Configure, url, "Supply a SearchUrl without a query or fragment.");
            }
            if (!url.EndsWith(SearchPath, StringComparison.Ordinal))
            {
                throw InvalidInput(
                    CatalogOperation.Configure, url, $"Supply a SearchUrl that ends with {SearchPath}.");
            }
        }
        if (config?.TimeoutMs is < 1)
        {
            throw InvalidInput(CatalogOperation.Configure, url, "Supply a positive TimeoutMs.");
        }
        _searchUrl = url ?? DefaultSearchUrl;
        _queryBy = config?.QueryBy ?? DefaultQueryBy;
        // At most about 25 days, as a timer does not take every long
        _timeout = TimeSpan.FromMilliseconds(Math.Min(config?.TimeoutMs ?? DefaultTimeoutMs, int.MaxValue));
        var root = _searchUrl[..^SearchPath.Length];
        _latestUrl = root + "/search/collections/packages_latest/documents/search";
        _latestRevisionUrl = root + "/search/collections/packages_latest_revision/documents/search";
        _filesUrl = root + "/files/packages/";
        _domainsUrl = root + "/files/domains_v1.json";
        _http = new HttpClient(new SocketsHttpHandler
        {
            AllowAutoRedirect = false,
            UseCookies = false,
            // So that a client that lives long notices DNS changes
            PooledConnectionLifetime = TimeSpan.FromMinutes(15),
        })
        {
            // RequestAsync has its own deadline
            Timeout = Timeout.InfiniteTimeSpan,
        };
    }

    /// <summary>Closes the connections of the client.</summary>
    public void Dispose() => _http.Dispose();

    /// <summary>
    /// Searches the latest version of each ontology, or all releases with <c>AllReleases</c>.
    /// </summary>
    /// <exception cref="CatalogException">The request fails or the response is invalid.</exception>
    public Task<SearchResult> SearchAsync(
        SearchRequest request, CancellationToken cancellationToken = default) =>
        SearchAsync(request.AllReleases == true ? _searchUrl : _latestUrl, request, cancellationToken);

    /// <summary>Searches the collection whose search URL is <paramref name="endpoint"/>.</summary>
    private async Task<SearchResult> SearchAsync(
        string endpoint, SearchRequest request, CancellationToken cancellationToken)
    {
        var page = request.Page ?? 1;
        var perPage = request.PerPage ?? 10;
        var parameters = new (string Name, object? Value)[]
        {
            ("q", request.Q),
            ("query_by", _queryBy),
            ("page", page),
            ("per_page", perPage),
            ("filter_by", request.FilterBy),
            ("sort_by", request.SortBy),
            ("facet_by", request.FacetBy),
            ("max_facet_values", request.MaxFacetValues),
        };
        var query = string.Join(
            "&",
            parameters.Where(p => p.Value is not null)
                .Select(p => $"{p.Name}={Uri.EscapeDataString(FormattableString.Invariant($"{p.Value}"))}"));
        var body = await RequestAsync(
            HttpUrl($"{endpoint}?{query}", CatalogOperation.Search),
            CatalogOperation.Search,
            endpoint,
            cancellationToken).ConfigureAwait(false);
        try
        {
            return ReadSearchResult(body, page, perPage);
        }
        catch (JsonException e)
        {
            throw InvalidResponse(
                CatalogOperation.Search, endpoint, $"The search response is invalid: {e.Message}", e);
        }
    }

    /// <summary>
    /// Finds the search hit of the release that a reference requests, or null if the catalog doesn't
    /// have it: <c>namespace/name</c> requests the latest version, <c>namespace/name@1.0</c> the
    /// latest revision of 1.0, <c>namespace/name@1.0-no-revision</c> the 1.0 version without its
    /// revisions, and <c>namespace/name@1.0-revision-2026-12-01</c> exactly that revision.
    /// </summary>
    /// <exception cref="CatalogException">The reference is invalid, or the search fails.</exception>
    public async Task<SearchHit?> LatestAsync(
        string reference, CancellationToken cancellationToken = default)
    {
        var parts = Reference.Match(reference);
        if (!parts.Success)
        {
            throw InvalidInput(
                CatalogOperation.Search,
                reference,
                "Supply an ontology reference namespace/name[@version].");
        }
        var (@namespace, name) = (parts.Groups[1].Value, parts.Groups[2].Value);
        var filter = $"namespace:=`{@namespace}` && name:=`{name}`";
        if (!parts.Groups[3].Success)
        {
            return await Find(_latestUrl, filter, _ => true).ConfigureAwait(false);
        }
        var tag = VersionTag.Parse(parts.Groups[3].Value);
        if (tag.Exact is null)
        {
            var revision = await LatestRevision(tag.Original).ConfigureAwait(false);
            if (revision is not null)
            {
                return revision;
            }
        }
        // The release itself; for a version, also on a hub without revisions or before its
        // revisions are indexed
        var release = tag.Exact ?? tag.Original;
        return await Find(_searchUrl, $"{filter} && version:=`{release}`", hit => hit.Version == release)
            .ConfigureAwait(false);

        // The := filter ignores case and separators, so look-alikes such as w3c/DCAT can match
        async Task<SearchHit?> Find(string endpoint, string filterBy, Predicate<SearchHit> matches)
        {
            var result = await SearchAsync(
                endpoint, new SearchRequest { Q = "*", FilterBy = filterBy }, cancellationToken)
                .ConfigureAwait(false);
            return result.Hits.FirstOrDefault(
                hit => hit.Namespace == @namespace && hit.Name == name && matches(hit));
        }

        // A hub before 0.2.0 doesn't have the collection of the latest revisions
        async Task<SearchHit?> LatestRevision(string original)
        {
            try
            {
                return await Find(
                    _latestRevisionUrl,
                    $"{filter} && original_version:=`{original}`",
                    hit => hit.OriginalVersion == original).ConfigureAwait(false);
            }
            catch (CatalogException e)
                when (e.Error is { Code: CatalogErrorCode.HttpError, Status: 404 })
            {
                return null;
            }
        }
    }

    /// <summary>
    /// Gets the publication at an absolute HTTP(S) URL, or of the release that a reference requests,
    /// as <see cref="LatestAsync"/> describes. It doesn't fetch the dependencies.
    /// </summary>
    /// <exception cref="CatalogException">
    /// The target is invalid, the request fails or the metadata is invalid.
    /// </exception>
    public async Task<Publication> InspectAsync(
        string target, CancellationToken cancellationToken = default)
    {
        var url = await PublicationUrl(target, cancellationToken).ConfigureAwait(false);
        var body = await RequestAsync(
            HttpUrl(url, CatalogOperation.Inspect), CatalogOperation.Inspect, url, cancellationToken)
            .ConfigureAwait(false);
        try
        {
            return Publications.Decode(Json.Text(body));
        }
        catch (Exception e) when (e is FormatException or JsonException)
        {
            throw InvalidResponse(
                CatalogOperation.Inspect, url, e.Message, e);
        }
    }

    private async Task<string> PublicationUrl(string target, CancellationToken cancellationToken)
    {
        var parts = Reference.Match(target);
        if (!parts.Success)
        {
            return target.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
                || target.StartsWith("https://", StringComparison.OrdinalIgnoreCase)
                    ? target
                    : throw InvalidInput(
                        CatalogOperation.Inspect,
                        target,
                        "Supply an absolute HTTP(S) URL or an ontology reference namespace/name[@version].");
        }
        var version = parts.Groups[3];
        var exact = version.Success ? VersionTag.Parse(version.Value).Exact : null;
        var hit = exact is null
            ? await LatestAsync(target, cancellationToken).ConfigureAwait(false)
            : null;
        if (hit is not null)
        {
            return hit.BaseUrl;
        }
        if (!version.Success)
        {
            throw new CatalogException(new CatalogError
            {
                Code = CatalogErrorCode.HttpError,
                Operation = CatalogOperation.Inspect,
                Url = target,
                Status = 404,
                Message = $"No ontology matches {target}.",
            });
        }
        // The release path, also when the catalog doesn't know the version
        string[] path = [parts.Groups[1].Value, parts.Groups[2].Value, exact ?? version.Value];
        return _filesUrl + string.Concat(path.Select(p => Pages.UriComponent(p) + "/"));
    }

    /// <summary>Gets the bytes of the file at an absolute HTTP(S) URL.</summary>
    /// <exception cref="CatalogException">The URL is invalid or the request fails.</exception>
    public Task<byte[]> GetAsync(string url, CancellationToken cancellationToken = default) =>
        RequestAsync(HttpUrl(url, CatalogOperation.Get), CatalogOperation.Get, url, cancellationToken);

    /// <summary>
    /// Gets the domain list of the hub, with the metadata of the domain ids in publications and
    /// search hits. Get it again to see new domains. Properties that the model doesn't have are
    /// discarded.
    /// </summary>
    /// <exception cref="CatalogException">The request fails or the list is invalid.</exception>
    public async Task<DomainList> DomainsAsync(CancellationToken cancellationToken = default)
    {
        var body = await RequestAsync(
            HttpUrl(_domainsUrl, CatalogOperation.Domains),
            CatalogOperation.Domains,
            _domainsUrl,
            cancellationToken).ConfigureAwait(false);
        try
        {
            return Json.Parse(body).Deserialize<DomainList>(Json.WithoutExtras)
                ?? throw new JsonException("expected an object");
        }
        catch (JsonException e)
        {
            throw InvalidResponse(
                CatalogOperation.Domains, _domainsUrl, $"The domain list is invalid: {e.Message}", e);
        }
    }

    /// <summary>Reads the search result in a search response, which has its own shape.</summary>
    /// <exception cref="JsonException">The response is invalid.</exception>
    private static SearchResult ReadSearchResult(byte[] body, long page, long perPage)
    {
        if (Json.Parse(body) is not JsonObject raw || raw.ContainsKey("grouped_hits")
            || raw["hits"] is not JsonArray hits || raw["request_params"] is not JsonObject settings)
        {
            throw new JsonException("expected an ungrouped search response with hits and request_params");
        }
        var data = new JsonObject
        {
            ["hits"] = new JsonArray([.. hits.Select(Summary).Where(s => s is not null)]),
        };
        Copy(raw, "found", "total");
        Copy(raw, "page", "page");
        Copy(settings, "per_page", "per_page");
        Copy(raw, "search_cutoff", "search_cutoff");
        Copy(raw, "facet_counts", "facet_counts");
        var result = data.Deserialize<SearchResult>(Json.WithoutExtras)!;
        if (result.Page != page || result.PerPage != perPage || hits.Count > perPage)
        {
            throw new JsonException("the response does not match the requested page and page size");
        }
        return result;

        void Copy(JsonObject from, string key, string to)
        {
            if (from.TryGetPropertyValue(key, out var value))
            {
                data[to] = value?.DeepClone();
            }
        }
    }

    /// <summary>
    /// Returns the document of a search hit without the formats added after this SDK version, or null
    /// if it has only such formats.
    /// </summary>
    private static JsonNode? Summary(JsonNode? hit)
    {
        var document = Json.Get(hit, "document") as JsonObject
            ?? throw new JsonException("expected a search hit document");
        var summary = (JsonObject)document.DeepClone();
        return summary["formats"] is JsonArray formats
            && formats.RemoveAll(Publications.IsNew<Format>) > 0 && formats.Count == 0
                ? null
                : summary;
    }

    /// <summary>Fetches a URL with one deadline for the whole response, and no redirects.</summary>
    private async Task<byte[]> RequestAsync(
        Uri target, CatalogOperation operation, string url, CancellationToken cancellationToken)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        deadline.CancelAfter(_timeout);
        using var request = new HttpRequestMessage(HttpMethod.Get, target);
        request.Headers.TryAddWithoutValidation("Accept-Encoding", "identity");
        HttpStatusCode? status = null;
        try
        {
            using var response = await _http.SendAsync(
                request, HttpCompletionOption.ResponseHeadersRead, deadline.Token).ConfigureAwait(false);
            status = response.StatusCode;
            var body = await response.Content.ReadAsByteArrayAsync(deadline.Token).ConfigureAwait(false);
            if (status != HttpStatusCode.OK)
            {
                throw HttpFailure(operation, url, (long)status, JsonObjectOf(body));
            }
            if (response.Content.Headers.ContentEncoding.Any(
                e => !e.Equals("identity", StringComparison.OrdinalIgnoreCase)))
            {
                throw InvalidResponse(
                    operation, url, "The response has an unsupported HTTP content encoding.");
            }
            return body;
        }
        catch (OperationCanceledException e) when (cancellationToken.IsCancellationRequested)
        {
            // With the token of the caller instead of the one of the deadline
            throw new OperationCanceledException(e.Message, e, cancellationToken);
        }
        catch (Exception e) when (status is not (null or HttpStatusCode.OK)
            && (e is OperationCanceledException or HttpRequestException or System.IO.IOException))
        {
            // A known failure status takes precedence over a body that doesn't arrive
            throw HttpFailure(operation, url, (long)status, null, e);
        }
        catch (OperationCanceledException e)
        {
            throw new CatalogException(
                new CatalogError
                {
                    Code = CatalogErrorCode.Timeout,
                    Operation = operation,
                    Url = url,
                    Status = (long?)status,
                    Message = "The request exceeded TimeoutMs.",
                },
                e);
        }
        catch (Exception e) when (e is HttpRequestException or System.IO.IOException)
        {
            throw new CatalogException(
                new CatalogError
                {
                    Code = CatalogErrorCode.ConnectionError,
                    Operation = operation,
                    Url = url,
                    Status = (long?)status,
                    Message = $"The HTTP transfer failed: {e.Message}",
                },
                e);
        }
    }

    /// <summary>Returns the body of a failure response, or null if it is not a JSON object.</summary>
    private static JsonElement? JsonObjectOf(byte[] body)
    {
        try
        {
            return Json.Parse(body) is JsonObject value ? JsonSerializer.SerializeToElement(value) : null;
        }
        catch (JsonException)
        {
            // The HTTP status matters more than an unreadable body
            return null;
        }
    }

    /// <summary>
    /// Parses a URL without changing it. By default, <see cref="Uri"/> would change some escapes and
    /// remove segments such as <c>..</c>, and publications can have any URL.
    /// </summary>
    private static Uri HttpUrl(string url, CatalogOperation operation)
    {
        var fragment = url.IndexOf('#');
        // Uri doesn't add a missing path either
        var sent = Regex.Replace(fragment < 0 ? url : url[..fragment], @"\A([^:/?]+://[^/?]+)(\?|\z)", "$1/$2");
        // Uri escapes the characters outside ASCII only if it may also change the rest
        var exact = new UriCreationOptions
        {
            DangerousDisablePathAndQueryCanonicalization = sent.All(char.IsAscii),
        };
        return !sent.Any(c => c <= ' ' || c == '\u007f') && Uri.TryCreate(sent, exact, out var uri)
            && (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps)
            && uri.Host.Length > 0 && uri.UserInfo.Length == 0
            && !Regex.IsMatch(sent, "^[^:]*:///")
                ? uri
                : throw InvalidInput(
                    operation, url, "Supply an absolute HTTP(S) URL with a host and no credentials.");
    }

    private static CatalogException HttpFailure(
        CatalogOperation operation, string url, long status, JsonElement? body, Exception? cause = null) =>
        new(
            new CatalogError
            {
                Code = CatalogErrorCode.HttpError,
                Operation = operation,
                Url = url,
                Status = status,
                Message = $"HTTP {status} for {url}",
                ResponseJson = body,
            },
            cause);

    private static CatalogException InvalidInput(CatalogOperation operation, string? url, string message) =>
        new(new CatalogError
        {
            Code = CatalogErrorCode.InvalidInput,
            Operation = operation,
            Url = url,
            Message = message,
        });

    private static CatalogException InvalidResponse(
        CatalogOperation operation, string url, string message, Exception? cause = null) =>
        new(
            new CatalogError
            {
                Code = CatalogErrorCode.InvalidResponse,
                Operation = operation,
                Url = url,
                Status = 200,
                Message = message,
            },
            cause);
}
