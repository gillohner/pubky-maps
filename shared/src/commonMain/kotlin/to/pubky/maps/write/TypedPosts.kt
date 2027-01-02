package to.pubky.maps.write

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.webUrlDisplayText

/*
 * Typed posts (experimental, behind Settings > Experimental > "Typed posts (experimental)"): small
 * structured facts about a place (`payment`, `condition`, `facts`, `found` under `/pub/maps/v1/posts/`
 * and social `rating` under `/pub/social/v1/posts/`), built and validated by `pubky-maps-specs` and
 * `pubky-social-specs` in the Rust core.
 */

/** The kinds of typed posts, in the order the write page offers them. [key] is the spec's kind name. */
@Serializable
enum class TypedKind(
    val key: String,
) {
    Paid("payment"),
    Condition("condition"),
    Hazard("hazard"),
    Rating("rating"),
    Facts("facts"),
    Found("found"),
}

private const val HAZARD_HOUR_MS = 3_600_000L
private const val HAZARD_DAY_MS = 24 * HAZARD_HOUR_MS

/** Kind of temporary road or cycleway hazard reported in a `hazard` typed post. */
@Serializable
enum class HazardKind(
    val key: String,
    val title: String,
    val defaultLifetimeMillis: Long,
) {
    Accident("accident", "Accident", 4 * HAZARD_HOUR_MS),
    Closure("closure", "Road closed", 7 * HAZARD_DAY_MS),
    Roadworks("roadworks", "Roadworks", 7 * HAZARD_DAY_MS),
    Obstacle("obstacle", "Obstacle", 4 * HAZARD_HOUR_MS),
    Congestion("congestion", "Traffic jam", HAZARD_HOUR_MS),
    Ice("ice", "Ice", HAZARD_DAY_MS),
    Flooding("flooding", "Flooding", HAZARD_DAY_MS),
    PoorVisibility("poor_visibility", "Poor visibility", 4 * HAZARD_HOUR_MS),
    Police("police", "Police", 2 * HAZARD_HOUR_MS),
    SpeedCamera("speed_camera", "Speed camera", 4 * HAZARD_HOUR_MS),
    Other("other", "Other", HAZARD_DAY_MS),
    ;

    fun isAllowed(
        allowSpeedCameras: Boolean,
        allowPolice: Boolean,
    ): Boolean =
        when (this) {
            SpeedCamera -> allowSpeedCameras
            Police -> allowPolice
            else -> true
        }

    companion object {
        fun visibleFor(
            allowSpeedCameras: Boolean,
            allowPolice: Boolean,
        ): List<HazardKind> = entries.filter { it.isAllowed(allowSpeedCameras, allowPolice) }
    }
}

/** Human-readable default active duration for [hazardType]. */
fun hazardLifetimeText(hazardType: HazardKind): String =
    when (hazardType) {
        HazardKind.Congestion -> "1 hour"
        HazardKind.Police -> "2 hours"
        HazardKind.Accident, HazardKind.Obstacle, HazardKind.PoorVisibility, HazardKind.SpeedCamera -> "4 hours"
        HazardKind.Ice, HazardKind.Flooding, HazardKind.Other -> "24 hours"
        HazardKind.Closure, HazardKind.Roadworks -> "7 days"
    }

/** How the user paid (or tried to pay) with Bitcoin. */
@Serializable
enum class PaidHow(
    val key: String,
) {
    Lightning("lightning"),
    LightningContactless("lightning_contactless"),
    Onchain("onchain"),
}

/** Common condition subjects with friendly labels and their OpenStreetMap `key=value` tag. */
data class ConditionPreset(
    val tag: String,
    val title: String,
)

val ConditionPresets: List<ConditionPreset> =
    listOf(
        ConditionPreset("amenity=drinking_water", "Drinking water"),
        ConditionPreset("amenity=toilets", "Toilet"),
        ConditionPreset("highway=path", "Path / trail"),
        ConditionPreset("amenity=bench", "Bench"),
        ConditionPreset("amenity=shelter", "Shelter"),
    )

