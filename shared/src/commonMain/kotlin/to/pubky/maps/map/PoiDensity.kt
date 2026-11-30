package to.pubky.maps.map

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** From this zoom the named points of interest of a rank under [POI_TOP_RANK] (Liberty: from 15 or 16). */
const val POI_TOP_FROM_ZOOM = 15.0

/** A rank under this is one of the most important points of its cell. */
const val POI_TOP_RANK = 20

/** From this zoom every named point of interest but [POI_CLUTTER] (Liberty: rank 20 and more from 17). */
const val POI_NAMED_FROM_ZOOM = 16.0

/** From this zoom the unnamed ones too (or from the style's zoom, if sooner), with a smaller icon ([POI_UNNAMED_ICON_SCALE]). */
const val POI_UNNAMED_FROM_ZOOM = 17.0

/** From this zoom also [POI_CLUTTER] (Liberty: from 15, 16 or 17 by its rank), as the style's own filter has it. */
const val POI_CLUTTER_FROM_ZOOM = 18.0

/** The icon of an unnamed point of interest against a named one's: a parking or a fountain is less in the way. */
const val POI_UNNAMED_ICON_SCALE = 0.8

/**
 * Street furniture, shown last: a city has hundreds per square kilometre (Zürich's main station
 * tile: 721 waste baskets, 679 bicycle parkings, 247 gates), which would crowd out the shops and
 * cafés a map is opened for. Matched against a point's `class` and `subclass`.
 */
val POI_CLUTTER = listOf("waste_basket", "bench", "bicycle_parking", "motorcycle_parking", "gate", "lift_gate", "bollard")

/** OpenMapTiles' source layer of points of interest. */
internal const val OMT_POI_LAYER = "poi"

/** A layer of the base style as the map reads it: what [poiDensityEdits] needs of it. */
data class PoiLayerSpec(
    val id: String,
    val type: String,
    val sourceLayer: String?,
    val minZoom: Double?,
    val filter: JsonElement?,
    val iconSize: JsonElement?,
)

/** What to set on a layer of the base style: its minzoom, its filter and layout properties. */
data class PoiLayerEdit(
    val id: String,
    val minZoom: Double,
    val filter: JsonElement,
    val layout: Map<String, JsonElement>,
)

/**
 * The edits that draw the base map's ranked points of interest from lower zooms, by zoom bands
 * ([POI_TOP_FROM_ZOOM] to [POI_CLUTTER_FROM_ZOOM]), for each symbol layer of [layers] on OpenMapTiles' `poi` source layer
 * that the style draws from [POI_TOP_FROM_ZOOM] or later and whose filter (an expression) asks for
 * a `rank`: OpenFreeMap Liberty's `poi_r1`, `poi_r7` and `poi_r20`. Its own filter still applies at
 * every zoom; a layer drawn sooner already (Liberty's `poi_transit`), a style with other source
 * layers (VersaTiles' Shortbread `pois`) and a layer already edited are left as they are.
 *
 * OpenMapTiles' `poi` layer (OpenFreeMap's tiles) holds every point of interest from zoom 14, each
 * with a `rank`: its place among the points of its cell of the tile (1 the most important:
 * stations, schools, hospitals; then shops, food and drink; unnamed ones and street furniture
 * last). Liberty draws ranks 1-6 from 15, 7-19 from 16 and the rest only from 17: at 16 in
 * Zürich's old town no café or restaurant showed. The style's own layers are kept (their icons,
 * fonts, colours, order) and drawn from [POI_TOP_FROM_ZOOM]; from its own minzoom on a layer draws
 * what it drew there, but [POI_CLUTTER], which waits for [POI_CLUTTER_FROM_ZOOM] at every rank.
 *
 * Collisions pick among the many points then in view: the rank is set as the layer's
 * `symbol-sort-key` (the most important point of a cell placed first), and a name with no room
 * leaves its icon on the map (`text-optional`), as the names of the base map's other layers do.
 */
