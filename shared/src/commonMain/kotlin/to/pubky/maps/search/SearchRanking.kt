package to.pubky.maps.search

import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.LoadedFuelCountry
import to.pubky.maps.fuel.OsmFuelCandidate
import to.pubky.maps.fuel.availableFuelGrades
import to.pubky.maps.fuel.cheapestEuroPriceForSort
import to.pubky.maps.fuel.countryWidePricesAt
import to.pubky.maps.fuel.matchFuelStations
import to.pubky.maps.fuel.preferredFuelGradeForQuery
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.ChargerStatusIndex
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.IGNORED_DETAIL_VALUES
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.OsmChargerCandidate
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.OvernightRowSummary
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.SEASON_ALL_YEAR_VALUES
import to.pubky.maps.place.amenityOsmCategoryValues
import to.pubky.maps.place.defaultPlaceClock
import to.pubky.maps.place.geoUri
import to.pubky.maps.place.isAddressOrBuildingPlace
import to.pubky.maps.place.isBareHouseNumber
import to.pubky.maps.place.isOvernightOpenOrInSeason
import to.pubky.maps.place.matchChargers
import to.pubky.maps.place.osmTagValues
import to.pubky.maps.place.overnightRowSummary
import to.pubky.maps.place.parseMaxHeightMeters
import to.pubky.maps.place.parseMaxLengthMeters
import to.pubky.maps.place.resolveAddressPlaceName
import to.pubky.maps.place.stopCategoryLabel
import to.pubky.maps.write.SleptQuiet
import to.pubky.maps.write.SleptSurroundings
import kotlin.math.min

/**
 * How much a kind of place stands out, as map apps weigh it: a mountain or a stadium is what most
 * people mean by its name; a bus stop is named after the place it serves.
 */
enum class Prominence(
    val factor: Double,
) {
    /** Transit stops, platforms, signposts, information boards: named after something else. */
    Minor(0.5),
    Ordinary(1.0),

    /** Towns and districts, peaks, museums, stadiums, zoos, universities, monuments. */
    Landmark(1.15),
}

/**
 * Which places a search lists, once the map's view is known ([SearchArea.view]); the user picks it
 * with the chips over the results ([SearchState.scope]).
 */
enum class SearchScope {
    /** The places in view first, then up to [SearchRanking.MIN_ELSEWHERE] kept for places elsewhere. */
    AreaFirst,

    /** Only the places in view, as many as [SearchRanking.MAX_RESULTS]. */
    ThisArea,

    /** The best matches wherever they are, in score order, as one list. */
    Everywhere,
}

/** One row of the results: the place, and what the ranking knew about it. */
data class SearchResult(
    val place: PlaceRef,
    /** Position in Photon's answer (0 first), null when Photon did not list it. */
    val photonRank: Int? = null,
    /** Position in Pinakes' answer (0 first), null when Pinakes did not list it. */
    val pinakesRank: Int? = null,
    /** Public Pubky collections holding the place (Pinakes). */
    val collections: Int = 0,
    /** How prominent this kind of place is, see [Prominence]. */
    val prominence: Prominence = Prominence.Ordinary,
    /** What kind of place it is, for its icon. */
    val kind: PlaceKind = PlaceKind.Other,
    val score: Double = 0.0,
    /**
     * The place's OSM `opening_hours` as an offline area keeps them for its element, for the row's
     * "Open · Closes 18:00"; null when no downloaded area keeps hours for it. A place page whose Pinakes
     * card has OSM details shows the card's hours instead, which may be newer than the area's last fetch.
     */
    val openingHours: String? = null,
    /**
     * Whether the place lies inside the map in view when it was searched ([SearchArea.view]); null
     * when the view was not known, and then the results are one list.
     */
    val inView: Boolean? = null,
    /**
     * The words of the place's other names (its name in other languages, its short name), as
     * [normalizeForMatch] writes them, when a downloaded region's search file gave them: "geneva
     * genf" for Genève, which a search for "geneva" then matches as it would the name.
     */
    val otherWords: String? = null,
    /** When it takes place, for an event Pinakes listed: its row says it instead of its kind. */
    val event: EventTime? = null,
    /** OpenStreetMap details parsed from Overpass, Pinakes, or offline kept facts for this row. */
    val osmDetails: OsmDetails? = null,
    /** Live or cached official fuel prices matched to this fuel station (or standalone feed pin). */
    val fuelPrices: FuelStationPrices? = null,
    /** Live EV charger availability matched from a national feed (e.g. NDW Netherlands). */
    val chargerStatus: LiveChargerStatus? = null,
    /** True once a loaded live charger feed was evaluated 1-to-1 against this row in search. */
    val chargerStatusResolved: Boolean = false,
    /**
     * True when the row's place, or the place merged into it, comes from the map's own data (a
     * downloaded region or offline area, the kept map tiles, a mark of the base map), or the row was
     * given an offline map's kept details ([withFacts]): the results credit the map for it.
     */
    val fromMapData: Boolean = false,
    /** What people's stays say of a stay spot an Overnight search found ([PlaceKind.StaySpot]). */
    val stay: StaySummary? = null,
) {
    /** True when people referenced the place on Pubky (Pinakes knows it). */
    val onPubky: Boolean get() = pinakesRank != null

    /** True when this result represents an OpenStreetMap EV charging station (`amenity=charging_station`, also in a `;` list). */
    internal val isChargingStation: Boolean
        get() =
            to.pubky.maps.place
                .isChargingStation(category = place.category, facts = place.facts)

    /** True when this result represents an OpenStreetMap fuel station (`amenity=fuel`, also in a `;` list). */
    internal val isFuelStation: Boolean
        get() =
            to.pubky.maps.place
                .isFuelStation(category = place.category, facts = place.facts)

    /** True when this result represents a motorhome, camping, dump station or water point. */
    internal val isMotorhomePlace: Boolean
        get() =
            to.pubky.maps.place
                .isMotorhomePlace(category = place.category, facts = place.facts)

    /** True when search rows treat this result as an overnight/camping/motorhome site. */
    internal val isOvernightPlace: Boolean
        get() = isMotorhomePlace || kind == PlaceKind.CaravanSite || kind == PlaceKind.CampSite

    /**
     * True when this result represents a motorhome/caravan site or campsite (for offering overnight filter chips),
     * also one whose `tourism` is a `;` list such as `caravan_site;camp_site`.
     */
    internal val isOvernightSiteKind: Boolean
        get() =
            kind == PlaceKind.CaravanSite ||
                kind == PlaceKind.CampSite ||
                place.facts.osmTagValues("tourism").any { it in OVERNIGHT_TOURISM_VALUES } ||
                place.category?.trim()?.lowercase() in OVERNIGHT_CATEGORY_LABELS

    /**
     * True when this result is a campsite (`tourism=camp_site`, also in a `;` list such as
     * `caravan_site;camp_site`) excluded by [OvernightFilter.NoCampsites].
     */
    internal fun isCampsitePlace(): Boolean {
        val tourism = place.facts.osmTagValues("tourism")
        if ("camp_site" in tourism) return true
        if ("caravan_site" in tourism) return false
        if (kind == PlaceKind.CampSite) return true
        return place.category?.trim()?.lowercase() in CAMPSITE_CATEGORY_LABELS
    }

    /**
     * First-line price and utility icon summary for overnight/camping/motorhome rows; a place that is a charger
     * or petrol station only second (`amenity=parking;charging_station`) keeps it.
     */
    internal fun overnightSummary(): OvernightRowSummary? =
        overnightRowSummary(
            isOvernightPlace = isOvernightPlace,
            isChargingStation = isChargingStation && !isNamedByOtherAmenity,
            isFuelStation = isFuelStation && !isNamedByOtherAmenity,
            osm = osmDetails,
        )

    /**
     * True when the first `amenity` value this row is named by, from its facts or else its raw Pinakes category,
     * is neither a charger nor fuel (`parking;charging_station`): see [to.pubky.maps.place.isNamedByOtherAmenity].
     */
    internal val isNamedByOtherAmenity: Boolean
        get() =
            to.pubky.maps.place
                .isNamedByOtherAmenity(category = place.category, facts = place.facts)

    /** Parsed OSM `maxlength` in metres, or null when absent or unparseable. */
    internal fun maxLengthMeters(): Double? = osmDetails?.maxLengthMeters ?: parseMaxLengthMeters(place.facts)

    /** Parsed OSM `maxheight` in metres, or null when absent or unparseable. */
    internal fun maxHeightMeters(): Double? = osmDetails?.maxHeightMeters ?: parseMaxHeightMeters(place.facts)

    /**
     * True when a `maxlength` or `maxheight` of this place says whether the vehicle fits it: a caravan site,
     * campsite, car park, dump station or water point (also in a `;` list such as `parking;sanitary_dump_station`),
     * or a rest area, motorway services or farm that says motorhomes may stop there
     * (`motorhome=yes|designated|permissive`). A road, building, shop or petrol station that an overnight search
     * found by its name is no place to stay, also with `motorhome=yes` (there an access tag): its limit is a
     * bridge's, a door's or a canopy's. The stop is told by the row's own tag as its category label says it
     * ([categoryOf]), since the facts kept for a row hold no `highway`, `building` or `shop`.
     */
    internal val isSizedForVehicle: Boolean
        get() {
            val facts = place.facts
            return isOvernightSiteKind ||
                kind == PlaceKind.Parking ||
                facts.osmTagValues("amenity").any { it in VEHICLE_SIZED_AMENITIES } ||
                amenityOsmCategoryValues(place.category).any { it in VEHICLE_SIZED_AMENITIES } ||
                place.category?.trim()?.lowercase() in VEHICLE_PARKING_CATEGORY_LABELS ||
                to.pubky.maps.place
                    .isMotorhomePlace(category = place.category) ||
                (
                    place.category?.trim()?.lowercase() in VEHICLE_STOP_CATEGORY_LABELS &&
                        facts.osmTagValues("motorhome").any { it in MOTORHOME_STOP_VALUES }
                )
        }

    /**
     * True when this place to stay ([isSizedForVehicle]) states a `maxlength` shorter than the user's
     * [vehicleLengthMeters] or a `maxheight` lower than their [vehicleHeightMeters] (a car park's barrier).
     */
    internal fun tooSmallForVehicle(
        vehicleLengthMeters: Double?,
        vehicleHeightMeters: Double? = null,
    ): Boolean =
        isSizedForVehicle &&
            (maxLengthMeters().isBelow(vehicleLengthMeters) || maxHeightMeters().isBelow(vehicleHeightMeters))

    /** [tooSmallForVehicle] for the size set in My vehicle. */
    internal fun tooSmallForVehicle(vehicle: VehicleSize): Boolean = tooSmallForVehicle(vehicle.lengthMeters, vehicle.heightMeters)
}

/** The length and height set in My vehicle that overnight searches hide too small sites by; a part not set is null. */
internal data class VehicleSize(
    val lengthMeters: Double?,
    val heightMeters: Double?,
) {
    companion object {
        /** The usable parts of [lengthMeters] and [heightMeters] (finite, above 0), or null when neither is. */
        fun of(
            lengthMeters: Double?,
            heightMeters: Double?,
        ): VehicleSize? {
            val length = lengthMeters.usableVehicleSize()
            val height = heightMeters.usableVehicleSize()
            return if (length == null && height == null) null else VehicleSize(length, height)
        }
    }
}

/** True when this place's limit is known and the vehicle's set size is above it. */
private fun Double?.isBelow(vehicle: Double?): Boolean =
    this != null && vehicle != null && vehicle.isFinite() && vehicle > 0.0 && this + VEHICLE_SIZE_EPSILON_METERS < vehicle

