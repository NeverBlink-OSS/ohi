//! Both clients with a fake HTTP client. Runs without the `ureq` and `reqwest` features.

use std::future::Future;
use std::io;
use std::pin::pin;
use std::sync::{Arc, Mutex};
use std::task::{Context, Poll, Waker};
use std::time::Duration;

use ohi::{
    AsyncCatalogClient, AsyncHttpClient, BoxFuture, CatalogClient, CatalogConfig, CatalogErrorCode, CatalogOperation,
    HttpClient, HttpError, HttpResponse, SearchRequest,
};
use serde_json::json;

type Answer = fn() -> Result<HttpResponse, HttpError>;
/// The URL and timeout of each request.
type Requests = Arc<Mutex<Vec<(String, Duration)>>>;

/// Records each request and answers with `answer`.
struct FakeHttp {
    requests: Requests,
    answer: Answer,
}

impl HttpClient for FakeHttp {
    fn get(&self, url: &str, timeout: Duration) -> Result<HttpResponse, HttpError> {
        self.requests.lock().unwrap().push((url.to_owned(), timeout));
        (self.answer)()
    }
}

impl AsyncHttpClient for FakeHttp {
    fn get<'a>(&'a self, url: &'a str, timeout: Duration) -> BoxFuture<'a, Result<HttpResponse, HttpError>> {
        Box::pin(async move { HttpClient::get(self, url, timeout) })
    }
}

/// Runs a future that is ready on the first poll, like the ones from [`FakeHttp`].
fn ready<T>(future: impl Future<Output = T>) -> T {
    match pin!(future).poll(&mut Context::from_waker(Waker::noop())) {
        Poll::Ready(output) => output,
        Poll::Pending => panic!("the future waits"),
    }
}

fn client(timeout_ms: Option<i64>, answer: Answer) -> (CatalogClient, Requests) {
    let requests = Arc::new(Mutex::new(Vec::new()));
    let http = FakeHttp { requests: requests.clone(), answer };
    let config = CatalogConfig { timeout_ms, ..CatalogConfig::default() };
    (CatalogClient::with_http(&config, http).unwrap(), requests)
}

fn ok(body: &[u8]) -> Result<HttpResponse, HttpError> {
    Ok(HttpResponse { status: 200, content_encoding: None, body: Ok(body.to_vec()) })
}

fn error(message: &str) -> Box<dyn std::error::Error + Send + Sync> {
    io::Error::other(message.to_owned()).into()
}

#[test]
fn searches_ohi_dev_with_the_timeout_of_the_settings() {
    let (client, requests) = client(Some(1500), || {
        let body =
            json!({"hits": [], "found": 0, "page": 1, "search_cutoff": false, "request_params": {"per_page": 10}});
        ok(body.to_string().as_bytes())
    });
    let result = client.search(&SearchRequest::new("sensors".into())).unwrap();
    assert_eq!((result.total, result.page, result.per_page), (0, 1, 10));
    let requests = requests.lock().unwrap();
    assert_eq!(requests.len(), 1);
    let (url, timeout) = &requests[0];
    assert!(url.starts_with("https://api.ohi.dev/search/collections/packages_latest/documents/search?q=sensors&"));
    assert_eq!(*timeout, Duration::from_millis(1500));
}

#[test]
fn uses_the_default_timeout() {
    let (client, requests) = client(None, || ok(b"x"));
    assert_eq!(client.get("https://example.org/a").unwrap(), b"x");
    assert_eq!(requests.lock().unwrap()[0], ("https://example.org/a".to_owned(), Duration::from_secs(30)));
}

#[test]
fn maps_http_errors_to_catalog_errors() {
    let url = "https://example.org/a";
    let cases: [(Answer, CatalogErrorCode, Option<i64>); 4] = [
        (|| Err(HttpError::Timeout(error("slow"))), CatalogErrorCode::Timeout, None),
        (|| Err(HttpError::Transfer(error("refused"))), CatalogErrorCode::ConnectionError, None),
        (
            || Ok(HttpResponse { status: 200, content_encoding: None, body: Err(HttpError::Timeout(error("slow"))) }),
            CatalogErrorCode::Timeout,
            Some(200),
        ),
        (
            || Ok(HttpResponse { status: 200, content_encoding: Some(" GZIP ".into()), body: Ok(vec![]) }),
            CatalogErrorCode::InvalidResponse,
            Some(200),
        ),
    ];
    for (answer, code, status) in cases {
        let failure = client(None, answer).0.get(url).unwrap_err();
        assert_eq!(failure.error.code, code, "{}", failure.error.message);
        assert_eq!(failure.error.operation, CatalogOperation::Get);
        assert_eq!(failure.error.target_url.as_deref(), Some(url));
        assert_eq!(failure.error.status, status);
    }
}

#[test]
fn keeps_the_cause_of_a_transfer_failure() {
    let failure =
        client(None, || Err(HttpError::Transfer(error("refused")))).0.get("https://example.org/a").unwrap_err();
    assert_eq!(failure.error.message, "The HTTP transfer failed: refused");
    assert_eq!(std::error::Error::source(&failure).unwrap().to_string(), "refused");
}

#[test]
fn the_async_client_inspects_a_reference_with_its_own_http_client() {
    let requests = Arc::new(Mutex::new(Vec::new()));
    let http = FakeHttp { requests: requests.clone(), answer: || Err(HttpError::Timeout(error("slow"))) };
    let client = AsyncCatalogClient::with_http(&CatalogConfig::default(), http).unwrap();
    let failure = ready(client.inspect("w3c/dcat@3")).unwrap_err();
    assert_eq!(failure.error.code, CatalogErrorCode::Timeout);
    assert_eq!(failure.error.operation, CatalogOperation::Search);
    let requests = requests.lock().unwrap();
    assert_eq!(requests.len(), 1);
    assert!(requests[0].0.starts_with("https://api.ohi.dev/search/collections/packages_latest_revision/"));
    assert_eq!(requests[0].1, Duration::from_secs(30));
}

#[test]
fn the_async_client_gets_files() {
    let http = FakeHttp { requests: Arc::default(), answer: || ok(b"x") };
    let client = AsyncCatalogClient::with_http(&CatalogConfig::default(), http).unwrap();
    assert_eq!(ready(client.get("https://example.org/a")).unwrap(), b"x");
}
