package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.runtime.Applier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.FUEL_PRICE_PIN_MIN_ZOOM
import to.pubky.maps.map.LINKED_PLACE_LAYER_ID
import to.pubky.maps.map.MapPinAndRouteOverlays
import to.pubky.maps.map.ROUTE_ALT_CASING_LAYER_ID
import to.pubky.maps.map.ROUTE_ALT_LABEL_LAYER_PREFIX
import to.pubky.maps.map.ROUTE_ALT_LAYER_ID
import to.pubky.maps.map.ROUTE_CASING_LAYER_ID
import to.pubky.maps.map.ROUTE_LAYER_ID
import to.pubky.maps.map.ROUTE_START_LAYER_ID
import to.pubky.maps.map.ROUTE_STEP_LAYER_ID
import to.pubky.maps.map.ROUTE_STOP_LAYER_PREFIX
import to.pubky.maps.map.ROUTE_THROUGH_LAYER_ID
import to.pubky.maps.map.RouteStopPins
import to.pubky.maps.map.SAVED_PLACES_LAYER_ID
import to.pubky.maps.map.SEARCH_RESULTS_LAYER_PREFIX
import to.pubky.maps.map.SEARCH_SELECTED_LAYER_ID
import to.pubky.maps.map.SEARCH_SELECTED_PLAIN_LAYER_ID
import to.pubky.maps.map.SEARCH_SELECTED_RING_LAYER_ID
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.AlternativeRouteOption
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedEntry
import java.lang.reflect.Proxy
import kotlin.time.Instant

/**
 * Verifies route lines stay under pins while route start, numbered stops, and step marks stay above search and saved pins,
 * and that the route line keeps drawing in across a stop edit.
 */
@RunWith(RobolectricTestRunner::class)
class RouteOverlayOrderTest {
    @get:Rule
    val compose = createComposeRule()

