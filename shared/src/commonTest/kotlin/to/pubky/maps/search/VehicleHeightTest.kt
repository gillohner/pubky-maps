package to.pubky.maps.search

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.maxHeightText
import to.pubky.maps.place.parseMaxHeightMeters
import to.pubky.maps.place.placeDetailsSummaryText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A site's `maxheight` (a car park's barrier) against the height set in My vehicle. */
class VehicleHeightTest {
    @Test
    fun maxHeightReadsMetresAndFeetAndLeavesOutALimitWithoutANumber() {
        assertEquals(2.1, parseMaxHeightMeters(mapOf("maxheight" to "2.1"))!!, 1e-6)
        assertEquals(2.1, parseMaxHeightMeters(mapOf("maxheight" to "2,1 m"))!!, 1e-6)
        assertEquals(2.286, parseMaxHeightMeters(mapOf("maxheight" to "7'6\""))!!, 1e-3)
        assertEquals(3.5, parseMaxHeightMeters(mapOf("maxheight" to "2.5;3.5"))!!, 1e-6)
        for (value in listOf("default", "below_default", "no_sign", "no_indications", "none", "0", "-2", "low")) {
            assertNull(parseMaxHeightMeters(mapOf("maxheight" to value)), value)
        }
        assertNull(parseMaxHeightMeters(mapOf("maxlength" to "2.1")))

        assertEquals("Max height 2.1 m", maxHeightText(mapOf("maxheight" to "2,1m")))
        assertEquals("Max height 7'6\"", maxHeightText(mapOf("maxheight" to "7'6\"")))
        assertNull(maxHeightText(mapOf("maxheight" to "below_default")))

        val carPark = OsmDetails.from(mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.1"))!!
        assertEquals("Max height 2.1 m", carPark.maxHeight)
        assertEquals(2.1, carPark.maxHeightMeters!!, 1e-6)
        assertTrue(carPark.hasMotorhomeFacts)
        assertTrue("Max height 2.1 m" in placeDetailsSummaryText("P1", false, false, isMotorhomePlace = false, osm = carPark)!!)
        // A plain car park's barrier is a line on its page, not a motorhome line on its search row.
        val plain = OsmDetails.from(mapOf("amenity" to "parking", "fee" to "yes", "maxheight" to "2.0"))!!
        assertEquals(false, plain.hasMotorhomeFacts)
        assertTrue(plain.hasDetailRows)
        assertNull(placeDetailsSummaryText("Q-Park", false, false, isMotorhomePlace = false, osm = plain))
        // Asked from Overpass and kept in offline areas with the other details.
        assertTrue("maxheight" in OsmDetails.KEYS)
        assertTrue("maxheight" in extraDetailKeysFor(OVERNIGHT_CATEGORY))
    }

    @Test
    fun anOvernightSearchHidesSitesLowerOrShorterThanTheVehicleAndKeepsThoseThatSayNothing() {
        // Tokyo: a multi-storey car park with a 2.1 m barrier, an open car park that says nothing,
        // a motorhome site that takes 3.8 m but only 6 m long.
        val tokyo =
            SearchArea(
                GeoPoint(35.681, 139.767),
                zoom = 13.0,
                halfDiagonalMeters = 3_000.0,
                view = GeoBox(139.74, 35.66, 139.79, 35.70),
            )

        fun site(
            id: Long,
            name: String,
            facts: Map<String, String>,
        ) = OfflinePlace(
            name = name,
            osm = OsmId(OsmType.Way, id),
            key = facts.keys.first(),
            value = facts.values.first(),
            category = if (facts["amenity"] == "parking") "Parking" else "Caravan site",
            point = GeoPoint(35.681 + id * 0.001, 139.767),
            facts = facts,
        )
        val lowCarPark = site(1, "丸の内駐車場", mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.1"))
        val openCarPark = site(2, "八重洲駐車場", mapOf("amenity" to "parking", "motorhome" to "yes"))
        val shortSite = site(3, "RVパーク東京", mapOf("tourism" to "caravan_site", "maxheight" to "3.8", "maxlength" to "6"))

        fun rank(
            length: Double?,
            height: Double?,
        ) = SearchRanking.rankWithMeta(
            query = "overnight",
            area = tokyo,
            photon = emptyList(),
            pinakes = emptyList(),
            category = OVERNIGHT_CATEGORY,
            overpass = listOf(lowCarPark, openCarPark, shortSite),
            vehicleLengthMeters = length,
            vehicleHeightMeters = height,
        )

        val byHeight = rank(length = null, height = 3.0)
        assertEquals(setOf("八重洲駐車場", "RVパーク東京"), byHeight.results.map { it.place.title }.toSet())
        assertEquals(1, byHeight.hiddenTooShortCount)
        assertEquals(setOf(OsmId(OsmType.Way, 1)), byHeight.hiddenTooShortOsmIds)

        val both = rank(length = 7.0, height = 3.0)
        assertEquals(listOf("八重洲駐車場"), both.results.map { it.place.title })
        assertEquals(2, both.hiddenTooShortCount)

        // A barrier exactly the vehicle's height lets it in; no height set hides nothing by height.
        assertEquals(3, rank(length = null, height = 2.1).results.size)
        assertEquals(3, rank(length = null, height = null).results.size)
        assertEquals(3, rank(length = null, height = Double.NaN).results.size)
    }

    @Test
    fun aSizeIsSetOnlyWithALengthOrHeightAboveZero() {
        assertNull(VehicleSize.of(null, null))
        assertNull(VehicleSize.of(0.0, Double.POSITIVE_INFINITY))
        assertEquals(VehicleSize(null, 3.1), VehicleSize.of(-1.0, 3.1))
        assertEquals(VehicleSize(7.2, null), VehicleSize.of(7.2, null))
    }

    @Test
    fun aSearchThatIsNoOvernightSearchHidesNothingByHeight() {
        // Sydney: car parks searched as car parks keep their barrier, whatever the vehicle.
        val sydney =
            SearchArea(
                GeoPoint(-33.868, 151.209),
                zoom = 14.0,
                halfDiagonalMeters = 2_000.0,
                view = GeoBox(151.19, -33.88, 151.23, -33.85),
            )
        val carPark =
            OfflinePlace(
                name = "Wilson Parking Kent Street",
                osm = OsmId(OsmType.Way, 11),
                key = "amenity",
                value = "parking",
                category = "Parking",
                point = GeoPoint(-33.868, 151.205),
                facts = mapOf("amenity" to "parking", "maxheight" to "2.0"),
            )
        val ranked =
            SearchRanking.rankWithMeta(
                query = "parking",
                area = sydney,
                photon = emptyList(),
                pinakes = emptyList(),
                category = searchCategoryOf("parking"),
                overpass = listOf(carPark),
                vehicleHeightMeters = 3.0,
            )
        assertEquals(listOf("Wilson Parking Kent Street"), ranked.results.map { it.place.title })
        assertEquals(0, ranked.hiddenTooShortCount)
    }
}
