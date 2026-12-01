// Catalog tests against a local HTTP server. catalog_ureq.rs and catalog_reqwest.rs include this
// file, each with its own `Client`.

use std::collections::HashMap;
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use ohi::{
    CatalogConfig, CatalogError, CatalogErrorCode, CatalogException, CatalogOperation, Format,
    SearchRequest,
};
use serde_json::{json, Value};

const SEARCH_PATH: &str = "/search/collections/packages/documents/search";
const LATEST_PATH: &str = "/search/collections/packages_latest/documents/search";
const REVISION_PATH: &str = "/search/collections/packages_latest_revision/documents/search";
// Long enough for the headers to arrive even on a slow CI runner, so the stalled-body tests see
// the status. The server stalls for much longer.
const STALL_TIMEOUT_MS: i64 = 1000;
const STALL: Duration = Duration::from_secs(10);

/// The response for a path. With `stall`, the server sends part of the body and stops.
#[derive(Clone)]
struct Route {
    status: u16,
    body: Vec<u8>,
    headers: Vec<(String, String)>,
    stall: bool,
}

/// A received request: path with query, and Accept-Encoding.
#[derive(Debug, Clone, PartialEq)]
struct Request {
    path: String,
    encoding: Option<String>,
}

fn request(path: &str) -> Request {
    Request { path: path.into(), encoding: Some("identity".into()) }
}

/// A server on 127.0.0.1 for one test.
struct Server {
    base: String,
    routes: Arc<Mutex<HashMap<String, Route>>>,
    requests: Arc<Mutex<Vec<Request>>>,
}

impl Server {
    fn start() -> Server {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        let routes: Arc<Mutex<HashMap<String, Route>>> = Arc::default();
        let requests: Arc<Mutex<Vec<Request>>> = Arc::default();
        let (shared_routes, shared_requests) = (routes.clone(), requests.clone());
        thread::spawn(move || {
            for stream in listener.incoming().flatten() {
                let (routes, requests) = (shared_routes.clone(), shared_requests.clone());
                thread::spawn(move || answer(stream, &routes, &requests));
            }
        });
        Server { base, routes, requests }
    }

    fn route_with(
        &self,
        path: &str,
        body: impl Into<Vec<u8>>,
        status: u16,
        headers: &[(&str, &str)],
        stall: bool,
    ) -> String {
        let headers = headers.iter().map(|(k, v)| (k.to_string(), v.to_string())).collect();
        self.routes.lock().unwrap().insert(path.into(), Route { status, body: body.into(), headers, stall });
        format!("{}{path}", self.base)
    }

    fn route(&self, path: &str, body: impl Into<Vec<u8>>) -> String {
        self.route_with(path, body, 200, &[], false)
    }

    fn route_status(&self, path: &str, body: &str, status: u16) -> String {
        self.route_with(path, body, status, &[], false)
    }

    fn requests(&self) -> Vec<Request> {
        self.requests.lock().unwrap().clone()
    }

    fn paths(&self) -> Vec<String> {
        self.requests().iter().map(|r| r.path.split('?').next().unwrap().to_owned()).collect()
    }

    fn client_at(&self, prefix: &str, query_by: &str) -> Client {
        Client::with_config(&CatalogConfig {
            search_url: Some(format!("{}{prefix}{SEARCH_PATH}", self.base)),
            query_by: Some(query_by.into()),
            timeout_ms: None,
        })
        .unwrap()
    }

    fn client(&self) -> Client {
        self.client_at("", "name,description")
    }
}

fn answer(mut stream: TcpStream, routes: &Mutex<HashMap<String, Route>>, requests: &Mutex<Vec<Request>>) {
    let mut reader = BufReader::new(stream.try_clone().unwrap());
    let mut line = String::new();
    reader.read_line(&mut line).unwrap();
    let target = line.split(' ').nth(1).unwrap_or_default().to_owned();
    let mut encoding = None;
    loop {
        let mut header = String::new();
        if reader.read_line(&mut header).unwrap_or(0) == 0 || header.trim().is_empty() {
            break;
        }
        if let Some((name, value)) = header.split_once(':') {
            if name.eq_ignore_ascii_case("accept-encoding") {
                encoding = Some(value.trim().to_owned());
            }
        }
    }
    requests.lock().unwrap().push(Request { path: target.clone(), encoding });
    let route = routes.lock().unwrap().get(target.split('?').next().unwrap()).cloned();
    let route = route.unwrap_or(Route { status: 404, body: vec![], headers: vec![], stall: false });
    let mut head = format!(
        "HTTP/1.1 {} Answer\r\nContent-Length: {}\r\nConnection: close\r\n",
        route.status,
        route.body.len() + usize::from(route.stall)
    );
    for (name, value) in &route.headers {
        head.push_str(&format!("{name}: {value}\r\n"));
    }
    head.push_str("\r\n");
    // The client may give up
    let _ = stream.write_all(head.as_bytes()).and_then(|_| stream.write_all(&route.body)).and_then(|_| stream.flush());
    if route.stall {
        thread::sleep(STALL);
    }
}

