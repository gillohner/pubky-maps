package to.pubky.maps.write

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import to.pubky.maps.links.GeoPoint

/*
 * Typed posts (experimental, behind Settings > Experimental > "Typed posts (experimental)"): small
 * structured facts about a place, written as `maps` posts under `/pub/maps/v1/posts/`. The core
 * builds and checks them with the namespaced-posts fork of the specs; these types mirror the core's
 * so common code does not need the bindings. The format may change. A draft waits in the outbox
 * as JSON, so the serial names stay as they are.
 */

/** The kinds of typed posts, in the order the write page offers them. [key] is the spec's kind name. */
@Serializable
enum class TypedKind(
    val key: String,
) {
    Paid("paid"),
    Condition("condition"),
    Review("review"),
    Access("access"),
    Found("found"),
}

/** How the user paid with Bitcoin. */
@Serializable
enum class PaidHow { Lightning, Onchain, Both }

/** What a condition is about. Each has its own default lifetime ([conditionLifetimeDays]). */
@Serializable
enum class ConditionAbout { Water, Toilet, Trail, Bench, Shelter, Other }

/** What a condition says. */
@Serializable
enum class ConditionIs { Ok, Closed, Dirty, Broken, Dry }

/** How a place's entrance is reached. */
@Serializable
enum class EntranceIs { StepFree, Steps, Ramp }

/**
 * Where a `found` post says the species was. [Place]: the place's own link (an OpenStreetMap way or relation);
 * [Coarse]: its point rounded to about 1 km, marked so (`;u=1000`); [Exact]: the point itself.
 */
@Serializable
sealed interface FoundWhere {
    @Serializable
    @SerialName("place")
    data object Place : FoundWhere

    @Serializable
    @SerialName("coarse")
    data class Coarse(
        val point: GeoPoint,
    ) : FoundWhere

    @Serializable
    @SerialName("exact")
    data class Exact(
        val point: GeoPoint,
    ) : FoundWhere
}

/** What the user entered for one typed post. */
@Serializable
sealed interface TypedDraft {
    val kind: TypedKind

    @Serializable
    @SerialName("paid")
    data class Paid(
        val how: PaidHow,
    ) : TypedDraft {
        override val kind get() = TypedKind.Paid
    }

    @Serializable
    @SerialName("condition")
    data class Condition(
        val about: ConditionAbout,
        val state: ConditionIs,
        val note: String?,
    ) : TypedDraft {
        override val kind get() = TypedKind.Condition
    }

    @Serializable
    @SerialName("review")
    data class Review(
        val rating: Int,
        val text: String?,
    ) : TypedDraft {
        override val kind get() = TypedKind.Review
    }

    @Serializable
    @SerialName("access")
    data class Access(
        val entrance: EntranceIs?,
        val toilet: Boolean?,
        val note: String?,
    ) : TypedDraft {
        override val kind get() = TypedKind.Access
    }

    @Serializable
    @SerialName("found")
    data class Found(
        val taxon: String,
        val common: String?,
        val count: Int?,
        val where: FoundWhere,
    ) : TypedDraft {
        override val kind get() = TypedKind.Found
    }
}

/** The spec's limits for typed posts, in characters (code points, as the spec counts them). */
object TypedLimits {
    const val NOTE = 280
    const val NAME = 100
    const val REVIEW_TEXT = 1000
    const val COUNT_MAX = 10_000
}

/** How many days a condition about [about] stays current when the user does not choose: the spec's defaults. */
fun conditionLifetimeDays(about: ConditionAbout): Int =
    when (about) {
        ConditionAbout.Water, ConditionAbout.Other -> 7
        ConditionAbout.Toilet -> 3
        ConditionAbout.Trail, ConditionAbout.Shelter -> 14
        ConditionAbout.Bench -> 30
    }

/** [text] as the core sends it: without the whitespace around it, a blank one as none. */
internal fun optionalText(text: String): String? = frozenTrim(text).ifEmpty { null }

