package to.pubky.maps.write

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost

private const val SLEPT_HERE_PREFIX = "Slept here · "
private const val STAR_PREFIX = "★ "
private val MIN_NIGHT_DATE = LocalDate(2020, 1, 1)

private val OVERNIGHT_STAY_OSM_TOURISM = setOf("caravan_site", "camp_site")
private val OVERNIGHT_STAY_CARD_CATEGORIES = setOf("tourism/caravan_site", "tourism/camp_site", "amenity/parking")
private val OVERNIGHT_STAY_SCHEMA_TYPES = setOf("rvpark", "campground", "parkingfacility", "parking")
private val OVERNIGHT_STAY_PLACE_LABELS =
    setOf(
        "caravan site",
        "motorhome site",
        "campsite",
        "camp site",
        "parking",
        "car park",
        "parking lot",
        "tourism/caravan_site",
        "tourism/camp_site",
        "amenity/parking",
    )

/** How quiet a night's stop was. */
enum class SleptQuiet(
    val label: String,
) {
    Quiet("Quiet"),
    Moderate("Moderate"),
    Noisy("Noisy"),
}

/** How level the pitch or parking surface was. */
enum class SleptLevel(
    val label: String,
) {
    Level("Level"),
    Sloped("Sloped"),
}

/** Legal signs observed on site regarding overnight stays. */
enum class SleptLegalSigns(
    val label: String,
) {
    Allowed("Overnight allowed"),
    NoOvernight("No overnight signs"),
    NoneSeen("No signs seen"),
}

/** Quick-pick night selector in the Slept here composer. */
enum class SleptNightChoice(
    val label: String,
) {
    LastNight("Last night"),
    Tonight("Tonight"),
    Earlier("Earlier"),
}

/** Parsed fields of a published or pending `"Slept here"` post. */
data class SleptHerePost(
    val nightDate: LocalDate,
    /** Half-star rating (`1..10`) when included, else null. */
    val rating: Int? = null,
    val quiet: SleptQuiet? = null,
    val level: SleptLevel? = null,
    val legalSigns: SleptLegalSigns? = null,
    val note: String? = null,
)

/**
 * Returns true when [PlacePageState] is a motorhome site, campsite or car park. A stay post alone does
 * not make one: anyone can write "Slept here" on a café, and the row would then show there for all.
 */
fun PlacePageState.isOvernightStayPlace(): Boolean {
    val facts = osmFacts
    if (facts != null) {
        val tourism = facts["tourism"]?.trim()?.lowercase()
        val amenity = facts["amenity"]?.trim()?.lowercase()
        if (tourism in OVERNIGHT_STAY_OSM_TOURISM || amenity == "parking") return true
    }
    if (card?.category?.trim()?.lowercase() in OVERNIGHT_STAY_CARD_CATEGORIES) return true
    if (card?.type?.trim()?.lowercase() in OVERNIGHT_STAY_SCHEMA_TYPES) return true
    if (card?.typePath?.any { it.trim().lowercase() in OVERNIGHT_STAY_SCHEMA_TYPES } == true) return true
    return place.category?.trim()?.lowercase() in OVERNIGHT_STAY_PLACE_LABELS
}

/** Default night date offered when opening Slept here (yesterday relative to [today]). */
fun defaultSleptNightDate(today: LocalDate): LocalDate = today.minus(DatePeriod(days = 1))

/**
 * Parses an `"Earlier"` night date string (`YYYY-MM-DD`), returning null when malformed, before
 * 2020-01-01, or later than [today].
 */
fun parseSleptNightDate(
    raw: String,
    today: LocalDate,
): LocalDate? {
    val trimmed = raw.trim()
    if (trimmed.length != 10) return null
    val parsed = runCatching { LocalDate.parse(trimmed) }.getOrNull() ?: return null
    return parsed.takeIf { it in MIN_NIGHT_DATE..today }
}

/** Formats a half-star count (`1..10`) without trailing `.0` for whole stars (`"4"`, `"4.5"`). */
internal fun formatSleptStarValue(halfStars: Int): String = if (halfStars % 2 == 0) "${halfStars / 2}" else "${halfStars / 2}.5"

