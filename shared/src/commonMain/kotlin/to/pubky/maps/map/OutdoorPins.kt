package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.Source
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.getBaseSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.ui.MapColors

/**
 * What the Outdoor essentials layer marks: points of interest both schemas of the base map's tiles
 * hold from zoom 14, so the layer draws the same online (OpenFreeMap's OpenMapTiles, VersaTiles'
 * Shortbread) and offline (the regions' OpenMapTiles). [omtSubclass] is the point's `subclass` in
 * OpenMapTiles' `poi`, [shortbreadKey] = [shortbreadValue] its tag in Shortbread's `pois`; [glyph] a
 * Material Symbols Rounded path (filled, weight 400; Apache-2.0), named in its comment.
 */
enum class OutdoorKind(
    val title: String,
    val omtSubclass: String,
    val shortbreadKey: String,
    val shortbreadValue: String,
    internal val glyph: String,
) {
    // water_drop
    DrinkingWater(
        "Drinking water",
        "drinking_water",
        "amenity",
        "drinking_water",
        "M480-80q-137 0-228.5-94T160-408q0-62 28-124t70-119q42-57 91-107t91-87q8-8 18.5-11.5T480-860q11 0 21.5 3.5" +
            "T520-845q42 37 91 87t91 107q42 57 70 119t28 124q0 140-91.5 234T480-80Zm11-120q12-1 20.5-9.5T520-230q0-14-9-22.5" +
            "t-23-7.5q-41 3-87-22.5T343-375q-2-11-10.5-18t-19.5-7q-14 0-23 10.5t-6 24.5q17 91 80 130t127 35Z",
    ),

    // wc
    Toilets(
        "Toilets",
        "toilets",
        "amenity",
        "toilets",
        "M220-120v-260h-20q-17 0-28.5-11.5T160-420v-180q0-33 23.5-56.5T240-680h120q33 0 56.5 23.5T440-600v180q0 17-11.5" +
            " 28.5T400-380h-20v260q0 17-11.5 28.5T340-80h-80q-17 0-28.5-11.5T220-120Zm80-600q-33 0-56.5-23.5T220-800q0-33" +
            " 23.5-56.5T300-880q33 0 56.5 23.5T380-800q0 33-23.5 56.5T300-720Zm300 600v-200h-65q-20 0-32-16.5t-5-36.5l84-253" +
            "q8-26 29.5-40t48.5-14q27 0 48.5 14t29.5 40l84 253q7 20-5 36.5T785-320h-65v200q0 17-11.5 28.5T680-80h-40q-17 0-28.5" +
            "-11.5T600-120Zm60-600q-33 0-56.5-23.5T580-800q0-33 23.5-56.5T660-880q33 0 56.5 23.5T740-800q0 33-23.5 56.5" +
            "T660-720Z",
    ),

    // roofing
    Shelter(
        "Shelter",
        "shelter",
        "amenity",
        "shelter",
        "M440-160q-33 0-56.5-23.5T360-240v-80q0-33 23.5-56.5T440-400h80q33 0 56.5 23.5T600-320v80q0 33-23.5 56.5T520-160" +
            "h-80ZM120-464q-14 10-30 8t-26-16q-10-14-7.5-30T72-528l359-275q11-8 23.5-12t25.5-4q13 0 25.5 4t23.5 12l111 85v-22" +
            "q0-25 17.5-42.5T700-800q25 0 42.5 17.5T760-740v114l129 98q13 10 15 26t-8 30q-10 14-26 16t-30-8L480-739 120-464Z",
    ),

    // deck
    Picnic(
        "Picnic site",
        "picnic_site",
        "tourism",
        "picnic_site",
        "M440-120v-480H143q-15 0-19-14t8-22l325-228q11-8 23-8t23 8l325 228q12 8 8 22t-19 14H520v480q0 17-11.5 28.5T480-80" +
            "q-17 0-28.5-11.5T440-120Zm-320 0v-170L95-427q-3-17 6-30t26-16q16-3 29.5 6.5T173-441l23 121h124q17 0 28.5 11.5" +
            "T360-280v160q0 17-11.5 28.5T320-80q-17 0-28.5-11.5T280-120v-120h-80v120q0 17-11.5 28.5T160-80q-17 0-28.5-11.5" +
            "T120-120Zm480 0v-160q0-17 11.5-28.5T640-320h124l23-121q3-16 16-25.5t30-6.5q17 3 26 16t6 30l-25 137v170q0 17-11.5" +
            " 28.5T800-80q-17 0-28.5-11.5T760-120v-120h-80v120q0 17-11.5 28.5T640-80q-17 0-28.5-11.5T600-120Z",
    ),
}

