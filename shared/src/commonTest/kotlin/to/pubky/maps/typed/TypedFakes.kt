package to.pubky.maps.typed

import kotlinx.coroutines.CompletableDeferred
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.TypedKind

const val ME = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
const val FRIEND = "o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo"
const val OTHER = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
const val NODE = "https://www.openstreetmap.org/node/1"

/** A typed post of [author] about [parent], made at [at]. */
fun post(
    author: String,
    id: String,
    content: TypedContent = TypedContent.Paid(true, listOf(PaidHow.Lightning), at = 1_000),
    parent: String = NODE,
    at: Long = 1_000,
    embed: String? = null,
) = TypedPostView("pubky://$author/pub/maps/v1/posts/$id", author, at, parent, embed = embed, content = content)

/** A [TypedPostReader] that answers from [posts] by author and records what it was asked. */
class FakeTypedPostReader : TypedPostReader {
    val posts = mutableMapOf<String, List<TypedPostView>>()
    var follows: List<String> = emptyList()
    var followsFail = false
    val failing = mutableSetOf<String>()

    /** Versions [read] answers, by version address. */
    val versions = mutableMapOf<String, TypedPostView>()
    val calls = mutableListOf<String>()
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun own(limit: Int): List<TypedPostView> {
        calls += "own($limit)"
        gate?.await()
        if (ME in failing) throw CoreFailure.Network("offline")
        return posts[ME].orEmpty().take(limit)
    }

    override suspend fun of(
        user: String,
        limit: Int,
    ): List<TypedPostView> {
        calls += "of($user, $limit)"
        if (user in failing) throw CoreFailure.Network("no homeserver")
        return posts[user].orEmpty().take(limit)
    }

    override suspend fun follows(): List<String> {
        calls += "follows"
        if (followsFail) throw CoreFailure.Network("timeout")
        return follows
    }

    override suspend fun read(versionUri: String): TypedPostView {
        calls += "read($versionUri)"
        return versions[versionUri] ?: throw CoreFailure.NotFound("gone")
    }

    /** How the core spells links: http OSM links as the canonical ones, the rest as they are. */
    override fun normalize(link: String): String = link.replace("http://osm.org/", "https://www.openstreetmap.org/")
}

class MemoryTypedIndexStore : TypedIndexStore {
    var stored: StoredTypedIndex? = null
    var writes = 0

    override fun read(): StoredTypedIndex? = stored

    override fun write(index: StoredTypedIndex) {
        writes++
        stored = index
    }

    override fun clear() {
        stored = null
    }
}

/** A [TypedNexus] that answers from [posts] by parent, [counts] by link, and [postTags] by URI, or not at all ([down]). */
class FakeTypedNexus : TypedNexus {
    val posts = mutableMapOf<String, List<NexusTypedPost>>()
    val counts = mutableMapOf<String, TypedCounts>()
    val postTags = mutableMapOf<String, to.pubky.maps.place.ResourceView>()
    var postTagsDown = false
    var postTagsNotKnown = false
    var down = false
    val asked = mutableListOf<String>()

    override suspend fun posts(
        parent: String,
        limit: Int,
    ): SourceAnswer<List<NexusTypedPost>> {
        asked += "posts($parent)"
        return if (down) SourceAnswer.Unreachable else SourceAnswer.Answered(posts[parent].orEmpty(), "nexus")
    }

    override suspend fun counts(uri: String): SourceAnswer<TypedCounts> {
        asked += "counts($uri)"
        return if (down) SourceAnswer.Unreachable else SourceAnswer.Answered(counts[uri].orEmpty(), "nexus")
    }

    override suspend fun postTags(
        uris: List<String>,
        viewer: String?,
    ): PostTagsAnswer {
        asked += "postTags(${uris.joinToString(",")})"
        return when {
            down || postTagsDown -> PostTagsAnswer.Unreachable
            postTagsNotKnown -> PostTagsAnswer.NotKnown
            else -> PostTagsAnswer.Answered(uris.mapNotNull { postTags[it] })
        }
    }
}

/** What Nexus lists for [post]. */
fun listed(
    post: TypedPostView,
    kind: TypedKind = post.content.kind,
) = NexusTypedPost(post.uri, "${post.uri}/${post.uri.substringAfterLast('/')}.json", post.author, kind, post.parent, post.createdAt)
