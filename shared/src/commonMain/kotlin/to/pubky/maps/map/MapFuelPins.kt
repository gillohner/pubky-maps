package to.pubky.maps.map

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerLists
import to.pubky.maps.config.Service
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.config.reaches
import to.pubky.maps.fuel.COUNTRY_WIDE_ONLY_FUEL_COUNTRIES
import to.pubky.maps.fuel.FuelCountriesAnswer
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.availableFuelGrades
import to.pubky.maps.fuel.euroPriceForSort
import to.pubky.maps.fuel.fuelStationUri
import to.pubky.maps.fuel.preferredFuelGradeForQuery
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.routing.LocalRouteOptions
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.icon
import to.pubky.maps.ui.MapColors
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Instant

/** Minimum map zoom at which ambient map fuel price pills appear for covered countries. */
const val MAP_FUEL_MIN_ZOOM = 15.0

/** Layer id prefix for ambient map fuel price pills (recognized as an app layer by style/satellite filters). */
const val MAP_FUEL_LAYER_PREFIX = "${APP_LAYER_PREFIX}fuel-"

/** Maximum number of stations kept in view to bound bitmap rendering and label placement work. */
internal const val MAX_MAP_FUEL_PINS = 60

/** Radius within which an open place page's red pin suppresses an overlapping ambient fuel price pill. */
internal const val MAP_FUEL_SUPPRESS_RADIUS_METERS = 25.0

private const val MAP_FUEL_CHEAPEST_EPSILON = 1e-6

/** One ambient fuel price pill drawn on the map at zoom [MAP_FUEL_MIN_ZOOM]+. */
data class MapFuelPin(
    val station: FuelStation,
    val meta: FuelCountryMeta,
    val entry: FuelPriceEntry,
    val label: String,
    val isCheapest: Boolean,
) {
    val uri: String get() = fuelStationUri(station.country, station.id)
}

/** Loaded station candidates for the last resting map view. */
internal data class MapFuelViewData(
    val view: GeoBox,
    val stations: List<FuelStationPrices>,
)

/** Snapshot of ambient map fuel pins and their feed attributions for **Map data**. */
@Stable
data class MapFuelOverlayState(
    val pins: List<MapFuelPin> = emptyList(),
    val credits: List<AttributionLink> = emptyList(),
)

val EmptyMapFuelOverlayState: State<MapFuelOverlayState> = mutableStateOf(MapFuelOverlayState())

/** True when [point] lies inside [box] (supporting antimeridian-wrapping boxes). */
internal fun boxContainsPoint(
    box: GeoBox,
    point: GeoPoint,
): Boolean {
    if (point.lat < box.south || point.lat > box.north) return false
    return if (box.west <= box.east) {
        point.lon in box.west..box.east
    } else {
        point.lon >= box.west || point.lon <= box.east
    }
}

/** Collects up to [maxStations] unique station-level fuel entries inside [view], nearest to its centre first. */
internal fun collectMapFuelStationsInView(
    answer: FuelCountriesAnswer,
    view: GeoBox,
    maxStations: Int = MAX_MAP_FUEL_PINS,
): List<FuelStationPrices> {
    if (maxStations <= 0 || answer.countries.isEmpty()) return emptyList()
    val seenUris = HashSet<String>()
    val candidates = ArrayList<Pair<FuelStationPrices, Double>>()
    val centre = view.center
    for (loaded in answer.countries.values) {
        if (loaded.stations.isEmpty()) continue
        for (station in loaded.grid.stationsInBox(view, marginMeters = 0.0)) {
            val point = station.point
            if (!boxContainsPoint(view, point)) continue
            val uri = fuelStationUri(station.country, station.id)
            if (seenUris.add(uri)) {
                candidates += FuelStationPrices(station, loaded.meta) to distanceMeters(centre, point)
            }
        }
    }
    if (candidates.isEmpty()) return emptyList()
    candidates.sortBy { it.second }
    return candidates.take(maxStations).map { it.first }
}

