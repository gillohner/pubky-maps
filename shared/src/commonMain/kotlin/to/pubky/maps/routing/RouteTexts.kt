package to.pubky.maps.routing

import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.VehicleDimension
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.avoidPhrase
import to.pubky.maps.config.formatVehicleDimension
import to.pubky.maps.config.withoutAvoidsPhrase
import to.pubky.maps.search.formatDistance
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.unbrokenFact
import kotlin.math.roundToInt

/** What the route panel calls the user's position as an end of the route. */
const val YOUR_LOCATION = "Your location"

private fun displayedMinutes(seconds: Double): Int = (seconds / 60).roundToInt().coerceAtLeast(1)

/** "18 min", "1 h 5 min", "2 h": a route's time, at least a minute. */
fun durationText(seconds: Double): String {
    val minutes = displayedMinutes(seconds)
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours == 0 -> "$minutes min"
        rest == 0 -> "$hours h"
        else -> "$hours h $rest min"
    }
}

/**
 * [durationText] with each number held to its unit by a no-break space ("1 h 5 min" breaks only
 * between "1 h" and "5 min"), for a line of facts where a wrap would leave "5" over "min".
 */
fun durationFact(seconds: Double): String = durationText(seconds).replace(numberBeforeUnit, "$1\u00A0")

private val numberBeforeUnit = Regex("""(\d) """)

/** A route's or step's length as a fact whose number never leaves its unit ("1.4 km", not "1.4" over "km"). */
fun lengthFact(
    meters: Double,
    unit: DistanceUnit,
): String = unbrokenFact(formatDistance(meters, unit))

/** "by car", "by bike", "on foot", "by transit". */
val TravelMode.phrase: String
    get() =
        when (this) {
            TravelMode.Car -> "by car"
            TravelMode.Bike -> "by bike"
            TravelMode.Walk -> "on foot"
            TravelMode.Transit -> "by transit"
        }

/** "Car", "Bike", "Walk", "Transit": the mode's tab in the route panel. */
val TravelMode.label: String
    get() =
        when (this) {
            TravelMode.Car -> "Car"
            TravelMode.Bike -> "Bike"
            TravelMode.Walk -> "Walk"
            TravelMode.Transit -> "Transit"
        }

/**
 * The two ends of a route as the route panel names them, in the order the route goes: [from] and
 * [to]. One of them is the place the directions were opened on ([placeIsTo]: the end, or the start
 * once the user swapped them); the other is the user's position ([YOUR_LOCATION]) or the start they
 * chose ([Directions.from]).
 */
data class RouteEnds(
    val from: String,
    val to: String,
    val placeIsTo: Boolean,
)

/** The ends of [directions] to the place its page calls [placeName]. */
fun routeEnds(
    directions: Directions,
    placeName: String,
): RouteEnds {
    val other = directions.from?.name ?: YOUR_LOCATION
    return if (directions.reversed) RouteEnds(placeName, other, placeIsTo = false) else RouteEnds(other, placeName, placeIsTo = true)
}

/** "Directions to Kunsthaus", "Directions from Kunsthaus" (swapped): what TalkBack calls the route's sheet or panel. */
fun routeTitle(
    directions: Directions,
    placeName: String,
): String = if (directions.reversed) "Directions from $placeName" else "Directions to $placeName"

/** "Choose start", "Choose destination", "Add stop", or "Choose stop": what the search bar says. */
fun chooseEndText(start: Boolean): String = if (start) "Choose start" else "Choose destination"