/** What a condition says. */
@Serializable
enum class ConditionIs {
    Ok,
    Closed,
    Dirty,
    Broken,
    Dry,
    Blocked,
    Muddy,
    Icy,
    Snow,
}

/**
 * A plain-language question for `facts`, backed by an OpenStreetMap tag key (raw keys stay hidden
 * in the UI).
 */
data class FactOption(
    val value: String,
    val label: String,
)

data class FactQuestion(
    val key: String,
    val title: String,
    val options: List<FactOption>,
)

/** Curated species with Wikidata pages, available offline too. */
data class SpeciesOption(
    val scientificName: String,
    val commonName: String,
    val wikidataUrl: String,
)

val BuiltInSpecies: List<SpeciesOption> =
    listOf(
        SpeciesOption("Cantharellus cibarius", "Chanterelle", "https://www.wikidata.org/wiki/Q188749"),
        SpeciesOption("Boletus edulis", "Porcini", "https://www.wikidata.org/wiki/Q19740"),
        SpeciesOption("Morchella esculenta", "Morel", "https://www.wikidata.org/wiki/Q1129282"),
        SpeciesOption("Craterellus cornucopioides", "Black trumpet", "https://www.wikidata.org/wiki/Q857903"),
        SpeciesOption("Macrolepiota procera", "Parasol mushroom", "https://www.wikidata.org/wiki/Q243381"),
        SpeciesOption("Amanita muscaria", "Fly agaric", "https://www.wikidata.org/wiki/Q131227"),
        SpeciesOption("Allium ursinum", "Wild garlic", "https://www.wikidata.org/wiki/Q130882"),
        SpeciesOption("Sambucus nigra", "Elder", "https://www.wikidata.org/wiki/Q22701"),
    )

/**
 * Where a `found` post says the species was. [Place]: the place's own link (an OpenStreetMap way or
 * relation); [Coarse]: its point rounded to 2 fraction digits (~1 km), `geo:<lat>,<lon>` with no
 * `;u=`; [Exact]: the point itself (5 fraction digits).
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
    @SerialName("payment")
    data class Paid(
        val accepted: Boolean,
        val methods: List<PaidHow>,
        val note: String? = null,
    ) : TypedDraft {
        override val kind get() = TypedKind.Paid
    }

    @Serializable
    @SerialName("condition")
    data class Condition(
        val about: String,
        val state: ConditionIs,
        val note: String? = null,
    ) : TypedDraft {
        override val kind get() = TypedKind.Condition
    }

    @Serializable
    @SerialName("hazard")
    data class Hazard(
        val type: HazardKind,
        val heading: Int? = null,
        val note: String? = null,
    ) : TypedDraft {
        override val kind get() = TypedKind.Hazard
    }

    @Serializable
    @SerialName("rating")
    data class Rating(
        /** 1 to 10 half stars (`0.5` to `5` stars). */
        val rating: Int,
        val text: String? = null,
    ) : TypedDraft {
        override val kind get() = TypedKind.Rating
    }

    @Serializable
    @SerialName("facts")
    data class Facts(
        val tags: Map<String, String>,
        val note: String? = null,
    ) : TypedDraft {
        override val kind get() = TypedKind.Facts
    }

    @Serializable
    @SerialName("found")
    data class Found(
        val scientificName: String,
        val vernacularName: String? = null,
        val count: Int? = null,
        val eventDate: String? = null,
        val embed: String? = null,
        val note: String? = null,
        val where: FoundWhere,
    ) : TypedDraft {
        override val kind get() = TypedKind.Found
    }
}