/**
 * Picks the grade to display on ambient map fuel pins:
 * 1. **My vehicle** fuel (`preferredFuelKey`), returning null if absent from [stations].
 * 2. Nothing when **My vehicle** is electric (an EV plug is selected).
 * 3. The last fuel grade chosen in Search or Along-route search ([lastChosenGrade]) when present in [stations].
 * 4. Otherwise Diesel, Petrol 95, E10, ... via [preferredFuelGradeForQuery].
 */
internal fun resolveMapFuelGrade(
    stations: List<FuelStationPrices>,
    preferredFuelKey: String?,
    lastChosenGrade: FuelGrade?,
    isElectricOrHydrogen: Boolean,
    nowEpochSec: Long? = null,
): FuelGrade? {
    val available =
        if (nowEpochSec == null) {
            availableFuelGrades(stations)
        } else {
            val freshGrades =
                stations.flatMapTo(mutableSetOf()) { sp ->
                    sp.station.prices.mapNotNull { entry ->
                        entry.grade.takeIf { fuelPinEntry(sp, it, nowEpochSec) != null }
                    }
                }
            availableFuelGrades(stations).filter { it in freshGrades }
        }
    if (available.isEmpty()) return null
    if (preferredFuelKey != null) {
        return preferredFuelGradeForQuery("", available, preferredFuel = preferredFuelKey)
    }
    if (isElectricOrHydrogen) return null
    if (lastChosenGrade != null && lastChosenGrade in available) return lastChosenGrade
    return preferredFuelGradeForQuery("", available, preferredFuel = null)
}

/**
 * Builds fresh [MapFuelPin]s for [stations] in view, highlighting the cheapest fresh station(s)
 * before filtering out an already-opened place ([suppressedUris] / [suppressedPoint]).
 */
internal fun mapFuelPins(
    stations: List<FuelStationPrices>,
    preferredFuelKey: String?,
    lastChosenGrade: FuelGrade?,
    isElectricOrHydrogen: Boolean,
    nowEpochSec: Long,
    suppressedUris: Set<String> = emptySet(),
    suppressedPoint: GeoPoint? = null,
): List<MapFuelPin> {
    if (stations.isEmpty()) return emptyList()
    val grade = resolveMapFuelGrade(stations, preferredFuelKey, lastChosenGrade, isElectricOrHydrogen, nowEpochSec) ?: return emptyList()
    val fresh =
        stations.mapNotNull { sp ->
            fuelPinEntry(sp, grade, nowEpochSec)?.let { entry -> sp to entry }
        }
    if (fresh.isEmpty()) return emptyList()
    val currencies =
        fresh.mapTo(HashSet()) {
            it.second.currency
                .trim()
                .uppercase()
        }
    val comparablePrice: (FuelPriceEntry) -> Double =
        if (currencies.size == 1 && currencies.single() !in setOf("EUR", "DKK")) {
            { it.price }
        } else {
            { it.euroPriceForSort() }
        }
    val cheapest = fresh.map { comparablePrice(it.second) }.filter { it.isFinite() }.minOrNull()
    return fresh.mapNotNull { (sp, entry) ->
        val uri = fuelStationUri(sp.station.country, sp.station.id)
        if (uri in suppressedUris) return@mapNotNull null
        if (suppressedPoint != null && distanceMeters(sp.station.point, suppressedPoint) <= MAP_FUEL_SUPPRESS_RADIUS_METERS) {
            return@mapNotNull null
        }
        val comparable = comparablePrice(entry)
        val isCheapest = cheapest != null && comparable.isFinite() && abs(comparable - cheapest) < MAP_FUEL_CHEAPEST_EPSILON
        MapFuelPin(
            station = sp.station,
            meta = sp.meta,
            entry = entry,
            label = entry.formattedPrice(includeLiterUnit = false),
            isCheapest = isCheapest,
        )
    }
}

