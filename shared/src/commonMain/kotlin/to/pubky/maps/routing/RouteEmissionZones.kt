package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.config.BundledAssetLoader
import to.pubky.maps.config.CritAirSticker
import to.pubky.maps.config.GermanPlate
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.RegisteredCityZone
import to.pubky.maps.config.SpanishDgtLabel
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.BoundaryPolygon
import to.pubky.maps.place.BoundaryRing
import to.pubky.maps.place.OpeningSchedule
import to.pubky.maps.place.OpeningStatus
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.parseBoundaryBounds
import to.pubky.maps.place.parseBoundaryRing
import to.pubky.maps.place.placeTimeZone
import to.pubky.maps.search.distanceMeters
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/** Transitional Euro-class exemption window on an emission zone (e.g. Dutch NDW `vac_end`). */
data class EuroExemption(
    val minEuro: Int,
    val validFrom: String = "",
    val validTo: String = "",
)

/** One bundled low emission zone or urban congestion/toll boundary with official or OSM rules. */
class EmissionZone internal constructor(
    val id: String,
    val country: String,
    val name: String,
    val isToll: Boolean,
    val unknownRule: Boolean,
    val vanOnly: Boolean,
    val zeroEmissionOnly: Boolean,
    val chargeNonCompliantOnly: Boolean,
    val permitNonCompliantOnly: Boolean,
    val dieselMinEuro: Int?,
    val petrolMinEuro: Int?,
    val otherMinEuro: Int?,
    val sticker: String,
    val weightMinTonnes: Double?,
    val charge: String,
    val hours: String,
    val validFrom: String,
    val validTo: String,
    val source: String,
    val checkedDate: String,
    val url: String,
    val ruleNote: String,
    val exemptions: List<EuroExemption>,
    internal val polygons: List<BoundaryPolygon>,
    /** True when a vehicle of exactly [weightMinTonnes] is inside the rule (Atlas ZBE's `mmaMinimaKg`). */
    val weightMinInclusive: Boolean = false,
    /** Heaviest vehicle the rules apply to, inclusive (London ULEZ: up to and including 3.5 t). */
    val weightMaxTonnes: Double? = null,
) {
    constructor(
        id: String,
        country: String,
        name: String,
        isToll: Boolean = false,
        unknownRule: Boolean = false,
        vanOnly: Boolean = false,
        zeroEmissionOnly: Boolean = false,
        chargeNonCompliantOnly: Boolean = false,
        permitNonCompliantOnly: Boolean = false,
        dieselMinEuro: Int? = null,
        petrolMinEuro: Int? = null,
        otherMinEuro: Int? = null,
        sticker: String = "",
        weightMinTonnes: Double? = null,
        charge: String = "",
        hours: String = "",
        validFrom: String = "",
        validTo: String = "",
        source: String = "",
        checkedDate: String = "",
        url: String = "",
        ruleNote: String = "",
        exemptions: List<EuroExemption> = emptyList(),
        weightMinInclusive: Boolean = false,
        weightMaxTonnes: Double? = null,
    ) : this(
        id = id,
        country = country,
        name = name,
        isToll = isToll,
        unknownRule = unknownRule,
        vanOnly = vanOnly,
        zeroEmissionOnly = zeroEmissionOnly,
        chargeNonCompliantOnly = chargeNonCompliantOnly,
        permitNonCompliantOnly = permitNonCompliantOnly,
        dieselMinEuro = dieselMinEuro,
        petrolMinEuro = petrolMinEuro,
        otherMinEuro = otherMinEuro,
        sticker = sticker,
        weightMinTonnes = weightMinTonnes,
        charge = charge,
        hours = hours,
        validFrom = validFrom,
        validTo = validTo,
        source = source,
        checkedDate = checkedDate,
        url = url,
        ruleNote = ruleNote,
        exemptions = exemptions,
        polygons = emptyList(),
        weightMinInclusive = weightMinInclusive,
        weightMaxTonnes = weightMaxTonnes,
    )

    /** Approximate centre of the zone's first polygon for local timezone / hours checks. */
    val center: GeoPoint?
        get() =
            polygons.firstOrNull()?.let { p ->
                GeoPoint((p.south + p.north) * 0.5, (p.west + p.east) * 0.5)
            }
}

/** Severity of a route emission zone notice on the Car route sheet. */
enum class EmissionZoneSeverity {
    /** Vehicle is banned from entering under current rules/hours (shown in error colour). */
    Blocked,

    /** Sticker, toll, out-of-hours, or inner-zone advisory (shown in muted note colour). */
    Note,

    /** Zone lacks structured rules in data or vehicle emission class is unknown (never shown as allowed). */
    Check,
}

/** How the planned route interacts spatially with the zone boundary. */
enum class ZoneCrossing {
    Crosses,
    EndsInZone,
    StartsInZone,
}

/** Detail record for one matched [EmissionZone], displayed when the user taps a route warning line. */
data class RouteEmissionZoneDetail(
    val zone: EmissionZone,
    val shortName: String,
    val crossing: ZoneCrossing,
    val severity: EmissionZoneSeverity,
    val ruleText: String,
    val hoursText: String?,
    val outOfHours: Boolean,
    val needsEmissionClassAction: Boolean,
)

/** One clickable line displayed on the Car route summary for matched low emission or urban-toll zones. */
data class RouteEmissionZoneWarning(
    val severity: EmissionZoneSeverity,
    val line: String,
    val details: List<RouteEmissionZoneDetail>,
    val needsEmissionClassAction: Boolean,
)

/**
 * Loads and caches the bundled offline low emission zone boundaries (`routing/lez.tsv.gz`) off the
 * main thread, matching [PlaceTimeZones]'s loading pattern.
 */
object EmissionZoneStore {
    private const val ASSET_PATH = "routing/lez.tsv.gz"

    private val loader = BundledAssetLoader(ASSET_PATH, ::parse)

    /** Increments once bundled emission zones finish loading so map layers and status notices refresh. */
    val version: StateFlow<Int> get() = loader.version

    /** Whether bundled zones have finished loading into memory. */
    val isLoaded: Boolean get() = loader.isLoaded

    /** Returns already-loaded zones without blocking, or empty list while loading. */
    fun currentZones(): List<EmissionZone> = loader.current().orEmpty()

    suspend fun ensureLoaded(io: CoroutineDispatcher = Dispatchers.IO) = loader.ensureLoaded(io)

    @TestOnlyReset
    internal fun clearLoadedForTest() = loader.clearForTest()

    /** Parses the TSV format written by `scripts/lez/build-lez.py`. */
    internal fun parse(text: String): List<EmissionZone> {
        val result = ArrayList<EmissionZone>(240)
        var meta: List<String>? = null
        var curOuter: BoundaryRing? = null
        var curBounds: FloatArray? = null
        var curHoles = ArrayList<BoundaryRing>()
        var curPolygons = ArrayList<BoundaryPolygon>()

        fun flushPolygon() {
            val outer = curOuter
            val b = curBounds
            val holes = curHoles
            curOuter = null
            curBounds = null
            curHoles = ArrayList()
            if (outer != null && b != null) {
                curPolygons += BoundaryPolygon(b[0], b[1], b[2], b[3], outer, holes)
            }
        }

        fun flushZone() {
            flushPolygon()
            val m = meta
            val polys = curPolygons
            meta = null
            curPolygons = ArrayList()
            if (m == null || polys.isEmpty() || m.size < 18) return
            val flags =
                m[5]
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            result +=
                EmissionZone(
                    id = m[1],
                    country = m[2],
                    name = m[3],
                    isToll = m[4] == "toll",
                    unknownRule = "unknown" in flags,
                    vanOnly = "van_only" in flags,
                    zeroEmissionOnly = "zero_emission" in flags,
                    chargeNonCompliantOnly = "charge_non_compliant" in flags,
                    permitNonCompliantOnly = "permit_non_compliant" in flags,
                    dieselMinEuro = m[6].toIntOrNull(),
                    petrolMinEuro = m[7].toIntOrNull(),
                    otherMinEuro = m[8].toIntOrNull(),
                    sticker = m[9],
                    weightMinTonnes = m[10].toDoubleOrNull(),
                    charge = m[11],
                    hours = m[12],
                    validFrom = m[13],
                    validTo = m[14],
                    source = m[15],
                    checkedDate = m[16],
                    url = m[17],
                    ruleNote = m.getOrElse(18) { "" },
                    exemptions = parseEuroExemptions(m.getOrElse(19) { "" }),
                    polygons = polys,
                    weightMinInclusive = "weight_min_inclusive" in flags,
                    weightMaxTonnes = m.getOrElse(20) { "" }.toDoubleOrNull(),
                )
        }

        for (line in text.lineSequence()) {
            if (line.isEmpty() || line.startsWith("#")) continue
            when {
                line.startsWith("Z\t") -> {
                    flushZone()
                    meta = line.split('\t')
                }

                line.startsWith("P\t") -> {
                    flushPolygon()
                    val secondTab = line.indexOf('\t', 2)
                    if (secondTab > 2) {
                        val b = parseBoundaryBounds(line.substring(2, secondTab))
                        val ring = parseBoundaryRing(line.substring(secondTab + 1))
                        if (b != null && ring != null) {
                            curBounds = b
                            curOuter = ring
                        }
                    }
                }

                line.startsWith("H\t") -> {
                    parseBoundaryRing(line.substring(2))?.let { curHoles += it }
                }
            }
        }
        flushZone()
        return result
    }
}

/** Compliance state of one [EmissionZone] on the optional map layer for the current vehicle. */
enum class EmissionZoneMapCompliance {
    /** Vehicle is currently banned from entering this zone. */
    Blocked,

    /** Sticker, toll, active-hours check, or vehicle weight/fuel check applies. */
    CheckOrNote,

    /** Vehicle meets the zone's requirements or the rule only restricts heavier/commercial classes. */
    Allowed,
}

/** Evaluated map-layer metadata and detail dialog payload for one active [EmissionZone]. */
data class MapEmissionZoneDetail(
    val zone: EmissionZone,
    val compliance: EmissionZoneMapCompliance,
    val detail: RouteEmissionZoneDetail,
)

