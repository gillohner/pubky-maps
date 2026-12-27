package to.pubky.maps.routing

import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.CountryLanguages
import kotlin.math.abs

internal const val HEAVY_TONNES_THRESHOLD = 3.5
internal const val TALL_CAR_HEIGHT_METERS = 2.0
internal const val CLASS_3_HEIGHT_METERS = 3.0
private const val SAMPLE_STEP_DEGREES = 0.03

/**
 * Countries whose vignette motorways OpenStreetMap marks as toll roads, so Valhalla's toll flag
 * means the vignette there for vehicles up to 3.5 t (each checked with a live motorway route). It
 * does not tell separate tunnel and pass tolls apart (Austria's Brenner, Tauern, Arlberg). Romania,
 * Bulgaria and Moldova have a vignette too, but their roads carry no toll flag: a flag there is a
 * real toll, such as a Danube bridge.
 */
internal val VIGNETTE_COUNTRIES = setOf("CH", "AT", "SI", "CZ", "SK", "HU")

/** Whether [VehicleProfile] can trigger a country-specific weight or height toll notice. */
internal val VehicleProfile.hasTollCountryRule: Boolean
    get() = (weightTonnes ?: 0.0) > HEAVY_TONNES_THRESHOLD || (heightMeters ?: 0.0) > TALL_CAR_HEIGHT_METERS

/** On-device country analysis of a found Car route computed off the main thread. */
data class RouteTollGeo(
    val routeCountries: Set<String> = emptySet(),
    val tolledCountries: Set<String> = emptySet(),
    val nonVignetteTollSteps: Set<Int>? = null,
)

/**
 * Single muted toll line for a Car [route], or null when none applies. Country-specific rules
 * replace the generic toll line and join with `" · "`; otherwise tolled spans wholly inside
 * [VIGNETTE_COUNTRIES] (up to 3.5 t) say `"Motorway vignette needed"`, and other tolled routes
 * say `"Includes tolls"` (or `"— could not avoid"` when `avoidTolls = true`).
 */
fun routeTollLine(
    directions: Directions,
    route: Route,
): String? {
    if (directions.mode != TravelMode.Car) return null
    val notices = routeVehicleTollNotices(directions, route)
    if (notices.isNotEmpty()) return notices.joinToString(" · ")
    if (!route.hasToll) return null
    val heavy = (directions.vehicle?.weightTonnes ?: 0.0) > HEAVY_TONNES_THRESHOLD
    val allVignette =
        directions.tolledCountries.isNotEmpty() &&
            directions.tolledCountries.all { it in VIGNETTE_COUNTRIES }
    val unavoided = directions.vehicle?.avoidTolls == true
    return when {
        allVignette && !heavy -> {
            if (unavoided) "Motorway vignette needed — could not avoid" else "Motorway vignette needed"
        }

        unavoided -> {
            "Tolls on route — could not avoid"
        }

        else -> {
            "Includes tolls"
        }
    }
}

/**
 * Whether [step] at [index] in [directions] should carry a `"Toll"` tag: false outside Car mode,
 * when `!step.toll`, or when the step's tolled span lies wholly inside [VIGNETTE_COUNTRIES].
 */
fun isStepTolled(
    directions: Directions,
    index: Int,
    step: RouteStep,
): Boolean {
    if (directions.mode != TravelMode.Car || !step.toll) return false
    directions.nonVignetteTollSteps?.let { return index in it }
    return directions.tolledCountries.isEmpty() || directions.tolledCountries.any { it !in VIGNETTE_COUNTRIES }
}

/**
 * Samples [points] at ~3 km steps (always including start and end) to collect every crossed ISO
 * 3166-1 alpha-2 country code using the in-memory [countryAt] boundary lookup.
 */
fun routeCountriesOf(
    points: List<GeoPoint>,
    countryAt: (GeoPoint) -> String? = CountryLanguages::countryCodeIfLoaded,
): Set<String> {
    if (points.isEmpty()) return emptySet()
    val out = LinkedHashSet<String>()
    var lastChecked = points.first()
    countryAt(lastChecked)?.let(out::add)
    for (i in 1 until points.lastIndex) {
        val point = points[i]
        if (abs(point.lat - lastChecked.lat) >= SAMPLE_STEP_DEGREES ||
            abs(point.lon - lastChecked.lon) >= SAMPLE_STEP_DEGREES
        ) {
            countryAt(point)?.let(out::add)
            lastChecked = point
        }
    }
    if (points.size > 1) {
        countryAt(points.last())?.let(out::add)
    }
    return out
}

/**
 * Collects the ISO 3166-1 alpha-2 country codes along tolled maneuver spans of [route], falling back
 * to all route points when `route.hasToll` is true without per-maneuver `toll` flags (such as toll
 * gantry nodes or summary-only answers).
 */