/** A vehicle's usable size in search: finite and above 0, else null. */
private fun Double?.usableVehicleSize(): Double? = this?.takeIf { it.isFinite() && it > 0.0 }

private const val VEHICLE_SIZE_EPSILON_METERS = 1e-6

/**
 * Merges Photon's and Pinakes' answers (and the offline maps' places, asked when Photon cannot be
 * reached) and orders them.
 *
 * Merge: a Pinakes card and a Photon result that are the same OpenStreetMap element become one row
 * that keeps the Pinakes card (its link, name and point) and Photon's address and category; an
 * offline place adds its category to the Pinakes card of its element the same way.
 *
 * Ranking, every part from 0 to 1:
 * - text: how the title matches the query: equal 1.0, starts with it as whole words 0.9, holds
 *   every query word as a whole word 0.8, starts with it inside a word 0.75, every query word starts
 *   a word of the title 0.7, the title holds it 0.5, title and address together hold every word 0.4,
 *   anything else a source returned 0.2 (accents and case ignored);
 * - near: 1 / (1 + distance / scale), scale = the map's centre-to-corner distance (1 km to 1000 km),
 *   so a place one screen away counts half;
 * - order: 1 / (1 + position) in the source's own answer, the better of the two sources;
 * - social: 0 for places nobody referenced on Pubky, else 0.5 plus up to 0.5 for public collections
 *   holding it (full at 5).
 *
 * score = (0.55 text + 0.25 near + 0.20 order) x prominence + 0.15 social, prominence from
 * [Prominence] (0.5, 1 or 1.15). Text leads because a search names what it wants; a nearby, socially
 * known or prominent place wins among similar matches; a far exact match ("lugano" seen from Zürich)
 * still beats a near weak one.
 *
 * With the map's view known, the places inside it come first, each part in score order (so the far
 * exact match beats a near weak one among the places elsewhere, and any place in view lists above
 * both): at most
 * [MAX_RESULTS] rows, of which up to [MIN_ELSEWHERE] stay for places elsewhere, so a search shows
 * what is on screen and still what it may have meant further away ([SearchScope.AreaFirst]). The
 * user can narrow that to the places in view ([SearchScope.ThisArea]: up to [MAX_RESULTS] of them,
 * none elsewhere) or widen it to the best matches wherever they are ([SearchScope.Everywhere]: score
 * order alone, each row still marked in view or not).
 *
 * A search for events ([isEventSearch]) has no score: Pinakes' events alone, soonest first, then by
 * name, split by the view as above.
 */
object SearchRanking {
    const val TEXT_WEIGHT = 0.55
    const val NEAR_WEIGHT = 0.25
    const val ORDER_WEIGHT = 0.20
    const val SOCIAL_WEIGHT = 0.15
    const val CATEGORY_NEAR_WEIGHT = 0.85
    const val FUEL_MATCH_BOOST = 0.20
    const val COLLECTIONS_FOR_FULL_SOCIAL = 5

    /** At most this many rows are shown. */
    const val MAX_RESULTS = 15

    /** At most this many unknown-plug/power charging stations can be revealed under a filter. */
    const val MAX_UNKNOWN_CHARGERS = 30

    /** Rows kept for places outside the view when there are that many, however many are inside. */
    const val MIN_ELSEWHERE = 5

    /** Name-only matches outside view beyond this radius are hidden unless [SearchScope.Everywhere]. */
    const val NEARBY_CATEGORY_METERS = 3_000.0

    /** Category matches outside view beyond this radius are hidden unless [SearchScope.Everywhere]. */
    const val MAX_CATEGORY_RADIUS_METERS = 15_000.0

    /** Fallback regional radius when nothing lies within [MAX_CATEGORY_RADIUS_METERS] (keeps same-region, drops cross-continent). */
    const val MAX_LOCAL_REGION_METERS = 200_000.0

    /** Ranked results together with whether far matches were omitted under a local scope. */
    internal data class RankedResults(
        val results: List<SearchResult>,
        val farLeftOut: Boolean = false,
        val unknownChargerCount: Int = 0,
        val unknownHasMissingPlugPower: Boolean = false,
        val matchingCount: Int = results.size,
        val availableFuelGrades: List<FuelGrade> = emptyList(),
        val activeFuelGrade: FuelGrade? = null,
        val hiddenTooShortCount: Int = 0,
        val hiddenTooShortOsmIds: Set<OsmId> = emptySet(),
    )

    fun rank(
        query: String,
        area: SearchArea,
        photon: List<PhotonPlace>,
        pinakes: List<PinakesPlace>,
        offline: List<OfflinePlace> = emptyList(),
        scope: SearchScope = SearchScope.AreaFirst,
        filters: SearchFilters = SearchFilters(),
        category: SearchCategory? = null,
        overpass: List<OfflinePlace> = emptyList(),
        keptFacts: Map<OsmId, Map<String, String>> = emptyMap(),
        keptHours: Map<OsmId, String> = emptyMap(),
        keptAskedPlugs: Set<OsmId> = emptySet(),
        showUnknownChargers: Boolean = false,
        preferredFuel: String? = null,
        fuelCountries: Map<String, LoadedFuelCountry> = emptyMap(),
        chargerIndex: ChargerStatusIndex? = null,
        vehicleLengthMeters: Double? = null,
        vehicleHeightMeters: Double? = null,
        clock: PlaceClock = defaultPlaceClock(),
    ): List<SearchResult> =
        rankWithMeta(
            query,
            area,
            photon,
            pinakes,
            offline,
            scope,
            filters,
            category,
            overpass,
            keptFacts,
            keptHours,
            keptAskedPlugs,
            showUnknownChargers,
            preferredFuel,
            fuelCountries,
            chargerIndex = chargerIndex,
            vehicleLengthMeters = vehicleLengthMeters,
            vehicleHeightMeters = vehicleHeightMeters,
            clock = clock,
        ).results

