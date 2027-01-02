@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.place

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.config.registerBundledAssets
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.search.CountryLanguages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SwissCantonsAssetTest {
    private fun registerHostAssets() {
        registerBundledAssets { path ->
            val file =
                listOf(
                    "../androidApp/src/main/assets/$path".toPath(),
                    "androidApp/src/main/assets/$path".toPath(),
                    "src/main/assets/$path".toPath(),
                ).firstOrNull { FileSystem.SYSTEM.exists(it) } ?: return@registerBundledAssets null
            FileSystem.SYSTEM.read(file) { readByteArray() }
        }
    }

    @Test
    fun bundledSwissCantonsResolveAll26CantonsAndEngelbergExclave() =
        runTest {
            registerHostAssets()
            SwissCantons.clearLoadedForTest()
            SwissCantons.ensureLoaded()
            assertTrue(SwissCantons.isLoaded)

            val cases =
                listOf(
                    "LU" to GeoPoint(47.0502, 8.3093),
                    "OW" to GeoPoint(46.8211, 8.4013),
                    "ZH" to GeoPoint(47.3769, 8.5417),
                    "BE" to GeoPoint(46.9480, 7.4474),
                    "BS" to GeoPoint(47.5596, 7.5886),
                    "BL" to GeoPoint(47.4847, 7.7352),
                    "GE" to GeoPoint(46.2044, 6.1432),
                    "TI" to GeoPoint(46.0037, 8.9511),
                    "VS" to GeoPoint(46.2331, 7.3606),
                    "GR" to GeoPoint(46.8508, 9.5320),
                    "AG" to GeoPoint(47.3925, 8.0442),
                    "SG" to GeoPoint(47.4245, 9.3767),
                    "SZ" to GeoPoint(47.0207, 8.6530),
                    "NW" to GeoPoint(46.9572, 8.3661),
                    "UR" to GeoPoint(46.8804, 8.6444),
                    "ZG" to GeoPoint(47.1724, 8.5174),
                    "FR" to GeoPoint(46.8065, 7.1620),
                    "SO" to GeoPoint(47.2088, 7.5323),
                    "SH" to GeoPoint(47.6959, 8.6380),
                    "TG" to GeoPoint(47.5577, 8.8989),
                    "GL" to GeoPoint(47.0411, 9.0679),
                    "AR" to GeoPoint(47.3860, 9.2792),
                    "AI" to GeoPoint(47.3308, 9.4090),
                    "NE" to GeoPoint(46.9900, 6.9293),
                    "VD" to GeoPoint(46.5197, 6.6323),
                    "JU" to GeoPoint(47.3647, 7.3452),
                )
            for ((expected, point) in cases) {
                assertEquals(expected, SwissCantons.cantonCodeIfLoaded(point), "Point $point")
            }
            assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(52.52, 13.40)))
        }

    @Test
    fun worldwideCarParksResolveCoveredRulesAndPlainGlobalFallbackFromBundledPolygons() =
        runTest {
            registerHostAssets()
            CountryLanguages.ensureLoaded()
            SwissCantons.ensureLoaded()

            fun carParkAt(point: GeoPoint) =
                PlacePageState(
                    place =
                        PlaceRef(
                            uri = "https://www.openstreetmap.org/way/100",
                            name = "Car Park",
                            point = point,
                            osm = OsmId(OsmType.Way, 100),
                            source = PlaceSource.Map,
                            category = "Parking",
                            facts = mapOf("amenity" to "parking"),
                        ),
                )

            val luzern = overnightSleepingRuleFor(carParkAt(GeoPoint(47.0502, 8.3093)))
            assertNotNull(luzern)
            assertEquals("Canton Luzern, Switzerland", luzern.regionLabel)
            assertNotNull(luzern.source)
            assertNotNull(luzern.checkedDate)

            val berlin = overnightSleepingRuleFor(carParkAt(GeoPoint(52.5200, 13.4050)))
            assertEquals("Germany", berlin?.regionLabel)

            val london = overnightSleepingRuleFor(carParkAt(GeoPoint(51.5074, -0.1278)))
            assertEquals("United Kingdom", london?.regionLabel)

            val newYork = overnightSleepingRuleFor(carParkAt(GeoPoint(40.7128, -74.0060)))
            assertEquals("United States", newYork?.regionLabel)

            val tokyo = overnightSleepingRuleFor(carParkAt(GeoPoint(35.6762, 139.6503)))
            assertEquals("Japan", tokyo?.regionLabel)

            val sydney = overnightSleepingRuleFor(carParkAt(GeoPoint(-33.8688, 151.2093)))
            assertEquals("Australia", sydney?.regionLabel)

            for (point in listOf(
                GeoPoint(-1.2921, 36.8219), // Nairobi
                GeoPoint(-23.5505, -46.6333), // São Paulo
                GeoPoint(25.2048, 55.2708), // Dubai
                GeoPoint(13.7563, 100.5018), // Bangkok
            )) {
                val fallback = overnightSleepingRuleFor(carParkAt(point))
                assertNotNull(fallback)
                assertNull(fallback.regionLabel)
                assertNull(fallback.source)
                assertNull(fallback.checkedDate)
                assertTrue("signs" in fallback.summary.lowercase())
            }
        }
}