fn example(name: &str) -> Vec<u8> {
    std::fs::read(format!("{}/../examples/{name}", env!("CARGO_MANIFEST_DIR"))).unwrap()
}

fn search_body(urls: &[&str], page: i64, per_page: i64, total: i64) -> Value {
    let hits: Vec<Value> = urls
        .iter()
        .map(|url| {
            json!({"document": {
                "base_url": url, "namespace": "example", "name": "sensors", "version": "1.2+fix",
                "title": "Sensors", "description": "Sensor observations", "published_at": "2026-10-14T10:20:30Z",
                "formats": ["owl-turtle"], "licenses": [], "keywords": [],
                "authors": [{"name": "Example Author"}], "publishers": [{"name": "Example Project"}],
                "original_sources": ["https://example.org/sensors/"],
            }})
        })
        .collect();
    json!({"hits": hits, "found": total, "page": page, "search_cutoff": false, "request_params": {"per_page": per_page}})
}

fn bytes(value: &Value) -> Vec<u8> {
    value.to_string().into_bytes()
}

fn query(q: &str) -> SearchRequest {
    SearchRequest::new(q.into())
}

fn decode_component(text: &str) -> String {
    let bytes = text.as_bytes();
    let mut decoded = Vec::new();
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'%' => {
                decoded.push(u8::from_str_radix(&text[i + 1..i + 3], 16).unwrap());
                i += 3;
            }
            b'+' => {
                decoded.push(b' ');
                i += 1;
            }
            byte => {
                decoded.push(byte);
                i += 1;
            }
        }
    }
    String::from_utf8(decoded).unwrap()
}

/// The query parameters of a request, in order.
fn parameters(request: &Request) -> Vec<(String, String)> {
    let query = request.path.split_once('?').map_or("", |(_, query)| query);
    query
        .split('&')
        .map(|pair| {
            let (key, value) = pair.split_once('=').unwrap();
            (decode_component(key), decode_component(value))
        })
        .collect()
}

fn parameter(request: &Request, name: &str) -> Option<String> {
    parameters(request).into_iter().find(|(key, _)| key == name).map(|(_, value)| value)
}

fn pairs(list: &[(&str, &str)]) -> Vec<(String, String)> {
    list.iter().map(|(k, v)| (k.to_string(), v.to_string())).collect()
}

fn assert_failure<T: std::fmt::Debug>(
    result: Result<T, CatalogException>,
    code: CatalogErrorCode,
    operation: CatalogOperation,
    url: &str,
    status: Option<i64>,
) -> CatalogError {
    let failure = result.unwrap_err();
    assert_eq!(failure.error.code, code, "{}", failure.error.message);
    assert_eq!(failure.error.operation, operation);
    assert_eq!(failure.error.target_url.as_deref(), Some(url));
    assert_eq!(failure.error.status, status);
    assert_eq!(failure.to_string(), failure.error.message);
    failure.error
}

// Configuration

#[test]
fn invalid_configuration_fails_without_a_request() {
    let server = Server::start();
    let base = server.base.clone();
    let settings = [
        (Some(base.clone()), None),
        (None, Some("name")),
        (Some(format!("{base}?q=x")), Some("name")),
        (Some(format!("{base}#x")), Some("name")),
        (Some(format!("{base}/search")), Some("name")),
        (Some(format!("ftp://host{SEARCH_PATH}")), Some("name")),
    ];
    for (search_url, query_by) in settings {
        let config =
            CatalogConfig { search_url: search_url.clone(), query_by: query_by.map(Into::into), timeout_ms: None };
        let failure = Client::with_config(&config).unwrap_err();
        assert_eq!(failure.error.code, CatalogErrorCode::InvalidInput);
        assert_eq!(failure.error.operation, CatalogOperation::Configure);
        assert_eq!(failure.error.target_url, search_url);
    }
    for timeout in [0, -1] {
        let config = CatalogConfig { timeout_ms: Some(timeout), ..CatalogConfig::default() };
        let failure = Client::with_config(&config).unwrap_err();
        assert_eq!(failure.error.code, CatalogErrorCode::InvalidInput);
        assert_eq!(failure.error.target_url, None);
    }
    assert!(server.requests().is_empty());
}