/** Feed attributions for the currently shown ambient map fuel [pins]. */
internal fun mapFuelCredits(
    servers: ServerLists,
    pins: List<MapFuelPin>,
): List<AttributionLink> {
    if (pins.isEmpty()) return emptyList()
    val fallback = servers[Service.FuelPrices].flatMap { it.attribution }
    return pins
        .map { it.meta }
        .distinctBy { it.country to it.file }
        .flatMap { meta ->
            val credit = feedCredit(meta.sourceName, meta.sourceUrl)
            if (credit != null) listOf(credit) else fallback
        }.distinct()
}

/** GeoJSON features for ambient map fuel pills, carrying each station's tap key. */
internal fun mapFuelPinFeatures(pins: List<MapFuelPin>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        pins.map { pin ->
            Feature(
                geometry = Point(Position(longitude = pin.station.lon, latitude = pin.station.lat)),
                properties = JsonObject(mapOf(tapKeyProperty(pin.uri))),
            )
        },
    )

/** Finds the tapped [MapFuelPin] matching [properties]. */
internal fun mapFuelPinOfTap(
    properties: List<JsonObject?>,
    pins: List<MapFuelPin>,
): MapFuelPin? = tappedItem(properties, pins) { it.uri }

/** A resting camera as the fuel layer reads it: the view box (null across the antimeridian) and zoom. */
internal data class MapFuelCamera(
    val view: GeoBox?,
    val zoom: Double,
)

/** True when no map pill could show for [vehicle]: it is electric (or hydrogen) and names no fuel. */
internal fun mapFuelNeedsNoPrices(vehicle: VehicleProfile): Boolean = vehicle.fuelKey() == null && vehicle.isElectricOrHydrogen()

/**
 * Loads the stations in [view] from the covered countries that can draw a pill: countries with only
 * country-wide prices ([COUNTRY_WIDE_ONLY_FUEL_COUNTRIES]) are not asked for, and nothing is asked when
 * [noPrices] (an electric **My vehicle**).
 */
internal suspend fun loadMapFuelView(
    fuelPrices: FuelPriceLookup,
    view: GeoBox,
    zoom: Double,
    noPrices: Boolean,
): MapFuelViewData? {
    if (noPrices) return null
    val halfDiag = distanceMeters(view.center, GeoPoint(view.north, view.east))
    val countries =
        fuelPrices
            .countriesForArea(SearchArea(centre = view.center, zoom = zoom, halfDiagonalMeters = halfDiag, view = view))
            .filter { it !in COUNTRY_WIDE_ONLY_FUEL_COUNTRIES }
    if (countries.isEmpty()) return null
    val stations = collectMapFuelStationsInView(fuelPrices.loadCountries(countries), view)
    return if (stations.isEmpty()) null else MapFuelViewData(view, stations)
}

/**
 * Loads the fuel stations of each resting camera from zoom [MAP_FUEL_MIN_ZOOM] into [publish]. While
 * [layerHeld] (typed coordinates, a dropped pin, a `geo:` point not yet moved from) nothing is asked,
 * as for the other layers. A new view only stops waiting for the last one: the download itself runs on
 * in the repository.
 */
internal suspend fun collectMapFuelViews(
    isCameraMoving: () -> Boolean,
    currentCamera: () -> MapFuelCamera?,
    layerHeld: () -> Boolean,
    inZoom: () -> Boolean,
    load: suspend (view: GeoBox, zoom: Double) -> MapFuelViewData?,
    publish: (MapFuelViewData?) -> Unit,
) = coroutineScope {
    var fetchJob: Job? = null
    collectRestingViews(isCameraMoving = isCameraMoving, currentView = currentCamera, layerHeld = layerHeld) { camera ->
        fetchJob?.cancel()
        val view = camera.view
        if (!camera.zoom.reaches(MAP_FUEL_MIN_ZOOM) || view == null) {
            publish(null)
            return@collectRestingViews
        }
        fetchJob =
            launch {
                val data = load(view, camera.zoom)
                publish(if (inZoom()) data else null)
            }
    }
}

/**
 * Tracks resting map viewports at zoom >= [MAP_FUEL_MIN_ZOOM] and computes the active ambient fuel
 * price pills and **Map data** credits into [overlayState].
 */
