package to.pubky.maps.place

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.osm.primaryPoiTag
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.search.EventTime
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.eventTimeText
import to.pubky.maps.search.isEventType
import to.pubky.maps.search.schemaTypeLabel
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.factsLine
import kotlin.time.Instant

// What the place page says, as plain functions of its state, so the wording is tested without
// Compose. Times are in the phone's time zone and the 24-hour clock, as OpenStreetMap writes hours.

/**
 * What the place is, in words: OSM's category, else the card's schema.org type, else what the opener knew.
 * For street-level transit stops and platforms, `tram`, `bus`, `trolleybus`, `subway`, `train` and
 * `ferry` = `yes` tags (and, when missing or single-mode mismatched, the loaded [departures]) name the
 * vehicles served ("Tram and bus stop") without altering rail/bus/ferry stations.
 */
fun PlacePageState.categoryText(departures: DeparturesState? = null): String? {
    val osm =
        card?.category?.let { category ->
            val key = category.substringBefore('/', "")
            val value = category.substringAfter('/', "")
            categoryOf(key.ifEmpty { null }, value.ifEmpty { null }, photonType = null)
        }
    val createdCategory =
        localCreatedOsmPlace?.let { created ->
            primaryPoiTag(osmFacts ?: created.tags)
                ?.let { (k, v) -> categoryOf(k, v, photonType = null) }
        }
    val base = osm ?: card?.type?.let(::schemaTypeLabel) ?: createdCategory ?: place.category
    return stopCategoryText(base, departures) ?: base
}

/**
 * OpenStreetMap tags known for this page: when the Pinakes card carries its own vehicle tags they
 * win; otherwise kept offline vehicle tags, kept details, and search-carried tags are merged with
 * the card's own facts winning per key.
 */
internal fun PlacePageState.transitFacts(): Map<String, String> {
    val cardFacts = card?.facts
    if (stopVehiclesFromFacts(cardFacts).isNotEmpty()) return cardFacts.orEmpty()
    return buildMap {
        putAll(keptTransitFacts)
        keptDetails?.facts?.let(::putAll)
        putAll(place.facts)
        cardFacts?.let(::putAll)
    }
}

/**
 * Returns the vehicle-specific label (`"Tram stop"`, `"Tram and bus stop"`, ...) when [baseCategory]
 * is a street-level stop or platform and [facts] carry OSM transit vehicle tags, or null otherwise.
 */
internal fun stopCategoryLabel(
    baseCategory: String?,
    facts: Map<String, String>?,
): String? {
    if (baseCategory !in STOP_CATEGORY_BASES) return null
    val osmModes = stopVehiclesFromFacts(facts)
    if (osmModes.isEmpty()) return null
    return formatStopVehicles(osmModes)
}

private val GENERIC_UNSPECIFIED_STOP_LABELS = setOf("Stop", "Platform", "Stop position", "Pole")
private val STOP_VEHICLE_BY_LABEL: Map<String, StopVehicle> by lazy { StopVehicle.entries.associateBy { it.label.lowercase() } }

private fun stopVehiclesFromLabel(label: String): List<StopVehicle>? {
    if (!label.endsWith(" stop")) return null
    val parts = label.removeSuffix(" stop").split(", ", " and ")
    if (parts.isEmpty()) return null
    return parts.map { STOP_VEHICLE_BY_LABEL[it.trim().lowercase()] ?: return null }
}

/**
 * True when [current] is a street-level stop summary (`"Bus stop"`, `"Platform · ..."`) and
 * [incoming] refines it to a specific vehicle stop label (`"Tram stop"`, `"Tram and bus stop"`, ...)
 * without dropping an existing address suffix or downgrading `"Tram stop"` back to `"Bus stop"`.
 */