    private val origin = GeoPoint(35.6595, 139.7004)
    private val stopPoint = GeoPoint(35.6599, 139.6996)
    private val destination = GeoPoint(35.6590, 139.6998)
    private val stopPlace =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/100",
            name = "Matsumotokiyoshi",
            point = stopPoint,
            osm = OsmId(OsmType.Node, 100),
            source = PlaceSource.Map,
        )
    private val destinationPlace =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/200",
            name = "Sundrug",
            point = destination,
            osm = OsmId(OsmType.Node, 200),
            source = PlaceSource.Map,
        )

    @Test
    fun routeLineStaysUnderPinsAndRouteMarkersSitAboveSearchAndSavedPins() {
        val stopSearch = SearchResult(place = stopPlace, photonRank = 0, kind = PlaceKind.Pharmacy)
        val destSearch = SearchResult(place = destinationPlace, photonRank = 1, kind = PlaceKind.Pharmacy)
        val layers =
            composeOrderedLayers {
                MapPinAndRouteOverlays(
                    routePoints = listOf(origin, stopPoint, destination),
                    routeKey = "1/${destinationPlace.uri}",
                    routeDrawn = true,
                    onRouteDrawn = {},
                    routeStart = origin,
                    visibleStops = listOf(RouteStop(stopPlace.uri, stopPoint, stopPlace.name.orEmpty(), stopPlace.osm)) to 1,
                    onSelectStop = {},
                    markedStep = stopPoint,
                    throughPoints = listOf(GeoPoint(35.6596, 139.7000)),
                    savedPins = listOf(SavedEntry(stopPlace.uri, Kept.Phone, stopPlace.name, point = stopPoint)),
                    onSelectSavedPin = {},
                    pinnedPoint = destination,
                    grownPin = null,
                    onGrownPinChange = {},
                    searchResults = listOf(stopSearch, destSearch),
                    selectedSearchResult = destSearch,
                    pinsUnderPage = false,
                    onSelectSearchResult = {},
                )
            }
        val order = layers.map { it.first }
        val routeIndex = order.indexOf(ROUTE_LAYER_ID)
        val throughIndex = order.indexOf(ROUTE_THROUGH_LAYER_ID)
        val routeCasingIndex = order.indexOf(ROUTE_CASING_LAYER_ID)
        val savedIndex = order.indexOf(SAVED_PLACES_LAYER_ID)
        val placeIndex = order.indexOf(LINKED_PLACE_LAYER_ID)
        val pharmacySearchIndex = order.indexOf("${SEARCH_RESULTS_LAYER_PREFIX}pharmacy")
        val selectedSearchIndex = order.indexOf(SEARCH_SELECTED_LAYER_ID)
        val selectedRingIndex = order.indexOf(SEARCH_SELECTED_RING_LAYER_ID)
        val routeStartIndex = order.indexOf(ROUTE_START_LAYER_ID)
        val stop1Index = order.indexOf("${ROUTE_STOP_LAYER_PREFIX}1")
        val routeStepIndex = order.indexOf(ROUTE_STEP_LAYER_ID)

        val highestUnderMarker = maxOf(savedIndex, placeIndex, pharmacySearchIndex, selectedSearchIndex, selectedRingIndex)
        assertTrue("route line and casing must exist in $order", routeCasingIndex >= 0 && routeIndex > routeCasingIndex)
        assertTrue(
            "route through dots must sit immediately above route line and below pins: $order",
            throughIndex > routeIndex && throughIndex < minOf(savedIndex, placeIndex),
        )
        assertTrue("route line must sit below saved and place pins: $order", routeIndex < minOf(savedIndex, placeIndex))
        assertTrue("route start must sit above search and saved pins: $order", routeStartIndex > highestUnderMarker)
        assertTrue("numbered stop pin 1 must sit above search and saved pins: $order", stop1Index > highestUnderMarker)
        assertTrue("route step mark must sit above search and saved pins: $order", routeStepIndex > highestUnderMarker)
    }

    @Test
    fun alternativeLinesComposeUnderChosenRouteAndLabelsComposeAboveLinesUnderPins() {
        val altPoint = GeoPoint(35.6620, 139.6980)
        val altRoute = Route(listOf(origin, altPoint, destination), seconds = 900.0, meters = 1_800.0)
        val altOption =
            AlternativeRouteOption(
                routeIndex = 1,
                route = altRoute,
                labelPoint = altPoint,
                timeText = "+12 min",
                noMotorway = true,
            )
        val layers =
            composeOrderedLayers(
                waitFor = {
                    it.any { (id, _) -> id == "${ROUTE_ALT_LABEL_LAYER_PREFIX}1" } &&
                        it.any { (id, _) -> id == LINKED_PLACE_LAYER_ID }
                },
            ) {
                MapPinAndRouteOverlays(
                    routePoints = listOf(origin, destination),
                    routeKey = "1/${destinationPlace.uri}",
                    routeDrawn = true,
                    onRouteDrawn = {},
                    routeStart = origin,
                    visibleStops = emptyList<RouteStop>() to 1,
                    onSelectStop = null,
                    markedStep = null,
                    savedPins = emptyList(),
                    onSelectSavedPin = {},
                    pinnedPoint = destination,
                    grownPin = null,
                    onGrownPinChange = {},
                    searchResults = null,
                    selectedSearchResult = null,
                    pinsUnderPage = false,
                    onSelectSearchResult = {},
                    alternativeRoutes = listOf(altOption),
                    onSelectAlternative = {},
                    alternativesDark = false,
                )
            }
        val order = layers.map { it.first }
        val altCasingIdx = order.indexOf(ROUTE_ALT_CASING_LAYER_ID)
        val altLineIdx = order.indexOf(ROUTE_ALT_LAYER_ID)
        val mainCasingIdx = order.indexOf(ROUTE_CASING_LAYER_ID)
        val mainLineIdx = order.indexOf(ROUTE_LAYER_ID)
        val altLabelIdx = order.indexOf("${ROUTE_ALT_LABEL_LAYER_PREFIX}1")
        val pinIdx = order.indexOf(LINKED_PLACE_LAYER_ID)
        val startIdx = order.indexOf(ROUTE_START_LAYER_ID)

        assertTrue("alt casing < alt line < chosen casing < chosen line in $order", altCasingIdx in 0 until altLineIdx)
        assertTrue("alt line must sit under chosen route casing in $order", altLineIdx < mainCasingIdx)
        assertTrue("chosen line must sit under alt label in $order", mainLineIdx < altLabelIdx)
        assertTrue("alt label must sit under place pin and start mark in $order", altLabelIdx < pinIdx && pinIdx < startIdx)
    }

    /**
     * A stop added while the open route's line still draws in (a second answer for the same route,
     * new points, before 600 ms): the line goes on from where it was and has drawn in when the first
     * drawing would have, never cut back to its start. (The stub style keeps no gradient to read, so
     * the end of the drawing is what the test sees.)
     */
    @Test
    fun aStopEditedWhileTheLineDrawsInGoesOnFromWhereItWas() {
        val pointsState = mutableStateOf(listOf(origin, destination))
        var drawnCalls = 0
        // The clock moves only when the test says, from the first frame of the line on.
        compose.mainClock.autoAdvance = false
        composeOrderedLayers(
            waitFor = { it.any { (id, _) -> id == ROUTE_LAYER_ID } },
            afterSet = {
                compose.mainClock.advanceTimeByFrame()
                assertEquals("still drawing in", 0, drawnCalls)
                compose.mainClock.advanceTimeBy(320)
                compose.runOnUiThread {
                    pointsState.value = listOf(origin, stopPoint, destination)
                    Snapshot.sendApplyNotifications()
                }
                // 720 ms after the first answer: its 600 ms drawing has ended; drawing again from the
                // start for the second answer would end only after 920 ms.
                compose.mainClock.advanceTimeBy(400)
                assertEquals("drawn in on the first answer's time", 1, drawnCalls)
                compose.mainClock.advanceTimeBy(1_000)
                assertEquals("told once", 1, drawnCalls)
            },
        ) {
            MapPinAndRouteOverlays(
                routePoints = pointsState.value,
                routeKey = "1/${destinationPlace.uri}",
                routeDrawn = false,
                onRouteDrawn = { drawnCalls++ },
                routeStart = null,
                visibleStops = emptyList<RouteStop>() to 1,
                onSelectStop = null,
                markedStep = null,
                savedPins = emptyList(),
                onSelectSavedPin = {},
                pinnedPoint = null,
                grownPin = null,
                onGrownPinChange = {},
                searchResults = null,
                selectedSearchResult = null,
                pinsUnderPage = false,
                onSelectSearchResult = {},
            )
        }
    }

    @Test
    fun routeStopPinsShareOneFeatureCollectionSourceAndValidNumberFiltersAcrossUpdates() {
        val stop1 = RouteStop(stopPlace.uri, stopPoint, stopPlace.name.orEmpty(), stopPlace.osm)
        val stop2 = RouteStop(destinationPlace.uri, destination, destinationPlace.name.orEmpty(), destinationPlace.osm)
        val stopsState = mutableStateOf(listOf(stop1))
        val firstNumberState = mutableStateOf(1)
        val layers =
            composeOrderedLayers(
                waitFor = { it.any { (id, _) -> id == "${ROUTE_STOP_LAYER_PREFIX}1" } },
                afterSet = { query ->
                    assertEquals(listOf("${ROUTE_STOP_LAYER_PREFIX}1"), query().map { it.first })
                    compose.runOnUiThread {
                        stopsState.value = listOf(stop1, stop2)
                        Snapshot.sendApplyNotifications()
                    }
                    compose.waitUntil(5_000) {
                        query().map { it.first } ==
                            listOf("${ROUTE_STOP_LAYER_PREFIX}1", "${ROUTE_STOP_LAYER_PREFIX}2")
                    }
                    val grown = query()
                    val sources = grown.map { it.second.getString("source") }.toSet()
                    assertEquals("all stop layers should share one GeoJSON source: $grown", 1, sources.size)
                    for ((id, json) in grown) {
                        assertTrue("filter of $id must be a JSON array: $json", json.optJSONArray("filter") != null)
                    }

                    // Shrinking 2 -> 1 removes the second stop layer.
                    compose.runOnUiThread {
                        stopsState.value = listOf(stop2)
                        Snapshot.sendApplyNotifications()
                    }
                    compose.waitUntil(5_000) { query().map { it.first } == listOf("${ROUTE_STOP_LAYER_PREFIX}1") }

                    // Advancing firstNumber during guidance numbers stops ahead from firstNumber.
                    compose.runOnUiThread {
                        stopsState.value = listOf(stop1, stop2)
                        firstNumberState.value = 3
                        Snapshot.sendApplyNotifications()
                    }
                    compose.waitUntil(5_000) {
                        query().map { it.first } ==
                            listOf("${ROUTE_STOP_LAYER_PREFIX}3", "${ROUTE_STOP_LAYER_PREFIX}4")
                    }

                    // Clearing all stops tears down stop layers cleanly.
                    compose.runOnUiThread {
                        stopsState.value = emptyList()
                        Snapshot.sendApplyNotifications()
                    }
                    compose.waitUntil(5_000) { query().isEmpty() }

                    // Leave a final numbered pin so composeOrderedLayers returns a non-empty snapshot to assert.
                    compose.runOnUiThread {
                        stopsState.value = listOf(stop1, stop2)
                        firstNumberState.value = 1
                        Snapshot.sendApplyNotifications()
                    }
                    compose.waitUntil(5_000) {
                        query().map { it.first } ==
                            listOf("${ROUTE_STOP_LAYER_PREFIX}1", "${ROUTE_STOP_LAYER_PREFIX}2")
                    }
                },
            ) {
                RouteStopPins(stops = stopsState.value, firstNumber = firstNumberState.value, onSelect = {})
            }
        assertEquals(listOf("${ROUTE_STOP_LAYER_PREFIX}1", "${ROUTE_STOP_LAYER_PREFIX}2"), layers.map { it.first })
    }

    @Test
    fun fuelSearchPricePinsLayerOrderMinZoomCollisionAndSelection() {
        val nowEpochSec = 1_800_000_000L
        val meta =
            FuelCountryMeta(
                country = "fr",
                sourceName = "Prix des carburants",
                sourceUrl = "https://www.prix-carburants.gouv.fr/",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = nowEpochSec - 3_600L,
                sourceUpdatedAt = nowEpochSec - 7_200L,
                stationCount = 4,
                file = "fr.json.gz",
                sha256 = "",
            )

        fun fuelResult(
            id: Long,
            name: String,
            price: Double?,
            ageSec: Long = 600L,
        ): SearchResult {
            val osm = OsmId(OsmType.Node, id)
            val point = GeoPoint(48.8566 + id * 0.001, 2.3522)
            val prices =
                price?.let {
                    FuelStationPrices(
                        station =
                            FuelStation(
                                id = "st-$id",
                                country = "fr",
                                lat = point.lat,
                                lon = point.lon,
                                name = name,
                                prices = listOf(FuelPriceEntry(FuelGrade.Diesel, it, updatedAtEpochSec = nowEpochSec - ageSec)),
                            ),
                        meta = meta,
                    )
                }
            return SearchResult(
                place = PlaceRef(uri = osm.url, name = name, point = point, osm = osm, source = PlaceSource.Map),
                kind = PlaceKind.Fuel,
                inView = true,
                fuelPrices = prices,
            )
        }

        val plain = fuelResult(1L, "Plain Station", price = null)
        val stale = fuelResult(2L, "Stale Station", price = 1.499, ageSec = 200 * 3_600L)
        val expensive = fuelResult(3L, "Expensive Station", price = 1.859)
        val cheapest = fuelResult(4L, "Cheapest Station", price = 1.629)
        val selected = fuelResult(5L, "Picked Station", price = 1.749)

        val layers =
            composeOrderedLayers {
                MapPinAndRouteOverlays(
                    routePoints = null,
                    routeKey = null,
                    routeDrawn = true,
                    onRouteDrawn = {},
                    routeStart = null,
                    visibleStops = emptyList<RouteStop>() to 1,
                    onSelectStop = null,
                    markedStep = null,
                    savedPins = emptyList(),
                    onSelectSavedPin = {},
                    pinnedPoint = null,
                    grownPin = null,
                    onGrownPinChange = {},
                    searchResults = listOf(plain, stale, expensive, cheapest, selected),
                    selectedSearchResult = selected,
                    pinsUnderPage = false,
                    onSelectSearchResult = {},
                    activeFuelGrade = FuelGrade.Diesel,
                    dark = false,
                    satellite = false,
                    nowEpochSec = nowEpochSec,
                )
            }
        val order = layers.map { it.first }
        val byId = layers.toMap()

        val plainLayerId = "${SEARCH_RESULTS_LAYER_PREFIX}fuel"
        val pricedBelowZoomId = "${SEARCH_RESULTS_LAYER_PREFIX}priced-plain-fuel"
        val expensiveLayerId = "${SEARCH_RESULTS_LAYER_PREFIX}fuel-${expensive.place.uri}"
        val cheapestLayerId = "${SEARCH_RESULTS_LAYER_PREFIX}fuel-${cheapest.place.uri}"
        val staleLayerId = "${SEARCH_RESULTS_LAYER_PREFIX}fuel-${stale.place.uri}"

        assertTrue("stale price must keep plain pin rather than price pill: $order", staleLayerId !in order)
        assertTrue("plain unpriced layer missing: $order", plainLayerId in order)
        assertTrue("priced below-zoom plain fallback missing: $order", pricedBelowZoomId in order)
        assertTrue("expensive price layer missing: $order", expensiveLayerId in order)
        assertTrue("cheapest price layer missing: $order", cheapestLayerId in order)
        assertTrue("selected plain fallback missing: $order", SEARCH_SELECTED_PLAIN_LAYER_ID in order)
        assertTrue("selected price layer missing: $order", SEARCH_SELECTED_LAYER_ID in order)

        // Plain pins < price pills (expensive before cheapest) < selected pin.
        val plainIdx = order.indexOf(plainLayerId)
        val expensiveIdx = order.indexOf(expensiveLayerId)
        val cheapestIdx = order.indexOf(cheapestLayerId)
        val selectedIdx = order.indexOf(SEARCH_SELECTED_LAYER_ID)
        assertTrue("plain pins must sit below price pills: $order", plainIdx < expensiveIdx)
        assertTrue("expensive pill must compose before cheapest so cheapest wins collision: $order", expensiveIdx < cheapestIdx)
        assertTrue("selected pill must compose topmost: $order", cheapestIdx < selectedIdx)

        // Price pills start at zoom 13 and participate in collision (allowOverlap=false), whereas selected always shows.
        assertEquals(FUEL_PRICE_PIN_MIN_ZOOM.toDouble(), byId.getValue(cheapestLayerId).getDouble("minzoom"), 0.01)
        assertEquals(FUEL_PRICE_PIN_MIN_ZOOM.toDouble(), byId.getValue(pricedBelowZoomId).getDouble("maxzoom"), 0.01)
        assertEquals(false, byId.getValue(cheapestLayerId).getJSONObject("layout").getBoolean("icon-allow-overlap"))
        assertEquals(false, byId.getValue(cheapestLayerId).getJSONObject("layout").getBoolean("icon-ignore-placement"))
        assertEquals(false, byId.getValue(plainLayerId).getJSONObject("layout").getBoolean("icon-allow-overlap"))
        assertEquals(FUEL_PRICE_PIN_MIN_ZOOM.toDouble(), byId.getValue(SEARCH_SELECTED_LAYER_ID).getDouble("minzoom"), 0.01)
        assertEquals(FUEL_PRICE_PIN_MIN_ZOOM.toDouble(), byId.getValue(SEARCH_SELECTED_PLAIN_LAYER_ID).getDouble("maxzoom"), 0.01)
        assertEquals(true, byId.getValue(SEARCH_SELECTED_LAYER_ID).getJSONObject("layout").getBoolean("icon-allow-overlap"))
        assertEquals(false, byId.getValue(SEARCH_SELECTED_LAYER_ID).getJSONObject("layout").getBoolean("icon-ignore-placement"))

        // Below zoom 13 plain unpriced pins stay overlapping just as before price pins existed.
        val plainBelowZoomId = "${SEARCH_RESULTS_LAYER_PREFIX}plain-fuel"
        assertTrue("plain below-zoom layer missing: $order", plainBelowZoomId in order)
        assertEquals(FUEL_PRICE_PIN_MIN_ZOOM.toDouble(), byId.getValue(plainBelowZoomId).getDouble("maxzoom"), 0.01)
        assertEquals(true, byId.getValue(plainBelowZoomId).getJSONObject("layout").getBoolean("icon-allow-overlap"))
        assertEquals(true, byId.getValue(plainBelowZoomId).getJSONObject("layout").getBoolean("icon-ignore-placement"))
        assertEquals(FUEL_PRICE_PIN_MIN_ZOOM.toDouble(), byId.getValue(plainLayerId).getDouble("minzoom"), 0.01)
    }

    @Test
    fun expiredFuelPriceLeavesPinOnMinuteClockTick() {
        val minuteBoundaryMs = 1_800_000_000_000L
        var nowMs = minuteBoundaryMs - 50L
        val meta =
            FuelCountryMeta(
                country = "fr",
                sourceName = "Prix des carburants",
                sourceUrl = "https://www.prix-carburants.gouv.fr/",
                rhythmHours = 24,
                priceRhythmHours = 1,
                fetchedAt = (minuteBoundaryMs / 1000L) - 60L,
                sourceUpdatedAt = (minuteBoundaryMs / 1000L) - 60L,
                stationCount = 1,
                file = "fr.json.gz",
            )
        val osm = OsmId(OsmType.Node, 44L)
        val station =
            FuelStation(
                id = "st-44",
                country = "fr",
                lat = 48.8566,
                lon = 2.3522,
                name = "Total Minute",
                prices =
                    listOf(
                        FuelPriceEntry(
                            FuelGrade.Diesel,
                            1.679,
                            // Fresh at nowMs (3600 s old <= 3600 s), expires as soon as minuteBoundaryMs passes.
                            updatedAtEpochSec = (minuteBoundaryMs / 1000L) - 3_600L,
                        ),
                    ),
            )
        val result =
            SearchResult(
                place = PlaceRef(osm.url, "Total Minute", GeoPoint(station.lat, station.lon), osm, PlaceSource.Map),
                kind = PlaceKind.Fuel,
                inView = true,
                fuelPrices = FuelStationPrices(station, meta),
            )
        val priceLayerId = "${SEARCH_RESULTS_LAYER_PREFIX}fuel-${result.place.uri}"
        val plainLayerId = "${SEARCH_RESULTS_LAYER_PREFIX}fuel"
        composeOrderedLayers(
            waitFor = { it.any { (id, _) -> id == priceLayerId } },
            afterSet = { query ->
                nowMs = minuteBoundaryMs + 1_000L
                compose.waitUntil(5_000) {
                    val ids = query().map { it.first }
                    priceLayerId !in ids && plainLayerId in ids
                }
            },
        ) {
            MapPinAndRouteOverlays(
                routePoints = null,
                routeKey = null,
                routeDrawn = true,
                onRouteDrawn = {},
                routeStart = null,
                visibleStops = emptyList<RouteStop>() to 1,
                onSelectStop = null,
                markedStep = null,
                savedPins = emptyList(),
                onSelectSavedPin = {},
                pinnedPoint = null,
                grownPin = null,
                onGrownPinChange = {},
                searchResults = listOf(result),
                selectedSearchResult = null,
                pinsUnderPage = false,
                onSelectSearchResult = {},
                activeFuelGrade = FuelGrade.Diesel,
                nowEpochSec = null,
                nowClock = { Instant.fromEpochMilliseconds(nowMs) },
            )
        }
    }

    private fun composeOrderedLayers(
        waitFor: (List<Pair<String, JSONObject>>) -> Boolean = { it.any { (id, _) -> id == SEARCH_SELECTED_LAYER_ID } },
        afterSet: ((() -> List<Pair<String, JSONObject>>) -> Unit) = {},
        content: @androidx.compose.runtime.Composable () -> Unit,
    ): List<Pair<String, JSONObject>> {
        val styleBindingClass = Class.forName("org.maplibre.compose.style.StyleBinding")
        val styleNodeClass = Class.forName("org.maplibre.compose.style.StyleNode")
        val applierClass = Class.forName("org.maplibre.compose.style.MapNodeApplier")
        val layerNodeClass = Class.forName("org.maplibre.compose.style.LayerNode")

        @Suppress("UNCHECKED_CAST")
        val localStyleNode =
            Class
                .forName("org.maplibre.compose.style.RememberStyleCompositionKt")
                .getMethod("getLocalStyleNode")
                .invoke(null) as ProvidableCompositionLocal<Any>
        val styleBinding = stubStyleBinding(styleBindingClass)
        val resolvedImageClass = Class.forName("org.maplibre.compose.map.ResolvedStyleImage")
        val resolvedImageCompanion = resolvedImageClass.getField("Companion").get(null)
        val imageStretchClass = Class.forName("org.maplibre.compose.util.ImageStretch")
        val fromBitmapDefault =
            resolvedImageCompanion.javaClass.getMethod(
                "fromBitmap\$default",
                resolvedImageCompanion.javaClass,
                ImageBitmap::class.java,
                Boolean::class.javaPrimitiveType,
                imageStretchClass,
                Int::class.javaPrimitiveType,
                Any::class.java,
            )
        val dummyBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        val dummyImage = fromBitmapDefault.invoke(null, resolvedImageCompanion, dummyBitmap, false, null, 6, null)!!
        val prepareImage: suspend (Any?) -> Any? = { dummyImage }
        val publish: (Any?) -> Unit = {}
        val getChildren = styleNodeClass.getMethod("getChildren")
        val getDefinition = layerNodeClass.getMethod("getDefinition")
        var styleNode: Any? = null

        fun currentLayers(): List<Pair<String, JSONObject>> {
            val node = styleNode ?: return emptyList()
            val children = getChildren.invoke(node) as List<*>
            return children.filter { layerNodeClass.isInstance(it) }.map { layerNode ->
                val def = getDefinition.invoke(layerNode)!!
                val id = def.javaClass.getMethod("getId").invoke(def) as String
                val value = def.javaClass.getMethod("getValue").invoke(def)!!
                id to JSONObject(value.toString())
            }
        }

        compose.setContent {
            val parentContext = rememberCompositionContext()
            val scope = rememberCoroutineScope()
            DisposableEffect(Unit) {
                val node =
                    styleNodeClass
                        .getConstructor(
                            styleBindingClass,
                            CoroutineScope::class.java,
                            Set::class.java,
                            Set::class.java,
                            Function2::class.java,
                            Function1::class.java,
                        ).newInstance(styleBinding, scope, emptySet<String>(), emptySet<String>(), prepareImage, publish)
                styleNode = node
                @Suppress("UNCHECKED_CAST")
                val applier = applierClass.getConstructor(styleNodeClass).newInstance(node) as Applier<Any?>
                val subComposition = Composition(applier, parentContext)
                subComposition.setContent {
                    CompositionLocalProvider(localStyleNode provides node) {
                        content()
                    }
                }
                onDispose {
                    subComposition.dispose()
                    styleNodeClass.getMethod("close").invoke(node)
                    styleNode = null
                }
            }
        }
        compose.waitUntil(5_000) { waitFor(currentLayers()) }
        afterSet(::currentLayers)
        return currentLayers()
    }

    private fun stubStyleBinding(styleBindingClass: Class<*>): Any =
        Proxy.newProxyInstance(
            styleBindingClass.classLoader,
            arrayOf(styleBindingClass),
        ) { _, method, _ ->
            when (method.name) {
                "getBaseLayers" -> emptyList<Any>()

                "getBaseSources" -> emptyMap<String, Any>()

                "sourceIds", "layerIds" -> emptyList<String>()

                "isLoaded", "addLayer", "addSource", "addGeoJsonSource" -> true

                "layerExists", "sourceExists", "imageExists", "removeImage" -> false

                "getSupportsPlacementTransitions",
                "getSupportsSky",
                "getSupportsProjection",
                "getSupportsCustomDemEncoding",
                "getSupportsRasterDemScheme",
                -> false

                "getAnimatorDurationScale" -> 1f

                else -> null
            }
        }
}
