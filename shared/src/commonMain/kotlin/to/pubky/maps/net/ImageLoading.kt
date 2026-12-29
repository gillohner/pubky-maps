package to.pubky.maps.net

import coil3.Extras
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.Uri
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageResult
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.HttpClientCall
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.plugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.takeFrom
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.IOException
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.search.searchHttpClient
import to.pubky.maps.search.searchHttpEngine
import to.pubky.maps.search.searchUserAgent

/** Marks Coil [coil3.request.ImageRequest]s that refuse HTTP redirects to another origin. */
val SameOriginImageRedirectsKey: Extras.Key<Boolean> = Extras.Key(default = false)

/** Raised when an image request attempts to follow an HTTP redirect to another origin or non-network scheme. */
class CrossOriginRedirectException(
    message: String,
) : IOException(message)

private const val IMAGE_CONNECT_TIMEOUT_MS = 5_000L
private const val IMAGE_REQUEST_TIMEOUT_MS = 8_000L
private const val MAX_SAME_ORIGIN_REDIRECTS = 5
private const val SAME_ORIGIN_MEMORY_EXTRA_KEY = "pubky#sameOrigin"
private const val SAME_ORIGIN_DISK_CACHE_PREFIX = "same-origin:"
private const val UNRESTRICTED_DISK_CACHE_PREFIX = "default:"
private val PHONE_LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1")

private object RefusedNonNetworkImageFetcher : Fetcher {
    override suspend fun fetch(): FetchResult = throw CrossOriginRedirectException("Refused non-network URI for same-origin image load")
}

private fun isHttpOrHttpsScheme(scheme: String?): Boolean = scheme == "http" || scheme == "https"

private object SameOriginCacheKeyInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val sameOriginOnly = request.getExtra(SameOriginImageRedirectsKey)
        val hasExtra = request.memoryCacheKeyExtras.containsKey(SAME_ORIGIN_MEMORY_EXTRA_KEY)
        val needsUpdate =
            if (sameOriginOnly) {
                request.memoryCacheKeyExtras[SAME_ORIGIN_MEMORY_EXTRA_KEY] != "1"
            } else {
                hasExtra
            }
        if (!needsUpdate) return chain.proceed()
        val updated =
            request
                .newBuilder()
                .memoryCacheKeyExtra(SAME_ORIGIN_MEMORY_EXTRA_KEY, if (sameOriginOnly) "1" else null)
                .build()
        return chain.withRequest(updated).proceed()
    }
}

private val SameOriginRedirects =
    createClientPlugin("SameOriginRedirects") {
        client.plugin(HttpSend).intercept { request ->
            val initialUrl = request.url.buildString()
            val initialParsed =
                ServerUrl.parse(initialUrl.substringBefore('#')) as? ServerUrl.Valid
                    ?: throw CrossOriginRedirectException("Refused non-standard image address")
            var call = execute(request)
            var currentRequest = request
            var currentUrl = initialParsed.url
            var hops = 0
            while (call.response.status.isRedirectStatus()) {
                val method = call.request.method
                if (method != HttpMethod.Get && method != HttpMethod.Head) {
                    return@intercept call
                }
                if (hops >= MAX_SAME_ORIGIN_REDIRECTS) {
                    cancelRedirectCall(call)
                    throw CrossOriginRedirectException("Too many redirects for image")
                }
                val locations =
                    call.response.headers
                        .getAll(HttpHeaders.Location)
                        .orEmpty()
                if (locations.size != 1) {
                    cancelRedirectCall(call)
                    throw CrossOriginRedirectException("Refused redirect without a single Location header")
                }
                val nextUrl =
                    resolveSameOriginRedirectUrl(currentUrl, locations.single())
                        ?: run {
                            cancelRedirectCall(call)
                            throw CrossOriginRedirectException("Refused redirect to another origin")
                        }
                val nextParsed =
                    ServerUrl.parse(nextUrl.substringBefore('#')) as? ServerUrl.Valid
                        ?: run {
                            cancelRedirectCall(call)
                            throw CrossOriginRedirectException("Refused invalid redirect target")
                        }
                if (nextParsed.origin != initialParsed.origin) {
                    cancelRedirectCall(call)
                    throw CrossOriginRedirectException("Refused redirect to another origin")
                }
                if (OfflineMode.on && nextParsed.host !in PHONE_LOOPBACK_HOSTS) {
                    cancelRedirectCall(call)
                    throw OfflineModeException(nextParsed.host)
                }
                cancelRedirectCall(call)
                hops++
                currentUrl = nextUrl
                currentRequest = buildRedirectRequest(currentRequest, nextUrl)
                call = execute(currentRequest)
            }
            call
        }
    }

