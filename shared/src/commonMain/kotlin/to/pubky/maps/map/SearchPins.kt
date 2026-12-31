package to.pubky.maps.map

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.and
import org.maplibre.compose.expressions.dsl.asBoolean
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.not
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.euroPriceForSort
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.icon
import to.pubky.maps.search.overturePinIcon
import to.pubky.maps.search.pinIcon
import to.pubky.maps.ui.MapColors
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Minimum map zoom at which fuel search results switch from plain pins to price pills. */
const val FUEL_PRICE_PIN_MIN_ZOOM = 13f

/** Maximum font scale applied to search fuel price pill bitmaps. */
internal const val PIN_MAX_FONT_SCALE = 1.3f

private const val CHEAPEST_PRICE_EPSILON = 1e-6

private val MAX_UNSELECTED_PILL_WIDTH = 140.dp
private val MAX_SELECTED_PILL_WIDTH = 160.dp
private val MAX_UNSELECTED_PILL_BODY_HEIGHT = 38.dp
private val MAX_SELECTED_PILL_BODY_HEIGHT = 44.dp

/** Size of a pin on the map; the picked one is drawn [SELECTED_SCALE] times as large. */
private val PinSize = DpSize(24.dp, 30.dp)
private val OverturePinSize = DpSize(18.dp, 22.dp)
private const val SELECTED_SCALE = 1.4f

/** How long the results' pins take to fade in and settle into place. */
internal val PinFadeTime = 200.milliseconds

/** How far over its place a pin starts before it settles. */
private val PinDrop = 8.dp

/** The ring under the picked result's pin, grown in [PinGrowTime] as the open place's pin is. */
private val PickedRingRadius = 12.dp

private const val KIND = "k"
private const val SELECTED = "s"
private const val OVERTURE = "o"
private const val HAS_PRICE = "p"

/** Prefix of the kind-grouped search result pin layers on the map. */
const val SEARCH_RESULTS_LAYER_PREFIX = "search-results-"
internal const val SEARCH_OVERTURE_LAYER_ID = "search-overture"
const val SEARCH_SELECTED_LAYER_ID = "search-selected"
const val SEARCH_SELECTED_PLAIN_LAYER_ID = "search-selected-plain"
const val SEARCH_SELECTED_RING_LAYER_ID = "search-selected-ring"

/** Fuel price pill metadata derived for one item with a fresh price. */
internal data class ResolvedFuelPin<T>(
    val item: T,
    val entry: FuelPriceEntry,
    val label: String,
    val isCheapest: Boolean,
)

/** Fuel price pill metadata derived for one search result with a fresh price. */
internal data class SearchFuelPin(
    val result: SearchResult,
    val entry: FuelPriceEntry,
    val label: String,
    val isCheapest: Boolean,
)

/** Overnight price pill metadata derived for one search result with a known fee or `"Free"`. */
internal data class SearchOvernightPin(
    val result: SearchResult,
    val priceLabel: String,
    val accentColor: Color,
)

/** Unselected pin accent colour for each kind in the Overnight view. */
internal fun overnightPinColor(kind: PlaceKind): Color =
    when (kind) {
        PlaceKind.CampSite -> MapColors.MotorhomeCamp
        PlaceKind.CaravanSite -> MapColors.MotorhomeSite
        PlaceKind.Parking -> MapColors.MotorhomeService
        else -> MapColors.Pin
    }

/** Builds [SearchOvernightPin] entries for placed overnight [results] with a known price or `"Free"`. */
internal fun searchOvernightPins(results: List<SearchResult>): List<SearchOvernightPin> =
    results.mapNotNull { result ->
        if (result.place.point == null) return@mapNotNull null
        val price = result.overnightSummary()?.priceText ?: return@mapNotNull null
        val accent = if (price == "Free") MapColors.MotorhomeCamp else overnightPinColor(result.kind)
        SearchOvernightPin(result = result, priceLabel = price, accentColor = accent)
    }

/** Caps [fontScale] to `[1f, PIN_MAX_FONT_SCALE]` so price pills stay compact over the map. */
fun cappedSearchPinFontScale(fontScale: Float): Float = if (fontScale.isFinite()) fontScale.coerceIn(1f, PIN_MAX_FONT_SCALE) else 1f

/**
 * Picks the fresh station-level fuel price entry to display on a search pin for [preferredGrade],
 * returning null when [prices] is a country-wide legal maximum, lacks that grade, or the
 * feed/entry is older than its source's reporting rhythm.
 */