    internal fun rankWithMeta(
        query: String,
        area: SearchArea,
        photon: List<PhotonPlace>,
        pinakes: List<PinakesPlace>,
        offline: List<OfflinePlace> = emptyList(),
        scope: SearchScope = SearchScope.AreaFirst,
        filters: SearchFilters = SearchFilters(),
        category: SearchCategory? = null,
        overpass: List<OfflinePlace> = emptyList(),
        keptFacts: Map<OsmId, Map<String, String>> = emptyMap(),
        keptHours: Map<OsmId, String> = emptyMap(),
        keptAskedPlugs: Set<OsmId> = emptySet(),
        showUnknownChargers: Boolean = false,
        preferredFuel: String? = null,
        fuelCountries: Map<String, LoadedFuelCountry> = emptyMap(),
        precomputedFuel: PrecomputedFuelMatches? = null,
        chargerIndex: ChargerStatusIndex? = null,
        precomputedCharger: PrecomputedChargerMatches? = null,
        vehicleLengthMeters: Double? = null,
        vehicleHeightMeters: Double? = null,
        clock: PlaceClock = defaultPlaceClock(),
    ): RankedResults {
        val tagSearch = parseTagSearch(query)
        val isCategorySearch =
            category != null &&
                tagSearch == null &&
                filters.tags.isEmpty() &&
                filters.type != SearchTypeFilter.Events &&
                !isEventSearch(query)
        val categoryTagPairs = category?.normalizedTagPairs().orEmpty()
        val combinedOffline = if (overpass.isEmpty()) offline else overpass + offline
        val mergedFactsByOsm = mergeFactsByOsm(keptFacts, combinedOffline)
        val filterByLength =
            (vehicleLengthMeters.usableVehicleSize() != null || vehicleHeightMeters.usableVehicleSize() != null) &&
                category?.hidesTooShortForVehicle() == true
        val ranked =
            when {
                isEventSearch(query) || tagSearch?.eventsOnly == true || filters.type == SearchTypeFilter.Events -> {
                    // What a search for events asks is when: soonest first, and only events, each its own
                    // row with its own link, never merged into its venue's OSM element.
                    merge(emptyList(), pinakes.filter { it.event != null }.map { it.copy(osm = null) }.distinctBy { it.uri })
                        .sortedWith(compareBy<SearchResult> { it.event?.start }.thenBy { it.place.title })
                }

                tagSearch != null || filters.tags.isNotEmpty() -> {
                    val q = normalizeForMatch(tagSearch?.text ?: if (tagSearch == null) query else "")
                    val byType = if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes
                    // Events tagged on Pubky keep their own row and never merge into their venue's OSM element.
                    val cards = byType.map { if (it.event != null) it.copy(osm = null) else it }.distinctBy { it.uri }
                    val admittedPhoton = category?.let { photon.photonAdmittedBy(it, mergedFactsByOsm) } ?: photon
                    val admittedCards = category?.let { cards.pinakesAdmittedBy(it, mergedFactsByOsm) } ?: cards
                    val admittedOffline = category?.let { combinedOffline.admittedBy(it, mergedFactsByOsm) } ?: combinedOffline
                    val mergedTagged =
                        merge(admittedPhoton, admittedCards, admittedOffline)
                            .map { it.withFacts(keptFacts, keptHours, keptAskedPlugs) }
                            .let { rows ->
                                if (category == null || category.requiredFacts.isEmpty()) {
                                    rows
                                } else {
                                    rows.filter { row ->
                                        category.admitsRequiredFacts(row.place.facts) ||
                                            (
                                                row.place.osm
                                                    ?.let(mergedFactsByOsm::get)
                                                    ?.let(category::admitsRequiredFacts) == true
                                            )
                                    }
                                }
                            }.map { it.copy(score = score(q, area, it)) }
                            .sortedWith(
                                compareBy<SearchResult> { it.place.source == PlaceSource.Overture }
                                    .thenByDescending { it.score }
                                    .thenBy { it.place.title },
                            ).withoutRepeatedStops()
                    if (!filterByLength) {
                        mergedTagged
                    } else {
                        val withView =
                            area.view?.let { v -> mergedTagged.map { row -> row.copy(inView = row.place.point?.let(v::contains) == true) } }
                                ?: mergedTagged
                        val (tooShortRows, fittingRows) =
                            withView.partition {
                                it.tooSmallForVehicle(
                                    vehicleLengthMeters,
                                    vehicleHeightMeters,
                                )
                            }
                        val hiddenCount =
                            if (scope == SearchScope.ThisArea && area.view != null) {
                                tooShortRows.count { it.inView == true }
                            } else {
                                tooShortRows.size
                            }
                        return finishLinearRanking(
                            fittingRows,
                            area.view,
                            scope,
                            filters,
                            showUnknownChargers,
                            clock = clock,
                        ).copy(
                            hiddenTooShortCount = hiddenCount,
                            hiddenTooShortOsmIds = tooShortRows.mapNotNull { it.place.osm }.toSet(),
                        )
                    }
                }

                isCategorySearch -> {
                    val q = normalizeForMatch(query)
                    val requiredFacts = category.requiredFacts
                    val byType =
                        (if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes)
                            .pinakesAdmittedBy(category, mergedFactsByOsm)
                    // A kind of place whose tags have rules ("Overnight": car parks only where motorhomes may
                    // park and not refused; open campsites) leaves out the places those rules refuse.
                    val catPhoton = photon.photonAdmittedBy(category, mergedFactsByOsm)
                    val catOffline = combinedOffline.admittedBy(category, mergedFactsByOsm)
                    val photonCategoryOsm =
                        catPhoton
                            .filter { p ->
                                p.osm != null &&
                                    matchesCategoryTag(p.osmKey, p.osmValue, categoryTagPairs) &&
                                    (requiredFacts.isEmpty() || mergedFactsByOsm[p.osm]?.let(category::admitsRequiredFacts) == true)
                            }.mapNotNull { it.osm }
                            .toSet()
                    val photonCategoryPoints =
                        if (requiredFacts.isNotEmpty()) {
                            emptySet()
                        } else {
                            catPhoton
                                .filter { p ->
                                    p.osm == null && matchesCategoryTag(p.osmKey, p.osmValue, categoryTagPairs)
                                }.map { it.point }
                                .toSet()
                        }
                    val offlineCategoryOsm =
                        catOffline
                            .filter {
                                it.overtureId == null &&
                                    matchesCategoryTag(it.key, it.value, categoryTagPairs) &&
                                    (
                                        requiredFacts.isEmpty() ||
                                            category.admitsRequiredFacts(keptFacts[it.osm].orEmpty() + it.facts)
                                    )
                            }.mapNotNull { it.osm }
                            .toSet()
                    val offlineCategoryPoints =
                        catOffline
                            .filter {
                                it.overtureId == null &&
                                    it.osm == null &&
                                    matchesCategoryTag(it.key, it.value, categoryTagPairs) &&
                                    (requiredFacts.isEmpty() || category.admitsRequiredFacts(it.facts))
                            }.map { it.point }
                            .toSet()
                    val exactSettlementOsm =
                        catPhoton
                            .filter { p -> p.osm != null && p.isSettlement() && p.name != null && normalizeForMatch(p.name) == q }
                            .mapNotNull { it.osm }
                            .toSet()
                    val exactSettlementPoints =
                        catPhoton
                            .filter { p -> p.osm == null && p.isSettlement() && p.name != null && normalizeForMatch(p.name) == q }
                            .map { it.point }
                            .toSet()

                    fun isMatch(r: SearchResult): Boolean {
                        if (r.onPubky || r.place.source == PlaceSource.FuelPrice || r.place.source == PlaceSource.ChargerStatus) {
                            return true
                        }
                        val osm = r.place.osm
                        if (osm != null && (osm in photonCategoryOsm || osm in offlineCategoryOsm)) return true
                        val pt = r.place.point
                        return pt != null && (pt in photonCategoryPoints || pt in offlineCategoryPoints)
                    }

                    fun isExactSettlement(r: SearchResult): Boolean {
                        val osm = r.place.osm
                        if (osm != null && osm in exactSettlementOsm) return true
                        val pt = r.place.point
                        return osm == null && pt != null && pt in exactSettlementPoints
                    }
                    val isFuelCategory = categoryTagPairs.any { it.first == "amenity" && it.second == "fuel" }
                    val isChargingCategory = categoryTagPairs.any { it.first == "amenity" && it.second == "charging_station" }
                    val mergedWithFuel =
                        attachFuelPrices(
                            merge(catPhoton, byType, catOffline).map { it.withFacts(keptFacts, keptHours, keptAskedPlugs) },
                            fuelCountries,
                            area,
                            category,
                            precomputedFuel,
                        ).let {
                            attachChargerStatus(
                                rows = it,
                                index = chargerIndex,
                                viewBox = area.view,
                                appendUnmatched = isChargingCategory && requiredFacts.isEmpty(),
                                precomputed = precomputedCharger,
                            )
                        }
                    val availableGrades = availableFuelGrades(mergedWithFuel.mapNotNull { it.fuelPrices })
                    val activeGrade =
                        filters.fuelGrade?.takeIf { it in availableGrades }
                            ?: preferredFuelGradeForQuery(
                                query = query,
                                available = availableGrades,
                                requiredFactKeys = category.requiredFacts.keys,
                                preferredFuel = preferredFuel,
                            )
                    val comparator =
                        if (filters.cheapestFuel && activeGrade != null) {
                            compareBy<Pair<SearchResult, Boolean>> {
                                it.first.fuelPrices.cheapestEuroPriceForSort(activeGrade)
                            }.thenByDescending { it.second }
                                .thenByDescending { it.first.score }
                                .thenBy { it.first.place.title }
                        } else {
                            compareBy<Pair<SearchResult, Boolean>> { it.first.place.source == PlaceSource.Overture }
                                .thenBy { it.first.place.source == PlaceSource.ChargerStatus }
                                .thenByDescending { it.second }
                                .thenByDescending { it.first.score }
                                .thenBy { it.first.place.title }
                        }
                    mergedWithFuel
                        .map { row ->
                            val match = isMatch(row)
                            val rowScore =
                                if (match) {
                                    categoryScore(area, row, preferredFuel.takeIf { isFuelCategory })
                                } else {
                                    score(q, area, row)
                                }
                            row.copy(score = rowScore) to match
                        }.sortedWith(comparator)
                        .let { sorted ->
                            val matchesByUri = sorted.associate { (r, m) -> r.place.uri to m }
                            val cleaned = sorted.map { it.first }.withoutRepeatedStops()
                            val view = area.view
                            val withView =
                                if (view == null) {
                                    cleaned
                                } else {
                                    cleaned.map { row -> row.copy(inView = row.place.point?.let(view::contains) == true) }
                                }
                            val withFactsFilter =
                                if (requiredFacts.isEmpty()) {
                                    withView
                                } else {
                                    withView.filter { row ->
                                        matchesByUri[row.place.uri] == true ||
                                            category.admitsRequiredFacts(row.place.facts) ||
                                            isExactSettlement(row)
                                    }
                                }
                            val nearbyNameRadius = maxOf(NEARBY_CATEGORY_METERS, area.halfDiagonalMeters * 2.0)
                            val nearbyCategoryRadius = maxOf(MAX_CATEGORY_RADIUS_METERS, area.halfDiagonalMeters * 2.0)
                            val fallbackRadius = maxOf(MAX_LOCAL_REGION_METERS, nearbyCategoryRadius)
                            val tooShortRows =
                                if (filterByLength) {
                                    withFactsFilter.filter { row ->
                                        !(matchesByUri[row.place.uri] != true && isExactSettlement(row)) &&
                                            row.tooSmallForVehicle(vehicleLengthMeters, vehicleHeightMeters)
                                    }
                                } else {
                                    emptyList()
                                }
                            val tooShortOsmIds = tooShortRows.mapNotNull { it.place.osm }.toSet()
                            val hiddenTooShortCount =
                                if (tooShortRows.isEmpty()) {
                                    0
                                } else if (scope == SearchScope.ThisArea && view != null) {
                                    tooShortRows.count { it.inView == true }
                                } else if (scope == SearchScope.Everywhere) {
                                    tooShortRows.size
                                } else {
                                    tooShortRows.count { row ->
                                        row.inView == true ||
                                            (row.place.point?.let { distanceMeters(area.centre, it) <= fallbackRadius } == true)
                                    }
                                }
                            val lengthAdmitted =
                                if (tooShortRows.isEmpty()) {
                                    withFactsFilter
                                } else {
                                    val tooShortUris = tooShortRows.mapTo(HashSet()) { it.place.uri }
                                    withFactsFilter.filterNot { it.place.uri in tooShortUris }
                                }
                            val matchingAll =
                                lengthAdmitted
                                    .let { if (filters.hasChargerFilter) it.applyChargerFilter(filters) else it }
                                    .let { if (filters.hasOvernightFilter) it.applyOvernightFilter(filters.overnight, clock) else it }
                            val unknownAll =
                                if (filters.hasChargerFilter) {
                                    lengthAdmitted.filter { it.isMissingChargerData(filters) }
                                } else {
                                    emptyList()
                                }
                            val hasNearMatch =
                                matchingAll.any { row ->
                                    row.inView == true ||
                                        (row.place.point?.let { distanceMeters(area.centre, it) <= nearbyCategoryRadius } == true)
                                }
                            var farLeftOut = false
                            val keptMatching =
                                if (scope == SearchScope.Everywhere) {
                                    matchingAll
                                } else {
                                    matchingAll.filter { row ->
                                        if (row.inView == true || isExactSettlement(row)) return@filter true
                                        val dist = row.place.point?.let { distanceMeters(area.centre, it) } ?: Double.POSITIVE_INFINITY
                                        val isCat = matchesByUri[row.place.uri] == true
                                        val limit =
                                            when {
                                                !hasNearMatch -> fallbackRadius
                                                view != null && !isCat -> nearbyNameRadius
                                                else -> nearbyCategoryRadius
                                            }
                                        val inside = dist <= limit
                                        if (!inside) farLeftOut = true
                                        inside
                                    }
                                }
                            val shownMatching = selectByScope(keptMatching, view, scope, MAX_RESULTS)
                            if (!filters.hasChargerFilter) {
                                return RankedResults(
                                    results = shownMatching,
                                    farLeftOut = farLeftOut,
                                    availableFuelGrades = availableGrades,
                                    activeFuelGrade = activeGrade,
                                    hiddenTooShortCount = hiddenTooShortCount,
                                    hiddenTooShortOsmIds = tooShortOsmIds,
                                )
                            }
                            val keptUnknown =
                                if (scope == SearchScope.Everywhere) {
                                    unknownAll
                                } else {
                                    unknownAll.filter { row ->
                                        row.inView == true ||
                                            (row.place.point?.let { distanceMeters(area.centre, it) <= nearbyCategoryRadius } == true)
                                    }
                                }
                            val shownUnknown = selectByScope(keptUnknown, view, scope, MAX_UNKNOWN_CHARGERS)
                            val unknownMissingPlugPower =
                                hasMissingPlugPower(shownUnknown, filters)
                            return if (showUnknownChargers) {
                                RankedResults(
                                    results = shownMatching + shownUnknown,
                                    farLeftOut = farLeftOut,
                                    unknownChargerCount = 0,
                                    unknownHasMissingPlugPower = false,
                                    matchingCount = shownMatching.size,
                                    availableFuelGrades = availableGrades,
                                    activeFuelGrade = activeGrade,
                                    hiddenTooShortCount = hiddenTooShortCount,
                                    hiddenTooShortOsmIds = tooShortOsmIds,
                                )
                            } else {
                                RankedResults(
                                    results = shownMatching,
                                    farLeftOut = farLeftOut,
                                    unknownChargerCount = shownUnknown.size,
                                    unknownHasMissingPlugPower = unknownMissingPlugPower,
                                    matchingCount = shownMatching.size,
                                    availableFuelGrades = availableGrades,
                                    activeFuelGrade = activeGrade,
                                    hiddenTooShortCount = hiddenTooShortCount,
                                    hiddenTooShortOsmIds = tooShortOsmIds,
                                )
                            }
                        }
                }

                else -> {
                    val q = normalizeForMatch(query)
                    val byType = if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes
                    val withFuel =
                        attachFuelPrices(
                            merge(photon, byType, combinedOffline).map { it.withFacts(keptFacts, keptHours, keptAskedPlugs) },
                            fuelCountries,
                            area,
                            category = null,
                            precomputed = precomputedFuel,
                        ).let {
                            attachChargerStatus(
                                it,
                                chargerIndex,
                                area.view,
                                appendUnmatched = false,
                                precomputed = precomputedCharger,
                            )
                        }
                    val availableGrades = availableFuelGrades(withFuel.mapNotNull { it.fuelPrices })
                    val activeGrade =
                        filters.fuelGrade?.takeIf { it in availableGrades }
                            ?: preferredFuelGradeForQuery(
                                query = query,
                                available = availableGrades,
                                preferredFuel = preferredFuel,
                            )
                    val linearComparator =
                        if (filters.cheapestFuel && activeGrade != null) {
                            compareBy<SearchResult> {
                                it.fuelPrices.cheapestEuroPriceForSort(activeGrade)
                            }.thenByDescending { it.score }
                                .thenBy { it.place.title }
                        } else {
                            compareBy<SearchResult> { it.place.source == PlaceSource.Overture }
                                .thenBy { it.place.source == PlaceSource.ChargerStatus }
                                .thenByDescending { it.score }
                                .thenBy { it.place.title }
                        }
                    val linear =
                        withFuel
                            .map { it.copy(score = score(q, area, it)) }
                            .sortedWith(linearComparator)
                            .withoutRepeatedStops()
                    return finishLinearRanking(
                        linear,
                        area.view,
                        scope,
                        filters,
                        showUnknownChargers,
                        availableGrades,
                        activeGrade,
                        clock,
                    )
                }
            }
        return finishLinearRanking(ranked, area.view, scope, filters, showUnknownChargers, clock = clock)
    }

