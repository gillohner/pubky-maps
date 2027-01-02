package to.pubky.maps.typed

import to.pubky.maps.place.ViewTag
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.OwnPostTag
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.factLinkTitle
import to.pubky.maps.write.factLinkUrl

/** One condition line: the newest post about [about] (`key=value`), current until [expiresAt] or past after it. */
data class ConditionLine(
    val about: String,
    val state: ConditionIs,
    val note: String?,
    /** When it was posted, epoch ms. */
    val at: Long,
    val expiresAt: Long,
    val current: Boolean,
    /** Versionless address of the condition post (`pubky://<author>/pub/maps/v1/posts/<id>`). */
    val postUri: String = "",
    val confirmations: ConditionConfirmations = ConditionConfirmations(),
)

/** "Paid with Bitcoin here": the newest payment ([accepted], [methods], [at]) and how many posts say so. */
data class PaidLine(
    val accepted: Boolean,
    val methods: List<PaidHow>,
    val note: String?,
    val at: Long,
    val count: Int,
)

/** The average of each person's newest rating (in whole stars, `0.5..5.0`), and how many people rated. */
data class RatingLine(
    val average: Double,
    val count: Int,
)

/** One validated link from a `facts` typed post, with its [author]. */
data class FactLinkLine(
    val key: String,
    val url: String,
    val author: String,
)

/**
 * The newest facts per OSM tag key, validated link rows with their author, the viewer's own fact
 * tags (the only typed-post source allowed to fill quick-action and Look-it-up links), and the
 * newest notes (at most three).
 */
data class FactsLine(
    val tags: Map<String, String>,
    val notes: List<String>,
    val links: List<FactLinkLine> = emptyList(),
    val ownTags: Map<String, String> = emptyMap(),
)

/** A species found here: the newest find of [scientificName] (or [embed]) and how many finds of it there are. */
data class FoundLine(
    val scientificName: String,
    val vernacularName: String?,
    val count: Int?,
    val embed: String?,
    val at: Long,
    val finds: Int,
)

/** One active (non-expired) hazard reported here. */
data class HazardLine(
    val type: HazardKind,
    val heading: Int?,
    val note: String?,
    /** When it was posted, epoch ms. */
    val at: Long,
    val expiresAt: Long,
    val postUri: String = "",
)

/** A place's typed posts as its page shows them, grouped by kind. */
data class TypedSummary(
    val conditions: List<ConditionLine> = emptyList(),
    val hazards: List<HazardLine> = emptyList(),
    val paid: PaidLine? = null,
    val rating: RatingLine? = null,
    val facts: FactsLine? = null,
    val found: List<FoundLine> = emptyList(),
) {
    val isEmpty: Boolean get() =
        conditions.isEmpty() && hazards.isEmpty() && paid == null && rating == null && facts == null &&
            found.isEmpty()
}

/**
 * Groups [posts] (one place's, from every source) by kind, at [now] (epoch ms):
 * - conditions: the newest per `about`, current ones first; one past its expiry is past, never current;
 * - paid: the newest payment (worked or refused) and how many posts say so (Nexus' [counts] when it knows more);
 * - rating: the average of each person's newest rating in stars (half stars divided by 2), so one person counts once;
 * - facts: the newest value per tag key (a person's later post adds to their earlier ones), validated
 *   link rows with their author, the [viewer]'s own tags, and each person's newest note;
 * - found: one line per species (by `embed` when set, else scientific name), newest find first.
 */