internal fun fuelPinEntry(
    prices: FuelStationPrices?,
    preferredGrade: FuelGrade?,
    nowEpochSec: Long,
): FuelPriceEntry? = if (prices == null || preferredGrade == null) null else prices.freshPriceFor(preferredGrade, nowEpochSec)

/**
 * Resolves fresh fuel price pills and cheapest-in-scope highlighting across currencies for any
 * list of placed stations ([results] or along-route stops).
 */
internal fun <T> resolveFuelPricePins(
    items: List<T>,
    preferredGrade: FuelGrade?,
    nowEpochSec: Long,
    pricesOf: (T) -> FuelStationPrices?,
    inCheapestScope: (T) -> Boolean = { true },
): List<ResolvedFuelPin<T>> {
    if (preferredGrade == null) return emptyList()
    val candidates =
        items.mapNotNull { item ->
            fuelPinEntry(pricesOf(item), preferredGrade, nowEpochSec)?.let { item to it }
        }
    if (candidates.isEmpty()) return emptyList()
    val scoped = candidates.filter { inCheapestScope(it.first) }.ifEmpty { candidates }
    val currencies =
        scoped.mapTo(HashSet()) {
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
    val cheapest = scoped.map { comparablePrice(it.second) }.filter { it.isFinite() }.minOrNull()
    return candidates.map { (item, entry) ->
        val eligibleForCheapest = inCheapestScope(item)
        val priceForCompare = comparablePrice(entry)
        val isCheapest =
            cheapest != null &&
                eligibleForCheapest &&
                priceForCompare.isFinite() &&
                abs(priceForCompare - cheapest) < CHEAPEST_PRICE_EPSILON
        ResolvedFuelPin(
            item = item,
            entry = entry,
            label = entry.formattedPrice(includeLiterUnit = false),
            isCheapest = isCheapest,
        )
    }
}

/** Builds [SearchFuelPin] entries for placed [results] holding a fresh price for [preferredGrade]. */
internal fun searchFuelPins(
    results: List<SearchResult>,
    preferredGrade: FuelGrade?,
    nowEpochSec: Long,
): List<SearchFuelPin> {
    val placed = results.filter { it.place.point != null }
    val hasInView = placed.any { it.inView == true }
    return resolveFuelPricePins(
        items = placed,
        preferredGrade = preferredGrade,
        nowEpochSec = nowEpochSec,
        pricesOf = { it.fuelPrices },
        inCheapestScope = { !hasInView || it.inView != false },
    ).map { pin ->
        SearchFuelPin(
            result = pin.item,
            entry = pin.entry,
            label = pin.label,
            isCheapest = pin.isCheapest,
        )
    }
}

/** Maximum text width in dp inside a fuel price pill bitmap at [scale]. */
fun searchPinPillMaxTextWidthDp(
    scale: Float,
    selected: Boolean,
): Dp {
    val padH = (if (selected) 8.dp else 6.dp) * scale
    val iconSize = (if (selected) 16.dp else 14.dp) * scale
    val gap = 4.dp * scale
    val maxWidth = (if (selected) MAX_SELECTED_PILL_WIDTH else MAX_UNSELECTED_PILL_WIDTH) * scale
    return (maxWidth - padH * 2 - iconSize - gap).coerceAtLeast(1.dp)
}

/** Bitmap dimensions of a fuel price pill pin, scaled up to [PIN_MAX_FONT_SCALE] and capped to safe bounds. */
fun searchPinPillSize(
    textWidthDp: Dp,
    textHeightDp: Dp,
    scale: Float,
    selected: Boolean,
): DpSize {
    val padH = (if (selected) 8.dp else 6.dp) * scale
    val iconSize = (if (selected) 16.dp else 14.dp) * scale
    val gap = 4.dp * scale
    val padV = (if (selected) 5.dp else 4.dp) * scale
    val stemHeight = if (selected) 7.dp else 6.dp
    val minPillHeight = (if (selected) 31.dp else 26.dp) * scale
    val maxPillHeight = (if (selected) MAX_SELECTED_PILL_BODY_HEIGHT else MAX_UNSELECTED_PILL_BODY_HEIGHT) * scale
    val minWidth = (if (selected) 56.dp else 48.dp) * scale
    val maxWidth = (if (selected) MAX_SELECTED_PILL_WIDTH else MAX_UNSELECTED_PILL_WIDTH) * scale
    val pillHeight = maxOf(minPillHeight, textHeightDp + padV * 2).coerceAtMost(maxPillHeight)
    val width = (padH * 2 + iconSize + gap + textWidthDp).coerceIn(minWidth, maxWidth)
    return DpSize(width, pillHeight + stemHeight)
}

/**
 * The map's pins of [results] that have a point, each with its result's place (for [resultOfPin]),
 * its kind (for its icon), whether it is the [selected] one, and whether it draws a fuel price pill.
 */
internal fun searchPinFeatures(
    results: List<SearchResult>,
    selected: SearchResult?,
    pricedUris: Set<String> = emptySet(),
): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        results.mapNotNull { result ->
            val point = result.place.point ?: return@mapNotNull null
            Feature(
                geometry = Point(Position(longitude = point.lon, latitude = point.lat)),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(result.place.uri),
                            KIND to JsonPrimitive(result.kind.name),
                            SELECTED to JsonPrimitive(result == selected),
                            OVERTURE to JsonPrimitive(result.place.source == PlaceSource.Overture),
                            HAS_PRICE to JsonPrimitive(result.place.uri in pricedUris),
                        ),
                    ),
            )
        },
    )

