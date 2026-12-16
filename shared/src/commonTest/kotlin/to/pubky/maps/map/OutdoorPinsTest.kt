package to.pubky.maps.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.SettingsCodec
import to.pubky.maps.config.isDetailOn
import to.pubky.maps.config.withDetail
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Outdoor essentials layer. `fixtures/tiles/zurich-14-8580-5737-outdoor.json` holds points of
 * interest of the tile 14/8580/5737 (Zürich's main station) as OpenFreeMap (OpenMapTiles' `poi`) and
 * VersaTiles (Shortbread's `pois`) served it on 2026-12-15: some of each kind the layer marks, the
 * near misses (fountains, benches, a barbecue, a water well) and others, with their tile ids.
 */
class OutdoorPinsTest {
    private val tile: JsonObject =
        Json
            .parseToJsonElement(
                FileSystem.SYSTEM.read("src/commonTest/fixtures/tiles/zurich-14-8580-5737-outdoor.json".toPath()) { readUtf8() },
            ).jsonObject

    private class TilePoint(
        val id: Long,
        val properties: Map<String, String>,
    )

    private fun points(sourceLayer: String): List<TilePoint> =
        tile.getValue(sourceLayer).jsonArray.map { point ->
            TilePoint(
                point.jsonObject
                    .getValue("id")
                    .jsonPrimitive.long,
                point.jsonObject
                    .getValue("properties")
                    .jsonObject
                    .mapValues { it.value.jsonPrimitive.content },
            )
        }

    /** What MapLibre makes of the few expressions the layer's filters use, for one tile point. */
    private fun evaluate(
        expression: JsonElement,
        point: TilePoint,
    ): Any? {
        if (expression !is JsonArray) return (expression as JsonPrimitive).let { if (it.isString) it.content else it.boolean }
        val args = expression.drop(1)
        return when ((expression[0] as JsonPrimitive).content) {
            "get" -> {
                point.properties[(args[0] as JsonPrimitive).content]
            }

            "id" -> {
                point.id
            }

            "==" -> {
                evaluate(args[0], point) == evaluate(args[1], point)
            }

            "!" -> {
                evaluate(args[0], point) != true
            }

            "all" -> {
                args.all { evaluate(it, point) == true }
            }

            "match" -> {
                val value = evaluate(args[0], point)
                val labels = (args[1] as JsonArray).map { it.jsonPrimitive.long }
                if (value in labels) evaluate(args[2], point) else evaluate(args[3], point)
            }

            else -> {
                error("not used by the layer: $expression")
            }
        }
    }

    private fun marked(
        kind: OutdoorKind,
        sourceLayer: String,
        without: List<Long> = emptyList(),
    ): List<TilePoint> {
        val filter = assertNotNull(outdoorFilterOf(kind, sourceLayer, without))
        return points(sourceLayer).filter { evaluate(filter, it) == true }
    }

    @Test
    fun openMapTilesPointsGoByTheirSubclass() {
        assertEquals(
            """["==",["get","subclass"],"drinking_water"]""",
            outdoorFilterOf(OutdoorKind.DrinkingWater, "poi", emptyList()).toString(),
        )
        for (kind in OutdoorKind.entries) {
            val found = marked(kind, "poi")
            assertEquals(12, found.size, "$kind")
            assertTrue(found.all { it.properties["subclass"] == kind.omtSubclass }, "$kind")
        }
        // The tile's barbecue (class park), fountains and pools are none of them.
        val all =
            OutdoorKind.entries
                .flatMap { marked(it, "poi") }
                .map { it.id }
                .toSet()
        val others = points("poi").filter { it.id !in all }
        assertTrue(others.any { it.properties["subclass"] == "bbq" })
        assertTrue(others.none { it.properties["subclass"] in OutdoorKind.entries.map { kind -> kind.omtSubclass } })
    }

    @Test
    fun shortbreadPointsGoByTheirTag() {
        assertEquals("""["==",["get","tourism"],"picnic_site"]""", outdoorFilterOf(OutdoorKind.Picnic, "pois", emptyList()).toString())
        assertEquals(12, marked(OutdoorKind.DrinkingWater, "pois").size)
        assertEquals(12, marked(OutdoorKind.Toilets, "pois").size)
        assertEquals(12, marked(OutdoorKind.Shelter, "pois").size)
        // The tile has six picnic sites in all.
        assertEquals(6, marked(OutdoorKind.Picnic, "pois").size)
        // Benches, fountains and a water well are not marked: OpenMapTiles has no benches, and the
        // regions are OpenMapTiles, so the layer marks what both schemas hold.
        val all =
            OutdoorKind.entries
                .flatMap { marked(it, "pois") }
                .map { it.id }
                .toSet()
        val others = points("pois").filter { it.id !in all }
        assertTrue(others.any { it.properties["amenity"] == "bench" })
        assertTrue(others.any { it.properties["amenity"] == "fountain" })
        assertTrue(others.any { it.properties["man_made"] == "water_well" })
    }

    @Test
    fun aPubkyPlaceOrABookmarkKeepsItsOwnBadge() {
        val water = marked(OutdoorKind.DrinkingWater, "poi")
        val drawn = listOf(water[0].id, water[1].id, water[0].id)
        val left = marked(OutdoorKind.DrinkingWater, "poi", without = drawn)
        assertEquals(water.drop(2).map { it.id }, left.map { it.id })
        assertEquals(
            """["all",["==",["get","subclass"],"toilets"],["!",["match",["id"],[11,21],true,false]]]""",
            outdoorFilterOf(OutdoorKind.Toilets, "poi", listOf(11, 21, 11)).toString(),
        )
    }

    @Test
    fun transitStopsAreNoneOfThem() {
        for (kind in OutdoorKind.entries) assertNull(outdoorFilterOf(kind, "public_transport", emptyList()))
    }

    @Test
    fun anUnnamedPointOpensNamedByItsKind() {
        val unnamed = marked(OutdoorKind.DrinkingWater, "poi").first { "name" !in it.properties }
        val place = assertNotNull(outdoorPlaceOf(OutdoorKind.DrinkingWater, unnamed.id, unnamed.properties, 47.378, 8.54))
        assertEquals("Drinking water", place.name)
        assertEquals(PlaceSource.Map, place.source)
        assertEquals(OsmType.Node, place.osm?.type)
        assertEquals(unnamed.id / 10, place.osm?.id)
        // A named one keeps its name ("Notwasserbrunnen").
        val named = marked(OutdoorKind.DrinkingWater, "poi").first { "name" in it.properties }
        assertEquals(named.properties["name"], outdoorPlaceOf(OutdoorKind.DrinkingWater, named.id, named.properties, 47.378, 8.54)?.name)
        // A shelter mapped as an area is a way.
        val shelter = marked(OutdoorKind.Shelter, "poi").first { it.id % 10 == 2L }
        assertEquals(OsmType.Way, outdoorPlaceOf(OutdoorKind.Shelter, shelter.id, shelter.properties, 47.378, 8.54)?.osm?.type)
        val wc = mapOf("name" to "WC Hauptbahnhof", "subclass" to "toilets")
        assertEquals("WC Hauptbahnhof", outdoorPlaceOf(OutdoorKind.Toilets, OsmId(OsmType.Node, 42).id * 10 + 1, wc, 47.378, 8.54)?.name)
        // Without an OSM id there is no page to open.
        assertNull(outdoorPlaceOf(OutdoorKind.Toilets, null, wc, 47.378, 8.54))
    }

    @Test
    fun theLayerIsOffUntilTurnedOnAndDrawsOffline() {
        assertFalse(AppSettings().isDetailOn(MapDetail.Outdoor))
        val on = AppSettings().withDetail(MapDetail.Outdoor, true)
        assertTrue(on.isDetailOn(MapDetail.Outdoor))
        val codec = SettingsCodec()
        assertEquals(on, codec.decode(codec.encode(on)))
        assertTrue("\"outdoor\"" in codec.encode(on))
        // Drawn from the base map's tiles, which the regions hold too.
        val offline = MapLayerChoice(MapType.Default, setOf(MapDetail.Outdoor), usable = false)
        assertEquals(listOf(MapDetail.Outdoor), offline.shownDetails)
        assertEquals("Outdoor essentials on", offline.changedFromDefault)
    }
}