#[test]
fn uses_defaults_for_search() {
    let server = Server::start();
    server.route(LATEST_PATH, bytes(&search_body(&[], 1, 10, 0)));
    let result = server.client_at("", "name").search(&query("*")).unwrap();
    assert_eq!((result.page, result.per_page), (1, 10));
    let requests = server.requests();
    assert_eq!(server.paths(), [LATEST_PATH]);
    assert_eq!(parameters(&requests[0]), pairs(&[("q", "*"), ("query_by", "name"), ("page", "1"), ("per_page", "10")]));
    assert_eq!(requests[0].encoding.as_deref(), Some("identity"));
}

// Search

#[test]
fn searches_the_latest_versions_unless_all_releases_and_never_sends_the_option() {
    let server = Server::start();
    server.route(LATEST_PATH, bytes(&search_body(&[], 1, 10, 0)));
    server.route(SEARCH_PATH, bytes(&search_body(&[], 1, 10, 0)));
    let client = server.client();
    client.search(&query("*")).unwrap();
    client.search(&SearchRequest { all_releases: Some(false), ..query("*") }).unwrap();
    client.search(&SearchRequest { all_releases: Some(true), ..query("*") }).unwrap();
    assert_eq!(server.paths(), [LATEST_PATH, LATEST_PATH, SEARCH_PATH]);
    for request in server.requests() {
        assert_eq!(
            parameters(&request),
            pairs(&[("q", "*"), ("query_by", "name,description"), ("page", "1"), ("per_page", "10")])
        );
    }
}

#[test]
fn derives_the_latest_search_and_release_urls_from_a_prefixed_search_url() {
    let server = Server::start();
    for path in [LATEST_PATH, REVISION_PATH, SEARCH_PATH] {
        server.route(&format!("/hub{path}"), bytes(&search_body(&[], 1, 10, 0)));
    }
    server.route("/hub/files/packages/w3c/dcat/2/", example("sensors-package.json"));
    let client = server.client_at("/hub", "name");
    client.search(&query("*")).unwrap();
    client.inspect("w3c/dcat@2").unwrap();
    assert_eq!(
        server.paths(),
        [
            format!("/hub{LATEST_PATH}"),
            format!("/hub{REVISION_PATH}"),
            format!("/hub{SEARCH_PATH}"),
            "/hub/files/packages/w3c/dcat/2/".to_owned()
        ]
    );
}

#[test]
fn accepts_page_size_limits() {
    for size in [1, 250] {
        let server = Server::start();
        server.route(LATEST_PATH, bytes(&search_body(&[], 1, size, 0)));
        let result = server.client().search(&SearchRequest { per_page: Some(size), ..query("*") }).unwrap();
        assert_eq!(result.per_page, size);
        assert_eq!(parameter(&server.requests()[0], "per_page"), Some(size.to_string()));
    }
}

#[test]
fn encodes_parameters_once_and_keeps_the_order_and_duplicates_of_hits() {
    let server = Server::start();
    let mut body = search_body(&["urn:b", "urn:a", "urn:b"], 2, 3, 3);
    body["facet_counts"] = json!([{"field_name": "formats", "counts": [{"value": "owl-turtle", "count": 2}]}]);
    server.route(LATEST_PATH, bytes(&body));
    let request = SearchRequest {
        page: Some(2),
        per_page: Some(3),
        filter_by: Some("namespace:=[`a+b`,`c&d`]".into()),
        sort_by: Some("published_at:desc,name:asc".into()),
        facet_by: Some("namespace,formats(sort_by:_alpha:asc),licenses(a+b&c)".into()),
        max_facet_values: Some(30),
        ..query("温度 + & sensors")
    };
    let result = server.client().search(&request).unwrap();
    let urls: Vec<&str> = result.hits.iter().map(|hit| hit.base_url.as_str()).collect();
    assert_eq!(urls, ["urn:b", "urn:a", "urn:b"]);
    assert_eq!(result.hits[0].title, "Sensors");
    let facets = result.facet_counts.unwrap();
    assert_eq!(facets[0].field_name, "formats");
    assert_eq!(facets[0].counts[0].count, 2);
    let requests = server.requests();
    assert_eq!(requests.len(), 1);
    assert_eq!(
        parameters(&requests[0]),
        pairs(&[
            ("q", "温度 + & sensors"),
            ("query_by", "name,description"),
            ("page", "2"),
            ("per_page", "3"),
            ("filter_by", "namespace:=[`a+b`,`c&d`]"),
            ("sort_by", "published_at:desc,name:asc"),
            ("facet_by", "namespace,formats(sort_by:_alpha:asc),licenses(a+b&c)"),
            ("max_facet_values", "30"),
        ])
    );
}