fun poiDensityEdits(layers: List<PoiLayerSpec>): List<PoiLayerEdit> =
    layers
        .filter { layer ->
            val filter = layer.filter
            layer.type == "symbol" &&
                layer.sourceLayer == OMT_POI_LAYER &&
                (layer.minZoom ?: 0.0) >= POI_TOP_FROM_ZOOM &&
                filter is JsonArray &&
                filter.firstOrNull().isOperator() &&
                asksForRank(filter) &&
                !isDensityFilter(filter)
        }.map { layer ->
            val layout =
                buildMap {
                    put("symbol-sort-key", rank)
                    put("text-optional", JsonPrimitive(true))
                    unnamedIconSize(layer.iconSize)?.let { put("icon-size", it) }
                }
            PoiLayerEdit(layer.id, POI_TOP_FROM_ZOOM, densityFilter(layer.filter!!, layer.minZoom!!), layout)
        }

/** A point's rank; one without (no OpenMapTiles point has none) after every ranked one. */
private val rank: JsonElement = expr("coalesce", expr("get", "rank"), 1000)

private val named = expr("has", "name")

private val notClutter =
    expr(
        "!",
        expr(
            "any",
            expr("match", expr("get", "class"), JsonArray(POI_CLUTTER.map(::JsonPrimitive)), true, false),
            expr("match", expr("get", "subclass"), JsonArray(POI_CLUTTER.map(::JsonPrimitive)), true, false),
        ),
    )

/**
 * The filter of a layer whose filter was [own], drawn from [ownMinZoom]: a top-level `step` on the
 * zoom, which MapLibre evaluates at the tile's whole zoom (an overzoomed tile of 14 shows at 16
 * what 16 shows). Before [ownMinZoom], only the named points of the zoom's band; from it, every
 * point of [own] but [POI_CLUTTER], so none shows later than the style has it but street furniture.
 */
internal fun densityFilter(
    own: JsonElement,
    ownMinZoom: Double,
): JsonElement {
    val asOwn = expr("all", own, notClutter)
    return expr(
        "step",
        expr("zoom"),
        if (ownMinZoom <= POI_TOP_FROM_ZOOM) asOwn else expr("all", own, named, notClutter, expr("<", rank, POI_TOP_RANK)),
        POI_NAMED_FROM_ZOOM,
        if (ownMinZoom <= POI_NAMED_FROM_ZOOM) asOwn else expr("all", own, named, notClutter),
        POI_UNNAMED_FROM_ZOOM,
        asOwn,
        POI_CLUTTER_FROM_ZOOM,
        own,
    )
}

/** Whether [filter] is one [densityFilter] made: the edit is made once per loaded style. */
private fun isDensityFilter(filter: JsonArray): Boolean =
    filter.size == 9 && (filter[0] as? JsonPrimitive)?.content == "step" && filter[1] == expr("zoom")

/** The layer's icon size, smaller for an unnamed point; null (left as it is) when it is not one number. */
private fun unnamedIconSize(size: JsonElement?): JsonElement? {
    val base =
        when {
            size == null || size is JsonNull -> 1.0
            size is JsonPrimitive && !size.isString -> size.doubleOrNull ?: return null
            else -> return null
        }
    return expr("case", named, base, base * POI_UNNAMED_ICON_SCALE)
}

private fun JsonElement?.isOperator(): Boolean = this is JsonPrimitive && isString

/** Whether [expression] reads the `rank` of a point anywhere. */
private fun asksForRank(expression: JsonElement): Boolean =
    expression is JsonArray &&
        (expression == expr("get", "rank") || expression.any(::asksForRank))

/**
 * The ids of the layers the app adds on the base map's points of interest (the highlights of Pubky
 * places, [addedPoiLayers]) start with this; they are not the style's own when the map reads what
 * the style draws ([addedPoisOf]).
 */
internal const val APP_LAYER_PREFIX = "pubky-"

/**
 * Where the map draws OpenFreeMap Liberty's points of interest ([addedPoiLayers]) over a base style
 * that draws none: its vector [source] of OpenMapTiles' schema, under its layer [under] (its lowest
 * layer of road names, as Liberty has them, else its lowest of place names; null: on top).
 */
data class AddedPois(
    val source: String,
    val under: String?,
)

/**
 * The [AddedPois] of a base style ([layers] from the bottom up, as the style lists them): one of
 * OpenMapTiles' schema (a source with a `transportation` layer) that draws nothing of its tiles'
 * points of interest, as OpenFreeMap's dark style; null for a style that draws its own (Liberty,
 * VersaTiles' Shortbread styles) or of another schema. The tiles hold the points of interest
 * either way (OpenMapTiles' `poi` layer, from 14); only the style leaves them off the map. The
 * layers the app adds itself ([APP_LAYER_PREFIX]: these, the highlights of Pubky places) are not
 * the style's.
 */
