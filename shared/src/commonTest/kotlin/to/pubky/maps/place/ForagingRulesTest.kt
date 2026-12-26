package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.photonReverseUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ForagingRulesTest {
    private val zurichPhotonFixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/search/zuerich.photon.json".toPath()) { readUtf8() }
    private val zurichCell = ForagingCell(473, 85)

    @Test
    fun photonReverseUrlFormatsCellCentreAndLanguage() {
        val url = photonReverseUrl("https://photon.komoot.io", GeoPoint(47.35, 8.55))
        assertEquals("https://photon.komoot.io/reverse?lat=47.35&lon=8.55&lang=en", url)
    }

    @Test
    fun parsesRecordedZurichPhotonFixtureAndResolvesCantonRule() {
        val region = parsePhotonRegion(zurichPhotonFixture)
        assertEquals(ForagingRegion(countryCode = "CH", country = "Schweiz", state = "Zürich"), region)

        val rule = foragingRuleFor(region!!)
        assertNotNull(rule)
        assertEquals("Canton Zürich, Switzerland", rule.regionLabel)
        assertTrue("1 kg/person/day" in rule.summary, rule.summary)
        assertTrue("VAPKO" in rule.extraNote.orEmpty(), rule.extraNote.orEmpty())
    }

    @Test
    fun swissCantonAliasesAndCountriesMapToVerifiedRules() {
        assertEquals("GR", swissCantonCode("Canton of Graubünden"))
        assertEquals("GR", swissCantonCode("Grisons"))
        assertEquals("LU", swissCantonCode("Lucerne"))
        assertEquals("GE", swissCantonCode("Genève"))
        assertEquals("VD", swissCantonCode("Waadt"))
        assertEquals("VS", swissCantonCode("Wallis"))
        assertEquals("VS", swissCantonCode("Valais/Wallis"))
        assertEquals("FR", swissCantonCode("Fribourg/Freiburg"))
        assertEquals("BE", swissCantonCode("Bern/Berne"))
        assertEquals("SG", swissCantonCode("Sankt Gallen"))

        val de = foragingRuleFor(ForagingRegion("DE", "Germany", "Baden-Württemberg"))!!
        assertTrue("BNatSchG" in de.summary, de.summary)

        val at = foragingRuleFor(ForagingRegion("AT", "Austria", "Salzburg"))!!
        assertTrue("2 kg/person/day" in at.summary, at.summary)

        val tirol = foragingRuleFor(ForagingRegion("AT", "Austria", "Tyrol"))!!
        assertEquals(19 to 7, tirol.nightClosedHours)

        val fr = foragingRuleFor(ForagingRegion("FR", "France", "Auvergne-Rhône-Alpes"))!!
        assertTrue("5 L/person/day" in fr.summary, fr.summary)

        val it = foragingRuleFor(ForagingRegion("IT", "Italy", "Lombardy"))!!
        assertTrue("tesserino" in it.summary, it.summary)

        val gb = foragingRuleFor(ForagingRegion("GB", "United Kingdom", "England"))!!
        assertTrue("Theft Act 1968" in gb.summary, gb.summary)

        assertNull(foragingRuleFor(ForagingRegion("US", "United States", "Oregon")))
    }

    @Test
    fun all26SwissCantonsAndLiechtensteinMatchVapkoTable() {
        // Source: https://www.vapko.ch/de/oekologie/kantonale-und-kommunale-pilzsammelbestimmungen (read 2026-12-23).
        data class ExpectedRow(
            val countryCode: String,
            val state: String?,
            val label: String,
            val closedDays: IntRange? = null,
            val nightHours: Pair<Int, Int>? = null,
            val nightNoHours: Boolean = false,
            val textMustContain: List<String> = emptyList(),
        )

        val rows =
            listOf(
                ExpectedRow("CH", "Aargau", "Canton Aargau, Switzerland", textMustContain = listOf("Organised picking prohibited")),
                ExpectedRow(
                    "CH",
                    "Appenzell Innerrhoden",
                    "Canton Appenzell Innerrhoden, Switzerland",
                    textMustContain = listOf("2 kg/person/day"),
                ),
                ExpectedRow(
                    "CH",
                    "Appenzell Ausserrhoden",
                    "Canton Appenzell Ausserrhoden, Switzerland",
                    textMustContain = listOf("2 kg/person/day"),
                ),
                ExpectedRow("CH", "Bern", "Canton Bern, Switzerland", textMustContain = listOf("2 kg/person/day")),
                ExpectedRow(
                    "CH",
                    "Basel-Landschaft",
                    "Canton Basel-Landschaft, Switzerland",
                    textMustContain = listOf("No special cantonal rules"),
                ),
                ExpectedRow("CH", "Basel-Stadt", "Canton Basel-Stadt, Switzerland", textMustContain = listOf("No special cantonal rules")),
                ExpectedRow(
                    "CH",
                    "Fribourg",
                    "Canton Fribourg, Switzerland",
                    nightHours = 20 to 7,
                    textMustContain = listOf("2 kg/person/day"),
                ),
                ExpectedRow("CH", "Geneva", "Canton Geneva, Switzerland", textMustContain = listOf("2 kg/person/day")),
                ExpectedRow("CH", "Glarus", "Canton Glarus, Switzerland", closedDays = 1..10, textMustContain = listOf("2 kg/person/day")),
                ExpectedRow(
                    "CH",
                    "Grisons",
                    "Canton Graubünden, Switzerland",
                    closedDays = 1..10,
                    textMustContain = listOf("2 kg/person/day", "groups over 3"),
                ),
                ExpectedRow("CH", "Jura", "Canton Jura, Switzerland", textMustContain = listOf("2 kg/person/day")),
                ExpectedRow(
                    "CH",
                    "Lucerne",
                    "Canton Luzern, Switzerland",
                    closedDays = 1..7,
                    textMustContain = listOf("2 kg/person/day", "0.5 kg morels"),
                ),
                ExpectedRow("CH", "Neuchâtel", "Canton Neuchâtel, Switzerland", textMustContain = listOf("No special cantonal rules")),
                ExpectedRow(
                    "CH",
                    "Nidwalden",
                    "Canton Nidwalden, Switzerland",
                    textMustContain = listOf("1 kg/person/day", "No organised picking"),
                ),
                ExpectedRow(
                    "CH",
                    "Obwalden",
                    "Canton Obwalden, Switzerland",
                    closedDays = 1..7,
                    nightNoHours = true,
                    textMustContain = listOf("2 kg/person/day", "0.5 kg morels"),
                ),
                ExpectedRow("CH", "St. Gallen", "Canton St. Gallen, Switzerland", textMustContain = listOf("rules vary by municipality")),
                ExpectedRow("CH", "Schaffhausen", "Canton Schaffhausen, Switzerland", textMustContain = listOf("Buchberg and Rüdlingen")),
                ExpectedRow("CH", "Solothurn", "Canton Solothurn, Switzerland", textMustContain = listOf("1998 ordinance repealed")),
                ExpectedRow(
                    "CH",
                    "Schwyz",
                    "Canton Schwyz, Switzerland",
                    textMustContain = listOf("2 kg/person/day", "1 kg morels", "No organised picking"),
                ),
                ExpectedRow("CH", "Thurgau", "Canton Thurgau, Switzerland", textMustContain = listOf("1 kg/person/day")),
                ExpectedRow(
                    "CH",
                    "Ticino",
                    "Canton Ticino, Switzerland",
                    nightHours = 20 to 7,
                    textMustContain = listOf("3 kg/person/day"),
                ),
                ExpectedRow(
                    "CH",
                    "Uri",
                    "Canton Uri, Switzerland",
                    textMustContain = listOf("3 kg/person/day", "0.5 kg morels", "2 kg chanterelles", "1 April"),
                ),
                ExpectedRow("CH", "Vaud", "Canton Vaud, Switzerland", nightHours = 20 to 7, textMustContain = listOf("2 kg/person/day")),
                ExpectedRow("CH", "Valais/Wallis", "Canton Valais, Switzerland", textMustContain = listOf("No special cantonal rules")),
                ExpectedRow("CH", "Zug", "Canton Zug, Switzerland", textMustContain = listOf("No special cantonal rules")),
                ExpectedRow("CH", "Zürich", "Canton Zürich, Switzerland", closedDays = 1..10, textMustContain = listOf("1 kg/person/day")),
                ExpectedRow(
                    "LI",
                    null,
                    "Liechtenstein",
                    closedDays = 1..10,
                    nightHours = 20 to 8,
                    textMustContain = listOf("2 kg/person/day", "1 kg porcini", "No organised picking"),
                ),
            )

        assertEquals(27, rows.size)
        for (row in rows) {
            val rule = foragingRuleFor(ForagingRegion(row.countryCode, null, row.state))
            assertNotNull(rule, "Missing rule for ${row.countryCode}/${row.state}")
            assertEquals(row.label, rule.regionLabel, row.state ?: row.countryCode)
            assertEquals(row.closedDays, rule.closedDaysOfMonth, row.label)
            assertEquals(row.nightHours, rule.nightClosedHours, row.label)
            assertEquals(row.nightNoHours, rule.closedAtNightNoHours, row.label)
            for (fragment in row.textMustContain) {
                assertTrue(fragment in rule.summary, "${row.label}: expected '$fragment' in '${rule.summary}'")
            }
        }
    }

    @Test
    fun closedDaysAndNightBansEvaluateInLocalTimeZone() {
        val zh = foragingRuleFor(ForagingRegion("CH", "Switzerland", "Zürich"))!!
        // 2026-09-01 00:30 CEST (UTC+2) -> 2026-08-31 22:30 UTC is already Sept 1 in Zürich.
        val closedStatus = zh.statusAt(Instant.parse("2026-08-31T22:30:00Z"))
        assertIs<ForagingRuleStatus.Closed>(closedStatus)
        assertEquals("Picking closed today", closedStatus.bannerTitle)
        assertEquals("Closed 1st–10th of each month", closedStatus.reason)

        // Sept 11 in Zürich -> Open today.
        assertEquals(ForagingRuleStatus.Open("Open today"), zh.statusAt(Instant.parse("2026-09-11T08:00:00Z")))

        val fribourg = foragingRuleFor(ForagingRegion("CH", "Switzerland", "Fribourg"))!!
        // 21:30 CEST (19:30 UTC) -> closed at night (20:00–07:00).
        val nightClosed = fribourg.statusAt(Instant.parse("2026-09-15T19:30:00Z"))
        assertIs<ForagingRuleStatus.Closed>(nightClosed)
        assertEquals("Picking closed at night", nightClosed.bannerTitle)
        assertEquals("Closed 20:00–07:00", nightClosed.reason)
        // 10:00 CEST (08:00 UTC) -> Open now.
        assertEquals(ForagingRuleStatus.Open("Open now"), fribourg.statusAt(Instant.parse("2026-09-15T08:00:00Z")))

        val tirol = foragingRuleFor(ForagingRegion("AT", "Austria", "Tyrol"))!!
        assertIs<ForagingRuleStatus.Closed>(tirol.statusAt(Instant.parse("2026-09-15T18:00:00Z"))) // 20:00 CEST
        assertEquals(ForagingRuleStatus.Open("Open now"), tirol.statusAt(Instant.parse("2026-09-15T08:00:00Z"))) // 10:00 CEST

        val ow = foragingRuleFor(ForagingRegion("CH", "Switzerland", "Obwalden"))!!
        // 15th at 23:00 CEST -> closed days passed, night hours not specified in VAPKO table.
        assertEquals(ForagingRuleStatus.Open("Open today, not at night"), ow.statusAt(Instant.parse("2026-09-15T21:00:00Z")))
        assertIs<ForagingRuleStatus.Closed>(ow.statusAt(Instant.parse("2026-09-05T10:00:00Z")))

        val li = foragingRuleFor(ForagingRegion("LI", null, null))!!
        assertIs<ForagingRuleStatus.Closed>(li.statusAt(Instant.parse("2026-09-05T10:00:00Z")))
        assertIs<ForagingRuleStatus.Closed>(li.statusAt(Instant.parse("2026-09-15T05:30:00Z"))) // 07:30 CEST (20:00–08:00)
        assertEquals(ForagingRuleStatus.Open("Open now"), li.statusAt(Instant.parse("2026-09-15T10:00:00Z"))) // 12:00 CEST

        val so = foragingRuleFor(ForagingRegion("CH", "Switzerland", "Solothurn"))!!
        assertEquals(ForagingRuleStatus.General, so.statusAt(Instant.parse("2026-09-05T10:00:00Z")))

        val de = foragingRuleFor(ForagingRegion("DE", "Germany", null))!!
        assertEquals(ForagingRuleStatus.General, de.statusAt(Instant.parse("2026-09-05T10:00:00Z")))
    }

    @Test
    fun parsesStateAndCountryFromAreaFeatureNamesWhenFieldsAbsent() {
        val geoJson =
            """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "properties": {
                    "type": "state",
                    "name": "Graubünden",
                    "countrycode": "CH"
                  },
                  "geometry": { "type": "Point", "coordinates": [9.53, 46.85] }
                },
                {
                  "type": "Feature",
                  "properties": {
                    "type": "country",
                    "name": "Schweiz",
                    "countrycode": "CH"
                  },
                  "geometry": { "type": "Point", "coordinates": [8.23, 46.81] }
                }
              ]
            }
            """.trimIndent()
        val region = parsePhotonRegion(geoJson)
        assertEquals(ForagingRegion(countryCode = "CH", country = "Schweiz", state = "Graubünden"), region)
        val rule = foragingRuleFor(region!!)
        assertEquals("Canton Graubünden, Switzerland", rule?.regionLabel)
    }

    @Test
    fun httpRegionSourceFallsBackToWorkingPhotonServer() =
        runTest {
            val asked = mutableListOf<String>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        val url = request.url.toString()
                        asked += url
                        if (url.startsWith("https://bad.example")) {
                            respondError(HttpStatusCode.ServiceUnavailable)
                        } else {
                            respond(
                                content = zurichPhotonFixture,
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                    },
                )
            val source = HttpForagingRegionSource(client)
            val answer = source.regionOf(listOf("https://bad.example", "https://good.example"), zurichCell)

            assertIs<SourceAnswer.Answered<ForagingRegion?>>(answer)
            assertEquals("Zürich", answer.value?.state)
            assertEquals("CH", answer.value?.countryCode)
            assertEquals(2, asked.size)
            assertTrue(asked[1].startsWith("https://good.example/reverse?lat=47.35&lon=8.55"), asked[1])
        }

    @Test
    fun foragingLayerCachesRegionPerCellRetriesUnavailableAndClearsOnServerChange() =
        runTest {
            var calls = 0
            var failNext = true
            val layer =
                ForagingLayer(
                    source = { _, _ -> SourceAnswer.Answered(emptyMap(), "https://om.example") },
                    scope = this,
                    regionSource = { _, _ ->
                        calls++
                        if (failNext) {
                            SourceAnswer.Unreachable
                        } else {
                            SourceAnswer.Answered(ForagingRegion("CH", "Switzerland", "Zürich"), "https://photon.example")
                        }
                    },
                )

            // First lookup fails -> Unavailable.
            layer.lookupRegion(zurichCell, listOf("https://p1.example"))
            runCurrent()
            assertEquals(CellRegionLookup.Unavailable, layer.regions.value[zurichCell])
            assertEquals(1, calls)

            // Second lookup retries because previous result was Unavailable, and succeeds.
            failNext = false
            layer.lookupRegion(zurichCell, listOf("https://p1.example"))
            runCurrent()
            assertEquals(
                CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                layer.regions.value[zurichCell],
            )
            assertEquals(2, calls)

            // Third lookup with same servers uses cached Ready result.
            layer.lookupRegion(zurichCell, listOf("https://p1.example"))
            runCurrent()
            assertEquals(2, calls)

            // Changing the Photon server list clears cached regions and asks again.
            layer.lookupRegion(zurichCell, listOf("https://p2.example"))
            runCurrent()
            assertEquals(3, calls)
        }

    @Test
    fun cancellingInFlightLookupClearsLoadingSoLaterTapRetries() =
        runTest {
            val pending = CompletableDeferred<SourceAnswer<ForagingRegion?>>()
            var calls = 0
            val layer =
                ForagingLayer(
                    source = { _, _ -> SourceAnswer.Answered(emptyMap(), "https://om.example") },
                    scope = this,
                    regionSource = { _, _ ->
                        calls++
                        if (calls == 1) {
                            pending.await()
                        } else {
                            SourceAnswer.Answered(ForagingRegion("CH", "Switzerland", "Zürich"), "https://photon.example")
                        }
                    },
                )

            layer.lookupRegion(zurichCell, listOf("https://p1.example"))
            runCurrent()
            assertEquals(CellRegionLookup.Loading, layer.regions.value[zurichCell])

            // Closing or hiding the layer cancels the in-flight request; Loading must clear.
            layer.hide()
            runCurrent()
            assertNull(layer.regions.value[zurichCell])

            // A later tap retries cleanly and resolves Ready.
            layer.lookupRegion(zurichCell, listOf("https://p1.example"))
            runCurrent()
            assertEquals(
                CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                layer.regions.value[zurichCell],
            )
            assertEquals(2, calls)
        }

    @Test
    fun coveredRuleSourcesListEveryCountryAll26CantonsAndCheckDates() {
        assertEquals(7, FORAGING_RULE_SOURCES.size)
        for (entry in FORAGING_RULE_SOURCES) {
            assertTrue(entry.region.isNotBlank(), "blank region")
            assertTrue(entry.detail.isNotBlank(), "blank detail for ${entry.region}")
            assertTrue(entry.source.isNotBlank(), "blank source for ${entry.region}")
            assertTrue(entry.checkedDate.isNotBlank(), "blank date for ${entry.region}")
        }
        val ch = FORAGING_RULE_SOURCES.first { "Switzerland" in it.region }
        val cantons =
            listOf(
                "Aargau",
                "Appenzell Ausserrhoden",
                "Appenzell Innerrhoden",
                "Basel-Landschaft",
                "Basel-Stadt",
                "Bern",
                "Fribourg",
                "Geneva",
                "Glarus",
                "Graubünden",
                "Jura",
                "Luzern",
                "Neuchâtel",
                "Nidwalden",
                "Obwalden",
                "Schaffhausen",
                "Schwyz",
                "Solothurn",
                "St. Gallen",
                "Thurgau",
                "Ticino",
                "Uri",
                "Valais",
                "Vaud",
                "Zug",
                "Zürich",
            )
        for (canton in cantons) {
            assertTrue(canton in ch.detail, "Missing Swiss canton $canton in ${ch.detail}")
        }
        for (country in listOf("Liechtenstein", "Austria", "Tyrol", "France", "Germany", "Italy", "United Kingdom")) {
            assertTrue(
                FORAGING_RULE_SOURCES.any { country in it.region || country in it.detail },
                "Missing $country in FORAGING_RULE_SOURCES",
            )
        }
    }
}