    private fun finishLinearRanking(
        ranked: List<SearchResult>,
        view: GeoBox?,
        scope: SearchScope,
        filters: SearchFilters,
        showUnknownChargers: Boolean,
        availableFuelGrades: List<FuelGrade> = emptyList(),
        activeFuelGrade: FuelGrade? = null,
        clock: PlaceClock = defaultPlaceClock(),
    ): RankedResults {
        val marked =
            if (view == null) {
                ranked
            } else {
                ranked.map { row -> row.copy(inView = row.place.point?.let(view::contains) == true) }
            }.let { if (filters.hasOvernightFilter) it.applyOvernightFilter(filters.overnight, clock) else it }
        if (!filters.hasChargerFilter) {
            return RankedResults(
                results = selectByScope(marked, view, scope, MAX_RESULTS),
                availableFuelGrades = availableFuelGrades,
                activeFuelGrade = activeFuelGrade,
            )
        }
        val matching = marked.applyChargerFilter(filters)
        val unknown = marked.filter { it.isMissingChargerData(filters) }
        val shownMatching = selectByScope(matching, view, scope, MAX_RESULTS)
        val shownUnknown = selectByScope(unknown, view, scope, MAX_UNKNOWN_CHARGERS)
        val unknownMissingPlugPower = hasMissingPlugPower(shownUnknown, filters)
        return if (showUnknownChargers) {
            RankedResults(
                results = shownMatching + shownUnknown,
                unknownChargerCount = 0,
                unknownHasMissingPlugPower = false,
                matchingCount = shownMatching.size,
                availableFuelGrades = availableFuelGrades,
                activeFuelGrade = activeFuelGrade,
            )
        } else {
            RankedResults(
                results = shownMatching,
                unknownChargerCount = shownUnknown.size,
                unknownHasMissingPlugPower = unknownMissingPlugPower,
                matchingCount = shownMatching.size,
                availableFuelGrades = availableFuelGrades,
                activeFuelGrade = activeFuelGrade,
            )
        }
    }

    /** Pre-matched live charger statuses computed once off the main thread for a search snapshot. */
    class PrecomputedChargerMatches internal constructor(
        internal val matchedByOsmKey: Map<String, LiveChargerStatus>,
        internal val unmatchedChargerRows: List<SearchResult>,
        val stationsExamined: Int = 0,
    ) {
        companion object {
            internal val EMPTY = PrecomputedChargerMatches(emptyMap(), emptyList(), stationsExamined = 0)
        }
    }

    /** Runs 1-to-1 charger matching once for [rows] in [area] so chip toggles reuse the result. */
    fun precomputeChargerMatches(
        rows: List<SearchResult>,
        chargerIndex: ChargerStatusIndex?,
        viewBox: GeoBox?,
        appendUnmatched: Boolean,
    ): PrecomputedChargerMatches? {
        if (chargerIndex == null || chargerIndex.size == 0) return null
        val candidates =
            rows.mapNotNull { row ->
                val point = row.place.point ?: return@mapNotNull null
                if (!row.isChargingStation && row.place.source != PlaceSource.ChargerStatus) return@mapNotNull null
                OsmChargerCandidate(
                    key = row.place.uri,
                    point = point,
                    name = row.place.name,
                    operator = row.place.facts["operator"] ?: row.osmDetails?.operator,
                    brand = row.place.facts["brand"],
                )
            }
        if (candidates.isEmpty() && !appendUnmatched) return PrecomputedChargerMatches.EMPTY
        val matched = matchChargers(candidates, chargerIndex, box = if (appendUnmatched) viewBox else null)
        val unmatchedRows =
            if (!appendUnmatched || matched.unmatchedStations.isEmpty()) {
                emptyList()
            } else {
                matched.unmatchedStations.map { station ->
                    SearchResult(
                        place = station.toStandalonePlaceRef(),
                        kind = PlaceKind.Fuel,
                        chargerStatus = station,
                        chargerStatusResolved = true,
                        inView = viewBox?.contains(station.point),
                    )
                }
            }
        return PrecomputedChargerMatches(matched.matchedByOsmKey, unmatchedRows, matched.stationsExamined)
    }

    /** Pre-matched fuel prices computed once off the main thread for a search snapshot. */
    class PrecomputedFuelMatches internal constructor(
        internal val matchedByOsmKey: Map<String, FuelStationPrices>,
        internal val unmatchedFuelRows: List<SearchResult>,
        val stationsExamined: Int = 0,
    ) {
        companion object {
            internal val EMPTY = PrecomputedFuelMatches(emptyMap(), emptyList(), stationsExamined = 0)
        }
    }

    /** Runs 1-to-1 fuel matching once for [rows] in [area] so repeated ranking/sorting never re-matches. */
    fun precomputeFuelMatches(
        rows: List<SearchResult>,
        fuelCountries: Map<String, LoadedFuelCountry>,
        area: SearchArea,
        category: SearchCategory?,
    ): PrecomputedFuelMatches? {
        if (fuelCountries.isEmpty()) return null
        val candidates =
            rows.mapNotNull { row ->
                val point = row.place.point ?: return@mapNotNull null
                if (!row.isFuelStation) return@mapNotNull null
                OsmFuelCandidate(
                    key = row.place.uri,
                    point = point,
                    name = row.place.name,
                    brand = row.place.facts["brand"],
                    operator = row.place.facts["operator"],
                )
            }
        val isFuelCategory = category?.tags?.any { it.key == "amenity" && it.value == "fuel" } == true
        if (candidates.isEmpty() && !isFuelCategory) {
            return PrecomputedFuelMatches(emptyMap(), emptyList(), stationsExamined = 0)
        }
        val view = area.view
        val nearbyRadius = maxOf(MAX_CATEGORY_RADIUS_METERS, area.halfDiagonalMeters * 2.0)
        val unmatchedBox =
            if (isFuelCategory) {
                view ?: run {
                    val dLat = nearbyRadius / 111_320.0
                    val cosLat = kotlin.math.cos(area.centre.lat * kotlin.math.PI / 180.0).coerceAtLeast(0.1)
                    val dLon = nearbyRadius / (111_320.0 * cosLat)
                    GeoBox(
                        west = (area.centre.lon - dLon).coerceAtLeast(-180.0),
                        south = (area.centre.lat - dLat).coerceAtLeast(-89.9),
                        east = (area.centre.lon + dLon).coerceAtMost(180.0),
                        north = (area.centre.lat + dLat).coerceAtMost(89.9),
                    )
                }
            } else {
                null
            }
        val matchResult =
            matchFuelStations(
                osmCandidates = candidates,
                countries = fuelCountries,
                unmatchedBox = unmatchedBox,
                includeUnmatched = isFuelCategory,
            )
        val matchedWithCountryWide =
            if (fuelCountries.values.any { it.hasCountryWidePrices }) {
                val out = LinkedHashMap<String, FuelStationPrices>(matchResult.matchedByOsmKey)
                for (row in rows) {
                    if (!row.isFuelStation) continue
                    if (out.containsKey(row.place.uri)) continue
                    countryWidePricesAt(
                        countries = fuelCountries,
                        point = row.place.point,
                        name = row.place.name,
                        brand = row.place.facts["brand"],
                        address = row.place.address,
                        facts = row.place.facts,
                        operator = row.place.facts["operator"] ?: row.osmDetails?.operator,
                    )?.let { out[row.place.uri] = it }
                }
                out
            } else {
                matchResult.matchedByOsmKey
            }
        if (!isFuelCategory) {
            return PrecomputedFuelMatches(matchedWithCountryWide, emptyList(), matchResult.stationsExamined)
        }
        val requiredLpg =
            category.requiredFacts.containsKey("fuel:lpg") ||
                category.tags.any { it.key == "fuel:lpg" || (it.key == "fuel" && it.value == "lpg") }
        val unmatchedRows =
            matchResult.unmatchedStations.mapNotNull { prices ->
                val st = prices.station
                val inView = view?.contains(st.point) == true
                if (!inView && (view != null || distanceMeters(area.centre, st.point) > nearbyRadius)) return@mapNotNull null
                if (requiredLpg && st.prices.none { it.grade == FuelGrade.Lpg }) return@mapNotNull null
                val ref = st.toPlaceRef()
                SearchResult(
                    place = ref,
                    kind = PlaceKind.Fuel,
                    fuelPrices = prices,
                    osmDetails = OsmDetails.from(ref.facts),
                    inView = view?.let { inView },
                )
            }
        return PrecomputedFuelMatches(matchedWithCountryWide, unmatchedRows, matchResult.stationsExamined)
    }

    private fun attachFuelPrices(
        rows: List<SearchResult>,
        fuelCountries: Map<String, LoadedFuelCountry>,
        area: SearchArea,
        category: SearchCategory?,
        precomputed: PrecomputedFuelMatches? = null,
    ): List<SearchResult> {
        if (fuelCountries.isEmpty()) return rows
        val matches = precomputed ?: precomputeFuelMatches(rows, fuelCountries, area, category) ?: return rows
        val enriched =
            rows.map { row ->
                val matched = matches.matchedByOsmKey[row.place.uri]
                if (matched != null) row.copy(fuelPrices = matched) else row
            }
        return if (matches.unmatchedFuelRows.isEmpty()) enriched else enriched + matches.unmatchedFuelRows
    }

    private fun selectByScope(
        rows: List<SearchResult>,
        view: GeoBox?,
        scope: SearchScope,
        limit: Int,
    ): List<SearchResult> {
        if (view == null || scope == SearchScope.Everywhere) return rows.take(limit)
        if (scope == SearchScope.ThisArea) return rows.filter { it.inView == true }.take(limit)
        val (inside, outside) = rows.partition { it.inView == true }
        val shownInside = inside.take(limit - min(outside.size, MIN_ELSEWHERE))
        return shownInside + outside.take(limit - shownInside.size)
    }

