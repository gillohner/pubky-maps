package to.pubky.maps.write

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.osm.osmSiteKindForTags
import to.pubky.maps.osm.osmSiteKindOfCardCategory
import to.pubky.maps.osm.primaryPoiTag
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.geoUri
import kotlin.math.round

private const val SLEPT_HERE_PREFIX = "Slept here · "
private const val STAR_PREFIX = "★ "
private val MIN_NIGHT_DATE = LocalDate(2020, 1, 1)

private val OVERNIGHT_STAY_SCHEMA_TYPES =
    mapOf(
        "rvpark" to OsmSiteKind.CaravanSite,
        "caravan_site" to OsmSiteKind.CaravanSite,
        "campground" to OsmSiteKind.CampSite,
        "camp_site" to OsmSiteKind.CampSite,
        "parkingfacility" to OsmSiteKind.Parking,
        "parking" to OsmSiteKind.Parking,
    )
private val OVERNIGHT_STAY_PLACE_LABELS =
    mapOf(
        "caravan site" to OsmSiteKind.CaravanSite,
        "motorhome site" to OsmSiteKind.CaravanSite,
        "rvpark" to OsmSiteKind.CaravanSite,
        "rv park" to OsmSiteKind.CaravanSite,
        "tourism/caravan_site" to OsmSiteKind.CaravanSite,
        "campsite" to OsmSiteKind.CampSite,
        "camp site" to OsmSiteKind.CampSite,
        "campground" to OsmSiteKind.CampSite,
        "tourism/camp_site" to OsmSiteKind.CampSite,
        "parking" to OsmSiteKind.Parking,
        "car park" to OsmSiteKind.Parking,
        "parking lot" to OsmSiteKind.Parking,
        "parking facility" to OsmSiteKind.Parking,
        "amenity/parking" to OsmSiteKind.Parking,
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

/** Surroundings of a night's stop (in nature vs town or roadside). */
enum class SleptSurroundings(
    val label: String,
) {
    InNature("In nature"),
    TownOrRoad("Town or road"),
}

/** Quick-pick night selector in the Slept here composer. */
enum class SleptNightChoice(
    val label: String,
) {
    LastNight("Last night"),
    Tonight("Tonight"),
    Earlier("Earlier"),
}

/**
 * Where a stay on a point of its own (a dropped pin, typed coordinates, a saved point, a GPX
 * waypoint) is written: the point rounded to three decimals of a degree, at most about 80 m from it,
 * or the point itself. Rounded comes first, as the default: two people's stays at one lay-by then
 * mostly share one link, and the stay does not tell to the metre where someone sleeps.
 */
enum class SleptSpot(
    val label: String,
) {
    Rounded("Within about 100 m"),
    Exact("Exact point"),
}

/**
 * [point] rounded to three decimals of a degree, where a [SleptSpot.Rounded] stay is written. The
 * antimeridian is one line, so a longitude rounded to 180 is written as -180.
 */
fun roundedSpot(point: GeoPoint): GeoPoint {
    val lon = round(point.lon * 1000) / 1000
    return GeoPoint(round(point.lat * 1000) / 1000, if (lon == 180.0) -180.0 else lon)
}

/** The `geo:` link of [roundedSpot]. */
fun roundedSpotUri(point: GeoPoint): String = geoUri(roundedSpot(point))

/**
 * True when [text] is a stay written on a point of its own ([place] is a `geo:` link). A photo added
 * to it while editing never keeps its GPS spot: its link does not tell for sure whether the stay was
 * rounded to about 100 m ([SleptSpot.Rounded]) or exact.
 */
fun isStayOnPoint(
    place: String,
    text: String,
): Boolean = place.startsWith("geo:", ignoreCase = true) && parseSleptHerePost(text) != null

/** Parsed fields of a published or pending `"Slept here"` post. */
data class SleptHerePost(
    val nightDate: LocalDate,
    /** Half-star rating (`1..10`) when included, else null. */
    val rating: Int? = null,
    val quiet: SleptQuiet? = null,
    val level: SleptLevel? = null,
    val legalSigns: SleptLegalSigns? = null,
    val note: String? = null,
    val surroundings: SleptSurroundings? = null,
)

/**
 * Returns true when [PlacePageState] is a motorhome site, campsite or car park, a point of its own
 * (a dropped pin, typed coordinates, a saved point, a GPX waypoint), or a bare `geo:` point someone
 * put on Pubky ([isBareGeoPoint], known to Pinakes): a spot to sleep that no map has, such as a
 * quiet lay-by, is written as a stay on its `geo:` point, and a second stay there goes on the same
 * link, so the stays of one spot gather on one page. A `geo:` link Pinakes does not know (another
 * app's shared position) is not on Pubky: its point could be where the user stands, to the metre,
 * and a stay on it would go out with no Spot choice. A stay post alone does not make a place one:
 * anyone can write "Slept here" on a café, and the row would then show there for all.
 */
fun PlacePageState.isOvernightStayPlace(): Boolean =
    place.source == PlaceSource.Coordinates ||
        (place.source == PlaceSource.Pinakes && isBareGeoPoint(place.uri)) ||
        isOvernightSite()

/**
 * True when [uri] is a `geo:` link that names a point and nothing else ("geo:47.066,8.407"): no
 * search or name (`?q=`), which another app's link to a café or a shop has.
 */
fun isBareGeoPoint(uri: String): Boolean = uri.startsWith("geo:", ignoreCase = true) && '?' !in uri && geoLinkPoint(uri) != null

/** Returns the [OsmSiteKind] when [PlacePageState] is a motorhome site, campsite or car park; null otherwise. */
fun PlacePageState.overnightSiteKind(): OsmSiteKind? {
    osmFacts?.takeIf { it.isNotEmpty() }?.let { facts ->
        osmSiteKindForTags(facts)?.let { return it }
        if (primaryPoiTag(facts) != null) return null
    }
    card?.let { c ->
        if (c.facts.isNotEmpty()) {
            val effectiveFacts = localOsmEdit?.patch?.applyTo(c.facts) ?: c.facts
            osmSiteKindForTags(effectiveFacts)?.let { return it }
            if (primaryPoiTag(effectiveFacts) != null) return null
        }
        val schemaKind =
            c.type
                ?.trim()
                ?.lowercase()
                ?.let { OVERNIGHT_STAY_SCHEMA_TYPES[it] }
                ?: c.typePath.firstNotNullOfOrNull { OVERNIGHT_STAY_SCHEMA_TYPES[it.trim().lowercase()] }
        c.category
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { raw ->
                return osmSiteKindOfCardCategory(raw) ?: schemaKind
            }
        schemaKind?.let { return it }
    }
    return place.category
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { raw -> osmSiteKindOfCardCategory(raw) ?: OVERNIGHT_STAY_PLACE_LABELS[raw.lowercase()] }
}

/** Returns true when [PlacePageState] is a motorhome site, campsite or car park of a map or a card. */
fun PlacePageState.isOvernightSite(): Boolean = overnightSiteKind() != null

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
    surroundings: SleptSurroundings? = null,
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
                surroundings?.let { add(it.label) }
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
    var surroundings: SleptSurroundings? = null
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
                    surroundings = surroundings ?: SleptSurroundings.entries.firstOrNull { it.label == token }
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
    val parsed = SleptHerePost(nightDate, rating, quiet, level, legalSigns, note, surroundings)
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
            surroundings = surroundings,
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