/** The spec's limits for typed posts, in characters (code points, as the spec counts them). */
object TypedLimits {
    const val HAZARD_HEADING_MIN = 0
    const val HAZARD_HEADING_MAX = 359
    const val NOTE = 280
    const val NAME = 100
    const val RATING_TEXT = 2000
    const val RATING_MIN_HALF_STARS = 1
    const val RATING_MAX_HALF_STARS = 10
    const val PAYMENT_METHODS_MIN = 1
    const val PAYMENT_METHODS_MAX = 3
    const val FACTS_TAGS_MIN = 1
    const val FACTS_TAGS_MAX = 30
    const val TAG_KEY_MAX = 255
    const val TAG_VALUE_MAX = 255
    const val COUNT_MAX = 10_000
    const val URI_MAX = 1024
}

private fun isDisallowedControl(c: Char): Boolean = (c.code < 0x20 && c != '\t' && c != '\n' && c != '\r') || c.code == 0x7F

internal fun hasNoDisallowedControl(text: String?): Boolean = text == null || text.none(::isDisallowedControl)

/** How many days a condition about [about] (`key=value`) stays current by default: the spec's table. */
fun conditionLifetimeDays(about: String): Int =
    when (frozenTrim(about)) {
        "amenity=drinking_water" -> 7
        "amenity=toilets" -> 3
        "amenity=bench" -> 30
        "amenity=shelter" -> 14
        else -> if (frozenTrim(about).startsWith("highway=")) 14 else 7
    }

private val PrimaryConditionKeys =
    listOf("amenity", "highway", "tourism", "leisure", "natural", "shop", "man_made", "waterway", "barrier")

/** True when [about] is a valid OpenStreetMap `key=value` tag for `condition.about`. */
fun isValidConditionAbout(about: String): Boolean {
    val trimmed = frozenTrim(about)
    val eq = trimmed.indexOf('=')
    if (eq <= 0 || eq >= trimmed.lastIndex) return false
    val key = trimmed.substring(0, eq)
    val value = trimmed.substring(eq + 1)
    return isValidOsmTagKey(key) &&
        hasNoDisallowedControl(value) &&
        codePointCount(value) in 1..TypedLimits.TAG_VALUE_MAX &&
        frozenTrim(value).isNotEmpty()
}

internal fun isValidOsmTagKey(key: String): Boolean =
    codePointCount(key) in 1..TypedLimits.TAG_KEY_MAX &&
        !key.contains('=') &&
        key.none { isFrozenWhitespace(it) || it.code < 0x20 || it.code == 0x7F }

/**
 * Prefills `condition.about` from a place's own OSM tags ([category] `key/value` and [facts]), or
 * returns null when the place has no known tag so the form starts with nothing chosen.
 */
fun prefillConditionAbout(
    category: String?,
    facts: Map<String, String>,
): String? {
    val normCategory = category?.trim()?.replace('/', '=')?.takeIf(::isValidConditionAbout)
    if (normCategory != null && ConditionPresets.any { it.tag == normCategory }) return normCategory
    if (facts["drinking_water"] == "yes" || facts["amenity"] == "drinking_water") return "amenity=drinking_water"
    if (facts["amenity"] == "toilets") return "amenity=toilets"
    if (facts["amenity"] == "bench") return "amenity=bench"
    if (facts["amenity"] == "shelter") return "amenity=shelter"
    val highway = facts["highway"]?.let { "highway=$it" }?.takeIf(::isValidConditionAbout)
    if (highway != null) return highway
    if (normCategory != null) return normCategory
    for (key in PrimaryConditionKeys) {
        val candidate = facts[key]?.let { "$key=$it" }?.takeIf(::isValidConditionAbout)
        if (candidate != null) return candidate
    }
    return null
}

