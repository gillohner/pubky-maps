package to.pubky.maps.map

import kotlinx.coroutines.CancellationException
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

/** What to set on a layer of the base style: its minzoom, its filter, layout and paint properties. */
data class PoiLayerEdit(
    val id: String,
    val minZoom: Double,
    val filter: JsonElement,
    val layout: Map<String, JsonElement>,
    val paint: Map<String, JsonElement> = emptyMap(),
)

/** How many tries a layer's edit gets on one style before [PoiEditsOfStyle] stops trying it. */
internal const val POI_EDIT_TRIES = 3

/**
 * The edits of one style in place ([poiDensityEdits], [shortbreadPoiEdits]), planned from its
 * layers as the first [make] read them and kept for the later ones. A try that fails between a
 * layer's writes leaves its filter edited and its zoom, layout or paint not, and a plan read again
 * from that layer would leave it so (an edited filter counts as done); a later [make] writes again
 * every edit not yet written whole. A layer whose writes fail [POI_EDIT_TRIES] times is not tried
 * again on that style (left in whatever state the last try left it), and [make] goes on to the
 * layers after it: each try writes its filter, which redraws the map and brings the next rest, so
 * a write the map always refuses would otherwise be tried on every frame.
 */
internal class PoiEditsOfStyle {
    private var planned: List<PoiLayerSpec>? = null
    private val made = mutableSetOf<String>()
    private val failed = mutableMapOf<String, Int>()
    private var appliedHideTransit: Boolean? = null

