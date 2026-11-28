//! The HTTP interface of the catalog clients, with ureq and reqwest implementations.

use std::error::Error;
use std::fmt;
use std::future::Future;
use std::pin::Pin;
use std::time::Duration;

/// HTTP for [`CatalogClient`](crate::CatalogClient). Implement it to use your own HTTP library.
pub trait HttpClient: Send + Sync {
    /// GET `url` with `Accept-Encoding: identity`. Don't follow redirects or retry. `timeout`
    /// covers the whole response, body included. Return `Ok` for any HTTP status.
    fn get(&self, url: &str, timeout: Duration) -> Result<HttpResponse, HttpError>;
}

/// The future that [`AsyncHttpClient::get`] returns.
pub type BoxFuture<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

/// HTTP for [`AsyncCatalogClient`](crate::AsyncCatalogClient). Implement it to use your own HTTP
/// library.
pub trait AsyncHttpClient: Send + Sync {
    /// Same as [`HttpClient::get`]. Wrap the body in `Box::pin(async move { .. })`.
    fn get<'a>(&'a self, url: &'a str, timeout: Duration) -> BoxFuture<'a, Result<HttpResponse, HttpError>>;
}

/// The response to a GET request.
#[derive(Debug)]
pub struct HttpResponse {
    pub status: u16,
    /// The `Content-Encoding` header.
    pub content_encoding: Option<String>,
    /// The body, or the error from reading it.
    pub body: Result<Vec<u8>, HttpError>,
}

/// A failed request, or a body that couldn't be read in full.
#[derive(Debug)]
pub enum HttpError {
    /// The timeout ran out.
    Timeout(Box<dyn Error + Send + Sync>),
    /// Any other failure, such as a refused connection.
    Transfer(Box<dyn Error + Send + Sync>),
}

impl HttpError {
    pub(crate) fn into_source(self) -> Box<dyn Error + Send + Sync> {
        match self {
            HttpError::Timeout(source) | HttpError::Transfer(source) => source,
        }
    }
}

impl fmt::Display for HttpError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            HttpError::Timeout(source) | HttpError::Transfer(source) => source.fmt(f),
        }
    }
}

impl Error for HttpError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            HttpError::Timeout(source) | HttpError::Transfer(source) => source.source(),
        }
    }
}

#[cfg(feature = "reqwest")]
pub use self::reqwest_client::ReqwestClient;
#[cfg(feature = "ureq")]
pub use self::ureq_client::UreqClient;

#[cfg(feature = "ureq")]
mod ureq_client {
    use std::io;
    use std::time::Duration;

    use ureq::Agent;

    use super::{HttpClient, HttpError, HttpResponse};

    /// [`HttpClient`] with ureq and rustls.
    #[derive(Debug, Clone)]
    pub struct UreqClient {
        agent: Agent,
    }

    impl Default for UreqClient {
        fn default() -> Self {
            Self::new()
        }
    }

    impl UreqClient {
        pub fn new() -> Self {
            let agent = Agent::config_builder()
                .http_status_as_error(false)
                .max_redirects(0)
                .max_redirects_will_error(false)
                .build()
                .into();
            UreqClient { agent }
        }
    }

    impl HttpClient for UreqClient {
        fn get(&self, url: &str, timeout: Duration) -> Result<HttpResponse, HttpError> {
            let response = self
                .agent
                .get(url)
                .header("Accept-Encoding", "identity")
                .config()
                .timeout_global(Some(timeout))
                .build()
                .call()
                .map_err(http_error)?;
            let status = response.status().as_u16();
            let content_encoding =
                response.headers().get("Content-Encoding").map(|value| value.to_str().unwrap_or_default().to_owned());
            let body = response.into_body().with_config().limit(u64::MAX).read_to_vec().map_err(http_error);
            Ok(HttpResponse { status, content_encoding, body })
        }
    }

    fn http_error(e: ureq::Error) -> HttpError {
        let timeout = matches!(&e, ureq::Error::Timeout(_))
            || matches!(&e, ureq::Error::Io(inner) if inner.kind() == io::ErrorKind::TimedOut);
        if timeout {
            HttpError::Timeout(e.into())
        } else {
            HttpError::Transfer(e.into())
        }
    }
}

#[cfg(feature = "reqwest")]
mod reqwest_client {
    use std::time::Duration;

    use reqwest::redirect::Policy;
    use reqwest::Client;

    use super::{AsyncHttpClient, BoxFuture, HttpError, HttpResponse};

    /// [`AsyncHttpClient`] with reqwest and rustls. Needs a tokio runtime.
    #[derive(Debug, Clone)]
    pub struct ReqwestClient {
        client: Client,
    }

    impl Default for ReqwestClient {
        fn default() -> Self {
            Self::new()
        }
    }

    impl ReqwestClient {
        /// # Panics
        ///
        /// If reqwest can't set up TLS, like [`Client::new`].
        pub fn new() -> Self {
            let client = Client::builder().redirect(Policy::none()).build().expect("reqwest can set up TLS");
            ReqwestClient { client }
        }
    }

    impl AsyncHttpClient for ReqwestClient {
        fn get<'a>(&'a self, url: &'a str, timeout: Duration) -> BoxFuture<'a, Result<HttpResponse, HttpError>> {
            Box::pin(async move {
                let response = self
                    .client
                    .get(url)
                    .header("Accept-Encoding", "identity")
                    .timeout(timeout)
                    .send()
                    .await
                    .map_err(http_error)?;
                let status = response.status().as_u16();
                let content_encoding = response
                    .headers()
                    .get("Content-Encoding")
                    .map(|value| value.to_str().unwrap_or_default().to_owned());
                let body = response.bytes().await.map(Vec::from).map_err(http_error);
                Ok(HttpResponse { status, content_encoding, body })
            })
        }
    }

    fn http_error(e: reqwest::Error) -> HttpError {
        if e.is_timeout() {
            HttpError::Timeout(e.into())
        } else {
            HttpError::Transfer(e.into())
        }
    }
}