/**
 * Checks [route] locally against [zones] for [vehicle] using [nowAtPoint] and the route's estimated
 * travel time at each zone for active hours and date windows. Returns warnings ordered by severity
 * (blocked first when proven for the vehicle and drive window, otherwise Check or Note) without
 * any network request.
 */
fun evaluateRouteEmissionZones(
    route: Route,
    vehicle: VehicleProfile,
    zones: List<EmissionZone>,
    nowAtPoint: (GeoPoint) -> LocalDateTime = { pt ->
        PlaceClock(Clock.System.now(), TimeZone.currentSystemDefault()).at(pt)
    },
): List<RouteEmissionZoneWarning> {
    if (zones.isEmpty() || route.points.size < 2) return emptyList()
    val pts = route.points
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    for (p in pts) {
        if (p.lon < minLon) minLon = p.lon
        if (p.lon > maxLon) maxLon = p.lon
        if (p.lat < minLat) minLat = p.lat
        if (p.lat > maxLat) maxLat = p.lat
    }

    val timeAtPoint = timeAtRoutePoints(route)
    val hasStuttgartInnerZone = zones.any { it.id == STUTTGART_INNER_ZONE_ID }
    val hits = ArrayList<ZoneHit>()
    for (zone in zones) {
        val weightMatch = matchVehicleKindAndWeight(zone, vehicle)
        if (weightMatch == WeightAndKindMatch.NotApplicable) continue
        if (!zoneOverlapsBox(zone, minLon, minLat, maxLon, maxLat)) continue
        val crossingInfo = routeCrossingInfo(pts, timeAtPoint, zone) ?: continue
        val center = zone.center ?: pts.last()
        val nowLocal = nowAtPoint(center)
        val tz = placeTimeZone(center) ?: TimeZone.currentSystemDefault()
        val nowInstant = nowLocal.toInstant(tz)
        val endLocal = (nowInstant + crossingInfo.endSeconds.seconds).toLocalDateTime(tz)
        val startIso = nowLocal.date.toString()
        val endIso = endLocal.date.toString()
        if (zone.validTo.isNotEmpty() && startIso > zone.validTo) continue
        if (zone.validFrom.isNotEmpty() && endIso < zone.validFrom) continue
        val dateValidityChanges =
            (zone.validFrom.isNotEmpty() && startIso < zone.validFrom && endIso >= zone.validFrom) ||
                (zone.validTo.isNotEmpty() && startIso <= zone.validTo && endIso > zone.validTo)
        hits +=
            ZoneHit(
                zone = zone,
                crossing = crossingInfo.crossing,
                nowLocal = nowLocal,
                endLocal = endLocal,
                dateValidityChanges = dateValidityChanges,
                needsWeightCheck = weightMatch == WeightAndKindMatch.NeedsWeightCheck,
                hasStuttgartInnerZone = hasStuttgartInnerZone,
            )
    }
    if (hits.isEmpty()) return emptyList()

    val warnings = ArrayList<RouteEmissionZoneWarning>()
    val pendingUnknownClassDetails = ArrayList<RouteEmissionZoneDetail>()

    for (hit in hits) {
        when (val outcome = evaluateSingleZoneHit(hit, vehicle)) {
            is ZoneHitOutcome.Warnings -> warnings += outcome.warnings
            is ZoneHitOutcome.PendingUnknownClass -> pendingUnknownClassDetails += outcome.detail
            ZoneHitOutcome.NotApplicable -> Unit
        }
    }

    if (pendingUnknownClassDetails.isNotEmpty()) {
        val endsZone = pendingUnknownClassDetails.firstOrNull { it.crossing == ZoneCrossing.EndsInZone }
        val line =
            when {
                pendingUnknownClassDetails.size == 1 && endsZone != null -> {
                    "Ends in ${endsZone.shortName} — set emission class to check"
                }

                pendingUnknownClassDetails.size == 1 -> {
                    "Crosses ${pendingUnknownClassDetails.first().shortName} — set emission class to check"
                }

                endsZone != null -> {
                    "Ends in ${endsZone.shortName} — set emission class to check (${pendingUnknownClassDetails.size} zones)"
                }

                else -> {
                    "Crosses ${pendingUnknownClassDetails.size} emission zones — set emission class to check"
                }
            }
        warnings +=
            RouteEmissionZoneWarning(
                severity = EmissionZoneSeverity.Check,
                line = line,
                details = pendingUnknownClassDetails,
                needsEmissionClassAction = true,
            )
    }

    return warnings.sortedWith(
        compareBy<RouteEmissionZoneWarning> { it.severity.ordinal }
            .thenBy { it.details.firstOrNull()?.crossing != ZoneCrossing.EndsInZone }
            .thenBy { it.line },
    )
}

/** True when any warning in this route evaluation is a [EmissionZoneSeverity.Blocked] ban. */
fun routeHasBlockedEmissionZone(warnings: List<RouteEmissionZoneWarning>): Boolean =
    warnings.any { it.severity == EmissionZoneSeverity.Blocked }

/** True when any warning in this route evaluation is [EmissionZoneSeverity.Blocked] or [EmissionZoneSeverity.Check]. */
fun routeHasBlockedOrCheckEmissionZone(warnings: List<RouteEmissionZoneWarning>): Boolean =
    warnings.any { it.severity == EmissionZoneSeverity.Blocked || it.severity == EmissionZoneSeverity.Check }

/**
 * Picks the primary car route (`0`) unless it crosses a [EmissionZoneSeverity.Blocked] zone and at
 * least one returned alternative has neither [EmissionZoneSeverity.Blocked] nor
 * [EmissionZoneSeverity.Check] warnings (and does not enter any of the primary route's blocked
 * zones), preferring a completely warning-free alternative first.
 */
fun selectPreferredCarRouteIndex(warningsByRoute: List<List<RouteEmissionZoneWarning>>): Int {
    if (warningsByRoute.size <= 1) return 0
    val primaryWarnings = warningsByRoute[0]
    if (!routeHasBlockedEmissionZone(primaryWarnings)) return 0
    val blockedPrimaryIds =
        primaryWarnings
            .filter { it.severity == EmissionZoneSeverity.Blocked }
            .flatMap { w -> w.details.map { it.zone.id } }
            .toSet()
    var firstNoteOnly: Int? = null
    for (i in 1 until warningsByRoute.size) {
        val candidate = warningsByRoute[i]
        if (routeHasBlockedOrCheckEmissionZone(candidate)) continue
        val hitsPrimaryBlocked =
            blockedPrimaryIds.isNotEmpty() &&
                candidate.any { w -> w.details.any { it.zone.id in blockedPrimaryIds } }
        if (hitsPrimaryBlocked) continue
        if (candidate.isEmpty()) return i
        if (firstNoteOnly == null) firstNoteOnly = i
    }
    return firstNoteOnly ?: 0
}

/**
 * True when [zone] has at least one valid polygon ring and its date window (`validFrom`..`validTo`)
 * includes today at [zone]'s centre, skipping time-zone lookups when neither bound is set.
 */
internal fun isEmissionZoneActiveToday(
    zone: EmissionZone,
    nowAtPoint: (GeoPoint) -> LocalDateTime = { pt ->
        PlaceClock(Clock.System.now(), TimeZone.currentSystemDefault()).at(pt)
    },
): Boolean {
    if (zone.polygons.none { it.outer.count >= 3 }) return false
    if (zone.validFrom.isEmpty() && zone.validTo.isEmpty()) return true
    val center = zone.center ?: return false
    val todayIso = nowAtPoint(center).date.toString()
    if (zone.validTo.isNotEmpty() && todayIso > zone.validTo) return false
    if (zone.validFrom.isNotEmpty() && todayIso < zone.validFrom) return false
    return true
}

/**
 * Returns the zone's local clock if [zone] has a geometry center and its date validity window
 * (`validFrom`..`validTo`) includes today at that location, or null for inactive phases.
 */
internal fun emissionZoneActiveLocalTime(
    zone: EmissionZone,
    nowAtPoint: (GeoPoint) -> LocalDateTime = { pt ->
        PlaceClock(Clock.System.now(), TimeZone.currentSystemDefault()).at(pt)
    },
): LocalDateTime? {
    val center = zone.center ?: return null
    val nowLocal = nowAtPoint(center)
    val todayIso = nowLocal.date.toString()
    if (zone.validTo.isNotEmpty() && todayIso > zone.validTo) return null
    if (zone.validFrom.isNotEmpty() && todayIso < zone.validFrom) return null
    return nowLocal
}

/**
 * Evaluates one [zone] for the optional map layer against [vehicle] at the zone's local clock
 * ([nowAtPoint]). Returns null for expired or not-yet-active future phases.
 */
