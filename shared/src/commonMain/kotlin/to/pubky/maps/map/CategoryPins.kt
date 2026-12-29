package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.Source
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.getBaseSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import to.pubky.maps.links.OsmId
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.badgeIcon
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.categoryOnMap
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.ui.MapColors
import to.pubky.maps.write.SavedEntry
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The id of the layers of [CategoryPins] start with it (one per source of points of interest). */
internal const val CATEGORY_LAYER_PREFIX = "search-category-"

/** Smaller than a result's pin (24 x 30 dp), as Google Maps' dots for the places beyond its list. */
private val CategoryPinSize = DpSize(18.dp, 18.dp)

private val CATEGORY_SOURCE_LAYERS = setOf("poi", "pois")

/** True when this style's POI sources include a layer [CategoryPins] can query for category badges. */
internal fun PoiBase.hasCategorySources(): Boolean = sources.any { it.sourceLayer in CATEGORY_SOURCE_LAYERS }

/**
 * The style filter of the base map's points of interest of [category] in the source layer
 * [sourceLayer], those with a name (a place page needs one) and none of the tile ids [without] (the
 * places search already pins). OpenMapTiles' `poi` names a point's OSM value as its `subclass`
 * (`amenity=cafe` is `class=cafe`, `subclass=cafe`; `shop=books` is `class=library`,
 * `subclass=books`), Shortbread's `pois` gives it under its key (`amenity=cafe`). Null for any other
 * source layer (Shortbread's `public_transport`), whose points are of no category.
 */
internal fun categoryFilterOf(
    category: SearchCategory,
    sourceLayer: String,
    without: List<Long>,
): JsonArray? {
    val ofCategory =
        when (sourceLayer) {
            "poi" -> {
                expr(
                    "match",
                    expr("get", "subclass"),
                    JsonArray(category.tags.map { JsonPrimitive(it.value) }.distinct()),
                    true,
                    false,
                )
            }

            "pois" -> {
                expr("any", *category.tags.map { expr("==", expr("get", it.key), it.value) }.toTypedArray())
            }

            else -> {
                return null
            }
        }
    val base = if (category.allowsUnnamed) ofCategory else expr("all", expr("has", "name"), ofCategory)
    if (without.isEmpty()) return base
    val pinned = expr("match", expr("id"), JsonArray(without.distinct().map(::JsonPrimitive)), true, false)
    return if (category.allowsUnnamed) {
        expr("all", ofCategory, expr("!", pinned))
    } else {
        expr("all", expr("has", "name"), ofCategory, expr("!", pinned))
    }
}

/** The tile ids of the places search pins already ([results], and [selected] when not one of them). */
internal fun pinnedTileIds(
    results: List<SearchResult>,
    selected: SearchResult?,
): List<Long> = (results + listOfNotNull(selected)).mapNotNull { it.place.osm }.flatMap(::tileIdsOf).distinct()

/**
 * The tile ids [CategoryPins] gives no mark: the places search pins already ([pinnedTileIds]), the
 * Pubky places drawn highlighted ([highlights]) and the saved places [SavedPins] draws under the
 * marks ([saved]), which keep their own look and open their own page: a mark over a saved place
 * would hide its bookmark badge and open it as a search result. With no results, the tile ids
 * [OutdoorPins] gives no badge, for the same reason.
 */
internal fun categoryUnmarkedIds(
    results: List<SearchResult>,
    selected: SearchResult?,
    highlights: List<PoiHighlight>,
    saved: List<SavedEntry>,
    hiddenOsmIds: Set<OsmId> = emptySet(),
): List<Long> =
    (
        pinnedTileIds(results, selected) + highlights.flatMap { it.tileIds } +
            saved.mapNotNull { osmIdFromUrl(it.place) }.flatMap(::tileIdsOf) +
            hiddenOsmIds.flatMap(::tileIdsOf)
    ).distinct()