fun addedPoisOf(layers: List<StyleLayerRef>): AddedPois? {
    val own = layers.filterNot { it.id.startsWith(APP_LAYER_PREFIX) }
    if (own.any { it.sourceLayer in PoiSourceLayers }) return null
    val source = own.firstOrNull { it.sourceLayer == "transportation" && it.source != null }?.source ?: return null
    val roadNames =
        own.firstOrNull {
            it.type == "symbol" && it.source == source && it.sourceLayer == "transportation_name" &&
                it.id.isNotEmpty()
        }
    return AddedPois(source, roadNames?.id ?: placeNamesLayerOf(own))
}

/**
 * A layer of points of interest the map adds to a style that draws none ([AddedPois]), from the
 * bottom up: its [filter] and [minZoom], and as layout its [iconImage] (a sprite image's name),
 * [iconSize], [textField], whether its name goes beside the icon ([beside], a station's) rather
 * than under it, and its [sortKey]: the point's rank, as [poiDensityEdits] sets it.
 */
data class AddedPoiLayer(
    val id: String,
    val minZoom: Double,
    val filter: JsonElement,
    val iconImage: JsonElement,
    val iconSize: JsonElement,
    val textField: JsonElement,
    val beside: Boolean,
    val sortKey: JsonElement,
)

private val point =
    expr("match", expr("geometry-type"), JsonArray(listOf(JsonPrimitive("MultiPoint"), JsonPrimitive("Point"))), true, false)

/** Liberty's name of a point: its Latin name with the other script under it, else its English or own name. */
private val libertyName =
    expr(
        "case",
        expr("has", "name:nonlatin"),
        expr("concat", expr("get", "name:latin"), "\n", expr("get", "name:nonlatin")),
        expr("coalesce", expr("get", "name_en"), expr("get", "name")),
    )

/** Liberty's icon of a point: its OpenFreeMap sprite image, named after its subclass for some, else its class. */
private val libertyIcon =
    expr(
        "match",
        expr("get", "subclass"),
        JsonArray(listOf(JsonPrimitive("florist"), JsonPrimitive("furniture"))),
        expr("get", "subclass"),
        expr("get", "class"),
    )

/**
 * OpenFreeMap Liberty's 4 layers of points of interest (`poi_r20`, `poi_r7`, `poi_r1`, `poi_transit`)
 * with the edits [poiDensityEdits] makes to Liberty's own: the same points, icons (the dark style
 * loads Liberty's sprite) and names, from the same zooms. The map gives them their colours, so that
 * they read on a dark map, and the style's font (MapPoiDensity.kt); the stations are sorted by rank
 * too, and keep their name as Liberty's do (no icon without its name).
 */
val addedPoiLayers: List<AddedPoiLayer> =
    listOf(
        Triple("r20", 17.0, expr("all", point, expr(">=", expr("get", "rank"), 20))),
        Triple("r7", 16.0, expr("all", point, expr(">=", expr("get", "rank"), 7), expr("<", expr("get", "rank"), 20))),
        Triple("r1", 15.0, expr("all", point, expr(">=", expr("get", "rank"), 1), expr("<", expr("get", "rank"), 7))),
    ).map { (name, ownMinZoom, own) ->
        AddedPoiLayer(
            id = "${APP_LAYER_PREFIX}base-poi-$name",
            minZoom = POI_TOP_FROM_ZOOM,
            filter = densityFilter(own, ownMinZoom),
            iconImage = libertyIcon,
            iconSize = unnamedIconSize(null)!!,
            textField = libertyName,
            beside = false,
            sortKey = rank,
        )
    } +
        AddedPoiLayer(
            id = "${APP_LAYER_PREFIX}base-poi-transit",
            minZoom = 0.0,
            filter = expr("match", expr("get", "class"), JsonArray(listOf("airport", "bus", "rail").map(::JsonPrimitive)), true, false),
            iconImage = expr("to-string", expr("get", "class")),
            iconSize = JsonPrimitive(0.7),
            textField = libertyName,
            beside = true,
            sortKey = rank,
        )
