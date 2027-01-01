package to.pubky.maps.offline

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.TestClock
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.WikipediaTarget
import to.pubky.maps.place.wikipediaTargets
import to.pubky.maps.place.wikivoyageTargets
import to.pubky.maps.schedulerClock
import to.pubky.maps.search.Fixtures
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Overpass' answers for the offline areas. `zurich.overpass.tsv` is lines picked from a real answer
 * (recorded 2026-11-26 from ovp.dresel.systems for 47.03,8.03,47.73,9.05, the largest area one
 * download may take around Zürich): plain, quoted for a comma, with doubled quotes, over two lines.
 */
class OverpassDetailsTest {
    private val zurich = AreaBounds(west = 8.51, south = 47.36, east = 8.56, north = 47.39)

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    @Test
    fun theQueryAsksForTheNamedElementsWithADetailAsCsvOfThoseTagsEndingWithTheEndLine() {
        val keys = OVERPASS_DETAIL_KEYS.joinToString("|")
        val columns = OVERPASS_DETAIL_KEYS.joinToString(",") { "\"$it\"" }
        assertEquals(
            "[out:csv(::type,::id,$columns;false)][timeout:180][bbox:47.360000,8.510000,47.390000,8.560000];" +
                "nwr[name][~\"^($keys)$\"~\".\"];out qt;make end;out;",
            overpassDetailsQuery(zurich),
        )
        assertTrue(listOf("wikipedia", "wikidata", "wikivoyage").all { it in OVERPASS_DETAIL_KEYS })
        // Coordinates never in exponent notation, which Overpass does not read.
        assertTrue("[bbox:-0.000100,0.000010,0.500000,-120.000000]" in overpassDetailsQuery(AreaBounds(0.00001, -0.0001, -120.0, 0.5)))
    }

    @Test
    fun aRealAnswerGivesEachElementTheTagsItHasQuotedValuesReadWhole() {
        val details = assertNotNull(parseOverpassDetails(Fixtures.read("zurich.overpass.tsv"))).associateBy { it.osm }
        assertEquals(5, details.size)
        assertEquals(
            mapOf(
                "opening_hours" to "Tu-Su 10:00-18:00; Th 10:00-20:00; PH 10:00-18:00",
                "website" to "https://www.kunsthaus.ch/",
                "wheelchair" to "yes",
                "wikipedia" to "de:Kunsthaus Zürich",
                "wikidata" to "Q685038",
            ),
            details.getValue(OsmId(OsmType.Relation, 3768127)).facts,
        )
        val antica = details.getValue(OsmId(OsmType.Node, 317024417)).facts
        // Quoted for its comma.
        assertEquals("Mo-Fr 11:30-14:00,18:00-22:00; Sa 18:00-22:30; Su off", antica["opening_hours"])
        assertEquals("italian", antica["cuisine"])
        assertEquals("no", antica["wheelchair"])
        assertEquals(
            "Mo-Fr 07:45-12:00,13:15-18:00; Sa 09:00-12:00 open \"Rufen Sie uns an!\"",
            details.getValue(OsmId(OsmType.Node, 13206440557)).facts["opening_hours"],
        )
        // A value over two lines stays one value; the element's other cells are read too.
        val orinad = details.getValue(OsmId(OsmType.Node, 2518316000)).facts
        assertEquals(
            "\"By appointment at https://www.phorest.com/salon/orinadcoiffurewestlink\nI can't see a sign with regular hours\"",
            orinad["opening_hours"],
        )
        assertEquals("Orinad Look", orinad["operator"])
        assertEquals("Lärche-Märt VOI Migros Partner", details.getValue(OsmId(OsmType.Node, 353000720)).facts["operator"])
    }

