package eu.neverblink.ohi.catalog

import eu.neverblink.linkml.runtime.{LinkmlAny, Uri}
import eu.neverblink.linkml.yaml.{LinkmlYamlCodec, NodeJson}
import eu.neverblink.ohi.model.{ModelJson, PublicationJson}
import eu.neverblink.ohi.model.generated.*
import java.net.{URI, URISyntaxException, URLEncoder}
import java.net.http.{HttpClient, HttpRequest, HttpResponse, HttpTimeoutException}
import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, StandardCharsets}
import java.time.Duration
import java.util.concurrent.{ExecutionException, TimeUnit, TimeoutException}
import java.util.concurrent.atomic.AtomicInteger
import org.virtuslab.yaml.Node
import scala.util.Try

/** Synchronous HTTP(S) operations. Omitting both search settings selects ohi.dev. */
final class CatalogClient(config: CatalogConfig = CatalogConfig()) {
  private[catalog] val settings =
    input(CatalogOperation.Configure, config.searchUrl.map(_.original)) {
      require(
        config.searchUrl.isDefined == config.queryBy.isDefined,
        "search_url and query_by must be supplied together",
      )
      config.searchUrl.foreach { value =>
        val uri = transportUri(value.original)
        require(
          uri.getRawQuery == null && uri.getRawFragment == null,
          "search_url must not contain a query or fragment",
        )
        require(
          value.original.endsWith(CatalogClient.SearchPath),
          s"search_url must end with ${CatalogClient.SearchPath}",
        )
      }
      config.copy(
        searchUrl = config.searchUrl.orElse(
          Some(Uri("https://api.ohi.dev/search/collections/packages/documents/search")),
        ),
        queryBy = config.queryBy.orElse(Some("title,name,description,namespace")),
        timeoutMs = Some(config.timeoutMs.getOrElse(30000)),
      )
    }
  private val searchUrl = settings.searchUrl.get.original
  private val base = searchUrl.stripSuffix(CatalogClient.SearchPath)
  private val latestUrl = s"$base/search/collections/packages_latest/documents/search"
  private val latestRevisionUrl =
    s"$base/search/collections/packages_latest_revision/documents/search"
  private val domainsUrl = s"$base/files/domains_v1.json"
  private val timeoutMs = settings.timeoutMs.get
  private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
    .followRedirects(HttpClient.Redirect.NEVER)
    .connectTimeout(Duration.ofMillis(timeoutMs.toLong)).build()

  def search(request: SearchRequest): SearchResult =
    searchAt(if (request.allReleases) searchUrl else latestUrl, request)

  /** Searches the collection whose search URL is `endpoint`. */
  private def searchAt(endpoint: String, request: SearchRequest): SearchResult = {
    val effective = request.copy(
      page = Some(request.page.getOrElse(1)),
      perPage = Some(request.perPage.getOrElse(10)),
    )
    val page = effective.page.get
    val perPage = effective.perPage.get
    val parameters = Seq(
      "q" -> effective.q,
      "query_by" -> settings.queryBy.get,
      "page" -> page.toString,
      "per_page" -> perPage.toString,
    ) ++ effective.filterBy.map("filter_by" -> _) ++ effective.sortBy.map("sort_by" -> _) ++
      effective.facetBy.map("facet_by" -> _) ++
      effective.maxFacetValues.map(value => "max_facet_values" -> value.toString)
    val query = parameters.map { case (key, value) =>
      s"$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
    }.mkString("&")
    val bytes = retrieve(s"$endpoint?$query", CatalogOperation.Search, endpoint)
    decode(CatalogOperation.Search, endpoint, CatalogErrorCode.InvalidResponse) {
      CatalogClient.decodeSearch(utf8(bytes), page, perPage)
    }
  }

  /** Returns the search hit of the release a reference requests, or None when the catalog has none.
    * `namespace/name` requests the latest version, `namespace/name@1.0` the latest revision of 1.0,
    * `namespace/name@1.0-no-revision` the 1.0 version without its revisions, and
    * `namespace/name@1.0-revision-2026-12-01` exactly that revision.
    */
  def latest(reference: String): Option[SearchHit] = {
    val (namespace, name, version) = input(CatalogOperation.Search, Some(reference)) {
      Reference.parse(reference).getOrElse(
        throw new IllegalArgumentException("use a reference namespace/name[@version]"),
      )
    }
    // Filter matching ignores case and separators, so look-alikes such as w3c/DCAT can come back.
    def same(hit: SearchHit) = hit.namespace == namespace && hit.name == name
    val filter = Reference.filter(namespace, name)
    version.map(VersionTag.parse) match {
      case None =>
        search(SearchRequest(q = "*", filterBy = Some(filter))).hits.find(same)
      case Some(tag) =>
        def release(version: String) = searchAt(
          searchUrl,
          SearchRequest(q = "*", filterBy = Some(s"$filter && version:=`$version`")),
        ).hits.find(hit => same(hit) && hit.version == version)
        tag.exact match {
          case Some(exact) => release(exact)
          // The version itself, also on a hub without revisions or before its revisions are indexed
          case None => latestRevision(filter, tag.original, same).orElse(release(tag.original))
        }
    }
  }

