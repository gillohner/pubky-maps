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
import coil3.request.ImageRequest
import coil3.request.ImageResult
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.HttpClientCall
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.api.ClientPlugin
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
import kotlinx.coroutines.withContext
import okio.IOException
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.place.originOf
import to.pubky.maps.place.photoLink
import to.pubky.maps.search.searchHttpClient
import to.pubky.maps.search.searchHttpEngine
import to.pubky.maps.search.searchUserAgent
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Marks Coil [coil3.request.ImageRequest]s that refuse HTTP redirects to another origin. */
val SameOriginImageRedirectsKey: Extras.Key<Boolean> = Extras.Key(default = false)

/**
 * Marks Coil [coil3.request.ImageRequest]s for place card images, website preview images, and
 * street-level photos so the initial URL and every HTTP redirect hop must satisfy `photoLink`.
 */
val PublicPhotoRedirectsKey: Extras.Key<Boolean> = Extras.Key(default = false)

/**
 * Optional server origin (`scheme://host[:port]`) allowed alongside public HTTPS hosts when
 * [PublicPhotoRedirectsKey] is `true`, for a user-configured Panoramax server.
 */
val AllowedPhotoOriginKey: Extras.Key<String?> = Extras.Key(default = null)

/** Raised when an image request attempts to follow an HTTP redirect to another origin or non-network scheme. */
class CrossOriginRedirectException(
    message: String,
) : IOException(message)

/** Raised when a place card, website preview, or street-level photo points or redirects to an unsafe address. */
class UnsafePhotoRedirectException(
    message: String,
) : IOException(message)

internal data class AllowedPhotoOriginElement(
    val origin: String,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AllowedPhotoOriginElement>
}

private const val IMAGE_CONNECT_TIMEOUT_MS = 5_000L
private const val IMAGE_REQUEST_TIMEOUT_MS = 8_000L
private const val MAX_IMAGE_REDIRECTS = 5
private const val SAME_ORIGIN_MEMORY_EXTRA_KEY = "pubky#sameOrigin"
private const val PUBLIC_PHOTO_MEMORY_EXTRA_KEY = "pubky#publicPhoto"
private const val ALLOWED_ORIGIN_MEMORY_EXTRA_KEY = "pubky#photoOrigin"
private const val SAME_ORIGIN_DISK_CACHE_PREFIX = "same-origin:"
private const val PUBLIC_PHOTO_DISK_CACHE_PREFIX = "public-photo:"
private const val UNRESTRICTED_DISK_CACHE_PREFIX = "default:"
private val RESERVED_DISK_CACHE_PREFIXES =
    listOf(SAME_ORIGIN_DISK_CACHE_PREFIX, PUBLIC_PHOTO_DISK_CACHE_PREFIX, UNRESTRICTED_DISK_CACHE_PREFIX)
private val PHONE_LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1")

private sealed interface ImageRedirectPolicy {
    data object Default : ImageRedirectPolicy

    data object SameOrigin : ImageRedirectPolicy

    data class PublicPhoto(
        val localOrigin: String?,
    ) : ImageRedirectPolicy
}

private fun imageRedirectPolicyOf(
    url: String,
    sameOrigin: Boolean,
    publicPhoto: Boolean,
    allowedOrigin: String?,
): ImageRedirectPolicy =
    when {
        sameOrigin -> {
            ImageRedirectPolicy.SameOrigin
        }

        publicPhoto -> {
            val requestOrigin = originOf(url.substringBefore('#'))
            val localOrigin =
                allowedOrigin
                    ?.let(::originOf)
                    ?.takeIf { photoLink(it) == null && requestOrigin == it }
            ImageRedirectPolicy.PublicPhoto(localOrigin)
        }

        else -> {
            ImageRedirectPolicy.Default
        }
    }