#[test]
fn keeps_the_summary_fields_and_discards_unknown_properties() {
    let server = Server::start();
    let mut body = search_body(&["urn:a"], 1, 2, 3);
    body["future"] = json!({"enabled": true});
    body["hits"][0]["text_match"] = json!(9);
    let document = &mut body["hits"][0]["document"];
    document["published_at"] = json!("2026-10-14T10:20:30.123456+02:30");
    document["keywords"] = json!(["sensors", "observations"]);
    document["future"] = json!({"enabled": true});
    body["facet_counts"] = json!([{
        "field_name": "namespace", "stats": {"total_values": 2},
        "counts": [{"value": "z", "count": 8, "highlighted": "<mark>z</mark>"}],
    }]);
    server.route(LATEST_PATH, bytes(&body));
    let result = server.client().search(&SearchRequest { per_page: Some(2), ..query("*") }).unwrap();
    let hit = &result.hits[0];
    assert_eq!(hit.keywords, ["sensors", "observations"]);
    assert_eq!(hit.published_at, "2026-10-14T10:20:30.123456+02:30");
    assert_eq!(result.facet_counts.unwrap()[0].counts[0].count, 8);
    assert_eq!(result.total, 3);
}

#[test]
fn keeps_every_field_that_the_model_declares() {
    let server = Server::start();
    let wire = example("complete-search.json");
    let expected: Value = serde_json::from_slice(&wire).unwrap();
    server.route(LATEST_PATH, wire);
    let result = server.client().search(&query("*")).unwrap();
    let keys = |value: &Value| {
        let mut keys: Vec<String> = value.as_object().unwrap().keys().cloned().collect();
        keys.sort();
        keys
    };
    let hit = serde_json::to_value(&result.hits[0]).unwrap();
    assert_eq!(keys(&hit), keys(&expected["hits"][0]["document"]));
    assert_eq!(serde_json::to_value(result.facet_counts).unwrap(), expected["facet_counts"]);
}

#[test]
fn ignores_fields_and_formats_added_later() {
    let server = Server::start();
    server.route(LATEST_PATH, example("future-search.json"));
    let result = server.client().search(&query("*")).unwrap();
    let names: Vec<&str> = result.hits.iter().map(|hit| hit.name.as_str()).collect();
    assert_eq!(names, ["sensors", "units"]);
    assert_eq!(result.hits[0].formats, [Format::OwlTurtle, Format::LinkmlYaml]);
    assert_eq!(result.hits[1].formats, [Format::OwlTurtle]);
    assert_eq!(result.total, 3);
    let values: Vec<String> = result.facet_counts.unwrap()[0].counts.iter().map(|c| c.value.clone()).collect();
    assert_eq!(values, ["owl-jsonld", "owl-turtle"]);
}

#[test]
fn keeps_absent_and_empty_facets() {
    let server = Server::start();
    server.route(LATEST_PATH, bytes(&search_body(&[], 1, 10, 0)));
    assert_eq!(server.client().search(&query("*")).unwrap().facet_counts, None);
    let mut empty = search_body(&[], 1, 10, 0);
    empty["facet_counts"] = json!([]);
    server.route(LATEST_PATH, bytes(&empty));
    assert_eq!(server.client().search(&query("*")).unwrap().facet_counts, Some(vec![]));
}

