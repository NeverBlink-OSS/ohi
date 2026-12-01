//! The blocking catalog client, and the code it shares with the async one.

use std::error::Error;
use std::fmt;
use std::sync::Arc;
use std::time::Duration;

use serde_json::{Map, Value};

use crate::http::{HttpClient, HttpError, HttpResponse};
use crate::pages::uri_component;
use crate::publication::{decode_publication, is_new, require_lists, InvalidMetadata};
use crate::version_tag::parse_version_tag;
use crate::{
    CatalogConfig, CatalogError, CatalogErrorCode, CatalogOperation, DomainList, Format, JsonValue, Publication,
    SearchHit, SearchRequest, SearchResult,
};

const SEARCH_PATH: &str = "/search/collections/packages/documents/search";
const DEFAULT_SEARCH_URL: &str = "https://api.ohi.dev/search/collections/packages/documents/search";
const DEFAULT_QUERY_BY: &str = "title,name,description,namespace";
const DEFAULT_TIMEOUT_MS: u64 = 30000;
/// Required lists. The generated model would turn a missing list into an empty one.
const HIT_LISTS: &[&str] = &["authors", "formats", "keywords", "licenses", "original_sources", "publishers"];
const FACET_LISTS: &[&str] = &["counts"];

/// A catalog error. `error` is the serializable record.
#[derive(Debug)]
pub struct CatalogException {
    pub error: CatalogError,
    source: Option<Box<dyn Error + Send + Sync>>,
}

impl fmt::Display for CatalogException {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.error.message)
    }
}

impl Error for CatalogException {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        self.source.as_deref().map(|source| source as &(dyn Error + 'static))
    }
}

fn failure(
    code: CatalogErrorCode,
    operation: &CatalogOperation,
    url: Option<&str>,
    status: Option<u16>,
    message: impl Into<String>,
) -> CatalogException {
    let error = CatalogError {
        code,
        operation: *operation,
        message: message.into(),
        target_url: url.map(str::to_owned),
        status: status.map(|status| status as i64),
        response_json: None,
    };
    CatalogException { error, source: None }
}

impl CatalogException {
    fn caused_by(mut self, source: impl Into<Box<dyn Error + Send + Sync>>) -> Self {
        self.source = Some(source.into());
        self
    }
}

/// An ontology reference, `namespace/name` or `namespace/name@version`.
struct Reference<'a> {
    namespace: &'a str,
    name: &'a str,
    version: Option<&'a str>,
}

/// Same as the regex the other SDKs use: `([^/@\s`]+)/([^/@\s`]+)(?:@([^/@\s+`]+))?`.
fn reference(text: &str) -> Option<Reference<'_>> {
    let part = |part: &str, extra: &[char]| {
        !part.is_empty()
            && !part.chars().any(|c| c == '/' || c == '@' || c == '`' || c.is_whitespace() || extra.contains(&c))
    };
    let (namespace, rest) = text.split_once('/')?;
    let (name, version) = match rest.split_once('@') {
        Some((name, version)) => (name, Some(version)),
        None => (rest, None),
    };
    (part(namespace, &[]) && part(name, &[]) && version.is_none_or(|v| part(v, &['+']))).then_some(Reference {
        namespace,
        name,
        version,
    })
}

/// Accepts absolute HTTP(S) URLs with a host, no credentials and only printable ASCII.
pub(crate) fn http_url(url: &str, operation: &CatalogOperation) -> Result<(), CatalogException> {
    let valid = url.bytes().all(|byte| byte.is_ascii_graphic())
        && url.split_once("://").is_some_and(|(scheme, rest)| {
            let authority = rest.split(['/', '?', '#']).next().unwrap_or_default();
            (scheme.eq_ignore_ascii_case("http") || scheme.eq_ignore_ascii_case("https"))
                && !authority.is_empty()
                && !authority.starts_with(':')
                && !authority.contains('@')
        });
    if valid {
        Ok(())
    } else {
        Err(failure(
            CatalogErrorCode::InvalidInput,
            operation,
            Some(url),
            None,
            "Supply an absolute HTTP(S) URL with a host and no credentials.",
        ))
    }
}

/// Percent-encodes a query parameter value.
fn query_component(value: &str) -> String {
    let mut encoded = String::with_capacity(value.len());
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || b"-_.~".contains(&byte) {
            encoded.push(byte as char);
        } else {
            encoded.push_str(&format!("%{byte:02X}"));
        }
    }
    encoded
}