internal fun isRefinedStopSummary(
    current: String,
    incoming: String,
): Boolean {
    val currentKind = current.substringBefore(" · ").trim()
    val incomingKind = incoming.substringBefore(" · ").trim()
    if (incomingKind.equals(currentKind, ignoreCase = true)) return false
    val incomingVehicles = stopVehiclesFromLabel(incomingKind) ?: return false
    val refines =
        when {
            currentKind in GENERIC_UNSPECIFIED_STOP_LABELS -> {
                true
            }

            currentKind == "Bus stop" -> {
                incomingVehicles != listOf(StopVehicle.Bus)
            }

            else -> {
                val currentVehicles = stopVehiclesFromLabel(currentKind)
                currentVehicles != null &&
                    incomingVehicles.size > currentVehicles.size &&
                    currentVehicles.all { it in incomingVehicles }
            }
        }
    if (!refines) return false
    val currentRest = if (" · " in current) current.substringAfter(" · ").trim().ifEmpty { null } else null
    val incomingRest = if (" · " in incoming) incoming.substringAfter(" · ").trim().ifEmpty { null } else null
    return currentRest == null || currentRest == incomingRest
}

private val STOP_CATEGORY_BASES = setOf("Bus stop", "Tram stop", "Stop", "Platform", "Stop position", "Pole")

private fun PlacePageState.stopCategoryText(
    base: String?,
    departures: DeparturesState?,
): String? {
    if (place.source == PlaceSource.Coordinates || base !in STOP_CATEGORY_BASES) return null
    val osmModes = stopVehiclesFromFacts(transitFacts())
    val depModes = departureVehicles(departures)
    val chosen =
        when {
            osmModes.size >= 2 -> {
                val extra = depModes.filterNot { dep -> osmModes.any { osm -> dep.matches(osm) } }
                if (extra.isEmpty()) osmModes else (osmModes + extra).distinct().sortedBy { it.ordinal }
            }

            osmModes.size == 1 -> {
                val osmMode = osmModes.single()
                if (depModes.isNotEmpty() && depModes.any { !it.matches(osmMode) }) depModes else osmModes
            }

            depModes.isNotEmpty() -> {
                depModes
            }

            else -> {
                return null
            }
        }
    return formatStopVehicles(chosen)
}

private fun PlacePageState.departureVehicles(departures: DeparturesState?): List<StopVehicle> {
    if (departures?.board == null) return emptyList()
    val point = place.point?.takeIf { place.pinned } ?: card?.point
    if (point == null || departures.stop.point != point) return emptyList()
    return departures.modes
        .mapNotNull(::stopVehicleOf)
        .distinct()
        .sortedBy { it.ordinal }
}

private fun stopVehicleOf(mode: TransitLegMode?): StopVehicle? =
    when (mode) {
        TransitLegMode.Tram -> StopVehicle.Tram
        TransitLegMode.Bus -> StopVehicle.Bus
        TransitLegMode.Subway -> StopVehicle.Subway
        TransitLegMode.Rail, TransitLegMode.HighSpeedRail, TransitLegMode.RegionalRail -> StopVehicle.Train
        TransitLegMode.Ferry -> StopVehicle.Ferry
        TransitLegMode.CableCar -> StopVehicle.CableCar
        TransitLegMode.Walk, TransitLegMode.Other, null -> null
    }

internal fun formatStopVehicles(vehicles: List<StopVehicle>): String {
    val words =
        vehicles.mapIndexed { index, vehicle ->
            if (index == 0) vehicle.label.replaceFirstChar { it.uppercaseChar() } else vehicle.label
        }
    return when (words.size) {
        0 -> ""
        1 -> "${words[0]} stop"
        2 -> "${words[0]} and ${words[1]} stop"
        else -> "${words.dropLast(1).joinToString(", ")} and ${words.last()} stop"
    }
}

/**
 * The page's proper name for display and saved write targets (`WriteTarget.name`): checks a named
 * local OpenStreetMap creation, then `card?.name ?: place.name` with bare house numbers resolved on
 * addresses and buildings; returns null when the place has no proper name (never falls back to
 * [categoryText] or coordinates).
 */