  /** The latest revision of a version from packages_latest_revision, or None when it has none
    * there. A hub before 0.2.0 doesn't have that collection.
    */
  private def latestRevision(
      filter: String,
      original: String,
      same: SearchHit => Boolean,
  ): Option[SearchHit] =
    try
      searchAt(
        latestRevisionUrl,
        SearchRequest(q = "*", filterBy = Some(s"$filter && original_version:=`$original`")),
      ).hits.find(hit => same(hit) && hit.originalVersion.contains(original))
    catch {
      case failure: CatalogException
          if failure.error.code == CatalogErrorCode.HttpError &&
            failure.error.status.contains(404) =>
        None
    }

  /** Fetches the publication at an absolute HTTP(S) URL, or of the release a reference requests, as
    * [[latest]] describes.
    */
  def inspect(baseUrl: String): Publication = {
    // References contain no whitespace, so form encoding is a valid path encoding here.
    def exact(namespace: String, name: String, version: String) =
      Seq(namespace, name, version)
        .map(URLEncoder.encode(_, StandardCharsets.UTF_8))
        .mkString(s"$base/files/packages/", "/", "/")
    val url = Reference.parse(baseUrl) match {
      case Some((namespace, name, Some(version))) =>
        VersionTag.parse(version).exact match {
          case Some(release) => exact(namespace, name, release)
          // The release path when the catalog doesn't know the version
          case None =>
            latest(baseUrl).map(_.baseUrl.original).getOrElse(exact(namespace, name, version))
        }
      case Some(_) =>
        latest(baseUrl).getOrElse(
          throw failure(
            CatalogErrorCode.HttpError,
            CatalogOperation.Inspect,
            Some(baseUrl),
            s"no ontology matches $baseUrl",
            Some(404),
          ),
        ).baseUrl.original
      case None => baseUrl
    }
    val bytes = retrieve(url, CatalogOperation.Inspect, url)
    decode(CatalogOperation.Inspect, url, CatalogErrorCode.InvalidResponse) {
      PublicationJson.decode(utf8(bytes))
    }
  }

  def get(url: String): Array[Byte] = retrieve(url, CatalogOperation.Get, url)

  /** Fetches the Hub's domain list, with the metadata of the domain ids that publications and
    * search hits hold. Fetch it again to see new domains.
    */
  def domains(): DomainList = {
    val bytes = retrieve(domainsUrl, CatalogOperation.Domains, domainsUrl)
    decode(CatalogOperation.Domains, domainsUrl, CatalogErrorCode.InvalidResponse) {
      ModelJson.decode(CatalogClient.domainListCodec, utf8(bytes))
    }
  }

  private def transportUri(value: String): URI = {
    val uri = URI(value)
    require(
      (Option(uri.getScheme).exists(s =>
        s.equalsIgnoreCase("http") || s.equalsIgnoreCase("https"),
      )) &&
        uri.getHost != null && uri.getRawUserInfo == null && uri.getPort <= 65535,
      "use an absolute HTTP(S) URL with a host and without credentials",
    )
    uri
  }

  private def input[A](operation: CatalogOperation, url: Option[String])(body: => A): A =
    try body
    catch {
      case cause: (IllegalArgumentException | URISyntaxException) =>
        throw failure(
          CatalogErrorCode.InvalidInput,
          operation,
          url,
          cause.getMessage,
          cause = Some(cause),
        )
    }

  private def decode[A](operation: CatalogOperation, url: String, code: CatalogErrorCode)(
      body: => A,
  ): A =
    try body
    catch {
      case cause: IllegalArgumentException =>
        throw failure(code, operation, Some(url), cause.getMessage, Some(200), Some(cause))
      case cause: CharacterCodingException =>
        throw failure(
          code,
          operation,
          Some(url),
          "response is not valid UTF-8",
          Some(200),
          Some(cause),
        )
    }

  private def utf8(bytes: Array[Byte]): String =
    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString

  /** Fetches `target` with one deadline for the whole response, and no redirects. */
  private def retrieve(
      target: String,
      operation: CatalogOperation,
      errorUrl: String,
  ): Array[Byte] = {
    val uri = input(operation, Some(errorUrl))(transportUri(target))
    val request = HttpRequest.newBuilder(uri).header("Accept-Encoding", "identity").GET().build()
    val status = AtomicInteger()
    val future = http.sendAsync(
      request,
      info => {
        status.set(info.statusCode())
        HttpResponse.BodyHandlers.ofByteArray().apply(info)
      },
    )
    def known = Option(status.get).filter(_ != 0)
    val response =
      try future.get(timeoutMs.toLong, TimeUnit.MILLISECONDS)
      catch {
        case cause: TimeoutException =>
          future.cancel(true)
          // Once received, an HTTP failure takes precedence over an error body that doesn't arrive.
          if (known.exists(_ != 200)) throw httpError(operation, errorUrl, known.get, None)
          throw failure(
            CatalogErrorCode.Timeout,
            operation,
            Some(errorUrl),
            "request timed out",
            known,
            Some(cause),
          )
        case cause: InterruptedException =>
          future.cancel(true)
          Thread.currentThread().interrupt()
          throw failure(
            CatalogErrorCode.ConnectionError,
            operation,
            Some(errorUrl),
            "request was interrupted",
            None,
            Some(cause),
          )
        case wrapper: ExecutionException =>
          val cause = Option(wrapper.getCause).getOrElse(wrapper)
          val code =
            if (cause.isInstanceOf[HttpTimeoutException]) CatalogErrorCode.Timeout
            else CatalogErrorCode.ConnectionError
          throw failure(
            code,
            operation,
            Some(errorUrl),
            Option(cause.getMessage).getOrElse(cause.toString),
            known,
            Some(cause),
          )
      }
    if (response.statusCode() != 200) {
      val body = Try(utf8(response.body())).toOption.flatMap(CatalogClient.responseObject)
      throw httpError(operation, errorUrl, response.statusCode(), body)
    }
    val coding = response.headers().firstValue("Content-Encoding")
    if (coding.filter(!_.equalsIgnoreCase("identity")).isPresent) {
      throw failure(
        CatalogErrorCode.InvalidResponse,
        operation,
        Some(errorUrl),
        "server returned unsupported content encoding",
        Some(200),
      )
    }
    response.body()
  }

  private def httpError(
      operation: CatalogOperation,
      errorUrl: String,
      status: Int,
      response: Option[LinkmlAny],
  ): CatalogException = new CatalogException(
    CatalogError(
      code = CatalogErrorCode.HttpError,
      message = s"HTTP $status for $errorUrl",
      operation = operation,
      targetUrl = Some(errorUrl),
      status = Some(status),
      responseJson = response,
    ),
  )

  private def failure(
      code: CatalogErrorCode,
      operation: CatalogOperation,
      url: Option[String],
      message: String,
      status: Option[Int] = None,
      cause: Option[Throwable] = None,
  ): CatalogException = new CatalogException(
    CatalogError(
      code = code,
      message = message,
      operation = operation,
      targetUrl = url,
      status = status,
    ),
    cause,
  )
}

private[catalog] object CatalogClient {
  private val searchCodec: LinkmlYamlCodec[TypesenseResponse] = LinkmlYamlCodec.derived
  private val formatCodec: LinkmlYamlCodec[Format] = LinkmlYamlCodec.derived
  private val domainListCodec: LinkmlYamlCodec[DomainList] = LinkmlYamlCodec.derived
  private val SearchPath = "/search/collections/packages/documents/search"

  def decodeSearch(text: String, page: Int, perPage: Int): SearchResult = {
    val raw = ModelJson.parse(text)
    val count = ModelJson.get(raw, "hits").collect { case hits: Node.SequenceNode =>
      hits.nodes.size
    }
    val node = ModelJson.updated(raw, "hits") {
      case hits: Node.SequenceNode => Node.SequenceNode(hits.nodes.flatMap(withKnownFormats)*)
      case other => other
    }
    val response = ModelJson.decode(searchCodec, node)
    require(response.groupedHits.isEmpty, "grouped search responses are unsupported")
    val result = response.result
    require(result.page == page, "response page differs from requested page")
    require(result.perPage == perPage, "response per_page differs from requested per_page")
    require(count.forall(_ <= perPage), "response contains more hits than requested")
    result
  }

  /** The hit without formats added after this build */
  private def withKnownFormats(hit: Node): Option[Node] =
    ModelJson.get(hit, "document").flatMap(ModelJson.get(_, "formats")) match {
      case Some(formats: Node.SequenceNode) =>
        val known = formats.nodes.filterNot(ModelJson.isNew(formatCodec, _))
        Option.when(formats.nodes.isEmpty || known.nonEmpty)(
          ModelJson.updated(hit, "document")(
            ModelJson.updated(_, "formats")(_ => Node.SequenceNode(known*)),
          ),
        )
      case _ => Some(hit)
    }

  /** The JSON object in an HTTP error body, if it has one. */
  def responseObject(text: String): Option[LinkmlAny] =
    Try(ModelJson.parse(text)).toOption.collect { case node: Node.MappingNode =>
      LinkmlAny(NodeJson.write(node))
    }
}