/// Converts a raw search response into a `SearchResult`.
fn search_result(body: &[u8], page: i64, per_page: i64) -> Result<SearchResult, InvalidMetadata> {
    let raw: Value = serde_json::from_slice(body)?;
    let raw = raw
        .as_object()
        .filter(|raw| {
            !raw.contains_key("grouped_hits")
                && raw.get("hits").is_some_and(Value::is_array)
                && raw.get("request_params").is_some_and(Value::is_object)
        })
        .ok_or_else(|| InvalidMetadata::new("expected an ungrouped search response with hits and request_params"))?;
    let raw_hits = raw["hits"].as_array().map_or(&[][..], Vec::as_slice);
    let mut hits = Vec::new();
    for hit in raw_hits {
        let mut document = hit
            .get("document")
            .and_then(Value::as_object)
            .cloned()
            .ok_or_else(|| InvalidMetadata::new("expected a search hit document"))?;
        require_lists(&document, HIT_LISTS)?;
        // Drop formats newer than this SDK, and hits left with none
        if let Some(Value::Array(formats)) = document.get_mut("formats") {
            let any = !formats.is_empty();
            formats.retain(|format| !is_new::<Format>(Some(format)));
            if any && formats.is_empty() {
                continue;
            }
        }
        hits.push(Value::Object(document));
    }
    let mut result = Map::new();
    result.insert("hits".into(), Value::Array(hits));
    for (from, key, to) in [
        (raw, "found", "total"),
        (raw, "page", "page"),
        (&raw["request_params"].as_object().cloned().unwrap_or_default(), "per_page", "per_page"),
        (raw, "search_cutoff", "search_cutoff"),
    ] {
        if let Some(value) = from.get(key) {
            result.insert(to.into(), value.clone());
        }
    }
    if let Some(facets) = raw.get("facet_counts") {
        let list = facets.as_array().ok_or_else(|| InvalidMetadata::new("expected facet_counts to be a list"))?;
        for facet in list {
            let facet = facet.as_object().ok_or_else(|| InvalidMetadata::new("expected a facet to be an object"))?;
            require_lists(facet, FACET_LISTS)?;
        }
        result.insert("facet_counts".into(), facets.clone());
    }
    let decoded: SearchResult = serde_json::from_value(Value::Object(result))?;
    if decoded.page != page || decoded.per_page != per_page || raw_hits.len() as u64 > per_page.unsigned_abs() {
        return Err(InvalidMetadata::new("the response does not match the requested page and page size"));
    }
    Ok(decoded)
}

/// What the blocking and async clients share: settings, building requests, reading responses.
#[derive(Debug, Clone)]
pub(crate) struct Catalog {
    search_url: String,
    latest_url: String,
    latest_revision_url: String,
    files_url: String,
    pub(crate) domains_url: String,
    query_by: String,
    pub(crate) timeout: Duration,
}

/// One search that `latest` may run.
pub(crate) struct LatestSearch {
    pub(crate) endpoint: String,
    pub(crate) request: SearchRequest,
    /// Skip on HTTP 404, for hubs without this collection.
    pub(crate) optional: bool,
    namespace: String,
    name: String,
    original_version: Option<String>,
    version: Option<String>,
}

impl LatestSearch {
    pub(crate) fn hit(&self, result: SearchResult) -> Option<SearchHit> {
        result.hits.into_iter().find(|hit| {
            hit.namespace == self.namespace
                && hit.name == self.name
                && self.original_version.as_ref().is_none_or(|v| hit.original_version.as_ref() == Some(v))
                && self.version.as_ref().is_none_or(|v| hit.version == *v)
        })
    }

    pub(crate) fn skip(&self, error: &CatalogException) -> bool {
        self.optional && error.error.code == CatalogErrorCode::HttpError && error.error.status == Some(404)
    }
}

/// Where `inspect` fetches the publication from.
pub(crate) enum InspectTarget {
    Url(String),
    /// The base URL of the `latest` hit. Without a hit, `release`, or else HTTP 404.
    Latest {
        release: Option<String>,
    },
}