#[test]
fn rejects_invalid_search_responses() {
    let server = Server::start();
    let mut bodies = Vec::new();
    for field in ["found", "page", "request_params", "search_cutoff", "hits"] {
        let mut body = search_body(&["urn:a"], 1, 10, 3);
        body.as_object_mut().unwrap().remove(field);
        bodies.push(body);
    }
    for field in [
        "base_url",
        "namespace",
        "name",
        "version",
        "title",
        "description",
        "formats",
        "licenses",
        "published_at",
        "keywords",
        "authors",
        "publishers",
        "original_sources",
    ] {
        let mut body = search_body(&["urn:a"], 1, 10, 3);
        body["hits"][0]["document"].as_object_mut().unwrap().remove(field);
        bodies.push(body);
    }
    let mut grouped = search_body(&[], 1, 10, 0);
    grouped["grouped_hits"] = json!([]);
    bodies.push(grouped);
    let mut not_document = search_body(&[], 1, 10, 0);
    not_document["hits"] = json!([{"document": []}]);
    bodies.push(not_document);
    let mut bad_format = search_body(&["urn:a"], 1, 10, 3);
    bad_format["hits"][0]["document"]["formats"] = json!([1]);
    bodies.push(bad_format);
    let mut facets = search_body(&[], 1, 10, 0);
    facets["facet_counts"] = json!({});
    bodies.push(facets);
    let mut no_counts = search_body(&[], 1, 10, 0);
    no_counts["facet_counts"] = json!([{"field_name": "formats"}]);
    bodies.push(no_counts);
    bodies.push(search_body(&[], 2, 10, 0));
    bodies.push(search_body(&[], 1, 3, 0));
    bodies.push(search_body(&["urn:a", "urn:b", "urn:c"], 1, 2, 3));
    let url = format!("{}{LATEST_PATH}", server.base);
    for body in bodies {
        server.route(LATEST_PATH, bytes(&body));
        let result = server.client().search(&query("*"));
        assert_failure(result, CatalogErrorCode::InvalidResponse, CatalogOperation::Search, &url, Some(200));
    }
    server.route_status(LATEST_PATH, "{", 200);
    let result = server.client().search(&query("*"));
    assert_failure(result, CatalogErrorCode::InvalidResponse, CatalogOperation::Search, &url, Some(200));
}

// Inspect and latest

#[test]
fn inspects_an_exact_opaque_url_without_fetching_dependencies() {
    let server = Server::start();
    let url = server.route("/opaque", example("sensors-package.json")) + "?token=a%2Bb";
    let publication = Client::new().inspect(&url).unwrap();
    assert_eq!(publication.name, "sensors");
    assert_eq!(publication.publishers[0].name, "Example Project");
    assert_eq!(server.requests(), [request("/opaque?token=a%2Bb")]);
}

#[test]
fn inspects_a_revision_by_its_encoded_path_without_searching() {
    let server = Server::start();
    let path = "/files/packages/team%3Aa/model%25x/v1.0%C3%A9-revision-2026-12-31/";
    server.route(path, example("sensors-package.json"));
    server.client().inspect("team:a/model%x@v1.0é-revision-2026-12-31").unwrap();
    assert_eq!(server.requests(), [request(path)]);
}

#[test]
fn inspects_a_version_by_its_encoded_path_when_the_catalog_does_not_know_it() {
    let server = Server::start();
    let path = "/files/packages/team%3Aa/model%25x/v1.0%C3%A9/";
    server.route_status(REVISION_PATH, "", 404);
    server.route(SEARCH_PATH, bytes(&search_body(&[], 1, 10, 0)));
    server.route(path, example("sensors-package.json"));
    server.client().inspect("team:a/model%x@v1.0é").unwrap();
    assert_eq!(server.paths(), [REVISION_PATH, SEARCH_PATH, path]);
}

#[test]
fn inspects_a_version_by_its_path_without_a_hit() {
    let server = Server::start();
    server.route(REVISION_PATH, bytes(&search_body(&[], 1, 10, 0)));
    server.route(SEARCH_PATH, bytes(&search_body(&[], 1, 10, 0)));
    server.route("/files/packages/example/sensors/1.2/", example("sensors-package.json"));
    server.client().inspect("example/sensors@1.2").unwrap();
    assert_eq!(server.paths(), [REVISION_PATH, SEARCH_PATH, "/files/packages/example/sensors/1.2/"]);
}

#[test]
fn inspects_the_latest_revision_of_a_version_with_the_exact_namespace_name_and_original_version() {
    let server = Server::start();
    let urls = ["a", "b", "c", "d"].map(|name| format!("{}/{name}/", server.base));
    let mut body = search_body(&urls.each_ref().map(String::as_str), 1, 10, 4);
    for (i, original) in [Some("1.2"), Some("1.2.0"), None, Some("1.2")].into_iter().enumerate() {
        if let Some(original) = original {
            body["hits"][i]["document"]["original_version"] = json!(original);
        }
    }
    body["hits"][0]["document"]["name"] = json!("SENSORS");
    server.route(REVISION_PATH, bytes(&body));
    server.route("/d/", example("sensors-package.json"));
    server.client().inspect("example/sensors@1.2").unwrap();
    let requests = server.requests();
    assert_eq!(server.paths()[0], REVISION_PATH);
    assert_eq!(
        parameter(&requests[0], "filter_by").unwrap(),
        "namespace:=`example` && name:=`sensors` && original_version:=`1.2`"
    );
    assert_eq!(parameter(&requests[0], "q").unwrap(), "*");
    assert_eq!(requests[1], request("/d/"));
}