/**
 * The result of [results] whose pin a tap hit, by the [properties] of the points the tap hit ([searchPinFeatures]);
 * null when it is no longer one of them (the results were read again).
 */
internal fun resultOfPin(
    properties: List<JsonObject?>,
    results: List<SearchResult>,
): SearchResult? = tappedItem(properties, results) { it.place.uri }

/**
 * The search results as pins, one per row of the list, each with its kind's icon, or a fuel price
 * pill (`€1.679` with pump icon) from zoom [FUEL_PRICE_PIN_MIN_ZOOM] when the station holds a fresh
 * price for [activeFuelGrade]; the picked result's pin is larger and on top, on a ring that grows in
 * under it, and the cheapest in view is highlighted in the app's primary colour. A pin stands above
 * its point (anchored at its tip); price pills participate in symbol placement (cheapest first, over
 * plain pins) while plain non-fuel pins keep overlapping freely. Tapping a pin picks its result.
 *
 * The pins come in with a fade, settling [PinDrop] down into place, when the map gets pins after
 * having none and each time [shownKey] changes (the results come on the map from the search page).
 * MapLibre draws them, so the layers' own transitions move them: with Android's animations removed
 * it ends them at once. Rows added to pins already on the map show at once.
 */
@Composable
internal fun SearchPins(
    results: List<SearchResult>,
    selected: SearchResult?,
    shownKey: Any?,
    onSelect: (SearchResult) -> Unit,
    activeFuelGrade: FuelGrade? = null,
    dark: Boolean = false,
    satellite: Boolean = false,
    nowEpochSec: Long? = null,
    nowClock: () -> Instant = { Clock.System.now() },
    overnightView: Boolean = false,
) {
    val hasFuelPrices = remember(results, overnightView) { !overnightView && results.any { it.fuelPrices != null } }
    val resolvedNow = rememberFuelPinsEpochSec(hasFuelPrices, nowEpochSec, nowClock)
    val fuelPins =
        remember(results, activeFuelGrade, resolvedNow, overnightView) {
            if (overnightView) emptyList() else searchFuelPins(results, activeFuelGrade, resolvedNow)
        }
    val fuelPinByUri = remember(fuelPins) { fuelPins.associateBy { it.result.place.uri } }
    val overnightPins =
        remember(results, overnightView) {
            if (overnightView) searchOvernightPins(results) else emptyList()
        }
    val overnightPinByUri = remember(overnightPins) { overnightPins.associateBy { it.result.place.uri } }
    val pricedUris =
        remember(fuelPinByUri, overnightPinByUri, overnightView) { if (overnightView) overnightPinByUri.keys else fuelPinByUri.keys }
    val hasPricePins = if (overnightView) overnightPins.isNotEmpty() else fuelPins.isNotEmpty()
    val features = remember(results, selected, pricedUris) { searchPinFeatures(results, selected, pricedUris) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val onClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult = { clicked ->
        val result = resultOfPin(clicked.map { it.properties }, results)
        if (result != null) {
            onSelect(result)
            ClickResult.Consume
        } else {
            ClickResult.Pass
        }
    }
    // The picked result's ring, under every pin. Drawn first at no size, then given its size: a
    // transition runs only from a value the layer had ([PlacePin]).
    val picked = selected?.takeIf { it.place.point != null }
    if (picked != null) {
        val pickedColor = if (picked.place.source == PlaceSource.Overture) MapColors.OverturePin else MapColors.Pin
        key(picked.place.uri) {
            var grown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                withFrameNanos {}
                withFrameNanos {}
                grown = true
            }
            val grow = TransitionOptions(duration = PinGrowTime)
            CircleLayer(
                id = SEARCH_SELECTED_RING_LAYER_ID,
                source = source,
                filter = feature[SELECTED].asBoolean(),
                radius = const(if (grown) PickedRingRadius else 0.dp),
                radiusTransition = grow,
                color = const(pickedColor.copy(alpha = 0.2f)),
                strokeColor = const(pickedColor),
                strokeWidth = const(if (grown) 1.5.dp else 0.dp),
                strokeWidthTransition = grow,
            )
        }
    }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val fontScale = cappedSearchPinFontScale(density.fontScale)
    val textMeasurer = rememberTextMeasurer()
    val darkSurface = dark || satellite
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary

    // New layers for each time the pins come in: clear and above their place at first, then shown in place.
    key(results.isNotEmpty(), shownKey) {
        var settled by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            withFrameNanos {}
            withFrameNanos {}
            settled = true
        }
        val fade = TransitionOptions(duration = PinFadeTime)
        val opacity = const(if (settled) 1f else 0f)
        val translate = const(if (settled) DpOffset.Zero else DpOffset(0.dp, -PinDrop))
        // Overture results draw first as smaller, plainer pins under OpenStreetMap results.
        // Below zoom 13 every unpriced pin keeps overlapping as before price pills existed.
        if (results.any { it.place.source == PlaceSource.Overture && it != picked && it.place.uri !in pricedUris }) {
            val painter = rememberVectorPainter(remember { overturePinIcon(MapColors.OverturePin) })
            if (hasPricePins) {
                SymbolLayer(
                    id = "${SEARCH_RESULTS_LAYER_PREFIX}overture-plain",
                    source = source,
                    maxZoom = FUEL_PRICE_PIN_MIN_ZOOM,
                    filter = feature[OVERTURE].asBoolean() and !feature[SELECTED].asBoolean() and !feature[HAS_PRICE].asBoolean(),
                    iconImage = image(painter, OverturePinSize),
                    iconOpacity = opacity,
                    iconOpacityTransition = fade,
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    iconIgnorePlacement = const(true),
                    iconTranslate = translate,
                    iconTranslateTransition = fade,
                    onClick = onClick,
                )
            }
            SymbolLayer(
                id = SEARCH_OVERTURE_LAYER_ID,
                source = source,
                minZoom = if (hasPricePins) FUEL_PRICE_PIN_MIN_ZOOM else 0f,
                filter = feature[OVERTURE].asBoolean() and !feature[SELECTED].asBoolean() and !feature[HAS_PRICE].asBoolean(),
                iconImage = image(painter, OverturePinSize),
                iconOpacity = opacity,
                iconOpacityTransition = fade,
                iconAnchor = const(SymbolAnchor.Bottom),
                iconAllowOverlap = const(!hasPricePins),
                iconIgnorePlacement = const(!hasPricePins),
                iconTranslate = translate,
                iconTranslateTransition = fade,
                onClick = onClick,
            )
        }
        // Plain unpriced pins by kind; from zoom 13 when fuel price pills exist, plain pins give way to them on collision.
        val unpricedKinds =
            remember(results, pricedUris) {
                results
                    .filter { it.place.source != PlaceSource.Overture && it.place.uri !in pricedUris }
                    .map { it.kind }
                    .distinct()
            }
        for (kind in unpricedKinds) {
            key(kind, overnightView) {
                val pinTint = if (overnightView) overnightPinColor(kind) else MapColors.Pin
                val painter = rememberVectorPainter(remember(kind, pinTint) { pinIcon(kind, pinTint) })
                if (!overnightView && hasPricePins) {
                    SymbolLayer(
                        id = "${SEARCH_RESULTS_LAYER_PREFIX}plain-${kind.name.lowercase()}",
                        source = source,
                        maxZoom = FUEL_PRICE_PIN_MIN_ZOOM,
                        filter =
                            (feature[KIND].asString() eq const(kind.name)) and
                                !feature[OVERTURE].asBoolean() and
                                !feature[SELECTED].asBoolean() and
                                !feature[HAS_PRICE].asBoolean(),
                        iconImage = image(painter, PinSize),
                        iconOpacity = opacity,
                        iconOpacityTransition = fade,
                        iconAnchor = const(SymbolAnchor.Bottom),
                        iconAllowOverlap = const(true),
                        iconIgnorePlacement = const(true),
                        iconTranslate = translate,
                        iconTranslateTransition = fade,
                        onClick = onClick,
                    )
                }
                SymbolLayer(
                    id = "$SEARCH_RESULTS_LAYER_PREFIX${kind.name.lowercase()}",
                    source = source,
                    minZoom = if (!overnightView && hasPricePins) FUEL_PRICE_PIN_MIN_ZOOM else 0f,
                    filter =
                        (feature[KIND].asString() eq const(kind.name)) and
                            !feature[OVERTURE].asBoolean() and
                            !feature[SELECTED].asBoolean() and
                            !feature[HAS_PRICE].asBoolean(),
                    iconImage = image(painter, PinSize),
                    iconOpacity = opacity,
                    iconOpacityTransition = fade,
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(!hasPricePins),
                    // The map's own labels stay unaffected unless price pills are competing for room.
                    iconIgnorePlacement = const(!hasPricePins),
                    iconTranslate = translate,
                    iconTranslateTransition = fade,
                    onClick = onClick,
                )
            }
        }
        // Priced fuel stations stay as plain pins below zoom 13 so zoomed-out searches remain readable.
        val unpickedPriced =
            remember(fuelPins, picked) {
                fuelPins.filter { it.result != picked }
            }
        val pricedKinds =
            remember(unpickedPriced) {
                unpickedPriced.map { it.result.kind }.distinct()
            }
        for (kind in pricedKinds) {
            key("priced-plain", kind) {
                val painter = rememberVectorPainter(remember(kind) { pinIcon(kind, MapColors.Pin) })
                SymbolLayer(
                    id = "${SEARCH_RESULTS_LAYER_PREFIX}priced-plain-${kind.name.lowercase()}",
                    source = source,
                    maxZoom = FUEL_PRICE_PIN_MIN_ZOOM,
                    filter =
                        (feature[KIND].asString() eq const(kind.name)) and
                            !feature[SELECTED].asBoolean() and
                            feature[HAS_PRICE].asBoolean(),
                    iconImage = image(painter, PinSize),
                    iconOpacity = opacity,
                    iconOpacityTransition = fade,
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    iconIgnorePlacement = const(true),
                    iconTranslate = translate,
                    iconTranslateTransition = fade,
                    onClick = onClick,
                )
            }
        }
        // Fuel price pills from zoom 13, composed in descending price order so MapLibre places cheapest first.
        val orderedPricedPins =
            remember(unpickedPriced) {
                unpickedPriced.sortedWith(
                    compareByDescending<SearchFuelPin> { it.entry.euroPriceForSort() }
                        .thenByDescending { it.entry.price }
                        .thenByDescending { it.result.place.uri },
                )
            }
        val fuelIconPainter = rememberVectorPainter(PlaceKind.Fuel.icon)
        orderedPricedPins.forEach { pin ->
            val uri = pin.result.place.uri
            key("price", uri, pin.label, pin.isCheapest, darkSurface, primaryColor, onPrimaryColor, fontScale, layoutDirection) {
                val (painter, pillSize) =
                    rememberMeasuredPinPill(
                        label = pin.label,
                        kindIconPainter = fuelIconPainter,
                        selected = false,
                        isCheapest = pin.isCheapest,
                        darkSurface = darkSurface,
                        primaryColor = primaryColor,
                        onPrimaryColor = onPrimaryColor,
                        textMeasurer = textMeasurer,
                    )
                SymbolLayer(
                    id = "${SEARCH_RESULTS_LAYER_PREFIX}fuel-$uri",
                    source = source,
                    minZoom = FUEL_PRICE_PIN_MIN_ZOOM,
                    filter = (feature[TAP_KEY].asString() eq const(uri)) and !feature[SELECTED].asBoolean(),
                    iconImage = image(painter, pillSize),
                    iconOpacity = opacity,
                    iconOpacityTransition = fade,
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(false),
                    iconIgnorePlacement = const(false),
                    iconTranslate = translate,
                    iconTranslateTransition = fade,
                    onClick = onClick,
                )
            }
        }
        // Overnight price pills at all zooms, composed so Free and dedicated sites place first.
        val unpickedOvernight =
            remember(overnightPins, picked) {
                overnightPins
                    .filter { it.result != picked }
                    .sortedWith(
                        compareByDescending<SearchOvernightPin> { it.priceLabel == "Free" }
                            .thenByDescending {
                                it.result.kind == PlaceKind.CaravanSite || it.result.kind == PlaceKind.CampSite
                            }.thenBy { it.result.place.uri },
                    )
            }
        val overnightKindPainters =
            listOf(PlaceKind.CaravanSite, PlaceKind.CampSite, PlaceKind.Parking, PlaceKind.Other)
                .associateWith { kind -> rememberVectorPainter(kind.icon) }
        unpickedOvernight.forEach { pin ->
            val uri = pin.result.place.uri
            val kindIconPainter = overnightKindPainters[pin.result.kind] ?: overnightKindPainters.getValue(PlaceKind.Other)
            key(
                "overnight-price",
                uri,
                pin.priceLabel,
                pin.accentColor,
                darkSurface,
                primaryColor,
                onPrimaryColor,
                fontScale,
                layoutDirection,
            ) {
                val (painter, pillSize) =
                    rememberMeasuredPinPill(
                        label = pin.priceLabel,
                        kindIconPainter = kindIconPainter,
                        selected = false,
                        isCheapest = false,
                        darkSurface = darkSurface,
                        primaryColor = primaryColor,
                        onPrimaryColor = onPrimaryColor,
                        textMeasurer = textMeasurer,
                        accentColor = pin.accentColor,
                    )
                SymbolLayer(
                    id = "${SEARCH_RESULTS_LAYER_PREFIX}overnight-$uri",
                    source = source,
                    minZoom = 0f,
                    filter = (feature[TAP_KEY].asString() eq const(uri)) and !feature[SELECTED].asBoolean(),
                    iconImage = image(painter, pillSize),
                    iconOpacity = opacity,
                    iconOpacityTransition = fade,
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(false),
                    iconIgnorePlacement = const(false),
                    iconTranslate = translate,
                    iconTranslateTransition = fade,
                    onClick = onClick,
                )
            }
        }
        val pickedKind = picked?.kind
        if (pickedKind != null) {
            val isOverture = picked.place.source == PlaceSource.Overture
            val pickedPrice = fuelPinByUri[picked.place.uri]
            val pickedOvernight = overnightPinByUri[picked.place.uri]
            if (pickedPrice != null) {
                key("picked-plain", picked.place.uri, pickedKind, isOverture) {
                    val plainPainter =
                        rememberVectorPainter(
                            remember(pickedKind, isOverture) {
                                if (isOverture) overturePinIcon(MapColors.OverturePin) else pinIcon(pickedKind, MapColors.Pin)
                            },
                        )
                    SymbolLayer(
                        id = SEARCH_SELECTED_PLAIN_LAYER_ID,
                        source = source,
                        maxZoom = FUEL_PRICE_PIN_MIN_ZOOM,
                        filter = feature[SELECTED].asBoolean(),
                        iconImage = image(plainPainter, if (isOverture) OverturePinSize else PinSize),
                        iconOpacity = opacity,
                        iconOpacityTransition = fade,
                        iconSize = const(SELECTED_SCALE),
                        iconAnchor = const(SymbolAnchor.Bottom),
                        iconAllowOverlap = const(true),
                        iconIgnorePlacement = const(true),
                        iconTranslate = translate,
                        iconTranslateTransition = fade,
                        onClick = onClick,
                    )
                }
                key("picked-price", picked.place.uri, pickedPrice.label, pickedKind, fontScale, layoutDirection) {
                    val (painter, pillSize) =
                        rememberMeasuredPinPill(
                            label = pickedPrice.label,
                            kindIconPainter = fuelIconPainter,
                            selected = true,
                            isCheapest = false,
                            darkSurface = darkSurface,
                            primaryColor = primaryColor,
                            onPrimaryColor = onPrimaryColor,
                            textMeasurer = textMeasurer,
                        )
                    SymbolLayer(
                        id = SEARCH_SELECTED_LAYER_ID,
                        source = source,
                        minZoom = FUEL_PRICE_PIN_MIN_ZOOM,
                        filter = feature[SELECTED].asBoolean(),
                        iconImage = image(painter, pillSize),
                        iconOpacity = opacity,
                        iconOpacityTransition = fade,
                        iconAnchor = const(SymbolAnchor.Bottom),
                        iconAllowOverlap = const(true),
                        // Take part in placement so unpicked pills yield room around the picked pill.
                        iconIgnorePlacement = const(false),
                        iconTranslate = translate,
                        iconTranslateTransition = fade,
                        onClick = onClick,
                    )
                }
            } else if (pickedOvernight != null) {
                val kindIconPainter = overnightKindPainters[pickedKind] ?: overnightKindPainters.getValue(PlaceKind.Other)
                key("picked-overnight-price", picked.place.uri, pickedOvernight.priceLabel, pickedKind, fontScale, layoutDirection) {
                    val (painter, pillSize) =
                        rememberMeasuredPinPill(
                            label = pickedOvernight.priceLabel,
                            kindIconPainter = kindIconPainter,
                            selected = true,
                            isCheapest = false,
                            darkSurface = darkSurface,
                            primaryColor = primaryColor,
                            onPrimaryColor = onPrimaryColor,
                            textMeasurer = textMeasurer,
                        )
                    SymbolLayer(
                        id = SEARCH_SELECTED_LAYER_ID,
                        source = source,
                        minZoom = 0f,
                        filter = feature[SELECTED].asBoolean(),
                        iconImage = image(painter, pillSize),
                        iconOpacity = opacity,
                        iconOpacityTransition = fade,
                        iconAnchor = const(SymbolAnchor.Bottom),
                        iconAllowOverlap = const(true),
                        iconIgnorePlacement = const(false),
                        iconTranslate = translate,
                        iconTranslateTransition = fade,
                        onClick = onClick,
                    )
                }
            } else {
                key(pickedKind, isOverture) {
                    val painter =
                        rememberVectorPainter(
                            remember(pickedKind, isOverture) {
                                if (isOverture) overturePinIcon(MapColors.OverturePin) else pinIcon(pickedKind, MapColors.Pin)
                            },
                        )
                    SymbolLayer(
                        id = SEARCH_SELECTED_LAYER_ID,
                        source = source,
                        filter = feature[SELECTED].asBoolean(),
                        iconImage = image(painter, if (isOverture) OverturePinSize else PinSize),
                        iconOpacity = opacity,
                        iconOpacityTransition = fade,
                        iconSize = const(SELECTED_SCALE),
                        iconAnchor = const(SymbolAnchor.Bottom),
                        iconAllowOverlap = const(true),
                        // The map's own labels (the place's name among them) are placed as if the pins were not there.
                        iconIgnorePlacement = const(true),
                        iconTranslate = translate,
                        iconTranslateTransition = fade,
                        onClick = onClick,
                    )
                }
            }
        }
    }
}

