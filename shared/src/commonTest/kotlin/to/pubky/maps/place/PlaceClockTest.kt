package to.pubky.maps.place

import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import to.pubky.maps.config.readBundledAssetText
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A place's opening hours are judged at the place's own time worldwide, not the phone's. */
class PlaceClockTest {
    private val zurich = TimeZone.of("Europe/Zurich")
    private val newYork = TimeZone.of("America/New_York")

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    @Test
    fun citySetAndWorldwidePlacesResolveToRealTimeZones() =
        runTest {
            PlaceTimeZones.ensureLoaded()
            val expected =
                mapOf(
                    "Lucerne" to "Europe/Zurich",
                    "Berlin" to "Europe/Berlin",
                    "London" to "Europe/London",
                    "New York" to "America/New_York",
                    "São Paulo" to "America/Sao_Paulo",
                    "Nairobi" to "Africa/Nairobi",
                    "Dubai" to "Asia/Dubai",
                    "Bangkok" to "Asia/Bangkok",
                    "Tokyo" to "Asia/Tokyo",
                    "Sydney" to "Australia/Sydney",
                    // European places outside the old Central Europe boxes:
                    "Copenhagen" to "Europe/Copenhagen",
                    "Stockholm" to "Europe/Stockholm",
                    "A Coruña" to "Europe/Madrid",
                    "Belgrade" to "Europe/Belgrade",
                    "Lisbon" to "Europe/Lisbon",
                    "Vila Real de Santo António" to "Europe/Lisbon",
                    "Ayamonte" to "Europe/Madrid",
                    "Las Palmas (Canaries)" to "Atlantic/Canary",
                    "Ponta Delgada (Azores)" to "Atlantic/Azores",
                    "Kaliningrad" to "Europe/Kaliningrad",
                    "Helsinki" to "Europe/Helsinki",
                    "Dublin" to "Europe/Dublin",
                    // Enclaves, microstates, split zones and islands:
                    "Vatican" to "Europe/Vatican",
                    "Monaco-Ville" to "Europe/Monaco",
                    "Monte Carlo" to "Europe/Monaco",
                    "San Marino" to "Europe/San_Marino",
                    "Campione d'Italia" to "Europe/Rome",
                    "Baarle-Hertog" to "Europe/Brussels",
                    "Büsingen" to "Europe/Busingen",
                    "Vaduz" to "Europe/Vaduz",
                    "Gibraltar" to "Europe/Gibraltar",
                    "Phoenix (no DST)" to "America/Phoenix",
                    "Window Rock (Navajo DST)" to "America/Denver",
                    "Tijuana" to "America/Tijuana",
                    "San Diego" to "America/Los_Angeles",
                    "El Paso" to "America/Denver",
                    "Singapore" to "Asia/Singapore",
                    "Hong Kong" to "Asia/Hong_Kong",
                    "Macau" to "Asia/Macau",
                    "Western Macau" to "Asia/Macau",
                    "Kathmandu" to "Asia/Kathmandu",
                    "Kolkata" to "Asia/Kolkata",
                    "Chatham Islands" to "Pacific/Chatham",
                    "Lord Howe Island" to "Australia/Lord_Howe",
                    // Coastal points slightly over water:
                    "Sydney Opera House" to "Australia/Sydney",
                    "Liberty Island" to "America/New_York",
                )
            val points =
                mapOf(
                    "Lucerne" to GeoPoint(47.0502, 8.3093),
                    "Berlin" to GeoPoint(52.5200, 13.4050),
                    "London" to GeoPoint(51.5072, -0.1276),
                    "New York" to GeoPoint(40.7128, -74.0060),
                    "São Paulo" to GeoPoint(-23.5505, -46.6333),
                    "Nairobi" to GeoPoint(-1.2921, 36.8219),
                    "Dubai" to GeoPoint(25.2048, 55.2708),
                    "Bangkok" to GeoPoint(13.7563, 100.5018),
                    "Tokyo" to GeoPoint(35.6762, 139.6503),
                    "Sydney" to GeoPoint(-33.8688, 151.2093),
                    "Copenhagen" to GeoPoint(55.6761, 12.5683),
                    "Stockholm" to GeoPoint(59.3293, 18.0686),
                    "A Coruña" to GeoPoint(43.3623, -8.4115),
                    "Belgrade" to GeoPoint(44.7866, 20.4489),
                    "Lisbon" to GeoPoint(38.7223, -9.1393),
                    "Vila Real de Santo António" to GeoPoint(37.1950, -7.4170),
                    "Ayamonte" to GeoPoint(37.2130, -7.4050),
                    "Las Palmas (Canaries)" to GeoPoint(28.1235, -15.4363),
                    "Ponta Delgada (Azores)" to GeoPoint(37.7412, -25.6756),
                    "Kaliningrad" to GeoPoint(54.7104, 20.4522),
                    "Helsinki" to GeoPoint(60.1699, 24.9384),
                    "Dublin" to GeoPoint(53.3498, -6.2603),
                    "Vatican" to GeoPoint(41.9029, 12.4534),
                    "Monaco-Ville" to GeoPoint(43.7311, 7.4239),
                    "Monte Carlo" to GeoPoint(43.7401, 7.4272),
                    "San Marino" to GeoPoint(43.9424, 12.4578),
                    "Campione d'Italia" to GeoPoint(45.9675, 8.9708),
                    "Baarle-Hertog" to GeoPoint(51.4383, 4.9317),
                    "Büsingen" to GeoPoint(47.6969, 8.6908),
                    "Vaduz" to GeoPoint(47.1410, 9.5209),
                    "Gibraltar" to GeoPoint(36.1408, -5.3536),
                    "Phoenix (no DST)" to GeoPoint(33.4484, -112.0740),
                    "Window Rock (Navajo DST)" to GeoPoint(35.6806, -109.0512),
                    "Tijuana" to GeoPoint(32.5149, -117.0382),
                    "San Diego" to GeoPoint(32.7157, -117.1611),
                    "El Paso" to GeoPoint(31.7619, -106.4850),
                    "Singapore" to GeoPoint(1.3521, 103.8198),
                    "Hong Kong" to GeoPoint(22.3193, 114.1694),
                    "Macau" to GeoPoint(22.1987, 113.5439),
                    "Western Macau" to GeoPoint(22.198, 113.535),
                    "Kathmandu" to GeoPoint(27.7172, 85.3240),
                    "Kolkata" to GeoPoint(22.5726, 88.3639),
                    "Chatham Islands" to GeoPoint(-43.95, -176.55),
                    "Lord Howe Island" to GeoPoint(-31.5553, 159.0821),
                    "Sydney Opera House" to GeoPoint(-33.8568, 151.2153),
                    "Liberty Island" to GeoPoint(40.6892, -74.0445),
                )
            for ((name, point) in points) {
                val want = expected.getValue(name)
                assertEquals(TimeZone.of(want), placeTimeZone(point), name)
            }
        }