internal fun PlacePageState.resolvedPlaceName(): String? {
    val created = localCreatedOsmPlace
    if (card?.name == null && place.source == PlaceSource.Coordinates && created != null) {
        val createdName =
            osmFacts?.get("name")?.trim()?.ifEmpty { null }
                ?: created.tags["name"]?.trim()?.ifEmpty { null }
        if (createdName != null) return createdName
    }
    val facts = transitFacts()
    val resolvedCategory = card?.category ?: place.category
    val cardOrPlaceName = card?.name ?: place.name
    if (cardOrPlaceName != null) {
        val resolved =
            resolveAddressPlaceName(
                name = cardOrPlaceName,
                address = streetAddress,
                facts = facts,
                category = resolvedCategory,
                schemaType = card?.type,
            )
        if (resolved != null && !isBareHouseNumber(resolved)) return resolved
        if (card != null &&
            isBareHouseNumber(cardOrPlaceName) &&
            isAddressOrBuildingPlace(facts = facts, category = resolvedCategory, schemaType = card.type) &&
            facts["addr:housenumber"]?.trim()?.takeIf { it.isNotEmpty() }?.equals(cardOrPlaceName.trim(), ignoreCase = true) != false &&
            !isBareHouseNumber(place.title) &&
            (place.name != null || place.query != null)
        ) {
            return place.title
        }
        return resolved ?: cardOrPlaceName
    }
    return null
}

/** The page's title: the card's name, else what the place was opened as, replacing a bare house number on an address/building with `"Street <number>"` when known. */
val PlacePageState.title: String
    get() =
        resolvedPlaceName()
            ?: if (card?.name == null && place.source == PlaceSource.Coordinates && localCreatedOsmPlace != null) {
                categoryText() ?: place.title
            } else {
                place.title
            }

/**
 * The GPX file's description to show when neither Wikipedia nor the card brings text of its own:
 * a plain waypoint (`osm == null`) keeps its `<desc>` / `<cmt>`; a waypoint linked to an
 * OpenStreetMap place drops a shared Collection's repeated row summary once the loaded [card] answers
 * and every `" · "`-separated part of the single-line summary already appears in the header.
 */
internal fun PlacePageState.fileDescription(departures: DeparturesState? = null): String? {
    val raw = place.description?.trim()?.ifEmpty { null } ?: return null
    if (place.osm == null || card == null) return raw
    return raw.takeUnless { isRepeatedWaypointSummary(it, departures) }
}

private fun PlacePageState.isRepeatedWaypointSummary(
    raw: String,
    departures: DeparturesState?,
): Boolean {
    if ('\n' in raw || '\r' in raw) return false
    val parts = raw.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return true
    val headerCategory = categoryText(departures)?.trim()?.ifEmpty { null }
    val headerSegments =
        address
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
    return parts.all { part ->
        partMatchesCategory(part, headerCategory) ||
            partMatchesAddress(part, headerSegments) ||
            title.equals(part, ignoreCase = true)
    }
}

private fun partMatchesCategory(
    part: String,
    headerCategory: String?,
): Boolean {
    if (headerCategory == null) return false
    if (headerCategory.equals(part, ignoreCase = true)) return true
    return isStopCategoryLabel(headerCategory) && isStopCategoryLabel(part)
}

private fun isStopCategoryLabel(label: String): Boolean = label in STOP_CATEGORY_BASES || stopVehiclesFromLabel(label) != null

private fun partMatchesAddress(
    part: String,
    headerSegments: List<String>,
): Boolean {
    if (headerSegments.isEmpty()) return false
    val partSegments = part.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (partSegments.isEmpty()) return false
    if (partSegments.all { seg -> headerSegments.any { it.equals(seg, ignoreCase = true) } }) return true
    // Offline summaries carry "District, Town" (e.g. "Hottingen, Zürich"); match its town against "8001 Zürich".
    if (partSegments.size >= 2) {
        val town = partSegments.last()
        return town.length >= 3 && headerSegments.any { it.equals(town, ignoreCase = true) || it.endsWith(" $town", ignoreCase = true) }
    }
    return false
}

/**
 * The address line: the opener's (Photon's is the most complete), else the card's, else an event's
 * venue as its page names it, else the district and town the offline map gave the place (with its
 * search result, else for its point).
 */
val PlacePageState.address: String? get() = streetAddress ?: card?.event?.venue ?: place.locality ?: locality

/** How the header line tells an event's time: as an open place's hours, a closed one's, or plainly. */
enum class EventTone {
    /** Under way. */
    Now,