    @Test
    fun anAnswerThatDoesNotEndWithTheEndLineWasCutOff() {
        val whole = Fixtures.read("zurich.overpass.tsv")
        assertNull(parseOverpassDetails(""), "a timeout answers 200 with nothing")
        assertNull(parseOverpassDetails(whole.substringBefore("end\t")))
        // Cut inside a quoted value: the rest would read as one long cell.
        assertNull(parseOverpassDetails(whole.substringBefore("I can't see")))
        assertNull(parseOverpassDetails(whole + "node\t1\tMo-Fr 08:00-12:00" + "\t".repeat(OVERPASS_DETAIL_KEYS.size - 1) + "\n"))
        assertEquals(emptyList(), parseOverpassDetails("end\t1" + "\t".repeat(OVERPASS_DETAIL_KEYS.size) + "\n"), "an area with no details")
    }

    @Test
    fun aRecordWithAnotherNumberOfCellsOrAnUnknownTypeIsLeftOut() {
        val empty = "\t".repeat(OVERPASS_DETAIL_KEYS.size - 1)
        val text =
            "node\t1\t24/7$empty\n" +
                "node\t2\t24/7\n" +
                "area\t3\t24/7$empty\n" +
                "node\tx\t24/7$empty\n" +
                "way\t4$empty\t\n" +
                "end\t1$empty\t\n"
        assertEquals(listOf(ElementDetails(OsmId(OsmType.Node, 1), mapOf("opening_hours" to "24/7"))), parseOverpassDetails(text))
    }

    @Test
    fun everyKeptTagIsOneThePlacePageShows() {
        val values =
            mapOf(
                "email" to "a@example.ch",
                "contact:email" to "a@example.ch",
                "website" to "example.ch",
                "contact:website" to "example.ch",
                "website:booking" to "book.example.ch",
                "reservation:website" to "reserve.example.ch",
                "website:menu" to "menu.example.ch",
                "contact:instagram" to "cafe.example",
                "instagram" to "cafe.example",
                "contact:facebook" to "cafe.example",
                "facebook" to "cafe.example",
                "contact:tripadvisor" to "https://www.tripadvisor.com/123",
                "tripadvisor" to "https://www.tripadvisor.com/123",
                "maxlength" to "8.5",
                // A size limit is kept only when it reads as a size, so it needs a real one here.
                "maxheight" to "2.1",
            )
        for (key in OsmDetails.KEYS) {
            assertNotNull(OsmDetails.from(mapOf(key to (values[key] ?: "yes"))), key)
        }
        assertEquals(
            listOf(WikipediaTarget.Article("de", "Kunsthaus_Zürich", checkLangLinks = true)),
            wikipediaTargets(card = null, facts = mapOf("wikipedia" to "de:Kunsthaus Zürich"), language = "de"),
        )
        assertEquals(
            listOf(WikipediaTarget.Wikidata("Q685038")),
            wikipediaTargets(card = null, facts = mapOf("wikidata" to "Q685038"), language = "de"),
        )
        assertEquals(
            listOf(WikipediaTarget.Article("de", "Zürich", checkLangLinks = true)),
            wikivoyageTargets(card = null, facts = mapOf("wikivoyage" to "de:Zürich"), language = "de"),
        )
    }

    @Test
    fun anElementWithOnlyWikiTagsIsParsedWithoutEmptyOsmDetails() {
        val prefix = "node\t99" + "\t".repeat(OsmDetails.KEYS.size)
        val trailing = "\t".repeat(TRANSIT_MODE_KEYS.size + OsmDetails.CHARGER_OUTPUT_KEYS.size + OsmDetails.MOTORHOME_EXTRA_KEYS.size)
        val suffix = "\t".repeat(OVERPASS_DETAIL_KEYS.size)
        val text = "$prefix\tde:Frauenkirche\tQ123\tde:Dresden$trailing\nend\t1$suffix\n"
        val parsed = assertNotNull(parseOverpassDetails(text))
        assertEquals(
            listOf(
                ElementDetails(
                    OsmId(OsmType.Node, 99),
                    mapOf("wikipedia" to "de:Frauenkirche", "wikidata" to "Q123", "wikivoyage" to "de:Dresden"),
                ),
            ),
            parsed,
        )
        assertNull(OsmDetails.from(parsed.single().facts), "Wikimedia tags alone produce no empty Details section")
    }