@Composable
internal fun MapFuelOverlayEffect(
    mapState: MapState,
    fuelPrices: FuelPriceLookup?,
    servers: ServerLists,
    offlineMode: Boolean,
    layerHeld: State<Boolean>,
    suppressed: Boolean,
    suppressedUris: Set<String>,
    suppressedPoint: GeoPoint?,
    overlayState: MutableState<MapFuelOverlayState>,
    nowClock: () -> Instant = { Clock.System.now() },
) {
    val vehicle = LocalRouteOptions.current?.vehicle ?: VehicleProfile.Default
    val lastChosenGrade = fuelPrices?.lastFuelGrade?.collectAsStateWithLifecycle()?.value
    val viewDataState = remember { mutableStateOf<MapFuelViewData?>(null) }
    val fuelServers = remember(servers) { servers[Service.FuelPrices].map { it.url } }

    LaunchedEffect(mapState) {
        snapshotFlow { mapState.cameraPosition.zoom.reaches(MAP_FUEL_MIN_ZOOM) }
            .distinctUntilChanged()
            .collect { inZoom ->
                if (!inZoom) viewDataState.value = null
            }
    }

    val noPrices = mapFuelNeedsNoPrices(vehicle)
    LaunchedEffect(mapState, fuelPrices, offlineMode, fuelServers, suppressed, noPrices) {
        if (fuelPrices == null || suppressed || noPrices) {
            viewDataState.value = null
            return@LaunchedEffect
        }
        collectMapFuelViews(
            isCameraMoving = { mapState.isCameraMoving },
            currentCamera = {
                mapState.viewport?.let { viewport ->
                    val bounds = viewport.visibleBounds
                    MapFuelCamera(viewBox(bounds.west, bounds.south, bounds.east, bounds.north), viewport.cameraPosition.zoom)
                }
            },
            // Typed coordinates and a dropped pin never leave the phone (layerMayAsk), not even as a country.
            layerHeld = { layerHeld.value },
            inZoom = { mapState.cameraPosition.zoom.reaches(MAP_FUEL_MIN_ZOOM) },
            load = { view, zoom -> loadMapFuelView(fuelPrices, view, zoom, noPrices) },
            publish = { viewDataState.value = it },
        )
    }

    val viewData = viewDataState.value
    val tickNow = !suppressed && viewData != null && viewData.stations.isNotEmpty()
    val resolvedNow =
        if (tickNow) {
            val minute by remember(nowClock) { minuteClock(nowClock) }.collectAsStateWithLifecycle(nowClock())
            minute.epochSeconds
        } else {
            0L
        }

    val nextOverlay =
        remember(
            suppressed,
            viewData,
            vehicle.fuelKey(),
            vehicle.isElectricOrHydrogen(),
            lastChosenGrade,
            resolvedNow,
            suppressedUris,
            suppressedPoint,
            servers,
        ) {
            if (suppressed || viewData == null) {
                MapFuelOverlayState()
            } else {
                val pins =
                    mapFuelPins(
                        stations = viewData.stations,
                        preferredFuelKey = vehicle.fuelKey(),
                        lastChosenGrade = lastChosenGrade,
                        isElectricOrHydrogen = vehicle.isElectricOrHydrogen(),
                        nowEpochSec = resolvedNow,
                        suppressedUris = suppressedUris,
                        suppressedPoint = suppressedPoint,
                    )
                MapFuelOverlayState(
                    pins = pins,
                    credits = mapFuelCredits(servers, pins),
                )
            }
        }
    LaunchedEffect(nextOverlay) {
        if (overlayState.value != nextOverlay) overlayState.value = nextOverlay
    }
}

/**
 * Draws ambient fuel price pills on the map from zoom [MAP_FUEL_MIN_ZOOM] in countries with
 * station-level official price feeds. Cheapest stations in view use the app's primary colour and
 * compose last so MapLibre places them first on symbol collision.
 */