    /** Over, cancelled or put off: it will not take place as its time says. */
    Off,
    Plain,
}

/** The part of the header line that says when an event is ([eventLine]). */
data class EventLine(
    val text: String,
    val tone: EventTone,
)

/**
 * When the page's event is and whether it still takes place, in [zone]: its time as its search row
 * says it ([eventTimeText]: "Tomorrow, 19:00–22:00", "Now, until 22:00", "Now" without an end,
 * "Ended"); "Cancelled · Wed 6 Jan, 19:00–22:00" (just "Cancelled" once its time has begun),
 * "Postponed" (its times are the old ones, so none is shown), "Online · Tomorrow, 19:00" for one
 * moved online.
 */
fun eventLine(
    event: CardEvent,
    now: Instant,
    zone: TimeZone,
): EventLine {
    val time =
        EventTime(
            start = Instant.fromEpochMilliseconds(event.startMillis),
            end = event.endMillis?.let(Instant::fromEpochMilliseconds),
            site = null,
            allDay = event.allDay,
        )
    val text = eventTimeText(time, now, zone)
    val over = time.overAt(now, zone)
    val tone =
        when {
            over -> EventTone.Off
            time.startedAt(now, zone) -> EventTone.Now
            else -> EventTone.Plain
        }
    return when (event.status) {
        // Under way or over, its time is no use: "Cancelled · Now, until 22:00" would say it is on.
        EventStatus.Cancelled -> EventLine(if (tone == EventTone.Plain) factsLine("Cancelled", text) else "Cancelled", EventTone.Off)

        EventStatus.Postponed -> EventLine("Postponed", EventTone.Off)

        EventStatus.MovedOnline -> EventLine(if (over) text else factsLine("Online", text), tone)

        EventStatus.Scheduled -> EventLine(text, tone)
    }
}

/**
 * The event timing shown in the header: the loaded card's event once the card arrived (null when the
 * card is a place, not an event), else the search row's event while loading or when the card failed.
 */
val PlacePageState.event: CardEvent? get() = if (card != null) card.event else place.event

/**
 * Whether [place] / [card] represents an event: the loaded [card] is an event, or [card] is still
 * absent while [place] came from a search event row.
 */
internal fun isEventPlace(
    place: PlaceRef,
    card: PlaceCardInfo?,
): Boolean = (card == null && place.event != null) || card?.event != null || isEventType(card?.type, card?.typePath.orEmpty())

/**
 * The zone the page's event tells its times in: its card's, else the place's own clock
 * ([placeTimeZone]), else [phoneZone].
 */
fun CardEvent.zoneOf(
    point: GeoPoint?,
    phoneZone: TimeZone,
): TimeZone = eventTimeZone(zone, point, phoneZone)

/** The postal address alone, which a long press on the line copies: not the district and town. */
val PlacePageState.streetAddress: String? get() = place.address ?: card?.address

/**
 * What and where the place is, "Café · Napfgasse 4, 8001 Zürich" as a search result says it: kept
 * with a save for the line under its name on the Saved page. Null while the card loads or, with no
 * address yet, the offline areas' district and town (either may say more, and a full summary kept
 * stays: [summaryPartial]), and when the page knows neither.
 */
val PlacePageState.summary: String?
    get() = summary(departures = null)

/**
 * What and where the place is, `"Café · Napfgasse 4, 8001 Zürich"` or `"Tram stop · Dam, Amsterdam"`
 * (using [departures] when loaded so a stop's saved summary matches its page): null while the
 * card loads or, with no address yet, the offline areas' district and town, and when neither is
 * known.
 */
fun PlacePageState.summary(departures: DeparturesState? = null): String? =
    if (cardLoading || (localityLoading && address == null)) {
        null
    } else {
        listOfNotNull(categoryText(departures), address).joinToString(" · ").ifEmpty { null }
    }

/**
 * Whether [summary] was taken while Pinakes could not be reached, with no card kept for the place and
 * no address of its own (a search result's is as good as the card's): the line of a page Pinakes
 * answered replaces it, so a place saved offline or with Synonym's Pinakes blocked gets its address
 * once its page is opened online.
 */