    /**
     * Writes ([write]) the edits not yet written whole to the style's [layers] (by id; one the
     * style no longer has is left out). The plan is read ([spec] of each layer) on the first call
     * that reads every layer; a failing [spec] throws and the next call reads the plan again. A
     * failing [write] throws on the first tries and the next call goes on from that edit; on
     * failure number [POI_EDIT_TRIES], that layer is marked done (left as the last try left it)
     * and the same call goes on with the layers after it. When [hideTransit] changes on the same
     * style, layers whose transit filter depends on it are re-applied.
     */
    suspend fun <L> make(
        layers: Map<String, L>,
        spec: suspend (L) -> PoiLayerSpec,
        hideTransit: Boolean = false,
        write: suspend (L, PoiLayerEdit) -> Unit,
    ) {
        val specs =
            planned ?: layers.values.map { spec(it) }.also { planned = it }
        if (appliedHideTransit != null && appliedHideTransit != hideTransit) {
            val transitIds = transitAffectedLayerIds(specs)
            made.removeAll(transitIds)
            for (id in transitIds) failed.remove(id)
        }
        val edits =
            poiDensityEdits(specs, hideTransit = hideTransit) +
                shortbreadPoiEdits(specs, hideTransit = hideTransit) +
                transitSymbolHideEdits(specs, hideTransit = hideTransit, alreadyEdited = appliedHideTransit != null)
        for (edit in edits) {
            if (edit.id in made) continue
            val layer = layers[edit.id] ?: continue
            try {
                write(layer, edit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val tries = (failed[edit.id] ?: 0) + 1
                failed[edit.id] = tries
                if (tries >= POI_EDIT_TRIES) {
                    made += edit.id
                    continue
                }
                throw e
            }
            made += edit.id
        }
        appliedHideTransit = hideTransit
    }
}

private fun transitAffectedLayerIds(specs: List<PoiLayerSpec>): Set<String> =
    (
        poiDensityEdits(specs, hideTransit = true).map { it.id } +
            shortbreadPoiEdits(specs, hideTransit = true).map { it.id } +
            transitSymbolHideEdits(specs, hideTransit = true, alreadyEdited = true).map { it.id }
    ).toSet()

fun poiDensityEdits(
    layers: List<PoiLayerSpec>,
    hideTransit: Boolean = false,
): List<PoiLayerEdit> =
    layers
        .filter { layer ->
            val filter = layer.filter
            layer.type == "symbol" &&
                !isAppLayer(layer.id) &&
                layer.sourceLayer == OMT_POI_LAYER &&
                (layer.minZoom ?: 0.0) >= POI_TOP_FROM_ZOOM &&
                filter is JsonArray &&
                filter.firstOrNull().isOperator() &&
                asksForRank(filter) &&
                !isDensityFilter(filter)
        }.map { layer ->
            val layout =
                buildMap {
                    put("symbol-sort-key", poiRank)
                    put("text-optional", JsonPrimitive(true))
                    unnamedIconSize(layer.iconSize)?.let { put("icon-size", it) }
                }
            PoiLayerEdit(
                layer.id,
                POI_TOP_FROM_ZOOM,
                densityFilter(layer.filter!!, layer.minZoom!!, hideTransit = hideTransit),
                layout,
            )
        }

/**
 * Whether [id] is a layer the app draws on the base map's points of interest (Pubky highlights,
 * Outdoor essentials, a category search's marks): the edits are for the style's own layers, and
 * one of them would hide the unnamed water taps of Outdoor essentials until 17.
 */
private fun isAppLayer(id: String): Boolean = id.startsWith(APP_LAYER_PREFIX) || id.startsWith(CATEGORY_LAYER_PREFIX)

/** A point's rank; one without (no OpenMapTiles point has none) after every ranked one. */
internal val poiRank: JsonElement = expr("coalesce", expr("get", "rank"), 1000)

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
private val OMT_TRANSIT_CLASSES = listOf("bus", "rail", "railway", "ferry", "ferry_terminal")
private val OMT_TRANSIT_SUBCLASSES =
    listOf("bus_stop", "bus_station", "tram_stop", "station", "halt", "subway", "subway_entrance", "ferry_terminal")

/** Excludes OpenMapTiles bus, tram, ferry terminal, and rail station symbols while keeping airports. */
internal val notTransitBaseOmt: JsonElement =
    expr(
        "!",
        expr(
            "any",
            expr("match", expr("get", "class"), JsonArray(OMT_TRANSIT_CLASSES.map(::JsonPrimitive)), true, false),
            expr("match", expr("get", "subclass"), JsonArray(OMT_TRANSIT_SUBCLASSES.map(::JsonPrimitive)), true, false),
        ),
    )

private val SHORTBREAD_TRANSIT_KINDS =
    listOf("station", "halt", "tram_stop", "bus_stop", "bus_station", "ferry_terminal", "subway", "subway_entrance")

/** Excludes Shortbread bus, tram, ferry terminal, and station symbols while keeping aerodromes/airports. */
internal val notTransitBaseShortbread: JsonElement =
    expr(
        "!",
        expr(
            "any",
            expr("match", expr("get", "kind"), JsonArray(SHORTBREAD_TRANSIT_KINDS.map(::JsonPrimitive)), true, false),
            expr("match", expr("get", "amenity"), JsonArray(listOf("bus_station", "ferry_terminal").map(::JsonPrimitive)), true, false),
            expr("match", expr("get", "highway"), JsonArray(listOf("bus_stop").map(::JsonPrimitive)), true, false),
            expr(
                "match",
                expr("get", "railway"),
                JsonArray(listOf("station", "halt", "tram_stop", "subway_entrance").map(::JsonPrimitive)),
                true,
                false,
            ),
        ),
    )

internal fun densityFilter(
    own: JsonElement,
    ownMinZoom: Double,
    hideTransit: Boolean = false,
): JsonElement {
    val base = if (hideTransit) expr("all", own, notTransitBaseOmt) else own
    val asOwn = expr("all", base, notClutter)
    return expr(
        "step",
        expr("zoom"),
        if (ownMinZoom <= POI_TOP_FROM_ZOOM) asOwn else expr("all", base, named, notClutter, expr("<", poiRank, POI_TOP_RANK)),
        POI_NAMED_FROM_ZOOM,
        if (ownMinZoom <= POI_NAMED_FROM_ZOOM) asOwn else expr("all", base, named, notClutter),
        POI_UNNAMED_FROM_ZOOM,
        asOwn,
        POI_CLUTTER_FROM_ZOOM,
        base,
    )
}

/**
 * Whether [filter] is one [densityFilter] or [shortbreadPoiEdits] made (a top-level `step` on the
 * zoom): the edit is made once per loaded style.
 */
private fun isDensityFilter(filter: JsonArray): Boolean =
    filter.size >= 3 && (filter[0] as? JsonPrimitive)?.content == "step" && filter[1] == expr("zoom")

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

/** Whether [expression] reads a property of a point anywhere (`get`): an expression, not an old-style filter. */
private fun readsAProperty(expression: JsonElement): Boolean =
    expression is JsonArray &&
        ((expression.firstOrNull() as? JsonPrimitive)?.content == "get" || expression.any(::readsAProperty))

/** Whether [expression] reads the `rank` of a point anywhere. */
private fun asksForRank(expression: JsonElement): Boolean =
    expression is JsonArray &&
        (expression == expr("get", "rank") || expression.any(::asksForRank))

/** Shortbread's source layer of points of interest (VersaTiles' tiles): one OSM tag of each point names it (amenity=cafe, shop=bakery). */
internal const val SHORTBREAD_POI_LAYER = "pois"

/**
 * Shortbread's street furniture, shown from [POI_CLUTTER_FROM_ZOOM] as [POI_CLUTTER] is for
 * OpenMapTiles: those and what Shortbread's `pois` holds more of (VersaTiles' tile 14/8580/5737
 * at Zürich's main station, 2026-11-30: of its 4,848 points 658 benches, 415 waste baskets, 378 fire
 * hydrants, 87 surveillance cameras). Matched against the tags that hold them ([shortbreadClutterTags]):
 * a point with two tags, one of them street furniture (a bench that is also a `leisure` point), waits
 * for [POI_CLUTTER_FROM_ZOOM] on every layer that draws it.
 */
val SHORTBREAD_CLUTTER = POI_CLUTTER + listOf("fire_hydrant", "surveillance")

/** The tags of a Shortbread point that name street furniture: amenity=bench, emergency=fire_hydrant, man_made=surveillance. */
private val shortbreadClutterTags = listOf("amenity", "emergency", "man_made")

private val shortbreadNotClutter =
    expr(
        "!",
        expr(
            "any",
            *shortbreadClutterTags
                .map { expr("match", expr("get", it), JsonArray(SHORTBREAD_CLUTTER.map(::JsonPrimitive)), true, false) }
                .toTypedArray(),
        ),
    )

/** A point's icon size: [named] for a named one, [POI_UNNAMED_ICON_SCALE] of it for an unnamed one. */
private fun shortbreadIconSize(named: Double): JsonElement = expr("case", expr("has", "name"), named, named * POI_UNNAMED_ICON_SCALE)

/**
 * A named point's icon size at [POI_NAMED_FROM_ZOOM] on a Shortbread style: 18 dp of VersaTiles'
 * 32 dp icons, about the size of Liberty's (19-21 dp); VersaTiles has 0.4 (13 dp) there.
 */
const val SHORTBREAD_ICON_SIZE_AT_16 = 0.55

/**
 * The edits that draw the base map's points of interest of a Shortbread style (VersaTiles Colorful
 * and Colorful Dark: one symbol layer per tag on the `pois` source layer, `poi-amenity`, `poi-shop`
 * ...) from the zooms [poiDensityEdits] gives OpenMapTiles' ones: every named point from
 * [POI_NAMED_FROM_ZOOM], the unnamed ones too from [POI_UNNAMED_FROM_ZOOM] (smaller icons),
 * [SHORTBREAD_CLUTTER] from [POI_CLUTTER_FROM_ZOOM]. Shortbread's points have no rank, so there is
 * no band of the most important ones at [POI_TOP_FROM_ZOOM]; within a layer a named point is
 * placed before an unnamed one (`symbol-sort-key`; across layers MapLibre places the upper layer's
 * first, as the style orders them).
 *
 * VersaTiles' tiles hold every point from 14, but its own layers fade them in: icons invisible at 16
 * (`icon-opacity` 0 there, 0.4 from 17), names of size 0 until 17 and invisible until 18 (0.4 from
 * 18.5), so at 16 in Zürich's old town they draw no café or shop and at 18 pale names. The edited
 * layers keep their icons, colours, fonts and order and draw them opaque, names from
 * [POI_NAMED_FROM_ZOOM] at 11 sp (VersaTiles: 11 at 18, 13 at 22). Below [POI_NAMED_FROM_ZOOM] the
 * layers draw nothing (VersaTiles' draw invisible points there, which take room from other labels). A
 * layer drawn from later than [POI_NAMED_FROM_ZOOM], one whose filter is not an expression that
 * reads the point's tags (an old-style one) and one already edited are left as they are.
 */
fun shortbreadPoiEdits(
    layers: List<PoiLayerSpec>,
    hideTransit: Boolean = false,
): List<PoiLayerEdit> =
    layers
        .filter { layer ->
            val filter = layer.filter
            layer.type == "symbol" &&
                !isAppLayer(layer.id) &&
                layer.sourceLayer == SHORTBREAD_POI_LAYER &&
                (layer.minZoom ?: 0.0) <= POI_NAMED_FROM_ZOOM &&
                filter is JsonArray &&
                filter.firstOrNull().isOperator() &&
                readsAProperty(filter) &&
                !isDensityFilter(filter)
        }.map { layer ->
            val own = if (hideTransit) expr("all", layer.filter!!, notTransitBaseShortbread) else layer.filter!!
            PoiLayerEdit(
                id = layer.id,
                minZoom = POI_NAMED_FROM_ZOOM,
                filter =
                    expr(
                        "step",
                        expr("zoom"),
                        expr("all", own, named, shortbreadNotClutter),
                        POI_UNNAMED_FROM_ZOOM,
                        expr("all", own, shortbreadNotClutter),
                        POI_CLUTTER_FROM_ZOOM,
                        own,
                    ),
                layout =
                    mapOf(
                        "symbol-sort-key" to expr("case", named, 0, 1),
                        "text-optional" to JsonPrimitive(true),
                        "text-size" to expr("interpolate", expr("linear"), expr("zoom"), POI_NAMED_FROM_ZOOM, 11, 22, 13),
                        "icon-size" to
                            expr(
                                "interpolate",
                                expr("exponential", 2),
                                expr("zoom"),
                                POI_NAMED_FROM_ZOOM,
                                shortbreadIconSize(SHORTBREAD_ICON_SIZE_AT_16),
                                20,
                                shortbreadIconSize(1.2),
                            ),
                    ),
                paint = mapOf("icon-opacity" to JsonPrimitive(1), "text-opacity" to JsonPrimitive(1)),
            )
        }

internal const val SHORTBREAD_PUBLIC_TRANSPORT_LAYER = "public_transport"

/**
 * Hides (or restores) base-style dedicated transit symbol layers (`poi_transit` on OpenMapTiles,
 * `public_transport` stop layers on Shortbread) when the vector Transit layer draws its own stops.
 */
fun transitSymbolHideEdits(
    layers: List<PoiLayerSpec>,
    hideTransit: Boolean,
    alreadyEdited: Boolean = false,
): List<PoiLayerEdit> {
    if (!hideTransit && !alreadyEdited) return emptyList()
    return layers.mapNotNull { layer ->
        if (layer.type != "symbol" || isAppLayer(layer.id) || layer.id.startsWith(TRANSIT_VECTOR_PREFIX)) {
            return@mapNotNull null
        }
        val filter = layer.filter as? JsonArray ?: return@mapNotNull null
        val exclusion =
            when {
                layer.sourceLayer == OMT_POI_LAYER &&
                    (layer.minZoom ?: 0.0) < POI_TOP_FROM_ZOOM &&
                    !asksForRank(filter) -> notTransitBaseOmt

                layer.sourceLayer == SHORTBREAD_PUBLIC_TRANSPORT_LAYER -> notTransitBaseShortbread

                else -> null
            } ?: return@mapNotNull null
        PoiLayerEdit(
            id = layer.id,
            minZoom = layer.minZoom ?: 0.0,
            filter = if (hideTransit) expr("all", filter, exclusion) else filter,
            layout = emptyMap(),
        )
    }
}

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
            sortKey = poiRank,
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
            sortKey = poiRank,
        )
