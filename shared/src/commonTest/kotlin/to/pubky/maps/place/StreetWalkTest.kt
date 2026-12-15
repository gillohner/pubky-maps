package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Street view's walk: the photos' steps from Panoramax' answers (the federation's real answer for a
 * place in Nantes, `fixtures/panoramax/search-nantes.json`), the turns into other sequences, and the
 * walk itself: a known step at once, steps asked for ahead with their pictures, a long walk that keeps
 * only the last photos, and what a failure does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StreetWalkTest {
    private val nantes = FileSystem.SYSTEM.read("src/commonTest/fixtures/panoramax/search-nantes.json".toPath()) { readUtf8() }

    @Test
    fun everyPhotoOfAnAnswerKeepsItsSequenceAndItsStepsWithWhereTheyWereTaken() {
        val photos = parsePanoramaxPhotos(nantes, "https://api.panoramax.xyz")
        assertEquals(20, photos.size)
        val first = photos.first()
        assertEquals("c0271418-b2c3-4739-95d1-0c9f5f359c4e".length, first.sequence?.length)
        assertEquals(listOf(StreetLinkKind.Previous, StreetLinkKind.Next), first.links.map { it.kind })
        assertEquals("9d541ac4-36f4-4ada-aeb9-89416d46ae23", first.links[0].id)
        assertEquals("aae716c7-1c2c-4cca-b8cf-cdd068885cd6", first.links[1].id)
        // Every step is a few metres from its photo.
        for (photo in photos) {
            for (link in photo.links) assertTrue(distanceM(photo.point!!, link.point) < 60, "${photo.id} -> ${link.id}")
        }
        // The place page's row keeps one per sequence, from the same parser.
        assertEquals(4, parsePanoramaxSearch(nantes, "https://api.panoramax.xyz").size)
    }

    @Test
    fun aPhotoIsAskedByItsIdAndTheJunctionsInABoxAroundIt() {
        assertEquals("https://api.panoramax.xyz/api/search?ids=abc-1", panoramaxPhotoUrl("https://api.panoramax.xyz", "abc-1"))
        val url = panoramaxAroundUrl("https://api.panoramax.xyz", GeoPoint(47.0, 8.0))
        val box =
            url
                .substringAfter("bbox=")
                .substringBefore("&")
                .replace("%2C", ",")
                .split(",")
                .map { it.toDouble() }
        assertEquals(4, box.size)
        // 15 m each way: about 0.000135° of latitude, a little more of longitude at 47° north.
        assertTrue(abs(box[3] - box[1] - 0.00027) < 0.00001, box.toString())
        assertTrue(box[2] - box[0] > box[3] - box[1])
        assertTrue(url.endsWith("&limit=50"), url)
    }

    @Test
    fun aTappedLineAsksOnlyForItsSequenceInABoxOfTheTapsReach() {
        val url = panoramaxAroundUrl("https://api.panoramax.xyz", GeoPoint(47.0, 8.0), radiusM = 300.0, sequence = "s-1")
        assertTrue("collections=s-1" in url, url)
        val box =
            url
                .substringAfter("bbox=")
                .substringBefore("&")
                .replace("%2C", ",")
                .split(",")
                .map { it.toDouble() }
        assertTrue(abs(box[3] - box[1] - 600 / 111_320.0) < 0.00001, box.toString())
        assertTrue("collections" !in panoramaxAroundUrl("https://api.panoramax.xyz", GeoPoint(47.0, 8.0)))
    }

    @Test
    fun closingStopsWhatIsAskedAheadAndAttachingPreloadsTheKnownSteps() =
        runTest {
            val source = FakeSource()
            val walk = StreetWalk(source, backgroundScope)
            walk.open("p5")
            runCurrent()
            // The screen came after the photo: the steps asked ahead meanwhile are handed to it at once.
            val preloaded = ArrayList<String>()
            walk.attach { preloaded += it }
            assertEquals(setOf("https://x.test/p4.jpg", "https://x.test/p6.jpg"), preloaded.toSet())
            walk.detach()
            walk.step(
                walk.state.value!!
                    .links
                    .first { it.kind == StreetLinkKind.Next },
            )
            runCurrent()
            // Nothing reached the detached screen.
            assertEquals(2, preloaded.size)
            source.holding = true
            walk.step(
                walk.state.value!!
                    .links
                    .first { it.kind == StreetLinkKind.Next },
            )
            walk.close()
            runCurrent()
            assertNull(walk.state.value)
        }

    @Test
    fun aJunctionIsTheNearestPhotoOfEachOtherSequenceNotOverAnArrowAlreadyShown() {
        val here = GeoPoint(47.0, 8.0)
        val ahead = here.moved(north = 8.0)
        val photo = streetPhoto("here", here, "s1", listOf(StreetLink("next", ahead, StreetLinkKind.Next)))
        val around =
            listOf(
                // The same sequence: its own steps say where it goes.
                streetPhoto("own", here.moved(east = 5.0), "s1"),
                // Another drive along the same street: under the next arrow, left out.
                streetPhoto("same-street", here.moved(north = 6.0), "s2"),
                // A side street to the east, its nearest photo kept.
                streetPhoto("east-far", here.moved(east = 12.0), "s3"),
                streetPhoto("east-near", here.moved(east = 7.0), "s3"),
                // Too far.
                streetPhoto("far", here.moved(west = 30.0), "s4"),
                // A street to the west.
                streetPhoto("west", here.moved(west = 9.0), "s5"),
            )
        val junctions = junctionsOf(photo, around)
        assertEquals(listOf("east-near", "west"), junctions.map { it.id })
        assertTrue(junctions.all { it.kind == StreetLinkKind.Other })
        // A photo without a point has no junctions.
        assertEquals(emptyList(), junctionsOf(photo.copy(point = null), around))
    }

    @Test
    fun atMostFourTurnsAreOffered() {
        val here = GeoPoint(47.0, 8.0)
        val around =
            (0 until 8).map {
                streetPhoto(
                    "p$it",
                    here.moved(
                        north = 10 * kotlin.math.cos(it * 0.785),
                        east =
                            10 * kotlin.math.sin(it * 0.785),
                    ),
                    "s$it",
                )
            }
        assertEquals(MAX_JUNCTIONS, junctionsOf(streetPhoto("here", here, "s"), around).size)
    }

    @Test
    fun openingShowsThePhotoFacingThePlaceAndAsksItsStepsAheadWithTheirPictures() =
        runTest {
            val source = FakeSource()
            val walk = StreetWalk(source, backgroundScope)
            val preloaded = ArrayList<String>()
            walk.attach { preloaded += it }
            val place = source.start.point!!.moved(east = 20.0)
            walk.open(source.start.id, face = place, known = source.start)
            // Known from the place page: shown at once, turned to the place (east).
            assertEquals(source.start, walk.state.value?.photo)
            assertTrue(abs(walk.yaw - 90) < 1, "${walk.yaw}")
            runCurrent()
            // Its two steps asked ahead and their pictures handed to the loader; the junctions around it.
            assertEquals(setOf("p4", "p6"), source.asked.toSet())
            assertEquals(setOf("https://x.test/p4.jpg", "https://x.test/p6.jpg"), preloaded.toSet())
            assertEquals(1, source.around)
            // A step to a photo asked ahead shows at once, without asking again.
            val next =
                walk.state.value!!
                    .links
                    .first { it.kind == StreetLinkKind.Next }
            walk.step(next)
            assertEquals(
                "p6",
                walk.state.value
                    ?.photo
                    ?.id,
            )
            assertNull(walk.state.value?.stepping)
            assertEquals(2, source.asked.count { it == "p4" || it == "p6" })
            // The view keeps its direction across a step.
            assertTrue(abs(walk.yaw - 90) < 1)
        }

    @Test
    fun aTurnIntoAnotherStreetHasItsPhotoAndPictureReadyAhead() =
        runTest {
            val source = FakeSource(withSide = true)
            val walk = StreetWalk(source, backgroundScope)
            val preloaded = ArrayList<String>()
            walk.attach { preloaded += it }
            walk.open(source.start.id, known = source.start)
            runCurrent()
            val turn =
                walk.state.value!!
                    .links
                    .single { it.kind == StreetLinkKind.Other }
            assertEquals("x1", turn.id)
            assertTrue("https://x.test/x1.jpg" in preloaded, preloaded.toString())
            // The turn shows at once, from the photos around: x1 itself is never asked for.
            walk.step(turn)
            assertEquals(
                "x1",
                walk.state.value
                    ?.photo
                    ?.id,
            )
            assertTrue("x1" !in source.asked, source.asked.toString())
        }

    @Test
    fun aStepToAPhotoNotKnownKeepsTheOldOneUntilItsAnswer() =
        runTest {
            val source = FakeSource()
            val walk = StreetWalk(source, backgroundScope)
            walk.open("p5")
            assertEquals("p5", walk.state.value?.stepping)
            runCurrent()
            assertEquals(
                "p5",
                walk.state.value
                    ?.photo
                    ?.id,
            )
            // Opened at an id, it looks where the camera looked.
            assertEquals(source.numbered(5).heading, walk.yaw)
            source.holding = true
            val junction = StreetLink("x9", GeoPoint(47.0, 8.0), StreetLinkKind.Other)
            walk.step(junction)
            assertEquals(
                "p5",
                walk.state.value
                    ?.photo
                    ?.id,
            )
            assertEquals("x9", walk.state.value?.stepping)
        }

    @Test
    fun aLongWalkKeepsOnlyTheLastPhotos() =
        runTest {
            val source = FakeSource(length = 600)
            val walk = StreetWalk(source, backgroundScope)
            walk.open("p0")
            runCurrent()
            repeat(500) {
                val next =
                    walk.state.value!!
                        .links
                        .first { it.kind == StreetLinkKind.Next }
                walk.step(next)
                runCurrent()
            }
            assertEquals(
                "p500",
                walk.state.value
                    ?.photo
                    ?.id,
            )
            assertTrue(walk.keptCount <= 2 * KEPT_PHOTOS, "${walk.keptCount}")
            // Each photo asked for once on the way: one ahead of each step, never twice.
            assertEquals(source.asked.size, source.asked.toSet().size)
        }

    @Test
    fun everyServerFailingKeepsThePhotoNamesTheOutageAndTryAgainAsksAgain() =
        runTest {
            val source = FakeSource()
            val health = ServiceHealth()
            val walk = StreetWalk(source, backgroundScope, health)
            walk.open("p5")
            runCurrent()
            source.down = true
            walk.step(StreetLink("x1", GeoPoint(47.0, 8.0), StreetLinkKind.Other))
            runCurrent()
            assertEquals(
                "p5",
                walk.state.value
                    ?.photo
                    ?.id,
            )
            assertTrue(walk.state.value!!.failed)
            assertTrue(ServicePart.StreetPhotos in health.missing.value)
            source.down = false
            walk.retry()
            runCurrent()
            assertFalse(walk.state.value!!.failed)
            assertTrue(ServicePart.StreetPhotos !in health.missing.value)
        }

    @Test
    fun aPhotoNoServerHoldsSaysItIsGone() =
        runTest {
            val walk = StreetWalk(FakeSource(), backgroundScope)
            walk.open("nothing")
            runCurrent()
            assertTrue(walk.state.value!!.gone)
            assertNull(walk.state.value?.photo)
        }

    @Test
    fun aTappedLineOpensTheNearestPhotoOfItsSequenceWithinTheTapsReach() =
        runTest {
            val source = FakeSource()
            val walk = StreetWalk(source, backgroundScope)
            val tap = source.numbered(3).point!!.moved(east = 2.0)
            walk.openNear(tap, "s", radiusM = 40.0)
            runCurrent()
            assertEquals(
                "p3",
                walk.state.value
                    ?.photo
                    ?.id,
            )
            assertEquals(40.0 to "s", source.arounds.first())
            assertEquals(source.numbered(3).heading, walk.yaw)
            // None of that sequence within reach: no photo here.
            walk.openNear(tap, "other")
            runCurrent()
            assertTrue(walk.state.value!!.gone)
            walk.openNear(source.numbered(1).point!!, null)
            runCurrent()
            assertEquals(
                "p1",
                walk.state.value
                    ?.photo
                    ?.id,
            )
        }

    @Test
    fun overHttpAPhotoIsReadFromItsAnswerAndAMissingOneIsNull() =
        runTest {
            val engine =
                MockEngine { request ->
                    val ids = request.url.parameters["ids"]
                    val body =
                        if (ids ==
                            "aae716c7-1c2c-4cca-b8cf-cdd068885cd6"
                        ) {
                            nantes
                        } else {
                            """{"type":"FeatureCollection","features":[]}"""
                        }
                    respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/geo+json"))
                }
            val source = HttpStreetWalk(HttpClient(engine)) { listOf("https://api.panoramax.xyz") }
            // The fixture answers twenty photos; the one asked for is taken.
            val found = source.photo("aae716c7-1c2c-4cca-b8cf-cdd068885cd6") as SourceAnswer.Answered
            assertEquals("aae716c7-1c2c-4cca-b8cf-cdd068885cd6", found.value?.id)
            assertNull((source.photo("00000000-0000-4000-8000-000000000000") as SourceAnswer.Answered).value)
        }

    /** A straight sequence "s" of [length] photos 5 m apart northwards from 47° N 8° E, looking north. */
    private class FakeSource(
        val length: Int = 10,
        /** A side street: photo x1, 9 m east of p5, on sequence "side". */
        val withSide: Boolean = false,
    ) : StreetWalkSource {
        val asked = ArrayList<String>()
        var around = 0
        var down = false
        var holding = false
        private val origin = GeoPoint(47.0, 8.0)

        fun point(n: Int) = origin.moved(north = 5.0 * n)

        fun numbered(n: Int): StreetPhoto =
            streetPhoto(
                "p$n",
                point(n),
                "s",
                listOfNotNull(
                    if (n > 0) StreetLink("p${n - 1}", point(n - 1), StreetLinkKind.Previous) else null,
                    if (n < length - 1) StreetLink("p${n + 1}", point(n + 1), StreetLinkKind.Next) else null,
                ),
            ).copy(heading = 10.0)

        val start get() = numbered(5)

        val side get() =
            streetPhoto(
                "x1",
                point(5).moved(east = 9.0),
                "side",
                listOf(StreetLink("x2", point(5).moved(east = 15.0), StreetLinkKind.Next)),
            )

        override suspend fun photo(id: String): SourceAnswer<StreetPhoto?> {
            if (down) return SourceAnswer.Unreachable
            if (holding) kotlinx.coroutines.awaitCancellation()
            asked += id
            val n = id.removePrefix("p").toIntOrNull()?.takeIf { it in 0 until length && id.startsWith("p") }
            return SourceAnswer.Answered(n?.let { numbered(it) }, "https://x.test")
        }

        val arounds = ArrayList<Pair<Double, String?>>()

        override suspend fun around(
            point: GeoPoint,
            radiusM: Double,
            sequence: String?,
        ): SourceAnswer<List<StreetPhoto>> {
            if (down) return SourceAnswer.Unreachable
            around++
            arounds += radiusM to sequence
            return SourceAnswer.Answered(
                ((0 until length).map { numbered(it) } + listOfNotNull(side.takeIf { withSide }))
                    .filter { distanceM(it.point!!, point) <= radiusM && (sequence == null || it.sequence == sequence) },
                "https://x.test",
            )
        }
    }
}

private fun streetPhoto(
    id: String,
    point: GeoPoint?,
    sequence: String,
    links: List<StreetLink> = emptyList(),
) = StreetPhoto(
    id = id,
    thumbnailUrl = "https://x.test/$id-t.jpg",
    viewerUrl = "https://x.test/#focus=pic&pic=$id",
    author = "Koreller",
    taken = "Jul 2025",
    licence = null,
    licenceUrl = null,
    photoUrl = "https://x.test/$id.jpg",
    point = point,
    sequence = sequence,
    links = links,
)

/** The point [north] / [east] / [west] metres away. */
private fun GeoPoint.moved(
    north: Double = 0.0,
    east: Double = 0.0,
    west: Double = 0.0,
): GeoPoint {
    val metresPerDegree = 111_320.0
    return GeoPoint(lat + north / metresPerDegree, lon + (east - west) / (metresPerDegree * kotlin.math.cos(lat * kotlin.math.PI / 180)))
}