/** The layers of [OutdoorPins] have ids that start with this (one per source of points of interest and kind). */
internal const val OUTDOOR_LAYER_PREFIX = "${APP_LAYER_PREFIX}outdoor-"

/**
 * From this zoom the layer marks its points: the base map's tiles hold them all from 14, and from 15
 * a phone's view covers a few streets, where a water tap is worth a mark. The base map itself shows
 * these points, nearly all unnamed, only from [POI_UNNAMED_FROM_ZOOM].
 */
const val OUTDOOR_MIN_ZOOM = POI_TOP_FROM_ZOOM

/** As the bookmarks' badges: small enough to leave the streets readable between them. */
private val OutdoorPinSize = DpSize(20.dp, 20.dp)

/**
 * The style filter of the base map's points of [kind] in the source layer [sourceLayer], none of
 * the tile ids [without] (the Pubky places and bookmarks the map draws with their own badge).
 * OpenMapTiles' `poi` gives the OSM value as `subclass`, Shortbread's `pois` the tag under its key.
 * Null for any other source layer (Shortbread's `public_transport`).
 */
internal fun outdoorFilterOf(
    kind: OutdoorKind,
    sourceLayer: String,
    without: List<Long>,
): JsonArray? {
    val ofKind =
        when (sourceLayer) {
            OMT_POI_LAYER -> expr("==", expr("get", "subclass"), kind.omtSubclass)
            SHORTBREAD_POI_LAYER -> expr("==", expr("get", kind.shortbreadKey), kind.shortbreadValue)
            else -> return null
        }
    if (without.isEmpty()) return ofKind
    val drawn = expr("match", expr("id"), JsonArray(without.distinct().map(::JsonPrimitive)), true, false)
    return expr("all", ofKind, expr("!", drawn))
}

/**
 * The place a tap on a mark of [kind] opens: the tile's point of interest ([tappedPlace]), named by
 * its kind ("Drinking water") when OSM gives it no name, as most water taps and toilets have none.
 * Null without an OSM id.
 */
internal fun outdoorPlaceOf(
    kind: OutdoorKind,
    id: Long?,
    properties: Map<String, String>,
    lat: Double,
    lon: Double,
): PlaceRef? {
    val named = (properties["name"] ?: properties["name_int"])?.isNotBlank() == true
    return tappedPlace(id, if (named) properties else properties + ("name" to kind.title), mapPoint(lat, lon))
}

/**
 * The Outdoor essentials layer: a blue badge with its kind's glyph on each drinking water tap,
 * toilet, shelter and picnic site of the base map's tiles ([outdoorFilterOf]), from
 * [OUTDOOR_MIN_ZOOM]. No server is asked, so it draws offline in a region or an area too. Where they
 * crowd, the badges give way to each other (drinking water first, then toilets, shelters and picnic
 * sites; within a kind by the base map's `rank`, where it has one). They are drawn under the base
 * map's street names ([PoiBase.streetNames]) and the labels above them, which are placed first, so a
 * badge in a street's name gives way; a badge wins over the base map's points of interest under it,
 * the point's own icon among them. The Pubky highlights, composed after it, win over the badges. The tile
 * ids [drawn] (the Pubky places and bookmarks with their own badge) get none. Tapping one opens its
 * place ([outdoorPlaceOf]).
 */
