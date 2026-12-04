package to.pubky.maps.typed

import to.pubky.maps.write.ConditionAbout
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.EntranceIs
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.TypedKind

/** One condition line: the newest post about [about], current until [expiresAt] or past after it. */
data class ConditionLine(
    val about: ConditionAbout,
    val state: ConditionIs,
    val note: String?,
    /** When it was posted, epoch ms. */
    val at: Long,
    val expiresAt: Long,
    val current: Boolean,
)

/** "Paid with Bitcoin here": the newest payment ([at], [how]) and how many posts say so. */
data class PaidLine(
    val how: PaidHow,
    val at: Long,
    val count: Int,
)

/** The average of each person's newest rating, and how many people rated. */
data class RatingLine(
    val average: Double,
    val count: Int,
)

/** The newest entrance and toilet facts, and the newest notes (at most three). */
data class AccessLine(
    val entrance: EntranceIs?,
    val toilet: Boolean?,
    val notes: List<String>,
)

/** A species found here: the newest find of [taxon] and how many finds of it there are. */
data class FoundLine(
    val taxon: String,
    val common: String?,
    val count: Int?,
    val at: Long,
    val finds: Int,
)

/** A place's typed posts as its page shows them, grouped by kind. */
data class TypedSummary(
    val conditions: List<ConditionLine> = emptyList(),
    val paid: PaidLine? = null,
    val rating: RatingLine? = null,
    val access: AccessLine? = null,
    val found: List<FoundLine> = emptyList(),
) {
    val isEmpty: Boolean get() = conditions.isEmpty() && paid == null && rating == null && access == null && found.isEmpty()
}

/**
 * Groups [posts] (one place's, from every source) by kind, at [now] (epoch ms):
 * - conditions: the newest per subject, current ones first; one past its expiry is past, never current;
 * - paid: the newest payment and how many posts say Bitcoin is taken (Nexus' [counts] when it knows more);
 * - rating: the average of each person's newest rating, so one person counts once;
 * - access: the newest entrance and toilet facts, the newest notes;
 * - found: one line per species (its scientific name), newest find first.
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
            PaidLine(latest.how, latest.at, maxOf(paidPosts.size, counts[TypedKind.Paid] ?: 0))
        }
    val ratings =
        newest
            .mapNotNull { post -> (post.content as? TypedContent.Review)?.let { post.author to it.rating } }
            .distinctBy { it.first }
            .map { it.second }
    val rating = if (ratings.isEmpty()) null else RatingLine(ratings.average(), ratings.size)
    val access =
        newest.mapNotNull { it.content as? TypedContent.Access }.takeIf { it.isNotEmpty() }?.let { all ->
            AccessLine(
                entrance = all.firstNotNullOfOrNull { it.entrance },
                toilet = all.firstNotNullOfOrNull { it.toilet },
                notes = all.mapNotNull { it.note }.take(3),
            )
        }
    val found =
        newest
            .mapNotNull { post -> (post.content as? TypedContent.Found)?.let { post to it } }
            .groupBy { (_, f) -> f.taxon.lowercase() }
            .map { (_, finds) ->
                val (post, latest) = finds.first()
                FoundLine(
                    latest.taxon,
                    latest.common ?: finds.firstNotNullOfOrNull { it.second.common },
                    latest.count,
                    post.createdAt,
                    finds.size,
                )
            }
    return TypedSummary(conditions, paid, rating, access, found)
}