/** Human-readable title for a `condition.about` OSM `key=value` tag. */
fun conditionAboutTitle(about: String): String {
    val trimmed = frozenTrim(about)
    ConditionPresets.firstOrNull { it.tag == trimmed }?.let { return it.title }
    return when (trimmed) {
        "highway=footway" -> {
            "Footpath"
        }

        "highway=track" -> {
            "Track"
        }

        "highway=cycleway" -> {
            "Cycleway"
        }

        "highway=steps" -> {
            "Steps"
        }

        else -> {
            val value = trimmed.substringAfter('=', trimmed).replace('_', ' ').trim()
            value.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
    }
}

private val EntranceQuestion =
    FactQuestion(
        key = "wheelchair",
        title = "Entrance",
        options =
            listOf(
                FactOption("yes", "Step-free"),
                FactOption("limited", "1 step / limited"),
                FactOption("no", "Steps"),
            ),
    )

private val AccessibleToiletQuestion =
    FactQuestion(
        key = "toilets:wheelchair",
        title = "Accessible toilet",
        options =
            listOf(
                FactOption("yes", "Yes"),
                FactOption("no", "No"),
            ),
    )

private val OutdoorSeatingQuestion =
    FactQuestion(
        key = "outdoor_seating",
        title = "Outdoor seating",
        options = listOf(FactOption("yes", "Yes"), FactOption("no", "No")),
    )

private val TakeawayQuestion =
    FactQuestion(
        key = "takeaway",
        title = "Takeaway",
        options = listOf(FactOption("yes", "Yes"), FactOption("no", "No")),
    )

private val WifiQuestion =
    FactQuestion(
        key = "internet_access",
        title = "Wi-Fi",
        options = listOf(FactOption("wlan", "Wi-Fi"), FactOption("no", "No Wi-Fi")),
    )

private val DrinkingWaterQuestion =
    FactQuestion(
        key = "drinking_water",
        title = "Drinking water",
        options = listOf(FactOption("yes", "Available"), FactOption("no", "None")),
    )

private val ShelterQuestion =
    FactQuestion(
        key = "shelter",
        title = "Shelter / roof",
        options = listOf(FactOption("yes", "Yes"), FactOption("no", "No")),
    )

private val FeeQuestion =
    FactQuestion(
        key = "fee",
        title = "Entry fee",
        options = listOf(FactOption("no", "Free"), FactOption("yes", "Paid")),
    )

private val CardPaymentQuestion =
    FactQuestion(
        key = "payment:cards",
        title = "Card payment",
        options = listOf(FactOption("yes", "Cards accepted"), FactOption("no", "Cash only")),
    )

private val ToiletsQuestion =
    FactQuestion(
        key = "toilets",
        title = "Toilets",
        options = listOf(FactOption("yes", "Yes"), FactOption("no", "No")),
    )

private val FoodCategories =
    setOf("cafe", "restaurant", "bar", "pub", "fast_food", "ice_cream", "biergarten", "bakery", "food_court")

private val OutdoorCategories =
    setOf("park", "viewpoint", "camp_site", "alpine_hut", "shelter", "drinking_water", "bench", "toilets", "peak", "spring")

/** Link kinds a user can add to a place's `facts` under their OpenStreetMap tag key. */
@Serializable
enum class FactLinkKind(
    val osmKey: String,
    val title: String,
    val fieldLabel: String,
) {
    Website("website", "Website", "Website address"),
    Menu("website:menu", "Menu", "Menu link"),
    Booking("website:booking", "Booking", "Booking link"),
    Instagram("contact:instagram", "Instagram", "Instagram link or @handle"),
    Facebook("contact:facebook", "Facebook", "Facebook link or page"),
    Tripadvisor("contact:tripadvisor", "Tripadvisor", "Tripadvisor link"),
}

/** Normalizes and validates [raw] for [kind] within [TypedLimits.TAG_VALUE_MAX]; null when blank or invalid. */
fun normalizeFactLink(
    kind: FactLinkKind,
    raw: String,
): String? {
    val trimmed = frozenTrim(raw)
    if (trimmed.isEmpty()) return null
    val normalized =
        when (kind) {
            FactLinkKind.Website, FactLinkKind.Menu, FactLinkKind.Booking -> OsmDetails.webLink(trimmed)
            FactLinkKind.Instagram -> OsmDetails.instagramLink(trimmed)
            FactLinkKind.Facebook -> OsmDetails.facebookLink(trimmed)
            FactLinkKind.Tripadvisor -> OsmDetails.tripadvisorLink(trimmed)
        } ?: return null
    return normalized.takeIf { codePointCount(it) <= TypedLimits.TAG_VALUE_MAX }
}

/** Inline validation message for [raw] under [kind], or null when blank or valid. */
fun factLinkError(
    kind: FactLinkKind,
    raw: String,
): String? {
    val trimmed = frozenTrim(raw)
    if (trimmed.isEmpty()) return null
    val url =
        when (kind) {
            FactLinkKind.Website, FactLinkKind.Menu, FactLinkKind.Booking -> OsmDetails.webLink(trimmed)
            FactLinkKind.Instagram -> OsmDetails.instagramLink(trimmed)
            FactLinkKind.Facebook -> OsmDetails.facebookLink(trimmed)
            FactLinkKind.Tripadvisor -> OsmDetails.tripadvisorLink(trimmed)
        }
            ?: return when (kind) {
                FactLinkKind.Website, FactLinkKind.Menu, FactLinkKind.Booking -> "Enter a valid website address"
                FactLinkKind.Instagram -> "Enter an Instagram link or @handle"
                FactLinkKind.Facebook -> "Enter a Facebook link or page"
                FactLinkKind.Tripadvisor -> "Enter a Tripadvisor link"
            }
    if (codePointCount(url) > TypedLimits.TAG_VALUE_MAX) {
        return "Too long (max ${TypedLimits.TAG_VALUE_MAX} characters)"
    }
    return null
}

/** Safe normalized URL when [key] is an OSM link tag in `facts` and [value] parses cleanly; null otherwise. */
fun factLinkUrl(
    key: String,
    value: String,
): String? =
    when (key) {
        "website", "contact:website", "website:menu", "website:booking", "reservation:website" -> OsmDetails.webLink(value)
        "contact:instagram", "instagram" -> OsmDetails.instagramLink(value)
        "contact:facebook", "facebook" -> OsmDetails.facebookLink(value)
        "contact:tripadvisor", "tripadvisor" -> OsmDetails.tripadvisorLink(value)
        else -> null
    }

/** Human-readable link title for an OSM link [key] in `facts`; null for non-link keys. */
fun factLinkTitle(key: String): String? =
    when (key) {
        "website", "contact:website" -> "Website"
        "website:menu" -> "Menu"
        "website:booking" -> "Booking"
        "reservation:website" -> "Reserve"
        "contact:instagram", "instagram" -> "Instagram"
        "contact:facebook", "facebook" -> "Facebook"
        "contact:tripadvisor", "tripadvisor" -> "Tripadvisor"
        else -> null
    }

/** Plain-language `facts` questions tailored to the place's category and tags (raw OSM tags stay hidden). */
fun factQuestionsFor(
    category: String?,
    facts: Map<String, String> = emptyMap(),
): List<FactQuestion> {
    val sub = category?.substringAfter('/', "")?.lowercase().orEmpty()
    val prefix = category?.substringBefore('/', "")?.lowercase().orEmpty()
    val amenity = facts["amenity"]?.lowercase()
    return when {
        sub in FoodCategories || amenity in FoodCategories || prefix == "craft" -> {
            listOf(EntranceQuestion, AccessibleToiletQuestion, OutdoorSeatingQuestion, TakeawayQuestion, WifiQuestion, CardPaymentQuestion)
        }

        prefix == "highway" || prefix == "natural" || sub in OutdoorCategories || amenity in OutdoorCategories -> {
            listOf(EntranceQuestion, AccessibleToiletQuestion, DrinkingWaterQuestion, ShelterQuestion, FeeQuestion)
        }

        prefix == "shop" || prefix == "tourism" -> {
            listOf(EntranceQuestion, AccessibleToiletQuestion, CardPaymentQuestion, ToiletsQuestion, FeeQuestion)
        }

        else -> {
            listOf(EntranceQuestion, AccessibleToiletQuestion, ToiletsQuestion, FeeQuestion)
        }
    }
}

/** Plain-English summary of one `facts` tag entry (`wheelchair=yes` -> `"Step-free entrance"`). */
fun formatFactTag(
    key: String,
    value: String,
): String =
    when (key to value) {
        "wheelchair" to "yes" -> {
            "Step-free entrance"
        }

        "wheelchair" to "limited" -> {
            "Limited wheelchair access"
        }

        "wheelchair" to "no" -> {
            "Steps at the entrance"
        }

        "toilets:wheelchair" to "yes" -> {
            "Accessible toilet"
        }

        "toilets:wheelchair" to "no" -> {
            "No accessible toilet"
        }

        "outdoor_seating" to "yes" -> {
            "Outdoor seating"
        }

        "outdoor_seating" to "no" -> {
            "No outdoor seating"
        }

        "takeaway" to "yes" -> {
            "Takeaway available"
        }

        "takeaway" to "no" -> {
            "No takeaway"
        }

        "internet_access" to "wlan", "internet_access" to "yes" -> {
            "Wi-Fi available"
        }

        "internet_access" to "no" -> {
            "No Wi-Fi"
        }

        "drinking_water" to "yes" -> {
            "Drinking water available"
        }

        "drinking_water" to "no" -> {
            "No drinking water"
        }

        "shelter" to "yes" -> {
            "Has shelter"
        }

        "shelter" to "no" -> {
            "No shelter"
        }

        "fee" to "no" -> {
            "Free entry"
        }

        "fee" to "yes" -> {
            "Paid entry"
        }

        "payment:cards" to "yes" -> {
            "Cards accepted"
        }

        "payment:cards" to "no" -> {
            "Cash only"
        }

        "toilets" to "yes" -> {
            "Has toilets"
        }

        "toilets" to "no" -> {
            "No toilets"
        }

        else -> {
            val linkTitle = factLinkTitle(key)
            if (linkTitle != null) {
                val display = factLinkUrl(key, value)?.let(::webUrlDisplayText) ?: value
                "$linkTitle: $display"
            } else {
                val label = key.replace(':', ' ').replace('_', ' ').replaceFirstChar { it.titlecase() }
                val shownValue =
                    if (value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)) {
                        value
                    } else {
                        value.replace('_', ' ')
                    }
                "$label: $shownValue"
            }
        }
    }