fun evaluateMapEmissionZone(
    zone: EmissionZone,
    vehicle: VehicleProfile,
    hasStuttgartInnerZone: Boolean = EmissionZoneStore.currentZones().any { it.id == STUTTGART_INNER_ZONE_ID },
    nowAtPoint: (GeoPoint) -> LocalDateTime = { pt ->
        PlaceClock(Clock.System.now(), TimeZone.currentSystemDefault()).at(pt)
    },
): MapEmissionZoneDetail? {
    val nowLocal = emissionZoneActiveLocalTime(zone, nowAtPoint) ?: return null
    val shortName = shortZoneDisplayName(zone)
    val weightMatch = matchVehicleKindAndWeight(zone, vehicle)
    if (weightMatch == WeightAndKindMatch.NotApplicable) {
        val ruleDesc = zone.ruleNote.ifEmpty { "Applies to heavier or commercial vehicles." }
        return MapEmissionZoneDetail(
            zone = zone,
            compliance = EmissionZoneMapCompliance.Allowed,
            detail =
                RouteEmissionZoneDetail(
                    zone = zone,
                    shortName = shortName,
                    crossing = ZoneCrossing.Crosses,
                    severity = EmissionZoneSeverity.Note,
                    ruleText = ruleDesc,
                    hoursText = zone.hours.takeIf { it.isNotEmpty() },
                    outOfHours = false,
                    needsEmissionClassAction = false,
                ),
        )
    }
    val hit =
        ZoneHit(
            zone = zone,
            crossing = ZoneCrossing.Crosses,
            nowLocal = nowLocal,
            endLocal = nowLocal,
            dateValidityChanges = false,
            needsWeightCheck = weightMatch == WeightAndKindMatch.NeedsWeightCheck,
            hasStuttgartInnerZone = hasStuttgartInnerZone,
        )
    val hoursEval = evaluateZoneHours(zone.hours, nowLocal, nowLocal)
    val outOfHours = hoursEval == HoursEvaluation.OutOfHours
    return when (val outcome = evaluateSingleZoneHit(hit, vehicle)) {
        ZoneHitOutcome.NotApplicable -> {
            MapEmissionZoneDetail(
                zone = zone,
                compliance = EmissionZoneMapCompliance.Allowed,
                detail =
                    RouteEmissionZoneDetail(
                        zone = zone,
                        shortName = shortName,
                        crossing = ZoneCrossing.Crosses,
                        severity = EmissionZoneSeverity.Note,
                        ruleText = zone.ruleNote.ifEmpty { "Applies to other vehicle classes." },
                        hoursText = zone.hours.takeIf { it.isNotEmpty() },
                        outOfHours = outOfHours,
                        needsEmissionClassAction = false,
                    ),
            )
        }

        is ZoneHitOutcome.PendingUnknownClass -> {
            MapEmissionZoneDetail(
                zone = zone,
                compliance = EmissionZoneMapCompliance.CheckOrNote,
                detail = outcome.detail,
            )
        }

        is ZoneHitOutcome.Warnings -> {
            val top =
                outcome.warnings
                    .minByOrNull { it.severity.ordinal }
                    ?.details
                    ?.firstOrNull()
            if (top == null) {
                MapEmissionZoneDetail(
                    zone = zone,
                    compliance = EmissionZoneMapCompliance.Allowed,
                    detail =
                        RouteEmissionZoneDetail(
                            zone = zone,
                            shortName = shortName,
                            crossing = ZoneCrossing.Crosses,
                            severity = EmissionZoneSeverity.Note,
                            ruleText = zone.ruleNote.ifEmpty { "Your vehicle meets this zone's requirements." },
                            hoursText = zone.hours.takeIf { it.isNotEmpty() },
                            outOfHours = outOfHours,
                            needsEmissionClassAction = false,
                        ),
                )
            } else {
                val compliance =
                    if (top.severity == EmissionZoneSeverity.Blocked) {
                        EmissionZoneMapCompliance.Blocked
                    } else {
                        EmissionZoneMapCompliance.CheckOrNote
                    }
                MapEmissionZoneDetail(zone = zone, compliance = compliance, detail = top)
            }
        }
    }
}

private sealed interface ZoneHitOutcome {
    data object NotApplicable : ZoneHitOutcome

    data class PendingUnknownClass(
        val detail: RouteEmissionZoneDetail,
    ) : ZoneHitOutcome

    data class Warnings(
        val warnings: List<RouteEmissionZoneWarning>,
    ) : ZoneHitOutcome
}

private fun evaluateSingleZoneHit(
    hit: ZoneHit,
    vehicle: VehicleProfile,
): ZoneHitOutcome {
    val zone = hit.zone
    val crossing = hit.crossing
    val shortName = shortZoneDisplayName(zone)
    val hoursEval = evaluateZoneHours(zone.hours, hit.nowLocal, hit.endLocal)
    val outOfHours = hoursEval == HoursEvaluation.OutOfHours

    if (hit.needsWeightCheck) {
        val warning =
            if (!hit.dateValidityChanges && outOfHours && zone.hours.isNotEmpty()) {
                outsideActiveHoursWarning(
                    zone = zone,
                    shortName = shortName,
                    crossing = crossing,
                    ruleText = weightCheckRuleText(zone),
                    needsEmissionClassAction = true,
                )
            } else {
                buildWarning(
                    zone = zone,
                    shortName = shortName,
                    crossing = crossing,
                    severity = EmissionZoneSeverity.Check,
                    line = "Check $shortName — weight in My vehicle decides",
                    ruleText = weightCheckRuleText(zone),
                    outOfHours = outOfHours,
                    needsEmissionClassAction = true,
                )
            }
        return ZoneHitOutcome.Warnings(listOf(warning))
    }

    if (zone.isToll) {
        return ZoneHitOutcome.Warnings(listOf(evaluateTollZone(zone, shortName, crossing, hoursEval, hit.dateValidityChanges)))
    }
    // A label set in My vehicle decides before the engine: a car with a plug and the C label is not
    // waved through an ECO zone, and an explicit None label blocks even on unknown-flagged ECO
    // zones without a local permit/parking path or a warning phase. Without a label, an electric or
    // hydrogen car enters.
    if (zone.country == "ES" && zone.sticker == "es_dgt:ECO") {
        dgtEcoLabelOutcome(hit, vehicle, shortName, hoursEval)?.let { return it }
    }
    if (zone.country == "ES" && zone.sticker == "es_dgt:0" && !zone.unknownRule && !zone.zeroEmissionOnly) {
        return dgtZeroLabelOutcome(hit, vehicle, shortName, hoursEval)
    }
    if (zone.unknownRule) {
        val ruleText = zone.ruleNote.ifEmpty { "No detailed rules in data — check local regulations before entering." }
        val warning =
            if (!hit.dateValidityChanges && outOfHours && zone.hours.isNotEmpty()) {
                outsideActiveHoursWarning(
                    zone = zone,
                    shortName = shortName,
                    crossing = crossing,
                    ruleText = ruleText,
                )
            } else {
                buildWarning(
                    zone = zone,
                    shortName = shortName,
                    crossing = crossing,
                    severity = EmissionZoneSeverity.Check,
                    line = "Check the rules for $shortName",
                    ruleText = ruleText,
                    outOfHours = outOfHours,
                )
            }
        return ZoneHitOutcome.Warnings(listOf(warning))
    }

    val critReq =
        if (zone.sticker.startsWith("crit_air:")) {
            resolveCritAirRequirement(zone.sticker, vehicle)
        } else {
            null
        }
    if (critReq is CritAirRequirement.NotApplicable &&
        !zone.hasEuroOrZevThreshold() &&
        !zone.hasChargeOrPermitRule()
    ) {
        return ZoneHitOutcome.NotApplicable
    }
    if (critReq is CritAirRequirement.NeedsWeightCheck) {
        val bestHeld = vehicle.bestCritAirLevel()
        val satisfiesAll = bestHeld != null && critReq.maxStrictestLevel != null && bestHeld <= critReq.maxStrictestLevel
        val warnings =
            if (!satisfiesAll) {
                val ruleText = zone.ruleNote.ifEmpty { "Set your vehicle weight in My vehicle to check this zone." }
                val warning =
                    if (!hit.dateValidityChanges && outOfHours && zone.hours.isNotEmpty()) {
                        outsideActiveHoursWarning(
                            zone = zone,
                            shortName = shortName,
                            crossing = crossing,
                            ruleText = ruleText,
                            needsEmissionClassAction = true,
                        )
                    } else {
                        buildWarning(
                            zone = zone,
                            shortName = shortName,
                            crossing = crossing,
                            severity = EmissionZoneSeverity.Check,
                            line = "Check the rules for $shortName — set weight in My vehicle",
                            ruleText = ruleText,
                            outOfHours = outOfHours,
                            needsEmissionClassAction = true,
                        )
                    }
                listOf(warning)
            } else {
                emptyList()
            }
        return ZoneHitOutcome.Warnings(warnings)
    }

    val hasChargeOrPermitRule = zone.hasChargeOrPermitRule()
    val stickerOnlyZone =
        !zone.hasEuroOrZevThreshold() &&
            !hasChargeOrPermitRule &&
            zone.sticker.isNotEmpty()
    val hasRelevantSticker =
        (zone.sticker == "de_green" && (vehicle.germanSticker != null || vehicle.hasGermanStickerExemption())) ||
            (zone.sticker.startsWith("crit_air:") && vehicle.critAirSticker != null) ||
            (zone.sticker.startsWith("es_dgt:") && vehicle.spanishDgtLabel != null)
    val coversStickerIfAny = zone.sticker.isEmpty() || hasRelevantSticker
    val knownNonZeroZeroEmissionOnly =
        zone.zeroEmissionOnly &&
            zone.exemptions.isEmpty() &&
            zone.dieselMinEuro == null &&
            zone.petrolMinEuro == null &&
            zone.otherMinEuro == null &&
            coversStickerIfAny &&
            (vehicle.isDiesel() || vehicle.isPetrol() || vehicle.isGas()) &&
            vehicle.spanishDgtLabel != SpanishDgtLabel.Zero
    val hasGermanExemptionForDeZone =
        zone.country == "DE" &&
            (vehicle.germanPlate == GermanPlate.Historic || vehicle.germanAnnex3Exempt) &&
            (zone.sticker.isEmpty() || zone.sticker == "de_green") &&
            !hasChargeOrPermitRule
    val hasSpanishLabel =
        zone.country == "ES" &&
            vehicle.spanishDgtLabel != null &&
            coversStickerIfAny &&
            (!hasChargeOrPermitRule || zone.sticker.startsWith("es_dgt:"))
    if (vehicle.emissionClass == null &&
        !vehicle.isElectricOrHydrogen() &&
        !(stickerOnlyZone && hasRelevantSticker) &&
        !knownNonZeroZeroEmissionOnly &&
        !hasGermanExemptionForDeZone &&
        !hasSpanishLabel
    ) {
        val ruleDesc = zone.ruleNote.ifEmpty { "Emission rules apply." }
        if (!hit.dateValidityChanges && outOfHours && zone.hours.isNotEmpty()) {
            return ZoneHitOutcome.Warnings(
                listOf(
                    outsideActiveHoursWarning(
                        zone = zone,
                        shortName = shortName,
                        crossing = crossing,
                        ruleText = ruleDesc,
                        needsEmissionClassAction = true,
                    ),
                ),
            )
        }
        return ZoneHitOutcome.PendingUnknownClass(
            RouteEmissionZoneDetail(
                zone = zone,
                shortName = shortName,
                crossing = crossing,
                severity = EmissionZoneSeverity.Check,
                ruleText = ruleDesc,
                hoursText = zone.hours.takeIf { it.isNotEmpty() },
                outOfHours = outOfHours,
                needsEmissionClassAction = true,
            ),
        )
    }

    return ZoneHitOutcome.Warnings(
        evaluateCompliantOrWarning(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            vehicle = vehicle,
            nowDateIso = hit.nowLocal.date.toString(),
            endDateIso = hit.endLocal.date.toString(),
            hoursEval = hoursEval,
            dateValidityChanges = hit.dateValidityChanges,
            critReq = (critReq as? CritAirRequirement.Required)?.level,
            hasStuttgartInnerZone = hit.hasStuttgartInnerZone,
        ),
    )
}