    internal fun merge(
        photon: List<PhotonPlace>,
        pinakes: List<PinakesPlace>,
        offline: List<OfflinePlace> = emptyList(),
    ): List<SearchResult> {
        // Several Pinakes cards can be one OSM element (its OSM card and its Wikidata card): the OSM
        // card speaks for it, else the better ranked one.
        val pinakesByOsm = LinkedHashMap<OsmId, PinakesPlace>()
        val pinakesOther = ArrayList<PinakesPlace>()
        for (card in pinakes) {
            val osm = card.osm
            if (osm == null) {
                pinakesOther += card
                continue
            }
            val held = pinakesByOsm[osm]
            pinakesByOsm[osm] =
                when {
                    held == null -> {
                        card
                    }

                    held.uri != osm.url && card.uri == osm.url -> {
                        card.copy(
                            rank = held.rank,
                            collections = maxOf(card.collections, held.collections),
                        )
                    }

                    else -> {
                        held.copy(collections = maxOf(card.collections, held.collections))
                    }
                }
        }
        val offlineByOsm = HashMap<OsmId, OfflinePlace>()
        for (place in offline) {
            if (place.overtureId != null) continue
            val osm = place.osm ?: continue
            val prev = offlineByOsm[osm]
            offlineByOsm[osm] =
                if (prev == null) {
                    place
                } else {
                    prev.copy(
                        address = prev.address ?: place.address,
                        locality = prev.locality ?: place.locality,
                        category = prev.category ?: place.category,
                        otherWords = prev.otherWords ?: place.otherWords,
                        openingHours = prev.openingHours ?: place.openingHours,
                        facts = if (place.facts.isEmpty()) prev.facts else place.facts + prev.facts,
                        askedPlugs = prev.askedPlugs || place.askedPlugs,
                        fromOverpass = prev.fromOverpass && place.fromOverpass,
                    )
                }
        }
        val rows = ArrayList<SearchResult>()
        val photonOsm = photon.mapNotNull { it.osm }.toSet()
        for (place in photon) {
            val card = place.osm?.let { pinakesByOsm[it] }
            val extra = place.osm?.let { offlineByOsm[it] }
            val base = if (card != null) merged(place, card) else fromPhoton(place)
            rows +=
                if (extra != null) {
                    val mergedFacts = if (extra.facts.isEmpty()) base.place.facts else extra.facts + base.place.facts
                    val details = if (mergedFacts.isEmpty()) base.osmDetails else OsmDetails.from(mergedFacts)
                    base.copy(
                        place =
                            base.place.copy(
                                address = base.place.address ?: extra.address,
                                locality = base.place.locality ?: extra.locality,
                                category = base.place.category ?: extra.category,
                                facts = mergedFacts,
                                askedPlugs = base.place.askedPlugs || extra.askedPlugs,
                            ),
                        kind = if (base.kind == PlaceKind.Other) placeKindOf(extra.key, extra.value, extra.photonType) else base.kind,
                        openingHours = base.openingHours ?: extra.openingHours ?: details?.openingHours,
                        osmDetails = details,
                        fromMapData = !extra.fromOverpass,
                    )
                } else {
                    base
                }
        }
        val offlineOsm = HashSet<OsmId>()
        val pinakesOtherByUri = pinakesOther.associateBy { it.uri }
        val handledPinakesUris = HashSet<String>()
        for (place in offline) {
            if (place.overtureId != null) {
                val ovUri = place.uri
                val card = ovUri?.let { pinakesOtherByUri[it] }
                if (card != null && handledPinakesUris.add(ovUri)) {
                    rows +=
                        fromOverture(place).copy(
                            pinakesRank = card.rank,
                            collections = card.collections,
                        )
                } else {
                    rows += fromOverture(place)
                }
                continue
            }
            val osm = place.osm
            if (osm != null && (osm in photonOsm || !offlineOsm.add(osm))) continue
            val mergedPlace = osm?.let(offlineByOsm::get) ?: place
            val card = osm?.let { pinakesByOsm[it] }
            rows += if (card != null) merged(mergedPlace, card) else fromOffline(mergedPlace)
        }
        for ((osm, card) in pinakesByOsm) if (osm !in photonOsm && osm !in offlineOsm) rows += fromPinakes(card)
        for (card in pinakesOther) if (card.uri !in handledPinakesUris) rows += fromPinakes(card)
        return rows
    }

    private fun fromOverture(place: OfflinePlace): SearchResult {
        val target = place.uri
        val key = target ?: place.overtureId?.let { "overture:$it" } ?: geoUri(place.point)
        return SearchResult(
            place =
                PlaceRef(
                    uri = key,
                    name = place.name,
                    point = place.point,
                    osm = null,
                    source = PlaceSource.Overture,
                    zoom = PLACE_ZOOM,
                    address = place.address,
                    locality = place.locality,
                    category = place.category,
                    overtureId = place.overtureId,
                    hasPubkyUri = target != null,
                ),
            prominence = Prominence.Ordinary,
            kind = overturePlaceKindOf(place.value),
            otherWords = place.otherWords,
        )
    }

    private fun fromPhoton(place: PhotonPlace) =
        SearchResult(
            place =
                PlaceRef(
                    uri = place.osm?.url ?: geoUri(place.point),
                    name = place.title,
                    point = place.point,
                    osm = place.osm,
                    source = PlaceSource.Photon,
                    zoom = zoomFor(place.type),
                    address = place.address,
                    category = categoryOf(place.osmKey, place.osmValue, place.type),
                ),
            photonRank = place.rank,
            prominence = prominenceOf(place.osmKey, place.osmValue),
            kind = placeKindOf(place.osmKey, place.osmValue, place.type),
        )

    private fun fromPinakes(card: PinakesPlace) =
        SearchResult(
            place =
                PlaceRef(
                    uri = card.osm?.url ?: card.uri,
                    name = card.name,
                    point = card.point,
                    osm = card.osm,
                    source = PlaceSource.Pinakes,
                    zoom = PLACE_ZOOM,
                    category = card.stay?.count?.let(::staySpotCountLabel) ?: card.type?.let(::schemaTypeLabel),
                    event = card.event?.toCardEvent(),
                ),
            pinakesRank = card.rank,
            collections = card.collections,
            prominence = prominenceOf(card.type),
            kind =
                if (card.stay != null) {
                    PlaceKind.StaySpot
                } else {
                    placeKindOf(card)
                },
            event = card.event,
            stay = card.stay,
        )

    private fun fromOffline(place: OfflinePlace): SearchResult {
        val details = place.facts.takeIf { it.isNotEmpty() }?.let(OsmDetails::from)
        return SearchResult(
            place =
                PlaceRef(
                    uri = place.osm?.url ?: geoUri(place.point),
                    name = place.name,
                    point = place.point,
                    osm = place.osm,
                    source = PlaceSource.Map,
                    zoom = zoomFor(place.photonType),
                    address = place.address,
                    locality = place.locality,
                    category = place.category,
                    facts = place.facts,
                    askedPlugs = place.askedPlugs,
                ),
            prominence = prominenceOf(place.key, place.value),
            kind = placeKindOf(place.key, place.value, place.photonType),
            openingHours = place.openingHours ?: details?.openingHours,
            otherWords = place.otherWords,
            osmDetails = details,
            fromMapData = !place.fromOverpass,
        )
    }

    /** A Pinakes card with the category and kind the offline map gives its element. */
    private fun merged(
        place: OfflinePlace,
        card: PinakesPlace,
    ): SearchResult {
        val row = fromPinakes(card)
        val mergedAddress = row.place.address ?: place.address
        val mergedCategory = place.category ?: row.place.category
        val resolvedCardName =
            resolveAddressPlaceName(
                name = card.name,
                address = mergedAddress,
                osmKey = place.key.ifEmpty { null },
                osmValue = place.value.ifEmpty { null },
                category = mergedCategory,
                schemaType = card.type,
            )
        val finalName =
            if (resolvedCardName != null &&
                isBareHouseNumber(resolvedCardName) &&
                !isBareHouseNumber(place.name) &&
                isAddressOrBuildingPlace(
                    osmKey = place.key.ifEmpty { null },
                    osmValue = place.value.ifEmpty { null },
                    category = place.category,
                    schemaType = card.type,
                )
            ) {
                place.name
            } else {
                resolvedCardName ?: place.name
            }
        val details = place.facts.takeIf { it.isNotEmpty() }?.let(OsmDetails::from)
        return row.copy(
            place =
                row.place.copy(
                    name = finalName,
                    zoom = zoomFor(place.photonType),
                    address = mergedAddress,
                    locality = place.locality,
                    category = mergedCategory,
                    facts = place.facts,
                    askedPlugs = place.askedPlugs,
                ),
            prominence = prominenceOf(place.key, place.value),
            kind = placeKindOf(place.key, place.value, place.photonType).takeIf { it != PlaceKind.Other } ?: row.kind,
            openingHours = place.openingHours ?: details?.openingHours,
            otherWords = place.otherWords,
            osmDetails = details,
            fromMapData = !place.fromOverpass,
        )
    }

    private fun merged(
        place: PhotonPlace,
        card: PinakesPlace,
    ): SearchResult {
        val categoryLabel = categoryOf(place.osmKey, place.osmValue, place.type) ?: card.type?.let(::schemaTypeLabel)
        val resolvedCardName =
            resolveAddressPlaceName(
                name = card.name,
                street = place.street,
                houseNumber = place.houseNumber,
                address = place.address,
                osmKey = place.osmKey,
                osmValue = place.osmValue,
                category = if (place.osmKey == null) place.type else null,
                schemaType = card.type,
            )
        val finalName =
            if (resolvedCardName != null &&
                isBareHouseNumber(resolvedCardName) &&
                !isBareHouseNumber(place.title) &&
                isAddressOrBuildingPlace(
                    osmKey = place.osmKey,
                    osmValue = place.osmValue,
                    category = if (place.osmKey == null) place.type else null,
                    schemaType = card.type,
                )
            ) {
                place.title
            } else {
                resolvedCardName ?: place.title
            }
        return SearchResult(
            place =
                PlaceRef(
                    // The OSM link: a place picked on our map is tagged on its OSM link.
                    uri = card.osm?.url ?: card.uri,
                    name = finalName,
                    point = card.point,
                    osm = card.osm,
                    source = PlaceSource.Pinakes,
                    zoom = zoomFor(place.type),
                    address = place.address,
                    category = categoryLabel,
                    event = card.event?.toCardEvent(),
                ),
            photonRank = place.rank,
            pinakesRank = card.rank,
            collections = card.collections,
            prominence = prominenceOf(place.osmKey, place.osmValue),
            kind = placeKindOf(place.osmKey, place.osmValue, place.type).takeIf { it != PlaceKind.Other } ?: placeKindOf(card),
            event = card.event,
        )
    }

    private fun categoryScore(
        area: SearchArea,
        result: SearchResult,
        preferredFuel: String? = null,
    ): Double {
        val near = result.place.point?.let { 1.0 / (1.0 + distanceMeters(area.centre, it) / area.proximityScaleMeters) } ?: 0.0
        val social =
            if (result.onPubky) {
                0.5 + 0.5 * min(1.0, result.collections.toDouble() / COLLECTIONS_FOR_FULL_SOCIAL)
            } else {
                0.0
            }
        val fuelBonus =
            if (preferredFuel != null && result.matchesFuel(preferredFuel)) {
                FUEL_MATCH_BOOST
            } else {
                0.0
            }
        return CATEGORY_NEAR_WEIGHT * near + SOCIAL_WEIGHT * social + fuelBonus
    }

    private fun SearchResult.matchesFuel(fuelKey: String): Boolean =
        isFuelPositive(fuelKey) ||
            when (fuelKey) {
                "fuel:HGV_diesel" -> isFuelPositive("fuel:hgv_diesel")
                "fuel:octane_91" -> isFuelPositive("fuel:octane_92")
                "fuel:octane_92" -> isFuelPositive("fuel:octane_91")
                else -> false
            }

    private fun SearchResult.isFuelPositive(key: String): Boolean = place.facts[key]?.trim()?.lowercase() in setOf("yes", "only")

    internal fun score(
        normalizedQuery: String,
        area: SearchArea,
        result: SearchResult,
    ): Double {
        val place = result.place
        val text = maxOf(textMatch(normalizedQuery, place.title, place.address ?: place.locality), otherNameMatch(normalizedQuery, result))
        val near = place.point?.let { 1.0 / (1.0 + distanceMeters(area.centre, it) / area.proximityScaleMeters) } ?: 0.0
        val order = listOfNotNull(result.photonRank, result.pinakesRank).maxOfOrNull { 1.0 / (1.0 + it) } ?: 0.0
        val social =
            if (result.onPubky) {
                0.5 + 0.5 * min(1.0, result.collections.toDouble() / COLLECTIONS_FOR_FULL_SOCIAL)
            } else {
                0.0
            }
        return (TEXT_WEIGHT * text + NEAR_WEIGHT * near + ORDER_WEIGHT * order) * result.prominence.factor + SOCIAL_WEIGHT * social
    }