/** Canonicalizes a pasted Wikidata entity URL (`https://www.wikidata.org/wiki/Q...`), or returns null. */
fun normalizeWikidataUrl(input: String): String? {
    val trimmed = frozenTrim(input)
    if (trimmed.isEmpty()) return null
    val rest =
        when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.drop(8)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.drop(7)
            else -> return null
        }.substringBefore('?').substringBefore('#')
    val slash = rest.indexOf('/')
    if (slash <= 0) return null
    val host = rest.substring(0, slash).lowercase()
    if (host != "wikidata.org" && host != "www.wikidata.org" && host != "m.wikidata.org") return null
    val path = rest.substring(slash + 1).removeSuffix("/")
    val qid = path.removePrefix("wiki/")
    if (qid == path) return null
    val digits = qid.removePrefix("Q").removePrefix("q")
    if (digits.isEmpty() || digits.startsWith('0') || !digits.all(Char::isDigit)) return null
    return "https://www.wikidata.org/wiki/Q$digits"
}

private val Ipv6Literal = Regex("^\\[[0-9a-fA-F:.]+]$")

/** True when [url] is a valid `http://` or `https://` URL within [TypedLimits.URI_MAX] code points. */
internal fun isValidHttpUrl(url: String): Boolean {
    val trimmed = frozenTrim(url)
    if (codePointCount(trimmed) > TypedLimits.URI_MAX) return false
    if (trimmed.any { isFrozenWhitespace(it) || it.code < 0x20 || it.code == 0x7F }) return false
    val rest =
        when {
            trimmed.startsWith("https://") -> trimmed.drop(8)
            trimmed.startsWith("http://") -> trimmed.drop(7)
            else -> return false
        }
    val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isEmpty()) return false
    val hostPort = authority.substringAfter('@')
    if (hostPort.startsWith('[')) {
        val end = hostPort.indexOf(']')
        if (end <= 1) return false
        val literal = hostPort.substring(0, end + 1)
        if (!Ipv6Literal.matches(literal)) return false
        val tail = hostPort.substring(end + 1)
        if (tail.isNotEmpty()) {
            val port = tail.takeIf { it.startsWith(':') }?.drop(1)?.toIntOrNull()
            if (port == null || port !in 1..65535) return false
        }
        return true
    }
    val colon = hostPort.lastIndexOf(':')
    val host =
        if (colon >= 0) {
            val port = hostPort.substring(colon + 1).toIntOrNull()
            if (port == null || port !in 1..65535) return false
            hostPort.substring(0, colon)
        } else {
            hostPort
        }
    return host.isNotEmpty() && !host.contains('[') && !host.contains(']')
}