impl Catalog {
    pub(crate) fn new(config: &CatalogConfig) -> Result<Self, CatalogException> {
        let url = config.search_url.as_deref();
        let invalid =
            |message: String| failure(CatalogErrorCode::InvalidInput, &CatalogOperation::Configure, url, None, message);
        if url.is_none() != config.query_by.is_none() {
            return Err(invalid("Supply both search_url and query_by, or omit both.".into()));
        }
        if let Some(url) = url {
            http_url(url, &CatalogOperation::Configure)?;
            if url.contains('?') || url.contains('#') {
                return Err(invalid("Supply a search_url without a query or fragment.".into()));
            }
            if !url.ends_with(SEARCH_PATH) {
                return Err(invalid(format!("Supply a search_url that ends with {SEARCH_PATH}.")));
            }
        }
        let timeout_ms = match config.timeout_ms {
            None => DEFAULT_TIMEOUT_MS,
            Some(timeout) => u64::try_from(timeout)
                .ok()
                .filter(|&t| t > 0)
                .ok_or_else(|| invalid("Supply a positive timeout_ms.".into()))?,
        };
        let search_url = url.unwrap_or(DEFAULT_SEARCH_URL).to_owned();
        let base = &search_url[..search_url.len() - SEARCH_PATH.len()];
        Ok(Catalog {
            latest_url: format!("{base}/search/collections/packages_latest/documents/search"),
            latest_revision_url: format!("{base}/search/collections/packages_latest_revision/documents/search"),
            files_url: format!("{base}/files/packages/"),
            domains_url: format!("{base}/files/domains_v1.json"),
            query_by: config.query_by.clone().unwrap_or_else(|| DEFAULT_QUERY_BY.to_owned()),
            search_url,
            timeout: Duration::from_millis(timeout_ms),
        })
    }

    /// All releases if `all_releases` is set, else the latest versions.
    pub(crate) fn search_endpoint(&self, request: &SearchRequest) -> &str {
        if request.all_releases == Some(true) {
            &self.search_url
        } else {
            &self.latest_url
        }
    }

    /// `endpoint` with the query parameters of `request`.
    pub(crate) fn search_target(&self, endpoint: &str, request: &SearchRequest) -> String {
        let page = request.page.unwrap_or(1).to_string();
        let per_page = request.per_page.unwrap_or(10).to_string();
        let max_facet_values = request.max_facet_values.map(|value| value.to_string());
        let parameters = [
            ("q", Some(request.q.as_str())),
            ("query_by", Some(self.query_by.as_str())),
            ("page", Some(page.as_str())),
            ("per_page", Some(per_page.as_str())),
            ("filter_by", request.filter_by.as_deref()),
            ("sort_by", request.sort_by.as_deref()),
            ("facet_by", request.facet_by.as_deref()),
            ("max_facet_values", max_facet_values.as_deref()),
        ];
        let query: Vec<String> = parameters
            .into_iter()
            .filter_map(|(name, value)| value.map(|value| format!("{name}={}", query_component(value))))
            .collect();
        format!("{endpoint}?{}", query.join("&"))
    }

    /// Parses a search response from `endpoint`.
    pub(crate) fn search_result(
        &self,
        endpoint: &str,
        request: &SearchRequest,
        body: &[u8],
    ) -> Result<SearchResult, CatalogException> {
        search_result(body, request.page.unwrap_or(1), request.per_page.unwrap_or(10)).map_err(|e| {
            failure(
                CatalogErrorCode::InvalidResponse,
                &CatalogOperation::Search,
                Some(endpoint),
                Some(200),
                format!("The search response is invalid: {e}"),
            )
            .caused_by(e)
        })
    }

    /// The searches to try in order. The first one with a hit wins.
    pub(crate) fn latest_searches(&self, reference_text: &str) -> Result<Vec<LatestSearch>, CatalogException> {
        let Some(Reference { namespace, name, version }) = reference(reference_text) else {
            return Err(failure(
                CatalogErrorCode::InvalidInput,
                &CatalogOperation::Search,
                Some(reference_text),
                None,
                "Supply an ontology reference namespace/name[@version].",
            ));
        };
        let filter = format!("namespace:=`{namespace}` && name:=`{name}`");
        // := ignores case and separators, so it also matches look-alikes like w3c/DCAT. `hit`
        // checks the exact namespace and name.
        let search = |endpoint: &str, filter_by: String| LatestSearch {
            endpoint: endpoint.to_owned(),
            request: SearchRequest { filter_by: Some(filter_by), ..SearchRequest::new("*".into()) },
            optional: false,
            namespace: namespace.to_owned(),
            name: name.to_owned(),
            original_version: None,
            version: None,
        };
        let Some(version) = version else {
            return Ok(vec![search(&self.latest_url, filter)]);
        };
        let tag = parse_version_tag(version);
        let mut searches = Vec::new();
        // Latest revision. Hubs before 0.2.0 don't have packages_latest_revision.
        if tag.exact.is_none() {
            searches.push(LatestSearch {
                optional: true,
                original_version: Some(tag.original.to_owned()),
                ..search(&self.latest_revision_url, format!("{filter} && original_version:=`{}`", tag.original))
            });
        }
        // The release itself. Also covers hubs without revisions, and revisions not indexed yet.
        let release = tag.exact.unwrap_or(tag.original);
        searches.push(LatestSearch {
            version: Some(release.to_owned()),
            ..search(&self.search_url, format!("{filter} && version:=`{release}`"))
        });
        Ok(searches)
    }