#[test]
fn latest_of_a_revision_is_exactly_that_revision() {
    let server = Server::start();
    let mut body = search_body(&["urn:a", "urn:b"], 1, 10, 2);
    body["hits"][0]["document"]["version"] = json!("1.2-revision-2");
    body["hits"][1]["document"]["version"] = json!("1.2-revision-1");
    server.route(SEARCH_PATH, bytes(&body));
    let hit = server.client().latest("example/sensors@1.2-revision-1").unwrap().unwrap();
    assert_eq!(hit.base_url, "urn:b");
    assert_eq!(server.paths(), [SEARCH_PATH]);
    assert_eq!(
        parameter(&server.requests()[0], "filter_by").unwrap(),
        "namespace:=`example` && name:=`sensors` && version:=`1.2-revision-1`"
    );
}

#[test]
fn latest_of_a_version_is_the_version_itself_when_the_hub_has_no_revisions() {
    let server = Server::start();
    server.route_status(REVISION_PATH, "", 404);
    // A look-alike version, then the version itself
    let mut body = search_body(&["urn:a", "urn:b"], 1, 10, 2);
    body["hits"][0]["document"]["version"] = json!("1.2.0");
    body["hits"][1]["document"]["version"] = json!("1.2");
    server.route(SEARCH_PATH, bytes(&body));
    assert_eq!(server.client().latest("example/sensors@1.2").unwrap().unwrap().base_url, "urn:b");
    assert_eq!(server.paths(), [REVISION_PATH, SEARCH_PATH]);
    assert_eq!(
        parameter(&server.requests()[1], "filter_by").unwrap(),
        "namespace:=`example` && name:=`sensors` && version:=`1.2`"
    );
}

#[test]
fn latest_of_a_version_without_its_revisions_does_not_look_for_them() {
    let server = Server::start();
    let mut body = search_body(&["urn:a"], 1, 10, 1);
    body["hits"][0]["document"]["version"] = json!("1.2");
    server.route(SEARCH_PATH, bytes(&body));
    assert_eq!(server.client().latest("example/sensors@1.2-no-revision").unwrap().unwrap().base_url, "urn:a");
    assert_eq!(server.paths(), [SEARCH_PATH]);
    assert_eq!(
        parameter(&server.requests()[0], "filter_by").unwrap(),
        "namespace:=`example` && name:=`sensors` && version:=`1.2`"
    );
}

#[test]
fn inspects_a_version_without_its_revisions_by_its_path_without_searching() {
    let server = Server::start();
    let path = "/files/packages/example/sensors/1.2/";
    server.route(path, example("sensors-package.json"));
    server.client().inspect("example/sensors@1.2-no-revision").unwrap();
    assert_eq!(server.requests(), [request(path)]);
}

#[test]
fn latest_of_a_version_the_catalog_does_not_have_is_none() {
    let server = Server::start();
    server.route_status(REVISION_PATH, "", 404);
    server.route(SEARCH_PATH, bytes(&search_body(&[], 1, 10, 0)));
    assert_eq!(server.client().latest("example/sensors@1.2").unwrap(), None);
}

#[test]
fn latest_of_a_version_keeps_other_failures() {
    let server = Server::start();
    server.route_status(REVISION_PATH, "", 503);
    let url = format!("{}{REVISION_PATH}", server.base);
    let result = server.client().latest("example/sensors@1.2");
    assert_failure(result, CatalogErrorCode::HttpError, CatalogOperation::Search, &url, Some(503));
}

#[test]
fn inspects_the_latest_version_with_the_exact_namespace_and_name() {
    let server = Server::start();
    let (a, b) = (format!("{}/a/", server.base), format!("{}/b/", server.base));
    let mut body = search_body(&[&a, &b], 1, 10, 2);
    body["hits"][0]["document"]["name"] = json!("SENSORS");
    server.route(LATEST_PATH, bytes(&body));
    server.route("/b/", example("sensors-package.json"));
    server.client().inspect("example/sensors").unwrap();
    let requests = server.requests();
    assert_eq!(server.paths()[0], LATEST_PATH);
    assert_eq!(parameter(&requests[0], "filter_by").unwrap(), "namespace:=`example` && name:=`sensors`");
    assert_eq!(parameter(&requests[0], "q").unwrap(), "*");
    assert_eq!(requests[1], request("/b/"));
}

#[test]
fn inspecting_an_unknown_ontology_is_http_404() {
    let server = Server::start();
    server.route(LATEST_PATH, bytes(&search_body(&[], 1, 10, 0)));
    let result = server.client().inspect("w3c/nope");
    assert_failure(result, CatalogErrorCode::HttpError, CatalogOperation::Inspect, "w3c/nope", Some(404));
    assert_eq!(server.requests().len(), 1);
}

