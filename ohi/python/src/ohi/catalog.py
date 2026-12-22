"""Retrieve one catalog page, publication or file through native HTTP."""

import json
import re
import socket
import threading
from http.client import HTTPException
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode, urlsplit
from urllib.request import HTTPHandler, HTTPRedirectHandler, HTTPSHandler, Request, build_opener

from .generated import (
    CatalogConfig,
    CatalogError,
    Format,
    Publication,
    SearchHit,
    SearchRequest,
    SearchResult,
    DomainList,
)
from ._version_tag import parse_version_tag
from .publication import _is_new, decode_publication

_SEARCH_PATH = "/search/collections/packages/documents/search"
_REFERENCE = re.compile(r"([^/@\s`]+)/([^/@\s`]+)(?:@([^/@\s+`]+))?")
_FORMATS = {value.value for value in Format}


class CatalogException(Exception):
    """Catalog failure with a generated, serializable error record."""

    def __init__(self, error: CatalogError):
        self.error = error
        super().__init__(error.message)


def _failure(code, operation, message, url: str | None = None, status=None, response_json=None):
    return CatalogException(CatalogError(
        code=code, operation=operation, message=message,
        url=url, status=status, response_json=response_json,
    ))


def _validate_url(url: str, operation, search=False):
    try:
        parsed = urlsplit(url)
        if parsed.scheme not in ("http", "https") or not parsed.hostname:
            raise ValueError("URL must be absolute HTTP(S) with a host")
        if parsed.username is not None or parsed.password is not None:
            raise ValueError("URL must not contain credentials")
        parsed.port
        if search and ("?" in url or "#" in url):
            raise ValueError("search_url must not contain a query or fragment")
        if search and not url.endswith(_SEARCH_PATH):
            raise ValueError(f"search_url must end with {_SEARCH_PATH}")
    except ValueError as error:
        raise _failure("INVALID_INPUT", operation, str(error), url) from error


def _decode_search(text, page, per_page):
    data = json.loads(text)
    try:
        if not isinstance(data, dict) or "grouped_hits" in data:
            raise ValueError("search response must be an ungrouped object")
        if not isinstance(data["hits"], list):
            raise ValueError("search response requires a hits array")
        hits = [hit["document"] for hit in data["hits"]]
        known = []
        for hit in hits:
            # Formats added after this SDK version are discarded
            if isinstance(hit, dict) and isinstance(formats := hit.get("formats"), list):
                hit["formats"] = [value for value in formats if not _is_new(value, _FORMATS)]
                if formats and not hit["formats"]:
                    continue
            known.append(hit)
        result = {
            "hits": known, "total": data["found"], "page": data["page"],
            "per_page": data["request_params"]["per_page"],
            "search_cutoff": data["search_cutoff"],
        }
        if "facet_counts" in data:
            result["facet_counts"] = data["facet_counts"]
        result = SearchResult.model_validate(result, extra="ignore")
    except (KeyError, TypeError) as error:
        raise ValueError(f"invalid search response: {error}") from error
    if result.page != page or result.per_page != per_page:
        raise ValueError("response pagination differs from the requested page")
    if len(hits) > per_page:
        raise ValueError("response contains more hits than per_page")
    return result


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class _Deadline:
    """Shuts down a request's socket when its time runs out. Socket timeouts only limit each read, so
    a server that keeps sending slowly needs this to end the request."""

    def __init__(self, seconds):
        self.expired = False
        self._socket = None
        self._lock = threading.Lock()
        self._timer = threading.Timer(seconds, self._expire)
        self._timer.daemon = True
        self._timer.start()

    def _expire(self):
        with self._lock:
            self.expired = True
            if self._socket is not None:
                self._shut(self._socket)

    def attach(self, sock):
        with self._lock:
            self._socket = sock
            if self.expired:
                self._shut(sock)
        return sock

    def cancel(self):
        self._timer.cancel()

    @staticmethod
    def _shut(sock):
        try:
            sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass  # Already closed