    /**
     * How well the query matches [result] by the words of its other names together with its name's:
     * as [textMatch] grades whole words and starts of words of a name (0.8 and 0.7), 0 when it does
     * not or the result has no other names.
     */
    private fun otherNameMatch(
        normalizedQuery: String,
        result: SearchResult,
    ): Double {
        val other =
            result.otherWords
                ?.split(' ')
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        if (other.isEmpty() || normalizedQuery.isEmpty()) return 0.0
        val queryWords = normalizedQuery.split(' ')
        val titleWords = normalizeForMatch(result.place.title).split(' ')
        val spelledTitleWords = umlautsSpelled(result.place.title)?.split(' ').orEmpty()
        val typedWords = other + titleWords

        fun matchesWhole(w: String): Boolean {
            if (w in typedWords) return true
            val folded = umlautSpellingFolded(w) ?: return false
            // otherWords is stored without accents, so compare eligible folded query words there
            // while keeping unaccented titles compared as typed.
            return folded in other || w in spelledTitleWords
        }

        fun matchesPrefix(w: String): Boolean {
            if (typedWords.any { it.startsWith(w) }) return true
            val folded = umlautSpellingFolded(w) ?: return false
            return other.any { it.startsWith(folded) } || spelledTitleWords.any { it.startsWith(w) }
        }

        return when {
            queryWords.all(::matchesWhole) -> 0.8
            queryWords.all(::matchesPrefix) -> 0.7
            else -> 0.0
        }
    }

    /** How well [title] (and [address]) match the normalized query, 0.2 to 1. */
    internal fun textMatch(
        normalizedQuery: String,
        title: String,
        address: String?,
    ): Double {
        if (normalizedQuery.isEmpty()) return 0.0
        val normalizedTitle = normalizeForMatch(title)
        val asTyped = textMatch(normalizedQuery, normalizedTitle) { address?.let { normalizeForMatch("$title $it") } }
        // "zuerich" names Zürich as "zurich" does, above a place named "Zuerich Apotheke".
        if (asTyped == 1.0 || !withUmlautSpelling(normalizedQuery)) return asTyped
        val spelledTitle = umlautsSpelled(title)
        val spelledAddress = address?.let(::umlautsSpelled)
        if (spelledTitle == null && spelledAddress == null) return asTyped
        val titleForSpelled = spelledTitle ?: normalizedTitle
        return maxOf(
            asTyped,
            textMatch(normalizedQuery, titleForSpelled) {
                address?.let { addr ->
                    val addrPart = spelledAddress ?: normalizeForMatch(addr)
                    when {
                        titleForSpelled.isEmpty() -> addrPart
                        addrPart.isEmpty() -> titleForSpelled
                        else -> "$titleForSpelled $addrPart"
                    }
                }
            },
        )
    }

    /** [textMatch] of [normalizedQuery] in title [t] and, read only when needed, the title with the address. */
    private fun textMatch(
        normalizedQuery: String,
        t: String,
        withAddress: () -> String?,
    ): Double {
        val queryWords = normalizedQuery.split(' ')
        val titleWords = t.split(' ')
        return when {
            t == normalizedQuery -> 1.0
            t.startsWith("$normalizedQuery ") -> 0.9
            queryWords.all { it in titleWords } -> 0.8
            t.startsWith(normalizedQuery) -> 0.75
            queryWords.all { w -> titleWords.any { it.startsWith(w) } } -> 0.7
            normalizedQuery in t -> 0.5
            withAddress()?.split(' ')?.let { words -> queryWords.all { w -> words.any { it.startsWith(w) } } } == true -> 0.4
            else -> 0.2
        }
    }
}

/** Generic transit stop markers whose rows repeat a stop or platform of the same name. */
private val GENERIC_STOP_REPEAT_CATEGORIES = setOf("Platform", "Stop position", "Pole")

/** Stops of one name and kind closer than this are one stop (its platforms and poles). */
private const val SAME_STOP_METERS = 150.0

/**
 * Drops a transit stop, platform or signpost that repeats a better ranked one of the same name and
 * category (a platform, stop position or pole repeats any transit stop of its name) within
 * [SAME_STOP_METERS]: OSM maps one stop as several platforms, stop positions and poles, and map
 * apps show the stop once. Places people use on Pubky always stay.
 */
internal fun List<SearchResult>.withoutRepeatedStops(): List<SearchResult> {
    val kept = ArrayList<SearchResult>(size)
    for (row in this) {
        val point = row.place.point
        val repeat =
            row.prominence == Prominence.Minor &&
                !row.onPubky &&
                point != null &&
                kept.any { k ->
                    k.prominence == Prominence.Minor &&
                        (
                            k.place.category == row.place.category ||
                                (
                                    k.kind == PlaceKind.Transit &&
                                        row.kind == PlaceKind.Transit &&
                                        (
                                            k.place.category in GENERIC_STOP_REPEAT_CATEGORIES ||
                                                row.place.category in GENERIC_STOP_REPEAT_CATEGORIES
                                        )
                                )
                        ) &&
                        normalizeForMatch(k.place.title) == normalizeForMatch(row.place.title) &&
                        k.place.point?.let { distanceMeters(it, point) <= SAME_STOP_METERS } == true
                }
        if (!repeat) kept += row
    }
    return kept
}

/** The zoom a place is shown at, from Photon's kind: a country whole, a street, a building close. */
internal fun zoomFor(photonType: String?): Double =
    when (photonType) {
        "country" -> 5.0
        "state" -> 8.0
        "county" -> 10.0
        "city" -> 12.0
        "district", "locality" -> 14.0
        "street" -> 16.0
        else -> PLACE_ZOOM
    }

internal const val PLACE_ZOOM = 17.0

/** OSM tags of things named after the place they serve: a "Zoo" bus stop is not the zoo. */
private val MINOR_TAGS: Map<String, Set<String>?> =
    mapOf(
        "highway" to setOf("bus_stop", "platform", "stop", "street_lamp", "milestone"),
        "railway" to setOf("platform", "tram_stop", "stop", "subway_entrance", "platform_edge"),
        "public_transport" to setOf("platform", "stop_position", "stop_area", "pole"),
        "information" to null,
        "amenity" to setOf("bicycle_rental", "parking_entrance", "taxi", "car_sharing", "vending_machine"),
        "tourism" to setOf("information"),
        "entrance" to null,
    )

/** OSM tags of landmarks: what a name alone usually means. */
private val LANDMARK_TAGS: Map<String, Set<String>?> =
    mapOf(
        "place" to setOf("city", "town", "village", "suburb", "quarter", "borough", "island"),
        "natural" to setOf("peak", "volcano", "glacier", "bay", "beach"),
        "tourism" to setOf("attraction", "museum", "zoo", "theme_park", "aquarium", "gallery"),
        "historic" to setOf("castle", "monument", "memorial", "ruins", "archaeological_site"),
        "leisure" to setOf("stadium", "park", "nature_reserve"),
        "amenity" to setOf("university", "theatre"),
        "aeroway" to setOf("aerodrome"),
        "waterway" to setOf("river", "waterfall"),
    )

/**
 * How much a name alone means a place tagged [key]=[value], case ignored. A `;` list counts each
 * value ([osmTagValues]), and a landmark value wins over a minor one: `tourism=museum;information`
 * is the museum, `highway=bus_stop;crossing` the bus stop.
 */
internal fun prominenceOf(
    key: String?,
    value: String?,
): Prominence {
    val normalizedKey = key?.trim()?.lowercase() ?: return Prominence.Ordinary
    val inLandmark = normalizedKey in LANDMARK_TAGS
    val inMinor = normalizedKey in MINOR_TAGS
    if (!inLandmark && !inMinor) return Prominence.Ordinary
    val landmarkValues = LANDMARK_TAGS[normalizedKey]
    if (inLandmark && landmarkValues == null) return Prominence.Landmark
    val minorValues = MINOR_TAGS[normalizedKey]
    if (!inLandmark && inMinor && minorValues == null) return Prominence.Minor
    val values = value.osmTagValues()
    return when {
        inLandmark && values.any { it in landmarkValues.orEmpty() } -> Prominence.Landmark
        inMinor && (minorValues == null || values.any { it in minorValues }) -> Prominence.Minor
        else -> Prominence.Ordinary
    }
}

/** The same for a Pinakes card's schema.org type. */
internal fun prominenceOf(schemaType: String?): Prominence =
    when (schemaType) {
        in MINOR_SCHEMA_TYPES -> Prominence.Minor
        in LANDMARK_SCHEMA_TYPES -> Prominence.Landmark
        else -> Prominence.Ordinary
    }

private val MINOR_SCHEMA_TYPES = setOf("BusStop", "BusStation")
private val LANDMARK_SCHEMA_TYPES =
    setOf(
        "City",
        "Museum",
        "Zoo",
        "StadiumOrArena",
        "Mountain",
        "LandmarksOrHistoricalBuildings",
        "TouristAttraction",
        "CollegeOrUniversity",
    )

/**
 * The values that name a `;` list as a stop, a specific stop or station before a general one.
 * A list of its own, not [TRANSIT_TAGS]: `highway=stop` is a stop sign, `amenity` lists keep their
 * first value (the fuel, charger and motorhome rules read it), and railway track types
 * (`light_rail`, `subway`) and `aeroway` are no stops.
 */
private val STOP_CATEGORY_VALUES: List<Map<String, Set<String>>> =
    listOf(
        mapOf(
            "highway" to setOf("bus_stop"),
            "railway" to setOf("station", "halt", "tram_stop", "subway_entrance"),
            "public_transport" to setOf("station"),
        ),
        mapOf(
            "highway" to setOf("platform"),
            "railway" to setOf("stop", "platform"),
            "public_transport" to setOf("platform", "stop_position", "stop_area", "pole"),
        ),
    )

/**
 * A short label for a place's OSM tag ("Museum", "Bus stop", "Street", "Bakery"; see [TAG_LABELS]).
 * A `;` list uses the first value that has a label, choosing a stop value ([STOP_CATEGORY_VALUES])
 * before others so `highway=crossing;bus_stop` is labelled `"Bus stop"` and folds with nearby
 * same-name stops.
 */
internal fun categoryOf(
    key: String?,
    value: String?,
    photonType: String?,
): String? {
    val normalizedKey = key?.trim()?.lowercase()?.ifEmpty { null } ?: return null
    if (value == null || normalizedKey == "boundary") return null
    val isStreet = normalizedKey == "highway" && photonType == "street"
    if (';' !in value) {
        val rawPrimary = value.trim().ifEmpty { return null }
        return if (isStreet) "Street" else categoryForSingleValue(normalizedKey, rawPrimary)
    }
    val tokens = value.split(';').mapNotNull { it.trim().ifEmpty { null } }
    if (tokens.isEmpty()) return null
    if (isStreet) return "Street"
    for (stopValues in STOP_CATEGORY_VALUES) {
        val values = stopValues[normalizedKey] ?: continue
        for (token in tokens) {
            if (token.lowercase() in values) {
                categoryForSingleValue(normalizedKey, token)?.let { return it }
            }
        }
    }
    return tokens.firstNotNullOfOrNull { categoryForSingleValue(normalizedKey, it) }
}