val PlacePageState.summaryPartial: Boolean get() = card == null && PlacePart.Card in failed && place.address == null

/**
 * The line under what the place is: its address (else its district and town) and the app a link came
 * from ("From a Google Maps link"). Once the card is in (or has failed), never the coordinates: the
 * page lists them under Details, where a tap copies them. While the card loads, Details waits for it,
 * so the line holds the coordinates of a place with no address yet (unless the title is them), as the
 * place card does: a place tapped on the map has no address until its card brings one, and the line
 * that then shows it was already there, so the address does not change the header's height (and the
 * sheet's lowest stop). A card with no address takes the coordinates off the line.
 */
fun PlacePageState.detailText(provider: LinkProvider?): String? {
    val where = if (cardLoading) place.copy(address = address).detailLine() else address
    return listOfNotNull(where, provider?.let { "From ${it.withArticle} link" })
        .joinToString(FACT_SEPARATOR)
        .ifEmpty { null }
}

/**
 * Whether the header holds the opening-hours line while the card loads: the card of an OpenStreetMap
 * element may bring its hours, and a line that appeared only then would raise the sheet's lowest stop
 * under the finger reaching for an action. Not when the hours are already shown (the offline areas
 * keep them), nor for a public transport stop (its departures say when it is served), nor for a town,
 * district, street, address, building or natural feature found by search (OSM gives them no hours),
 * nor for a place with no OSM element (a link's point, a Pubky place), whose card seldom has hours; a
 * dropped pin asks for no card. A card with no hours takes the line away, so that header gets one
 * line shorter.
 */
val PlacePageState.holdsHoursLine: Boolean
    get() =
        cardLoading && place.event == null && place.osm != null && osm?.openingHours == null && !hasNoHours(place) &&
            !isTransitStop(cardCategory = null, cardTypes = emptyList(), category = place.category)

/**
 * Whether [place] is a kind OSM gives no opening hours: an area, a street, an address, a building or
 * a natural feature ([NO_HOURS_CATEGORIES]), or a Photon answer with no category, which [categoryOf]
 * gives only an administrative boundary (a municipality, a district, a canton).
 */
private fun hasNoHours(place: PlaceRef): Boolean =
    place.category in NO_HOURS_CATEGORIES || (place.source == PlaceSource.Photon && place.category == null)

/**
 * What search and the map call a place that has no opening hours, in [categoryOf]'s words: the
 * `place=*` areas (from a country to a hamlet, a square or a house address), a street, a building
 * where an address search finds it (`building=yes`, `apartments`, `house`, ...), a natural feature
 * (`natural=*` peaks, lakes, woods, ..., also the offline map's peak and water labels; `waterway=*`
 * rivers, streams, waterfalls; a mountain pass, a forest; Pinakes' landforms and bodies of water),
 * and the area Pinakes names a boundary Photon gave no category. A cave entrance and a hot spring are
 * left out: a show cave and a thermal bath keep hours.
 */
private val NO_HOURS_CATEGORIES: Set<String> =
    (
        (
            "continent country state region province district county subdistrict municipality city borough suburb " +
                "quarter neighbourhood city_block plot town village hamlet isolated_dwelling farm allotments square " +
                "locality island islet archipelago house"
        ).split(' ').mapNotNull { categoryOf("place", it, photonType = null) } +
            (
                "yes apartments residential house detached semidetached_house terrace bungalow dormitory cabin hut " +
                    "garage garages shed commercial industrial construction"
            ).split(' ').mapNotNull { categoryOf("building", it, photonType = "house") } +
            (
                "peak volcano hill mountain_range ridge arete saddle cliff rock stone scree valley glacier bay cape " +
                    "strait beach sand coastline water lake sea ocean river wood tree tree_row scrub heath grassland " +
                    "wetland spring bare_rock peninsula plateau gorge dune reef shoal fell"
            ).split(' ').mapNotNull { categoryOf("natural", it, photonType = null) } +
            "river stream brook canal waterfall rapids dam weir"
                .split(' ')
                .mapNotNull { categoryOf("waterway", it, photonType = null) } +
            (
                "AdministrativeArea Landform Mountain BodyOfWater LakeBodyOfWater RiverBodyOfWater SeaBodyOfWater " +
                    "OceanBodyOfWater Pond Reservoir"
            ).split(' ').mapNotNull(::schemaTypeLabel) +
            listOfNotNull(
                categoryOf("highway", "residential", photonType = "street"),
                categoryOf("mountain_pass", "yes", photonType = null),
                categoryOf("landuse", "forest", photonType = null),
            ) +
            SacScale.entries.map { it.title }
    ).toSet()