/**
 * Whether a tap the map's layers did not take reads the base map's layer [id] (of the source layer
 * [sourceLayer]) for a point of interest to open: those of [PoiSourceLayers], but not the marks of a
 * category search nor of Outdoor essentials, which take their own taps (they pick a result, or open
 * the place named by its kind); a tap beside a mark must not open a place the base map may not even
 * draw there.
 */
internal fun isTappablePoiLayer(
    id: String,
    sourceLayer: String?,
): Boolean = sourceLayer in PoiSourceLayers && !id.startsWith(CATEGORY_LAYER_PREFIX) && !id.startsWith(OUTDOOR_LAYER_PREFIX)

/**
 * The search result of a base map point of interest a category mark stands for: the place its tap
 * opens ([tappedPlace]), with the kind of its icon. Null without an OSM id or a name.
 */
internal fun categoryPinResult(
    id: Long?,
    properties: Map<String, String>,
    lat: Double,
    lon: Double,
    category: SearchCategory? = null,
): SearchResult? {
    val named = (properties["name"] ?: properties["name_int"])?.isNotBlank() == true
    val props =
        if (named || category?.allowsUnnamed != true) {
            properties
        } else {
            val tag = category.tags.firstOrNull()
            val fallback =
                properties["subclass"]?.let { categoryOf(tag?.key ?: "amenity", it, photonType = null) }
                    ?: tag?.let { t ->
                        val valProp = properties[t.key] ?: t.value
                        categoryOf(t.key, valProp, photonType = null)
                    }
                    ?: return null
            properties + ("name" to fallback)
        }
    val place = tappedPlace(id, props, mapPoint(lat, lon)) ?: return null
    return SearchResult(place = place, kind = kindOfTileFeature(props), inView = true, fromMapData = true)
}

/**
 * Every place of a [category] search in view, beyond the results' own pins: a small red badge with
 * the category's glyph on each named point of interest of that kind the base map's tiles hold
 * ([categoryFilterOf]), so the map shows all the cafés of the old town when Photon lists ten. The
 * tiles hold every point of interest from zoom 14 (OpenMapTiles' `poi`, Shortbread's `pois`), so no
 * server is asked, and it works offline in a downloaded area too. Where they crowd, the badges give
 * way to each other, the better known first (OpenMapTiles' `rank`, lower first; Shortbread's points
 * have none and rank the same), so the 532 restaurants a z14 tile of Zürich's old town holds make no
 * red carpet at the zoom a city search ends on, as Google Maps' dots thin out; zooming in shows those
 * that gave way. A badge also hides the base map's labels and icons under it (its own place's among
 * them), as Google Maps' results do: MapLibre lets symbols collide with each other only by taking
 * part in the placement every label takes part in. The tile ids [pinned] ([categoryUnmarkedIds])
 * have none. Tapping one picks it as a result ([onSelect]).
 */
@Composable
internal fun CategoryPins(
    base: PoiBase,
    category: SearchCategory,
    pinned: List<Long>,
    onSelect: (SearchResult) -> Unit,
) {
    val painter = rememberVectorPainter(remember(category.kind) { badgeIcon(category.kind, MapColors.Pin) })
    for ((index, poiSource) in base.sources.withIndex()) {
        key(poiSource) {
            val filter = remember(category, poiSource.sourceLayer, pinned) { categoryFilterOf(category, poiSource.sourceLayer, pinned) }
            // Null when the style has no such source (it changed under the read).
            val styleSource: Source? = getBaseSource(poiSource.source)
            val source = styleSource as? VectorSource
            if (source != null && filter != null) {
                SymbolLayer(
                    id = "$CATEGORY_LAYER_PREFIX$index",
                    source = source,
                    sourceLayer = poiSource.sourceLayer,
                    filter = expressionOf(filter),
                    iconImage = image(painter, CategoryPinSize),
                    sortKey = expressionOf(poiRank),
                    // Placed before the base map's labels (the layer is above them), so a badge wins over
                    // them and over the badges after it in [poiRank]'s order. With ignore-placement the
                    // badges would not see each other either: a symbol that ignores placement is kept
                    // out of the collision index every symbol is checked against.
                    iconAllowOverlap = const(false),
                    iconIgnorePlacement = const(false),
                    onClick = { clicked -> clickedCategoryPin(clicked.firstOrNull(), category, onSelect) },
                )
            }
        }
    }
}

