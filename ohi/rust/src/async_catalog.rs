//! The async catalog client.

use std::fmt;
use std::sync::Arc;

use crate::catalog::{http_url, response_body, Catalog, InspectTarget};
use crate::http::AsyncHttpClient;
use crate::{
    CatalogConfig, CatalogException, CatalogOperation, DomainList, Publication, SearchHit, SearchRequest, SearchResult,
};

/// Async version of [`CatalogClient`](crate::CatalogClient), with the same methods and settings.
///
/// [`new`](Self::new) and [`with_config`](Self::with_config) use
/// [`ReqwestClient`](crate::ReqwestClient) (`reqwest` feature). [`with_http`](Self::with_http)
/// takes any [`AsyncHttpClient`].
#[derive(Clone)]
pub struct AsyncCatalogClient {
    catalog: Catalog,
    http: Arc<dyn AsyncHttpClient>,
}

impl fmt::Debug for AsyncCatalogClient {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("AsyncCatalogClient").field("catalog", &self.catalog).finish_non_exhaustive()
    }
}

#[cfg(feature = "reqwest")]
impl Default for AsyncCatalogClient {
    fn default() -> Self {
        Self::new()
    }
}

impl AsyncCatalogClient {
    /// A client for ohi.dev.
    #[cfg(feature = "reqwest")]
    pub fn new() -> Self {
        Self::with_config(&CatalogConfig::default()).expect("the default settings are valid")
    }

    /// A client with custom settings. Set both `search_url` and `query_by`, or neither.
    #[cfg(feature = "reqwest")]
    pub fn with_config(config: &CatalogConfig) -> Result<Self, CatalogException> {
        Self::with_http(config, crate::ReqwestClient::new())
    }

    /// Like [`with_config`](Self::with_config), but sends requests with `http`.
    pub fn with_http(config: &CatalogConfig, http: impl AsyncHttpClient + 'static) -> Result<Self, CatalogException> {
        Ok(AsyncCatalogClient { catalog: Catalog::new(config)?, http: Arc::new(http) })
    }

    /// Searches the latest version of each ontology, or every release if `all_releases` is set.
    pub async fn search(&self, request: &SearchRequest) -> Result<SearchResult, CatalogException> {
        self.search_at(self.catalog.search_endpoint(request), request).await
    }

    async fn search_at(&self, endpoint: &str, request: &SearchRequest) -> Result<SearchResult, CatalogException> {
        let target = self.catalog.search_target(endpoint, request);
        let body = self.request(&target, CatalogOperation::Search, endpoint).await?;
        self.catalog.search_result(endpoint, request, &body)
    }

    /// See [`CatalogClient::latest`](crate::CatalogClient::latest).
    pub async fn latest(&self, reference: &str) -> Result<Option<SearchHit>, CatalogException> {
        for search in self.catalog.latest_searches(reference)? {
            match self.search_at(&search.endpoint, &search.request).await {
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

    /// See [`CatalogClient::inspect`](crate::CatalogClient::inspect).
    pub async fn inspect(&self, target: &str) -> Result<Publication, CatalogException> {
        let url = match self.catalog.inspect_target(target)? {
            InspectTarget::Url(url) => url,
            InspectTarget::Latest { release } => {
                self.catalog.inspect_url(target, self.latest(target).await?, release)?
            }
        };
        http_url(&url, &CatalogOperation::Inspect)?;
        let body = self.request(&url, CatalogOperation::Inspect, &url).await?;
        self.catalog.publication(&url, &body)
    }

    /// Downloads a file from an HTTP(S) URL.
    pub async fn get(&self, url: &str) -> Result<Vec<u8>, CatalogException> {
        http_url(url, &CatalogOperation::Get)?;
        self.request(url, CatalogOperation::Get, url).await
    }

    /// See [`CatalogClient::domains`](crate::CatalogClient::domains).
    pub async fn domains(&self) -> Result<DomainList, CatalogException> {
        let url = &self.catalog.domains_url;
        let body = self.request(url, CatalogOperation::Domains, url).await?;
        self.catalog.domain_list(&body)
    }

    async fn request(&self, target: &str, operation: CatalogOperation, url: &str) -> Result<Vec<u8>, CatalogException> {
        response_body(operation, url, self.http.get(target, self.catalog.timeout).await)
    }
}