#[test]
fn rejects_targets_without_a_request() {
    let server = Server::start();
    for target in ["w3c", "ftp://host/a", "w3c/dcat/2"] {
        let result = server.client().inspect(target);
        assert_failure(result, CatalogErrorCode::InvalidInput, CatalogOperation::Inspect, target, None);
    }
    for reference in ["w3c/dcat/2", "w3c/dcat@1+2", "w3c/da cat", "w3c/@1", "/dcat"] {
        let result = server.client().latest(reference);
        assert_failure(result, CatalogErrorCode::InvalidInput, CatalogOperation::Search, reference, None);
    }
    assert!(server.requests().is_empty());
}

#[test]
fn latest_is_none_without_an_exact_match() {
    let server = Server::start();
    let mut body = search_body(&["urn:a"], 1, 10, 1);
    body["hits"][0]["document"]["namespace"] = json!("EXAMPLE");
    server.route(LATEST_PATH, bytes(&body));
    assert_eq!(server.client().latest("example/sensors").unwrap(), None);
}

#[test]
fn an_invalid_publication_is_an_invalid_response() {
    let server = Server::start();
    for body in [&b"{}"[..], b"\xff"] {
        let url = server.route("/publication", body);
        let result = Client::new().inspect(&url);
        assert_failure(result, CatalogErrorCode::InvalidResponse, CatalogOperation::Inspect, &url, Some(200));
    }
}

// Domains

#[test]
fn gets_the_domain_list_next_to_the_search_url() {
    let server = Server::start();
    server.route("/files/domains_v1.json", example("domains.json"));
    let result = server.client().domains().unwrap();
    let groups: Vec<&str> = result.groups.iter().map(|group| group.id.as_str()).collect();
    assert_eq!(groups, ["technology", "cross-domain"]);
    let domains: Vec<&str> = result.domains.iter().map(|domain| domain.id.as_str()).collect();
    assert_eq!(domains, ["internet-of-things", "units-and-measurement", "sensor-networks"]);
    assert_eq!(result.domains[0].title, "Internet of things");
    assert_eq!(result.domains[0].group.as_deref(), Some("technology"));
    assert_eq!(result.domains[0].deprecated, None);
    assert_eq!(result.domains[2].deprecated.as_deref(), Some("Use internet-of-things"));
    assert_eq!(result.domains[2].description, None);
    assert_eq!(result.domains[2].group, None);
    assert_eq!(server.requests(), [request("/files/domains_v1.json")]);
}

#[test]
fn derives_the_domain_list_url_from_a_prefixed_search_url() {
    let server = Server::start();
    server.route("/hub/files/domains_v1.json", example("domains.json"));
    server.client_at("/hub", "name").domains().unwrap();
    assert_eq!(server.paths(), ["/hub/files/domains_v1.json"]);
}

#[test]
fn discards_unknown_fields_of_the_domain_list() {
    let server = Server::start();
    let body = json!({"groups": [], "domains": [{"id": "energy", "title": "Energy", "color": "green"}], "extra": 1});
    server.route("/files/domains_v1.json", bytes(&body));
    let result = server.client().domains().unwrap();
    assert_eq!(result.domains[0].id, "energy");
    assert!(result.groups.is_empty());
}

#[test]
fn an_invalid_domain_list_is_an_invalid_response() {
    let server = Server::start();
    for body in [
        &br#"{"groups": [], "domains": [{"id": "energy"}]}"#[..],
        br#"{"domains": []}"#,
        br#"{"groups": []}"#,
        b"[]",
        b"\xff",
    ] {
        let url = server.route("/files/domains_v1.json", body);
        let result = server.client().domains();
        assert_failure(result, CatalogErrorCode::InvalidResponse, CatalogOperation::Domains, &url, Some(200));
    }
}

#[test]
fn keeps_the_status_of_a_domain_list_failure() {
    let server = Server::start();
    let url = server.route_status("/files/domains_v1.json", "", 404);
    let result = server.client().domains();
    assert_failure(result, CatalogErrorCode::HttpError, CatalogOperation::Domains, &url, Some(404));
}

// Get

#[test]
fn gets_the_bytes_every_time() {
    let server = Server::start();
    let content = vec![0, 0xff, 0x80, b'\n'];
    let url = server.route("/file", content.clone());
    let client = Client::new();
    assert_eq!(client.get(&url).unwrap(), content);
    assert_eq!(client.get(&url).unwrap(), content);
    assert_eq!(server.requests(), [request("/file"), request("/file")]);
    assert_eq!(client.get(&server.route("/empty", vec![])).unwrap(), Vec::<u8>::new());
}