/** Picks the point of interest a tap on a category mark hit. */
private fun clickedCategoryPin(
    clicked: Feature<*, JsonObject?>?,
    category: SearchCategory,
    onSelect: (SearchResult) -> Unit,
): ClickResult {
    val at = (clicked?.geometry as? Point)?.coordinates ?: return ClickResult.Pass
    val result =
        categoryPinResult(tileIdOf(clicked.id), clicked.properties.strings(), at.latitude, at.longitude, category)
            ?: return ClickResult.Pass
    onSelect(result)
    return ClickResult.Consume
}

/** How long [ListCategoryMarksEffect] waits for map marks after search sources finish before settling empty. */
val CATEGORY_MARKS_WAIT_LIMIT: Duration = 3.seconds

/**
 * Lists the places a search for a kind of place marks on the map ([CategoryPins]) under its results:
 * while the results of [state] are listed and the map is still on the area searched
 * ([SearchState.markedArea]), the marks in view go to [controller] ([SearchController.mapMarked]),
 * as [categoryMarkReads] reads them. So a kind of place Photon lists few of, or none, lists the
 * places the map shows.
 */
@Composable
internal fun ListCategoryMarks(
    controller: SearchController,
    state: SearchState,
    mapState: MapState,
    hasPoiSources: Boolean? = null,
) {
    ListCategoryMarksEffect(
        controller = controller,
        state = state,
        idle = mapState.events.filter { it == MapEvent.Idle }.map { },
        hasPoiSources = hasPoiSources,
        idleKey = mapState,
    ) { category ->
        mapState.categoryMarks(category)
    }
}

/**
 * Feeds base-map category marks into [controller] via [categoryMarkReads] while [state] lists
 * results for the searched area, settling as empty if no marks arrive within [waitLimit] after all
 * search sources finish.
 */
@Composable
fun ListCategoryMarksEffect(
    controller: SearchController,
    state: SearchState,
    idle: Flow<Unit>,
    hasPoiSources: Boolean? = null,
    idleKey: Any? = idle,
    waitLimit: Duration = CATEGORY_MARKS_WAIT_LIMIT,
    wait: suspend (Duration) -> Unit = { delay(it) },
    readMarks: suspend (SearchCategory?) -> List<SearchResult>?,
) {
    val active = state.takeIf { it.categoryOnMap != null && it.mode == SearchMode.Results && it.resultsAreCurrent }
    val area = active?.markedArea
    val query = active?.resultsQuery
    val category = active?.categoryOnMap
    val filters = active?.filters
    val noPoiSources = hasPoiSources == false
    val currentState by rememberUpdatedState(state)
    val currentHasPoiSources by rememberUpdatedState(hasPoiSources)
    val currentIdle by rememberUpdatedState(idle)
    val currentReadMarks by rememberUpdatedState(readMarks)
    val currentWait by rememberUpdatedState(wait)

    LaunchedEffect(controller, idleKey, query, area, category, filters, noPoiSources, waitLimit) {
        val activeQuery = query ?: return@LaunchedEffect
        val activeCategory = category ?: return@LaunchedEffect
        if (area == null) return@LaunchedEffect
        categoryMarkReads(
            idle = currentIdle,
            hasPoiSources = if (noPoiSources) false else currentHasPoiSources,
            settled = snapshotFlow { currentState.sourcesSettled && !currentState.marksRead },
            refresh =
                snapshotFlow {
                    Triple(
                        currentState.results,
                        currentState.hiddenTooShortOsmIds,
                        currentHasPoiSources == true,
                    )
                }.drop(1).map { },
            waitLimit = waitLimit,
            wait = { currentWait(it) },
        ) { currentReadMarks(activeCategory) }
            .collect { controller.mapMarked(activeQuery, it) }
    }
}