    /// Where to fetch the publication for a URL or an ontology reference.
    pub(crate) fn inspect_target(&self, target: &str) -> Result<InspectTarget, CatalogException> {
        if let Some(Reference { namespace, name, version }) = reference(target) {
            let Some(version) = version else {
                return Ok(InspectTarget::Latest { release: None });
            };
            let tag = parse_version_tag(version);
            let path = [namespace, name, tag.exact.unwrap_or(version)].map(uri_component).join("/");
            let release = format!("{}{path}/", self.files_url);
            // Falls back to the release path if the catalog doesn't know the version
            return Ok(match tag.exact {
                Some(_) => InspectTarget::Url(release),
                None => InspectTarget::Latest { release: Some(release) },
            });
        }
        let lower = target.get(..8).unwrap_or(target).to_ascii_lowercase();
        if !(lower.starts_with("http://") || lower.starts_with("https://")) {
            return Err(failure(
                CatalogErrorCode::InvalidInput,
                &CatalogOperation::Inspect,
                Some(target),
                None,
                "Supply an absolute HTTP(S) URL or an ontology reference namespace/name[@version].",
            ));
        }
        Ok(InspectTarget::Url(target.to_owned()))
    }

    /// The hit's base URL, else `release`, else HTTP 404.
    pub(crate) fn inspect_url(
        &self,
        target: &str,
        hit: Option<SearchHit>,
        release: Option<String>,
    ) -> Result<String, CatalogException> {
        hit.map(|hit| hit.base_url).or(release).ok_or_else(|| {
            failure(
                CatalogErrorCode::HttpError,
                &CatalogOperation::Inspect,
                Some(target),
                Some(404),
                format!("No ontology matches {target}."),
            )
        })
    }

    /// Parses the publication fetched from `url`.
    pub(crate) fn publication(&self, url: &str, body: &[u8]) -> Result<Publication, CatalogException> {
        let invalid = |message: String| {
            failure(CatalogErrorCode::InvalidResponse, &CatalogOperation::Inspect, Some(url), Some(200), message)
        };
        let text = std::str::from_utf8(body)
            .map_err(|e| invalid(format!("The publication metadata is invalid: {e}")).caused_by(e))?;
        decode_publication(text).map_err(|e| invalid(format!("The publication metadata is invalid: {e}")).caused_by(e))
    }

    /// Parses the domain list. Drops unknown fields.
    pub(crate) fn domain_list(&self, body: &[u8]) -> Result<DomainList, CatalogException> {
        serde_json::from_slice(body).map_err(|e| {
            failure(
                CatalogErrorCode::InvalidResponse,
                &CatalogOperation::Domains,
                Some(&self.domains_url),
                Some(200),
                format!("The domain list is invalid: {e}"),
            )
            .caused_by(e)
        })
    }
}

/// The body, if the response is a complete HTTP 200 without a content encoding.
pub(crate) fn response_body(
    operation: CatalogOperation,
    url: &str,
    response: Result<HttpResponse, HttpError>,
) -> Result<Vec<u8>, CatalogException> {
    let transfer = |e: HttpError, status: Option<u16>| {
        let (code, message) = match &e {
            HttpError::Timeout(_) => (CatalogErrorCode::Timeout, "The request exceeded timeout_ms.".to_owned()),
            HttpError::Transfer(_) => (CatalogErrorCode::ConnectionError, format!("The HTTP transfer failed: {e}")),
        };
        failure(code, &operation, Some(url), status, message).caused_by(e.into_source())
    };
    let response = response.map_err(|e| transfer(e, None))?;
    let status = response.status;
    let encoding = response.content_encoding.map(|value| value.trim().to_ascii_lowercase());
    let body = response.body;
    if status != 200 {
        let mut error = failure(
            CatalogErrorCode::HttpError,
            &operation,
            Some(url),
            Some(status),
            format!("HTTP {status} for {url}"),
        );
        // Report the status even if the body is unreadable or not a JSON object
        if let Ok(Value::Object(object)) = body.map(|body| serde_json::from_slice(&body).unwrap_or_default()) {
            error.error.response_json = Some(JsonValue(Value::Object(object)));
        }
        return Err(error);
    }
    let body = body.map_err(|e| transfer(e, Some(status)))?;
    if encoding.is_some_and(|encoding| encoding != "identity") {
        return Err(failure(
            CatalogErrorCode::InvalidResponse,
            &operation,
            Some(url),
            Some(status),
            "The response has an unsupported HTTP content encoding.",
        ));
    }
    Ok(body)
}