@Composable
internal fun rememberFuelPinsEpochSec(
    hasFuelPrices: Boolean,
    nowEpochSec: Long?,
    nowClock: () -> Instant,
): Long =
    when {
        nowEpochSec != null -> {
            nowEpochSec
        }

        hasFuelPrices -> {
            val minute by remember(nowClock) { minuteClock(nowClock) }.collectAsStateWithLifecycle(nowClock())
            minute.epochSeconds
        }

        else -> {
            0L
        }
    }

@Composable
internal fun rememberMeasuredPinPill(
    label: String,
    kindIconPainter: Painter,
    selected: Boolean,
    isCheapest: Boolean,
    darkSurface: Boolean,
    primaryColor: Color,
    onPrimaryColor: Color,
    textMeasurer: TextMeasurer,
    accentColor: Color = MapColors.Pin,
): Pair<SearchPinPillPainter, DpSize> {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val fontScale = cappedSearchPinFontScale(density.fontScale)
    val textColor =
        when {
            selected -> Color.White
            isCheapest -> onPrimaryColor
            darkSurface -> Color.White
            else -> MapColors.TransitBadgeDarkText
        }
    val fillColor =
        when {
            selected -> MapColors.Pin
            isCheapest -> primaryColor
            darkSurface -> MapColors.TransitDarkSurface
            else -> Color.White
        }
    val borderColor =
        when {
            selected -> Color.White
            isCheapest -> Color.White
            darkSurface -> Color.White.copy(alpha = 0.85f)
            else -> accentColor
        }
    val iconTint =
        when {
            selected -> Color.White
            isCheapest -> onPrimaryColor
            darkSurface -> Color.White
            else -> accentColor
        }
    val maxTextWidthPx =
        with(density) { searchPinPillMaxTextWidthDp(fontScale, selected = selected).roundToPx().coerceAtLeast(1) }
    val style =
        with(density) {
            TextStyle(
                color = textColor,
                fontSize = ((if (selected) 14f else 12f) * fontScale).dp.toSp(),
                fontWeight = FontWeight.Bold,
                textDirection = TextDirection.ContentOrLtr,
            )
        }
    val measured =
        remember(label, style, textMeasurer, layoutDirection, maxTextWidthPx) {
            textMeasurer.measure(
                text = label,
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
        remember(textWidthDp, textHeightDp, fontScale, selected) {
            searchPinPillSize(textWidthDp, textHeightDp, fontScale, selected = selected)
        }
    val painter =
        remember(label, measured, kindIconPainter, iconTint, fillColor, borderColor, selected, fontScale, layoutDirection) {
            SearchPinPillPainter(
                textLayout = measured,
                iconPainter = kindIconPainter,
                iconTint = iconTint,
                fillColor = fillColor,
                borderColor = borderColor,
                selected = selected,
                scale = fontScale,
                layoutDirection = layoutDirection,
            )
        }
    return painter to pillSize
}

/** Bitmap pill painter with category icon, formatted price, and bottom pointer stem. */
class SearchPinPillPainter(
    private val textLayout: TextLayoutResult,
    private val iconPainter: Painter,
    private val iconTint: Color,
    private val fillColor: Color,
    private val borderColor: Color,
    private val selected: Boolean,
    private val scale: Float,
    private val layoutDirection: LayoutDirection,
) : Painter() {
    override val intrinsicSize get() = Size.Unspecified

    override fun DrawScope.onDraw() {
        val strokePx = (if (selected) 2.dp else 1.5.dp).toPx()
        val inset = strokePx / 2f
        val stemHeight = (if (selected) 7.dp else 6.dp).toPx()
        val pillBottom = size.height - stemHeight
        val radius = (pillBottom - inset) / 2f
        val cx = size.width / 2f
        val stemHalfWidth = (if (selected) 5.dp else 4.dp).toPx()

        val pillPath =
            Path().apply {
                addRoundRect(
                    RoundRect(
                        left = inset,
                        top = inset,
                        right = size.width - inset,
                        bottom = pillBottom,
                        cornerRadius = CornerRadius(radius, radius),
                    ),
                )
            }
        val stemPath =
            Path().apply {
                moveTo(cx - stemHalfWidth, pillBottom - strokePx * 1.5f)
                lineTo(cx, size.height - inset)
                lineTo(cx + stemHalfWidth, pillBottom - strokePx * 1.5f)
                close()
            }
        val outline = Path.combine(PathOperation.Union, pillPath, stemPath)
        drawPath(outline, color = fillColor)
        drawPath(outline, color = borderColor, style = Stroke(width = strokePx))

        val iconSize = (if (selected) 16.dp else 14.dp).toPx() * scale
        val padH = (if (selected) 8.dp else 6.dp).toPx() * scale
        val gap = 4.dp.toPx() * scale
        val contentWidth = iconSize + gap + textLayout.size.width
        val contentStart = ((size.width - contentWidth) / 2f).coerceAtLeast(padH)
        val pillCenterY = inset + (pillBottom - inset) / 2f
        val iconLeft =
            if (layoutDirection == LayoutDirection.Rtl) {
                contentStart + textLayout.size.width + gap
            } else {
                contentStart
            }
        val textLeft =
            if (layoutDirection == LayoutDirection.Rtl) {
                contentStart
            } else {
                contentStart + iconSize + gap
            }

        translate(left = iconLeft, top = pillCenterY - iconSize / 2f) {
            with(iconPainter) {
                draw(Size(iconSize, iconSize), colorFilter = ColorFilter.tint(iconTint))
            }
        }
        val textClipRight = (size.width - padH).coerceAtLeast(textLeft)
        clipRect(left = textLeft, top = inset, right = textClipRight, bottom = pillBottom - inset) {
            drawText(
                textLayoutResult = textLayout,
                topLeft = Offset(textLeft, pillCenterY - textLayout.size.height / 2f),
            )
        }
    }
}