private fun ImageRequest.redirectPolicy(): ImageRedirectPolicy =
    imageRedirectPolicyOf(
        url = data.toString(),
        sameOrigin = getExtra(SameOriginImageRedirectsKey),
        publicPhoto = getExtra(PublicPhotoRedirectsKey),
        allowedOrigin = getExtra(AllowedPhotoOriginKey),
    )

private fun coil3.request.Options.redirectPolicy(url: String): ImageRedirectPolicy =
    imageRedirectPolicyOf(
        url = url,
        sameOrigin = getExtra(SameOriginImageRedirectsKey),
        publicPhoto = getExtra(PublicPhotoRedirectsKey),
        allowedOrigin = getExtra(AllowedPhotoOriginKey),
    )

private class RefusedImageFetcher(
    private val createException: () -> IOException,
) : Fetcher {
    override suspend fun fetch(): FetchResult = throw createException()
}

private class OriginScopedFetcher(
    private val delegate: Fetcher,
    private val localOrigin: String,
) : Fetcher {
    override suspend fun fetch(): FetchResult? =
        withContext(AllowedPhotoOriginElement(localOrigin)) {
            delegate.fetch()
        }
}

private fun isHttpOrHttpsScheme(scheme: String?): Boolean =
    scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)

private object ImagePolicyCacheKeyInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val desiredExtras: Map<String, String?> =
            when (val policy = request.redirectPolicy()) {
                ImageRedirectPolicy.SameOrigin -> {
                    mapOf(
                        SAME_ORIGIN_MEMORY_EXTRA_KEY to "1",
                        PUBLIC_PHOTO_MEMORY_EXTRA_KEY to null,
                        ALLOWED_ORIGIN_MEMORY_EXTRA_KEY to null,
                    )
                }

                is ImageRedirectPolicy.PublicPhoto -> {
                    mapOf(
                        SAME_ORIGIN_MEMORY_EXTRA_KEY to null,
                        PUBLIC_PHOTO_MEMORY_EXTRA_KEY to "1",
                        ALLOWED_ORIGIN_MEMORY_EXTRA_KEY to policy.localOrigin,
                    )
                }

                ImageRedirectPolicy.Default -> {
                    mapOf(
                        SAME_ORIGIN_MEMORY_EXTRA_KEY to null,
                        PUBLIC_PHOTO_MEMORY_EXTRA_KEY to null,
                        ALLOWED_ORIGIN_MEMORY_EXTRA_KEY to null,
                    )
                }
            }
        val needsUpdate =
            desiredExtras.any { (key, value) ->
                if (value == null) {
                    request.memoryCacheKeyExtras.containsKey(key)
                } else {
                    request.memoryCacheKeyExtras[key] != value
                }
            }
        if (!needsUpdate) return chain.proceed()
        val updated =
            request
                .newBuilder()
                .apply {
                    desiredExtras.forEach { (key, value) -> memoryCacheKeyExtra(key, value) }
                }.build()
        return chain.withRequest(updated).proceed()
    }
}

private data class RedirectStep<State>(
    val nextUrl: String,
    val nextHost: String,
    val nextState: State,
)

private val SameOriginRedirects =
    redirectCheckPlugin(
        name = "SameOriginRedirects",
        createTooManyRedirects = { CrossOriginRedirectException("Too many redirects for image") },
        createInvalidLocationCount = { CrossOriginRedirectException("Refused redirect without a single Location header") },
        validateInitial = { initialUrl ->
            val parsed =
                ServerUrl.parse(initialUrl.substringBefore('#')) as? ServerUrl.Valid
                    ?: throw CrossOriginRedirectException("Refused non-standard image address")
            parsed.origin
        },
        resolveNext = { initialOrigin, currentUrl, location ->
            val nextUrl =
                resolveSameOriginRedirectUrl(currentUrl, location)
                    ?: throw CrossOriginRedirectException("Refused redirect to another origin")
            val nextParsed =
                ServerUrl.parse(nextUrl.substringBefore('#')) as? ServerUrl.Valid
                    ?: throw CrossOriginRedirectException("Refused invalid redirect target")
            if (nextParsed.origin != initialOrigin) {
                throw CrossOriginRedirectException("Refused redirect to another origin")
            }
            RedirectStep(nextUrl, nextParsed.host, initialOrigin)
        },
    )

