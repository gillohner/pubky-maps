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
import kotlin.test.assertFalse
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

    private fun carParkAt(point: GeoPoint) =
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

    @Test
    fun bundledSwissCantonsResolveAll26CantonsAndRejectEnclavesAndForeignBorderTowns() =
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

            // Enclaves and foreign border towns must not snap to a neighbouring canton.
            assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(47.6970, 8.6905)), "Büsingen")
            assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(45.9685, 8.9715)), "Campione")
            assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(47.6633, 9.1753)), "Konstanz")
            assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(45.8081, 9.0852)), "Como")
            assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(47.1410, 9.5209)), "Vaduz")
            assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(52.52, 13.40)), "Berlin")
        }

    @Test
    fun bordersEnclavesAndLakeCantonBoundariesReturnNoSectionWhileInteriorCantonsResolve() =
        runTest {
            registerHostAssets()
            CountryLanguages.ensureLoaded()
            SwissCantons.ensureLoaded()

            // Enclaves, border towns, and cross-rule cantonal border on Lake Lucerne return null.
            assertNull(overnightSleepingRuleFor(carParkAt(GeoPoint(47.6970, 8.6905))), "Büsingen")
            assertNull(overnightSleepingRuleFor(carParkAt(GeoPoint(45.9685, 8.9715))), "Campione")
            assertNull(overnightSleepingRuleFor(carParkAt(GeoPoint(47.5840, 7.5900))), "Basel near Weil")
            assertNull(overnightSleepingRuleFor(carParkAt(GeoPoint(47.6633, 9.1753))), "Konstanz")
            assertNull(overnightSleepingRuleFor(carParkAt(GeoPoint(46.9700, 8.3150))), "Lake Lucerne OW/NW")

            // Interior points of five cantons resolve cleanly.
            val fiveCantons =
                listOf(
                    GeoPoint(47.0502, 8.3093) to "Canton Luzern, Switzerland",
                    GeoPoint(46.8211, 8.4013) to "Canton Obwalden, Switzerland",
                    GeoPoint(46.9480, 7.4474) to "Canton Bern, Switzerland",
                    GeoPoint(46.0037, 8.9511) to "Canton Ticino, Switzerland",
                    GeoPoint(47.3769, 8.5417) to "Canton Zürich, Switzerland",
                )
            for ((point, expectedLabel) in fiveCantons) {
                val rule = overnightSleepingRuleFor(carParkAt(point))
                assertNotNull(rule, "Expected rule at $point")
                assertEquals(expectedLabel, rule.regionLabel)
            }
        }

    @Test
    fun worldwideCarParksShowVerifiedCountriesAndNoSectionElsewhere() =
        runTest {
            registerHostAssets()
            CountryLanguages.ensureLoaded()
            SwissCantons.ensureLoaded()

            val berlin = overnightSleepingRuleFor(carParkAt(GeoPoint(52.5200, 13.4050)))
            assertEquals("Germany", berlin?.regionLabel)
            assertNotNull(berlin?.sourceUrl)

            val paris = overnightSleepingRuleFor(carParkAt(GeoPoint(48.8566, 2.3522)))
            assertEquals("France", paris?.regionLabel)
            assertNotNull(paris?.sourceUrl)

            val rome = overnightSleepingRuleFor(carParkAt(GeoPoint(41.9028, 12.4964)))
            assertEquals("Italy", rome?.regionLabel)
            assertNotNull(rome?.sourceUrl)

            val tokyo = overnightSleepingRuleFor(carParkAt(GeoPoint(35.6762, 139.6503)))
            assertEquals("Japan", tokyo?.regionLabel)
            assertNotNull(tokyo?.sourceUrl)

            for (point in listOf(
                GeoPoint(51.5074, -0.1278), // London (uncovered)
                GeoPoint(40.7128, -74.0060), // New York (uncovered)
                GeoPoint(-33.8688, 151.2093), // Sydney (uncovered)
                GeoPoint(-1.2921, 36.8219), // Nairobi (uncovered)
                GeoPoint(-23.5505, -46.6333), // São Paulo (uncovered)
                GeoPoint(25.2048, 55.2708), // Dubai (uncovered)
                GeoPoint(13.7563, 100.5018), // Bangkok (uncovered)
            )) {
                assertNull(overnightSleepingRuleFor(carParkAt(point)), "Expected no section at $point")
            }
        }

    @Test
    fun damagedCantonAssetIsNotMarkedAsLoaded() =
        runTest {
            try {
                SwissCantons.clearLoadedForTest()
                registerBundledAssets { path ->
                    if (path == "place/ch-cantons.tsv.gz") {
                        "C\tZH\nP\t8.5,47.3,8.6,47.4\t8.5,47.3;8.6,47.3;8.6,47.4;8.5,47.4\n".encodeToByteArray()
                    } else {
                        null
                    }
                }
                SwissCantons.ensureLoaded()
                assertFalse(SwissCantons.isLoaded)
                assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(47.35, 8.55)))
            } finally {
                SwissCantons.clearLoadedForTest()
                registerHostAssets()
            }
        }
}
