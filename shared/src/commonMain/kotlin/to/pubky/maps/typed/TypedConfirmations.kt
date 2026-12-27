package to.pubky.maps.typed

import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.ViewTag
import to.pubky.maps.write.OwnPostTag

/** Social tag label confirming that a condition is still present. */
const val STILL_THERE_TAG = "still-there"

/** Social tag label reporting that a condition is no longer present. */
const val GONE_TAG = "gone"

/** Social tag labels used to confirm or clear typed condition posts. */
val CONFIRM_TAG_LABELS: Set<String> = setOf(STILL_THERE_TAG, GONE_TAG)

private val MAPS_POST_URI = Regex("^pubky://([a-zA-Z0-9]{52})/pub/maps/v1/posts/([0-9A-Za-z]+)/?$")

fun isConfirmTagLabel(label: String): Boolean = label in CONFIRM_TAG_LABELS

fun isMapsTypedPostUri(uri: String): Boolean = MAPS_POST_URI.matches(uri.trim())

fun canonicalConfirmPostUri(uri: String): String {
    val match = MAPS_POST_URI.matchEntire(uri.trim()) ?: return uri.trim()
    val (author, id) = match.destructured
    return "pubky://${author.lowercase()}/pub/maps/v1/posts/$id"
}

/**
 * Counts and taggers for `still-there` and `gone` social tags on a condition post.
 * [stillThereTaggers] and [goneTaggers] put [follows] before other people.
 */
data class ConditionConfirmations(
    val stillThereCount: Int = 0,
    val stillThereTaggers: List<String> = emptyList(),
    val mineStillThere: Boolean = false,
    val goneCount: Int = 0,
    val goneTaggers: List<String> = emptyList(),
    val mineGone: Boolean = false,
    val pending: Boolean = false,
) {
    val hasAny: Boolean get() = stillThereCount > 0 || goneCount > 0
}

/**
 * Merges [nexusTags] (from Nexus `by_ids`), [followedTags] (from direct homeserver scans of people
 * the user follows), and the signed-in user's own [ownPostTags] (from `AccountCache` + outbox) for
 * [postUri], putting [follows] first in each tagger list.
 */
fun mergeConditionConfirmations(
    postUri: String,
    nexusTags: List<ViewTag>,
    followedTags: List<ViewTag>,
    ownPostTags: List<OwnPostTag>?,
    ownKnown: Boolean = ownPostTags != null,
    removedPostTags: Set<Pair<String, String>> = emptySet(),
    follows: Set<String>,
    viewer: String?,
): ConditionConfirmations {
    val canonical = canonicalConfirmPostUri(postUri)
    val ownForPost = ownPostTags?.filter { canonicalConfirmPostUri(it.postUri) == canonical }
    val removedHere =
        removedPostTags
            .asSequence()
            .filter { (uri, _) -> canonicalConfirmPostUri(uri) == canonical }
            .map { it.second }
            .toSet()
    val ownStill =
        when {
            STILL_THERE_TAG in removedHere -> false
            ownForPost != null && (ownKnown || ownForPost.isNotEmpty()) -> ownForPost.any { it.label == STILL_THERE_TAG }
            else -> null
        }
    val ownGone =
        when {
            GONE_TAG in removedHere -> false
            ownForPost != null && (ownKnown || ownForPost.isNotEmpty()) -> ownForPost.any { it.label == GONE_TAG }
            else -> null
        }
    val pending =
        ownForPost?.any { it.pending } == true ||
            (ownPostTags?.any { canonicalConfirmPostUri(it.postUri) == canonical && it.pending } == true)

    val still =
        mergeOneSide(
            nexus = nexusTags.firstOrNull { it.label == STILL_THERE_TAG },
            followed = followedTags.firstOrNull { it.label == STILL_THERE_TAG },
            ownMine = ownStill,
            follows = follows,
            viewer = viewer,
        )
    val gone =
        mergeOneSide(
            nexus = nexusTags.firstOrNull { it.label == GONE_TAG },
            followed = followedTags.firstOrNull { it.label == GONE_TAG },
            ownMine = ownGone,
            follows = follows,
            viewer = viewer,
        )
    return ConditionConfirmations(
        stillThereCount = still.count,
        stillThereTaggers = still.taggers,
        mineStillThere = still.mine,
        goneCount = gone.count,
        goneTaggers = gone.taggers,
        mineGone = gone.mine,
        pending = pending,
    )
}

private data class MergedSide(
    val count: Int,
    val taggers: List<String>,
    val mine: Boolean,
)

private fun mergeOneSide(
    nexus: ViewTag?,
    followed: ViewTag?,
    ownMine: Boolean?,
    follows: Set<String>,
    viewer: String?,
): MergedSide {
    val nexusMine = nexus != null && (nexus.tagUri != null || (viewer != null && viewer in nexus.taggers))
    val baseTaggers = ((followed?.taggers.orEmpty()) + (nexus?.taggers.orEmpty())).distinct()
    val baseCount = maxOf(nexus?.count ?: 0, baseTaggers.size)

    val mine = ownMine ?: nexusMine
    val adjustedTaggers =
        when {
            viewer == null -> baseTaggers
            mine && viewer !in baseTaggers -> listOf(viewer) + baseTaggers
            !mine && viewer in baseTaggers -> baseTaggers.filterNot { it == viewer }
            else -> baseTaggers
        }
    val adjustedCount =
        when {
            viewer == null || ownMine == null -> baseCount
            ownMine && !nexusMine && viewer !in baseTaggers -> baseCount + 1
            !ownMine && (nexusMine || viewer in (followed?.taggers.orEmpty())) -> (baseCount - 1).coerceAtLeast(adjustedTaggers.size)
            else -> baseCount
        }.coerceAtLeast(adjustedTaggers.size)

    val ordered =
        adjustedTaggers.sortedWith(
            compareByDescending<String> { it == viewer }
                .thenByDescending { it in follows },
        )
    return MergedSide(count = adjustedCount, taggers = ordered, mine = mine)
}

/**
 * Formats a compact summary of who confirmed a condition (e.g. `"Still there: Anna (you follow), 1 other"`),
 * putting people the user follows first, or null when no tagger IDs are known.
 */
fun formatConfirmationsPeopleLine(
    label: String,
    count: Int,
    taggers: List<String>,
    mine: Boolean,
    people: Map<String, PlacePerson>,
    follows: Set<String>,
    viewer: String?,
    displayName: (id: String, person: PlacePerson?) -> String,
): String? {
    if (count <= 0) return null
    val others =
        taggers
            .asSequence()
            .distinct()
            .filter { it != viewer }
            .sortedByDescending { it in follows || people[it]?.followed == true }
            .toList()
    val entries = ArrayList<String>(3)
    if (mine) entries += "You"
    for (id in others.take(if (mine) 1 else 2)) {
        val name = displayName(id, people[id])
        val isFollowed = id in follows || people[id]?.followed == true
        entries += if (isFollowed) "$name (you follow)" else name
    }
    if (entries.isEmpty()) return null
    val unlisted = (count - entries.size).coerceAtLeast(0)
    val namesText =
        when {
            unlisted == 0 -> entries.joinToString(", ")
            unlisted == 1 -> "${entries.joinToString(", ")} and 1 other"
            else -> "${entries.joinToString(", ")} and $unlisted others"
        }
    return "$label: $namesText"
}