private suspend fun cancelRedirectCall(call: HttpClientCall) {
    try {
        call.response.bodyAsChannel().cancel()
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
    } catch (_: Throwable) {
    } finally {
        call.cancel()
    }
}

// takeFromWithExecutionContext is @InternalAPI in Ktor 3.6.2 and is how Ktor's HttpRedirect keeps
// the initial request's executionContext (and HttpTimeout cancellation) linked across hops.
@OptIn(InternalAPI::class)
private fun buildRedirectRequest(
    currentRequest: HttpRequestBuilder,
    nextUrl: String,
): HttpRequestBuilder =
    HttpRequestBuilder().apply {
        takeFromWithExecutionContext(currentRequest)
        url.fragment = ""
        url.parameters.clear()
        url.takeFrom(Url(nextUrl))
    }

/**
 * The app's shared Coil [ImageLoader]. Requests carrying [SameOriginImageRedirectsKey] = `true`
 * isolate their Coil memory and disk cache keys inside the loader and lazily construct
 * [sameOriginImageHttpClient] on the first same-origin HTTP(S) network load so redirects to another
 * scheme, host, or port fail before any request reaches the target host; all other image requests
 * keep normal CDN redirect support without instantiating the second client.
 */
fun appImageLoader(
    context: PlatformContext,
    appVersion: String,
    engine: HttpClientEngine? = null,
    createSameOriginClient: () -> HttpClient = { sameOriginImageHttpClient(appVersion, engine) },
): ImageLoader {
    val defaultClient =
        if (engine == null) {
            searchHttpClient(appVersion)
        } else {
            imageHttpClient(appVersion, followRedirects = true, engine = engine)
        }
    val sameOriginClient by lazy(createSameOriginClient)
    val sameOriginFactory by lazy { KtorNetworkFetcherFactory(httpClient = { sameOriginClient }) }
    val defaultFactory = KtorNetworkFetcherFactory(httpClient = { defaultClient })
    val gatedFactory =
        Fetcher.Factory<Uri> { data, options, imageLoader ->
            if (options.getExtra(SameOriginImageRedirectsKey)) {
                if (!isHttpOrHttpsScheme(data.scheme)) {
                    RefusedNonNetworkImageFetcher
                } else {
                    val isolatedOptions = options.copy(diskCacheKey = "$SAME_ORIGIN_DISK_CACHE_PREFIX${options.diskCacheKey ?: data}")
                    sameOriginFactory.create(data, isolatedOptions, imageLoader) ?: RefusedNonNetworkImageFetcher
                }
            } else {
                val diskKey = options.diskCacheKey
                val isolatedOptions =
                    if (diskKey?.startsWith(SAME_ORIGIN_DISK_CACHE_PREFIX) == true ||
                        diskKey?.startsWith(UNRESTRICTED_DISK_CACHE_PREFIX) == true
                    ) {
                        options.copy(diskCacheKey = "$UNRESTRICTED_DISK_CACHE_PREFIX$diskKey")
                    } else {
                        options
                    }
                defaultFactory.create(data, isolatedOptions, imageLoader)
            }
        }
    return ImageLoader
        .Builder(context)
        .components {
            add(SameOriginCacheKeyInterceptor)
            add(gatedFactory, Uri::class)
        }.build()
}

/** HTTP client that refuses HTTP redirects whose resolved target leaves the request's initial origin. */
fun sameOriginImageHttpClient(
    appVersion: String,
    engine: HttpClientEngine? = null,
): HttpClient = imageHttpClient(appVersion, followRedirects = false, engine = engine)

