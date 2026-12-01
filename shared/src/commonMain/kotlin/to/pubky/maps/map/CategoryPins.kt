package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.Source
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.getBaseSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.badgeIcon

/** Search's red ([SearchPins]), on the smaller marks of the other places of a category. */
private val CategoryPinColor = Color(0xFFD93025)

/** The id of the layers of [CategoryPins] start with it (one per source of points of interest). */
internal const val CATEGORY_LAYER_PREFIX = "search-category-"

/** Smaller than a result's pin (24 x 30 dp), as Google Maps' dots for the places beyond its list. */
private val CategoryPinSize = DpSize(18.dp, 18.dp)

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
    val named = expr("has", "name")
    if (without.isEmpty()) return expr("all", named, ofCategory)
    val pinned = expr("match", expr("id"), JsonArray(without.distinct().map(::JsonPrimitive)), true, false)
    return expr("all", named, ofCategory, expr("!", pinned))
}

/** The tile ids of the places search pins already ([results], and [selected] when not one of them). */
internal fun pinnedTileIds(
    results: List<SearchResult>,
    selected: SearchResult?,
): List<Long> = (results + listOfNotNull(selected)).mapNotNull { it.place.osm }.flatMap(::tileIdsOf).distinct()

/**
 * The search result of a base map point of interest a category mark stands for: the place its tap
 * opens ([tappedPlace]), with the kind of its icon. Null without an OSM id or a name.
 */
internal fun categoryPinResult(
    id: Long?,
    properties: Map<String, String>,
    lat: Double,
    lon: Double,
): SearchResult? {
    val place = tappedPlace(id, properties, mapPoint(lat, lon)) ?: return null
    return SearchResult(place = place, kind = kindOfTileFeature(properties), inView = true)
}

/**
 * Every place of a [category] search in view, beyond the results' own pins: a small red badge with
 * the category's glyph on each named point of interest of that kind the base map's tiles hold
 * ([categoryFilterOf]), so the map shows all the cafés of the old town when Photon lists ten. The
 * tiles hold every point of interest from zoom 14 (OpenMapTiles' `poi`, Shortbread's `pois`), so no
 * server is asked, and it works offline in a downloaded area too. A badge is drawn wherever it falls
 * (two can overlap) and leaves the base map's labels where they are, as the results' pins do; the
 * tile ids [pinned] (the places search already pins, the Pubky places drawn highlighted) have none. Tapping one picks it as a result ([onSelect]).
 */
@Composable
internal fun CategoryPins(
    base: PoiBase,
    category: SearchCategory,
    pinned: List<Long>,
    onSelect: (SearchResult) -> Unit,
) {
    val painter = rememberVectorPainter(remember(category.kind) { badgeIcon(category.kind, CategoryPinColor) })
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
                    iconAllowOverlap = const(true),
                    // The map's own labels (the place's name among them) are placed as if the marks were not there.
                    iconIgnorePlacement = const(true),
                    onClick = { clicked -> clickedCategoryPin(clicked.firstOrNull(), onSelect) },
                )
            }
        }
    }
}

/** Picks the point of interest a tap on a category mark hit. */
private fun clickedCategoryPin(
    clicked: Feature<*, JsonObject?>?,
    onSelect: (SearchResult) -> Unit,
): ClickResult {
    val at = (clicked?.geometry as? Point)?.coordinates ?: return ClickResult.Pass
    val result =
        categoryPinResult(tileIdOf(clicked.id), clicked.properties.strings(), at.latitude, at.longitude)
            ?: return ClickResult.Pass
    onSelect(result)
    return ClickResult.Consume
}