/**
 * The place's coordinates as the Details section shows and copies them ("47.37786, 8.54032"); null when
 * the page has no point that is the place (a map view, a search near a point).
 */
val PlacePageState.coordinatesText: String?
    get() = place.point?.takeIf { place.pinned }?.let { "${formatCoordinate(it.lat)}, ${formatCoordinate(it.lon)}" }

/** "Open · Closes 18:00", "Closed · Opens Thu 10:00", or null when the hours are not known. */
fun openingLine(
    status: OpeningStatus,
    now: LocalDateTime,
): OpeningLine? =
    when (status) {
        is OpeningStatus.Open -> {
            OpeningLine(open = true, text = status.closesAt?.let { "Open · Closes ${whenText(it, now)}" } ?: "Open 24 hours")
        }

        is OpeningStatus.Closed -> {
            OpeningLine(open = false, text = status.opensAt?.let { "Closed · Opens ${whenText(it, now)}" } ?: "Closed")
        }

        OpeningStatus.Unknown -> {
            null
        }
    }

data class OpeningLine(
    val open: Boolean,
    val text: String,
)

/** "18:00" today, "Thu 10:00" on another day. */
private fun whenText(
    at: LocalDateTime,
    now: LocalDateTime,
): String {
    val time = clock(at.hour * 60 + at.minute)
    return when (at.date) {
        now.date -> time
        else -> "${weekdayShort(at.date)} $time"
    }
}

/** One row of the week's hours: "Wednesday", "10:00–18:00" or "Closed". */
data class HoursRow(
    val day: String,
    val hours: String,
    val today: Boolean,
)

/** The next seven days' hours from [today], or null when they cannot be worked out. */
fun weekRows(
    schedule: OpeningSchedule,
    today: LocalDate,
): List<HoursRow>? =
    (0 until 7).map { offset ->
        val date = today.plus(DatePeriod(days = offset))
        val spans = schedule.openSpans(date) ?: return null
        HoursRow(
            day = weekdayLong(date),
            hours =
                when {
                    spans.isEmpty() -> "Closed"
                    spans.singleOrNull()?.let { it.start == 0 && it.end >= DAY } == true -> "Open 24 hours"
                    else -> spans.joinToString(", ") { "${clock(it.start)}–${clock(it.end)}" }
                },
            today = offset == 0,
        )
    }

/** "09:30", "02:00" for 26:00 (past midnight). */
internal fun clock(minutes: Int): String {
    val m = minutes % DAY
    return "${(m / 60).toString().padStart(2, '0')}:${(m % 60).toString().padStart(2, '0')}"
}

private const val DAY = 24 * 60

private val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

private fun weekdayLong(date: LocalDate) = WEEKDAYS[date.dayOfWeek.ordinal]

internal fun weekdayShort(date: LocalDate) = weekdayLong(date).take(3)

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "just now", "5 min ago", "3 h ago", "2 days ago", then the date ("12 Nov 2026"). */
fun ageText(
    nowMillis: Long,
    thenMillis: Long,
    thenDate: LocalDate,
): String {
    val minutes = (nowMillis - thenMillis) / 60_000
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> "${minutes / 60} h ago"
        minutes < 7 * 24 * 60 -> (minutes / (24 * 60)).let { if (it == 1L) "yesterday" else "$it days ago" }
        else -> dateText(thenDate)
    }
}

/** "25 Nov 2026". */
fun dateText(date: LocalDate): String = "${date.day} ${MONTHS[date.month.ordinal]} ${date.year}"

/** "25 Nov, 09:12". */
fun savedText(at: LocalDateTime): String = "${at.date.day} ${MONTHS[at.date.month.ordinal]}, ${clock(at.hour * 60 + at.minute)}"

