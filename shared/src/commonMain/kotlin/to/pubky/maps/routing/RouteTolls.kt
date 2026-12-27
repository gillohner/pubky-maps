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

/** Whether [VehicleProfile] can trigger a country-specific weight or height toll notice. */
internal val VehicleProfile.hasTollCountryRule: Boolean
    get() = (weightTonnes ?: 0.0) > HEAVY_TONNES_THRESHOLD || (heightMeters ?: 0.0) > TALL_CAR_HEIGHT_METERS

/** Route-level toll badge text shown on Car routes when Valhalla reports `has_toll = true`. */
data class RouteTollNotice(
    val text: String,
    val unavoided: Boolean,
)

/** Returns the Valhalla toll line for [directions] and [route] on Car routes, or null otherwise. */
fun routeTollNotice(
    directions: Directions,
    route: Route,
): RouteTollNotice? {
    if (directions.mode != TravelMode.Car || !route.hasToll) return null
    val unavoided = directions.vehicle?.avoidTolls == true
    val text = if (unavoided) "Tolls on route — could not avoid" else "Includes tolls"
    return RouteTollNotice(text = text, unavoided = unavoided)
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
): Set<String> {
    if (!route.hasToll || route.points.isEmpty()) return emptySet()
    val tollSteps = route.steps.withIndex().filter { it.value.toll }
    if (tollSteps.isEmpty()) return routeCountriesOf(route.points, countryAt)
    val out = LinkedHashSet<String>()
    for ((index, step) in tollSteps) {
        val start = step.shapeIndex.coerceIn(0, route.points.lastIndex)
        val end =
            route.steps
                .getOrNull(index + 1)
                ?.shapeIndex
                ?.coerceIn(start, route.points.lastIndex) ?: route.points.lastIndex
        out += routeCountriesOf(route.points.subList(start, end + 1), countryAt)
    }
    return out
}

/**
 * Concise on-device toll rules triggered by [vehicle] dimensions/weight/kind in the countries
 * crossed by [route] (with [tolledCountries] used where tolls apply only to tolled motorway spans).
 *
 * Rules covered:
 * - Switzerland (`CH`, all roads): vehicles over 3.5 t pay Swiss PSVA regardless of motorways.
 * - Austria (`AT`, tolled motorways/expressways): vehicles over 3.5 t require a GO-Box instead of a vignette.
 * - France (`FR`, tolled motorways): Class 2 (> 2.0 m..3.0 m, <= 3.5 t) and Class 3 (> 3.0 m or > 3.5 t) rates.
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
        notices += "Over 3.5 t: Swiss PSVA applies on all roads"
    }
    if (heavy && route.hasToll && "AT" in tolledCountries) {
        notices += "Over 3.5 t: GO-Box required on Austrian motorways"
    }
    if (route.hasToll && "FR" in tolledCountries) {
        if (height > CLASS_3_HEIGHT_METERS || heavy) {
            notices += "France Class 3 tall/heavy toll rates apply"
        } else if (height > TALL_CAR_HEIGHT_METERS) {
            notices += "France Class 2 tall-vehicle toll rates apply"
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