/** True when the draft can be posted: everything the spec requires is there, nothing over its limit. */
fun TypedDraft.canPost(): Boolean =
    when (this) {
        is TypedDraft.Paid -> {
            true
        }

        is TypedDraft.Condition -> {
            fits(note, TypedLimits.NOTE)
        }

        is TypedDraft.Review -> {
            rating in 1..5 && fits(text, TypedLimits.REVIEW_TEXT)
        }

        is TypedDraft.Access -> {
            (entrance != null || toilet != null || optionalText(note.orEmpty()) != null) && fits(note, TypedLimits.NOTE)
        }

        is TypedDraft.Found -> {
            codePointCount(frozenTrim(taxon)) in 1..TypedLimits.NAME &&
                fits(common, TypedLimits.NAME) &&
                (count == null || count in 1..TypedLimits.COUNT_MAX)
        }
    }

private fun fits(
    text: String?,
    max: Int,
): Boolean = text == null || codePointCount(frozenTrim(text)) <= max

/** The draft as sent: its texts trimmed, a blank one as none. */
fun TypedDraft.trimmed(): TypedDraft =
    when (this) {
        is TypedDraft.Paid -> this
        is TypedDraft.Condition -> copy(note = note?.let(::optionalText))
        is TypedDraft.Review -> copy(text = text?.let(::optionalText))
        is TypedDraft.Access -> copy(note = note?.let(::optionalText))
        is TypedDraft.Found -> copy(taxon = frozenTrim(taxon), common = common?.let(::optionalText))
    }

/** One line saying what a typed post says, for the user's own rows and messages ("Paid with Lightning"). */
fun TypedDraft.summary(): String =
    when (this) {
        is TypedDraft.Paid -> {
            "Paid with " + how.title
        }

        is TypedDraft.Condition -> {
            "${about.title}: ${state.title.lowercase()}" + (note?.let { " · $it" } ?: "")
        }

        is TypedDraft.Review -> {
            "★".repeat(rating) + "☆".repeat(5 - rating) + (text?.let { " · $it" } ?: "")
        }

        is TypedDraft.Access -> {
            listOfNotNull(
                entrance?.title,
                toilet?.let { if (it) "Accessible toilet" else "No accessible toilet" },
                note,
            ).joinToString(" · ")
        }

        is TypedDraft.Found -> {
            (common?.let { "$it ($taxon)" } ?: taxon) + (count?.let { " · $it" } ?: "")
        }
    }

val PaidHow.title: String
    get() =
        when (this) {
            PaidHow.Lightning -> "Lightning"
            PaidHow.Onchain -> "On-chain"
            PaidHow.Both -> "Lightning and on-chain"
        }

val ConditionAbout.title: String
    get() =
        when (this) {
            ConditionAbout.Water -> "Water"
            ConditionAbout.Toilet -> "Toilet"
            ConditionAbout.Trail -> "Trail"
            ConditionAbout.Bench -> "Bench"
            ConditionAbout.Shelter -> "Shelter"
            ConditionAbout.Other -> "Other"
        }

val ConditionIs.title: String
    get() =
        when (this) {
            ConditionIs.Ok -> "OK"
            ConditionIs.Closed -> "Closed"
            ConditionIs.Dirty -> "Dirty"
            ConditionIs.Broken -> "Broken"
            ConditionIs.Dry -> "Dry"
        }

val EntranceIs.title: String
    get() =
        when (this) {
            EntranceIs.StepFree -> "Step-free entrance"
            EntranceIs.Steps -> "Steps at the entrance"
            EntranceIs.Ramp -> "Ramp at the entrance"
        }

val TypedKind.title: String
    get() =
        when (this) {
            TypedKind.Paid -> "Paid here"
            TypedKind.Condition -> "Condition"
            TypedKind.Review -> "Review"
            TypedKind.Access -> "Access"
            TypedKind.Found -> "Found"
        }

/** A typed post written on this phone, shown on its place's page while it waits and once it is sent. */
data class OwnTypedPost(
    val place: String,
    val draft: TypedDraft,
    val at: Long,
    /** The post's address once the homeserver has it. */
    val uri: String?,
) {
    val kind: TypedKind get() = draft.kind
    val summary: String get() = draft.summary()
}