private fun imageHttpClient(
    appVersion: String,
    followRedirects: Boolean,
    engine: HttpClientEngine?,
): HttpClient {
    val config: HttpClientConfig<*>.() -> Unit = {
        expectSuccess = false
        this.followRedirects = followRedirects
        install(OfflineModeGate)
        install(ResponseSizeLimit) { maxBytes = ResponseLimits.BULK_FEED_BYTES }
        install(UserAgent) { agent = searchUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = IMAGE_CONNECT_TIMEOUT_MS
            requestTimeoutMillis = IMAGE_REQUEST_TIMEOUT_MS
        }
        if (!followRedirects) {
            install(SameOriginRedirects)
        }
    }
    return if (engine != null) HttpClient(engine, config) else HttpClient(searchHttpEngine(), config)
}

/**
 * Resolves a single `Location` header value against [baseUrl], returning its normalized URL
 * only when both addresses are valid and share the exact same [ServerUrl.Valid.origin].
 */
fun resolveSameOriginRedirectUrl(
    baseUrl: String,
    location: String,
): String? {
    val trimmed = location.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null

    val cleanBase = baseUrl.substringBefore('#')
    val parsedBase = ServerUrl.parse(cleanBase) as? ServerUrl.Valid ?: return null
    val locationTarget = trimmed.substringBefore('#')
    if (locationTarget.isEmpty()) return null

    val baseScheme = parsedBase.origin.substringBefore("://")
    val candidate =
        when {
            locationTarget.startsWith("//") -> {
                "$baseScheme:$locationTarget"
            }

            hasUriScheme(locationTarget) -> {
                locationTarget
            }

            locationTarget.startsWith("/") -> {
                "${parsedBase.origin}${normalizeRelativePathAndQuery(locationTarget)}"
            }

            locationTarget.startsWith("?") -> {
                "${parsedBase.origin}${extractBasePath(cleanBase)}$locationTarget"
            }

            else -> {
                val basePath = extractBasePath(cleanBase)
                val baseDir = basePath.substringBeforeLast('/', "") + "/"
                "${parsedBase.origin}${normalizeRelativePathAndQuery(baseDir + locationTarget)}"
            }
        }
    val parsedTarget = ServerUrl.parse(candidate) as? ServerUrl.Valid ?: return null
    if (parsedTarget.origin != parsedBase.origin) return null
    return parsedTarget.url
}

private fun HttpStatusCode.isRedirectStatus(): Boolean =
    this == HttpStatusCode.MovedPermanently ||
        this == HttpStatusCode.Found ||
        this == HttpStatusCode.SeeOther ||
        this == HttpStatusCode.TemporaryRedirect ||
        this == HttpStatusCode.PermanentRedirect

private fun hasUriScheme(value: String): Boolean {
    val colon = value.indexOf(':')
    if (colon <= 0) return false
    val delim = value.indexOfAny(charArrayOf('/', '?'))
    if (delim in 0 until colon) return false
    if (!value[0].isAsciiLetter()) return false
    for (i in 1 until colon) {
        val c = value[i]
        if (!c.isAsciiLetter() && !c.isDigit() && c != '+' && c != '-' && c != '.') return false
    }
    return true
}

private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

private fun extractBasePath(cleanUrl: String): String {
    val schemeEnd = cleanUrl.indexOf("://")
    if (schemeEnd < 0) return "/"
    val authorityStart = schemeEnd + 3
    val restStart = cleanUrl.indexOfAny(charArrayOf('/', '?'), authorityStart)
    if (restStart < 0 || cleanUrl[restStart] == '?') return "/"
    return cleanUrl.substring(restStart).substringBefore('?').ifEmpty { "/" }
}

private fun normalizeRelativePathAndQuery(raw: String): String {
    val q = raw.indexOf('?')
    val rawPath = if (q == -1) raw else raw.substring(0, q)
    val querySuffix = if (q == -1) "" else raw.substring(q)
    return normalizePath(rawPath) + querySuffix
}

private fun normalizePath(path: String): String {
    val trailingSlash =
        path == "/" ||
            path.endsWith("/") ||
            path == "." ||
            path == ".." ||
            path.endsWith("/.") ||
            path.endsWith("/..")
    val segments = mutableListOf<String>()
    val rawSegments = path.removePrefix("/").split('/')
    for ((index, segment) in rawSegments.withIndex()) {
        when (segment) {
            "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            "" -> if (index < rawSegments.lastIndex) segments.add("")
            else -> segments.add(segment)
        }
    }
    if (segments.isEmpty()) return "/"
    val joined = "/" + segments.joinToString("/")
    return if (trailingSlash && !joined.endsWith("/")) "$joined/" else joined
}