fun tolledCountriesOf(
    route: Route,
    countryAt: (GeoPoint) -> String? = CountryLanguages::countryCodeIfLoaded,
): Set<String> = analyzeRouteTolls(route, countryAt).tolledCountries

/**
 * Computes all crossed countries, tolled-span countries, and step indices whose tolled span
 * extends outside [VIGNETTE_COUNTRIES] using [countryAt].
 */
fun analyzeRouteTolls(
    route: Route,
    countryAt: (GeoPoint) -> String? = CountryLanguages::countryCodeIfLoaded,
): RouteTollGeo {
    val all = routeCountriesOf(route.points, countryAt)
    if (!route.hasToll || route.points.isEmpty()) return RouteTollGeo(routeCountries = all)
    val tollSteps = route.steps.withIndex().filter { it.value.toll }
    if (tollSteps.isEmpty()) {
        val hasNonVignette = all.isEmpty() || all.any { it !in VIGNETTE_COUNTRIES }
        return RouteTollGeo(
            routeCountries = all,
            tolledCountries = all,
            nonVignetteTollSteps = if (hasNonVignette) null else emptySet(),
        )
    }
    val tolled = LinkedHashSet<String>()
    val nonVignetteSteps = LinkedHashSet<Int>()
    for ((index, step) in tollSteps) {
        val start = step.shapeIndex.coerceIn(0, route.points.lastIndex)
        val end =
            route.steps
                .getOrNull(index + 1)
                ?.shapeIndex
                ?.coerceIn(start, route.points.lastIndex) ?: route.points.lastIndex
        val spanCountries = routeCountriesOf(route.points.subList(start, end + 1), countryAt)
        tolled += spanCountries
        if (spanCountries.isEmpty() || spanCountries.any { it !in VIGNETTE_COUNTRIES }) {
            nonVignetteSteps += index
        }
    }
    return RouteTollGeo(
        routeCountries = all,
        tolledCountries = tolled,
        nonVignetteTollSteps = nonVignetteSteps,
    )
}

/**
 * Concise on-device toll rules triggered by [vehicle] dimensions/weight/kind in the countries
 * crossed by [route] (with [tolledCountries] used where tolls apply only to tolled motorway spans).
 *
 * Rules covered:
 * - Switzerland (`CH`, all roads): vehicles over 3.5 t pay the Swiss heavy vehicle charge (PSVA or
 *   LSVA) regardless of motorways.
 * - Austria (`AT`, tolled motorways/expressways): vehicles over 3.5 t require a GO-Box instead of a vignette.
 * - France (`FR`, tolled motorways, Décret art. 25.2): Class 2 (> 2.0 m and < 3.0 m, <= 3.5 t) and
 *   Class 3 (>= 3.0 m or > 3.5 t) rates.
 * - Germany (`DE`) and Belgium (`BE`): commercial vans over 3.5 t may incur HGV/N2/N3 tolls that
 *   Valhalla ignores (`auto` costing); private M1 motorhomes and passenger cars are exempt.
 */
fun routeVehicleTollNotices(
    vehicle: VehicleProfile?,
    route: Route,
    routeCountries: Set<String>,
    tolledCountries: Set<String> = if (route.hasToll) routeCountries else emptySet(),
): List<String> {
    if (vehicle == null) return emptyList()
    val weight = vehicle.weightTonnes ?: 0.0
    val height = vehicle.heightMeters ?: 0.0
    val heavy = weight > HEAVY_TONNES_THRESHOLD
    if (!heavy && height <= TALL_CAR_HEIGHT_METERS) return emptyList()
    val notices = ArrayList<String>(4)
    if (heavy && "CH" in routeCountries) {
        notices += "Over 3.5 t: Swiss heavy vehicle charge applies"
    }
    if (heavy && route.hasToll && "AT" in tolledCountries) {
        notices += "Over 3.5 t: GO-Box required on Austrian motorways"
    }
    if (route.hasToll && "FR" in tolledCountries) {
        if (height >= CLASS_3_HEIGHT_METERS || heavy) {
            notices += "Tolls, class 3 in France"
        } else if (height > TALL_CAR_HEIGHT_METERS) {
            notices += "Tolls, class 2 in France"
        }
    }
    if (heavy && vehicle.kind == VehicleKind.Van) {
        if ("DE" in routeCountries) {
            notices += "Over 3.5 t van: German truck toll may apply"
        }
        if ("BE" in routeCountries) {
            notices += "Over 3.5 t van: Belgian truck toll may apply"
        }
    }
    return notices
}

/** Returns precomputed vehicle toll notices for [directions] and [route] without reading polygons on the UI thread. */
fun routeVehicleTollNotices(
    directions: Directions,
    route: Route,
): List<String> {
    if (directions.mode != TravelMode.Car) return emptyList()
    return routeVehicleTollNotices(directions.vehicle, route, directions.routeCountries, directions.tolledCountries)
}