/// Blocking client: searches the catalog (ohi.dev by default), inspects publications and downloads
/// files. Thread-safe. No redirects, no retries.
///
/// [`new`](Self::new) and [`with_config`](Self::with_config) use [`UreqClient`](crate::UreqClient)
/// (`ureq` feature). [`with_http`](Self::with_http) takes any [`HttpClient`]. For async code, use
/// [`AsyncCatalogClient`](crate::AsyncCatalogClient).
#[derive(Clone)]
pub struct CatalogClient {
    catalog: Catalog,
    http: Arc<dyn HttpClient>,
}

impl fmt::Debug for CatalogClient {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("CatalogClient").field("catalog", &self.catalog).finish_non_exhaustive()
    }
}

#[cfg(feature = "ureq")]
impl Default for CatalogClient {
    fn default() -> Self {
        Self::new()
    }
}

impl CatalogClient {
    /// A client for ohi.dev.
    #[cfg(feature = "ureq")]
    pub fn new() -> Self {
        Self::with_config(&CatalogConfig::default()).expect("the default settings are valid")
    }

    /// A client with custom settings. Set both `search_url` and `query_by`, or neither.
    #[cfg(feature = "ureq")]
    pub fn with_config(config: &CatalogConfig) -> Result<Self, CatalogException> {
        Self::with_http(config, crate::UreqClient::new())
    }

    /// Like [`with_config`](Self::with_config), but sends requests with `http`.
    pub fn with_http(config: &CatalogConfig, http: impl HttpClient + 'static) -> Result<Self, CatalogException> {
        Ok(CatalogClient { catalog: Catalog::new(config)?, http: Arc::new(http) })
    }

    /// Searches the latest version of each ontology, or every release if `all_releases` is set.
    pub fn search(&self, request: &SearchRequest) -> Result<SearchResult, CatalogException> {
        self.search_at(self.catalog.search_endpoint(request), request)
    }

    fn search_at(&self, endpoint: &str, request: &SearchRequest) -> Result<SearchResult, CatalogException> {
        let target = self.catalog.search_target(endpoint, request);
        let body = self.request(&target, CatalogOperation::Search, endpoint)?;
        self.catalog.search_result(endpoint, request, &body)
    }

    /// Finds the search hit for an ontology reference, or `None`:
    ///
    /// - `namespace/name`: the latest version
    /// - `namespace/name@1.0`: the latest revision of 1.0
    /// - `namespace/name@1.0-no-revision`: 1.0 without its revisions
    /// - `namespace/name@1.0-revision-2026-12-01`: exactly that revision
    pub fn latest(&self, reference: &str) -> Result<Option<SearchHit>, CatalogException> {
        for search in self.catalog.latest_searches(reference)? {
            match self.search_at(&search.endpoint, &search.request) {
                Ok(result) => {
                    if let Some(hit) = search.hit(result) {
                        return Ok(Some(hit));
                    }
                }
                Err(e) if search.skip(&e) => {}
                Err(e) => return Err(e),
            }
        }
        Ok(None)
    }

    /// Fetches publication metadata from an HTTP(S) URL or an ontology reference (see
    /// [`latest`](Self::latest)). Doesn't fetch dependencies.
    pub fn inspect(&self, target: &str) -> Result<Publication, CatalogException> {
        let url = match self.catalog.inspect_target(target)? {
            InspectTarget::Url(url) => url,
            InspectTarget::Latest { release } => self.catalog.inspect_url(target, self.latest(target)?, release)?,
        };
        http_url(&url, &CatalogOperation::Inspect)?;
        let body = self.request(&url, CatalogOperation::Inspect, &url)?;
        self.catalog.publication(&url, &body)
    }

    /// Downloads a file from an HTTP(S) URL.
    pub fn get(&self, url: &str) -> Result<Vec<u8>, CatalogException> {
        http_url(url, &CatalogOperation::Get)?;
        self.request(url, CatalogOperation::Get, url)
    }

    /// Fetches the Hub's domain list, with the metadata of the domain ids that publications and
    /// search hits hold. Fetch it again to see new domains. Drops unknown fields.
    pub fn domains(&self) -> Result<DomainList, CatalogException> {
        let url = &self.catalog.domains_url;
        let body = self.request(url, CatalogOperation::Domains, url)?;
        self.catalog.domain_list(&body)
    }

    fn request(&self, target: &str, operation: CatalogOperation, url: &str) -> Result<Vec<u8>, CatalogException> {
        response_body(operation, url, self.http.get(target, self.catalog.timeout))
    }
}
