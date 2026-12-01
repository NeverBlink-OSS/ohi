//! The catalog tests with `AsyncCatalogClient` and reqwest.

use ohi::{AsyncCatalogClient, DomainList, Publication, SearchHit, SearchResult};
use tokio::runtime::Runtime;

/// Blocks on the async client, so the shared tests can use it like `CatalogClient`.
#[derive(Debug)]
struct Client {
    client: AsyncCatalogClient,
    runtime: Runtime,
}

impl Client {
    fn new() -> Self {
        Self::with_config(&CatalogConfig::default()).unwrap()
    }

    fn with_config(config: &CatalogConfig) -> Result<Self, CatalogException> {
        let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        Ok(Client { client: AsyncCatalogClient::with_config(config)?, runtime })
    }

    fn search(&self, request: &SearchRequest) -> Result<SearchResult, CatalogException> {
        self.runtime.block_on(self.client.search(request))
    }

    fn latest(&self, reference: &str) -> Result<Option<SearchHit>, CatalogException> {
        self.runtime.block_on(self.client.latest(reference))
    }

    fn inspect(&self, target: &str) -> Result<Publication, CatalogException> {
        self.runtime.block_on(self.client.inspect(target))
    }

    fn get(&self, url: &str) -> Result<Vec<u8>, CatalogException> {
        self.runtime.block_on(self.client.get(url))
    }

    fn domains(&self) -> Result<DomainList, CatalogException> {
        self.runtime.block_on(self.client.domains())
    }
}

include!("shared/catalog.rs");
