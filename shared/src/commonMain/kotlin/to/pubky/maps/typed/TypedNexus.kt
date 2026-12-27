package to.pubky.maps.typed

import io.ktor.client.HttpClient
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.parseNexusResourceViews
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.getSearchText
import to.pubky.maps.search.postSearchText
import to.pubky.maps.write.TypedKind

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

/** Result of asking Experimental Nexus `by_ids` for social tags on typed condition posts. */
sealed interface PostTagsAnswer {
    /** Nexus answered 200 with [views] (empty when nobody tagged those posts yet). */
    data class Answered(
        val views: List<ResourceView>,
    ) : PostTagsAnswer

    /** At least one server returned 404 or 405 (does not know `by_ids`) and no server answered 200. */
    data object NotKnown : PostTagsAnswer

    /** No server answered usably (network error, timeout, or 5xx/refusal). */
    data object Unreachable : PostTagsAnswer
}

/** The Experimental Nexus list's typed-post reads (the fork's `/v1` routes for namespaced posts). */
interface TypedNexus {
    /** The newest [limit] typed posts whose `parent` is [parent] (a place link), newest first. */
    suspend fun posts(
        parent: String,
        limit: Int,
    ): SourceAnswer<List<NexusTypedPost>>

    /** How many typed posts of each kind are about the place link [uri]. */
    suspend fun counts(uri: String): SourceAnswer<TypedCounts>

    /** Social tag views (`still-there`, `gone`) for typed post [uris] via Nexus `by_ids`. */
    suspend fun postTags(
        uris: List<String>,
        viewer: String?,
    ): PostTagsAnswer = PostTagsAnswer.Answered(emptyList())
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

    override suspend fun postTags(
        uris: List<String>,
        viewer: String?,
    ): PostTagsAnswer {
        val batch = uris.distinct().take(BATCH)
        if (batch.isEmpty()) return PostTagsAnswer.Answered(emptyList())
        var sawNotKnown = false
        val answer =
            fallback.first(servers()) { server ->
                val url =
                    URLBuilder(server)
                        .apply {
                            appendPathSegments("v1", "stream", "resources", "by_ids")
                            parameters.append("limit_tags", TAGS_PER_POST.toString())
                            parameters.append("limit_taggers", TAGGERS_PER_TAG.toString())
                        }.buildString()
                val body =
                    JsonObject(
                        buildMap {
                            put("uris", JsonArray(batch.map(::JsonPrimitive)))
                            if (viewer != null) put("viewer_id", JsonPrimitive(viewer))
                        },
                    )
                try {
                    parseNexusResourceViews(post(url, body.toString()))
                } catch (e: SearchHttpException) {
                    if (e.status == HttpStatusCode.NotFound.value || e.status == HttpStatusCode.MethodNotAllowed.value) {
                        sawNotKnown = true
                    }
                    throw e
                }
            }
        return when (answer) {
            is SourceAnswer.Answered -> PostTagsAnswer.Answered(answer.value)
            SourceAnswer.Unreachable -> if (sawNotKnown) PostTagsAnswer.NotKnown else PostTagsAnswer.Unreachable
        }
    }

    private suspend fun get(url: String): String = client.getSearchText(url, ResponseLimits.SMALL_API_BYTES)

    private suspend fun post(
        url: String,
        json: String,
    ): String = client.postSearchText(url, json, ResponseLimits.SEARCH_AND_PLACE_BYTES)

    private companion object {
        const val NAMESPACE = "maps"

        /** The fork's largest page. */
        const val MAX_PAGE = 100
        const val BATCH = 100
        const val TAGS_PER_POST = 20
        const val TAGGERS_PER_TAG = 20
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