class _Timed:
    """Gives each connection's socket to the request's deadline."""

    def do_open(self, http_class, req, **kwargs):
        def connection(host, **options):
            result = http_class(host, **options)
            create = result._create_connection
            result._create_connection = lambda *args: req.deadline.attach(create(*args))
            return result
        return super().do_open(connection, req, **kwargs)


class _TimedHTTP(_Timed, HTTPHandler):
    pass


class _TimedHTTPS(_Timed, HTTPSHandler):
    pass


class CatalogClient:
    """Synchronous HTTP operations. Omitting both search settings selects ohi.dev."""

    def __init__(self, config: CatalogConfig | None = None):
        config = CatalogConfig() if config is None else config
        url = config.search_url
        try:
            data = CatalogConfig.model_validate(config.model_dump(warnings=False)).model_dump()
            if ("search_url" in data) != ("query_by" in data):
                raise ValueError("search_url and query_by must be supplied together")
        except ValueError as error:
            raise _failure("INVALID_INPUT", "CONFIGURE", str(error), url) from error
        if url is not None:
            _validate_url(url, "CONFIGURE", search=True)
        self._search_url = (url if url is not None else
                            "https://api.ohi.dev/search/collections/packages/documents/search")
        base = self._search_url.removesuffix(_SEARCH_PATH)
        self._latest_url = base + "/search/collections/packages_latest/documents/search"
        self._latest_revision_url = base + "/search/collections/packages_latest_revision/documents/search"
        self._files_url = base + "/files/packages/"
        self._domains_url = base + "/files/domains_v1.json"
        self._query_by = data.get("query_by", "title,name,description,namespace")
        self._timeout = data.get("timeout_ms", 30000) / 1000
        self._opener = build_opener(_NoRedirect(), _TimedHTTP(), _TimedHTTPS())

    def search(self, request: SearchRequest) -> SearchResult:
        url = self._search_url if request.all_releases else self._latest_url
        return self._search(url, request)

    def _search(self, url, request: SearchRequest) -> SearchResult:
        try:
            params = SearchRequest.model_validate(request.model_dump(warnings=False)).model_dump()
        except ValueError as error:
            raise _failure("INVALID_INPUT", "SEARCH", str(error), url) from error
        params.pop("all_releases", None)
        params.setdefault("page", 1)
        params.setdefault("per_page", 10)
        params["query_by"] = self._query_by
        body = self._get(url + "?" + urlencode(params), "SEARCH", url)
        try:
            return _decode_search(body.decode("utf-8"), params["page"], params["per_page"])
        except ValueError as error:
            raise _failure("INVALID_RESPONSE", "SEARCH", str(error), url, 200) from error

    def latest(self, reference: str) -> SearchHit | None:
        """Return the search hit of the release a reference requests, or None when the catalog has
        none.

        namespace/name requests the latest version, namespace/name@1.0 the latest revision of
        1.0, namespace/name@1.0-no-revision the 1.0 version without its revisions, and
        namespace/name@1.0-revision-2026-12-01 exactly that revision.
        """
        match = _REFERENCE.fullmatch(reference)
        if match is None:
            raise _failure("INVALID_INPUT", "SEARCH",
                           "reference must be namespace/name or namespace/name@version", reference)
        namespace, name, version = match.groups()
        filter_by = f"namespace:=`{namespace}` && name:=`{name}`"

        # The := filter ignores case and separators, so look-alikes such as w3c/DCAT can match.
        def same(hit):
            return (hit.namespace, hit.name) == (namespace, name)

        if version is None:
            result = self.search(SearchRequest(q="*", filter_by=filter_by))
            return next((hit for hit in result.hits if same(hit)), None)
        tag = parse_version_tag(version)
        if tag.exact is None:
            if (hit := self._latest_revision(filter_by, tag.original, same)) is not None:
                return hit
        # The release itself; for a version, also on a hub without revisions or before its
        # revisions are indexed
        release = tag.exact or tag.original
        result = self._search(self._search_url, SearchRequest(
            q="*", filter_by=f"{filter_by} && version:=`{release}`"))
        return next((hit for hit in result.hits if same(hit) and hit.version == release), None)

    def _latest_revision(self, filter_by, original, same) -> SearchHit | None:
        """The latest revision of a version from packages_latest_revision, or None when it has none
        there. A hub before 0.2.0 doesn't have that collection."""
        try:
            result = self._search(self._latest_revision_url, SearchRequest(
                q="*", filter_by=f"{filter_by} && original_version:=`{original}`"))
        except CatalogException as error:
            if error.error.code.value == "HTTP_ERROR" and error.error.status == 404:
                return None
            raise
        return next((hit for hit in result.hits
                     if same(hit) and hit.original_version == original), None)

    def inspect(self, base_url: str) -> Publication:
        """Return the publication at an absolute HTTP(S) URL, or of the release a reference
        requests, as latest describes."""
        url = base_url
        if (match := _REFERENCE.fullmatch(base_url)) is not None:
            if match[3] is not None:
                exact = parse_version_tag(match[3]).exact
                hit = None if exact is not None else self.latest(base_url)
                if hit is not None:
                    url = hit.base_url
                else:
                    # The release path when the catalog doesn't know the version
                    parts = (match[1], match[2], exact or match[3])
                    url = self._files_url + "/".join(quote(part, safe="") for part in parts) + "/"
            elif (hit := self.latest(base_url)) is not None:
                url = hit.base_url
            else:
                raise _failure("HTTP_ERROR", "INSPECT", f"no ontology matches {base_url}",
                               base_url, 404)
        _validate_url(url, "INSPECT")
        body = self._get(url, "INSPECT", url)
        try:
            return decode_publication(body.decode("utf-8"))
        except ValueError as error:
            raise _failure("INVALID_RESPONSE", "INSPECT", str(error), url, 200) from error

    def get(self, url: str) -> bytes:
        _validate_url(url, "GET")
        return self._get(url, "GET", url)

    def domains(self) -> DomainList:
        """Return the Hub's domain list, with the metadata of the domain ids that publications and search
        hits hold. Fetch it again to see new domains. Fields that the model doesn't have are discarded."""
        body = self._get(self._domains_url, "DOMAINS", self._domains_url)
        try:
            return DomainList.model_validate(json.loads(body.decode("utf-8")), extra="ignore")
        except ValueError as error:
            raise _failure("INVALID_RESPONSE", "DOMAINS", str(error), self._domains_url, 200) from error

    def _get(self, url, operation, error_url):
        status = None
        request = Request(url, headers={"Accept-Encoding": "identity"})
        request.deadline = deadline = _Deadline(self._timeout)
        try:
            try:
                response = self._opener.open(request, timeout=self._timeout)
            except HTTPError as error:
                response = error
            with response:
                status = response.status
                if status != 200:
                    response_json = None
                    try:
                        value = json.loads(response.read().decode("utf-8"))
                        if isinstance(value, dict) and not deadline.expired:
                            response_json = value
                    except (OSError, HTTPException, ValueError):
                        pass  # The known HTTP status takes precedence over body failures.
                    raise _failure("HTTP_ERROR", operation, f"HTTP status {status}",
                                   error_url, status, response_json)
                body = response.read()
                # A body without a length ends early, without an error, when the deadline shuts it.
                if deadline.expired:
                    raise TimeoutError("the request exceeded timeout_ms")
                if response.headers.get("Content-Encoding", "identity").strip().lower() != "identity":
                    raise _failure("INVALID_RESPONSE", operation, "unsupported HTTP content encoding",
                                   error_url, status)
                return body
        except (OSError, HTTPException) as error:
            reason = error.reason if isinstance(error, URLError) else error
            timed_out = isinstance(reason, TimeoutError) or deadline.expired
            code = "TIMEOUT" if timed_out else "CONNECTION_ERROR"
            raise _failure(code, operation, str(error), error_url, status) from error
        finally:
            deadline.cancel()