    @Test
    fun openOceanFallsBackToNull() =
        runTest {
            PlaceTimeZones.ensureLoaded()
            assertNull(placeTimeZone(GeoPoint(30.0, -40.0)), "Mid-Atlantic Ocean")
            assertNull(placeTimeZone(GeoPoint(0.0, -150.0)), "Central Pacific Ocean")
            assertTrue(PlaceTimeZones.version.value >= 1)
        }

    @Test
    fun everyBundledZoneIdResolvesToAValidTimeZone() {
        val tsv = requireNotNull(readBundledAssetText("place/timezones.tsv.gz"))
        val zoneIds =
            tsv
                .lineSequence()
                .filter { it.startsWith("Z\t") }
                .map { it.substring(2).trim() }
                .toList()
        assertEquals(419, zoneIds.size)
        for (id in zoneIds) {
            assertNotNull(PlaceTimeZones.resolveTimeZone(id), "Unresolved zone: $id")
        }
    }

    @Test
    fun aPolygonOfAnUnknownZoneDoesNotPassToTheNextZone() {
        val zones =
            PlaceTimeZones.parse(
                "Z\tNowhere/Unknown\nP\t0,0,1,1\t0,0;1,0;1,1;0,1\n" +
                    "Z\tEurope/Zurich\nP\t8,47,9,48\t8,47;9,47;9,48;8,48\n",
            )
        assertEquals(listOf(zurich), zones.map { it.zone })
        assertEquals(
            8f,
            zones
                .single()
                .polygons
                .single()
                .west,
        )
    }

    @Test
    fun placesInXinjiangKeepBeijingTime() =
        runTest {
            PlaceTimeZones.ensureLoaded()
            val beijing = TimeZone.of("Asia/Shanghai")
            assertEquals(beijing, placeTimeZone(GeoPoint(39.4677, 75.9938)), "Kashgar")
            assertEquals(beijing, placeTimeZone(GeoPoint(43.8256, 87.6168)), "Urumqi")
        }