/** True when [date] is a valid Gregorian `YYYY-MM-DD` date, matching `pubky-social-specs`. */
internal fun isValidEventDate(date: String): Boolean {
    val match = Regex("""^(\d{4})-(\d{2})-(\d{2})$""").matchEntire(date) ?: return false
    val year = match.groupValues[1].toInt()
    val month = match.groupValues[2].toInt()
    val day = match.groupValues[3].toInt()
    if (month !in 1..12) return false
    val maxDay =
        when (month) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
    return day in 1..maxDay
}

/** Formats half stars (`1..10`) as `"4"` or `"4.5"`. */
fun ratingNumberText(halfStars: Int): String =
    if (halfStars % 2 == 0) {
        (halfStars / 2).toString()
    } else {
        "${halfStars / 2}.5"
    }

/** Formats half stars (`1..10`) as `"1 star"`, `"3.5 stars"`, `"5 stars"`. */
fun ratingStarsText(halfStars: Int): String {
    val number = ratingNumberText(halfStars)
    return if (halfStars == 2) "1 star" else "$number stars"
}

/** [text] as the core sends it: without the whitespace around it, a blank one as none. */
internal fun optionalText(text: String): String? = frozenTrim(text).ifEmpty { null }

/** True when the draft can be posted: everything the spec requires is there, nothing over its limit. */
fun TypedDraft.canPost(): Boolean =
    when (this) {
        is TypedDraft.Paid -> {
            methods.size in TypedLimits.PAYMENT_METHODS_MIN..TypedLimits.PAYMENT_METHODS_MAX &&
                methods.distinct().size == methods.size &&
                fits(note, TypedLimits.NOTE)
        }

        is TypedDraft.Condition -> {
            isValidConditionAbout(about) && fits(note, TypedLimits.NOTE)
        }

        is TypedDraft.Hazard -> {
            (heading == null || heading in TypedLimits.HAZARD_HEADING_MIN..TypedLimits.HAZARD_HEADING_MAX) &&
                fits(note, TypedLimits.NOTE) &&
                (type != HazardKind.Other || !frozenTrim(note ?: "").isEmpty())
        }

        is TypedDraft.Rating -> {
            rating in TypedLimits.RATING_MIN_HALF_STARS..TypedLimits.RATING_MAX_HALF_STARS &&
                fits(text, TypedLimits.RATING_TEXT)
        }

        is TypedDraft.Facts -> {
            tags.size in TypedLimits.FACTS_TAGS_MIN..TypedLimits.FACTS_TAGS_MAX &&
                tags.all { (k, v) ->
                    isValidOsmTagKey(k) &&
                        hasNoDisallowedControl(v) &&
                        codePointCount(frozenTrim(v)) in 1..TypedLimits.TAG_VALUE_MAX &&
                        frozenTrim(v).isNotEmpty()
                } &&
                fits(note, TypedLimits.NOTE)
        }

        is TypedDraft.Found -> {
            hasNoDisallowedControl(scientificName) &&
                codePointCount(frozenTrim(scientificName)) in 1..TypedLimits.NAME &&
                fits(vernacularName, TypedLimits.NAME) &&
                (count == null || count in 1..TypedLimits.COUNT_MAX) &&
                (eventDate == null || isValidEventDate(frozenTrim(eventDate))) &&
                (embed == null || normalizeWikidataUrl(embed) != null || isValidHttpUrl(embed)) &&
                fits(note, TypedLimits.NOTE)
        }
    }