    @Test
    fun transitVehicleTagsAreParsedWithoutEmptyOsmDetails() {
        val prefix = "node\t9140785825" + "\t".repeat(OsmDetails.KEYS.size + WIKI_DETAIL_KEYS.size)
        val modeCells =
            TRANSIT_MODE_KEYS.joinToString("\t") { key ->
                when (key) {
                    "tram", "bus", "light_rail", "monorail", "funicular" -> "yes"
                    "aerialway" -> "station"
                    else -> ""
                }
            }
        val trailing = "\t".repeat(OsmDetails.CHARGER_OUTPUT_KEYS.size + OsmDetails.MOTORHOME_EXTRA_KEYS.size)
        val suffix = "\t".repeat(OVERPASS_DETAIL_KEYS.size)
        val text = "$prefix\t$modeCells$trailing\nend\t1$suffix\n"
        val parsed = assertNotNull(parseOverpassDetails(text))
        assertEquals(
            listOf(
                ElementDetails(
                    OsmId(OsmType.Node, 9140785825),
                    mapOf(
                        "tram" to "yes",
                        "bus" to "yes",
                        "light_rail" to "yes",
                        "monorail" to "yes",
                        "funicular" to "yes",
                        "aerialway" to "station",
                    ),
                ),
            ),
            parsed,
        )
        assertNull(OsmDetails.from(parsed.single().facts), "Transit mode tags alone produce no empty Details section")
    }

    @Test
    fun theQueryIsPostedToTheServersInTurnACutOffOrRefusedAnswerGoingToTheNext() =
        runTest {
            val asked = mutableListOf<Pair<String, String?>>()
            val answers = Fixtures.read("zurich.overpass.tsv")
            val engine =
                MockEngine { request ->
                    asked += request.url.host to (request.body as? FormDataContent)?.formData?.get("data")
                    when (request.url.host) {
                        "busy.example" -> respondError(HttpStatusCode.TooManyRequests, headers = headersOf(HttpHeaders.RetryAfter, "120"))
                        "cut.example" -> respond(answers.substringBefore("end\t"), HttpStatusCode.OK)
                        else -> respond(answers, HttpStatusCode.OK)
                    }
                }
            val clock = TestClock()
            val servers =
                listOf("https://busy.example/api/interpreter", "https://cut.example/api/interpreter", "https://ok.example/api/interpreter")
            val overpass = OverpassPlaceDetails(HttpClient(engine) { expectSuccess = false }, { servers }, clock)

            val answer = assertIs<SourceAnswer.Answered<List<ElementDetails>>>(overpass.detailsIn(zurich))
            assertEquals("https://ok.example/api/interpreter", answer.server)
            assertEquals(5, answer.value.size)
            assertEquals(listOf("busy.example", "cut.example", "ok.example"), asked.map { it.first })
            assertEquals(List(3) { overpassDetailsQuery(tileBounds(zurich)) }, asked.map { it.second })
            // The whole zoom-14 tiles the area touches (its map and place index hold them), rounded outward.
            assertTrue("[bbox:47.353710,8.503417,47.398350,8.569336]" in asked.first().second!!)

            // Immediately after, both 429 (120 s) and cut-off/error (30 s) back off.
            asked.clear()
            overpass.detailsIn(zurich)
            assertEquals(listOf("ok.example"), asked.map { it.first })
            // After the 30 s error backoff passes, cut.example is retried while 429 still waits its 120 s Retry-After.
            clock.now += 31.seconds
            asked.clear()
            overpass.detailsIn(zurich)
            assertEquals(listOf("cut.example", "ok.example"), asked.map { it.first }, "the server that said 429 waits its Retry-After")
            clock.now += 90.seconds
            asked.clear()
            overpass.detailsIn(zurich)
            assertEquals("busy.example", asked.first().first)

            val none =
                OverpassPlaceDetails(HttpClient(engine) { expectSuccess = false }, { listOf("https://cut.example/api/interpreter") }, clock)
            assertEquals(SourceAnswer.Unreachable, none.detailsIn(zurich))
        }