private fun categoryForSingleValue(
    normalizedKey: String,
    rawValue: String,
): String? {
    val lower = rawValue.lowercase()
    val label =
        when {
            normalizedKey == "place" -> humanize(rawValue)
            "$normalizedKey/$lower" in TAG_LABELS -> TAG_LABELS.getValue("$normalizedKey/$lower")
            normalizedKey == "building" && lower == "yes" -> "Building"
            normalizedKey == "shop" && lower == "yes" -> "Shop"
            normalizedKey == "shop" -> humanize(lower).ifEmpty { null }?.let { "$it shop" }
            lower == "yes" -> humanize(normalizedKey)
            else -> humanize(lower)
        }
    return label?.ifEmpty { null }
}

/** "bus_stop" -> "Bus stop". */
private fun humanize(tag: String): String = tag.replace('_', ' ').trim().replaceFirstChar { it.uppercaseChar() }

/** "CafeOrCoffeeShop" -> "Cafe or coffee shop", "Museum" -> "Museum". */
internal fun schemaTypeLabel(type: String): String? {
    if (type == "Place" || type == "Thing") return null
    val words = type.split(Regex("(?<=[a-z])(?=[A-Z])")).filter { it.isNotEmpty() }
    return words.mapIndexed { i, w -> if (i == 0) w else w.lowercase() }.joinToString(" ")
}

/**
 * Text as the ranking compares it: lower case, accents removed (ü as u, ß as ss), punctuation as
 * spaces, single spaces.
 */
fun normalizeForMatch(text: String): String {
    if (text.isEmpty()) return ""
    val out = StringBuilder(text.length)
    var needSpace = false
    var hasWord = false

    fun beforeWordChar() {
        if (needSpace && hasWord) out.append(' ')
        needSpace = false
        hasWord = true
    }

    fun appendAsciiOrSpace(c: Char): Boolean {
        val lower = if (c in 'A'..'Z') (c + 32) else c
        if (lower in 'a'..'z' || lower in '0'..'9') {
            beforeWordChar()
            out.append(lower)
            return true
        }
        return false
    }

    var allAscii = true
    for (i in text.indices) {
        val c = text[i]
        if (c >= '\u0080') {
            allAscii = false
            break
        }
        if (!appendAsciiOrSpace(c)) needSpace = true
    }
    if (!allAscii) {
        out.setLength(0)
        needSpace = false
        hasWord = false
        for (c in text.lowercase()) {
            if (c < '\u0080') {
                if (!appendAsciiOrSpace(c)) needSpace = true
                continue
            }
            val folded = FOLDS[c]
            when {
                folded != null -> {
                    beforeWordChar()
                    out.append(folded)
                }

                c.isLetterOrDigit() -> {
                    beforeWordChar()
                    out.append(c)
                }

                else -> {
                    needSpace = true
                }
            }
        }
    }
    return out.toString()
}

/**
 * Whether [normalized] (already passed through [normalizeForMatch]) has a word starting with
 * [prefix], where [prefix] is a single non-empty normalized word (no spaces).
 */
internal fun hasNormalizedWordStartingWith(
    normalized: String,
    prefix: String,
): Boolean {
    if (normalized.isEmpty() || prefix.isEmpty()) return false
    if (normalized.startsWith(prefix)) return true
    var i = 0
    while (true) {
        val space = normalized.indexOf(' ', i)
        if (space < 0) return false
        val start = space + 1
        if (normalized.startsWith(prefix, startIndex = start)) return true
        i = start
    }
}

private val SETTLEMENT_PHOTON_TYPES = setOf("city", "locality", "district")
private val SETTLEMENT_OSM_VALUES =
    setOf("city", "town", "village", "hamlet", "suburb", "quarter", "borough", "municipality", "locality")

/** A settlement by Photon's type or by any value of its `place` tag (`place=hamlet;village`), case ignored. */
private fun PhotonPlace.isSettlement(): Boolean =
    type in SETTLEMENT_PHOTON_TYPES ||
        (osmKey?.trim()?.lowercase() == "place" && osmValue.osmTagValues().any { it in SETTLEMENT_OSM_VALUES })

/**
 * [word] ([normalizeForMatch]) with umlauts typed as "ae", "oe" and "ue" written "a", "o" and "u",
 * as [normalizeForMatch] folds "ä", "ö" and "ü" ("baeckerei" -> "backerei", "zuerich" -> "zurich");
 * null for a word of fewer than [MIN_SPELLING_LETTERS] letters ("rue") and one without them. A "ue"
 * after "a", "e" or "q" stays: "au", "eu" and "qu" are sounds of their own ("feuerwehrgeraetehaus"
 * -> "feuerwehrgeratehaus").
 */
internal fun umlautSpellingFolded(word: String): String? {
    if (word.length < MIN_SPELLING_LETTERS) return null
    val folded = StringBuilder(word.length)
    var i = 0
    while (i < word.length) {
        val c = word[i]
        val umlaut =
            i + 1 < word.length &&
                word[i + 1] == 'e' &&
                (c == 'a' || c == 'o' || (c == 'u' && word.getOrNull(i - 1).let { it != 'a' && it != 'e' && it != 'q' }))
        folded.append(c)
        i += if (umlaut) 2 else 1
    }
    return if (folded.length == word.length) null else folded.toString()
}

/** Whether a word of [typed] ([normalizeForMatch]) may spell umlauts as "ae", "oe" or "ue" ([umlautSpellingFolded]). */
internal fun withUmlautSpelling(typed: String): Boolean = typed.split(' ').any { umlautSpellingFolded(it) != null }

/**
 * [text] as [normalizeForMatch] writes it with "ä", "ö" and "ü" spelled "ae", "oe" and "ue"
 * ("Bäckerei" -> "baeckerei"), as a keyboard without umlauts types them; null when it has none.
 */
internal fun umlautsSpelled(text: String): String? {
    if (text.none { it in UMLAUTS }) return null
    val spelled = StringBuilder(text.length + 4)
    for (c in text) {
        when (c) {
            'ä', 'Ä' -> spelled.append("ae")
            'ö', 'Ö' -> spelled.append("oe")
            'ü', 'Ü' -> spelled.append("ue")
            else -> spelled.append(c)
        }
    }
    return normalizeForMatch(spelled.toString())
}

private const val UMLAUTS = "äöüÄÖÜ"

/** A typed word shorter than this is not read as umlauts spelled "ae", "oe" and "ue": it is still being typed, or French ("rue"). */
internal const val MIN_SPELLING_LETTERS = 4

private val FOLDS: Map<Char, String> =
    buildMap {
        fun fold(
            chars: String,
            to: String,
        ) = chars.forEach { put(it, to) }
        fold("àáâãäåāăą", "a")
        fold("çćĉċč", "c")
        fold("ďđ", "d")
        fold("èéêëēĕėęě", "e")
        fold("ĝğġģ", "g")
        fold("ìíîïĩīĭįı", "i")
        fold("ñńņňŉ", "n")
        fold("òóôõöøōŏő", "o")
        fold("ŕŗř", "r")
        fold("śŝşšș", "s")
        fold("ţťŧț", "t")
        fold("ùúûüũūŭůűų", "u")
        fold("ýÿŷ", "y")
        fold("źżž", "z")
        put('ß', "ss")
        put('æ', "ae")
        put('œ', "oe")
        put('ł', "l")
    }

/**
 * This row with the OSM tags, opening hours and plug columns the offline maps (downloaded regions,
 * offline areas) keep for its element ([KeptOpeningHours]). A row given any of them is marked
 * [SearchResult.fromMapData], so the results credit the map for it, as when [SearchRanking.merge]
 * joins an offline map's place.
 */
internal fun SearchResult.withFacts(
    keptFacts: Map<OsmId, Map<String, String>> = emptyMap(),
    keptHours: Map<OsmId, String> = emptyMap(),
    keptAskedPlugs: Set<OsmId> = emptySet(),
): SearchResult {
    val osm = place.osm
    val extra = osm?.let(keptFacts::get).orEmpty()
    val merged =
        when {
            extra.isEmpty() -> place.facts
            place.facts.isEmpty() -> extra
            else -> extra + place.facts
        }
    val details = if (merged.isEmpty()) osmDetails else OsmDetails.from(merged)
    val keptHour = osm?.let(keptHours::get)
    val hour = openingHours ?: details?.openingHours ?: keptHour
    val askedPlugs = place.askedPlugs || (osm != null && osm in keptAskedPlugs)
    val usesKeptHour = openingHours == null && details?.openingHours == null && keptHour != null
    val usesKept = merged != place.facts || usesKeptHour || askedPlugs != place.askedPlugs
    val category =
        if (place.source == PlaceSource.Coordinates) {
            place.category
        } else {
            stopCategoryLabel(place.category, merged) ?: place.category
        }
    val nextPlace =
        if (merged == place.facts && askedPlugs == place.askedPlugs && category == place.category) {
            place
        } else {
            place.copy(facts = merged, askedPlugs = askedPlugs, category = category)
        }
    return if (nextPlace === place && hour == openingHours && details == osmDetails) {
        this
    } else {
        copy(place = nextPlace, openingHours = hour, osmDetails = details, fromMapData = fromMapData || usesKept)
    }
}

internal fun attachChargerStatus(
    rows: List<SearchResult>,
    index: ChargerStatusIndex?,
    viewBox: GeoBox?,
    appendUnmatched: Boolean,
    precomputed: SearchRanking.PrecomputedChargerMatches? = null,
): List<SearchResult> {
    if (precomputed == null && (index == null || index.size == 0)) return rows
    val matched =
        precomputed
            ?: SearchRanking.precomputeChargerMatches(rows, index, viewBox, appendUnmatched)
            ?: return rows
    val enriched =
        rows.map { row ->
            if (!row.isChargingStation && row.place.source != PlaceSource.ChargerStatus) {
                row
            } else {
                val status = matched.matchedByOsmKey[row.place.uri]
                if (row.chargerStatus == status && row.chargerStatusResolved) {
                    row
                } else {
                    row.copy(chargerStatus = status, chargerStatusResolved = true)
                }
            }
        }
    if (!appendUnmatched || matched.unmatchedChargerRows.isEmpty()) return enriched
    return enriched + matched.unmatchedChargerRows
}

internal fun SearchResult.matchesChargerFilter(filters: SearchFilters): Boolean {
    if (!filters.hasChargerFilter) return true
    val status = chargerStatus
    if (filters.availableOnly) {
        return status?.matchesFilter(filters.chargerPlug, filters.minPowerKw, availableOnly = true) == true
    }
    return osmDetails?.matchesChargerFilter(filters.chargerPlug, filters.minPowerKw) == true ||
        status?.matchesFilter(filters.chargerPlug, filters.minPowerKw, availableOnly = false) == true
}

/**
 * Row summary for charging, fuel, or motorhome results, enriching missing OSM sockets/operator
 * from matched live charger data when available.
 */
internal fun SearchResult.rowDetailsSummary(
    includeMissingPlug: Boolean,
    includeFuels: Boolean = true,
    includeOvernightAmenities: Boolean = true,
    unit: DistanceUnit,
): String? {
    val status = chargerStatus
    val baseOsm = osmDetails
    val effectiveOsm =
        if (status != null && (baseOsm == null || baseOsm.sockets.isEmpty())) {
            val sockets = status.toOsmSockets()
            baseOsm?.copy(
                operator = baseOsm.operator ?: status.operator,
                sockets = sockets,
            ) ?: buildMap {
                status.operator?.let { put("operator", it) }
                sockets.firstOrNull()?.let { put("socket:${it.key}", (it.count ?: 1).toString()) }
            }.let(OsmDetails::from)?.copy(sockets = sockets)
        } else {
            baseOsm
        }
    return to.pubky.maps.place.placeDetailsSummaryText(
        place.title,
        isChargingStation,
        isFuelStation,
        isMotorhomePlace,
        effectiveOsm,
        includeMissingPlug && status == null,
        includeFuels = includeFuels,
        includeOvernightAmenities = includeOvernightAmenities,
        unit = unit,
    )
}