/**
 * A Spanish zone requiring DGT ECO or 0: a label set in My vehicle decides before the engine, also
 * for a car with a plug (and an explicit [SpanishDgtLabel.None] blocks even when `unknown` is set,
 * unless the zone notes a local permit or public garage parking exception or is in its warning
 * phase: the build marks both with `permit_non_compliant`). Without a label, a
 * battery or hydrogen car enters (it holds the 0 label), and any other vehicle shows a Check on
 * full-rules zones (while `unknown` ECO zones fall back to the generic `unknownRule` Check).
 */
private fun dgtEcoLabelOutcome(
    hit: ZoneHit,
    vehicle: VehicleProfile,
    shortName: String,
    hoursEval: HoursEvaluation,
): ZoneHitOutcome? {
    val zone = hit.zone
    val label = vehicle.spanishDgtLabel
    if (label == SpanishDgtLabel.Zero ||
        label == SpanishDgtLabel.Eco ||
        (label == null && vehicle.isElectricOrHydrogen())
    ) {
        return ZoneHitOutcome.NotApplicable
    }
    if (label == SpanishDgtLabel.None && !(zone.unknownRule && zone.allowsSpanishLocalPermitOrParking())) {
        return ZoneHitOutcome.Warnings(
            listOf(emissionBanWarning(zone, shortName, hit.crossing, "DGT label needed", hoursEval, hit.dateValidityChanges)),
        )
    }
    if (zone.unknownRule) return null
    if (label == null) {
        return missingDgtLabelCheckOutcome(hit, shortName, hoursEval, "DGT ECO or 0 label required")
    }
    return ZoneHitOutcome.Warnings(
        listOfNotNull(spanishLabelWarning(zone, shortName, hit.crossing, vehicle, label, hoursEval, hit.dateValidityChanges)),
    )
}

private fun EmissionZone.allowsSpanishLocalPermitOrParking(): Boolean =
    permitNonCompliantOnly ||
        "permit/parking" in ruleNote ||
        "public garages" in ruleNote

/**
 * A Spanish zone that only lets in the DGT 0 label: a label set in My vehicle decides, also for a car
 * with a plug (a plug-in hybrid with the ECO label is blocked, one with the 0 label enters). No label
 * set: a battery or hydrogen car enters (it holds the 0 label), any other car is a Check with the
 * label named.
 */
private fun dgtZeroLabelOutcome(
    hit: ZoneHit,
    vehicle: VehicleProfile,
    shortName: String,
    hoursEval: HoursEvaluation,
): ZoneHitOutcome {
    val zone = hit.zone
    val label = vehicle.spanishDgtLabel
    if (label == SpanishDgtLabel.Zero) return ZoneHitOutcome.NotApplicable
    if (label != null) {
        return ZoneHitOutcome.Warnings(
            listOf(emissionBanWarning(zone, shortName, hit.crossing, "DGT 0 label required", hoursEval, hit.dateValidityChanges)),
        )
    }
    if (vehicle.isElectricOrHydrogen()) return ZoneHitOutcome.NotApplicable
    return missingDgtLabelCheckOutcome(hit, shortName, hoursEval, "DGT 0 label required")
}

private fun missingDgtLabelCheckOutcome(
    hit: ZoneHit,
    shortName: String,
    hoursEval: HoursEvaluation,
    labelRequirement: String,
): ZoneHitOutcome {
    val zone = hit.zone
    val ruleText = zone.ruleNote.ifEmpty { labelRequirement }
    val warning =
        if (!hit.dateValidityChanges && hoursEval == HoursEvaluation.OutOfHours && zone.hours.isNotEmpty()) {
            outsideActiveHoursWarning(
                zone = zone,
                shortName = shortName,
                crossing = hit.crossing,
                ruleText = ruleText,
                needsEmissionClassAction = true,
            )
        } else {
            buildWarning(
                zone = zone,
                shortName = shortName,
                crossing = hit.crossing,
                severity = EmissionZoneSeverity.Check,
                line = "Check $shortName — $labelRequirement",
                ruleText = ruleText,
                outOfHours = hoursEval == HoursEvaluation.OutOfHours,
                needsEmissionClassAction = true,
            )
        }
    return ZoneHitOutcome.Warnings(listOf(warning))
}

private enum class HoursEvaluation {
    Active,
    OutOfHours,
    Check,
}

private data class ZoneCrossingInfo(
    val crossing: ZoneCrossing,
    val endSeconds: Double,
)

private data class ZoneHit(
    val zone: EmissionZone,
    val crossing: ZoneCrossing,
    val nowLocal: LocalDateTime,
    val endLocal: LocalDateTime,
    val dateValidityChanges: Boolean,
    val needsWeightCheck: Boolean = false,
    val hasStuttgartInnerZone: Boolean = false,
)

private enum class WeightAndKindMatch {
    Applies,
    NotApplicable,
    NeedsWeightCheck,
}

private fun parseEuroExemptions(encoded: String): List<EuroExemption> {
    if (encoded.isEmpty()) return emptyList()
    return encoded.split(',').mapNotNull { part ->
        val fields = part.split(':')
        val minEuro = fields.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
        EuroExemption(
            minEuro = minEuro,
            validFrom = fields.getOrNull(1).orEmpty(),
            validTo = fields.getOrNull(2).orEmpty(),
        )
    }
}

private fun matchVehicleKindAndWeight(
    zone: EmissionZone,
    vehicle: VehicleProfile,
): WeightAndKindMatch {
    if (zone.vanOnly && vehicle.kind != VehicleKind.Van) return WeightAndKindMatch.NotApplicable
    val minWeight = zone.weightMinTonnes
    val maxWeight = zone.weightMaxTonnes
    if (minWeight == null && maxWeight == null) return WeightAndKindMatch.Applies
    val weight = vehicle.weightTonnes
    if (weight != null) {
        val aboveMin =
            when {
                minWeight == null -> true
                zone.weightMinInclusive -> weight >= minWeight
                else -> weight > minWeight
            }
        val belowMax = maxWeight == null || weight <= maxWeight
        return if (aboveMin && belowMax) WeightAndKindMatch.Applies else WeightAndKindMatch.NotApplicable
    }
    // Without a weight a car counts as a car of up to 3.5 t; a motorhome or van may be heavier.
    return when (vehicle.kind) {
        VehicleKind.Car -> {
            when {
                minWeight != null && minWeight >= 3.5 -> WeightAndKindMatch.NotApplicable
                minWeight != null -> WeightAndKindMatch.NeedsWeightCheck
                else -> WeightAndKindMatch.Applies
            }
        }

        VehicleKind.Motorhome, VehicleKind.Van -> {
            WeightAndKindMatch.NeedsWeightCheck
        }
    }
}

private fun weightThresholdText(minWeight: Double): String {
    val asInt = minWeight.toInt()
    return if (minWeight == asInt.toDouble()) asInt.toString() else minWeight.toString()
}

private fun weightCheckRuleText(zone: EmissionZone): String {
    val minWeight = zone.weightMinTonnes
    val maxWeight = zone.weightMaxTonnes
    val threshold =
        when {
            minWeight != null && zone.weightMinInclusive -> "Applies from ${weightThresholdText(minWeight)} t"
            minWeight != null -> "Applies above ${weightThresholdText(minWeight)} t"
            maxWeight != null -> "Applies up to ${weightThresholdText(maxWeight)} t"
            else -> "Applies above weight limit"
        }
    return if (zone.ruleNote.isNotEmpty()) {
        "${zone.ruleNote} — weight in My vehicle decides."
    } else {
        "$threshold — weight in My vehicle decides."
    }
}

private fun zoneOverlapsBox(
    zone: EmissionZone,
    minLon: Double,
    minLat: Double,
    maxLon: Double,
    maxLat: Double,
): Boolean =
    zone.polygons.any { poly ->
        maxLon >= poly.west && minLon <= poly.east && maxLat >= poly.south && minLat <= poly.north
    }

private fun timeAtRoutePoints(route: Route): DoubleArray {
    val pts = route.points
    val n = pts.size
    val times = DoubleArray(n)
    if (n < 2 || route.seconds <= 0.0) return times

    val cumDist = DoubleArray(n)
    for (i in 1 until n) {
        cumDist[i] = cumDist[i - 1] + distanceMeters(pts[i - 1], pts[i])
    }

    val steps = route.steps
    if (steps.isNotEmpty()) {
        val totalStepSeconds = steps.sumOf { it.seconds.coerceAtLeast(0.0) }
        if (totalStepSeconds > 0.0) {
            val scale = route.seconds / totalStepSeconds
            var elapsed = 0.0
            for (k in steps.indices) {
                val startIdx = steps[k].shapeIndex.coerceIn(0, n - 1)
                val endIdx =
                    if (k + 1 < steps.size) {
                        steps[k + 1].shapeIndex.coerceIn(startIdx, n - 1)
                    } else {
                        n - 1
                    }
                val stepSec = steps[k].seconds.coerceAtLeast(0.0) * scale
                if (endIdx > startIdx) {
                    val segSpanDist = cumDist[endIdx] - cumDist[startIdx]
                    for (i in startIdx..endIdx) {
                        val frac =
                            if (segSpanDist > 0.0) {
                                (cumDist[i] - cumDist[startIdx]) / segSpanDist
                            } else {
                                (i - startIdx).toDouble() / (endIdx - startIdx).toDouble()
                            }
                        times[i] = elapsed + stepSec * frac
                    }
                }
                elapsed += stepSec
            }
            for (i in 1 until n) {
                if (times[i] < times[i - 1]) times[i] = times[i - 1]
            }
            times[n - 1] = route.seconds
            return times
        }
    }

    val totalDist = cumDist.last()
    for (i in 1 until n) {
        times[i] =
            if (totalDist > 0.0) {
                route.seconds * (cumDist[i] / totalDist)
            } else {
                route.seconds * (i.toDouble() / (n - 1).toDouble())
            }
    }
    return times
}