    @Test
    fun anEmptyAnswerGoesToTheNextServerAndCountsOnlyWhenEveryServerGaveIt() =
        runTest {
            val asked = mutableListOf<String>()
            val endLine = "end\t1" + "\t".repeat(OVERPASS_DETAIL_KEYS.size) + "\n"
            val engine =
                MockEngine { request ->
                    asked += request.url.host
                    when (request.url.host) {
                        "europe.example", "empty.example" -> respond(endLine, HttpStatusCode.OK)
                        "down.example" -> respondError(HttpStatusCode.GatewayTimeout)
                        else -> respond(Fixtures.read("zurich.overpass.tsv"), HttpStatusCode.OK)
                    }
                }
            val client = HttpClient(engine) { expectSuccess = false }

            fun overpass(vararg hosts: String) = OverpassPlaceDetails(client, { hosts.map { "https://$it/api/interpreter" } })

            // A regional server (dresel.systems' Europe) has nothing for an area elsewhere.
            val planet =
                assertIs<SourceAnswer.Answered<List<ElementDetails>>>(overpass("europe.example", "planet.example").detailsIn(zurich))
            assertEquals(5, planet.value.size)
            assertEquals(listOf("europe.example", "planet.example"), asked)
            val none = assertIs<SourceAnswer.Answered<List<ElementDetails>>>(overpass("europe.example", "empty.example").detailsIn(zurich))
            assertEquals(emptyList(), none.value, "every server found no details: the area has none")
            assertEquals(
                SourceAnswer.Unreachable,
                overpass("europe.example", "down.example").detailsIn(zurich),
                "the server that may hold it failed",
            )
        }

    @Test
    fun offlineDetailsRoutesOutsideEuropeByContinentAndBacksOffOnErrors() =
        runTest {
            val clock = TestClock()
            val fallback = ServerFallback(clock, backOffOnFailure = true)
            val hits = mutableListOf<String>()
            val engine =
                MockEngine { req ->
                    hits += "${req.url.host}${req.url.encodedPath}"
                    when {
                        req.url.host == "ovp.dresel.systems" && req.url.encodedPath == "/api-as/interpreter" -> {
                            respondError(HttpStatusCode.GatewayTimeout)
                        }

                        req.url.host == "overpass-api.de" -> {
                            respond(Fixtures.read("zurich.overpass.tsv"), HttpStatusCode.OK)
                        }

                        else -> {
                            respondError(HttpStatusCode.BadGateway)
                        }
                    }
                }
            val overpass =
                OverpassPlaceDetails(
                    HttpClient(engine) { expectSuccess = false },
                    { ServerDefaults.lists[Service.Overpass].map { it.url } },
                    clock,
                    fallback,
                )
            val tokyoArea = AreaBounds(west = 139.65, south = 35.67, east = 139.75, north = 35.72)
            assertIs<SourceAnswer.Answered<List<ElementDetails>>>(overpass.detailsIn(tokyoArea))
            assertEquals(listOf("ovp.dresel.systems/api-as/interpreter", "overpass-api.de/api/interpreter"), hits)

            // Backed-off /api-as/interpreter is skipped within 30 s.
            clock.now += 10.seconds
            hits.clear()
            assertIs<SourceAnswer.Answered<List<ElementDetails>>>(overpass.detailsIn(tokyoArea))
            assertEquals(listOf("overpass-api.de/api/interpreter"), hits)
        }
}

/** Details of any area: one element per area, named after its west edge. */
private class FakeOverpass : PlaceDetailsSource {
    val asked = mutableListOf<Pair<AreaBounds, Long>>()
    var down = false
    var clock: () -> Long = { 0 }

