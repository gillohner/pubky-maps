package to.pubky.maps.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ServerConfigTest {
    private val defaults = ServerDefaults.lists

    @Test
    fun everyServiceHasADefaultList() {
        for (service in Service.entries) assertTrue(defaults[service].isNotEmpty(), "$service")
    }

    @Test
    fun theMapStylesHaveAFallbackForEachTheme() {
        assertTrue(defaults.mapStyles(darkTheme = false).size >= 2)
        assertTrue(defaults.mapStyles(darkTheme = true).size >= 2)
        assertEquals(defaults[Service.MapStyleLight], defaults.mapStyles(darkTheme = false))
        assertEquals(defaults[Service.MapStyleDark], defaults.mapStyles(darkTheme = true))
    }

    @Test
    fun everyDefaultIsAValidHttpsAddressInItsNormalForm() {
        for (service in Service.entries) {
            for (entry in defaults[service]) {
                val parsed = ServerUrl.parse(entry.url)
                assertTrue(parsed is ServerUrl.Valid && parsed.url == entry.url, entry.url)
                assertTrue(entry.url.startsWith("https://"), entry.url)
            }
        }
    }

    @Test
    fun everyDefaultMapStyleCreditsOpenStreetMap() {
        for (entry in defaults[Service.MapStyleLight] + defaults[Service.MapStyleDark]) {
            assertTrue(entry.attribution.any { it.url == "https://www.openstreetmap.org/copyright" }, entry.name)
        }
    }

    @Test
    fun theDefaultMapStylesDoNotDependOnSynonym() {
        for (entry in defaults[Service.MapStyleLight] + defaults[Service.MapStyleDark]) {
            assertTrue(!SynonymHosts.isSynonymServer(entry.url), entry.url)
        }
    }

    @Test
    fun theDefaultsFollowThePubkySdk() {
        assertEquals(listOf("https://pkarr.pubky.app", "https://pkarr.pubky.org"), defaults[Service.PkarrRelay].map { it.url })
        assertEquals(listOf("https://httprelay.pubky.app/inbox"), defaults[Service.AuthRelay].map { it.url })
    }

    @Test
    fun passportOpensItsProductionPageAlone() {
        // Staging keeps other identities, so it is no fallback of the production page.
        assertEquals(listOf("https://passport.pubky.app"), defaults[Service.Passport].map { it.url })
    }

    @Test
    fun allAttributionListsEachCreditOnce() {
        val credits = defaults.allAttribution()

        assertTrue(ServerDefaults.openStreetMap in credits)
        // Search's data source is credited too.
        assertTrue(ServerDefaults.photon in credits)
        assertEquals(listOf(ServerDefaults.photon, ServerDefaults.openStreetMap), defaults.searchAttribution())

        assertEquals(credits.distinct(), credits)
        assertEquals(1, credits.count { it.url == "https://www.openstreetmap.org/copyright" })
    }

    @Test
    fun aServiceWithoutServersIsRejected() {
        val lists = Service.entries.associateWith { defaults[it] }

        assertFailsWith<IllegalArgumentException> { ServerLists(lists - Service.Nexus) }
        assertFailsWith<IllegalArgumentException> { ServerLists(lists + (Service.Photon to emptyList())) }
    }

    @Test
    fun theExperimentalNexusIsListedOnlyOnExperimental() {
        assertEquals(
            listOf("https://18480--main--music-node--gil.coder.riginode.xyz"),
            defaults[Service.ExperimentalNexus].map { it.url },
        )
        assertEquals("Nexus (typed posts, experimental)", defaults[Service.ExperimentalNexus].single().name)
        assertEquals(Service.entries - Service.ExperimentalNexus, Service.listed)
        assertEquals(
            27,
            Service.listed.size,
            "Server lists counts the lists it always did, Offline regions, Pubky Passport, the five map layer lists, " +
                "BTC Map, Wikipedia, Wikivoyage, Mangrove, Open-Meteo, Live charger status, Transit routes and Fuel prices",
        )
    }

    @Test
    fun departuresDefaultsIncludeOpendataChAndTransitous() {
        val departures = defaults[Service.Departures]
        assertEquals(listOf("https://transport.opendata.ch", "https://api.transitous.org"), departures.map { it.url })
        assertEquals(listOf(DeparturesApi.TransportApi, DeparturesApi.Motis), departures.map { it.departuresApi })
        assertEquals(listOf(ServerDefaults.opendataChTimetable), departures[0].attribution)
        assertEquals(listOf(ServerDefaults.transitous), departures[1].attribution)
    }

    @Test
    fun serviceKeysAreStableAndUnique() {
        assertEquals(
            Service.entries.size,
            Service.entries
                .map { it.key }
                .toSet()
                .size,
        )
        for (service in Service.entries) assertEquals(service, Service.fromKey(service.key))
        assertEquals(null, Service.fromKey("not_a_service"))
    }

    @Test
    fun aCreditLineKeepsTheCopyrightSignWithWhatItCredits() {
        assertEquals("©\u00A0OpenStreetMap contributors", ServerDefaults.openStreetMap.lineLabel)
        assertEquals("©\u00A0OpenMapTiles", AttributionLink("© OpenMapTiles", "https://www.openmaptiles.org/").lineLabel)
        assertEquals("Routing: Valhalla by FOSSGIS", ServerDefaults.fossgisRouting.lineLabel)
    }
}
