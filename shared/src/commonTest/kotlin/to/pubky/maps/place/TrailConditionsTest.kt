package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.maplibre.spatialk.geojson.LineString
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.isAppMapLayer
import to.pubky.maps.map.mapCreditsOf
import to.pubky.maps.map.trailLineFeatures
import to.pubky.maps.map.trailTierLayers
import to.pubky.maps.map.trailWayOfLine
import to.pubky.maps.schedulerClock
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * The map's trail conditions layer (`sac_scale`). `fixtures/overpass/trails-uetliberg-cell.json`
 * holds real `way["sac_scale"]` answers recorded from ovp.dresel.systems for Uetliberg grid cell
 * (543, 3030).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrailConditionsTest {
    private val answer = FileSystem.SYSTEM.read("src/commonTest/fixtures/overpass/trails-uetliberg-cell.json".toPath()) { readUtf8() }

    private val uetlibergCell = GridCell(543, 3030)
    private val uetlibergView = GeoBox(west = 8.488, south = 47.347, east = 8.496, north = 47.355)

    @Test
    fun overpassTrailsQueryAsksForSacScaleGeometryAndHighwayProbe() {
        assertEquals(
            "[out:json][timeout:20][bbox:47.343750,8.484375,47.359375,8.500000];" +
                "way[\"sac_scale\"];" +
                "out geom qt 1000;" +
                "way[highway];make probe name=count(ways);out;make end;out;",
            overpassTrailsQuery(uetlibergCell.box),
        )
    }

    @Test
    fun recordedUetlibergFixtureParsesNamedAndUnnamedTrailsAcrossAllTiers() {
        val parsed = parseOverpassTrails(answer)!!
        assertTrue(parsed.mapped)
        assertEquals(14, parsed.places.size)

        val alt = parsed.places.first { it.osm == OsmId(OsmType.Way, 320871976) }
        assertEquals("Alt Uetlibergweg", alt.name)
        assertEquals(SacScale.Hiking, alt.sacScale)
        assertEquals(TrailDifficultyTier.Easy, alt.sacScale.tier)
        assertEquals("excellent", alt.trailVisibility)
        assertEquals("gravel", alt.surface)
        assertEquals(2, alt.points.size)

        val coiffeur = parsed.places.first { it.osm == OsmId(OsmType.Way, 1483796304) }
        assertEquals("Coiffeurweg", coiffeur.name)
        assertEquals(SacScale.DemandingMountainHiking, coiffeur.sacScale)
        assertEquals(TrailDifficultyTier.Mountain, coiffeur.sacScale.tier)
        assertEquals(32, coiffeur.points.size)

        val alpine = parsed.places.first { it.osm == OsmId(OsmType.Way, 1521668909) }
        assertNull(alpine.name)
        assertEquals(SacScale.DemandingAlpineHiking, alpine.sacScale)
        assertEquals(TrailDifficultyTier.Alpine, alpine.sacScale.tier)
    }

    @Test
    fun parseRejectsCutOffMissingMarkersUnmappedAndInvalidWays() {
        assertNull(parseOverpassTrails("<html>504 Gateway Timeout</html>"))
        assertNull(
            parseOverpassTrails(
                """{"elements":[{"type":"way","id":1,"geometry":[{"lat":47.3,"lon":8.5},{"lat":47.31,"lon":8.51}],"tags":{"sac_scale":"hiking"}}]}""",
            ),
        )
        // Missing probe line -> null.
        assertNull(parseOverpassTrails("""{"elements":[{"type":"end","id":2}]}"""))
        // Missing end marker -> null.
        assertNull(parseOverpassTrails("""{"elements":[{"type":"probe","id":1,"tags":{"name":"10"}}]}"""))

        // Unmapped cell (0 highway ways) returns mapped = false.
        val unmapped = parseOverpassTrails("""{"elements":[{"type":"probe","id":1,"tags":{"name":"0"}},{"type":"end","id":2}]}""")!!
        assertFalse(unmapped.mapped)
        assertTrue(unmapped.places.isEmpty())

        // Single-point, unknown sac_scale, and duplicate way ids are filtered/deduplicated.
        val mixed =
            parseOverpassTrails(
                """{"elements":[
                    {"type":"way","id":1,"geometry":[{"lat":47.3,"lon":8.5}],"tags":{"sac_scale":"hiking"}},
                    {"type":"way","id":2,"geometry":[{"lat":47.3,"lon":8.5},{"lat":47.31,"lon":8.51}],"tags":{"sac_scale":"unknown"}},
                    {"type":"way","id":3,"geometry":[{"lat":47.3,"lon":8.5},{"lat":47.31,"lon":8.51}],"tags":{"sac_scale":"mountain_hiking"}},
                    {"type":"way","id":3,"geometry":[{"lat":47.3,"lon":8.5},{"lat":47.31,"lon":8.51}],"tags":{"sac_scale":"mountain_hiking"}},
                    {"type":"probe","id":1,"tags":{"name":"12"}},
                    {"type":"end","id":2}
                ]}""",
            )!!
        assertTrue(mixed.mapped)
        assertEquals(listOf(OsmId(OsmType.Way, 3)), mixed.places.map { it.osm })
    }

    @Test
    fun overpassHandsOverOn429CutOffAndUnmappedRegions() =
        runTest {
            val queries = mutableListOf<String?>()
            val engine =
                MockEngine { request ->
                    queries += (request.body as? FormDataContent)?.formData?.get("data")
                    when (request.url.host) {
                        "first.example" -> {
                            respondError(HttpStatusCode.TooManyRequests, headers = headersOf(HttpHeaders.RetryAfter, "30"))
                        }

                        "second.example" -> {
                            respond(
                                """{"elements":[{"type":"probe","id":1,"tags":{"name":"0"}},{"type":"end","id":2}]}""",
                                HttpStatusCode.OK,
                            )
                        }

                        else -> {
                            respond(answer, HttpStatusCode.OK, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        }
                    }
                }
            val source = OverpassTrailConditions(HttpClient(engine))
            val result =
                source.trailsIn(
                    listOf("https://first.example", "https://second.example", "https://third.example"),
                    uetlibergCell.box,
                )
            val answered = result as SourceAnswer.Answered
            assertEquals("https://third.example", answered.server)
            assertEquals(14, answered.value.size)
            assertEquals(overpassTrailsQuery(uetlibergCell.box), queries.first()?.replace('+', ' ')?.decodeURLQueryComponent())
        }

    @Test
    fun layerAsksFromZoom14CachesForADayReportsHealthAndSuppliesDetails() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = schedulerClock()
            var asked = 0
            var failNext = false
            val health = ServiceHealth()
            val parsed = parseOverpassTrails(answer)!!.places
            val layer =
                TrailConditionsLayer(
                    source =
                        TrailConditionsSource { servers, _ ->
                            asked++
                            if (failNext) SourceAnswer.Unreachable else SourceAnswer.Answered(parsed, servers.first())
                        },
                    scope = backgroundScope,
                    health = health,
                    clock = clock,
                    io = dispatcher,
                )

            // Zoomed out (< 14): asks nothing.
            layer.onCameraIdle(uetlibergView, 13.5, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(0, asked)
            assertTrue(layer.state.value.zoomedOut)

            // Offline at street zoom: asks nothing and clears no outage.
            layer.onCameraIdle(uetlibergView, 15.0, listOf("https://overpass.example"), online = false)
            runCurrent()
            assertEquals(0, asked)
            assertFalse(layer.state.value.unreachable)

            // At zoom 14: asks once, draws trails, supplies OsmDetails.
            layer.onCameraIdle(uetlibergView, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(1, asked)
            assertFalse(layer.state.value.zoomedOut)
            assertEquals(14, layer.state.value.places.size)

            val altDetails = layer.detailsOf(OsmId(OsmType.Way, 320871976))
            assertNotNull(altDetails)
            val osm = OsmDetails.from(altDetails.facts)!!
            assertEquals(SacScale.Hiking, osm.sacScale)
            assertEquals("Excellent", osm.trailVisibility)
            assertEquals("Gravel", osm.surface)

            // Moving within the same cell uses cache without re-querying.
            layer.onCameraIdle(uetlibergView, 15.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(1, asked)

            // After 7 days, failed cell reports ServicePart.TrailConditions and recovers on Try again.
            advanceTimeBy(7.days + 1.hours)
            failNext = true
            layer.onCameraIdle(uetlibergView, 14.5, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(2, asked)
            assertTrue(layer.state.value.unreachable)
            assertTrue(ServicePart.TrailConditions in health.missing.value)

            failNext = false
            assertTrue(layer.tryAgain())
            runCurrent()
            assertFalse(layer.state.value.unreachable)
            assertFalse(ServicePart.TrailConditions in health.missing.value)

            // Hiding clears drawn lines and any outage.
            layer.hide()
            assertTrue(
                layer.state.value.places
                    .isEmpty(),
            )
            assertTrue(layer.state.value.zoomedOut)
        }

    @Test
    fun sharedOverpassMutexSerializesQueriesAcrossLayers() =
        runTest {
            val gate = Mutex()
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            var concurrent = 0
            var maxConcurrent = 0
            val layerA =
                TrailConditionsLayer(
                    source =
                        TrailConditionsSource { servers, _ ->
                            concurrent++
                            maxConcurrent = maxOf(maxConcurrent, concurrent)
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                            concurrent--
                            SourceAnswer.Answered(emptyList(), servers.first())
                        },
                    scope = backgroundScope,
                    requestMutex = gate,
                )
            val layerB =
                VeganLayer(
                    source =
                        VeganSource { servers, _ ->
                            concurrent++
                            maxConcurrent = maxOf(maxConcurrent, concurrent)
                            concurrent--
                            SourceAnswer.Answered(emptyList(), servers.first())
                        },
                    scope = backgroundScope,
                    requestMutex = gate,
                )
            val job =
                launch {
                    layerA.onCameraIdle(uetlibergView, 16.0, listOf("https://overpass.example"), online = true)
                    firstStarted.await()
                    layerB.onCameraIdle(uetlibergView, 16.0, listOf("https://overpass.example"), online = true)
                    releaseFirst.complete(Unit)
                }
            runCurrent()
            job.join()
            assertEquals(1, maxConcurrent)
        }

    @Test
    fun trailLinesBuildTierFeaturesMatchTappedWayAndSuppressHoursSkeleton() {
        val trails = parseOverpassTrails(answer)!!.places
        val features = trailLineFeatures(trails)
        assertEquals(14, features.features.size)
        val firstFeature = features.features.first()
        assertTrue(firstFeature.geometry is LineString)
        assertEquals(
            trails
                .first()
                .sacScale.tier.name,
            (firstFeature.properties["tier"] as? JsonPrimitive)?.contentOrNull,
        )

        val tapped = trails[2]
        assertEquals(tapped, trailWayOfLine(listOf(features.features[2].properties), trails))
        assertNull(trailWayOfLine(listOf(null), trails))

        assertEquals(
            listOf(TrailDifficultyTier.Easy, TrailDifficultyTier.Mountain, TrailDifficultyTier.Alpine),
            trailTierLayers.map { it.tier },
        )
        for (layer in trailTierLayers) {
            assertTrue(isAppMapLayer(layer.id), layer.id)
            assertTrue(isAppMapLayer(layer.casingId), layer.casingId)
        }

        val tapPoint = GeoPoint(47.351, 8.492)
        val ref = tapped.toPlaceRef(tapPoint)
        assertEquals(tapped.osm.url, ref.uri)
        assertEquals(tapPoint, ref.point)
        assertEquals(tapped.sacScale.title, ref.category)
        assertFalse(PlacePageState(ref).holdsHoursLine)
    }

    @Test
    fun osmDetailsIgnoresSurfaceWithoutTrailContextAndTrailCreditsOpenStreetMap() {
        assertNull(OsmDetails.from(mapOf("surface" to "asphalt")))
        val details = OsmDetails.from(mapOf("sac_scale" to "alpine_hiking", "trail_visibility" to "bad", "surface" to "scree;rock"))!!
        assertEquals(SacScale.AlpineHiking, details.sacScale)
        assertEquals("Bad", details.trailVisibility)
        assertEquals("Scree", details.surface)

        val plain = listOf(ServerDefaults.photon)
        assertEquals(plain, mapCreditsOf(plain, emptyList(), openStreetMap = false))
        assertEquals(plain + ServerDefaults.openStreetMap, mapCreditsOf(plain, emptyList(), openStreetMap = true))
    }

    @Test
    fun sharedFallbackSkipsCooldownAcrossOverpassSources() =
        runTest {
            val clock = schedulerClock()
            val fallback = ServerFallback(clock)
            val hits = mutableListOf<String>()
            val engine =
                MockEngine { req ->
                    hits += req.url.host
                    if (req.url.host == "busy.example") {
                        respondError(HttpStatusCode.TooManyRequests, headers = headersOf(HttpHeaders.RetryAfter, "60"))
                    } else {
                        respond(answer, HttpStatusCode.OK, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    }
                }
            val client = HttpClient(engine)
            val trailsSource = OverpassTrailConditions(client, clock, fallback)
            val servers = listOf("https://busy.example", "https://ok.example")
            trailsSource.trailsIn(servers, uetlibergCell.box)
            // Next call within 60 s skips busy.example immediately because they share ServerFallback.
            advanceTimeBy(10.seconds)
            trailsSource.trailsIn(servers, uetlibergCell.box)
            assertEquals(listOf("busy.example", "ok.example", "ok.example"), hits)
        }
}