private val PublicPhotoRedirects =
    redirectCheckPlugin(
        name = "PublicPhotoRedirects",
        createTooManyRedirects = { UnsafePhotoRedirectException("Too many redirects for photo") },
        createInvalidLocationCount = { UnsafePhotoRedirectException("Refused photo redirect without a single Location header") },
        validateInitial = { initialUrl ->
            val clean = initialUrl.substringBefore('#')
            val origin = originOf(clean)
            val localOrigin = currentLocalPhotoOrigin()?.takeIf { origin == it }
            if (origin == null || !isValidPhotoOrigin(origin) || photoLink(clean, localOrigin) == null) {
                throw UnsafePhotoRedirectException("Refused unsafe photo address")
            }
            localOrigin
        },
        resolveNext = { localOrigin, currentUrl, location ->
            val nextUrl =
                resolvePublicPhotoRedirectUrl(currentUrl, location, localOrigin)
                    ?: throw UnsafePhotoRedirectException("Refused unsafe photo redirect target")
            val nextOrigin =
                originOf(nextUrl)
                    ?: throw UnsafePhotoRedirectException("Refused invalid photo redirect target")
            val nextHost =
                photoHostOf(nextOrigin)
                    ?: throw UnsafePhotoRedirectException("Refused invalid photo redirect target")
            RedirectStep(nextUrl, nextHost, localOrigin?.takeIf { nextOrigin == it })
        },
    )

private suspend fun currentLocalPhotoOrigin(): String? =
    currentCoroutineContext()[AllowedPhotoOriginElement]?.origin?.let(::originOf)?.takeIf { photoLink(it) == null }