fun summarize(
    posts: List<TypedPostView>,
    now: Long,
    counts: TypedCounts = emptyMap(),
    confirmationsByPost: Map<String, List<ViewTag>> = emptyMap(),
    followedByPost: Map<String, List<ViewTag>> = emptyMap(),
    ownPostTags: List<OwnPostTag>? = null,
    ownKnown: Boolean = ownPostTags != null,
    removedPostTags: Set<Pair<String, String>> = emptySet(),
    follows: Set<String> = emptySet(),
    viewer: String? = null,
    allowSpeedCameraHazards: Boolean = false,
    allowPoliceHazards: Boolean = false,
): TypedSummary {
    val newest = posts.sortedByDescending { it.createdAt }
    val conditions =
        newest
            .mapNotNull { post -> (post.content as? TypedContent.Condition)?.let { post to it } }
            .distinctBy { (_, c) -> c.about }
            .map { (post, c) ->
                val canonical = canonicalConfirmPostUri(post.uri)
                val confirmations =
                    mergeConditionConfirmations(
                        postUri = canonical,
                        nexusTags = confirmationsByPost[canonical].orEmpty(),
                        followedTags = followedByPost[canonical].orEmpty(),
                        ownPostTags = ownPostTags,
                        ownKnown = ownKnown,
                        removedPostTags = removedPostTags,
                        follows = follows,
                        viewer = viewer,
                    )
                ConditionLine(
                    about = c.about,
                    state = c.state,
                    note = c.note,
                    at = post.createdAt,
                    expiresAt = c.expiresAt,
                    current = c.expiresAt > now,
                    postUri = canonical,
                    confirmations = confirmations,
                )
            }.sortedWith(compareByDescending<ConditionLine> { it.current }.thenByDescending { it.at })
    val hazards =
        newest
            .mapNotNull { post -> (post.content as? TypedContent.Hazard)?.let { post to it } }
            // The switches govern other people's reports: the user's own stay in view.
            .filter { (post, h) ->
                h.expiresAt > now && (post.author == viewer || h.type.isAllowed(allowSpeedCameraHazards, allowPoliceHazards))
            }.map { (post, h) ->
                HazardLine(
                    type = h.type,
                    heading = h.heading,
                    note = h.note,
                    at = post.createdAt,
                    expiresAt = h.expiresAt,
                    postUri = post.uri,
                )
            }
    val paidPosts = newest.mapNotNull { it.content as? TypedContent.Paid }
    val paid =
        paidPosts.maxByOrNull { it.at }?.let { latest ->
            PaidLine(latest.accepted, latest.methods, latest.note, latest.at, maxOf(paidPosts.size, counts[TypedKind.Paid] ?: 0))
        }
    val ratings =
        newest
            .mapNotNull { post -> (post.content as? TypedContent.Rating)?.let { post.author to (it.rating / 2.0) } }
            .distinctBy { it.first }
            .map { it.second }
    val rating = if (ratings.isEmpty()) null else RatingLine(ratings.average(), ratings.size)
    val factsPosts =
        newest
            .mapNotNull { post -> (post.content as? TypedContent.Facts)?.let { post.author to it } }
    val facts =
        factsPosts.takeIf { it.isNotEmpty() }?.let { all ->
            val merged = LinkedHashMap<String, String>()
            val links = mutableListOf<FactLinkLine>()
            val ownTags = LinkedHashMap<String, String>()
            for ((author, item) in all) {
                for ((k, v) in item.tags) {
                    val isLink = factLinkTitle(k) != null
                    val linkUrl = if (isLink) factLinkUrl(k, v) else null
                    if (isLink && linkUrl == null) continue
                    if (k !in merged) {
                        merged[k] = v
                        if (linkUrl != null) links += FactLinkLine(key = k, url = linkUrl, author = author)
                    }
                    if (viewer != null && author == viewer && k !in ownTags) {
                        ownTags[k] = v
                    }
                }
            }
            val notes =
                all
                    .distinctBy { (author, _) -> author }
                    .mapNotNull { (_, item) -> item.note }
                    .take(3)
            if (merged.isEmpty() && notes.isEmpty()) {
                null
            } else {
                FactsLine(tags = merged, notes = notes, links = links, ownTags = ownTags)
            }
        }
    val found =
        newest
            .mapNotNull { post -> (post.content as? TypedContent.Found)?.let { post to it } }
            .groupBy { (post, f) -> (f.embed ?: post.embed)?.lowercase() ?: f.scientificName.lowercase() }
            .map { (_, finds) ->
                val (post, latest) = finds.first()
                FoundLine(
                    scientificName = latest.scientificName,
                    vernacularName = latest.vernacularName ?: finds.firstNotNullOfOrNull { it.second.vernacularName },
                    count = latest.count,
                    embed = latest.embed ?: post.embed ?: finds.firstNotNullOfOrNull { it.second.embed ?: it.first.embed },
                    at = post.createdAt,
                    finds = finds.size,
                )
            }
    return TypedSummary(conditions, hazards, paid, rating, facts, found)
}