    /** Runs while a request is out (before it answers). */
    var whileAsked: suspend () -> Unit = {}

    override suspend fun detailsIn(bounds: AreaBounds): SourceAnswer<List<ElementDetails>> {
        asked += bounds to clock()
        whileAsked()
        if (down) return SourceAnswer.Unreachable
        return SourceAnswer.Answered(
            listOf(ElementDetails(OsmId(OsmType.Node, (bounds.west * 100).toLong()), mapOf("phone" to "+41"))),
            "o",
        )
    }
}

private class MemoryDetails : OfflineDetailsStore {
    val kept = mutableMapOf<String, Pair<Long, List<ElementDetails>>>()
    var broken = false

    override fun areas(): Map<String, Long> {
        if (broken) error("disk")
        return kept.mapValues { it.value.first }
    }

    override fun replace(
        area: String,
        fetchedAt: Long,
        details: List<ElementDetails>,
    ) {
        kept[area] = fetchedAt to details
    }

    override fun delete(area: String) {
        kept.remove(area)
    }

    override fun detailsOf(osm: OsmId): KeptDetails? = error("not used")
}

@OptIn(ExperimentalCoroutinesApi::class)
class OfflinePlaceDetailsTest {
    private val zurich = AreaBounds(west = 8.51, south = 47.36, east = 8.56, north = 47.39)
    private val bern = AreaBounds(west = 7.42, south = 46.93, east = 7.47, north = 46.96)
    private val geneva = AreaBounds(6.1, 46.18, 6.17, 46.22)
    private val start = TestClock.START

    private fun area(
        id: String,
        bounds: AreaBounds?,
        status: OfflineMapStatus = OfflineMapStatus.Ready,
    ) = OfflineMap(id = id, name = id, createdAt = 0, status = status, bytes = 0, bounds = bounds)

    private class Running(
        val maps: MutableStateFlow<OfflineMapsState>,
        val overpass: FakeOverpass,
        val store: MemoryDetails,
        var unmetered: Boolean,
    )

    private fun keeping(
        vararg maps: OfflineMap,
        unmetered: Boolean = true,
        store: MemoryDetails = MemoryDetails(),
        test: suspend TestScope.(Running) -> Unit,
    ) = runTest {
        val running = Running(MutableStateFlow<OfflineMapsState>(OfflineMapsState.Ready(maps.toList())), FakeOverpass(), store, unmetered)
        val clock = schedulerClock(start)
        running.overpass.clock = { testScheduler.currentTime }
        val job = Job()
        OfflinePlaceDetails(
            maps = running.maps,
            source = running.overpass,
            store = running.store,
            scope = CoroutineScope(coroutineContext + job),
            unmetered = { running.unmetered },
            clock = clock,
            io = StandardTestDispatcher(testScheduler),
        ).start()
        try {
            test(running)
        } finally {
            job.cancel()
        }
    }