/**
 * The marks [read] gives at once (when already drawn) and each time the map is next [idle] (its
 * marks drawn), leaving out reads that could not tell (null: no layer of the marks yet, or the
 * style changing), which would otherwise empty the list for a moment. An initial `onStart` read
 * that returns empty is ignored until [idle] confirms the newly mounted layer really drew nothing;
 * if no marks arrive within [waitLimit] after [settled] becomes true, emits an empty list once so
 * [SearchState.marksRead] settles, while continuing to emit marks read on later [idle] events.
 * When [hasPoiSources] is false (a style with no base category POI sources or no loaded style),
 * emits an empty list at once so [SearchState.marksRead] settles.
 */
internal fun categoryMarkReads(
    idle: Flow<Unit>,
    hasPoiSources: Boolean? = null,
    settled: Flow<Boolean> = flowOf(false),
    refresh: Flow<Unit> = emptyFlow(),
    waitLimit: Duration = CATEGORY_MARKS_WAIT_LIMIT,
    wait: suspend (Duration) -> Unit = { delay(it) },
    read: suspend () -> List<SearchResult>?,
): Flow<List<SearchResult>> =
    if (hasPoiSources == false) {
        flowOf(emptyList())
    } else {
        channelFlow {
            val stateMutex = Mutex()
            var emitted = false
            var timeoutJob: Job? = null

            suspend fun tryRead(fromIdle: Boolean) {
                val marks = read()?.takeIf { fromIdle || it.isNotEmpty() } ?: return
                stateMutex.withLock {
                    emitted = true
                    timeoutJob?.cancel()
                    timeoutJob = null
                }
                send(marks)
            }

            launch {
                settled.distinctUntilChanged().collect { done ->
                    if (done) {
                        stateMutex.withLock {
                            if (!emitted && timeoutJob == null) {
                                timeoutJob =
                                    this@channelFlow.launch {
                                        wait(waitLimit)
                                        val timedOut =
                                            stateMutex.withLock {
                                                ensureActive()
                                                if (!emitted) {
                                                    emitted = true
                                                    timeoutJob = null
                                                    true
                                                } else {
                                                    false
                                                }
                                            }
                                        if (timedOut) send(emptyList())
                                    }
                            }
                        }
                    } else {
                        stateMutex.withLock {
                            timeoutJob?.cancel()
                            timeoutJob = null
                        }
                    }
                }
            }
            // Launch initial read before idle so buffered test flows keep onStart -> idle order without blocking settled.
            launch {
                tryRead(fromIdle = false)
            }
            launch {
                idle.collect { tryRead(fromIdle = true) }
            }
            launch {
                refresh.collect { tryRead(fromIdle = false) }
            }
        }
    }

/**
 * The places the marks of a category search drawn in view stand for ([categoryPinResult]); null while
 * the map draws none of its layers (not yet, or its style changing), so a read then changes no list.
 */
private suspend fun MapState.categoryMarks(category: SearchCategory?): List<SearchResult>? {
    val size = viewport?.size ?: return null
    return try {
        val layers =
            style.layers
                .filter { it.id.startsWith(CATEGORY_LAYER_PREFIX) }
                .map { it.id }
                .toSet()
        if (layers.isEmpty()) return null
        queryRenderedFeatures(DpRect(DpOffset.Zero, size), layers).mapNotNull { feature ->
            val at = (feature.geometry as? Point)?.coordinates ?: return@mapNotNull null
            categoryPinResult(tileIdOf(feature.id), feature.properties.strings(), at.latitude, at.longitude, category)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A map that cannot answer (its style changing) is read again when next idle.
        null
    }
}