private fun fits(
    text: String?,
    max: Int,
): Boolean = text == null || (hasNoDisallowedControl(text) && codePointCount(frozenTrim(text)) <= max)

/** The draft as sent: its texts trimmed, a blank one as none. */
fun TypedDraft.trimmed(): TypedDraft =
    when (this) {
        is TypedDraft.Paid -> {
            copy(methods = methods.distinct(), note = note?.let(::optionalText))
        }

        is TypedDraft.Condition -> {
            copy(about = frozenTrim(about), note = note?.let(::optionalText))
        }

        is TypedDraft.Hazard -> {
            copy(note = note?.let(::optionalText))
        }

        is TypedDraft.Rating -> {
            copy(text = text?.let(::optionalText))
        }

        is TypedDraft.Facts -> {
            copy(
                tags = tags.entries.associate { (k, v) -> k to frozenTrim(v) }.filterValues { it.isNotEmpty() },
                note = note?.let(::optionalText),
            )
        }

        is TypedDraft.Found -> {
            val cleanEmbed = embed?.let(::optionalText)?.let { normalizeWikidataUrl(it) ?: it }
            copy(
                scientificName = frozenTrim(scientificName),
                vernacularName = vernacularName?.let(::optionalText),
                eventDate = eventDate?.let(::optionalText),
                embed = cleanEmbed,
                note = note?.let(::optionalText),
            )
        }
    }

