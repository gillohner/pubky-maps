package to.pubky.maps.offline.regions

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.Localities
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.search.normalizeForMatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the app shares with the builder of the regions' search files (gillohner/pubky-maps-regions):
 * how text is folded into words, how a place gets its district and town, and how a street's houses
 * are packed. `fixtures/regions-search/contract.json` is the same file in both repositories.
 */
class RegionSearchContractTest {
    private val contract =
        Json
            .parseToJsonElement(
                FileSystem.SYSTEM.read("src/commonTest/fixtures/regions-search/contract.json".toPath()) { readUtf8() },
            ).jsonObject

    @Test
    fun textIsFoldedIntoWordsAsTheBuilderFoldsIt() {
        val cases = contract.getValue("normalize").jsonArray
        assertTrue(cases.size >= 30)
        for (case in cases) {
            val (text, expected) = case.jsonArray.map { it.jsonPrimitive.content }
            assertEquals(expected, normalizeForMatch(text), "\"$text\"")
        }
    }

    @Test
    fun districtAndTownAreFoundAsTheBuilderFindsThem() {
        val localities = contract.getValue("localities").jsonObject
        val labels =
            localities.getValue("labels").jsonArray.map { label ->
                val (name, kind, lat, lon) = label.jsonArray
                OfflinePlace(
                    name.jsonPrimitive.content,
                    null,
                    "place",
                    kind.jsonPrimitive.content,
                    null,
                    GeoPoint(lat.jsonPrimitive.double, lon.jsonPrimitive.double),
                )
            }
        val found = Localities(labels)
        val places = localities.getValue("places").jsonArray
        assertTrue(places.size >= 20)
        for (place in places) {
            val cells = place.jsonArray
            val expected = cells[5].takeUnless { it is JsonNull }?.jsonPrimitive?.content
            val asked =
                OfflinePlace(
                    name = cells[2].jsonPrimitive.content,
                    osm = null,
                    key = cells[0].jsonPrimitive.content,
                    value = cells[1].jsonPrimitive.content,
                    category = null,
                    point = GeoPoint(cells[3].jsonPrimitive.double, cells[4].jsonPrimitive.double),
                )
            assertEquals(expected, found.of(asked), "$cells")
        }
    }

    @Test
    fun aStreetsHousesUnpackAsTheBuilderPacksThem() {
        // One house, "7", 5 and 300 units north and east of its cell's corner, way 5, no postcode:
        // the bytes of the builder's own test.
        val cell = (900L + 470) * 4096 + 1800 + 80
        val packed = byteArrayOf(1, 0x37, 5, 0xAC.toByte(), 0x02, 21, 0)
        assertEquals(
            listOf(House("7", lat = 470_000_005, lon = 80_000_300, osm = OsmId(OsmType.Way, 5), area = 0)),
            RegionSearchFile.unpackHouses(cell, packed),
        )
        // Two houses; an element id beyond 32 bits, a node, a number of more than one byte per letter.
        val two =
            byteArrayOf(3, 0x31, 0x32, 0x61, 0, 0, 0x90.toByte(), 0xC8.toByte(), 0xAF.toByte(), 0xA0.toByte(), 0x25, 7) +
                byteArrayOf(2, 0xC3.toByte(), 0xA4.toByte(), 0xBF.toByte(), 0x84.toByte(), 0x3D, 0xBF.toByte(), 0x84.toByte(), 0x3D, 6, 0)
        assertEquals(
            listOf(
                House("12a", lat = 470_000_000, lon = 80_000_000, osm = OsmId(OsmType.Node, 2_500_000_004), area = 7),
                House("ä", lat = 470_999_999, lon = 80_999_999, osm = OsmId(OsmType.Relation, 1), area = 0),
            ),
            RegionSearchFile.unpackHouses(cell, two),
        )
    }

    @Test
    fun aRowCutShortGivesTheHousesBeforeTheCut() {
        val cell = (900L + 470) * 4096 + 1800 + 80
        val whole = byteArrayOf(1, 0x37, 5, 0xAC.toByte(), 0x02, 21, 0)
        for (cut in 1 until whole.size) {
            assertEquals(1, RegionSearchFile.unpackHouses(cell, whole + whole.copyOf(cut)).size, "cut at $cut")
        }
        assertEquals(emptyList(), RegionSearchFile.unpackHouses(cell, byteArrayOf()))
        // A length beyond the row, and a number that never ends.
        assertEquals(emptyList(), RegionSearchFile.unpackHouses(cell, byteArrayOf(100, 0x37)))
        assertEquals(emptyList(), RegionSearchFile.unpackHouses(cell, ByteArray(20) { 0x80.toByte() }))
    }

    @Test
    fun cellsSouthAndWestOfZeroUnpackToo() {
        // Latitude -33.7000001, longitude -70.3999999: the cell's corner is at -33.8, -70.4.
        val cell = (900L - 338) * 4096 + 1800 - 704
        val packed = byteArrayOf(1, 0x31, 0xBF.toByte(), 0x84.toByte(), 0x3D, 1, 4, 0)
        assertEquals(
            listOf(House("1", lat = -337_000_001, lon = -703_999_999, osm = OsmId(OsmType.Node, 1), area = 0)),
            RegionSearchFile.unpackHouses(cell, packed),
        )
    }
}
