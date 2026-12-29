package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.call
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.format
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.padding
import org.maplibre.compose.expressions.dsl.span
import org.maplibre.compose.expressions.dsl.textOffset
import org.maplibre.compose.expressions.dsl.verbatim
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.ExpressionValue
import org.maplibre.compose.expressions.value.ImageValue
import org.maplibre.compose.expressions.value.StringValue
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.VectorTileSourceHandle
import org.maplibre.compose.sources.getBaseSource
import org.maplibre.compose.style.BaseStyle
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.place.MapPlace
import to.pubky.maps.search.badgeIcon
import to.pubky.maps.search.ringIcon
import to.pubky.maps.ui.MapColors
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val PubkyPoiSize = DpSize(24.dp, 24.dp)

/** How long a style whose files could not be read waits before its icons are asked again. */
private val STYLE_ICONS_RETRY = 30.seconds

/**
 * The base map's sources of points of interest, the font its labels use, its lowest layer of
 * place names ([placeNamesLayerOf]), its overlay anchor ([overlayAnchorOf]), where the map
 * draws points of interest the style draws none of ([addedPoisOf]), its lowest layer of street
 * names ([streetNamesLayerOf]), and its lowest Satellite overlay layer ([satelliteAnchorOf]), read
 * from the style at [styleUrl].
 */
internal data class PoiBase(
    val sources: List<PoiSource>,
    val font: List<String>?,
    val styleUrl: String?,
    val placeNames: String?,
    val overlayAnchor: String? = null,
    val addedPois: AddedPois? = null,
    val streetNames: String? = null,
    val satelliteAnchor: String? = null,
)

/** Tile features matching Pubky places: their [properties] and the base style [sources] that held each tile id. */
internal data class FoundTiles(
    val properties: Map<Long, Map<String, String>> = emptyMap(),
    val sources: Map<Long, Set<String>> = emptyMap(),
)

/**
 * What the base map's tiles say of the Pubky places: the style's sources of points of interest
 * ([base]), which places they hold as one ([found], by tile id), and which base style sources are
 * currently drawn by [PubkyPoiHighlights] ([drawnSources]). Made before the map, read by its
 * layers ([split]) and tap handler ([drawnHighlights]), filled by [TrackPubkyPois] once the map is there.
 */
@Stable
internal class PoiTiles {
    var base by mutableStateOf<PoiBase?>(null)
    var found by mutableStateOf(FoundTiles())
    var drawnSources by mutableStateOf<Set<String>>(emptySet())

    /** The base style's own icons of its points of interest, by source ([StyleIcons]); empty until read, or when it has none. */
    var icons by mutableStateOf<Map<PoiSource, PoiIcon>>(emptyMap())

    /** [places] split into highlighted points of interest and dots ([pubkyPois]). */
    fun split(places: List<MapPlace>): PubkyPois =
        if (base == null) PubkyPois(dots = places) else pubkyPois(places, found.properties, found.sources)

    /** The highlights of [places] whose base style source is currently drawn by [PubkyPoiHighlights]. */
    fun drawnHighlights(places: List<MapPlace>): List<PoiHighlight> = drawnHighlights(split(places).highlights, drawnSources)
}

/**
 * Keeps [tiles] up to date for [places]: the style's sources each time a style from the list is in
 * place, by its URL ([eachStyleRead]), and from [POI_HIGHLIGHT_MIN_ZOOM], each time the map is idle (its tiles drawn) or the places
 * change, which of the places the tiles hold as a point of interest ([poisFoundOf]). Below that
 * zoom, or before a style is in place, none (every place is a dot). Once a place is highlighted, the style's own icons
 * of its points of interest are read through [styleIcons] (none without it).
 */