#[test]
fn gets_files_larger_than_the_default_limit_of_ureq() {
    let server = Server::start();
    let content = vec![b'x'; 11 * 1024 * 1024];
    let url = server.route("/large", content.clone());
    assert_eq!(Client::new().get(&url).unwrap().len(), content.len());
}

#[test]
fn rejects_unsupported_urls_without_a_request() {
    let server = Server::start();
    for url in ["urn:ohi:one", "/relative", "http://user:secret@localhost/a", "https:///a", "http://host/a b"] {
        assert_failure(Client::new().get(url), CatalogErrorCode::InvalidInput, CatalogOperation::Get, url, None);
    }
    assert!(server.requests().is_empty());
}

#[test]
fn keeps_the_status_of_an_http_failure() {
    let server = Server::start();
    let url = server.route_status("/missing", "", 404);
    assert_failure(Client::new().get(&url), CatalogErrorCode::HttpError, CatalogOperation::Get, &url, Some(404));
}

#[test]
fn keeps_nested_server_json_and_nulls_of_an_http_failure() {
    let server = Server::start();
    let body = r#"{"code":"FUTURE","details":{"x":[null,1]},"recovery":{"args":{"cursor":null}}}"#;
    let url = server.route_status("/unavailable", body, 503);
    let error = assert_failure(
        Client::new().get(&url),
        CatalogErrorCode::HttpError,
        CatalogOperation::Get,
        &url,
        Some(503),
    );
    let response_json = serde_json::to_value(error.response_json.unwrap()).unwrap();
    assert_eq!(response_json, serde_json::from_str::<Value>(body).unwrap());
}

#[test]
fn keeps_the_http_failure_when_its_body_is_not_a_json_object() {
    let server = Server::start();
    for body in [&b"not JSON"[..], b"{", b"[]", b"{\"m\":\"\xff\"}"] {
        let url = server.route_with("/error", body, 503, &[], false);
        let error = assert_failure(
            Client::new().get(&url),
            CatalogErrorCode::HttpError,
            CatalogOperation::Get,
            &url,
            Some(503),
        );
        assert!(error.response_json.is_none());
    }
}

#[test]
fn a_refused_connection_has_no_status() {
    let port = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
    let url = format!("http://127.0.0.1:{port}/refused");
    assert_failure(
        Client::new().get(&url),
        CatalogErrorCode::ConnectionError,
        CatalogOperation::Get,
        &url,
        None,
    );
}

#[test]
fn does_not_follow_redirects() {
    let server = Server::start();
    let target = format!("{}/target", server.base);
    let url = server.route_with("/redirect", vec![], 302, &[("Location", &target)], false);
    assert_failure(Client::new().get(&url), CatalogErrorCode::HttpError, CatalogOperation::Get, &url, Some(302));
    assert_eq!(server.requests(), [request("/redirect")]);
}

#[test]
fn partial_content_is_an_http_failure() {
    let server = Server::start();
    let url = server.route_status("/partial", "partial", 206);
    assert_failure(Client::new().get(&url), CatalogErrorCode::HttpError, CatalogOperation::Get, &url, Some(206));
}

#[test]
fn rejects_a_content_encoding() {
    let server = Server::start();
    let url = server.route_with("/compressed", "coding", 200, &[("Content-Encoding", "gzip")], false);
    let result = Client::new().get(&url);
    assert_failure(result, CatalogErrorCode::InvalidResponse, CatalogOperation::Get, &url, Some(200));
}

fn stall_client() -> Client {
    Client::with_config(&CatalogConfig { timeout_ms: Some(STALL_TIMEOUT_MS), ..CatalogConfig::default() })
        .unwrap()
}

#[test]
fn a_stalled_body_times_out_without_returning_partial_bytes() {
    let server = Server::start();
    let url = server.route_with("/stall", "partial", 200, &[], true);
    let start = Instant::now();
    assert_failure(stall_client().get(&url), CatalogErrorCode::Timeout, CatalogOperation::Get, &url, Some(200));
    assert!(start.elapsed() < STALL / 2);
}

#[test]
fn a_stalled_error_body_keeps_the_http_failure() {
    let server = Server::start();
    let url = server.route_with("/stall-error", "{\"partial\":", 503, &[], true);
    let error =
        assert_failure(stall_client().get(&url), CatalogErrorCode::HttpError, CatalogOperation::Get, &url, Some(503));
    assert!(error.response_json.is_none());
}
