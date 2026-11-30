# ohi SDK for Rust

Search ontologies on [ohi.dev](https://ohi.dev), inspect their metadata, download selected files and save file selections.

Works with Rust 1.85 or later:

```sh
cargo add ohi-sdk
```

The crate is `ohi-sdk`; import it as `ohi`. Search, inspect the first hit and download its first file:

```rust
use ohi::{CatalogClient, SearchRequest};

let client = CatalogClient::new();
let page = client.search(&SearchRequest { page: Some(1), per_page: Some(10), ..SearchRequest::new("sensors".into()) })?;
if let Some(hit) = page.hits.first() {
    let publication = client.inspect(&hit.base_url)?;
    let artifact = &publication.artifacts[0];
    let content = client.get(&artifact.url)?;
}
```

`inspect` and `latest` also take an [ontology reference](https://ohi.dev/docs/reference/cli/#ontology-references-and-formats) such as `w3c/dcat@3`:

```rust
let hit = client.latest("w3c/dcat@3")?; // search hit, or None
let publication = client.inspect("w3c/dcat@3")?;
```

## Blocking or async

| Feature | Client |
| --- | --- |
| `ureq` (default) | `CatalogClient`, blocking |
| `reqwest` | `AsyncCatalogClient`, async, on tokio |

```sh
cargo add ohi-sdk --no-default-features --features serde,reqwest
```

```rust
use ohi::{AsyncCatalogClient, SearchRequest};

let client = AsyncCatalogClient::new();
let page = client.search(&SearchRequest::new("sensors".into())).await?;
```

For another HTTP library, turn off both features, implement `ohi::HttpClient` or `ohi::AsyncHttpClient`, and pass it to `with_http`.

See the [SDK documentation](https://ohi.dev/docs/reference/sdks/) for configuration, file selections, metadata and errors.