/**
 * Formats a `"Slept here"` stay report as plain human-readable post text that round-trips cleanly
 * through [parseSleptHerePost] while remaining legible on any Pubky social client.
 */
fun formatSleptHerePost(
    nightDate: LocalDate,
    rating: Int = 0,
    quiet: SleptQuiet? = null,
    level: SleptLevel? = null,
    legalSigns: SleptLegalSigns? = null,
    note: String = "",
): String =
    buildString {
        append(SLEPT_HERE_PREFIX)
        append(nightDate.toString())
        val attrs =
            buildList {
                if (rating in TypedLimits.RATING_MIN_HALF_STARS..TypedLimits.RATING_MAX_HALF_STARS) {
                    add("$STAR_PREFIX${formatSleptStarValue(rating)}")
                }
                quiet?.let { add(it.label) }
                level?.let { add(it.label) }
                legalSigns?.let { add(it.label) }
            }
        if (attrs.isNotEmpty()) {
            append('\n')
            append(attrs.joinToString(" · "))
        }
        val cleanNote = frozenTrim(note)
        if (cleanNote.isNotEmpty()) {
            append("\n\n")
            append(cleanNote)
        }
    }

/**
 * Parses [content] as a `"Slept here"` stay report, or returns null for ordinary posts. Only what
 * [formatSleptHerePost] writes is a stay (exact first line, whole or half stars from 0.5 to 5, known
 * words in their order): anything else, from another app or typed by hand, stays an ordinary post
 * with its full text, so nothing in it is dropped or rounded.
 */
fun parseSleptHerePost(content: String): SleptHerePost? {
    val lines = content.split('\n')
    val first = lines.first()
    if (!first.startsWith(SLEPT_HERE_PREFIX)) return null
    val nightDate = runCatching { LocalDate.parse(first.removePrefix(SLEPT_HERE_PREFIX)) }.getOrNull() ?: return null

    var rating: Int? = null
    var quiet: SleptQuiet? = null
    var level: SleptLevel? = null
    var legalSigns: SleptLegalSigns? = null
    val second = lines.getOrNull(1).orEmpty()
    val hasAttrs = second.isNotEmpty()
    if (hasAttrs) {
        for (token in second.split(" · ")) {
            when {
                token.startsWith(STAR_PREFIX) -> {
                    val value = token.removePrefix(STAR_PREFIX)
                    rating =
                        (TypedLimits.RATING_MIN_HALF_STARS..TypedLimits.RATING_MAX_HALF_STARS)
                            .firstOrNull { formatSleptStarValue(it) == value } ?: return null
                }

                else -> {
                    quiet = quiet ?: SleptQuiet.entries.firstOrNull { it.label == token }
                    level = level ?: SleptLevel.entries.firstOrNull { it.label == token }
                    legalSigns = legalSigns ?: SleptLegalSigns.entries.firstOrNull { it.label == token }
                }
            }
        }
    }
    val note =
        lines
            .drop(if (hasAttrs) 2 else 1)
            .joinToString("\n")
            .removePrefix("\n")
            .ifEmpty { null }
    val parsed = SleptHerePost(nightDate, rating, quiet, level, legalSigns, note)
    // Writing it again must give the very same text: this refuses unknown words, repeats, another
    // order, another date form and spaces the app never writes.
    val again =
        formatSleptHerePost(
            nightDate = nightDate,
            rating = rating ?: 0,
            quiet = quiet,
            level = level,
            legalSigns = legalSigns,
            note = note.orEmpty(),
        )
    return parsed.takeIf { again == content }
}

/**
 * Orders place posts so the user's own pending/sent posts and posts from people the user follows
 * appear first (newest first within each tier).
 */
fun sortPlacePosts(
    posts: List<PlacePost>,
    people: Map<String, PlacePerson>,
    viewer: String?,
    follows: Set<String> = emptySet(),
): List<PlacePost> =
    posts.sortedWith(
        compareByDescending<PlacePost> { post ->
            post.pending ||
                (viewer != null && post.author == viewer) ||
                people[post.author]?.followed == true ||
                post.author in follows
        }.thenByDescending { it.indexedAt },
    )