/**
 * The "Also on" links worth a row: one Wikipedia (the phone's language, else English, left out
 * when [hasWikipedia] is already shown in About), one Wikivoyage (left out when [hasWikivoyage] is
 * already shown in Travel guide), every other service once, not the link the page is about, not
 * services handled in "Look it up on" ([excludedSites]), and not Wikidata's "Official website" when
 * the details already have a website row ([hasWebsite]).
 */
fun alsoOnShown(
    links: List<AlsoOnLink>,
    pageUri: String,
    language: String,
    hasWebsite: Boolean = false,
    hasWikipedia: Boolean = false,
    hasWikivoyage: Boolean = false,
    excludedSites: Set<LookUpSite> = emptySet(),
): List<AlsoOnLink> {
    val safeLinks =
        links
            // Only web pages: a link from card data must never open another app's scheme.
            .mapNotNull { link -> httpLink(link.uri)?.let { link.copy(uri = it) } }
            .filter {
                it.uri != pageUri &&
                    !(hasWebsite && it.site == "Official website") &&
                    (excludedSites.isEmpty() || lookUpSiteOf(it) !in excludedSites)
            }
    val others =
        safeLinks.filterNot {
            it.site.startsWith(WikiSite.Wikipedia.alsoOnPrefix) ||
                it.site.startsWith(WikiSite.Wikivoyage.alsoOnPrefix)
        }
    val wikipedia = if (hasWikipedia) null else alsoOnWikiLink(safeLinks, language, WikiSite.Wikipedia)
    val wikivoyage = if (hasWikivoyage) null else alsoOnWikiLink(safeLinks, language, WikiSite.Wikivoyage)
    return (others + listOfNotNull(wikipedia, wikivoyage)).distinctBy { it.site }
}

/**
 * [value] when it is an `http://` or `https://` address (scheme lowercased) with a non-empty host
 * (no spaces, control characters, userinfo `@`, or invalid port), else null. Links that come from
 * card data (people's references, Wikidata, credits, event organisers) and OSM details open only as
 * web pages, never as `intent:`, `javascript:`, `file:`, `pubkyauth:` or any other scheme another
 * app could take.
 */
fun httpLink(value: String?): String? {
    val trimmed = value?.trim() ?: return null
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
    val scheme = trimmed.substringBefore("://", "").lowercase()
    if (scheme != "https" && scheme != "http") return null
    val rest = trimmed.drop(scheme.length + 3)
    val authority =
        rest
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
    // Browsers read a backslash as a slash, so what follows it is not the host that opens.
    if (authority.isEmpty() || '@' in authority || '\\' in authority) return null
    val hostValid =
        if (authority.startsWith('[')) {
            val close = authority.indexOf(']')
            close > 1 &&
                ipv6Host.matches(authority.substring(0, close + 1)) &&
                (close == authority.lastIndex || validHttpPort(authority.substring(close + 1)))
        } else {
            val colon = authority.indexOf(':')
            if (colon < 0) {
                true
            } else {
                colon > 0 && validHttpPort(authority.substring(colon))
            }
        }
    return if (hostValid) "$scheme://$rest" else null
}

private val ipv6Host = Regex("^\\[[0-9a-fA-F:.]+]$")
private const val MAX_HTTP_PORT = 65535

private fun validHttpPort(colonAndPort: String): Boolean {
    if (!colonAndPort.startsWith(':')) return false
    val digits = colonAndPort.drop(1)
    val port = digits.takeIf { it.isNotEmpty() && it.length <= 5 && it.all { digit -> digit in '0'..'9' } }?.toIntOrNull()
    return port != null && port in 1..MAX_HTTP_PORT
}

/** Where a credit opens: its licence, else its source, as a web page; null when it has neither. */
val PlaceCredit.link: String? get() = httpLink(licenseUrl) ?: httpLink(sourceUrl)

/** A web address without its scheme or trailing slash, as shown on the Details website and organiser rows. */
internal fun webUrlDisplayText(url: String): String {
    val withoutScheme =
        when {
            url.startsWith("https://", ignoreCase = true) -> url.drop(8)
            url.startsWith("http://", ignoreCase = true) -> url.drop(7)
            else -> url
        }
    return withoutScheme.trimEnd('/')
}