    @Test
    fun newYorkTokyoAndSydneyPlacesUseLocalTimeOnAPhoneSetToZurich() =
        runTest {
            PlaceTimeZones.ensureLoaded()
            // 15:00 in Zürich on a Wednesday in November (winter):
            // New York is 09:00 (-6 h), Tokyo is 23:00 (+8 h), Sydney is 01:00 next day (+10 h AEDT).
            val winterInstant = LocalDateTime(2026, 11, 25, 15, 0).toInstant(zurich)
            val winterClock = PlaceClock(winterInstant, zurich)
            val nyPoint = GeoPoint(40.7128, -74.0060)
            val tokyoPoint = GeoPoint(35.6762, 139.6503)
            val sydneyPoint = GeoPoint(-33.8688, 151.2093)
            assertEquals(LocalDateTime(2026, 11, 25, 9, 0), winterClock.at(nyPoint))
            assertEquals(LocalDateTime(2026, 11, 25, 23, 0), winterClock.at(tokyoPoint))
            assertEquals(LocalDateTime(2026, 11, 26, 1, 0), winterClock.at(sydneyPoint))

            // 15:00 in Zürich in July (northern summer, southern winter):
            // New York is 09:00 (both DST), Tokyo is 22:00 (+7 h, no DST), Sydney is 23:00 (+8 h AEST).
            val summerInstant = LocalDateTime(2026, 7, 1, 15, 0).toInstant(zurich)
            val summerClock = PlaceClock(summerInstant, zurich)
            assertEquals(LocalDateTime(2026, 7, 1, 9, 0), summerClock.at(nyPoint))
            assertEquals(LocalDateTime(2026, 7, 1, 22, 0), summerClock.at(tokyoPoint))
            assertEquals(LocalDateTime(2026, 7, 1, 23, 0), summerClock.at(sydneyPoint))

            // Phoenix does not observe DST while Navajo Nation (Window Rock) does:
            val phoenix = GeoPoint(33.4484, -112.0740)
            val windowRock = GeoPoint(35.6806, -109.0512)
            assertEquals(LocalDateTime(2026, 7, 1, 6, 0), summerClock.at(phoenix))
            assertEquals(LocalDateTime(2026, 7, 1, 7, 0), summerClock.at(windowRock))
        }

    @Test
    fun aZurichPlaceIsToldZurichTimeOnAPhoneSetToNewYork() =
        runTest {
            PlaceTimeZones.ensureLoaded()
            // 06:00 in New York is 12:00 in Zürich.
            val clock = PlaceClock(LocalDateTime(2026, 11, 25, 6, 0).toInstant(newYork), newYork)
            assertEquals(LocalDateTime(2026, 11, 25, 12, 0), clock.at(GeoPoint(47.3769, 8.5417)))
            val summer = PlaceClock(LocalDateTime(2026, 7, 1, 6, 0).toInstant(newYork), newYork)
            assertEquals(LocalDateTime(2026, 7, 1, 12, 0), summer.at(GeoPoint(47.3769, 8.5417)))
        }

    @Test
    fun preLoadFallbackCoversCentralEuropeAndLeavesOtherRegionsNull() {
        assertEquals(zurich, fallbackCentralEuropeTimeZone(GeoPoint(47.3769, 8.5417)))
        assertEquals(zurich, fallbackCentralEuropeTimeZone(GeoPoint(52.5200, 13.4050)))
        assertNull(fallbackCentralEuropeTimeZone(GeoPoint(51.5072, -0.1276)))
        assertNull(fallbackCentralEuropeTimeZone(GeoPoint(40.7128, -74.0060)))
    }

    @Test
    fun openOceanOrWithoutAPointFallsBackToThePhonesTime() =
        runTest {
            PlaceTimeZones.ensureLoaded()
            val clock = PlaceClock(LocalDateTime(2026, 11, 25, 6, 0).toInstant(newYork), newYork)
            assertEquals(LocalDateTime(2026, 11, 25, 6, 0), clock.at(GeoPoint(30.0, -40.0)))
            assertEquals(LocalDateTime(2026, 11, 25, 6, 0), clock.at(null))
        }