private fun routeCrossingInfo(
    pts: List<GeoPoint>,
    timeAtPoint: DoubleArray,
    zone: EmissionZone,
): ZoneCrossingInfo? {
    val end = pts.last()
    val endsIn = zone.polygons.any { it.strictlyContains(end.lon, end.lat) }
    val start = pts.first()
    val startsIn = zone.polygons.any { it.strictlyContains(start.lon, start.lat) }

    var maxSec = Double.NEGATIVE_INFINITY
    var hasCrossing = false
    for (i in 0 until pts.size - 1) {
        val a = pts[i]
        val b = pts[i + 1]
        val segDur = timeAtPoint[i + 1] - timeAtPoint[i]
        for (poly in zone.polygons) {
            val overlap = poly.segmentOverlapRange(a.lon, a.lat, b.lon, b.lat) ?: continue
            hasCrossing = true
            val exitSec = timeAtPoint[i] + overlap.second * segDur
            if (exitSec > maxSec) maxSec = exitSec
        }
    }

    return when {
        endsIn -> {
            ZoneCrossingInfo(
                crossing = ZoneCrossing.EndsInZone,
                endSeconds = timeAtPoint.last(),
            )
        }

        startsIn -> {
            ZoneCrossingInfo(
                crossing = ZoneCrossing.StartsInZone,
                endSeconds = if (hasCrossing) maxSec else 0.0,
            )
        }

        hasCrossing -> {
            ZoneCrossingInfo(
                crossing = ZoneCrossing.Crosses,
                endSeconds = maxSec,
            )
        }

        else -> {
            null
        }
    }
}

private fun evaluateHoursInterval(
    schedule: OpeningSchedule,
    now: LocalDateTime,
    arrival: LocalDateTime,
    assumeHoliday: Boolean,
): HoursEvaluation {
    val nowStatus = schedule.status(now, assumeHoliday)
    val arrStatus = schedule.status(arrival, assumeHoliday)
    if (nowStatus is OpeningStatus.Unknown || arrStatus is OpeningStatus.Unknown) return HoursEvaluation.Check
    val nowOpen = nowStatus is OpeningStatus.Open
    val arrOpen = arrStatus is OpeningStatus.Open
    if (nowOpen != arrOpen) return HoursEvaluation.Check
    if (nowStatus is OpeningStatus.Open && nowStatus.closesAt != null && nowStatus.closesAt <= arrival) {
        return HoursEvaluation.Check
    }
    if (nowStatus is OpeningStatus.Closed && nowStatus.opensAt != null && nowStatus.opensAt <= arrival) {
        return HoursEvaluation.Check
    }
    return if (nowOpen) HoursEvaluation.Active else HoursEvaluation.OutOfHours
}

private fun evaluateZoneHours(
    hours: String,
    now: LocalDateTime,
    arrival: LocalDateTime,
): HoursEvaluation {
    val trimmed = hours.trim()
    if (trimmed.isEmpty()) return HoursEvaluation.Check
    if (trimmed == "24/7") return HoursEvaluation.Active
    val schedule = OpeningSchedule.parse(trimmed) ?: return HoursEvaluation.Check
    if (arrival.toInstant(TimeZone.UTC) - now.toInstant(TimeZone.UTC) > 7.days) return HoursEvaluation.Check
    val nonHoliday = evaluateHoursInterval(schedule, now, arrival, assumeHoliday = false)
    if (nonHoliday == HoursEvaluation.Check || !schedule.mentionsHolidays) return nonHoliday
    val holiday = evaluateHoursInterval(schedule, now, arrival, assumeHoliday = true)
    return if (holiday == nonHoliday) nonHoliday else HoursEvaluation.Check
}

private fun trustChargeText(zone: EmissionZone): String? =
    zone.charge.takeIf { it.isNotEmpty() && !zone.source.equals("OpenStreetMap", ignoreCase = true) }

private fun evaluateTollZone(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    hoursEval: HoursEvaluation,
    dateValidityChanges: Boolean,
): RouteEmissionZoneWarning {
    val chargeText = trustChargeText(zone) ?: "charge applies"
    val outOfHours = hoursEval == HoursEvaluation.OutOfHours
    val severity =
        if (hoursEval == HoursEvaluation.Check || dateValidityChanges) {
            EmissionZoneSeverity.Check
        } else {
            EmissionZoneSeverity.Note
        }
    val line =
        when {
            dateValidityChanges -> "$shortName: check rules for this drive"
            hoursEval == HoursEvaluation.Check && zone.hours.isNotEmpty() -> "$shortName: check charge hours (${zone.hours})"
            hoursEval == HoursEvaluation.Check -> "$shortName: $chargeText — check hours"
            outOfHours && zone.hours.isNotEmpty() -> "$shortName: outside charge hours (${zone.hours})"
            else -> "$shortName: $chargeText"
        }
    val ruleText =
        if (zone.source.equals("OpenStreetMap", ignoreCase = true)) {
            if (zone.hours.isEmpty()) {
                "${chargeText.replaceFirstChar { it.uppercaseChar() }} — active hours not in data."
            } else {
                chargeText.replaceFirstChar { it.uppercaseChar() }
            }
        } else {
            zone.ruleNote.ifEmpty { chargeText }
        }
    val detail =
        RouteEmissionZoneDetail(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            severity = severity,
            ruleText = ruleText,
            hoursText = zone.hours.takeIf { it.isNotEmpty() },
            outOfHours = outOfHours,
            needsEmissionClassAction = false,
        )
    return RouteEmissionZoneWarning(severity, line, listOf(detail), false)
}

private sealed interface CritAirRequirement {
    data class Required(
        val level: Int,
    ) : CritAirRequirement

    data object NotApplicable : CritAirRequirement

    data class NeedsWeightCheck(
        val maxStrictestLevel: Int?,
    ) : CritAirRequirement
}

private fun resolveCritAirRequirement(
    sticker: String,
    vehicle: VehicleProfile,
): CritAirRequirement {
    val spec = sticker.substringAfter(':', "")
    spec.toIntOrNull()?.let { return CritAirRequirement.Required(it) }
    var vp: Int? = null
    var vul: Int? = null
    var pl: Int? = null
    var parsedAny = false
    for (part in spec.split(',')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        val key = part.substring(0, eq)
        val valInt = part.substring(eq + 1).toIntOrNull()
        when (key) {
            "vp" -> {
                vp = valInt
                parsedAny = true
            }

            "vul" -> {
                vul = valInt
                parsedAny = true
            }

            "pl" -> {
                pl = valInt
                parsedAny = true
            }
        }
    }
    if (!parsedAny) return CritAirRequirement.NotApplicable
    val w = vehicle.weightTonnes
    return when (vehicle.kind) {
        VehicleKind.Car -> {
            val req = if (w != null && w > 3.5) pl else vp
            if (req != null) CritAirRequirement.Required(req) else CritAirRequirement.NotApplicable
        }

        VehicleKind.Motorhome -> {
            when {
                w != null && w > 3.5 -> if (pl != null) CritAirRequirement.Required(pl) else CritAirRequirement.NotApplicable
                w != null -> if (vp != null) CritAirRequirement.Required(vp) else CritAirRequirement.NotApplicable
                vp == pl -> if (vp != null) CritAirRequirement.Required(vp) else CritAirRequirement.NotApplicable
                else -> CritAirRequirement.NeedsWeightCheck(listOfNotNull(vp, pl).minOrNull())
            }
        }

        VehicleKind.Van -> {
            when {
                w != null && w > 3.5 -> if (pl != null) CritAirRequirement.Required(pl) else CritAirRequirement.NotApplicable
                w != null -> if (vul != null) CritAirRequirement.Required(vul) else CritAirRequirement.NotApplicable
                vul == pl -> if (vul != null) CritAirRequirement.Required(vul) else CritAirRequirement.NotApplicable
                else -> CritAirRequirement.NeedsWeightCheck(listOfNotNull(vul, pl).minOrNull())
            }
        }
    }
}

private enum class ExemptionStatus {
    Exempt,
    ChangesDuringDrive,
    NotExempt,
}

private fun EuroExemption.isActiveOn(dateIso: String): Boolean =
    (validFrom.isEmpty() || dateIso >= validFrom) &&
        (validTo.isEmpty() || dateIso <= validTo)

private fun activeMinEuro(
    zone: EmissionZone,
    dateIso: String,
): Int? = zone.exemptions.filter { it.isActiveOn(dateIso) }.minOfOrNull { it.minEuro }

private fun euroExemptionStatus(
    zone: EmissionZone,
    euro: Int,
    startDateIso: String,
    endDateIso: String,
): ExemptionStatus {
    if (zone.exemptions.isEmpty()) {
        return if (zone.dieselMinEuro != null && euro >= zone.dieselMinEuro) {
            ExemptionStatus.Exempt
        } else {
            ExemptionStatus.NotExempt
        }
    }

    fun activeOn(dateIso: String): Boolean = zone.exemptions.any { ex -> euro >= ex.minEuro && ex.isActiveOn(dateIso) }
    val atStart = activeOn(startDateIso)
    val atEnd = activeOn(endDateIso)
    return when {
        atStart && atEnd -> ExemptionStatus.Exempt
        atStart != atEnd -> ExemptionStatus.ChangesDuringDrive
        else -> ExemptionStatus.NotExempt
    }
}

private fun exemptionChangesDuringDriveWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    outOfHours: Boolean,
): RouteEmissionZoneWarning =
    buildWarning(
        zone = zone,
        shortName = shortName,
        crossing = crossing,
        severity = EmissionZoneSeverity.Check,
        line = "$shortName: check transitional exemption for this drive",
        ruleText = zone.ruleNote.ifEmpty { "Transitional exemption dates change during this drive." },
        outOfHours = outOfHours,
    )

