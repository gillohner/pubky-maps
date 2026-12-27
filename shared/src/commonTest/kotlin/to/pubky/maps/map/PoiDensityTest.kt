package to.pubky.maps.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.FloatValue
import org.maplibre.compose.expressions.value.StringValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun editsThatFailedAreMadeAgainWhenTheMapNextRestsUntilTheyAreMade() =
        runTest {
            val styles = MutableStateFlow<Any?>(null)
            val idle = MutableSharedFlow<Unit>()
            var failing = true
            var tries = 0
            val plans = mutableListOf<PoiEditsOfStyle>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                densePoiEditsOf(styles, idle) { plan ->
                    tries++
                    plans += plan
                    if (failing) null else Unit
                }.collect()
            }
            // No style in place: nothing to edit.
            idle.emit(Unit)
            assertEquals(0, tries)
            // The style is ready: edited at once; the map cannot list its layers yet.
            val light = Any()
            styles.value = light
            assertEquals(1, tries)
            // Still failing on the next rest: tried again.
            idle.emit(Unit)
            assertEquals(2, tries)
            // The map can list the layers now: the edits are made on its next rest, and only once.
            failing = false
            idle.emit(Unit)
            idle.emit(Unit)
            assertEquals(3, tries)
            // The same style loading again (not ready in between): edited again at once.
            styles.value = null
            styles.value = light
            assertEquals(4, tries)
            // One plan for the tries on a style, a new one when it loads again.
            assertEquals(1, plans.take(3).toSet().size)
            assertTrue(plans[3] !== plans[0])
        }

    /** A layer of the style as the map holds it: what the edits wrote to it ([write]). */
    private class FakeLayer(
        var spec: PoiLayerSpec,
    ) {
        val layout = mutableMapOf<String, JsonElement>()
    }

    /** Writes [edit] to [layer] in the map's order (filter, minzoom, layout); [failAt] throws at that property. */
    private fun write(
        layer: FakeLayer,
        edit: PoiLayerEdit,
        failAt: String? = null,
    ) {
        fun check(property: String) = if (property == failAt) throw IllegalStateException("the map refused $property") else Unit
        check("filter")
        layer.spec = layer.spec.copy(filter = edit.filter)
        check("minzoom")
        layer.spec = layer.spec.copy(minZoom = edit.minZoom)
        for ((name, value) in edit.layout) {
            check(name)
            layer.layout[name] = value
        }
    }

    @Test
    fun aLayerLeftHalfEditedByAFailedTryIsFinishedAsTheFirstReadPlannedIt() =
        runTest {
            val layers = liberty.associate { it.id to FakeLayer(it) }
            val plan = PoiEditsOfStyle()
            var failAt: String? = "minzoom"
            var written = 0
            val tryOnce: suspend () -> Boolean = {
                runCatching {
                    plan.make(layers, spec = { it.spec }) { layer, edit ->
                        // The second layer's minzoom write fails once, after its filter was written.
                        write(layer, edit, failAt.takeIf { written == 1 })
                        written++
                    }
                }.isSuccess
            }
            assertTrue(!tryOnce())
            // Half-edited: its filter is the edited one, its minzoom still the style's.
            val half = layers.getValue(edits.keys.drop(1).first())
            assertEquals(edits.getValue(half.spec.id).filter, half.spec.filter)
            assertTrue(half.spec.minZoom!! > POI_TOP_FROM_ZOOM)
            failAt = null
            assertTrue(tryOnce())
            for (edit in edits.values) {
                val layer = layers.getValue(edit.id)
                assertEquals(edit.filter, layer.spec.filter, edit.id)
                assertEquals(POI_TOP_FROM_ZOOM, layer.spec.minZoom, edit.id)
                assertEquals(edit.layout, layer.layout.toMap(), edit.id)
            }
            // Each layer written whole once: the first one is not written again.
            assertEquals(edits.size, written)
        }

    @Test
    fun aLayerTheMapAlwaysRefusesIsLeftAfterItsTriesAndTheOthersAreMade() =
        runTest {
            val layers = liberty.associate { it.id to FakeLayer(it) }
            val refused = edits.keys.first()
            val plan = PoiEditsOfStyle()
            var refusals = 0
            val tryOnce: suspend () -> Boolean = {
                runCatching {
                    plan.make(layers, spec = { it.spec }) { layer, edit ->
                        if (edit.id == refused) refusals++
                        write(layer, edit, "minzoom".takeIf { edit.id == refused })
                    }
                }.isSuccess
            }
            repeat(POI_EDIT_TRIES - 1) { assertTrue(!tryOnce()) }
            // On the last refusal it gives up on that layer and edits the others in the same pass.
            assertTrue(tryOnce())
            // A later call does not try the refused layer again.
            assertTrue(tryOnce())
            assertEquals(POI_EDIT_TRIES, refusals)
            for (edit in edits.values.filter { it.id != refused }) {
                assertEquals(POI_TOP_FROM_ZOOM, layers.getValue(edit.id).spec.minZoom, edit.id)
            }
        }

    @Test
    fun aLaterLayerFailingOnTheSamePassIsStillTriedAndFinishedOnTheNext() =
        runTest {
            val layers = liberty.associate { it.id to FakeLayer(it) }
            val ordered = edits.keys.toList()
            val alwaysRefused = ordered[0]
            val failsOnce = ordered[1]
            val plan = PoiEditsOfStyle()
            var refusedTries = 0
            var failSecond = true
            val tryOnce: suspend () -> Boolean = {
                runCatching {
                    plan.make(layers, spec = { it.spec }) { layer, edit ->
                        if (edit.id == alwaysRefused) refusedTries++
                        val failAt =
                            when {
                                edit.id == alwaysRefused -> "minzoom"
                                edit.id == failsOnce && failSecond -> "minzoom"
                                else -> null
                            }
                        write(layer, edit, failAt)
                    }
                }.isSuccess
            }
            repeat(POI_EDIT_TRIES - 1) { assertTrue(!tryOnce()) }
            // Pass 3: gives up on the first layer, tries the second (which fails once), so the pass fails.
            assertTrue(!tryOnce())
            assertEquals(POI_EDIT_TRIES, refusedTries)
            // The second layer was reached on pass 3 (filter written before minzoom threw).
            assertEquals(edits.getValue(failsOnce).filter, layers.getValue(failsOnce).spec.filter)
            failSecond = false
            assertTrue(tryOnce())
            assertEquals(POI_EDIT_TRIES, refusedTries)
            for (edit in edits.values.filter { it.id != alwaysRefused }) {
                assertEquals(POI_TOP_FROM_ZOOM, layers.getValue(edit.id).spec.minZoom, edit.id)
            }
        }

    @Test
    fun theLastLayerRefusedThreeTimesEndsTheRetriesOnThatPass() =
        runTest {
            val layers = liberty.associate { it.id to FakeLayer(it) }
            val refused = edits.keys.last()
            val plan = PoiEditsOfStyle()
            var refusals = 0
            val tryOnce: suspend () -> Boolean = {
                runCatching {
                    plan.make(layers, spec = { it.spec }) { layer, edit ->
                        if (edit.id == refused) refusals++
                        write(layer, edit, "minzoom".takeIf { edit.id == refused })
                    }
                }.isSuccess
            }
            repeat(POI_EDIT_TRIES - 1) { assertTrue(!tryOnce()) }
            assertTrue(tryOnce())
            assertEquals(POI_EDIT_TRIES, refusals)
        }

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

    /** The first zoom from 14 to 22 at which a POI layer of [layers] (Liberty's, edited, or one the map adds) draws [feature]; null for none. */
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

    @Test
    fun theDarkStyleGetsPointsOfInterestUnderItsRoadNamesAndTheOthersNone() {
        // OpenFreeMap Dark draws none of its tiles' points of interest.
        assertEquals(AddedPois("openmaptiles", "highway_name_other"), addedPoisOf(recordedStyleLayers("dark")))
        // Liberty and VersaTiles' Shortbread styles draw their own.
        for (name in listOf("liberty", "colorful", "colorful-dark")) assertNull(addedPoisOf(recordedStyleLayers(name)), name)
    }

    @Test
    fun theAppsOwnLayersAreNotTheStyles() {
        val dark = recordedStyleLayers("dark")
        // The highlights of Pubky places and the added layers are on `poi` too: the style still draws none.
        val withApp =
            dark +
                StyleLayerRef("openmaptiles", "poi", "pubky-pois-near-0-own", "symbol") +
                StyleLayerRef("openmaptiles", "poi", addedPoiLayers.first().id, "symbol")
        assertEquals(addedPoisOf(dark), addedPoisOf(withApp))
        // A layer of the style's own on `poi`, of any type, is one it draws.
        assertNull(addedPoisOf(dark + StyleLayerRef("openmaptiles", "poi", "poi-dots", "circle")))
    }

    @Test
    fun withoutRoadNamesTheyGoUnderThePlaceNamesElseOnTop() {
        val dark = recordedStyleLayers("dark")
        val noRoadNames = dark.filterNot { it.sourceLayer == "transportation_name" }
        assertEquals(AddedPois("openmaptiles", "place_other"), addedPoisOf(noRoadNames))
        assertEquals(AddedPois("openmaptiles", null), addedPoisOf(noRoadNames.filterNot { it.sourceLayer == "place" }))
        // Another schema (no OpenMapTiles `transportation`): its points of interest are unknown.
        assertNull(addedPoisOf(dark.filterNot { it.sourceLayer == "transportation" }))
    }

    @Test
    fun theAddedLayersDrawWhatTheEditedLibertyDraws() {
        val added =
            addedPoiLayers.map {
                PoiLayerSpec(it.id, "symbol", "poi", it.minZoom, it.filter, it.iconSize)
            }
        for (cls in listOf("restaurant", "shop", "parking", "railway", "bus", "rail", "waste_basket", "bench")) {
            for (rank in listOf(1, 6, 7, 19, 20, 60, 400)) {
                for (name in listOf("A", null)) {
                    val feature = poi(cls, rank, name)
                    assertEquals(firstZoom(feature, liberty), firstZoom(feature, added), "$cls $rank $name")
                }
            }
        }
        assertEquals(16, firstZoom(poi("cafe", 45), added))
        assertEquals(null, firstZoom(poi("cafe", 45), added, geometry = "LineString"))
        // Bus stops, stations and airports at every zoom of the tiles, as Liberty's `poi_transit`.
        assertEquals(14, firstZoom(poi("bus", 300, name = null), added))
    }

    @Test
    fun theAddedLayersTakeLibertysIconsNamesAndOrder() {
        val own = style("liberty.style.json")["layers"]!!.jsonArray.map { it.jsonObject }.associateBy { it["id"]!!.jsonPrimitive.content }
        assertEquals(
            listOf("pubky-base-poi-r20", "pubky-base-poi-r7", "pubky-base-poi-r1", "pubky-base-poi-transit"),
            addedPoiLayers.map { it.id },
        )
        for ((layer, libertys) in addedPoiLayers.zip(listOf("poi_r20", "poi_r7", "poi_r1", "poi_transit"))) {
            val layout = own.getValue(libertys)["layout"]!!.jsonObject
            assertEquals(layout["icon-image"], layer.iconImage, libertys)
            assertEquals(layout["text-field"], layer.textField, libertys)
            assertEquals(layout["text-anchor"]!!.jsonPrimitive.content == "left", layer.beside, libertys)
            assertEquals(edits.values.first().layout["symbol-sort-key"], layer.sortKey, libertys)
        }
        assertEquals(edits.getValue("poi_r20").layout["icon-size"], addedPoiLayers.first().iconSize)
        assertEquals(own.getValue("poi_transit")["layout"]!!.jsonObject["icon-size"], addedPoiLayers.last().iconSize)
    }

    @Test
    fun aNumberOfTheStyleReachesTheMapAsANumber() {
        // The stations' icon size 0.7: as the text "0.7", MapLibre would refuse it and draw them at 1.
        assertEquals(const(0.7f), expressionOf<FloatValue>(addedPoiLayers.last().iconSize))
        assertEquals(const(true), expressionOf<BooleanValue>(JsonPrimitive(true)))
        assertEquals(const("cafe"), expressionOf<StringValue>(JsonPrimitive("cafe")))
    }

    private val colorful = specs(style("colorful.style.json"))
    private val shortbreadEdits = shortbreadPoiEdits(colorful).associateBy { it.id }

    /** A point of Shortbread's `pois` layer: one tag ([key]=[value]) names it. */
    private fun sbPoi(
        key: String,
        value: String,
        name: String? = "A",
    ): Map<String, JsonElement> =
        buildMap {
            put(key, JsonPrimitive(value))
            if (name != null) put("name", JsonPrimitive(name))
        }

    /** The first zoom from 14 to 22 at which an edited layer of VersaTiles Colorful draws [feature]; null for none. */
    private fun firstZoomShortbread(feature: Map<String, JsonElement>): Int? =
        (14..22).firstOrNull { zoom ->
            colorful.any { layer ->
                val edit = shortbreadEdits[layer.id] ?: return@any false
                zoom >= edit.minZoom && truthy(eval(edit.filter, feature, zoom, "Point"))
            }
        }

    @Test
    fun versaTilesNinePoiLayersAreEditedAndNoOtherLayer() {
        assertEquals(
            listOf("amenity", "leisure", "tourism", "shop", "man_made", "historic", "emergency", "highway", "office").map { "poi-$it" },
            shortbreadPoiEdits(colorful).map { it.id },
        )
        // Before: drawn from 14, but icons invisible until 16 and names of size 0 until 17, invisible until 18.
        val own =
            style("colorful.style.json")["layers"]!!.jsonArray.map { it.jsonObject }.first {
                it["id"]!!.jsonPrimitive.content ==
                    "poi-shop"
            }
        assertEquals(
            Json.parseToJsonElement("""["interpolate",["linear"],["zoom"],16,0,17,0.4]"""),
            own["paint"]!!.jsonObject["icon-opacity"],
        )
        assertEquals(
            Json.parseToJsonElement("""["interpolate",["linear"],["zoom"],18,0,18.5,0.4]"""),
            own["paint"]!!.jsonObject["text-opacity"],
        )
        for (edit in shortbreadEdits.values) {
            assertEquals(POI_NAMED_FROM_ZOOM, edit.minZoom)
            assertEquals(mapOf("icon-opacity" to JsonPrimitive(1), "text-opacity" to JsonPrimitive(1)), edit.paint)
            assertEquals(Json.parseToJsonElement("""["interpolate",["linear"],["zoom"],16.0,11,22,13]"""), edit.layout["text-size"])
            assertEquals(
                Json.parseToJsonElement(
                    """["interpolate",["exponential",2],["zoom"],16.0,["case",["has","name"],0.55,0.44000000000000006],""" +
                        """20,["case",["has","name"],1.2,0.96]]""",
                ),
                edit.layout["icon-size"],
            )
            // A named point is placed before an unnamed one.
            assertEquals(Json.parseToJsonElement("""["case",["has","name"],0,1]"""), edit.layout["symbol-sort-key"])
            assertEquals(JsonPrimitive(true), edit.layout["text-optional"])
        }
        // OpenMapTiles' layers are poiDensityEdits', not these.
        assertTrue(shortbreadPoiEdits(liberty).isEmpty())
    }

    @Test
    fun onVersaTilesNamedCafesAndShopsShowFromSixteenUnnamedFromSeventeen() {
        assertEquals(16, firstZoomShortbread(sbPoi("amenity", "cafe")))
        assertEquals(16, firstZoomShortbread(sbPoi("shop", "clothes")))
        assertEquals(16, firstZoomShortbread(sbPoi("tourism", "hotel")))
        assertEquals(17, firstZoomShortbread(sbPoi("amenity", "drinking_water", name = null)))
        assertEquals(17, firstZoomShortbread(sbPoi("amenity", "vending_machine", name = null)))
        // Only the points of a layer's own filter: no tag of the nine, no point.
        assertNull(firstZoomShortbread(sbPoi("craft", "carpenter")))
    }

    @Test
    fun onVersaTilesStreetFurnitureShowsFromEighteen() {
        for ((key, value) in listOf(
            "amenity" to "bench",
            "amenity" to "waste_basket",
            "emergency" to "fire_hydrant",
            "man_made" to "surveillance",
        )) {
            assertEquals(18, firstZoomShortbread(sbPoi(key, value, name = null)), value)
            // Also when it has a name.
            assertEquals(18, firstZoomShortbread(sbPoi(key, value)), value)
        }
        // An unnamed defibrillator or post box is no street furniture: from 17.
        assertEquals(17, firstZoomShortbread(sbPoi("emergency", "defibrillator", name = null)))
        assertEquals(17, firstZoomShortbread(sbPoi("amenity", "post_box", name = null)))
    }

    @Test
    fun aVersaTilesLayerEditedOrDrawnLaterIsLeftAsItIs() {
        val shop = colorful.first { it.id == "poi-shop" }
        val edited = shop.copy(minZoom = shortbreadEdits.getValue("poi-shop").minZoom, filter = shortbreadEdits.getValue("poi-shop").filter)
        assertTrue(shortbreadPoiEdits(listOf(edited)).isEmpty())
        assertTrue(shortbreadPoiEdits(listOf(shop.copy(minZoom = 17.0))).isEmpty())
        // An old-style filter (no `get`): an expression around it would be refused.
        assertTrue(shortbreadPoiEdits(listOf(shop.copy(filter = Json.parseToJsonElement("""["==","shop","bakery"]""")))).isEmpty())
        assertTrue(shortbreadPoiEdits(listOf(shop.copy(filter = null))).isEmpty())
        assertTrue(shortbreadPoiEdits(listOf(shop.copy(type = "circle"))).isEmpty())
    }

    @Test
    fun theAppsOwnLayersOnThePointsOfInterestAreNotEdited() {
        // Outdoor essentials on a VersaTiles style: edited, its unnamed water taps would wait for 17.
        val outdoor =
            PoiLayerSpec(
                id = "${OUTDOOR_LAYER_PREFIX}0-drinkingwater",
                type = "symbol",
                sourceLayer = "pois",
                minZoom = OUTDOOR_MIN_ZOOM,
                filter = outdoorFilterOf(OutdoorKind.DrinkingWater, "pois", emptyList()),
                iconSize = null,
            )
        assertTrue(shortbreadPoiEdits(listOf(outdoor)).isEmpty())
        assertEquals(listOf("poi-shop"), shortbreadPoiEdits(listOf(outdoor, colorful.first { it.id == "poi-shop" })).map { it.id })
        // A category search's marks, and a layer of the app that asks for the rank on OpenMapTiles.
        val marks = outdoor.copy(id = "${CATEGORY_LAYER_PREFIX}0")
        assertTrue(shortbreadPoiEdits(listOf(marks)).isEmpty())
        val ranked =
            outdoor.copy(
                id = "${APP_LAYER_PREFIX}outdoor-0-toilets",
                sourceLayer = "poi",
                filter = Json.parseToJsonElement("""["all",["==",["get","subclass"],"toilets"],["<",["get","rank"],20]]"""),
            )
        assertTrue(poiDensityEdits(listOf(ranked)).isEmpty())
        assertEquals(1, poiDensityEdits(listOf(ranked.copy(id = "poi_r1"))).size)
    }

    @Test
    fun hidingBaseTransitSymbolsSuppressesBusTramAndStationAndRestoresWhenOff() =
        runTest {
            val layers = liberty.associate { it.id to FakeLayer(it) }
            val plan = PoiEditsOfStyle()
            plan.make(layers, spec = { it.spec }, hideTransit = true) { layer, edit ->
                write(layer, edit)
            }
            val busStop = poi("bus", 2, name = "Löwenplatz", subclass = "bus_stop")
            val station = poi("railway", 3, name = "Luzern", subclass = "station")
            val airport = poi("airport", 1, name = "Zürich Airport", subclass = "aerodrome")
            val cafe = poi("cafe", 20, name = "Cafe", subclass = "cafe")

            fun visibleOnLiberty(feature: Map<String, JsonElement>): Boolean =
                layers.values.any { layer ->
                    layer.spec.sourceLayer == "poi" &&
                        layer.spec.type == "symbol" &&
                        16 >= (layer.spec.minZoom ?: 0.0) &&
                        truthy(eval(layer.spec.filter!!, feature, 16, "Point"))
                }

            assertTrue(!visibleOnLiberty(busStop), "bus stop should be hidden while vector Transit draws")
            assertTrue(!visibleOnLiberty(station), "station should be hidden while vector Transit draws")
            assertTrue(visibleOnLiberty(airport), "airport must stay visible")
            assertTrue(visibleOnLiberty(cafe), "non-transit POI must stay visible")

            // Toggling vector Transit off restores all base transit symbols.
            plan.make(layers, spec = { it.spec }, hideTransit = false) { layer, edit ->
                write(layer, edit)
            }
            assertTrue(visibleOnLiberty(busStop), "bus stop must restore when Transit hides")
            assertTrue(visibleOnLiberty(station), "station must restore when Transit hides")

            // Shortbread public_transport & pois: hides bus/tram/station, keeps aerodrome.
            val sbBus = mapOf("kind" to JsonPrimitive("bus_stop"), "name" to JsonPrimitive("B"))
            val sbStation = mapOf("kind" to JsonPrimitive("station"), "name" to JsonPrimitive("S"))
            val sbAero = mapOf("kind" to JsonPrimitive("aerodrome"), "iata" to JsonPrimitive("ZRH"), "name" to JsonPrimitive("ZRH"))
            val sbHidden = transitSymbolHideEdits(colorful, hideTransit = true).associateBy { it.id }
            assertTrue(!truthy(eval(sbHidden.getValue("symbol-transit-bus").filter, sbBus, 16, "Point")))
            assertTrue(!truthy(eval(notTransitBaseShortbread, sbStation, 14, "Point")))
            assertTrue(truthy(eval(notTransitBaseShortbread, sbAero, 14, "Point")))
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

            "to-boolean" -> {
                val v = ev(args[0])
                JsonPrimitive(
                    when {
                        v is JsonNull -> false
                        v is JsonPrimitive && v.isString -> v.content.isNotEmpty()
                        v is JsonPrimitive -> v.booleanOrNull ?: (v.doubleOrNull?.let { it != 0.0 } ?: false)
                        else -> true
                    },
                )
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