/** "5 min · 1.4 km": a found route's or leg's time and length. */
fun routeSummaryText(
    route: Route,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String = factsLine(durationFact(route.seconds), lengthFact(route.meters, unit))

/** "5 min · 1.4 km": a leg's time and length. */
fun legSummaryText(
    leg: RouteLeg,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String = factsLine(durationFact(leg.seconds), lengthFact(leg.meters, unit))

/** "Arrive at 14:15 · 5 min · 1.4 km": a stop's arrival and leg summary. */
fun stopArrivalAndLegText(
    leg: RouteLeg,
    arrival: String?,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val summary = legSummaryText(leg, unit)
    return if (arrival != null) factsLine(arrivalLine(arrival), summary) else summary
}

/** "Arrive at 14:32": when a route gets there, by the clock time [arrival]. */
fun arrivalLine(arrival: String): String = "Arrive at $arrival"

/** "Arrived at 14:31": when guidance brought the user to the route's end, by the clock time [arrived]. */
fun arrivedLine(arrived: String): String = "Arrived at $arrived"

/** "Step 2 of 9 · 50 m": where the step at [index] of [count] is in the route, and how far the route then goes. */
fun stepPositionText(
    index: Int,
    count: Int,
    meters: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val position = "Step ${index + 1} of $count"
    // Below 5 m the distance would read "0 m", as in the list.
    return if (meters >= 5) factsLine(position, lengthFact(meters, unit)) else position
}

/** Secondary line under a turn step: its distance (when >= 5 m) and `"Toll"` on non-vignette tolled car stretches. */
fun stepDetailText(
    step: RouteStep,
    mode: TravelMode,
    unit: DistanceUnit = DistanceUnit.Kilometres,
    showToll: Boolean = mode == TravelMode.Car && step.toll,
): String? {
    val distance = if (step.meters >= 5) lengthFact(step.meters, unit) else null
    val toll = if (mode == TravelMode.Car && showToll) "Toll" else null
    return factsLine(distance, toll).ifEmpty { null }
}

/** The one thing the route sheet offers while it has no route to show. */
enum class RouteAction(
    val label: String,
) {
    /** Location access is off for good: the app's system settings turn it on. */
    OpenLocationAccess("Allow location"),

    /** Location access was refused in the system's dialog: asking again shows the dialog. */
    AskLocationAccess("Allow location"),

    /** The phone's location is off: its location setting turns it on. */
    TurnOnLocation("Turn on location"),

    /** Asks again: for the position when it was missing, for the route after no server answered. */
    TryAgain("Try again"),

    /** Offline mode is on, and routes need a connection. */
    TurnOffOfflineMode("Turn off Offline mode"),
}

/** What the route sheet says while it has no route to show: one line and at most one action. */
data class RouteNotice(
    val text: String,
    val action: RouteAction? = null,
)

/**
 * What the route sheet says in place of a route's time: null for a found route and while one is
 * asked for (grey bars stand for it then). Each line says what is in the way, and its action is what
 * brings the route: where that action cannot be taken on this phone ([canOpenSettings],
 * [canTurnOnLocation]) the line stands alone or offers Try again. In [offlineMode] a route no server
 * was asked for says that routes need a connection.
 */
fun routeNotice(
    directions: Directions,
    offlineMode: Boolean = false,
    canOpenSettings: Boolean = true,
    canTurnOnLocation: Boolean = true,
): RouteNotice? =
    when (val status = directions.status) {
        RouteStatus.Locating -> {
            RouteNotice("Finding your location…")
        }

        is RouteStatus.NoLocation -> {
            when (status.reason) {
                NoLocationReason.AccessOff -> {
                    RouteNotice("Location access is off", RouteAction.OpenLocationAccess.takeIf { canOpenSettings })
                }

                NoLocationReason.AccessNotAllowed -> {
                    RouteNotice("Location access is needed", RouteAction.AskLocationAccess)
                }

                // Back from the phone's setting the position is asked for again by itself; without a
                // way to open it, Try again asks.
                NoLocationReason.LocationOff -> {
                    RouteNotice("Location is off", if (canTurnOnLocation) RouteAction.TurnOnLocation else RouteAction.TryAgain)
                }

                NoLocationReason.Approximate -> {
                    RouteNotice("Only approximate location is allowed", RouteAction.OpenLocationAccess.takeIf { canOpenSettings })
                }

                NoLocationReason.NoFix -> {
                    RouteNotice("No location yet", RouteAction.TryAgain)
                }
            }
        }

        RouteStatus.Finding, is RouteStatus.Found -> {
            null
        }

        is RouteStatus.TransitFound -> {
            null
        }

        is RouteStatus.NoRoute -> {
            when (status.reason) {
                NoRouteReason.TooFar -> {
                    RouteNotice("Too far for a route ${directions.mode.phrase}")
                }

                NoRouteReason.NoRoadNear -> {
                    RouteNotice("No road or path near one of the ends")
                }

                NoRouteReason.NotConnected -> {
                    val text =
                        if (directions.mode == TravelMode.Car && directions.vehicle?.hasDimensions == true) {
                            "No car route within your vehicle limits"
                        } else {
                            "No route ${directions.mode.phrase} between these places"
                        }
                    RouteNotice(text)
                }

                NoRouteReason.NoTransitTrips -> {
                    RouteNotice("No transit trips found")
                }
            }
        }

        RouteStatus.Unreachable -> {
            if (offlineMode) {
                RouteNotice(
                    if (directions.mode == TravelMode.Transit) "Transit needs a connection" else "Routes need a connection",
                    RouteAction.TurnOffOfflineMode,
                )
            } else {
                RouteNotice("Can't reach routing", RouteAction.TryAgain)
            }
        }
    }

/** Brief reminder shown on car routes checked against [VehicleProfile] sizes. */
const val VEHICLE_LIMITS_NOTE = "Not every limit is in OSM — watch road signs."

/**
 * Whether [route] (plus any verified [tolledCountries]) still uses a road feature that
 * [vehicle]'s active avoid toggles tried to skip, so no avoid cost line can be shown.
 */
internal fun routeKeepsAvoidedFeature(
    vehicle: VehicleProfile,
    route: Route,
    tolledCountries: Set<String> = emptySet(),
): Boolean =
    (vehicle.avoidTolls && (route.hasToll || tolledCountries.isNotEmpty())) ||
        (vehicle.avoidFerries && (route.hasFerry || route.steps.any { it.turn == Turn.Ferry })) ||
        (vehicle.avoidMotorways && route.hasHighway)

/**
 * Extra travel time caused by active Car avoid toggles compared to the un-avoided Car baseline
 * (e.g. `"+2 h 33 min without tolls"`), or null when planning is inactive, `/trace_attributes` is
 * still pending, any avoided road feature (toll, vignette, motorway, ferry) remains on [route],
 * no baseline is known, or avoiding adds less than 1 displayed minute.
 */
fun routeAvoidCostLine(
    directions: Directions,
    route: Route,
): String? {
    if (directions.mode != TravelMode.Car || directions.guiding || directions.tollsPending) return null
    val vehicle = directions.vehicle ?: return null
    if (!vehicle.hasAvoids) return null
    if (routeKeepsAvoidedFeature(vehicle, route, directions.tolledCountries)) return null
    val baselineSeconds = directions.avoidBaselineSeconds ?: return null
    if (!baselineSeconds.isFinite() || baselineSeconds < 0.0 || !route.seconds.isFinite()) return null
    val extraMinutes = displayedMinutes(route.seconds) - displayedMinutes(baselineSeconds)
    if (extraMinutes <= 0) return null
    return "+${durationText(extraMinutes * 60.0)} ${withoutAvoidsPhrase(vehicle)}"
}

/**
 * One-line summary for car routes when [vehicle] has sizes, weight, or avoid toggles
 * (e.g. `"Checked for 3.2 m"`, `"Checked for 10.5 ft · avoids tolls"`, `"Avoids tolls and ferries"`).
 */
fun routeVehicleSummary(
    vehicle: VehicleProfile?,
    unit: DistanceUnit = DistanceUnit.Kilometres,
    includeAvoids: Boolean = true,
): String? {
    if (vehicle == null || !vehicle.hasRoutingOptions) return null
    val dimParts =
        buildList {
            vehicle.heightMeters?.let { add(formatVehicleDimension(it, VehicleDimension.Height, unit)) }
            vehicle.widthMeters?.let { add("${formatVehicleDimension(it, VehicleDimension.Width, unit)} wide") }
            vehicle.lengthMeters?.let { add("${formatVehicleDimension(it, VehicleDimension.Length, unit)} long") }
            vehicle.weightTonnes?.let { add(formatVehicleDimension(it, VehicleDimension.Weight, unit)) }
        }
    val avoids = if (includeAvoids && vehicle.hasAvoids) avoidPhrase(vehicle) else null
    return when {
        dimParts.isNotEmpty() && avoids != null -> {
            "Checked for " + factsLine(*dimParts.toTypedArray(), avoids.replaceFirstChar { it.lowercase() })
        }

        dimParts.isNotEmpty() -> {
            "Checked for " + dimParts.joinToString(FACT_SEPARATOR)
        }

        else -> {
            avoids
        }
    }
}