private fun evaluateCompliantOrWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    vehicle: VehicleProfile,
    nowDateIso: String,
    endDateIso: String,
    hoursEval: HoursEvaluation,
    dateValidityChanges: Boolean,
    critReq: Int?,
    hasStuttgartInnerZone: Boolean = false,
): List<RouteEmissionZoneWarning> {
    val results = ArrayList<RouteEmissionZoneWarning>(2)
    val electric = vehicle.isElectricOrHydrogen()
    val euro = vehicle.emissionClass?.euroNumber
    val outOfHours = hoursEval == HoursEvaluation.OutOfHours

    val hasEuroOrZevRule = zone.hasEuroOrZevThreshold() || zone.hasChargeOrPermitRule() || zone.sticker.startsWith("es_dgt:")

    if (zone.country == "ES" && vehicle.spanishDgtLabel == SpanishDgtLabel.None && hasEuroOrZevRule) {
        return listOf(emissionBanWarning(zone, shortName, crossing, "DGT label needed", hoursEval, dateValidityChanges))
    }

    if (zone.country == "ES" &&
        vehicle.spanishDgtLabel != null &&
        hasEuroOrZevRule &&
        (!zone.hasChargeOrPermitRule() || zone.sticker.startsWith("es_dgt:")) &&
        (euro == null || zone.sticker.startsWith("es_dgt:") || electric)
    ) {
        val blockedByCombustionZev =
            !electric &&
                euro != null &&
                zone.sticker == "es_dgt:0" &&
                zone.zeroEmissionOnly &&
                vehicle.spanishDgtLabel != SpanishDgtLabel.Zero &&
                (vehicle.isDiesel() || vehicle.isPetrol() || vehicle.isGas())
        if (!blockedByCombustionZev) {
            return listOfNotNull(
                spanishLabelWarning(zone, shortName, crossing, vehicle, vehicle.spanishDgtLabel, hoursEval, dateValidityChanges),
            )
        }
    }

    if (!electric && euro == null && zone.country == "DE" &&
        (vehicle.germanPlate == GermanPlate.Historic || vehicle.germanAnnex3Exempt) &&
        hasEuroOrZevRule
    ) {
        return listOf(germanExemptionCheckWarning(zone, shortName, crossing, vehicle, hoursEval, dateValidityChanges))
    }

    if (!electric && euro == null && zone.zeroEmissionOnly && zone.exemptions.isEmpty() &&
        (vehicle.isDiesel() || vehicle.isPetrol() || vehicle.isGas()) &&
        vehicle.spanishDgtLabel != SpanishDgtLabel.Zero
    ) {
        return listOf(zeroEmissionOnlyWarning(zone, shortName, crossing, hoursEval, dateValidityChanges))
    }

    if (!electric && euro != null) {
        if (zone.zeroEmissionOnly &&
            !(zone.country == "ES" && zone.sticker == "es_dgt:0" && vehicle.spanishDgtLabel == SpanishDgtLabel.Zero)
        ) {
            when (euroExemptionStatus(zone, euro, nowDateIso, endDateIso)) {
                ExemptionStatus.Exempt -> {}

                ExemptionStatus.ChangesDuringDrive -> {
                    return listOf(exemptionChangesDuringDriveWarning(zone, shortName, crossing, outOfHours))
                }

                ExemptionStatus.NotExempt -> {
                    if (zone.permitNonCompliantOnly) {
                        return listOf(
                            emissionBanWarning(
                                zone = zone,
                                shortName = shortName,
                                crossing = crossing,
                                banPhrase = "zero-emission vehicles only",
                                hoursEval = hoursEval,
                                dateValidityChanges = dateValidityChanges,
                            ),
                        )
                    }
                    return listOf(zeroEmissionOnlyWarning(zone, shortName, crossing, hoursEval, dateValidityChanges))
                }
            }
        }

        if (vehicle.isDiesel()) {
            if (!zone.zeroEmissionOnly && zone.exemptions.isNotEmpty()) {
                val otherMin = zone.otherMinEuro
                if (otherMin != null && euro < otherMin) {
                    val activeMin = maxOfNullable(activeMinEuro(zone, endDateIso) ?: activeMinEuro(zone, nowDateIso), otherMin)
                    return listOf(
                        germanBanOrExemptWarning(
                            zone = zone,
                            shortName = shortName,
                            crossing = crossing,
                            vehicle = vehicle,
                            banPhrase = "diesel below Euro $activeMin not allowed",
                            hoursEval = hoursEval,
                            dateValidityChanges = dateValidityChanges,
                        ),
                    )
                }
                when (euroExemptionStatus(zone, euro, nowDateIso, endDateIso)) {
                    ExemptionStatus.Exempt -> {}

                    ExemptionStatus.ChangesDuringDrive -> {
                        return listOf(exemptionChangesDuringDriveWarning(zone, shortName, crossing, outOfHours))
                    }

                    ExemptionStatus.NotExempt -> {
                        val activeMin = activeMinEuro(zone, endDateIso) ?: activeMinEuro(zone, nowDateIso)
                        val banPhrase =
                            if (activeMin != null) {
                                "diesel below Euro $activeMin not allowed"
                            } else {
                                "diesel not allowed"
                            }
                        return listOf(
                            germanBanOrExemptWarning(
                                zone = zone,
                                shortName = shortName,
                                crossing = crossing,
                                vehicle = vehicle,
                                banPhrase = banPhrase,
                                hoursEval = hoursEval,
                                dateValidityChanges = dateValidityChanges,
                            ),
                        )
                    }
                }
            } else {
                val minEuro = maxOfNullable(zone.dieselMinEuro, zone.otherMinEuro)
                if (minEuro != null && euro < minEuro) {
                    return listOf(
                        germanBanOrExemptWarning(
                            zone = zone,
                            shortName = shortName,
                            crossing = crossing,
                            vehicle = vehicle,
                            banPhrase = "diesel below Euro $minEuro not allowed",
                            hoursEval = hoursEval,
                            dateValidityChanges = dateValidityChanges,
                        ),
                    )
                }
            }
            if (zone.id == STUTTGART_RELATION_ID && euro == 5 && !hasStuttgartInnerZone) {
                if (vehicle.germanPlate == GermanPlate.Historic || vehicle.germanAnnex3Exempt) {
                    results +=
                        germanExemptionCheckWarning(zone, "Stuttgart (inner zone)", crossing, vehicle, hoursEval, dateValidityChanges)
                } else {
                    results +=
                        buildWarning(
                            zone = zone,
                            shortName = shortName,
                            crossing = crossing,
                            severity = EmissionZoneSeverity.Note,
                            line = "Stuttgart (inner zone): diesel below Euro 6 not allowed",
                            ruleText = "Stuttgart inner basin (kleine Umweltzone) bans Euro 5 diesels.",
                            outOfHours = outOfHours,
                        )
                }
            }
        } else if (vehicle.isPetrol() || vehicle.isGas()) {
            val minEuro = maxOfNullable(zone.petrolMinEuro, zone.otherMinEuro)
            if (minEuro != null && euro < minEuro) {
                val fuelWord = if (vehicle.isPetrol()) "petrol" else "vehicle"
                return listOf(
                    germanBanOrExemptWarning(
                        zone = zone,
                        shortName = shortName,
                        crossing = crossing,
                        vehicle = vehicle,
                        banPhrase = "$fuelWord below Euro $minEuro not allowed",
                        hoursEval = hoursEval,
                        dateValidityChanges = dateValidityChanges,
                    ),
                )
            }
        } else {
            val otherMin = zone.otherMinEuro
            if (otherMin != null && euro < otherMin) {
                return listOf(
                    germanBanOrExemptWarning(
                        zone = zone,
                        shortName = shortName,
                        crossing = crossing,
                        vehicle = vehicle,
                        banPhrase = "below Euro $otherMin not allowed",
                        hoursEval = hoursEval,
                        dateValidityChanges = dateValidityChanges,
                    ),
                )
            }
            val dieselMin = zone.dieselMinEuro
            val petrolMin = zone.petrolMinEuro
            val dieselExemptionStatus =
                if (!zone.zeroEmissionOnly && zone.exemptions.isNotEmpty()) {
                    euroExemptionStatus(zone, euro, nowDateIso, endDateIso)
                } else {
                    null
                }
            val dieselNotExempt = dieselExemptionStatus == ExemptionStatus.NotExempt
            val dieselChanges = dieselExemptionStatus == ExemptionStatus.ChangesDuringDrive
            val dieselBlocked =
                if (dieselExemptionStatus != null) dieselNotExempt else (dieselMin != null && euro < dieselMin)
            val petrolBlocked = petrolMin != null && euro < petrolMin
            if (dieselBlocked && petrolBlocked) {
                val activeDieselMin =
                    if (dieselNotExempt) {
                        activeMinEuro(zone, endDateIso) ?: activeMinEuro(zone, nowDateIso)
                    } else {
                        dieselMin
                    }
                val dieselPhrase =
                    if (activeDieselMin != null) "Euro $activeDieselMin diesel" else "diesel"
                return listOf(
                    germanBanOrExemptWarning(
                        zone = zone,
                        shortName = shortName,
                        crossing = crossing,
                        vehicle = vehicle,
                        banPhrase = "below $dieselPhrase / Euro $petrolMin petrol not allowed",
                        hoursEval = hoursEval,
                        dateValidityChanges = dateValidityChanges,
                    ),
                )
            }
            if (dieselBlocked || petrolBlocked || dieselChanges) {
                if (zone.country == "DE" && (vehicle.germanPlate == GermanPlate.Historic || vehicle.germanAnnex3Exempt)) {
                    return listOf(germanExemptionCheckWarning(zone, shortName, crossing, vehicle, hoursEval, dateValidityChanges))
                }
                val ruleText = zone.ruleNote.ifEmpty { "Set your vehicle fuel to check this zone." }
                val warning =
                    if (!dateValidityChanges && outOfHours && zone.hours.isNotEmpty()) {
                        outsideActiveHoursWarning(
                            zone = zone,
                            shortName = shortName,
                            crossing = crossing,
                            ruleText = ruleText,
                            needsEmissionClassAction = true,
                        )
                    } else {
                        buildWarning(
                            zone = zone,
                            shortName = shortName,
                            crossing = crossing,
                            severity = EmissionZoneSeverity.Check,
                            line = "Check the rules for $shortName — set fuel in My vehicle",
                            ruleText = ruleText,
                            outOfHours = outOfHours,
                            needsEmissionClassAction = true,
                        )
                    }
                return listOf(warning)
            }
        }
    }

    // Check required windscreen sticker (German Umweltplakette or French Crit'Air).
    // German E plates (since 2026-10-01), H plates, and 35. BImSchV Annex 3 exempt vehicles need no DE sticker.
    if (zone.sticker == "de_green" && !vehicle.hasGermanStickerExemption()) {
        when (val sticker = vehicle.germanSticker) {
            GermanSticker.Green -> {
            }

            GermanSticker.Yellow, GermanSticker.Red, GermanSticker.None -> {
                val banPhrase =
                    when (sticker) {
                        GermanSticker.Yellow -> "green sticker required (yellow sticker)"
                        GermanSticker.Red -> "green sticker required (red sticker)"
                        GermanSticker.None -> "green sticker required (no sticker)"
                    }
                results += emissionBanWarning(zone, shortName, crossing, banPhrase, hoursEval, dateValidityChanges)
            }

            null -> {
                results +=
                    buildWarning(
                        zone = zone,
                        shortName = shortName,
                        crossing = crossing,
                        severity =
                            if (hoursEval == HoursEvaluation.Check ||
                                dateValidityChanges
                            ) {
                                EmissionZoneSeverity.Check
                            } else {
                                EmissionZoneSeverity.Note
                            },
                        line =
                            when {
                                dateValidityChanges -> {
                                    "$shortName: check rules for this drive"
                                }

                                outOfHours && zone.hours.isNotEmpty() -> {
                                    "$shortName: outside active hours (${zone.hours})"
                                }

                                hoursEval == HoursEvaluation.Check && zone.hours.isNotEmpty() -> {
                                    "$shortName: check active hours (${zone.hours})"
                                }

                                hoursEval == HoursEvaluation.Check -> {
                                    "$shortName: check hours"
                                }

                                else -> {
                                    "$shortName: green sticker needed"
                                }
                            },
                        ruleText = zone.ruleNote.ifEmpty { "German green environmental sticker (Umweltplakette) required." },
                        outOfHours = outOfHours,
                    )
            }
        }
    }
    if (critReq != null) {
        val userCrit = vehicle.bestCritAirLevel()
        val inferredCrit = vehicle.inferredMinCritAirLevel()
        val reqLabel = if (critReq == 5) "Crit'Air sticker" else "Crit'Air $critReq or better"
        when {
            vehicle.critAirSticker == CritAirSticker.None -> {
                results += emissionBanWarning(zone, shortName, crossing, "$reqLabel needed", hoursEval, dateValidityChanges)
            }

            userCrit != null && userCrit > critReq -> {
                results += emissionBanWarning(zone, shortName, crossing, "$reqLabel needed", hoursEval, dateValidityChanges)
            }

            userCrit == null && inferredCrit != null && inferredCrit > critReq -> {
                results += emissionBanWarning(zone, shortName, crossing, "$reqLabel needed", hoursEval, dateValidityChanges)
            }

            userCrit == null && vehicle.fuelOrPlug != null && euro != null && inferredCrit == null -> {
                results += emissionBanWarning(zone, shortName, crossing, "$reqLabel needed", hoursEval, dateValidityChanges)
            }

            userCrit == null -> {
                val stickerLine =
                    when {
                        dateValidityChanges -> "$shortName: check rules for this drive"
                        outOfHours && zone.hours.isNotEmpty() -> "$shortName: outside active hours (${zone.hours})"
                        hoursEval == HoursEvaluation.Check && zone.hours.isNotEmpty() -> "$shortName: check active hours (${zone.hours})"
                        hoursEval == HoursEvaluation.Check -> "$shortName: check hours"
                        critReq == 5 -> "$shortName: Crit'Air sticker needed"
                        else -> "$shortName: Crit'Air $critReq sticker needed"
                    }
                results +=
                    buildWarning(
                        zone = zone,
                        shortName = shortName,
                        crossing = crossing,
                        severity =
                            if (hoursEval == HoursEvaluation.Check ||
                                dateValidityChanges
                            ) {
                                EmissionZoneSeverity.Check
                            } else {
                                EmissionZoneSeverity.Note
                            },
                        line = stickerLine,
                        ruleText = zone.ruleNote.ifEmpty { "$reqLabel required." },
                        outOfHours = outOfHours,
                    )
            }
        }
    }
    val cityZone = cityZoneFor(zone)
    if (cityZone != null &&
        vehicle.registrationCountry != null &&
        vehicle.registrationCountry !in cityZone.exemptCountries &&
        cityZone !in vehicle.registeredZones &&
        results.isEmpty()
    ) {
        val ruleText =
            "Vehicles registered outside ${cityZone.exemptAreaLabel} must register in advance for " +
                "${cityZone.title}, even when compliant."
        results +=
            if (!dateValidityChanges && outOfHours && zone.hours.isNotEmpty()) {
                outsideActiveHoursWarning(
                    zone = zone,
                    shortName = shortName,
                    crossing = crossing,
                    ruleText = ruleText,
                    needsEmissionClassAction = true,
                )
            } else {
                buildWarning(
                    zone = zone,
                    shortName = shortName,
                    crossing = crossing,
                    severity = EmissionZoneSeverity.Check,
                    line = "$shortName: foreign-plate registration needed",
                    ruleText = ruleText,
                    outOfHours = outOfHours,
                    needsEmissionClassAction = true,
                )
            }
    }
    if (results.isEmpty() &&
        zone.hasChargeOrPermitRule() &&
        !zone.hasEuroOrZevThreshold()
    ) {
        val defaultRule =
            if (zone.permitNonCompliantOnly) {
                "Permit rules apply — check local regulations before entering."
            } else {
                "Charge rules apply — check local regulations before entering."
            }
        val ruleText = zone.ruleNote.ifEmpty { defaultRule }
        results +=
            when {
                dateValidityChanges -> {
                    buildWarning(
                        zone = zone,
                        shortName = shortName,
                        crossing = crossing,
                        severity = EmissionZoneSeverity.Check,
                        line = "$shortName: check rules for this drive",
                        ruleText = ruleText,
                        outOfHours = outOfHours,
                    )
                }

                outOfHours && zone.hours.isNotEmpty() -> {
                    outsideActiveHoursWarning(zone, shortName, crossing, ruleText)
                }

                else -> {
                    buildWarning(
                        zone = zone,
                        shortName = shortName,
                        crossing = crossing,
                        severity = EmissionZoneSeverity.Check,
                        line = "Check the rules for $shortName",
                        ruleText = ruleText,
                        outOfHours = outOfHours,
                    )
                }
            }
    }
    return results
}

