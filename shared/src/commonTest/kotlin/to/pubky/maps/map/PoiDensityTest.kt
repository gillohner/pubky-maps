package to.pubky.maps.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PoiDensityTest {
    private fun style(name: String): JsonObject =
        Json.parseToJsonElement(FileSystem.SYSTEM.read("src/commonTest/fixtures/style".toPath() / name) { readUtf8() }).jsonObject

    /** The layers of a style as the map gives them to [poiDensityEdits]. */
    private fun specs(style: JsonObject): List<PoiLayerSpec> =
        style["layers"]!!.jsonArray.map { it.jsonObject }.map { layer ->
            PoiLayerSpec(
                id = layer["id"]!!.jsonPrimitive.content,
                type = layer["type"]!!.jsonPrimitive.content,
                sourceLayer = (layer["source-layer"] as? JsonPrimitive)?.content,
                minZoom = (layer["minzoom"] as? JsonPrimitive)?.doubleOrNull,
                filter = layer["filter"],
                iconSize = (layer["layout"] as? JsonObject)?.get("icon-size"),
            )
        }

    private val liberty = specs(style("liberty.style.json"))
    private val edits = poiDensityEdits(liberty).associateBy { it.id }

    /** A point of OpenMapTiles' `poi` layer. */
    private fun poi(
        cls: String,
        rank: Int,
        name: String? = "A",
        subclass: String = cls,
    ): Map<String, JsonElement> =
        buildMap {
            put("class", JsonPrimitive(cls))
            put("subclass", JsonPrimitive(subclass))
            put("rank", JsonPrimitive(rank))
            if (name != null) put("name", JsonPrimitive(name))
        }

    /** The first zoom from 14 to 22 at which a Liberty POI layer (edited or not) draws [feature]; null for none. */
    private fun firstZoom(
        feature: Map<String, JsonElement>,
        layers: List<PoiLayerSpec>,
        geometry: String = "Point",
    ): Int? =
        (14..22).firstOrNull { zoom ->
            layers.any { layer ->
                val edit = edits[layer.id]
                val minZoom = edit?.minZoom ?: layer.minZoom ?: 0.0
                val filter = edit?.filter ?: layer.filter
                layer.sourceLayer == "poi" && zoom >= minZoom && (filter == null || truthy(eval(filter, feature, zoom, geometry)))
            }
        }

    private val libertyPois = liberty.filter { it.id.startsWith("poi_r") }

    @Test
    fun libertysRankedLayersAreEditedAndItsTransitLayerIsNot() {
        assertEquals(setOf("poi_r1", "poi_r7", "poi_r20"), edits.keys)
        for (edit in edits.values) {
            assertEquals(POI_TOP_FROM_ZOOM, edit.minZoom)
            assertEquals(JsonPrimitive(true), edit.layout["text-optional"])
            // The most important point of a cell is placed first.
            assertEquals(Json.parseToJsonElement("""["coalesce",["get","rank"],1000]"""), edit.layout["symbol-sort-key"])
            assertEquals(Json.parseToJsonElement("""["case",["has","name"],1.0,0.8]"""), edit.layout["icon-size"])
        }
    }

    @Test
    fun namedShopsAndRestaurantsShowFromSixteenNotSeventeen() {
        // Rank 7-19: Liberty draws them from 16, now from 15.
        assertEquals(16, firstZoomBefore(poi("shop", 12)))
        assertEquals(15, firstZoom(poi("shop", 12), liberty))
        // Rank 20 and more: Liberty from 17 (a restaurant in a city's centre has rank 40 and more), now from 16.
        assertEquals(17, firstZoomBefore(poi("restaurant", 106)))
        assertEquals(16, firstZoom(poi("restaurant", 106), liberty))
        assertEquals(16, firstZoom(poi("cafe", 20), liberty))
        // Rank 1-6 (stations, schools) stay at 15.
        assertEquals(15, firstZoom(poi("school", 1), liberty))
    }

    @Test
    fun unnamedPointsShowFromSeventeenAndStreetFurnitureFromEighteen() {
        assertEquals(17, firstZoom(poi("parking", 120, name = null), liberty))
        assertEquals(17, firstZoom(poi("drinking_water", 300, name = null), liberty))
        // An unnamed one of a top rank keeps Liberty's zoom: a lone viewpoint or shelter in the country.
        assertEquals(16, firstZoom(poi("post", 15, name = null, subclass = "post_box"), liberty))
        assertEquals(15, firstZoom(poi("viewpoint", 3, name = null), liberty))
        for (clutter in listOf("waste_basket", "bicycle_parking", "gate", "bollard")) {
            assertEquals(18, firstZoom(poi(clutter, 150, name = null), liberty), clutter)
        }
        // At every rank (Liberty: from 16 for this one), by its subclass too, and also when it has a name.
        assertEquals(18, firstZoom(poi("gate", 12, name = null), liberty))
        assertEquals(18, firstZoom(poi("amenity", 150, name = "Bank", subclass = "bench"), liberty))
    }

    @Test
    fun noPointShowsLaterThanLibertyHasItButStreetFurniture() {
        for (cls in listOf("restaurant", "shop", "parking", "shelter", "railway", "waste_basket", "bench")) {
            for (rank in listOf(1, 6, 7, 19, 20, 60, 400)) {
                for (name in listOf("A", null)) {
                    val feature = poi(cls, rank, name)
                    val before = firstZoomBefore(feature)!!
                    val after = firstZoom(feature, liberty)!!
                    if (cls in POI_CLUTTER) {
                        assertEquals(18, after, "$cls $rank $name")
                    } else {
                        assertTrue(after <= before, "$cls $rank $name: $after after $before")
                    }
                }
            }
        }
    }

    @Test
    fun theStylesOwnFilterStillApplies() {
        // Liberty's layers draw only points.
        assertEquals(null, firstZoom(poi("restaurant", 30), liberty, geometry = "LineString"))
    }

    @Test
    fun anEditedLayerIsNotEditedAgain() {
        val edited =
            liberty.map { layer ->
                edits[layer.id]?.let { layer.copy(minZoom = it.minZoom, filter = it.filter, iconSize = it.layout["icon-size"]) } ?: layer
            }
        assertTrue(poiDensityEdits(edited).isEmpty())
    }

    @Test
    fun otherSchemasAndEarlierLayersAreLeftAsTheyAre() {
        // VersaTiles' Shortbread: its points of interest are in `pois`, drawn from 14.
        assertTrue(poiDensityEdits(specs(style("colorful.style.json"))).isEmpty())
        val r20 = liberty.first { it.id == "poi_r20" }
        // Already drawn from 14, or with no rank in its filter, or an old-style filter.
        assertTrue(poiDensityEdits(listOf(r20.copy(minZoom = 14.0))).isEmpty())
        assertTrue(poiDensityEdits(listOf(r20.copy(filter = Json.parseToJsonElement("""["==",["get","class"],"cafe"]""")))).isEmpty())
        assertTrue(poiDensityEdits(listOf(r20.copy(filter = Json.parseToJsonElement("""[">=","rank",20]""")))).isEmpty())
        assertTrue(poiDensityEdits(listOf(r20.copy(type = "circle"))).isEmpty())
    }

    @Test
    fun anIconSizeOfItsOwnIsScaledAndOneThatIsNoNumberIsKept() {
        val r20 = liberty.first { it.id == "poi_r20" }
        assertEquals(
            Json.parseToJsonElement("""["case",["has","name"],0.5,0.4]"""),
            poiDensityEdits(listOf(r20.copy(iconSize = JsonPrimitive(0.5)))).single().layout["icon-size"],
        )
        val zoomed = Json.parseToJsonElement("""["interpolate",["linear"],["zoom"],15,0.5,18,1]""")
        assertEquals(null, poiDensityEdits(listOf(r20.copy(iconSize = zoomed))).single().layout["icon-size"])
    }

    @Test
    fun pointsOfZurichMainStationsTileShowFromTheseZooms() {
        // Counts of OpenFreeMap's tile 14/8580/5737 (2026-11-22): Liberty's layers would draw 684 of
        // its 9,248 points at 16; the edited ones 4,696 (every named one but street furniture).
        val tile =
            listOf(poi("restaurant", 106), poi("shop", 12), poi("parking", 120, null), poi("waste_basket", 200, null), poi("railway", 1))
        val before = tile.map(::firstZoomBefore)
        val after = tile.map { firstZoom(it, liberty) }
        assertEquals(listOf(17, 16, 17, 17, 15), before)
        assertEquals(listOf(16, 15, 17, 18, 15), after)
    }

    /** The same as Liberty's own layers draw it. */
    private fun firstZoomBefore(feature: Map<String, JsonElement>): Int? =
        (14..22).firstOrNull { zoom ->
            libertyPois.any { layer -> zoom >= (layer.minZoom ?: 0.0) && truthy(eval(layer.filter!!, feature, zoom, "Point")) }
        }

    private fun truthy(value: JsonElement): Boolean = (value as? JsonPrimitive)?.booleanOrNull == true

    /** The style expressions these filters use, as MapLibre evaluates them (an error: false). */
    private fun eval(
        expression: JsonElement,
        feature: Map<String, JsonElement>,
        zoom: Int,
        geometry: String,
    ): JsonElement {
        fun ev(e: JsonElement): JsonElement = eval(e, feature, zoom, geometry)

        fun num(e: JsonElement): Double? = (ev(e) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        if (expression !is JsonArray) return expression
        val args = expression.drop(1)
        return when (expression[0].jsonPrimitive.content) {
            "zoom" -> {
                JsonPrimitive(zoom)
            }

            "geometry-type" -> {
                JsonPrimitive(geometry)
            }

            "get" -> {
                feature[args[0].jsonPrimitive.content] ?: JsonNull
            }

            "has" -> {
                JsonPrimitive(args[0].jsonPrimitive.content in feature)
            }

            "!" -> {
                JsonPrimitive(!truthy(ev(args[0])))
            }

            "all" -> {
                JsonPrimitive(args.all { truthy(ev(it)) })
            }

            "any" -> {
                JsonPrimitive(args.any { truthy(ev(it)) })
            }

            "coalesce" -> {
                args.map(::ev).firstOrNull { it !is JsonNull } ?: JsonNull
            }

            "<" -> {
                JsonPrimitive(compare(num(args[0]), num(args[1])) { a, b -> a < b })
            }

            ">=" -> {
                JsonPrimitive(compare(num(args[0]), num(args[1])) { a, b -> a >= b })
            }

            "==" -> {
                JsonPrimitive(ev(args[0]) == ev(args[1]))
            }

            "match" -> {
                val input = ev(args[0])
                val pairs = args.drop(1).dropLast(1).chunked(2)
                pairs.firstOrNull { (labels, _) -> if (labels is JsonArray) input in labels else input == labels }?.let { ev(it[1]) }
                    ?: ev(args.last())
            }

            "step" -> {
                val input = num(args[0]) ?: return JsonPrimitive(false)
                var out = args[1]
                for ((stop, value) in args.drop(2).chunked(2)) if (input >= stop.jsonPrimitive.doubleOrNull!!) out = value
                ev(out)
            }

            else -> {
                error("not in this test's evaluator: ${expression[0]}")
            }
        }
    }

    private fun compare(
        a: Double?,
        b: Double?,
        op: (Double, Double) -> Boolean,
    ): Boolean = a != null && b != null && op(a, b)
}