@Composable
internal fun OutdoorPins(
    base: PoiBase,
    drawn: List<Long>,
    onSelect: (PlaceRef) -> Unit,
) {
    val under = base.streetNames
    if (under != null) {
        // Keyed: another style has its street names in another layer.
        key(under) { Anchor.Below(under) { OutdoorLayers(base, drawn, onSelect) } }
    } else {
        OutdoorLayers(base, drawn, onSelect)
    }
}

@Composable
private fun OutdoorLayers(
    base: PoiBase,
    drawn: List<Long>,
    onSelect: (PlaceRef) -> Unit,
) {
    for ((index, poiSource) in base.sources.withIndex()) {
        key(poiSource) {
            // Null when the style has no such source (it changed under the read).
            val styleSource: Source? = getBaseSource(poiSource.source)
            val source = styleSource as? VectorSource
            // The last composed is the upper layer, placed first: drinking water wins where kinds meet,
            // then toilets, shelters and picnic sites.
            for (kind in OutdoorKind.entries.asReversed()) {
                key(kind) {
                    val filter = remember(kind, poiSource.sourceLayer, drawn) { outdoorFilterOf(kind, poiSource.sourceLayer, drawn) }
                    val painter = rememberVectorPainter(remember(kind) { outdoorBadge(kind) })
                    if (source != null && filter != null) {
                        SymbolLayer(
                            id = "$OUTDOOR_LAYER_PREFIX$index-${kind.name.lowercase()}",
                            source = source,
                            sourceLayer = poiSource.sourceLayer,
                            minZoom = layerMinZoom(OUTDOOR_MIN_ZOOM),
                            filter = expressionOf(filter),
                            iconImage = image(painter, OutdoorPinSize),
                            sortKey = expressionOf(poiRank),
                            // Taking part in the placement, so the badges give way to each other where
                            // they crowd (a symbol that ignores placement is seen by none).
                            iconAllowOverlap = const(false),
                            iconIgnorePlacement = const(false),
                            onClick = { clicked -> clickedOutdoorPin(kind, clicked.firstOrNull(), onSelect) },
                        )
                    }
                }
            }
        }
    }
}

/** Opens the point of interest a tap on a mark of [kind] hit. */
private fun clickedOutdoorPin(
    kind: OutdoorKind,
    clicked: Feature<*, JsonObject?>?,
    onSelect: (PlaceRef) -> Unit,
): ClickResult {
    val at = (clicked?.geometry as? Point)?.coordinates ?: return ClickResult.Pass
    val place =
        outdoorPlaceOf(kind, tileIdOf(clicked.id), clicked.properties.strings(), at.latitude, at.longitude) ?: return ClickResult.Pass
    onSelect(place)
    return ClickResult.Consume
}

private const val BADGE_CIRCLE = "M12 1a11 11 0 1 0 0 22a11 11 0 1 0 0-22z"

/** The glyph fills a bit more than half of the badge, as the kinds' badges ([to.pubky.maps.search.badgeIcon]). */
private const val GLYPH_SHARE = 0.58f

private fun outdoorBadge(kind: OutdoorKind): ImageVector {
    val scale = GLYPH_SHARE * 24f / 960f
    return ImageVector
        .Builder(name = "Outdoor$kind", defaultWidth = 20.dp, defaultHeight = 20.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(BADGE_CIRCLE).toNodes(),
            fill = SolidColor(MapColors.OutdoorLayer),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
        ).addGroup(
            // The glyph is drawn on Material Symbols' 960 grid, whose y runs from -960 to 0.
            scaleX = scale,
            scaleY = scale,
            translationX = 12f - 480f * scale,
            translationY = 12f + 480f * scale,
        ).addPath(PathParser().parsePathString(kind.glyph).toNodes(), fill = SolidColor(Color.White))
        .clearGroup()
        .build()
}
