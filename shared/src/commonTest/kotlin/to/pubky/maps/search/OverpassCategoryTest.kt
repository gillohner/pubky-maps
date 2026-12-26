package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OverpassCellAnswer
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class OverpassCategoryTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private val defaultServers =
        listOf(
            "https://ovp.dresel.systems/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
        )

    @Test
    fun continentRoutingSelectsMatchingDreselEndpointAndDefersOutsideContinents() {
        val berlinBox = overpassCategoryBox(SearchArea(GeoPoint(52.52, 13.405), zoom = 14.0, halfDiagonalMeters = 1_500.0))
        assertEquals(defaultServers, ServerDefaults.overpassServersForBox(defaultServers, berlinBox))

        val expectedByCity =
            listOf(
                GeoPoint(47.05, 8.31) to "https://ovp.dresel.systems/api/interpreter",
                GeoPoint(51.5072, -0.1276) to "https://ovp.dresel.systems/api/interpreter",
                GeoPoint(40.7128, -74.0060) to "https://ovp.dresel.systems/api-na/interpreter",
                GeoPoint(19.4326, -99.1332) to "https://ovp.dresel.systems/api-na/interpreter",
                GeoPoint(9.9281, -84.0907) to "https://ovp.dresel.systems/api-ca/interpreter",
                GeoPoint(-23.5505, -46.6333) to "https://ovp.dresel.systems/api-sa/interpreter",
                GeoPoint(-1.2864, 36.8172) to "https://ovp.dresel.systems/api-af/interpreter",
                GeoPoint(25.2048, 55.2708) to "https://ovp.dresel.systems/api-as/interpreter",
                GeoPoint(13.7563, 100.5018) to "https://ovp.dresel.systems/api-as/interpreter",
                GeoPoint(35.6762, 139.6503) to "https://ovp.dresel.systems/api-as/interpreter",
                GeoPoint(-33.8688, 151.2093) to "https://ovp.dresel.systems/api-oc/interpreter",
            )
        for ((centre, expectedFirst) in expectedByCity) {
            val box = overpassCategoryBox(SearchArea(centre, zoom = 14.0, halfDiagonalMeters = 1_500.0))
            val ordered = ServerDefaults.overpassServersForBox(defaultServers, box)
            assertEquals(expectedFirst, ordered.first(), centre.toString())
            assertTrue("https://overpass-api.de/api/interpreter" in ordered, centre.toString())
        }

        // Outside every Geofabrik continent extract (for example Antarctica), Europe-only dresel is deferred.
        val antarcticaBox = overpassCategoryBox(SearchArea(GeoPoint(-77.85, 166.67), zoom = 14.0, halfDiagonalMeters = 1_500.0))
        val antarcticaOrdered = ServerDefaults.overpassServersForBox(defaultServers, antarcticaBox)
        assertEquals("https://overpass-api.de/api/interpreter", antarcticaOrdered.first())
        assertEquals("https://ovp.dresel.systems/api/interpreter", antarcticaOrdered.last())

        // User reordering is respected: a server placed before dresel stays first.
        val reordered =
            listOf(
                "https://overpass-api.de/api/interpreter",
                "https://ovp.dresel.systems/api/interpreter",
            )
        val tokyoBox = overpassCategoryBox(SearchArea(GeoPoint(35.6762, 139.6503), zoom = 14.0, halfDiagonalMeters = 1_500.0))
        assertEquals(
            listOf("https://overpass-api.de/api/interpreter", "https://ovp.dresel.systems/api-as/interpreter"),
            ServerDefaults.overpassServersForBox(reordered, tokyoBox),
        )
    }

    @Test
    fun queryFiltersNameOnlyForNamedCategoriesAndAllowsUnnamedForUtilityKinds() {
        val berlin = GeoPoint(52.52, 13.405)
        val box = GeoBox(13.38, 52.50, 13.43, 52.54)
        val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))
        val pharmacyQuery = overpassCategoryQuery(pharmacy, box, berlin)
        assertTrue("""nwr["amenity"="pharmacy"][name](around:300,52.52,13.405);out center qt 200;""" in pharmacyQuery, pharmacyQuery)
        assertTrue("""nwr["amenity"="pharmacy"][name](around:1000,52.52,13.405);out center qt 200;""" in pharmacyQuery, pharmacyQuery)
        assertTrue("""nwr["amenity"="pharmacy"][name];out center qt 200;""" in pharmacyQuery, pharmacyQuery)

        val bars = assertNotNull(searchCategoryOf("bars"))
        val barsQuery = overpassCategoryQuery(bars, box, berlin)
        assertTrue("""nwr["amenity"="bar"][name](around:300,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)
        assertTrue("""nwr["amenity"="pub"][name](around:300,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)
        assertTrue("""nwr["amenity"="pub"][name](around:1000,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)

        val atm = assertNotNull(searchCategoryOf("ATM"))
        val atmQuery = overpassCategoryQuery(atm, box, berlin)
        assertTrue("""nwr["amenity"="atm"](around:300,52.52,13.405);out center qt 200;""" in atmQuery, atmQuery)
        assertTrue("[name]" !in atmQuery, atmQuery)
    }

    @Test
    fun parsesPharmaciesAndUnnamedAtmsWithBrandAddressAndHours() {
        val berlin = GeoPoint(52.5200, 13.4050)
        val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))
        val pharmacyBody =
            listOf(
                "node\t101\t52.5205\t13.4060\tLöwen Apotheke\t\t\tTorstraße\t99\t10119\tBerlin\tMo-Fr 08:00-19:00\tpharmacy",
                "probe\t\t\t\t42\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val pharmacyAnswer = assertNotNull(parseOverpassCategory(pharmacyBody, pharmacy, berlin))
        assertTrue(pharmacyAnswer.mapped)
        val p = pharmacyAnswer.places.single()
        assertEquals("Löwen Apotheke", p.name)
        assertEquals(OsmId(OsmType.Node, 101), p.osm)
        assertEquals("Torstraße 99, 10119 Berlin", p.address)
        assertEquals("Mo-Fr 08:00-19:00", p.openingHours)
        assertEquals("Pharmacy", p.category)

        val tokyo = GeoPoint(35.6762, 139.6503)
        val atm = assertNotNull(searchCategoryOf("ATM"))
        val atmBody =
            listOf(
                "node\t201\t35.6765\t139.6505\t\tSeven Bank\t\t\t\t\t\t\tatm",
                "node\t202\t35.6766\t139.6506\t\t\t\t\t\t\t\t24/7\tatm",
                "probe\t\t\t\t12\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val atmAnswer = assertNotNull(parseOverpassCategory(atmBody, atm, tokyo))
        assertEquals(listOf("Seven Bank", "ATM"), atmAnswer.places.map { it.name })
        assertEquals("24/7", atmAnswer.places[1].openingHours)

        // Incomplete response (truncated before "end") is rejected.
        assertNull(parseOverpassCategory("node\t101\t52.5205\t13.4060\tX\t\t\t\t\t\t\t\tpharmacy", pharmacy, berlin))
        // Empty response in an unmapped Europe area lets fetchOverpassCell hand over to the next server.
        val unmapped =
            assertNotNull(
                parseOverpassCategory("probe\t\t\t\t0\t\t\t\t\t\t\t\t\nend\t\t\t\t\t\t\t\t\t\t\t\t", pharmacy, berlin),
            )
        assertEquals(OverpassCellAnswer(emptyList(), mapped = false), unmapped)

        // Secondary preset tag (shop=chemist on "chemist" = [amenity=pharmacy, shop=chemist]) keeps its matched key/value.
        val chemist = assertNotNull(searchCategoryOf("chemist", listOf("en-GB", "en")))
        val chemistBody =
            listOf(
                "node\t301\t51.5080\t-0.1280\tBoots\t\t\t\t\t\t\t\t\tchemist",
                "probe\t\t\t\t10\t\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val chemistParsed = assertNotNull(parseOverpassCategory(chemistBody, chemist, GeoPoint(51.5072, -0.1276)))
        val boots = chemistParsed.places.single()
        assertEquals("shop", boots.key)
        assertEquals("chemist", boots.value)
    }

    @Test
    fun deduplicatesRepeatedElementsSortsNearestFirstAndCapsAt200() {
        val paris = GeoPoint(48.8566, 2.3522)
        val restaurant = assertNotNull(searchCategoryOf("restaurant"))
        val rows = ArrayList<String>()
        // Put 210 far rows first (1.5 km .. 3 km away), then duplicate IDs, then 2 close rows last.
        for (i in 1..210) {
            val lat = paris.lat + 0.015 + i * 0.0001
            rows += "node\t$i\t$lat\t${paris.lon}\tFar $i\t\t\t\t\t\t\t\trestaurant"
        }
        rows += "node\t900\t${paris.lat + 0.0040}\t${paris.lon}\tMid Bistro\t\t\t\t\t\t\t\trestaurant"
        rows += "node\t901\t${paris.lat + 0.0005}\t${paris.lon}\tNearest Café\t\t\t\t\t\t\t\trestaurant"
        // Repeated element across rings must not duplicate or overtake nearer ones.
        rows += "node\t901\t${paris.lat + 0.0005}\t${paris.lon}\tNearest Café\t\t\t\t\t\t\t\trestaurant"
        rows += "node\t1\t${paris.lat + 0.0151}\t${paris.lon}\tFar 1\t\t\t\t\t\t\t\trestaurant"
        rows += "probe\t\t\t\t50\t\t\t\t\t\t\t\t"
        rows += "end\t\t\t\t\t\t\t\t\t\t\t\t"

        val parsed = assertNotNull(parseOverpassCategory(rows.joinToString("\n"), restaurant, paris))
        assertEquals(OverpassCategorySearch.MAX_PLACES, parsed.places.size)
        assertEquals("Nearest Café", parsed.places[0].name)
        assertEquals("Mid Bistro", parsed.places[1].name)
        assertEquals("Far 1", parsed.places[2].name)
        assertEquals(1, parsed.places.count { it.osm == OsmId(OsmType.Node, 901) })
        assertEquals(1, parsed.places.count { it.osm == OsmId(OsmType.Node, 1) })
    }

    @Test
    fun searchCachesResultsPerBoxAndTagsForOneHour() =
        runTest {
            var hits = 0
            val body =
                "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy\n" +
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t\n" +
                    "end\t\t\t\t\t\t\t\t\t\t\t\t"
            val engine =
                MockEngine {
                    hits++
                    respond(
                        content = body,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            var now = Instant.fromEpochSeconds(1_700_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val search =
                OverpassCategorySearch(HttpClient(engine), ServerFallback(clock, backOffOnFailure = true), { defaultServers }, clock)
            val tokyo = SearchArea(GeoPoint(35.6762, 139.6503), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))

            val first = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            now += 45.minutes
            val second = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(1, hits)
            assertEquals(first.value, second.value)
            assertEquals("テスト薬局", first.value.single().name)

            now += 20.minutes
            search.search(pharmacy, tokyo)
            assertEquals(2, hits)
        }

    @Test
    fun queryPlacesProbeFirstGroupsTagsByRingAndMarksEachInnerRing() {
        val berlin = GeoPoint(52.52, 13.405)
        val box = GeoBox(13.38, 52.50, 13.43, 52.54)
        val bars = assertNotNull(searchCategoryOf("bars"))
        val query = overpassCategoryQuery(bars, box, berlin)

        val probeIdx = query.indexOf("make probe name=count(ways);out;")
        val bar300Idx = query.indexOf("""nwr["amenity"="bar"][name](around:300,52.52,13.405);out center qt 200;""")
        val pub300Idx = query.indexOf("""nwr["amenity"="pub"][name](around:300,52.52,13.405);out center qt 200;""")
        val ring1Idx = query.indexOf("make ring;out;")
        val bar1000Idx = query.indexOf("""nwr["amenity"="bar"][name](around:1000,52.52,13.405);out center qt 200;""")
        val pub1000Idx = query.indexOf("""nwr["amenity"="pub"][name](around:1000,52.52,13.405);out center qt 200;""")
        val ring2Idx = query.indexOf("make ring;out;", ring1Idx + 1)
        val barBoxIdx = query.indexOf("""nwr["amenity"="bar"][name];out center qt 200;""")
        val pubBoxIdx = query.indexOf("""nwr["amenity"="pub"][name];out center qt 200;""")
        val endIdx = query.indexOf("make end;out;")

        assertTrue(probeIdx in 0 until bar300Idx, query)
        assertTrue(bar300Idx < ring1Idx && pub300Idx in 0 until ring1Idx, query)
        assertTrue(ring1Idx < bar1000Idx && pub1000Idx in (ring1Idx + 1) until ring2Idx, query)
        assertTrue(ring2Idx < barBoxIdx && pubBoxIdx in (ring2Idx + 1) until endIdx, query)
    }

    @Test
    fun keepsCompletedInnerRingsWhenCutOffBeforeEndAndDiscardsUnfinishedTail() {
        val paris = GeoPoint(48.8566, 2.3522)
        val restaurant = assertNotNull(searchCategoryOf("restaurant"))
        val cutBody =
            listOf(
                "probe\t\t\t\t120\t\t\t\t\t\t\t\t",
                "node\t901\t48.8570\t2.3524\tBistro Ring 1\t\t\t\t\t\t\t\trestaurant",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                "node\t902\t48.8620\t2.3530\tBrasserie Ring 2\t\t\t\t\t\t\t\trestaurant",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                // Ring 3 started emitting and was cut off mid-line before "end".
                "node\t903\t48.8800\t2.3600\tFar Unfinished\t\t\t\t\t\t\t\trestaurant",
                "node\t904\t48.88",
            ).joinToString("\n")

        val parsed = assertNotNull(parseOverpassCategory(cutBody, restaurant, paris))
        assertTrue(parsed.mapped)
        assertEquals(listOf("Bistro Ring 1", "Brasserie Ring 2"), parsed.places.map { it.name })

        // Cut off during the first ring (before any "ring" marker) must be rejected so fallback can try another server.
        val cutInFirstRing =
            listOf(
                "probe\t\t\t\t120\t\t\t\t\t\t\t\t",
                "node\t901\t48.8570\t2.3524\tBistro Ring 1\t\t\t\t\t\t\t\trestaurant",
            ).joinToString("\n")
        assertNull(parseOverpassCategory(cutInFirstRing, restaurant, paris))

        // Cut off after empty inner rings (no places yet) must also fall back rather than return an empty answer.
        val cutWithEmptyInnerRings =
            listOf(
                "probe\t\t\t\t120\t\t\t\t\t\t\t\t",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                "node\t903\t48.8800\t2.3600\tFar Unfinished\t\t\t\t\t\t\t\trestaurant",
            ).joinToString("\n")
        assertNull(parseOverpassCategory(cutWithEmptyInnerRings, restaurant, paris))

        // Multi-tag category deduplicates within a ring and across rings, and discards an unfinished outer ring.
        val bars = assertNotNull(searchCategoryOf("bars"))
        val multiTagCut =
            listOf(
                "probe\t\t\t\t120\t\t\t\t\t\t\t\t",
                "node\t10\t48.8567\t2.3523\tBar One\t\t\t\t\t\t\t\tbar",
                "node\t10\t48.8567\t2.3523\tBar One\t\t\t\t\t\t\t\tpub",
                "node\t11\t48.8569\t2.3525\tPub One\t\t\t\t\t\t\t\tpub",
                "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                // Ring 2 repeated node/11 and cut off after bar before pub and "ring".
                "node\t11\t48.8569\t2.3525\tPub One\t\t\t\t\t\t\t\tbar",
                "node\t12\t48.8620\t2.3530\tUnfinished Ring 2 Bar\t\t\t\t\t\t\t\tbar",
            ).joinToString("\n")
        val barsParsed = assertNotNull(parseOverpassCategory(multiTagCut, bars, paris))
        assertEquals(listOf("Bar One", "Pub One"), barsParsed.places.map { it.name })
    }

    @Test
    fun cutOffPartialAnswerIsReturnedWithoutCachingAndCutFirstRingFallsBack() =
        runTest {
            val cutPartialBody =
                listOf(
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t",
                    "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy",
                    "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                    "node\t556\t35.6800\t139.6550\tUnfinished Ring 2\t\t\t\t\t\t\t\tpharmacy",
                ).joinToString("\n")
            val fullBody =
                listOf(
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t",
                    "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy",
                    "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                    "ring\t\t\t\t\t\t\t\t\t\t\t\t",
                    "node\t557\t35.6900\t139.6600\t駅薬局\t\t\t\t\t\t\t\tpharmacy",
                    "end\t\t\t\t\t\t\t\t\t\t\t\t",
                ).joinToString("\n")
            var hits = 0
            val engine =
                MockEngine {
                    hits++
                    respond(
                        content = if (hits == 1) cutPartialBody else fullBody,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val now = Instant.fromEpochSeconds(1_700_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val search = OverpassCategorySearch(HttpClient(engine), ServerFallback(clock), { defaultServers }, clock)
            val tokyo = SearchArea(GeoPoint(35.6762, 139.6503), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))

            val partial = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(listOf("テスト薬局"), partial.value.map { it.name })
            assertEquals(1, hits)

            // Partial answer was not cached, so the next search queries Overpass again and caches the complete answer.
            val full = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(listOf("テスト薬局", "駅薬局"), full.value.map { it.name })
            assertEquals(2, hits)

            val cached = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(full.value, cached.value)
            assertEquals(2, hits)

            // Cut off before any completed ring falls back to the next server.
            var fallbackHits = 0
            val cutFirstRing =
                listOf(
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t",
                    "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy",
                ).joinToString("\n")
            val fallbackEngine =
                MockEngine {
                    fallbackHits++
                    respond(
                        content = if (fallbackHits == 1) cutFirstRing else fullBody,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val fallbackSearch =
                OverpassCategorySearch(HttpClient(fallbackEngine), ServerFallback(clock), { defaultServers }, clock)
            val recovered =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    fallbackSearch.search(pharmacy, tokyo),
                )
            assertEquals(listOf("テスト薬局", "駅薬局"), recovered.value.map { it.name })
            assertEquals(2, fallbackHits)

            // Unmapped server (complete=true, mapped=false) followed by partial server (complete=false) must not cache.
            val unmappedBody = "probe\t\t\t\t0\t\t\t\t\t\t\t\t\nend\t\t\t\t\t\t\t\t\t\t\t\t"
            var unmappedPartialHits = 0
            val unmappedThenPartialEngine =
                MockEngine {
                    unmappedPartialHits++
                    respond(
                        content =
                            when (unmappedPartialHits) {
                                1 -> unmappedBody
                                2 -> cutPartialBody
                                else -> fullBody
                            },
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val unmappedThenPartialSearch =
                OverpassCategorySearch(HttpClient(unmappedThenPartialEngine), ServerFallback(clock), { defaultServers }, clock)
            val partialAfterUnmapped =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    unmappedThenPartialSearch.search(pharmacy, tokyo),
                )
            assertEquals(listOf("テスト薬局"), partialAfterUnmapped.value.map { it.name })
            assertEquals(2, unmappedPartialHits)
            val refetchedAfterUnmappedPartial =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    unmappedThenPartialSearch.search(pharmacy, tokyo),
                )
            assertEquals(listOf("テスト薬局", "駅薬局"), refetchedAfterUnmappedPartial.value.map { it.name })
            assertEquals(3, unmappedPartialHits)
        }

    @Test
    fun corridorSearchDoesNotShareCacheWithAreaSearch() =
        runTest {
            var hits = 0
            val engine =
                MockEngine {
                    hits++
                    val name = if (hits == 1) "Area Cafe" else "Corridor Cafe"
                    respond(
                        content =
                            "node\t$hits\t47.3762\t8.5403\t$name\t\t\t\t\t\t\t\tcafe\n" +
                                "probe\t\t\t\t80\t\t\t\t\t\t\t\t\n" +
                                "end\t\t\t\t\t\t\t\t\t\t\t\t",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val clock =
                object : Clock {
                    override fun now() = Instant.fromEpochSeconds(1_700_000_000)
                }
            val search = OverpassCategorySearch(HttpClient(engine), ServerFallback(clock), { defaultServers }, clock)
            val centre = GeoPoint(47.3762, 8.5403)
            val area = SearchArea(centre, zoom = 14.0, halfDiagonalMeters = 1_000.0)
            val box = overpassCategoryBox(area)
            val cafe = assertNotNull(searchCategoryOf("cafe"))

            val areaRes = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(cafe, area))
            val corrPoints = listOf(centre, GeoPoint(47.378, 8.542))
            val narrowRes =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    search.searchCorridor(cafe, listOf(CorridorBand(corrPoints, 300, 100)), box, centre),
                )
            val wideRes =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    search.searchCorridor(cafe, listOf(CorridorBand(corrPoints, 2500, 100)), box, centre),
                )
            val cachedNarrow =
                assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(
                    search.searchCorridor(cafe, listOf(CorridorBand(corrPoints, 300, 100)), box, centre),
                )
            assertEquals(3, hits)
            assertEquals("Area Cafe", areaRes.value.single().name)
            assertEquals("Corridor Cafe", narrowRes.value.single().name)
            assertEquals("Corridor Cafe", wideRes.value.single().name)
            assertEquals(narrowRes.value, cachedNarrow.value)
        }

    @Test
    fun corridorQueryAsksNarrowAndWideBandsInOneRequestAndDeduplicatesAcrossParts() =
        runTest {
            val cafe = assertNotNull(searchCategoryOf("cafe"))
            val p1 = GeoPoint(52.5200, 13.4000)
            val p2 = GeoPoint(52.5400, 13.4200)
            val p3 = GeoPoint(52.5800, 13.4600)
            val bands =
                listOf(
                    CorridorBand(listOf(p1, p2), 300, 100),
                    CorridorBand(listOf(p2, p3), 2500, 60),
                )
            val box = GeoBox(13.38, 52.50, 13.48, 52.60)
            val query = overpassCorridorQuery(cafe, bands, box, p1)
            val narrowIdx = query.indexOf("""nwr["amenity"="cafe"][name](around:300,52.52,13.4,52.54,13.42);out center qt 100;""")
            val ringIdx = query.indexOf("make ring;out;")
            val wideIdx = query.indexOf("""nwr["amenity"="cafe"][name](around:2500,52.54,13.42,52.58,13.46);out center qt 60;""")
            val endIdx = query.indexOf("make end;out;")
            assertTrue(narrowIdx in 0 until ringIdx, query)
            assertTrue(ringIdx < wideIdx && wideIdx < endIdx, query)

            // Duplicate OSM ID returned in both parts is emitted once and >200 unique rows are kept.
            val rows = ArrayList<String>()
            for (i in 1..220) {
                val lat = 52.52 + i * 0.0002
                rows += "node\t$i\t$lat\t13.4000\tCafe $i\t\t\t\t\t\t\t\tcafe"
            }
            rows += "node\t1\t52.5202\t13.4000\tCafe 1\t\t\t\t\t\t\t\tcafe"
            rows += "probe\t\t\t\t40\t\t\t\t\t\t\t\t"
            rows += "end\t\t\t\t\t\t\t\t\t\t\t\t"
            val parsed = assertNotNull(parseOverpassCategory(rows.joinToString("\n"), cafe, p1, maxPlaces = Int.MAX_VALUE))
            assertEquals(220, parsed.places.size)
            assertEquals(1, parsed.places.count { it.osm == OsmId(OsmType.Node, 1) })
        }
}
