package to.pubky.maps.typed

import to.pubky.maps.write.ConditionIs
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

/** The newest facts per OSM tag key and the newest notes (at most three). */
data class FactsLine(
    val tags: Map<String, String>,
    val notes: List<String>,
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

/** A place's typed posts as its page shows them, grouped by kind. */
data class TypedSummary(
    val conditions: List<ConditionLine> = emptyList(),
    val paid: PaidLine? = null,
    val rating: RatingLine? = null,
    val facts: FactsLine? = null,
    val found: List<FoundLine> = emptyList(),
) {
    val isEmpty: Boolean get() = conditions.isEmpty() && paid == null && rating == null && facts == null && found.isEmpty()
}

/**
 * Groups [posts] (one place's, from every source) by kind, at [now] (epoch ms):
 * - conditions: the newest per `about`, current ones first; one past its expiry is past, never current;
 * - paid: the newest payment (worked or refused) and how many posts say so (Nexus' [counts] when it knows more);
 * - rating: the average of each person's newest rating in stars (half stars divided by 2), so one person counts once;
 * - facts: the newest value per tag key (newest per person and place first) and the newest notes;
 * - found: one line per species (by `embed` when set, else scientific name), newest find first.
 */
fun summarize(
    posts: List<TypedPostView>,
    now: Long,
    counts: TypedCounts = emptyMap(),
): TypedSummary {
    val newest = posts.sortedByDescending { it.createdAt }
    val conditions =
        newest
            .mapNotNull { post -> (post.content as? TypedContent.Condition)?.let { post to it } }
            .distinctBy { (_, c) -> c.about }
            .map { (post, c) -> ConditionLine(c.about, c.state, c.note, post.createdAt, c.expiresAt, current = c.expiresAt > now) }
            .sortedWith(compareByDescending<ConditionLine> { it.current }.thenByDescending { it.at })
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
            .distinctBy { it.first }
            .map { it.second }
    val facts =
        factsPosts.takeIf { it.isNotEmpty() }?.let { all ->
            val merged = LinkedHashMap<String, String>()
            for (item in all) {
                for ((k, v) in item.tags) {
                    if (factLinkTitle(k) != null && factLinkUrl(k, v) == null) continue
                    if (k !in merged) merged[k] = v
                }
            }
            val notes = all.mapNotNull { it.note }.take(3)
            if (merged.isEmpty() && notes.isEmpty()) null else FactsLine(tags = merged, notes = notes)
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
    return TypedSummary(conditions, paid, rating, facts, found)
}