private fun EmissionZone.hasEuroOrZevThreshold(): Boolean =
    dieselMinEuro != null ||
        petrolMinEuro != null ||
        otherMinEuro != null ||
        zeroEmissionOnly ||
        exemptions.isNotEmpty()

private fun EmissionZone.hasChargeOrPermitRule(): Boolean = chargeNonCompliantOnly || permitNonCompliantOnly

private fun germanBanOrExemptWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    vehicle: VehicleProfile,
    banPhrase: String,
    hoursEval: HoursEvaluation,
    dateValidityChanges: Boolean,
): RouteEmissionZoneWarning =
    if (zone.country == "DE" && (vehicle.germanPlate == GermanPlate.Historic || vehicle.germanAnnex3Exempt)) {
        germanExemptionCheckWarning(zone, shortName, crossing, vehicle, hoursEval, dateValidityChanges)
    } else {
        emissionBanWarning(zone, shortName, crossing, banPhrase, hoursEval, dateValidityChanges)
    }

private fun germanExemptionCheckWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    vehicle: VehicleProfile,
    hoursEval: HoursEvaluation,
    dateValidityChanges: Boolean,
): RouteEmissionZoneWarning {
    val outOfHours = hoursEval == HoursEvaluation.OutOfHours
    if (!dateValidityChanges && outOfHours && zone.hours.isNotEmpty()) {
        return outsideActiveHoursWarning(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            ruleText = zone.ruleNote.ifEmpty { "Outside active hours." },
        )
    }
    val reason = if (vehicle.germanPlate == GermanPlate.Historic) "H plate" else "Annex 3"
    val line =
        if (dateValidityChanges) {
            "$shortName: check rules for this drive"
        } else {
            "$shortName: check $reason exemption"
        }
    return buildWarning(
        zone = zone,
        shortName = shortName,
        crossing = crossing,
        severity = EmissionZoneSeverity.Check,
        line = line,
        ruleText = "German H plates and 35. BImSchV Annex 3 vehicles are exempt from Umweltzonen; verify local passage-ban exemptions.",
        outOfHours = outOfHours,
    )
}

private fun zeroEmissionOnlyWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    hoursEval: HoursEvaluation,
    dateValidityChanges: Boolean,
): RouteEmissionZoneWarning {
    val outOfHours = hoursEval == HoursEvaluation.OutOfHours
    val ruleText =
        if (zone.exemptions.isNotEmpty()) {
            "Only zero-emission vehicles allowed."
        } else {
            zone.ruleNote.ifEmpty { "Only zero-emission vehicles allowed." }
        }
    val (sev, line) =
        when {
            dateValidityChanges -> {
                EmissionZoneSeverity.Check to "$shortName: check rules for this drive"
            }

            outOfHours && zone.hours.isNotEmpty() -> {
                EmissionZoneSeverity.Note to "$shortName: outside active hours (${zone.hours})"
            }

            hoursEval == HoursEvaluation.Check && zone.hours.isNotEmpty() -> {
                EmissionZoneSeverity.Check to "$shortName: check active hours (${zone.hours})"
            }

            hoursEval == HoursEvaluation.Check -> {
                EmissionZoneSeverity.Check to "$shortName: check hours"
            }

            else -> {
                EmissionZoneSeverity.Blocked to "$shortName: zero-emission vehicles only"
            }
        }
    return buildWarning(
        zone = zone,
        shortName = shortName,
        crossing = crossing,
        severity = sev,
        line = line,
        ruleText = ruleText,
        outOfHours = outOfHours,
    )
}