/** One line saying what a typed post says, for the user's own rows and messages. */
fun TypedDraft.summary(): String =
    when (this) {
        is TypedDraft.Paid -> {
            val howText = methods.joinToString(", ") { it.title }
            val head = if (accepted) "Paid with $howText" else "Bitcoin refused ($howText)"
            listOfNotNull(head, note).joinToString(" · ")
        }

        is TypedDraft.Condition -> {
            "${conditionAboutTitle(about)}: ${state.title.lowercase()}" + (note?.let { " · $it" } ?: "")
        }

        is TypedDraft.Hazard -> {
            listOfNotNull(type.title, heading?.let { "$it°" }, note).joinToString(" · ")
        }

        is TypedDraft.Rating -> {
            "★ ${ratingNumberText(rating)}" + (text?.let { " · $it" } ?: "")
        }

        is TypedDraft.Facts -> {
            (tags.entries.map { (k, v) -> formatFactTag(k, v) } + listOfNotNull(note)).joinToString(" · ")
        }

        is TypedDraft.Found -> {
            listOfNotNull(
                vernacularName?.let { "$it ($scientificName)" } ?: scientificName,
                count?.toString(),
                note,
            ).joinToString(" · ")
        }
    }

val PaidHow.title: String
    get() =
        when (this) {
            PaidHow.Lightning -> "Lightning"
            PaidHow.LightningContactless -> "Lightning contactless"
            PaidHow.Onchain -> "On-chain"
        }

val ConditionIs.title: String
    get() =
        when (this) {
            ConditionIs.Ok -> "OK"
            ConditionIs.Closed -> "Closed"
            ConditionIs.Dirty -> "Dirty"
            ConditionIs.Broken -> "Broken"
            ConditionIs.Dry -> "Dry"
            ConditionIs.Blocked -> "Blocked"
            ConditionIs.Muddy -> "Muddy"
            ConditionIs.Icy -> "Icy"
            ConditionIs.Snow -> "Snow"
        }

val TypedKind.title: String
    get() =
        when (this) {
            TypedKind.Paid -> "Paid here"
            TypedKind.Condition -> "Condition"
            TypedKind.Hazard -> "Hazard"
            TypedKind.Rating -> "Rating"
            TypedKind.Facts -> "Facts"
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