private fun <State> redirectCheckPlugin(
    name: String,
    createTooManyRedirects: () -> IOException,
    createInvalidLocationCount: () -> IOException,
    validateInitial: suspend (initialUrl: String) -> State,
    resolveNext: (state: State, currentUrl: String, location: String) -> RedirectStep<State>,
): ClientPlugin<Unit> =
    createClientPlugin(name) {
        client.plugin(HttpSend).intercept { request ->
            val initialUrl = request.url.buildString()
            var state = validateInitial(initialUrl)
            var call = execute(request)
            var currentRequest = request
            var currentUrl = initialUrl.substringBefore('#')
            var hops = 0
            while (call.response.status.isRedirectStatus()) {
                val method = call.request.method
                if (method != HttpMethod.Get && method != HttpMethod.Head) {
                    return@intercept call
                }
                if (hops >= MAX_IMAGE_REDIRECTS) {
                    cancelRedirectCall(call)
                    throw createTooManyRedirects()
                }
                val locations =
                    call.response.headers
                        .getAll(HttpHeaders.Location)
                        .orEmpty()
                if (locations.size != 1) {
                    cancelRedirectCall(call)
                    throw createInvalidLocationCount()
                }
                val step =
                    try {
                        resolveNext(state, currentUrl, locations.single())
                    } catch (e: Throwable) {
                        cancelRedirectCall(call)
                        throw e
                    }
                if (OfflineMode.on && step.nextHost !in PHONE_LOOPBACK_HOSTS) {
                    cancelRedirectCall(call)
                    throw OfflineModeException(step.nextHost)
                }
                cancelRedirectCall(call)
                hops++
                state = step.nextState
                currentUrl = step.nextUrl
                currentRequest = buildRedirectRequest(currentRequest, step.nextUrl)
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
 * enforce same-origin HTTP redirects via [sameOriginImageHttpClient]; requests carrying
 * [PublicPhotoRedirectsKey] = `true` (place card images, website preview images, and street-level
 * photos) check the initial URL and every redirect hop with `photoLink` via
 * [publicPhotoImageHttpClient]. Both isolate their Coil memory and disk cache keys inside the loader
 * and lazily construct their clients on the first matching network load; all other image requests
 * keep normal CDN redirect support.
 */
fun appImageLoader(
    context: PlatformContext,
    appVersion: String,
    engine: HttpClientEngine? = null,
    createSameOriginClient: () -> HttpClient = { sameOriginImageHttpClient(appVersion, engine) },
    createPublicPhotoClient: () -> HttpClient = { publicPhotoImageHttpClient(appVersion, engine) },
): ImageLoader {
    val defaultClient =
        if (engine == null) {
            searchHttpClient(appVersion)
        } else {
            imageHttpClient(appVersion, followRedirects = true, engine = engine)
        }
    val sameOriginClient by lazy(createSameOriginClient)
    val sameOriginFactory by lazy { KtorNetworkFetcherFactory(httpClient = { sameOriginClient }) }
    val publicPhotoClient by lazy(createPublicPhotoClient)
    val publicPhotoFactory by lazy { KtorNetworkFetcherFactory(httpClient = { publicPhotoClient }) }
    val defaultFactory = KtorNetworkFetcherFactory(httpClient = { defaultClient })
    val gatedFactory =
        Fetcher.Factory<Uri> { data, options, imageLoader ->
            when (val policy = options.redirectPolicy(data.toString())) {
                ImageRedirectPolicy.SameOrigin -> {
                    if (!isHttpOrHttpsScheme(data.scheme)) {
                        RefusedImageFetcher { CrossOriginRedirectException("Refused non-network URI for same-origin image load") }
                    } else {
                        val isolatedOptions = options.copy(diskCacheKey = "$SAME_ORIGIN_DISK_CACHE_PREFIX${options.diskCacheKey ?: data}")
                        sameOriginFactory.create(data, isolatedOptions, imageLoader)
                            ?: RefusedImageFetcher { CrossOriginRedirectException("Refused non-network URI for same-origin image load") }
                    }
                }

                is ImageRedirectPolicy.PublicPhoto -> {
                    val rawUrl = data.toString()
                    val localOrigin = policy.localOrigin
                    if (!isHttpOrHttpsScheme(data.scheme) || photoLink(rawUrl, localOrigin) == null) {
                        RefusedImageFetcher { UnsafePhotoRedirectException("Refused unsafe photo URI") }
                    } else {
                        val bucket = if (localOrigin != null) "origin:$localOrigin|" else "public:"
                        val isolatedOptions =
                            options.copy(diskCacheKey = "$PUBLIC_PHOTO_DISK_CACHE_PREFIX$bucket${options.diskCacheKey ?: data}")
                        val delegate =
                            publicPhotoFactory.create(data, isolatedOptions, imageLoader)
                                ?: return@Factory RefusedImageFetcher { UnsafePhotoRedirectException("Refused unsafe photo URI") }
                        if (localOrigin != null) OriginScopedFetcher(delegate, localOrigin) else delegate
                    }
                }

                ImageRedirectPolicy.Default -> {
                    val diskKey = options.diskCacheKey
                    val isolatedOptions =
                        if (diskKey != null && RESERVED_DISK_CACHE_PREFIXES.any { diskKey.startsWith(it) }) {
                            options.copy(diskCacheKey = "$UNRESTRICTED_DISK_CACHE_PREFIX$diskKey")
                        } else {
                            options
                        }
                    defaultFactory.create(data, isolatedOptions, imageLoader)
                }
            }
        }
    return ImageLoader
        .Builder(context)
        .components {
            add(ImagePolicyCacheKeyInterceptor)
            add(gatedFactory, Uri::class)
        }.build()
}

/** HTTP client that refuses HTTP redirects whose resolved target leaves the request's initial origin. */
fun sameOriginImageHttpClient(
    appVersion: String,
    engine: HttpClientEngine? = null,
): HttpClient = imageHttpClient(appVersion, followRedirects = false, redirectPlugin = SameOriginRedirects, engine = engine)

/**
 * HTTP client that validates the initial URL and every HTTP redirect hop through `photoLink`
 * (allowing public HTTPS hosts and, when scoped via [AllowedPhotoOriginElement], the photo's own
 * Panoramax server origin).
 */
fun publicPhotoImageHttpClient(
    appVersion: String,
    engine: HttpClientEngine? = null,
): HttpClient = imageHttpClient(appVersion, followRedirects = false, redirectPlugin = PublicPhotoRedirects, engine = engine)

private fun imageHttpClient(
    appVersion: String,
    followRedirects: Boolean,
    redirectPlugin: ClientPlugin<Unit>? = null,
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
        if (!followRedirects && redirectPlugin != null) {
            install(redirectPlugin)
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
    val (baseOrigin, candidate) = resolveRedirectCandidate(baseUrl, location) ?: return null
    val parsedTarget = ServerUrl.parse(candidate) as? ServerUrl.Valid ?: return null
    if (parsedTarget.origin != baseOrigin) return null
    return parsedTarget.url
}

/**
 * Resolves a single `Location` header value against [baseUrl], returning the resolved URL only when
 * its host passes [ServerUrl.parse] (allowing a single trailing dot on a public host) and the full
 * URL passes `photoLink` (allowing [allowedOrigin] only while [baseUrl] is on that origin).
 */
internal fun resolvePublicPhotoRedirectUrl(
    baseUrl: String,
    location: String,
    allowedOrigin: String? = null,
): String? {
    val (baseOrigin, candidate) = resolveRedirectCandidate(baseUrl, location, allowTrailingHostDot = true) ?: return null
    val candidateOrigin = originOf(candidate) ?: return null
    if (!isValidPhotoOrigin(candidateOrigin)) return null
    val activeLocalOrigin = allowedOrigin?.let(::originOf)?.takeIf { photoLink(it) == null && it == baseOrigin }
    return photoLink(candidate, activeLocalOrigin)
}

private fun parsePhotoOrigin(origin: String): ServerUrl.Valid? {
    val schemeEnd = origin.indexOf("://")
    if (schemeEnd < 0) return null
    val scheme = origin.substring(0, schemeEnd)
    val authority = origin.substring(schemeEnd + 3)
    val normalized =
        if (authority.startsWith('[')) {
            origin
        } else {
            val colon = authority.indexOf(':')
            val host = if (colon < 0) authority else authority.substring(0, colon)
            val port = if (colon < 0) "" else authority.substring(colon)
            "$scheme://${host.removeSuffix(".")}$port"
        }
    return ServerUrl.parse(normalized) as? ServerUrl.Valid
}

private fun isValidPhotoOrigin(origin: String): Boolean = parsePhotoOrigin(origin) != null

private fun photoHostOf(origin: String): String? = parsePhotoOrigin(origin)?.host

private fun resolveRedirectCandidate(
    baseUrl: String,
    location: String,
    allowTrailingHostDot: Boolean = false,
): Pair<String, String>? {
    val trimmed = location.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null

    val cleanBase = baseUrl.substringBefore('#')
    val baseOrigin = originOf(cleanBase) ?: return null
    val parsedBase =
        (if (allowTrailingHostDot) parsePhotoOrigin(baseOrigin) else ServerUrl.parse(baseOrigin) as? ServerUrl.Valid)
            ?: return null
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
                "$baseOrigin${normalizeRelativePathAndQuery(locationTarget)}"
            }

            locationTarget.startsWith("?") -> {
                "$baseOrigin${extractBasePath(cleanBase)}$locationTarget"
            }

            else -> {
                val basePath = extractBasePath(cleanBase)
                val baseDir = basePath.substringBeforeLast('/', "") + "/"
                "$baseOrigin${normalizeRelativePathAndQuery(baseDir + locationTarget)}"
            }
        }
    return (if (allowTrailingHostDot) baseOrigin else parsedBase.origin) to candidate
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