private fun spanishLabelWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    vehicle: VehicleProfile,
    label: SpanishDgtLabel,
    hoursEval: HoursEvaluation,
    dateValidityChanges: Boolean,
): RouteEmissionZoneWarning? {
    val dieselMin = maxOfNullable(zone.dieselMinEuro, zone.otherMinEuro) ?: 0
    val petrolMin = maxOfNullable(zone.petrolMinEuro, zone.otherMinEuro) ?: 0
    val needsCheck =
        when (label) {
            SpanishDgtLabel.Zero -> {
                false
            }

            SpanishDgtLabel.Eco -> {
                zone.sticker == "es_dgt:0" ||
                    zone.zeroEmissionOnly ||
                    zone.exemptions.isNotEmpty() ||
                    when {
                        vehicle.isDiesel() -> dieselMin > 6
                        vehicle.isPetrol() || vehicle.isGas() -> petrolMin > 4
                        else -> dieselMin > 6 || petrolMin > 4
                    }
            }

            SpanishDgtLabel.C -> {
                zone.sticker == "es_dgt:0" ||
                    zone.sticker == "es_dgt:ECO" ||
                    zone.zeroEmissionOnly ||
                    zone.exemptions.isNotEmpty() ||
                    when {
                        vehicle.isDiesel() -> dieselMin > 6
                        vehicle.isPetrol() || vehicle.isGas() -> petrolMin > 4
                        else -> dieselMin > 6 || petrolMin > 4
                    }
            }

            SpanishDgtLabel.B -> {
                zone.sticker == "es_dgt:0" ||
                    zone.sticker == "es_dgt:ECO" ||
                    zone.sticker == "es_dgt:C" ||
                    zone.zeroEmissionOnly ||
                    zone.exemptions.isNotEmpty() ||
                    when {
                        vehicle.isDiesel() -> dieselMin > 4
                        vehicle.isPetrol() || vehicle.isGas() -> petrolMin > 3
                        else -> dieselMin > 4 || petrolMin > 3
                    }
            }

            SpanishDgtLabel.None -> {
                true
            }
        }
    if (!needsCheck) return null
    val outOfHours = hoursEval == HoursEvaluation.OutOfHours
    val ruleText = zone.ruleNote.ifEmpty { "Check local Spanish DGT label requirements before entering." }
    if (!dateValidityChanges && outOfHours && zone.hours.isNotEmpty()) {
        return outsideActiveHoursWarning(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            ruleText = ruleText,
            needsEmissionClassAction = true,
        )
    }
    return buildWarning(
        zone = zone,
        shortName = shortName,
        crossing = crossing,
        severity = EmissionZoneSeverity.Check,
        line =
            if (dateValidityChanges) {
                "$shortName: check rules for this drive"
            } else {
                "$shortName: check ${label.shortLabel} rules"
            },
        ruleText = ruleText,
        outOfHours = outOfHours,
        needsEmissionClassAction = true,
    )
}

private fun cityZoneFor(zone: EmissionZone): RegisteredCityZone? {
    if (zone.isToll) return null
    val name = zone.name.lowercase()
    return when {
        zone.country == "BE" && (zone.id == "osm:r7966939" || "brussel" in name || "brux" in name) -> {
            RegisteredCityZone.Brussels
        }

        zone.country == "BE" && (zone.id == "osm:r7966961" || "antwerp" in name) -> {
            RegisteredCityZone.Antwerp
        }

        zone.country == "BE" && (zone.id == "osm:r9626436" || "gent" in name || "ghent" in name) -> {
            RegisteredCityZone.Ghent
        }

        zone.country == "GB" && (zone.id == "osm:r3937563" || "london" in name) -> {
            RegisteredCityZone.London
        }

        else -> {
            null
        }
    }
}

private fun emissionBanWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    banPhrase: String,
    hoursEval: HoursEvaluation,
    dateValidityChanges: Boolean,
): RouteEmissionZoneWarning {
    if (dateValidityChanges) {
        return buildWarning(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            severity = EmissionZoneSeverity.Check,
            line = "$shortName: check rules for this drive",
            ruleText = zone.ruleNote.ifEmpty { "Zone dates change during this drive ($banPhrase)." },
            outOfHours = false,
        )
    }
    if (hoursEval == HoursEvaluation.OutOfHours && zone.hours.isNotEmpty()) {
        return outsideActiveHoursWarning(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            ruleText = zone.ruleNote.ifEmpty { "$shortName ($banPhrase during ${zone.hours})." },
        )
    }
    if (zone.permitNonCompliantOnly) {
        return buildWarning(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            severity = EmissionZoneSeverity.Check,
            line = "$shortName: pass needed, check",
            ruleText = zone.ruleNote.ifEmpty { "Pass needed ($banPhrase) — check local rules before entering." },
            outOfHours = false,
        )
    }
    if (hoursEval == HoursEvaluation.Check) {
        val line =
            when {
                zone.chargeNonCompliantOnly && zone.hours.isEmpty() -> "$shortName: charge may apply — check hours"
                zone.hours.isNotEmpty() -> "$shortName: check active hours (${zone.hours})"
                else -> "$shortName: check hours"
            }
        val ruleText =
            if (zone.chargeNonCompliantOnly && zone.source.equals("OpenStreetMap", ignoreCase = true)) {
                val suffix =
                    if (zone.hours.isEmpty()) {
                        "active hours not in data."
                    } else {
                        "check active hours."
                    }
                "${banPhrase.replaceFirstChar { it.uppercaseChar() }}; charge applies — $suffix"
            } else if (zone.hours.isEmpty() && zone.ruleNote.isNotEmpty()) {
                "${zone.ruleNote} — active hours not in data."
            } else {
                zone.ruleNote.ifEmpty { "$banPhrase — check local active hours before entering." }
            }
        return buildWarning(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            severity = EmissionZoneSeverity.Check,
            line = line,
            ruleText = ruleText,
            outOfHours = false,
        )
    }
    if (zone.chargeNonCompliantOnly) {
        val chargeLabel = trustChargeText(zone) ?: "charge applies"
        val ruleText =
            if (zone.source.equals("OpenStreetMap", ignoreCase = true)) {
                "${banPhrase.replaceFirstChar { it.uppercaseChar() }}; charge applies."
            } else {
                zone.ruleNote.ifEmpty { "$chargeLabel applies when $banPhrase." }
            }
        return buildWarning(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            severity = EmissionZoneSeverity.Note,
            line = "$shortName: $chargeLabel ($banPhrase)",
            ruleText = ruleText,
            outOfHours = false,
        )
    }
    return buildWarning(
        zone = zone,
        shortName = shortName,
        crossing = crossing,
        severity = EmissionZoneSeverity.Blocked,
        line = "$shortName: $banPhrase",
        ruleText = zone.ruleNote.ifEmpty { banPhrase.replaceFirstChar { it.uppercaseChar() } },
        outOfHours = false,
    )
}

private fun outsideActiveHoursWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    ruleText: String,
    needsEmissionClassAction: Boolean = false,
): RouteEmissionZoneWarning =
    buildWarning(
        zone = zone,
        shortName = shortName,
        crossing = crossing,
        severity = EmissionZoneSeverity.Note,
        line = "$shortName: outside active hours (${zone.hours})",
        ruleText = ruleText,
        outOfHours = true,
        needsEmissionClassAction = needsEmissionClassAction,
    )

private fun buildWarning(
    zone: EmissionZone,
    shortName: String,
    crossing: ZoneCrossing,
    severity: EmissionZoneSeverity,
    line: String,
    ruleText: String,
    outOfHours: Boolean,
    needsEmissionClassAction: Boolean = false,
): RouteEmissionZoneWarning {
    val detail =
        RouteEmissionZoneDetail(
            zone = zone,
            shortName = shortName,
            crossing = crossing,
            severity = severity,
            ruleText = ruleText,
            hoursText = zone.hours.takeIf { it.isNotEmpty() },
            outOfHours = outOfHours,
            needsEmissionClassAction = needsEmissionClassAction,
        )
    return RouteEmissionZoneWarning(severity, line, listOf(detail), needsEmissionClassAction)
}

private fun maxOfNullable(
    a: Int?,
    b: Int?,
): Int? =
    when {
        a != null && b != null -> maxOf(a, b)
        a != null -> a
        else -> b
    }

internal fun shortZoneDisplayName(zone: EmissionZone): String {
    val n = zone.name.trim()
    return when {
        zone.id == "osm:r4016166" || n.equals("Umweltzone München", ignoreCase = true) -> "Munich"
        zone.id == STUTTGART_INNER_ZONE_ID || n.equals("Kleine Umweltzone Stuttgart", ignoreCase = true) -> "Stuttgart (inner zone)"
        zone.id == "osm:r271888" || n.equals("Umweltzone Stuttgart", ignoreCase = true) -> "Stuttgart"
        zone.id == "gb:london-ulez" || n.startsWith("London Ultra Low Emission Zone", ignoreCase = true) -> "London ULEZ"
        zone.id == "osm:r14980" || n.contains("Berlin", ignoreCase = true) -> "Berlin"
        zone.id == "osm:r7966939" || n.contains("Bruxelles", ignoreCase = true) || n.contains("Brussel", ignoreCase = true) -> "Brussels"
        zone.id == "osm:r7966961" || n.contains("Antwerpen", ignoreCase = true) -> "Antwerp"
        n.equals("Milieuzone Amsterdam", ignoreCase = true) -> "Amsterdam"
        n.equals("Zone Environnementale Grand Paris", ignoreCase = true) -> "Grand Paris"
        zone.country == "IT" && n.equals("Area B", ignoreCase = true) -> "Milan Area B"
        zone.country == "IT" && n.equals("Area C", ignoreCase = true) -> "Milan Area C"
        zone.country == "IT" && n.equals("Fascia Verde", ignoreCase = true) -> "Rome Fascia Verde"
        n.equals("Madrid Low Emission Zone", ignoreCase = true) -> "Madrid"
        n.contains("Barcelona", ignoreCase = true) -> "Barcelona"
        n.startsWith("Umweltzone ", ignoreCase = true) -> n.removePrefix("Umweltzone ").trim()
        n.startsWith("Milieuzone ", ignoreCase = true) -> n.removePrefix("Milieuzone ").trim()
        n.startsWith("Lage-emissiezone ", ignoreCase = true) -> n.removePrefix("Lage-emissiezone ").trim()
        n.startsWith("Métropole de ", ignoreCase = true) -> n.removePrefix("Métropole de ").trim()
        else -> n
    }
}

private const val STUTTGART_RELATION_ID = "osm:r271888"
private const val STUTTGART_INNER_ZONE_ID = "de:stuttgart-kleine-umweltzone"