private fun SearchResult.isMissingChargerData(filters: SearchFilters): Boolean {
    if (!filters.hasChargerFilter) return false
    if (!isChargingStation && osmDetails?.sockets.isNullOrEmpty() && chargerStatus == null) return false
    return if (filters.availableOnly) {
        val osmAllowsPlugPower =
            (filters.chargerPlug == null && filters.minPowerKw == null) ||
                osmDetails == null ||
                osmDetails.matchesChargerFilter(filters.chargerPlug, filters.minPowerKw) ||
                osmDetails.isMissingChargerFilterData(filters.chargerPlug, filters.minPowerKw)
        chargerStatus == null && osmAllowsPlugPower
    } else {
        chargerStatus == null && (osmDetails?.isMissingChargerFilterData(filters.chargerPlug, filters.minPowerKw) ?: true)
    }
}

private fun hasMissingPlugPower(
    unknownRows: List<SearchResult>,
    filters: SearchFilters,
): Boolean {
    if (filters.chargerPlug == null && filters.minPowerKw == null) return false
    return unknownRows.any { row ->
        row.chargerStatus == null &&
            (row.osmDetails?.isMissingChargerFilterData(filters.chargerPlug, filters.minPowerKw) ?: true)
    }
}

private fun List<SearchResult>.applyChargerFilter(filters: SearchFilters): List<SearchResult> =
    if (!filters.hasChargerFilter) {
        this
    } else {
        filter { it.matchesChargerFilter(filters) }
    }

private val OVERNIGHT_TOURISM_VALUES = setOf("caravan_site", "camp_site")
private val VEHICLE_SIZED_AMENITIES = setOf("parking", "sanitary_dump_station", "water_point")
private val VEHICLE_PARKING_CATEGORY_LABELS = setOf("parking", "parking facility")

/** [categoryOf]'s labels for `highway=rest_area`, `highway=services`, `place=farm` and `landuse=farmyard`. */
private val VEHICLE_STOP_CATEGORY_LABELS = setOf("rest area", "services", "farm", "farmyard")
private val MOTORHOME_STOP_VALUES = setOf("yes", "designated", "permissive")

private val CAMPSITE_CATEGORY_LABELS = setOf("campsite", "camp site", "tourism/camp_site")
private val OVERNIGHT_CATEGORY_LABELS =
    setOf("caravan site", "motorhome site", "tourism/caravan_site") + CAMPSITE_CATEGORY_LABELS

private fun rawSeasonalFromDisplay(display: String?): String? =
    when {
        display == null -> null
        display == "Open all year" -> "no"
        display == "Seasonal" -> "yes"
        display.startsWith("Open in ") -> display.removePrefix("Open in ")
        display.startsWith("Season: ") -> display.removePrefix("Season: ")
        else -> null
    }

/** True when [this] satisfies every active flag in [filters] at [clock]. */
internal fun SearchResult.matchesOvernightFilter(
    filters: OvernightFilters,
    clock: PlaceClock = defaultPlaceClock(),
): Boolean {
    if (!filters.active) return true
    val details = osmDetails ?: OsmDetails.from(place.facts)
    if (filters.free && details?.isFreeFee != true) return false
    if (filters.power && details?.hasPowerSupply != true) return false
    val isStandaloneWaterPoint =
        "water_point" in place.facts.osmTagValues("amenity") && details?.waterPoint == null
    if (filters.water && details?.hasWaterPoint != true && !isStandaloneWaterPoint) return false
    val isStandaloneDumpStation =
        "sanitary_dump_station" in place.facts.osmTagValues("amenity") && details?.dumpStation == null
    if (filters.dump && details?.hasDumpStation != true && !isStandaloneDumpStation) return false
    if (filters.toilets && details?.hasToilets != true) return false
    if (filters.showers && details?.hasShower != true) return false
    if (filters.dogs && details?.allowsDogs != true) return false
    if (filters.laundry && details?.hasLaundry != true) return false
    if (filters.quiet && stay?.quiet != SleptQuiet.Quiet) return false
    if (filters.nature && stay?.surroundings != SleptSurroundings.InNature && details?.isBackcountry != true) return false
    if (filters.noCampsites && isCampsitePlace()) return false
    if (filters.openNow || filters.allYear) {
        val hours = openingHours ?: details?.openingHours ?: place.facts["opening_hours"]
        val seasonal = place.facts["seasonal"] ?: rawSeasonalFromDisplay(details?.season)
        if (filters.allYear && !isOpenAllYear(hours, seasonal)) return false
        if (filters.openNow && !isOvernightOpenOrInSeason(hours, seasonal, place.point, clock)) return false
    }
    return true
}

/**
 * True when a site says it is open the whole year: `seasonal=no` (or another of [SEASON_ALL_YEAR_VALUES]), or no
 * `seasonal` (or one that says nothing, such as `unknown`) and `opening_hours=24/7`. A site that
 * says nothing is left out.
 */
internal fun isOpenAllYear(
    hours: String?,
    seasonal: String?,
): Boolean {
    val season = seasonal?.trim()?.lowercase()?.takeUnless { it.isEmpty() || it in IGNORED_DETAIL_VALUES }
    if (season != null) return season in SEASON_ALL_YEAR_VALUES
    return hours?.trim() == "24/7"
}

internal fun List<SearchResult>.applyOvernightFilter(
    filters: OvernightFilters,
    clock: PlaceClock = defaultPlaceClock(),
): List<SearchResult> = if (!filters.active) this else filter { it.matchesOvernightFilter(filters, clock) }

/** Combines persisted [keptFacts] with facts already carried by [offline] elements (such as Overpass answers). */
internal fun mergeFactsByOsm(
    keptFacts: Map<OsmId, Map<String, String>>,
    offline: List<OfflinePlace>,
): Map<OsmId, Map<String, String>> {
    val offlineFacts =
        buildMap<OsmId, Map<String, String>>(offline.size) {
            for (place in offline) {
                val osm = place.osm ?: continue
                if (place.facts.isEmpty()) continue
                val prev = get(osm)
                put(osm, if (prev == null) place.facts else place.facts + prev)
            }
        }
    if (offlineFacts.isEmpty()) return keptFacts
    return buildMap(keptFacts.size + offlineFacts.size) {
        putAll(keptFacts)
        for ((osm, facts) in offlineFacts) {
            val prev = get(osm)
            put(osm, if (prev == null) facts else prev + facts)
        }
    }
}

/** The Pinakes cards [category]'s tag rules and required facts admit. */
internal fun List<PinakesPlace>.pinakesAdmittedBy(
    category: SearchCategory,
    keptFacts: Map<OsmId, Map<String, String>>,
): List<PinakesPlace> {
    if (category.tagFacts.isEmpty() && category.requiredFacts.isEmpty()) return this
    val tagPairs = category.normalizedTagPairs()
    return filter { card ->
        val facts = card.osm?.let(keptFacts::get).orEmpty()
        val osmTag = pinakesOsmTag(card, facts, category)
        if (!category.admits(osmTag?.first, osmTag?.second, facts)) return@filter false
        if (category.requiredFacts.isEmpty()) {
            true
        } else {
            osmTag != null &&
                matchesCategoryTag(osmTag.first, osmTag.second, tagPairs) &&
                category.admitsRequiredFacts(facts)
        }
    }
}

private fun SearchCategory.normalizedTagPairs(): Set<Pair<String, String>> = tags.mapTo(HashSet(tags.size)) { it.normalizedPair() }

private fun matchesCategoryTag(
    key: String?,
    value: String?,
    categoryTagPairs: Set<Pair<String, String>>,
): Boolean {
    if (key == null || value == null || categoryTagPairs.isEmpty()) return false
    val normalizedKey = key.trim().lowercase()
    return value.osmTagValues().any { (normalizedKey to it) in categoryTagPairs }
}

private fun PinakesPlace.effectiveTypePath(): List<String> = typePath.ifEmpty { listOfNotNull(type) }

private fun placeKindOf(card: PinakesPlace): PlaceKind = placeKindOf(card.effectiveTypePath())

private fun pinakesOsmTag(
    card: PinakesPlace,
    facts: Map<String, String>,
    category: SearchCategory,
): Pair<String, String>? {
    for (normalized in category.normalizedRuleTags) {
        val values = facts.osmTagValues(normalized.key)
        if (normalized.value in values) {
            return normalized.key to values.joinToString(";")
        }
    }
    val path = card.effectiveTypePath()
    val schemaTag =
        when {
            "RVPark" in path -> "tourism" to "caravan_site"
            "Campground" in path -> "tourism" to "camp_site"
            "ParkingFacility" in path -> "amenity" to "parking"
            "GasStation" in path -> "amenity" to "fuel"
            else -> null
        }
    if (schemaTag != null && schemaTag in category.normalizedRulePairs) {
        return schemaTag
    }
    facts.osmTagValues("tourism").takeIf { it.isNotEmpty() }?.let { return "tourism" to it.joinToString(";") }
    facts.osmTagValues("amenity").takeIf { it.isNotEmpty() }?.let { return "amenity" to it.joinToString(";") }
    return schemaTag
}

/** The places of [category] its tag rules admit ([SearchCategory.admits]), preferring merged fresh facts over stale offline ones. */
internal fun List<OfflinePlace>.admittedBy(
    category: SearchCategory,
    keptFacts: Map<OsmId, Map<String, String>>,
): List<OfflinePlace> =
    if (category.tagFacts.isEmpty()) {
        this
    } else {
        filter { category.admits(it.key, it.value, it.facts + it.osm?.let(keptFacts::get).orEmpty()) }
    }

/** The Photon answers [category]'s tag rules admit; a place Photon gives no fact of passes only rules that ask none. */
internal fun List<PhotonPlace>.photonAdmittedBy(
    category: SearchCategory,
    keptFacts: Map<OsmId, Map<String, String>>,
): List<PhotonPlace> =
    if (category.tagFacts.isEmpty()) {
        this
    } else {
        filter { category.admits(it.osmKey, it.osmValue, it.osm?.let(keptFacts::get).orEmpty()) }
    }

/**
 * Whether [this] carries every fact of [requiredFacts]: the key with a value (an empty set asks only
 * for one), one of the allowed values in its `;` list, and no `no` there unless `no` is allowed, so a
 * mixed `motorhome=yes;no` or `fuel:lpg=yes;no` does not count as a yes.
 */
internal fun Map<String, String>.matchesRequiredFacts(requiredFacts: Map<String, Set<String>>): Boolean {
    if (requiredFacts.isEmpty()) return true
    return requiredFacts.all { (key, allowed) ->
        val factValues = osmTagValues(key)
        if (factValues.isEmpty()) return@all false
        if (allowed.isEmpty()) return@all true
        val wanted = normalizeFactValues(allowed)
        if (wanted.isEmpty()) return@all false
        (NO_VALUE !in factValues || NO_VALUE in wanted) && wanted.any { it in factValues }
    }
}

/** Faster path for [matchesRequiredFacts] when [requiredFacts] was already normalized by [normalizeRequiredFacts]. */
internal fun Map<String, String>.matchesNormalizedRequiredFacts(requiredFacts: Map<String, Set<String>>): Boolean {
    if (requiredFacts.isEmpty()) return true
    return requiredFacts.all { (key, wanted) ->
        val factValues = osmTagValues(key)
        if (factValues.isEmpty()) return@all false
        if (wanted.isEmpty()) return@all true
        (NO_VALUE !in factValues || NO_VALUE in wanted) && wanted.any { it in factValues }
    }
}

private const val NO_VALUE = "no"