    private fun TestScope.after(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    @Test
    fun eachListedAreasDetailsAreFetchedOneAtATimeTenSecondsApartAndKept() =
        keeping(area("zh", zurich, OfflineMapStatus.Downloading(percent = 10)), area("be", bern), area("lost", null)) { running ->
            after(1.seconds)
            assertEquals(listOf(zurich to 0L), running.overpass.asked)
            after(10.seconds)
            assertEquals(listOf(zurich to 0L, bern to 10_000L), running.overpass.asked)
            assertEquals(setOf("zh", "be"), running.store.kept.keys)
            assertEquals(
                start,
                running.store.kept
                    .getValue("zh")
                    .first,
            )
            assertEquals(
                listOf(OsmId(OsmType.Node, 851)),
                running.store.kept
                    .getValue("zh")
                    .second
                    .map { it.osm },
            )
        }

    @Test
    fun keptDetailsAreFetchedAgainAfterAWeekOnlyOnAnUnmeteredNetwork() =
        keeping(area("zh", zurich), unmetered = false) { running ->
            after(1.seconds)
            assertEquals(1, running.overpass.asked.size, "the first fetch goes out on any network, with the download")
            after(7.days)
            assertEquals(1, running.overpass.asked.size, "a week later, on mobile data: not yet")
            running.unmetered = true
            after(30.minutes)
            assertEquals(2, running.overpass.asked.size)
            assertTrue(
                running.store.kept
                    .getValue("zh")
                    .first > start + 7.days.inWholeMilliseconds,
            )
            after(1.days)
            assertEquals(2, running.overpass.asked.size)
        }

    @Test
    fun aDeletedAreasDetailsAreDeleted() =
        keeping(area("zh", zurich), area("be", bern)) { running ->
            after(15.seconds)
            running.maps.value = OfflineMapsState.Ready(listOf(area("be", bern)))
            after(1.seconds)
            assertEquals(setOf("be"), running.store.kept.keys)
            assertEquals(2, running.overpass.asked.size, "a list with fewer areas fetches nothing")
        }

    @Test
    fun anAreaThatFailedIsTriedAgainLaterAfterTheOthersAndASyncStopsAtTheSecondFailure() =
        keeping(area("zh", zurich), area("be", bern), area("ge", geneva)) { running ->
            running.overpass.down = true
            after(15.seconds)
            assertEquals(listOf(zurich, bern), running.overpass.asked.map { it.first }, "no connection fails every area alike")
            running.overpass.down = false
            running.overpass.asked.clear()
            after(30.minutes + 20.seconds)
            assertEquals(listOf(6.1, 8.51, 7.42), running.overpass.asked.map { it.first.west }, "the areas that failed go last")
            assertEquals(setOf("zh", "be", "ge"), running.store.kept.keys)
        }

    @Test
    fun anAreaThatKeepsFailingWaitsTwiceAsLongEachTimeUpToADay() =
        keeping(area("zh", zurich)) { running ->
            running.overpass.down = true
            after(32.hours)
            val minutes = running.overpass.asked.map { it.second / 60_000 }
            // Failed at 0, then after 30 min, 1 h, 2 h, 4 h, 8 h, 16 h (each from the failure before).
            assertEquals(listOf(0L, 30, 90, 210, 450, 930, 1890), minutes)
            after(24.hours)
            assertEquals(
                1890L + 24 * 60,
                running.overpass.asked
                    .last()
                    .second / 60_000,
                "at most a day apart",
            )
            running.overpass.down = false
            after(24.hours)
            assertEquals(setOf("zh"), running.store.kept.keys)
        }

    @Test
    fun anAreaDeletedWhileItIsAskedAboutIsNotKeptAndTheNextDeletedOneNotAsked() =
        keeping(area("zh", zurich), area("be", bern), area("ge", geneva)) { running ->
            running.overpass.whileAsked = {
                if (running.overpass.asked.size == 1) running.maps.value = OfflineMapsState.Ready(listOf(area("ge", geneva)))
            }
            after(1.minutes)
            assertEquals(listOf(8.51, 6.1), running.overpass.asked.map { it.first.west })
            assertEquals(setOf("ge"), running.store.kept.keys)
        }

    @Test
    fun aSyncStartedByANewAreaWaitsTheGapAfterTheLastRequest() =
        keeping(area("zh", zurich)) { running ->
            after(3.seconds)
            running.maps.value = OfflineMapsState.Ready(listOf(area("zh", zurich), area("be", bern)))
            after(1.seconds)
            assertEquals(1, running.overpass.asked.size)
            after(6.seconds)
            assertEquals(listOf(0L, 10_000L), running.overpass.asked.map { it.second })
        }

    @Test
    fun aDiskThatFailsIsTriedAgainAtTheNextTick() =
        keeping(area("zh", zurich), store = MemoryDetails().apply { broken = true }) { running ->
            after(1.seconds)
            assertEquals(emptyList(), running.overpass.asked)
            running.store.broken = false
            after(30.minutes)
            assertEquals(1, running.overpass.asked.size)
        }
}