    @Test
    fun placePageNowUsesShownPointThenCardPointElsePhoneZone() =
        runTest {
            PlaceTimeZones.ensureLoaded()
            val nyPoint = GeoPoint(40.7128, -74.0060)
            val tokyoPoint = GeoPoint(35.6762, 139.6503)
            val londonPoint = GeoPoint(51.5072, -0.1276)
            val oceanPoint = GeoPoint(30.0, -40.0)
            // 15:00 in Zürich on 2026-11-25 is 09:00 in New York, 14:00 in London, 23:00 in Tokyo.
            val instant = LocalDateTime(2026, 11, 25, 15, 0).toInstant(zurich)
            val clock = PlaceClock(instant, zurich, zonesVersion = 1)
            val noPointPlace = PlaceRef("https://www.openstreetmap.org/node/1", "Place", null, null, PlaceSource.Map)
            val nyPlace = noPointPlace.copy(point = nyPoint)
            val londonPlace = noPointPlace.copy(point = londonPoint)
            val oceanPlace = noPointPlace.copy(point = oceanPoint)
            val viewPlace = nyPlace.copy(pointIsView = true)
            val searchPlace = nyPlace.copy(query = "coffee")
            val tokyoCard =
                PlaceCardInfo(
                    id = "c1",
                    uri = noPointPlace.uri,
                    name = "Tokyo Café",
                    type = "CafeOrCoffeeShop",
                    category = "amenity/cafe",
                    address = null,
                    lat = tokyoPoint.lat,
                    lon = tokyoPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = emptyMap(),
                )

            assertNotEquals(PlaceClock(instant, zurich, zonesVersion = 0), clock)

            assertNull(placePagePoint(null, null))
            assertEquals(tokyoPoint, placePagePoint(null, tokyoCard))
            assertEquals(nyPoint, placePagePoint(nyPlace, null))
            assertEquals(tokyoPoint, placePagePoint(noPointPlace, tokyoCard))
            assertEquals(londonPoint, placePagePoint(londonPlace, tokyoCard))
            // A map view or search centre is not a strict place point; a loaded card's point takes precedence.
            assertNull(placePagePoint(viewPlace, null))
            assertEquals(tokyoPoint, placePagePoint(viewPlace, tokyoCard))
            assertNull(placePagePoint(searchPlace, null))
            assertEquals(tokyoPoint, placePagePoint(searchPlace, tokyoCard))

            // Actions, distance and the clock use the view/search point first, then the card's once loaded.
            assertNull(placeActionPoint(null, null))
            assertEquals(tokyoPoint, placeActionPoint(null, tokyoCard))
            assertEquals(nyPoint, placeActionPoint(nyPlace, null))
            assertEquals(tokyoPoint, placeActionPoint(noPointPlace, tokyoCard))
            assertEquals(londonPoint, placeActionPoint(londonPlace, tokyoCard))
            assertEquals(nyPoint, placeActionPoint(viewPlace, null))
            assertEquals(tokyoPoint, placeActionPoint(viewPlace, tokyoCard))
            assertEquals(nyPoint, placeActionPoint(searchPlace, null))
            assertEquals(tokyoPoint, placeActionPoint(searchPlace, tokyoCard))

            assertEquals(LocalDateTime(2026, 11, 25, 15, 0), placePageNow(clock, null))
            assertEquals(LocalDateTime(2026, 11, 25, 15, 0), placePageNow(clock, noPointPlace, null))
            assertEquals(LocalDateTime(2026, 11, 25, 9, 0), placePageNow(clock, nyPlace, null))
            assertEquals(LocalDateTime(2026, 11, 25, 23, 0), placePageNow(clock, noPointPlace, tokyoCard))
            assertEquals(LocalDateTime(2026, 11, 25, 14, 0), placePageNow(clock, londonPlace, tokyoCard))
            // An opened place over open ocean stays in the phone's zone rather than borrowing the card's.
            assertEquals(LocalDateTime(2026, 11, 25, 15, 0), placePageNow(clock, oceanPlace, tokyoCard))
            // A map-view or search-centre link uses its own point first, then the card's once loaded.
            assertEquals(LocalDateTime(2026, 11, 25, 9, 0), placePageNow(clock, viewPlace, null))
            assertEquals(LocalDateTime(2026, 11, 25, 23, 0), placePageNow(clock, viewPlace, tokyoCard))
            assertEquals(LocalDateTime(2026, 11, 25, 9, 0), placePageNow(clock, searchPlace, null))
            assertEquals(LocalDateTime(2026, 11, 25, 23, 0), placePageNow(clock, searchPlace, tokyoCard))
        }
}
