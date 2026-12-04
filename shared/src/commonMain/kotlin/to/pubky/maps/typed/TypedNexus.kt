package to.pubky.maps.typed

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.TypedKind
import kotlin.time.Duration.Companion.seconds

/**
 * A typed post as the Experimental Nexus lists it: where it is and what kind, never what it says
 * (Nexus does not keep `content`; the app reads it from the author's homeserver at [versionUri]).
 */
data class NexusTypedPost(
    val uri: String,
    val versionUri: String,
    val author: String,
    val kind: TypedKind?,
    val parent: String?,
    val indexedAt: Long,
)

/** How many typed posts of each kind Nexus has about a place. */
typealias TypedCounts = Map<TypedKind, Int>

/** The Experimental Nexus list's typed-post reads (the fork's `/v1` routes for namespaced posts). */
interface TypedNexus {
    /** The newest [limit] typed posts whose `parent` is [parent] (a place link), newest first. */
    suspend fun posts(
        parent: String,
        limit: Int,
    ): SourceAnswer<List<NexusTypedPost>>

    /** How many typed posts of each kind are about the place link [uri]. */
    suspend fun counts(uri: String): SourceAnswer<TypedCounts>
}

/**
 * [TypedNexus] over HTTP through the Experimental Nexus server list (read at every request), the next
 * server when one fails ([ServerFallback]).
 */
class HttpTypedNexus(
    private val client: HttpClient,
    private val servers: () -> List<String>,
) : TypedNexus {
    private val fallback = ServerFallback()

    override suspend fun posts(
        parent: String,
        limit: Int,
    ): SourceAnswer<List<NexusTypedPost>> =
        fallback.first(servers()) { server ->
            val url =
                URLBuilder(server)
                    .apply {
                        appendPathSegments("v1", "stream", "posts", "namespaced")
                        parameters.append("namespace", NAMESPACE)
                        parameters.append("parent", parent)
                        parameters.append("limit", limit.coerceIn(1, MAX_PAGE).toString())
                    }.buildString()
            parseNexusTypedPosts(get(url))
        }

    override suspend fun counts(uri: String): SourceAnswer<TypedCounts> =
        fallback.first(servers()) { server ->
            val url =
                URLBuilder(server)
                    .apply {
                        appendPathSegments("v1", "resource", "by-uri", "namespaced", "counts")
                        parameters.append("namespace", NAMESPACE)
                        parameters.append("uri", uri)
                    }.buildString()
            parseNexusTypedCounts(get(url))
        }

    private suspend fun get(url: String): String {
        val response = client.get(url) { header(HttpHeaders.Accept, "application/json") }
        if (!response.status.isSuccess()) {
            val retryAfter =
                response.headers[HttpHeaders.RetryAfter]
                    ?.trim()
                    ?.toLongOrNull()
                    ?.seconds
            throw SearchHttpException(response.status.value, retryAfter)
        }
        return response.bodyAsText()
    }

    private companion object {
        const val NAMESPACE = "maps"

        /** The fork's largest page. */
        const val MAX_PAGE = 100
    }
}

private val NexusJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class NamespacedPostView(
    val author: String,
    val namespace: String,
    val kind: String,
    val uri: String,
    @SerialName("version_uri") val versionUri: String,
    val parent: String? = null,
    @SerialName("indexed_at") val indexedAt: Long = 0,
)

@Serializable
private data class NamespacedCounts(
    val namespace: String,
    val counts: Map<String, Int> = emptyMap(),
)

/** The fork Nexus' `/v1/stream/posts/namespaced` answer: `maps` posts only, a kind this app does not know kept as null. */
internal fun parseNexusTypedPosts(json: String): List<NexusTypedPost> =
    NexusJson
        .decodeFromString(ListSerializer(NamespacedPostView.serializer()), json)
        .filter { it.namespace == "maps" && it.uri.startsWith("pubky://") && it.versionUri.startsWith(it.uri + "/") }
        .map { view ->
            NexusTypedPost(
                uri = view.uri,
                versionUri = view.versionUri,
                author = view.author,
                kind = TypedKind.entries.firstOrNull { it.key == view.kind },
                parent = view.parent,
                indexedAt = view.indexedAt,
            )
        }

/** The fork Nexus' `/v1/resource/by-uri/namespaced/counts` answer, by the kinds this app knows. */
internal fun parseNexusTypedCounts(json: String): TypedCounts {
    val answer = NexusJson.decodeFromString(NamespacedCounts.serializer(), json)
    if (answer.namespace != "maps") return emptyMap()
    return answer.counts.mapNotNull { (key, count) -> TypedKind.entries.firstOrNull { it.key == key }?.let { it to count } }.toMap()
}