@Composable
fun MapFuelPins(
    overlayState: State<MapFuelOverlayState>,
    dark: Boolean,
    satellite: Boolean,
    onSelect: (PlaceRef) -> Unit,
) {
    val pins = overlayState.value.pins
    if (pins.isEmpty()) return
    val currentPins by rememberUpdatedState(pins)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val features = remember(pins) { mapFuelPinFeatures(pins) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val onClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult =
        remember {
            { clicked ->
                val pin = mapFuelPinOfTap(clicked.map { it.properties }, currentPins)
                if (pin != null) {
                    currentOnSelect(pin.station.toPlaceRef())
                    ClickResult.Consume
                } else {
                    ClickResult.Pass
                }
            }
        }
    val ordered =
        remember(pins) {
            pins.sortedWith(
                compareByDescending<MapFuelPin> { it.entry.euroPriceForSort() }
                    .thenByDescending { it.entry.price }
                    .thenByDescending { it.uri },
            )
        }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val fontScale = cappedSearchPinFontScale(density.fontScale)
    val textMeasurer = rememberTextMeasurer()
    val darkSurface = dark || satellite
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val fuelIconPainter = rememberVectorPainter(PlaceKind.Fuel.icon)
    val maxTextWidthPx =
        with(density) { searchPinPillMaxTextWidthDp(fontScale, selected = false).roundToPx().coerceAtLeast(1) }
    val minZoom = layerMinZoom(MAP_FUEL_MIN_ZOOM)

    ordered.forEach { pin ->
        val uri = pin.uri
        key(uri, pin.label, pin.isCheapest, darkSurface, primaryColor, onPrimaryColor, fontScale, layoutDirection) {
            val textColor =
                when {
                    pin.isCheapest -> onPrimaryColor
                    darkSurface -> Color.White
                    else -> MapColors.TransitBadgeDarkText
                }
            val fillColor =
                when {
                    pin.isCheapest -> primaryColor
                    darkSurface -> MapColors.TransitDarkSurface
                    else -> Color.White
                }
            val borderColor =
                when {
                    pin.isCheapest -> Color.White
                    darkSurface -> Color.White.copy(alpha = 0.85f)
                    else -> MapColors.Pin
                }
            val iconTint =
                when {
                    pin.isCheapest -> onPrimaryColor
                    darkSurface -> Color.White
                    else -> MapColors.Pin
                }
            val style =
                with(density) {
                    TextStyle(
                        color = textColor,
                        fontSize = (12f * fontScale).dp.toSp(),
                        fontWeight = FontWeight.Bold,
                        textDirection = TextDirection.ContentOrLtr,
                    )
                }
            val measured =
                remember(pin.label, style, textMeasurer, layoutDirection, maxTextWidthPx) {
                    textMeasurer.measure(
                        text = pin.label,
                        style = style,
                        overflow = TextOverflow.Clip,
                        softWrap = false,
                        maxLines = 1,
                        constraints = Constraints(maxWidth = maxTextWidthPx),
                    )
                }
            val textWidthDp = with(density) { measured.size.width.toDp() }
            val textHeightDp = with(density) { measured.size.height.toDp() }
            val pillSize =
                remember(textWidthDp, textHeightDp, fontScale) {
                    searchPinPillSize(textWidthDp, textHeightDp, fontScale, selected = false)
                }
            val painter =
                remember(pin.label, measured, fuelIconPainter, iconTint, fillColor, borderColor, fontScale, layoutDirection) {
                    SearchPinPillPainter(
                        textLayout = measured,
                        iconPainter = fuelIconPainter,
                        iconTint = iconTint,
                        fillColor = fillColor,
                        borderColor = borderColor,
                        selected = false,
                        scale = fontScale,
                        layoutDirection = layoutDirection,
                    )
                }
            SymbolLayer(
                id = "${MAP_FUEL_LAYER_PREFIX}pill-$uri",
                source = source,
                minZoom = minZoom,
                filter = feature[TAP_KEY].asString() eq const(uri),
                iconImage = image(painter, pillSize),
                iconAnchor = const(SymbolAnchor.Bottom),
                iconAllowOverlap = const(false),
                iconIgnorePlacement = const(false),
                onClick = onClick,
            )
        }
    }
}