@Composable
internal fun TrackPubkyPois(
    tiles: PoiTiles,
    mapState: MapState,
    places: List<MapPlace>,
    styleIcons: StyleIcons?,
) {
    LaunchedEffect(tiles, mapState) {
        // By the style's URL: another style (the other theme, the next server) has other sources.
        eachStyleRead(
            styles =
                snapshotFlow {
                    (mapState.style.baseStyle as? BaseStyle.Uri)?.uri?.takeIf { mapState.style.loadState is StyleLoadState.Ready }
                },
            idle = mapState.events.filter { it == MapEvent.Idle }.map { },
        ) { mapState.poiBase(it) }
            .collect { tiles.base = it }
    }
    val shown by rememberUpdatedState(places)
    val base = tiles.base
    LaunchedEffect(tiles, styleIcons) {
        if (styleIcons == null) {
            tiles.icons = emptyMap()
            return@LaunchedEffect
        }
        // By the style's URL too (the light and dark styles of one server can have the same sources),
        // the one its sources were read from.
        val asks =
            snapshotFlow {
                tiles.base?.let { base ->
                    base.styleUrl?.takeIf { base.sources.isNotEmpty() }?.let { IconsAsk(it, base.sources) }
                }
            }
        styleIconsOf(asks, snapshotFlow { tiles.found.properties.isNotEmpty() }) { styleIcons.of(it.styleUrl, it.sources) }
            .collect { tiles.icons = it }
    }
    LaunchedEffect(tiles, mapState, base) {
        if (base == null || base.sources.isEmpty()) {
            tiles.found = FoundTiles()
            return@LaunchedEffect
        }
        poisFoundOf(
            zooms = snapshotFlow { poiZoomOf(mapState.cameraPosition.zoom) },
            places = snapshotFlow { shown },
            idle = mapState.events.filter { it == MapEvent.Idle }.map { },
            empty = FoundTiles(),
        ) { mapState.poisAmong(base.sources, it) }
            .collect { tiles.found = it }
    }
}

/**
 * Which of the places the tiles hold as a point of interest ([read]), asked at once, again each time
 * the map is [idle] (its tiles drawn; also when it came to rest during the first read,
 * [nowAndOnEach]), and each time the places or the zoom band change; none below
 * [POI_HIGHLIGHT_MIN_ZOOM]. Zoomed out under [POI_HIGHLIGHT_OVER_PLACE_NAMES_ZOOM], none until the
 * map is next idle: the tiles of 14 still loaded mid-gesture hold the cafés and museums the tiles of
 * 13 do not, which the highlights there could not draw, so their places are dots again at once, and
 * the stations highlighted again once the map rests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> poisFoundOf(
    zooms: Flow<PoiZoom>,
    places: Flow<List<MapPlace>>,
    idle: Flow<Unit>,
    empty: T,
    read: suspend (List<MapPlace>) -> T,
): Flow<T> =
    flow {
        var last: PoiZoom? = null
        // Zoomed out under 14 and the map not idle since.
        var settling = false
        emitAll(
            combine(zooms.distinctUntilChanged(), places, ::Pair).transformLatest { (zoom, now) ->
                if (last == PoiZoom.OverPlaceNames && zoom == PoiZoom.UnderPlaceNames) settling = true
                if (zoom != PoiZoom.UnderPlaceNames) settling = false
                last = zoom
                if (zoom == PoiZoom.None || settling) emit(empty)
                if (zoom == PoiZoom.None) return@transformLatest
                (if (settling) idle else idle.nowAndOnEach()).collect {
                    settling = false
                    emit(read(now))
                }
            },
        )
    }

/**
 * What [read] reads of each style in place ([styles]: its key once it is ready, null while none is):
 * null while no style is in place. A style that changes or loads again is read again anyway
 * ([styles] passes through null or another key); a read that fails while the style stays in place
 * (null: the map could not list its layers) is made again each time the map is next [idle], until
 * one succeeds or another style comes. One read at a bad moment would otherwise leave that style
 * without what the read gives until the next style: its [PoiBase] (highlights, added points of
 * interest, street-level photo lines under its labels) or its points of interest from lower zooms
 * ([DensePois]). [idle] is listened to before the first read: a read waits on the map (a layer's
 * properties come through its render loop), so the map can come to rest while it runs, and a read
 * that fails then is made again at once ([nowAndOnEach]) rather than after the user next moves the
 * map.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <S : Any, T : Any> eachStyleRead(
    styles: Flow<S?>,
    idle: Flow<Unit>,
    read: suspend (S) -> T?,
): Flow<T?> =
    styles.transformLatest { style ->
        if (style == null) {
            emit(null)
            return@transformLatest
        }
        idle.nowAndOnEach().first { read(style).also { emit(it) } != null }
    }

/**
 * Unit at once, then once for each [this] (the map coming to rest) after it, listened to before the
 * first Unit goes on, so a rest while the collector handles one is kept: several then count as one
 * ([Channel.CONFLATED]). `onStart { emit(Unit) }` would listen only once the collector handled the
 * first, so a rest meanwhile would be lost, and the next come only when the user moves the map.
 */