/**
 * How an event's organiser is shown in Details ("Organised by Bitcoin Switzerland"); uses the stripped
 * web address when the card gives only a valid web link, or null when both name and link are blank.
 */
internal fun organizerText(organizer: EventOrganizer): String? {
    val name = organizer.name?.trim()?.ifEmpty { null }
    val urlLabel = httpLink(organizer.url)?.let(::webUrlDisplayText)?.ifEmpty { null }
    val label = name ?: urlLabel ?: return null
    return "Organised by $label"
}

/** What TalkBack says a tap on a credit does, after [link]: the licence, else the source; null when it opens nothing. */
val PlaceCredit.linkLabel: String?
    get() =
        when {
            httpLink(licenseUrl) != null -> "Open the licence"
            httpLink(sourceUrl) != null -> "Open the source"
            else -> null
        }

/** "CC-BY-SA-4.0" as "CC BY-SA 4.0"; other licence ids as they are. */
fun licenceText(license: String): String =
    if (license.startsWith("CC-")) {
        "CC " + license.removePrefix("CC-").replace(Regex("-(\\d)"), " $1")
    } else {
        license.replace('-', ' ')
    }

/** "Photo: Ilya Hirschberg · CC BY-SA 4.0 · Wikimedia Commons". */
fun creditText(
    what: String,
    credit: PlaceCredit,
): String =
    listOfNotNull(
        "$what: " + (credit.author ?: providerName(credit.provider)),
        credit.license?.let(::licenceText),
        providerName(credit.provider).takeIf { credit.author != null },
    ).joinToString(FACT_SEPARATOR)

private fun providerName(provider: String): String =
    when (provider) {
        "wikimedia_commons" -> "Wikimedia Commons"
        "wikipedia" -> "Wikipedia"
        "wikidata" -> "Wikidata"
        else -> provider.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
    }

/**
 * The address, else the district and town, else the coordinates of a pinned place unless the title
 * already is them (a view or a search has none).
 */
internal fun PlaceRef.detailLine(): String? {
    (address ?: locality)?.let { return it }
    if (!pinned) return null
    val point = point ?: return null
    val coordinates = "${formatCoordinate(point.lat)}, ${formatCoordinate(point.lon)}"
    return coordinates.takeIf { it != title }
}

/** The provider's name as people know it. */
val LinkProvider.title: String
    get() =
        when (this) {
            // geo: links come from any map app.
            LinkProvider.Geo -> "map"

            LinkProvider.Google -> "Google Maps"

            LinkProvider.Apple -> "Apple Maps"

            LinkProvider.Waze -> "Waze"

            LinkProvider.OpenStreetMap -> "OpenStreetMap"

            LinkProvider.OsmAnd -> "OsmAnd"

            LinkProvider.OrganicMaps -> "Organic Maps"

            LinkProvider.CoMaps -> "CoMaps"

            LinkProvider.Here -> "HERE WeGo"
        }

/** "a Google Maps", "an OsmAnd". */
internal val LinkProvider.withArticle: String
    get() = if (title.first().lowercaseChar() in "aeiou") "an $title" else "a $title"

/** Who used a single [PlaceTag] chip: whether the signed-in user did, listed others (followed first), and unlisted count. */
internal data class TagChipPeople(
    val includeViewer: Boolean,
    val others: List<String>,
    val unlisted: Int,
)

/** Who tagged [tag], or null when nobody is known for it (e.g. a tag without a taggers list). */
internal fun tagChipPeople(
    tag: PlaceTag,
    people: Map<String, PlacePerson>,
    viewer: String?,
): TagChipPeople? {
    val others =
        tag.taggers
            .asSequence()
            .distinct()
            .filter { it != viewer }
            .sortedByDescending { people[it]?.followed == true }
            .toList()
    val includeViewer = tag.mine
    val shown = others.size + if (includeViewer) 1 else 0
    if (shown == 0) return null
    val unlisted = (tag.count - shown).coerceAtLeast(0)
    return TagChipPeople(includeViewer, others, unlisted)
}