internal fun Flow<Unit>.nowAndOnEach(): Flow<Unit> =
    channelFlow {
        // Undispatched: listening before the first Unit is sent, whatever order the dispatcher runs them in.
        launch(start = CoroutineStart.UNDISPATCHED) { collect { send(Unit) } }
        send(Unit)
    }.buffer(Channel.CONFLATED)

/** Whose icons to read: the style at [styleUrl], for its sources of points of interest. */
internal data class IconsAsk(
    val styleUrl: String,
    val sources: List<PoiSource>,
)

/**
 * The base style's own icons for each of [asks] ([read]; null when its files could not be read):
 * none at once for a new ask (the badges draw meanwhile), and its icons once [highlighted] is
 * true, as most views highlight no place. Files that could not be read are asked again [retry]
 * later (still only for a map that highlights one); an ask's icons, once read, stay until the next.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun styleIconsOf(
    asks: Flow<IconsAsk?>,
    highlighted: Flow<Boolean>,
    retry: Duration = STYLE_ICONS_RETRY,
    read: suspend (IconsAsk) -> Map<PoiSource, PoiIcon>?,
): Flow<Map<PoiSource, PoiIcon>> =
    asks.distinctUntilChanged().transformLatest { ask ->
        emit(emptyMap())
        if (ask == null) return@transformLatest
        while (true) {
            highlighted.first { it }
            val icons = read(ask)
            if (icons != null) {
                emit(icons)
                return@transformLatest
            }
            delay(retry)
        }
    }

/** The base style's sources of points of interest and its labels' font; null while the map cannot tell. */
private suspend fun MapState.poiBase(styleUrl: String?): PoiBase? =
    try {
        val layers = style.layers.toList()
        val refs = layers.map { StyleLayerRef(it.source, it.sourceLayer, it.id, it.type) }
        val fonts = layers.filter { it.type == "symbol" }.map { it.getProperty("text-font") }
        PoiBase(
            poiSourcesOf(refs),
            highlightFont(fonts),
            styleUrl,
            placeNamesLayerOf(refs),
            overlayAnchorOf(refs),
            addedPoisOf(refs),
            streetNamesLayerOf(refs),
            satelliteAnchorOf(refs),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The map could not list the style's layers: read again when another style is ready, or the map is next idle (eachStyleRead).
        null
    }

/** The base map's points of interest among [places], by tile id with their properties and sources; empty when the map cannot tell. */
private suspend fun MapState.poisAmong(
    sources: List<PoiSource>,
    places: List<MapPlace>,
): FoundTiles {
    val ids = tileIdsOf(places)
    if (ids.isEmpty()) return FoundTiles()
    val found = HashMap<Long, Map<String, String>>()
    val foundSources = HashMap<Long, MutableSet<String>>()
    for (poiSource in sources) {
        val handle =
            try {
                style.sources[poiSource.source] as? VectorTileSourceHandle
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
        val features =
            try {
                handle.querySourceFeatures(setOf(poiSource.sourceLayer), idIn(ids))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
        for (feature in features) {
            val id = tileIdOf(feature.id) ?: continue
            foundSources.getOrPut(id) { LinkedHashSet() } += poiSource.source
            if (id in found) continue
            found[id] = feature.properties.strings()
        }
    }
    return FoundTiles(found, foundSources)
}

/** Whether a tile feature's id is one of [ids]. */
private fun idIn(ids: List<Long>): Expression<BooleanValue> =
    call("match", feature.id(), verbatim(JsonArray(ids.map(::JsonPrimitive))), const(true), const(false))

/**
 * The base map's points of interest that are Pubky places, drawn over the base map's own, from
 * [POI_HIGHLIGHT_MIN_ZOOM] whatever the style's own zoom for that point is: the style's own icon of
 * the point ([icons]: OpenFreeMap's coloured one, VersaTiles' glyph in teal) in a teal ring, or where
 * the style has none (OpenFreeMap's dark style draws no points of interest, a value its sprite has
 * no image for) a teal badge with the kind's glyph; the name in teal under it. From
 * [POI_HIGHLIGHT_OVER_PLACE_NAMES_ZOOM] they are placed before every label of the base map, so a
 * label in their way gives way (the point's own icon and name among them); zoomed out further they
 * are drawn under the base map's place names ([PoiBase.placeNames]), which are placed first: the
 * names of towns and suburbs stay, a highlight's name in their way is left out. Every icon is drawn,
 * also where two meet; a name with no room is left out. Tapping one opens its place.
 */
@Composable
internal fun PubkyPoiHighlights(
    base: PoiBase,
    pois: PubkyPois,
    icons: Map<PoiSource, PoiIcon>,
    dark: Boolean,
    satellite: Boolean = false,
    onSelect: (MapPlace) -> Unit,
    onDrawnSources: (Set<String>) -> Unit = {},
) {
    // Null when the style has no such source (it changed under the read).
    val sources = resolveVectorSources(base.sources) { getBaseSource(it) as? VectorSource }
    val currentOnDrawnSources by rememberUpdatedState(onDrawnSources)
    SideEffect { currentOnDrawnSources(sources.keys.toSet()) }
    DisposableEffect(Unit) { onDispose { currentOnDrawnSources(emptySet()) } }
    val zoomedOut = HighlightBand("out", POI_HIGHLIGHT_MIN_ZOOM, POI_HIGHLIGHT_OVER_PLACE_NAMES_ZOOM)
    val near = HighlightBand("near", POI_HIGHLIGHT_OVER_PLACE_NAMES_ZOOM, MAX_ZOOM)
    val under = base.placeNames
    if (under != null) {
        // Keyed: another style has its place names in another layer.
        key(under) { Anchor.Below(under) { HighlightLayers(base, sources, pois, icons, dark, satellite, onSelect, zoomedOut) } }
    } else {
        HighlightLayers(base, sources, pois, icons, dark, satellite, onSelect, zoomedOut)
    }
    HighlightLayers(base, sources, pois, icons, dark, satellite, onSelect, near)
}

/** The style spec's default maxzoom of a layer (maplibre-compose's too). */
private const val MAX_ZOOM = 24.0

/** The zooms one set of highlight layers is drawn at, from [minZoom] up to (without) [maxZoom]; [name] is in their ids. */
private data class HighlightBand(
    val name: String,
    val minZoom: Double,
    val maxZoom: Double,
)

/** The layers of [PubkyPoiHighlights] for the zooms of [band]. */
@Composable
private fun HighlightLayers(
    base: PoiBase,
    sources: Map<String, VectorSource>,
    pois: PubkyPois,
    icons: Map<PoiSource, PoiIcon>,
    dark: Boolean,
    satellite: Boolean,
    onSelect: (MapPlace) -> Unit,
    band: HighlightBand,
) {
    val byKind = remember(pois) { pois.highlights.groupBy { it.kind } }
    val allIds = remember(pois) { pois.highlights.flatMap { it.tileIds } }
    val select = { tileId: Long -> pois.placeOf(tileId)?.let(onSelect) ?: Unit }
    for ((index, poiSource) in base.sources.withIndex()) {
        key(poiSource) {
            val source = sources[poiSource.source]
            val icon = icons[poiSource]
            val prefix = "${APP_LAYER_PREFIX}pois-${band.name}-$index"
            if (source != null) {
                if (icon != null) {
                    val ringFill = if (dark && !satellite) MapColors.PubkyPlaceRingDark else Color.White
                    val ring = rememberVectorPainter(remember(ringFill) { ringIcon(ringFill, MapColors.PubkyPlace) })
                    // Under the icon; it takes no room, the icon above it takes the ring's.
                    SymbolLayer(
                        id = "$prefix-ring",
                        source = source,
                        sourceLayer = poiSource.sourceLayer,
                        minZoom = layerMinZoom(band.minZoom),
                        maxZoom = if (band.maxZoom < MAX_ZOOM) layerMinZoom(band.maxZoom) else band.maxZoom.toFloat(),
                        filter = withStyleIcon(allIds, icon, has = true),
                        iconImage = image(ring, PubkyPoiSize),
                        iconAllowOverlap = const(true),
                        iconIgnorePlacement = const(true),
                        // The whole ring opens the place, as a badge does.
                        onClick = { clicked -> clickedPoi(clicked.firstOrNull()?.id, select) },
                    )
                    PubkyPoiLayer(
                        id = "$prefix-own",
                        source = source,
                        sourceLayer = poiSource.sourceLayer,
                        band = band,
                        filter = withStyleIcon(allIds, icon, has = true),
                        iconImage = image(expressionOf<StringValue>(icon.image)),
                        iconSize = icon.size,
                        font = base.font,
                        dark = dark || satellite,
                        onSelect = select,
                        // The ring's room (24 dp) around the smaller icon, and the 2 dp every icon keeps.
                        iconPadding = ((PubkyPoiSize.width.value - icon.dp) / 2 + 2).dp,
                    )
                }
                for ((kind, ofKind) in byKind) {
                    key(kind) {
                        val ids = ofKind.flatMap { it.tileIds }
                        val painter = rememberVectorPainter(remember(kind) { badgeIcon(kind, MapColors.PubkyPlace) })
                        PubkyPoiLayer(
                            id = "$prefix-${kind.name.lowercase()}",
                            source = source,
                            sourceLayer = poiSource.sourceLayer,
                            band = band,
                            filter = if (icon != null) withStyleIcon(ids, icon, has = false) else idIn(ids),
                            iconImage = image(painter, PubkyPoiSize),
                            iconSize = 1f,
                            font = base.font,
                            dark = dark || satellite,
                            onSelect = select,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Whether a tile feature is one of [ids] and the style has ([has]) or has not an image of its own
 * for it ([PoiIcon.image] names one of [PoiIcon.known]).
 */
private fun withStyleIcon(
    ids: List<Long>,
    icon: PoiIcon,
    has: Boolean,
): Expression<BooleanValue> {
    val known = expr("in", icon.image, expr("literal", JsonArray(icon.known.map(::JsonPrimitive))))
    val idMatch = expr("match", expr("id"), JsonArray(ids.map(::JsonPrimitive)), true, false)
    return expressionOf(expr("all", idMatch, if (has) known else expr("!", known)))
}

/** A style's expression (a call, a string, a number or a boolean) as one of the map's. */
internal fun <T : ExpressionValue> expressionOf(json: JsonElement): Expression<T> {
    if (json is JsonArray) return call((json[0] as JsonPrimitive).content, json.drop(1).map(::verbatim))
    val value = json as JsonPrimitive
    return when {
        value.isString -> const(value.content).cast()

        value.booleanOrNull != null -> const(value.boolean).cast()

        // An icon size of 0.7 is the number, not the text "0.7" (which MapLibre refuses).
        else -> const(value.double.toFloat()).cast()
    }
}

@Composable
private fun PubkyPoiLayer(
    id: String,
    source: VectorSource,
    sourceLayer: String,
    band: HighlightBand,
    filter: Expression<BooleanValue>,
    iconImage: Expression<ImageValue?>,
    iconSize: Float,
    font: List<String>?,
    dark: Boolean,
    onSelect: (Long) -> Unit,
    iconPadding: Dp = 2.dp,
) {
    SymbolLayer(
        id = id,
        source = source,
        sourceLayer = sourceLayer,
        minZoom = layerMinZoom(band.minZoom),
        maxZoom = if (band.maxZoom < MAX_ZOOM) layerMinZoom(band.maxZoom) else band.maxZoom.toFloat(),
        filter = filter,
        iconImage = iconImage,
        iconSize = const(iconSize),
        // An SDF icon of the style (a bare glyph) in the Pubky teal; other icons keep their colours.
        iconColor = const(MapColors.PubkyPlace),
        iconPadding = padding(iconPadding, iconPadding, iconPadding, iconPadding),
        // A highlighted place has no dot (pubkyPois.dots), so its badge is always drawn, also over
        // another Pubky badge it would collide with; it still takes its room from the labels drawn
        // after it, the base map's.
        iconAllowOverlap = const(true),
        // Without a font of the style's, the badge draws no name and leaves the map's own in place.
        iconIgnorePlacement = const(font == null),
        textField = format(span(if (font != null) feature["name"].asString(const("")) else const(""))),
        // Asked of the glyph server only for a name to draw.
        textFont = const(font ?: listOf("Noto Sans Regular")),
        textSize = const(13.sp),
        textColor = const(if (dark) MapColors.PubkyPlaceNameDark else MapColors.PubkyPlaceNameLight),
        textHaloColor = const(if (dark) MapColors.NameHaloDark else MapColors.NameHaloLight),
        textHaloWidth = const(1.5.dp),
        textAnchor = const(SymbolAnchor.Top),
        textOffset = textOffset(0.em, 1.1.em),
        // A name with no room leaves the badge on the map.
        textOptional = const(true),
        onClick = { clicked -> clickedPoi(clicked.firstOrNull()?.id, onSelect) },
    )
}

/** Opens the highlight a tap hit, by its tile feature's id. */
private fun clickedPoi(
    id: JsonPrimitive?,
    onSelect: (Long) -> Unit,
): ClickResult {
    val tileId = tileIdOf(id) ?: return ClickResult.Pass
    onSelect(tileId)
    return ClickResult.Consume
}
