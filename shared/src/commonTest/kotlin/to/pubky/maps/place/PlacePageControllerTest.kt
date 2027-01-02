package to.pubky.maps.place

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.TestClock
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.DROPPED_PIN
import to.pubky.maps.map.departureStop
import to.pubky.maps.map.droppedPin
import to.pubky.maps.map.savedPointPlace
import to.pubky.maps.map.toPlaceRef
import to.pubky.maps.osm.LocalCreatedOsmPlace
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.OsmEditAnswer
import to.pubky.maps.osm.OsmEditBatchItem
import to.pubky.maps.osm.OsmEditController
import to.pubky.maps.osm.OsmEditFetchResult
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmEdits
import to.pubky.maps.osm.OsmNearbyFetchResult
import to.pubky.maps.osm.OsmNoteAuth
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedEntry
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

/** Answers from the recorded fixtures; each source can be made unreachable or held back. */
internal class FakePlaceData : PlaceData {
    var pinakesDown = false
    var nexusDown = false

    /** Only Nexus' posts (replies and photos) do not answer. */
    var postsDown = false
    var repliesDown = false
    var embedsDown = false
    var cardGate: CompletableDeferred<Unit>? = null
    val viewers = mutableListOf<String?>()
    val askedLinks = mutableListOf<List<String>>()
    val askedCards = mutableListOf<List<String>>()
    val askedPeople = mutableListOf<List<String>>()
    val replyPages = mutableListOf<Int>()
    val embedPages = mutableListOf<Int>()

    /** Replies Nexus has for the Schober (newest first), 20 per page. */
    var replies: List<PlacePost> = parseNexusPosts(PlaceFixtures.read("nexus-replies-schober.json"), PlaceFixtures.NEXUS)

    /** Embed posts Nexus has for the Schober (newest first), 40 per page. */
    var embeds: List<PlacePost> = parseNexusPosts(PlaceFixtures.read("nexus-embeds-schober.json"), PlaceFixtures.NEXUS)

    /** The OSM details the Schober's card brings; null keeps the recorded card's (none). */
    var schoberFacts: Map<String, String>? = null

    /** Extra cards returned by [card] for any matching URI before falling back to [SCHOBER]. */
    var cardsByUri: Map<String, PlaceCardInfo> = emptyMap()

    /** Extra cards returned by [resolve] for any matching URI before checking [resolves]. */
    var resolvedCardsByUri: Map<String, PlaceCardInfo> = emptyMap()

    private fun <T> pinakes(value: () -> T): SourceAnswer<T> =
        if (pinakesDown) SourceAnswer.Unreachable else SourceAnswer.Answered(value(), "p")

    private fun <T> nexus(value: () -> T): SourceAnswer<T> =
        if (nexusDown) SourceAnswer.Unreachable else SourceAnswer.Answered(value(), "n")

    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("the place page reads one card")

    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> {
        askedCards += uris
        cardGate?.await()
        return pinakes {
            uris.firstNotNullOfOrNull { cardsByUri[it] } ?: if (SCHOBER in uris) {
                parsePinakesCard(PlaceFixtures.read("pinakes-card-schober.json")).let { card ->
                    schoberFacts?.let { card.copy(facts = it) } ?: card
                }
            } else {
                null
            }
        }
    }

    /** The recorded answer (a fixture file) of each link Pinakes reads on demand; any other it could not read. */
    var resolves: Map<String, String> = emptyMap()
    var resolveGate: CompletableDeferred<Unit>? = null

    /** Only reads on demand do not answer (their rate limit, a timeout). */
    var resolveDown = false
    val resolved = mutableListOf<String>()

    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> {
        resolved += uri
        resolveGate?.await()
        if (resolveDown) return SourceAnswer.Unreachable
        return pinakes { resolvedCardsByUri[uri] ?: resolves[uri]?.let { parseResolvedCard(PlaceFixtures.read(it)) } }
    }

    override suspend fun placesIn(
        bbox: GeoBox,
        cursor: String?,
    ) = pinakes { parseMapPlaces(PlaceFixtures.read("pinakes-bbox-zurich.json")) }

    override suspend fun views(
        uris: List<String>,
        viewer: String?,
    ): SourceAnswer<List<ResourceView>> {
        viewers += viewer
        askedLinks += uris
        return nexus {
            parseNexusResourceViews(PlaceFixtures.read("nexus-by-ids-zurich.json"))
                .filter { it.uri in uris }
                .map { view ->
                    if (view.uri == SCHOBER) {
                        view.copy(
                            replies = replies.size,
                            embeds = embeds.size,
                            tags =
                                view.tags.map {
                                    if (it.label == "cake" &&
                                        viewer != null
                                    ) {
                                        it.copy(tagUri = "pubky://$viewer/t")
                                    } else {
                                        it
                                    }
                                },
                        )
                    } else {
                        view
                    }
                }
        }
    }

    override suspend fun posts(
        resourceId: String,
        embeds: Boolean,
        skip: Int,
        limit: Int,
    ): SourceAnswer<List<PlacePost>> {
        val streamDown = postsDown || if (embeds) embedsDown else repliesDown
        return if (streamDown) {
            SourceAnswer.Unreachable
        } else {
            nexus {
                if (embeds) {
                    embedPages += skip
                    this.embeds.drop(skip).take(limit)
                } else {
                    replyPages += skip
                    replies.drop(skip).take(limit)
                }
            }
        }
    }

    override suspend fun people(
        ids: List<String>,
        viewer: String?,
    ): SourceAnswer<List<PlacePerson>> {
        askedPeople += ids
        return nexus {
            parseNexusUsers(PlaceFixtures.read("nexus-users.json"), PlaceFixtures.NEXUS)
                .filter { it.id in ids }
                .map { if (it.name == "Pinakes Test 5") it.copy(followed = true) else it }
        }
    }

    companion object {
        const val SCHOBER = "https://www.openstreetmap.org/node/270803095"

        /** A café nobody on Pubky referenced: Pinakes knows it only once asked to read it. */
        const val CAFE_8 = "https://www.openstreetmap.org/node/10297992469"
    }
}

/** Tags kept for an offline area holding the Schober, fetched at [fetchedAt]; records the links asked about. */
internal class KeptSchober(
    val fetchedAt: Long,
) : KeptPlaceSocial {
    val asked = mutableListOf<List<String>>()

    override fun socialOf(uris: List<String>): KeptSocial? {
        asked += uris
        if (FakePlaceData.SCHOBER !in uris) return null
        val tag = PlaceTag(label = "kept", count = 2, taggers = listOf(PlaceFixtures.TESTER, "someoneelse"), mine = false)
        return KeptSocial(PlaceSocial(listOf(tag), resourceIds = listOf("r"), replyCount = 1, embedCount = 0), fetchedAt)
    }
}

/** Runs what is sent to it only when told to: a disk read still under way. */
private class HeldDispatcher : CoroutineDispatcher() {
    private val held = ArrayDeque<Runnable>()

    val waiting: Int get() = held.size

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        held += block
    }

    fun runAll() {
        while (held.isNotEmpty()) held.removeFirst().run()
    }
}

private class MemoryPlaceCache : PlaceCache {
    val saved = mutableMapOf<String, PlaceSnapshot>()

    override fun read(uri: String) = saved[uri]

    override fun write(snapshot: PlaceSnapshot) {
        saved[snapshot.uri] = snapshot
    }
}

class PlacePageControllerTest {
    private val schober =
        PlaceRef(
            uri = FakePlaceData.SCHOBER,
            name = "Conditorei schober",
            point = null,
            osm = OsmId(OsmType.Node, 270803095),
            source = PlaceSource.Pinakes,
        )

    private fun TestScope.controller(
        data: PlaceData,
        cache: PlaceCache? = null,
        viewer: String? = null,
        kept: KeptPlaceSocial? = null,
        clock: Clock = Clock.System,
        localities: OfflineLocality? = null,
        details: KeptPlaceDetails? = null,
        wikipedia: WikipediaSource? = null,
        wikivoyage: WikipediaSource? = null,
        mangrove: MangroveSource? = null,
        language: String = "en",
        io: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        followed: FollowedPlaceSource? = null,
        localOsmEdits: StateFlow<Map<OsmId, LocalOsmEdit>>? = null,
        localCreatedOsmPlaces: StateFlow<List<LocalCreatedOsmPlace>>? = null,
    ) = PlacePageController(
        data = data,
        cache = cache,
        scope = this,
        kept = kept,
        viewer = { viewer },
        clock = clock,
        io = io,
        localities = localities,
        details = details,
        wikipedia = wikipedia,
        wikivoyage = wikivoyage,
        mangrove = mangrove,
        language = { language },
        followed = followed,
        localOsmEdits = localOsmEdits,
        localCreatedOsmPlaces = localCreatedOsmPlaces,
    )

    /** The offline areas keep Café Rosa's details (or every element's), fetched at 5,000; records what was asked. */
    private class KeptRosa(
        val everyElement: Boolean = false,
    ) : KeptPlaceDetails {
        val asked = mutableListOf<OsmId>()

        override fun detailsOf(osm: OsmId): KeptDetails? {
            asked += osm
            return KeptDetails(mapOf("opening_hours" to "Mo-Su 08:00-18:00", "phone" to "+41 44 000 00 00"), fetchedAt = 5_000).takeIf {
                everyElement || osm == OsmId(OsmType.Node, 42)
            }
        }
    }

    @Test
    fun aPlaceWithNoCardShowsTheDetailsTheOfflineAreasKeepWithTheirDate() =
        runTest {
            val details = KeptRosa()
            val pages =
                controller(
                    FakePlaceData().apply {
                        pinakesDown = true
                        nexusDown = true
                    },
                    details = details,
                )
            pages.open(tapped)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals(listOf(OsmId(OsmType.Node, 42)), details.asked)
            assertEquals("Mo-Su 08:00-18:00", page.osm?.openingHours)
            assertEquals("+41 44 000 00 00", page.osm?.phone)
            assertEquals(5_000, page.shownAt, "the offline note dates the details")
        }

    @Test
    fun keptHoursComeInTheUpdateThatEndsTheCardsLoadingSoTheHeldLineNeverGoes() =
        runTest {
            // Pinakes unreachable, then a cached card without OSM details: each page shown either holds
            // the hours line or shows the hours, never a moment with neither.
            val cache = MemoryPlaceCache()
            controller(FakePlaceData(), cache, details = KeptRosa(everyElement = true)).apply { open(schober) }
            advanceUntilIdle()
            for (place in listOf(tapped, schober)) {
                val shown = mutableListOf<PlacePageState>()
                val pages = controller(FakePlaceData().apply { pinakesDown = true }, cache, details = KeptRosa(everyElement = true))
                val collecting =
                    backgroundScope.launch(
                        UnconfinedTestDispatcher(testScheduler),
                    ) { pages.state.collect { it?.let(shown::add) } }
                pages.open(place)
                advanceUntilIdle()
                collecting.cancel()
                assertEquals("Mo-Su 08:00-18:00", shown.last().osm?.openingHours, place.name)
                shown.forEach { page ->
                    assertTrue(page.holdsHoursLine || page.osm?.openingHours != null, "${place.name}: $page")
                }
            }
        }

    @Test
    fun aPlacePinakesHasNoCardForShowsTheKeptDetailsOnlineToo() =
        runTest {
            val pages = controller(FakePlaceData(), details = KeptRosa())
            pages.open(tapped)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertNull(page.card)
            assertEquals("Mo-Su 08:00-18:00", page.osm?.openingHours)
            assertFalse(page.offline)
        }

    @Test
    fun aCardWithoutOsmDetailsShowsTheKeptOnesFreshAndFromTheCache() =
        runTest {
            val details = KeptRosa(everyElement = true)
            val cache = MemoryPlaceCache()
            val online = controller(FakePlaceData(), cache, details = details).apply { open(schober) }
            advanceUntilIdle()
            assertNotNull(online.state.value!!.card)
            assertEquals(
                "Mo-Su 08:00-18:00",
                online.state.value!!
                    .osm
                    ?.openingHours,
                "Pinakes gives the card no OSM details",
            )
            val pages = controller(FakePlaceData().apply { pinakesDown = true }, cache, details = details)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertNotNull(page.card, "the cached card")
            assertEquals("Mo-Su 08:00-18:00", page.osm?.openingHours)
            assertEquals("+41 44 000 00 00", page.osm?.phone)
            assertEquals(5_000, page.shownAt, "the kept details are older than the cached card")
            assertEquals(listOf(schober.osm!!, schober.osm), details.asked)
        }

    @Test
    fun aCachedCardWithoutOsmDetailsShowsTheKeptOnesBeforePinakesAnswers() =
        runTest {
            val details = KeptRosa(everyElement = true)
            val cache = MemoryPlaceCache()
            controller(FakePlaceData(), cache, details = details).apply { open(schober) }
            advanceUntilIdle()
            val data = FakePlaceData().apply { cardGate = CompletableDeferred() }
            val pages = controller(data, cache, details = details)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertTrue(PlacePart.Card in page.loading, "Pinakes has not answered")
            assertEquals("Mo-Su 08:00-18:00", page.osm?.openingHours)
            data.cardGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                "Mo-Su 08:00-18:00",
                pages.state.value!!
                    .osm
                    ?.openingHours,
            )
            assertEquals(listOf(schober.osm!!, schober.osm), details.asked, "asked once per opening")
        }

    @Test
    fun aCardWithOsmDetailsShowsOnlyThemAlsoFromTheCache() =
        runTest {
            val details = KeptRosa(everyElement = true)
            val cache = MemoryPlaceCache()
            val withFacts = FakePlaceData().apply { schoberFacts = mapOf("opening_hours" to "Mo-Fr 07:00-19:00") }
            controller(withFacts, cache, details = details).apply { open(schober) }
            advanceUntilIdle()
            val pages = controller(FakePlaceData().apply { pinakesDown = true }, cache, details = details)
            pages.open(schober)
            advanceUntilIdle()
            assertEquals(emptyList(), details.asked, "the card's OSM details win as a whole")
            val page = pages.state.value!!
            assertNull(page.keptDetails)
            assertEquals("Mo-Fr 07:00-19:00", page.osm?.openingHours)
            assertNull(page.osm?.phone, "no field comes from the kept details")
        }

    @Test
    fun keptTagsThePageDoesNotShowDoNotDateTheOfflineNote() =
        runTest {
            val pages =
                controller(
                    FakePlaceData().apply {
                        pinakesDown = true
                        nexusDown = true
                    },
                    details = { KeptDetails(mapOf("wheelchair" to "unknown"), fetchedAt = 5_000) },
                )
            pages.open(tapped)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertNull(page.osm)
            assertNull(page.shownAt)
        }

    @Test
    fun aFailingDetailsLookupLeavesThePageWithoutThem() =
        runTest {
            val pages = controller(FakePlaceData().apply { pinakesDown = true }, details = { error("disk") })
            pages.open(tapped)
            advanceUntilIdle()
            assertNull(pages.state.value!!.osm)
        }

    /** The offline areas' answer for every point; records what was asked. */
    private class Hottingen : OfflineLocality {
        val asked = mutableListOf<Pair<OsmId?, GeoPoint>>()

        override fun localityOf(
            osm: OsmId?,
            point: GeoPoint,
            name: String?,
        ): String {
            asked += osm to point
            return "Hottingen, Zürich"
        }
    }

    private val tapped =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/42",
            name = "Café Rosa",
            point = GeoPoint(47.3703, 8.5560),
            osm = OsmId(OsmType.Node, 42),
            source = PlaceSource.Map,
            category = "Café",
        )

    @Test
    fun aPlaceTappedOfflineSaysWhereItIsFromTheOfflineAreas() =
        runTest {
            val data =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val localities = Hottingen()
            val pages = controller(data, localities = localities)
            pages.open(tapped)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals(listOf<Pair<OsmId?, GeoPoint>>(tapped.osm to tapped.point!!), localities.asked)
            assertEquals("Hottingen, Zürich", page.address)
            // Not the street address a long press copies.
            assertNull(page.streetAddress)
            assertEquals("Hottingen, Zürich", page.detailText(provider = null))
        }

    @Test
    fun theCardsAddressComesBeforeTheOfflineLocality() =
        runTest {
            val pages = controller(FakePlaceData(), localities = Hottingen())
            pages.open(schober.copy(point = GeoPoint(47.3700, 8.5440)))
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals("Hottingen, Zürich", page.locality)
            assertEquals(page.card?.address, page.address)
            assertNotNull(page.address)
        }

    @Test
    fun onlyAPinnedPlaceWithNoAddressOrLocalityIsLookedUp() =
        runTest {
            val localities = Hottingen()
            val pages = controller(FakePlaceData(), localities = localities)
            val view = tapped.copy(uri = "view", pointIsView = true)
            val near = tapped.copy(uri = "near", query = "cafe")
            val addressed = tapped.copy(uri = "addressed", address = "Hottingerstrasse 1, 8032 Zürich")
            val fromSearch = tapped.copy(uri = "search", locality = "Fluntern, Zürich")
            val noPoint = tapped.copy(uri = "nopoint", point = null)
            for (place in listOf(view, near, addressed, fromSearch, noPoint)) {
                pages.open(place)
                advanceUntilIdle()
                assertNull(pages.state.value!!.locality, place.uri)
            }
            assertEquals(emptyList<Pair<OsmId?, GeoPoint>>(), localities.asked)
            assertEquals(
                "Fluntern, Zürich",
                pages.state.value!!
                    .copy(place = fromSearch)
                    .address,
            )
            // Typed coordinates never leave the phone, and the offline areas are on it.
            val typed = tapped.copy(uri = "geo:47.3703,8.556", name = null, osm = null, source = PlaceSource.Coordinates, category = null)
            pages.open(typed)
            advanceUntilIdle()
            assertEquals("Hottingen, Zürich", pages.state.value!!.address)
            assertEquals(listOf<Pair<OsmId?, GeoPoint>>(null to typed.point!!), localities.asked)
        }

    @Test
    fun aDroppedPinAsksNoServerAndSaysItsDistrictAndTown() =
        runTest {
            val localities = Hottingen()
            val data = FakePlaceData()
            val pages = controller(data, localities = localities)
            val pin = droppedPin(47.37031, 8.55601)
            pages.open(pin)
            advanceUntilIdle()
            val page = pages.state.value!!
            // The point a long-press dropped can be the user's home: neither Pinakes nor Nexus hears of it.
            assertEquals(emptyList(), data.askedCards)
            assertEquals(emptyList(), data.askedLinks)
            assertEquals(emptySet(), page.loading)
            assertEquals(emptySet(), page.failed)
            assertEquals("47.37031, 8.55601", page.place.title)
            assertEquals(DROPPED_PIN, page.place.category)
            assertEquals("Hottingen, Zürich", page.address)
            assertEquals(listOf<Pair<OsmId?, GeoPoint>>(null to GeoPoint(47.37031, 8.55601)), localities.asked)
        }

    @Test
    fun aSavedPointReopenedFromItsPinOrTheSavedPageAsksNoServer() =
        runTest {
            val data = FakePlaceData()
            val pages = controller(data, localities = Hottingen())
            // A dropped pin saved (phone or homeserver), then opened again from its badge and from the Saved page.
            val pin = SavedEntry("geo:47.37031,8.55601", Kept.Private, "Home", point = GeoPoint(47.37031, 8.55601), pointPage = true)
            pages.open(pin.toPlaceRef())
            advanceUntilIdle()
            pages.close()
            pages.open(savedPointPlace("geo:47.37031,8.55601", "Home")!!)
            advanceUntilIdle()
            assertEquals(emptyList(), data.askedCards)
            assertEquals(emptyList(), data.askedLinks)
            assertEquals(
                "Home",
                pages.state.value!!
                    .place.title,
            )
            assertEquals("Hottingen, Zürich", pages.state.value!!.address)
        }

    @Test
    fun aSavedPublicGeoPlaceReopenedFromItsPinAsksPinakesAndNexus() =
        runTest {
            val data = FakePlaceData()
            val pages = controller(data, localities = Hottingen())
            // A geo: link another app shared (or a Pubky place with a geo: URI), saved from its Pinakes page.
            val shared = SavedEntry("geo:47.37031,8.55601", Kept.Private, "Kunsthalle", point = GeoPoint(47.37031, 8.55601))
            pages.open(shared.toPlaceRef())
            advanceUntilIdle()
            assertEquals(listOf(listOf("geo:47.37031,8.55601")), data.askedCards)
            assertTrue(data.askedLinks.isNotEmpty(), "Nexus is asked for its tags and posts")
        }

    @Test
    fun theSamePlaceOpenedAgainKeepsItsLocalityOrLooksItUp() =
        runTest {
            val localities = Hottingen()
            val pages = controller(FakePlaceData().apply { pinakesDown = true }, localities = localities)
            // An offline search result, then the same café tapped on the map (no locality of its own).
            pages.open(tapped.copy(locality = "Fluntern, Zürich"))
            advanceUntilIdle()
            pages.open(tapped)
            advanceUntilIdle()
            assertEquals("Fluntern, Zürich", pages.state.value!!.address)
            assertEquals(emptyList<Pair<OsmId?, GeoPoint>>(), localities.asked)
            // Opened first with no point (a link not resolved yet), then with its point: looked up then.
            pages.close()
            pages.open(tapped.copy(point = null))
            advanceUntilIdle()
            pages.open(tapped)
            advanceUntilIdle()
            assertEquals("Hottingen, Zürich", pages.state.value!!.address)
            assertEquals(1, localities.asked.size)
        }

    @Test
    fun aSavedStreetAddressIsNotLookedUpAndALateLookupStaysOnItsOwnPage() =
        runTest {
            val cache = MemoryPlaceCache()
            val localities = Hottingen()
            val online = controller(FakePlaceData(), cache, localities = localities)
            val schoberAt = schober.copy(point = GeoPoint(47.3700, 8.5440))
            online.open(schoberAt)
            advanceUntilIdle()
            assertEquals(1, localities.asked.size)
            // Offline later: the saved card's street address shows from the start, with no lookup.
            val offline = controller(FakePlaceData().apply { pinakesDown = true }, cache, localities = localities)
            offline.open(schoberAt)
            advanceUntilIdle()
            assertEquals(1, localities.asked.size)
            assertNull(offline.state.value!!.locality)
            assertNotNull(offline.state.value!!.address)

            // A lookup still running when another place opens does not name the other place.
            val held = HeldDispatcher()
            val pages = controller(FakePlaceData().apply { pinakesDown = true }, localities = localities, io = held)
            pages.open(tapped)
            runCurrent()
            assertEquals(1, held.waiting)
            pages.open(tapped.copy(uri = "other", point = null))
            held.runAll()
            advanceUntilIdle()
            assertEquals(
                "other",
                pages.state.value!!
                    .place.uri,
            )
            assertNull(pages.state.value!!.locality)
        }

    @Test
    fun noSummaryIsKeptWhileTheOfflineDistrictAndTownAreLookedUp() =
        runTest {
            val held = HeldDispatcher()
            val pages = controller(FakePlaceData().apply { pinakesDown = true }, localities = Hottingen(), io = held)
            val summaries = mutableListOf<String?>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { pages.state.collect { summaries += it?.summary } }
            pages.open(tapped)
            advanceUntilIdle()

            val waiting = pages.state.value!!
            assertFalse(waiting.cardLoading, "Pinakes answered (it is down)")
            assertTrue(waiting.localityLoading)
            assertNull(waiting.summary, "not the category alone, which a save would keep for good")

            held.runAll()
            advanceUntilIdle()
            assertFalse(pages.state.value!!.localityLoading)
            assertEquals(listOf("Café · Hottingen, Zürich"), summaries.filterNotNull().distinct())
            assertTrue(pages.state.value!!.summaryPartial, "no card: a page with one replaces this line")
        }

    @Test
    fun theSamePlaceOpenedAgainWithAPointKeepsNoSummaryWhileItsDistrictAndTownAreLookedUp() =
        runTest {
            val held = HeldDispatcher()
            val pages = controller(FakePlaceData().apply { pinakesDown = true }, localities = Hottingen(), io = held)
            // A link not resolved yet (no point, so nothing to look up), then the same café with its point.
            pages.open(tapped.copy(point = null))
            advanceUntilIdle()
            assertEquals("Café", pages.state.value!!.summary)
            pages.open(tapped)
            runCurrent()

            assertEquals(1, held.waiting)
            assertTrue(pages.state.value!!.localityLoading)
            assertNull(pages.state.value!!.summary, "not the category alone, which a save would keep")
            held.runAll()
            advanceUntilIdle()
            assertFalse(pages.state.value!!.localityLoading)
            assertEquals("Café · Hottingen, Zürich", pages.state.value!!.summary)
        }

    @Test
    fun aDroppedPinKeepsNoSummaryWhileItsDistrictAndTownAreLookedUp() =
        runTest {
            val held = HeldDispatcher()
            val pages = controller(FakePlaceData(), localities = Hottingen(), io = held)
            val summaries = mutableListOf<String?>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { pages.state.collect { summaries += it?.summary } }
            pages.open(droppedPin(47.37031, 8.55601))
            advanceUntilIdle()

            assertTrue(pages.state.value!!.localityLoading)
            assertNull(pages.state.value!!.summary, "not \"$DROPPED_PIN\" alone, which a save would keep for good")

            held.runAll()
            advanceUntilIdle()
            assertFalse(pages.state.value!!.localityLoading)
            assertEquals(listOf("$DROPPED_PIN · Hottingen, Zürich"), summaries.filterNotNull().distinct())
            assertFalse(pages.state.value!!.summaryPartial, "no card is asked for a dropped pin: this line is all there is")
        }

    @Test
    fun aFailingLookupLeavesThePageWithoutALocality() =
        runTest {
            val pages = controller(FakePlaceData(), localities = { _, _, _ -> error("disk") })
            pages.open(tapped)
            advanceUntilIdle()
            assertNull(pages.state.value!!.locality)
            assertEquals(emptySet<PlacePart>(), pages.state.value!!.loading)
        }

    @Test
    fun everyPartLoads() =
        runTest {
            val data = FakePlaceData()
            val pages = controller(data)
            pages.open(schober)
            assertEquals(setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts), pages.state.value!!.loading)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals(emptySet<PlacePart>(), page.loading)
            assertFalse(page.offline)
            assertEquals("Conditorei schober", page.card?.name)
            assertEquals("coffee", page.tags.first().label)
            assertEquals(3, page.posts.size)
            assertEquals("Pinakes Test 10", page.people[PlaceFixtures.TESTER]?.name)
            // Nexus is asked about every spelling people used for the place.
            assertTrue(data.askedLinks.single().containsAll(listOf(FakePlaceData.SCHOBER, "https://www.openstreetmap.org/node/270803095/")))
        }

    @Test
    fun theSignedInUsersOwnTagComesFirstAndFriendsLeadTheTaggers() =
        runTest {
            val data = FakePlaceData()
            val pages = controller(data, viewer = PlaceFixtures.TESTER)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals(listOf<String?>(PlaceFixtures.TESTER), data.viewers.toList())
            assertEquals("cake", page.tags.first().label)
            assertTrue(page.tags.first().mine)
            val coffee = page.tags.single { it.label == "coffee" }
            assertEquals(true, page.people[coffee.taggers.first()]?.followed)
        }

    @Test
    fun nexusDownStillShowsTheCard() =
        runTest {
            val data = FakePlaceData().apply { nexusDown = true }
            val pages = controller(data)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals("Conditorei schober", page.card?.name)
            assertTrue(page.offline)
            assertTrue(PlacePart.Social in page.failed)
            assertFalse(PlacePart.Card in page.failed)
            assertNull(page.social)
        }

    @Test
    fun theHeaderShowsWhileTheCardLoads() =
        runTest {
            val data = FakePlaceData().apply { cardGate = CompletableDeferred() }
            val pages = controller(data)
            pages.open(schober)
            advanceUntilIdle()
            // The card is still loading: the header shows the place as it was opened.
            val page = pages.state.value!!
            assertTrue(PlacePart.Card in page.loading)
            assertTrue(page.cardLoading)
            assertEquals("Conditorei schober", page.place.title)
            data.cardGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptySet<PlacePart>(), pages.state.value!!.loading)
        }

    @Test
    fun aCachedCardCountsAsShownWhileTheFreshCardLoads() =
        runTest {
            val cache = MemoryPlaceCache()
            val data = FakePlaceData()
            val pages = controller(data, cache)
            pages.open(schober)
            advanceUntilIdle()
            pages.close()

            data.cardGate = CompletableDeferred()
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertTrue(PlacePart.Card in page.loading)
            assertEquals("Conditorei schober", page.card?.name)
            assertFalse(page.cardLoading)
            data.cardGate!!.complete(Unit)
            advanceUntilIdle()
            assertFalse(pages.state.value!!.cardLoading)
        }

    @Test
    fun aPlaceReopensOfflineFromTheCache() =
        runTest {
            val cache = MemoryPlaceCache()
            val data = FakePlaceData()
            val pages = controller(data, cache)
            pages.open(schober)
            advanceUntilIdle()
            val saved = assertNotNull(cache.saved[FakePlaceData.SCHOBER])
            assertEquals(4, saved.social?.tags?.size)
            pages.close()

            data.pinakesDown = true
            data.nexusDown = true
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertTrue(page.offline)
            assertEquals(saved.savedAt, page.savedAt)
            assertEquals("Conditorei schober", page.card?.name)
            assertEquals(4, page.tags.size)
            assertEquals(3, page.posts.size)
            // Nothing new to keep: the saved copy stays as it was.
            assertEquals(saved, cache.saved[FakePlaceData.SCHOBER])
        }

    @Test
    fun aCachedPageShowsNothingAsTheirsToAnotherAccountOrSignedOut() =
        runTest {
            val cache = MemoryPlaceCache()
            val signedIn = controller(FakePlaceData(), cache, viewer = PlaceFixtures.TESTER)
            signedIn.open(schober)
            advanceUntilIdle()
            assertTrue(
                signedIn.state.value!!
                    .tags
                    .any { it.mine },
            )
            assertEquals(PlaceFixtures.TESTER, cache.saved[FakePlaceData.SCHOBER]?.viewer)

            // Signed out, everything offline: the saved page, with nothing of the old account's.
            val down =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val signedOut = controller(down, cache, viewer = null)
            signedOut.open(schober)
            advanceUntilIdle()
            val page = signedOut.state.value!!
            assertTrue(page.offline)
            assertEquals(4, page.tags.size)
            assertFalse(page.tags.any { it.mine })
            assertFalse(page.people.values.any { it.followed })

            // Another account: its own data is hidden.
            val other = controller(down, cache, viewer = "someoneelse").also { it.open(schober) }
            advanceUntilIdle()
            assertFalse(
                other.state.value!!
                    .tags
                    .any { it.mine },
            )
        }

    @Test
    fun withoutNexusAPlaceOfAnOfflineAreaShowsItsKeptTagsAlsoWhenNeverOpened() =
        runTest {
            val data =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val kept = KeptSchober(fetchedAt = 1_000)
            val pages = controller(data, MemoryPlaceCache(), viewer = PlaceFixtures.TESTER, kept = kept)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertTrue(page.offline)
            assertNull(page.card)
            assertEquals(listOf("kept"), page.tags.map { it.label })
            // Read with no viewer; the signed-in user is one of its taggers, so it is theirs.
            assertTrue(page.tags.single().mine)
            // "Offline: showing the copy from" the day the area's tags were fetched.
            assertNull(page.savedAt)
            assertEquals(1_000, page.shownAt)
            // The links of the place as opened (its OSM element is the same link here).
            assertEquals(listOf(FakePlaceData.SCHOBER), kept.asked.single())
        }

    @Test
    fun keptTagsAreShownOnlyWhenNexusDoesNotAnswerAndTheCacheIsOlder() =
        runTest {
            val cache = MemoryPlaceCache()
            val online = KeptSchober(fetchedAt = Long.MAX_VALUE)
            val first = controller(FakePlaceData(), cache, kept = online)
            first.open(schober)
            advanceUntilIdle()
            // Nexus answered: nothing kept is read.
            assertTrue(online.asked.isEmpty())
            assertEquals(
                4,
                first.state.value!!
                    .tags.size,
            )
            val saved = assertNotNull(cache.saved[FakePlaceData.SCHOBER])

            val down =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            // The page saved after the area's tags were fetched: the saved page.
            val newerCache = controller(down, cache, kept = KeptSchober(fetchedAt = saved.savedAt - 1)).also { it.open(schober) }
            advanceUntilIdle()
            assertEquals(
                4,
                newerCache.state.value!!
                    .tags.size,
            )
            assertEquals(saved.savedAt, newerCache.state.value!!.savedAt)

            // The area's tags are newer: they replace the saved ones; the card and posts stay the saved ones,
            // and the page names the older date.
            val newerKept = controller(down, cache, kept = KeptSchober(fetchedAt = saved.savedAt + 1)).also { it.open(schober) }
            advanceUntilIdle()
            val page = newerKept.state.value!!
            assertEquals(listOf("kept"), page.tags.map { it.label })
            assertFalse(page.tags.single().mine)
            assertEquals("Conditorei schober", page.card?.name)
            assertEquals(3, page.posts.size)
            assertEquals(saved.savedAt, page.shownAt)
        }

    @Test
    fun aPageSavedWithKeptTagsKeepsTheirDate() =
        runTest {
            val cache = MemoryPlaceCache()
            // Pinakes answers, Nexus does not: the card is new, the tags are the area's.
            val pages =
                controller(
                    FakePlaceData().apply { nexusDown = true },
                    cache,
                    kept = KeptSchober(fetchedAt = 1_000),
                    clock = TestClock(5_000),
                )
            pages.open(schober)
            advanceUntilIdle()
            val saved = assertNotNull(cache.saved[FakePlaceData.SCHOBER])
            assertEquals("Conditorei schober", saved.card?.name)
            assertEquals(listOf("kept"), saved.social?.tags?.map { it.label })
            // The copy is as new as its card (the cache keeps the newest), its tags keep their date: the
            // next offline open names it, and newer kept tags still win.
            assertEquals(5_000, saved.savedAt)
            assertEquals(1_000, saved.socialAt)
            val offline =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val again =
                controller(
                    offline,
                    cache,
                    kept = KeptSchober(fetchedAt = 1_001),
                    clock = TestClock(6_000),
                ).also { it.open(schober) }
            advanceUntilIdle()
            assertEquals(1_001, again.state.value!!.shownAt)
        }

    @Test
    fun aCardSavedEarlierKeepsItsDateWhenThePageIsSavedAgainWithoutPinakes() =
        runTest {
            val cache = MemoryPlaceCache()
            controller(FakePlaceData().apply { nexusDown = true }, cache, clock = TestClock(1_000)).open(schober)
            advanceUntilIdle()
            // No tags were shown: none has a date.
            assertNull(assertNotNull(cache.saved[FakePlaceData.SCHOBER]).socialAt)
            controller(FakePlaceData(), cache, clock = TestClock(2_000)).open(schober)
            advanceUntilIdle()
            // Later Pinakes is down: the card shown is the one of 2,000, the tags are new.
            controller(FakePlaceData().apply { pinakesDown = true }, cache, clock = TestClock(3_000)).open(schober)
            advanceUntilIdle()
            val saved = assertNotNull(cache.saved[FakePlaceData.SCHOBER])
            assertEquals(3_000, saved.savedAt)
            assertEquals(2_000, saved.contentAt)
            assertEquals(3_000, saved.socialAt)
            val down =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val offline = controller(down, cache, clock = TestClock(4_000)).also { it.open(schober) }
            advanceUntilIdle()
            assertEquals(2_000, offline.state.value!!.shownAt)
        }

    @Test
    fun tagsFetchedAgainAreNotReplacedByOlderKeptOnesWhenAnotherPartFailed() =
        runTest {
            val cache = MemoryPlaceCache()
            controller(FakePlaceData(), cache, clock = TestClock(1_000)).open(schober)
            advanceUntilIdle()
            // Opened again later: the tags load, only the posts do not.
            controller(FakePlaceData().apply { postsDown = true }, cache, clock = TestClock(3_000)).open(schober)
            advanceUntilIdle()
            val saved = assertNotNull(cache.saved[FakePlaceData.SCHOBER])
            assertEquals(3_000, saved.savedAt)
            assertEquals(3_000, saved.socialAt)

            // Offline, with an area's tags fetched between the two opens: the newer saved tags stay.
            val down =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val page = controller(down, cache, kept = KeptSchober(fetchedAt = 2_000)).also { it.open(schober) }
            advanceUntilIdle()
            assertEquals(
                4,
                page.state.value!!
                    .tags.size,
            )
            // The note names the posts' date: they are the ones saved at 1,000.
            assertEquals(1_000, saved.contentAt)
            assertEquals(1_000, page.state.value!!.shownAt)
        }

    @Test
    fun postsArePaged() =
        runTest {
            val one = parseNexusPosts(PlaceFixtures.read("nexus-replies-schober.json"), PlaceFixtures.NEXUS).single()
            val data =
                FakePlaceData().apply {
                    replies = (0 until 45).map { one.copy(uri = "${one.uri}-$it", indexedAt = 1000L - it) }
                    embeds = emptyList()
                }
            val pages = controller(data)
            pages.open(schober)
            advanceUntilIdle()
            assertEquals(
                20,
                pages.state.value!!
                    .posts.size,
            )
            assertTrue(pages.state.value!!.morePosts)
            pages.loadMorePosts()
            advanceUntilIdle()
            pages.loadMorePosts()
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals(45, page.posts.size)
            assertFalse(page.morePosts)
            assertEquals(listOf(0, 20, 40), data.replyPages)
            // Newest first.
            assertEquals(page.posts.sortedByDescending { it.indexedAt }, page.posts)
        }

    @Test
    fun embedPostsAppearInPostsSortedByDateWithAuthorsAndShareCacheAndOwnPostDedup() =
        runTest {
            val reply = parseNexusPosts(PlaceFixtures.read("nexus-replies-schober.json"), PlaceFixtures.NEXUS).single()
            val existingEmbeds = parseNexusPosts(PlaceFixtures.read("nexus-embeds-schober.json"), PlaceFixtures.NEXUS)
            val newestAt = (listOf(reply) + existingEmbeds).maxOf { it.indexedAt } + 50_000
            val rankedReply = reply.copy(indexedAt = newestAt - 10_000)
            val embedNew =
                reply.copy(
                    uri = "pubky://embed/new",
                    author = PlaceFixtures.TESTER,
                    content = "Photo post newest",
                    indexedAt = newestAt,
                )
            val data =
                FakePlaceData().apply {
                    replies = listOf(rankedReply)
                    embeds = listOf(embedNew) + existingEmbeds
                }
            val cache = MemoryPlaceCache()
            val pages = controller(data, cache)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals(4, page.posts.size)
            assertEquals(listOf(embedNew.uri, rankedReply.uri), page.posts.take(2).map { it.uri })
            assertTrue(page.posts.any { it.content.startsWith("A place, for the card overview.") })
            assertEquals("Pinakes Test 10", page.people[PlaceFixtures.TESTER]?.name)
            // Own post row is dropped once Nexus' merged posts carry that URI (no double card).
            val own =
                listOf(
                    to.pubky.maps.write
                        .OwnPost(FakePlaceData.SCHOBER, "Photo post newest", embedNew.indexedAt, uri = embedNew.uri),
                    to.pubky.maps.write
                        .OwnPost(FakePlaceData.SCHOBER, "Pending post", embedNew.indexedAt + 1, uri = null),
                )
            val ownShown =
                to.pubky.maps.write
                    .ownPostRows(own, page.posts, PlaceFixtures.TESTER)
            assertEquals(listOf("Pending post"), ownShown.map { it.content })
        }

    @Test
    fun embedsArePagedAlongsideRepliesAndCoverCachedPageAndOneFailingKeepsCache() =
        runTest {
            val one = parseNexusPosts(PlaceFixtures.read("nexus-replies-schober.json"), PlaceFixtures.NEXUS).single()
            val embedBase = parseNexusPosts(PlaceFixtures.read("nexus-embeds-schober.json"), PlaceFixtures.NEXUS).first()
            val cache = MemoryPlaceCache()
            val data =
                FakePlaceData().apply {
                    replies = (0 until 5).map { one.copy(uri = "${one.uri}-r$it", indexedAt = 100L - it) }
                    embeds = (0 until 45).map { embedBase.copy(uri = "${embedBase.uri}-e$it", indexedAt = 1000L - it) }
                }
            val pages = controller(data, cache)
            pages.open(schober)
            advanceUntilIdle()
            val first = pages.state.value!!
            assertEquals(45, first.posts.size)
            assertTrue(first.morePosts)
            // Cached snapshot keeps only the newest POSTS_PAGE posts.
            assertEquals(PlacePageController.POSTS_PAGE, cache.saved[FakePlaceData.SCHOBER]?.posts?.size)

            pages.loadMorePosts()
            advanceUntilIdle()
            val second = pages.state.value!!
            assertEquals(50, second.posts.size)
            assertFalse(second.morePosts)
            assertEquals(listOf(0, 40), data.embedPages)

            // When only embeds fail later, cached posts stay intact alongside the replies that answered, and failure is marked.
            val cachedUris = cache.saved[FakePlaceData.SCHOBER]!!.posts.map { it.uri }
            val partialFail =
                FakePlaceData().apply {
                    replies = data.replies
                    embeds = data.embeds
                    embedsDown = true
                }
            val reopened = controller(partialFail, cache)
            reopened.open(schober)
            advanceUntilIdle()
            val offlinePage = reopened.state.value!!
            assertTrue(PlacePart.Posts in offlinePage.failed)
            assertTrue(cachedUris.all { uri -> offlinePage.posts.any { it.uri == uri } })
            assertEquals(PlacePageController.POSTS_PAGE + 5, offlinePage.posts.size)

            // When both streams fail, only the cached posts stay.
            val bothDown = FakePlaceData().apply { postsDown = true }
            val cachedOnly = controller(bothDown, cache)
            cachedOnly.open(schober)
            advanceUntilIdle()
            assertTrue(PlacePart.Posts in cachedOnly.state.value!!.failed)
            assertEquals(
                PlacePageController.POSTS_PAGE,
                cachedOnly.state.value!!
                    .posts.size,
            )
        }

    @Test
    fun loadMorePostsRetryClearsPostsFailure() =
        runTest {
            val one = parseNexusPosts(PlaceFixtures.read("nexus-replies-schober.json"), PlaceFixtures.NEXUS).single()
            val data =
                FakePlaceData().apply {
                    replies = (0 until 45).map { one.copy(uri = "${one.uri}-$it", indexedAt = 1000L - it) }
                    embeds = emptyList()
                }
            val pages = controller(data)
            pages.open(schober)
            advanceUntilIdle()
            assertEquals(emptySet(), pages.state.value!!.failed)

            data.repliesDown = true
            pages.loadMorePosts()
            advanceUntilIdle()
            assertTrue(PlacePart.Posts in pages.state.value!!.failed)
            assertEquals(
                20,
                pages.state.value!!
                    .posts.size,
            )
            assertTrue(pages.state.value!!.morePosts)

            data.repliesDown = false
            pages.loadMorePosts()
            advanceUntilIdle()
            assertFalse(PlacePart.Posts in pages.state.value!!.failed)
            assertFalse(pages.state.value!!.offline)
            assertEquals(
                40,
                pages.state.value!!
                    .posts.size,
            )
        }

    @Test
    fun firstVisitWithOnePostStreamDownShowsAnsweredStreamMarksFailedAndRetriesOnlyFailedStream() =
        runTest {
            val one = parseNexusPosts(PlaceFixtures.read("nexus-replies-schober.json"), PlaceFixtures.NEXUS).single()
            val embedBase = parseNexusPosts(PlaceFixtures.read("nexus-embeds-schober.json"), PlaceFixtures.NEXUS).first()
            val data =
                FakePlaceData().apply {
                    replies = (0 until 5).map { one.copy(uri = "${one.uri}-r$it", indexedAt = 100L - it) }
                    embeds = (0 until 3).map { embedBase.copy(uri = "${embedBase.uri}-e$it", indexedAt = 200L - it) }
                    embedsDown = true
                }
            val pages = controller(data)
            pages.open(schober)
            advanceUntilIdle()

            val first = pages.state.value!!
            assertEquals(5, first.posts.size)
            assertTrue(PlacePart.Posts in first.failed)
            assertTrue(first.morePosts)
            assertEquals(listOf(0), data.replyPages)
            assertEquals(emptyList(), data.embedPages)

            // Retrying asks only the failed embeds stream, not replies again, and clears the failure.
            data.embedsDown = false
            pages.loadMorePosts()
            advanceUntilIdle()

            val retried = pages.state.value!!
            assertEquals(8, retried.posts.size)
            assertEquals(retried.posts.sortedByDescending { it.indexedAt }, retried.posts)
            assertFalse(PlacePart.Posts in retried.failed)
            assertFalse(retried.morePosts)
            assertEquals(listOf(0), data.replyPages)
            assertEquals(listOf(0), data.embedPages)
        }

    @Test
    fun signedInViewersProfileIsFetchedEvenWithoutTagsOrPosts() =
        runTest {
            val data =
                FakePlaceData().apply {
                    replies = emptyList()
                    embeds = emptyList()
                }
            val pages = controller(data, viewer = PlaceFixtures.TESTER)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals("Pinakes Test 10", page.people[PlaceFixtures.TESTER]?.name)
            assertTrue(data.askedPeople.any { PlaceFixtures.TESTER in it })
        }

    @Test
    fun aPlacePinakesDoesNotKnowHasNoCardOrTags() =
        runTest {
            val pages = controller(FakePlaceData())
            pages.open(PlaceRef(uri = "geo:47.37,8.54", name = null, point = null, osm = null, source = PlaceSource.Coordinates))
            advanceUntilIdle()
            val page = pages.state.value!!
            assertNull(page.card)
            assertEquals(emptyList(), page.tags)
            assertFalse(page.offline)
        }

    @Test
    fun aNewerPlaceReplacesOneStillLoading() =
        runTest {
            val data = FakePlaceData().apply { cardGate = CompletableDeferred() }
            val pages = controller(data)
            pages.open(schober)
            advanceUntilIdle()
            val other = PlaceRef(uri = "geo:1,2", name = "Other", point = null, osm = null, source = PlaceSource.Coordinates)
            pages.open(other)
            data.cardGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                "geo:1,2",
                pages.state.value!!
                    .place.uri,
            )
            assertNull(pages.state.value!!.card)
        }

    private val cafe8 =
        PlaceRef(
            uri = FakePlaceData.CAFE_8,
            name = "Café 8",
            point = GeoPoint(47.1704669, 7.9880366),
            osm = OsmId(OsmType.Node, 10297992469),
            source = PlaceSource.Map,
        )

    @Test
    fun aPlacePinakesDoesNotKnowYetShowsTheCardPinakesReadsForIt() =
        runTest {
            val cache = MemoryPlaceCache()
            val data =
                FakePlaceData().apply {
                    resolves = mapOf(FakePlaceData.CAFE_8 to "pinakes-resolve-cafe8.json")
                    resolveGate = CompletableDeferred()
                }
            val pages = controller(data, cache)
            pages.open(cafe8)
            advanceUntilIdle()
            // The card read found nothing: the grey lines stay while Pinakes reads the element, the tags do not wait.
            assertEquals(listOf(FakePlaceData.CAFE_8), data.resolved)
            assertTrue(pages.state.value!!.cardLoading)
            assertFalse(PlacePart.Social in pages.state.value!!.loading)
            data.resolveGate!!.complete(Unit)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertEquals("Café 8", page.card?.name)
            assertEquals("Ohmstalerstrasse, 6247 Schötz", page.card?.address)
            assertFalse(page.cardLoading)
            assertEquals(emptySet<PlacePart>(), page.failed)
            assertEquals("Café 8", cache.saved[FakePlaceData.CAFE_8]?.card?.name, "kept, so it reopens offline")
        }

    @Test
    fun aCachedCardStaysWhilePinakesReadsThePlaceAgain() =
        runTest {
            val cache = MemoryPlaceCache()
            val first = FakePlaceData().apply { resolves = mapOf(FakePlaceData.CAFE_8 to "pinakes-resolve-cafe8.json") }
            controller(first, cache).open(cafe8)
            advanceUntilIdle()

            // Pinakes lost the place meanwhile: the kept card shows while it is read again, then what Pinakes says.
            val again = FakePlaceData().apply { resolveGate = CompletableDeferred() }
            val pages = controller(again, cache)
            pages.open(cafe8)
            advanceUntilIdle()
            assertEquals(listOf(FakePlaceData.CAFE_8), again.resolved)
            assertEquals(
                "Café 8",
                pages.state.value!!
                    .card
                    ?.name,
            )
            assertFalse(pages.state.value!!.cardLoading)
            again.resolveGate!!.complete(Unit)
            advanceUntilIdle()
            assertNull(pages.state.value!!.card)
            assertEquals(emptySet<PlacePart>(), pages.state.value!!.loading)
        }

    @Test
    fun aPlaceWithACardOrWithoutAnswerFromPinakesIsNotReadOnDemand() =
        runTest {
            val known = FakePlaceData()
            controller(known).open(schober)
            advanceUntilIdle()
            assertEquals(emptyList(), known.resolved)

            val down = FakePlaceData().apply { pinakesDown = true }
            val pages = controller(down)
            pages.open(cafe8)
            advanceUntilIdle()
            assertEquals(emptyList(), down.resolved)
            assertTrue(PlacePart.Card in pages.state.value!!.failed)
        }

    @Test
    fun onlyAnOpenStreetMapElementIsReadOnDemand() =
        runTest {
            val data = FakePlaceData()
            val pages = controller(data)
            pages.open(
                PlaceRef(uri = "https://shop.example.org/about", name = "Shop", point = null, osm = null, source = PlaceSource.LinkText),
            )
            advanceUntilIdle()
            assertEquals(emptyList(), data.resolved, "a link the user had is not sent on to be read")
            assertFalse(pages.state.value!!.cardLoading)
        }

    @Test
    fun aPlacePinakesCouldNotReadEndsWithoutCardAndWithoutAnOfflineNote() =
        runTest {
            for (data in listOf(
                FakePlaceData().apply { resolves = mapOf(FakePlaceData.CAFE_8 to "pinakes-resolve-missing.json") },
                FakePlaceData().apply { resolveDown = true },
            )) {
                val pages = controller(data)
                pages.open(cafe8)
                advanceUntilIdle()
                val page = pages.state.value!!
                assertEquals(listOf(FakePlaceData.CAFE_8), data.resolved)
                assertNull(page.card)
                assertFalse(page.cardLoading)
                assertEquals(emptySet<PlacePart>(), page.failed)
                assertFalse(page.offline)
            }
        }

    @Test
    fun pinakesDescriptionShowsFirstThenWikipediaReplacesItAndCachesOffline() =
        runTest {
            val cache = MemoryPlaceCache()
            val data =
                object : PlaceData by FakePlaceData() {
                    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> =
                        SourceAnswer.Answered(
                            parsePinakesCard(PlaceFixtures.read("pinakes-card-kunsthaus.json"))
                                .copy(description = "Pinakes instant summary"),
                            "p",
                        )
                }
            val wikiGate = CompletableDeferred<Unit>()
            val wiki =
                WikipediaSource { targets, lang ->
                    assertEquals("de", lang)
                    assertEquals(
                        WikipediaTarget.Article("de", "Kunsthaus_Zürich", "https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich"),
                        targets.first(),
                    )
                    wikiGate.await()
                    SourceAnswer.Answered(
                        WikipediaSummary(
                            extract = "Vollständige Einleitung auf Deutsch.",
                            url = "https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                            lang = "de",
                            title = "Kunsthaus Zürich",
                        ),
                        "https://wikipedia.org",
                    )
                }
            val kunsthaus =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/relation/3768127",
                    name = "Kunsthaus",
                    point = GeoPoint(47.3702241, 8.5479797),
                    osm = OsmId(OsmType.Relation, 3768127),
                    source = PlaceSource.Pinakes,
                )
            val pages = controller(data, cache, wikipedia = wiki, language = "de", clock = TestClock(10_000))
            pages.open(kunsthaus)
            runCurrent()
            // Instant summary from Pinakes is ready before Wikipedia answers.
            assertEquals(
                "Pinakes instant summary",
                pages.state.value
                    ?.card
                    ?.description,
            )
            assertNull(pages.state.value?.wikipedia)

            wikiGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                "Vollständige Einleitung auf Deutsch.",
                pages.state.value
                    ?.wikipedia
                    ?.extract,
            )
            assertNull(pages.state.value?.wikipediaAt)
            assertEquals("Vollständige Einleitung auf Deutsch.", cache.read(kunsthaus.uri)?.wikipedia?.extract)

            // Offline reopening keeps the cached Wikipedia summary with its date.
            val offlinePages =
                controller(
                    FakePlaceData().apply {
                        pinakesDown = true
                        nexusDown = true
                    },
                    cache,
                    wikipedia = WikipediaSource { _, _ -> SourceAnswer.Unreachable },
                    language = "de",
                    clock = TestClock(20_000),
                )
            offlinePages.open(kunsthaus)
            advanceUntilIdle()
            assertEquals(
                "Vollständige Einleitung auf Deutsch.",
                offlinePages.state.value
                    ?.wikipedia
                    ?.extract,
            )
            assertEquals(10_000, offlinePages.state.value?.wikipediaAt)
        }

    @Test
    fun aPlaceWithoutACardUsesItsOsmWikipediaTagAndCachesIt() =
        runTest {
            val cache = MemoryPlaceCache()
            val data = FakePlaceData().apply { resolves = mapOf(FakePlaceData.CAFE_8 to "pinakes-resolve-missing.json") }
            val details =
                KeptPlaceDetails { osm ->
                    if (osm == cafe8.osm) KeptDetails(mapOf("wikipedia" to "de:Café_8"), fetchedAt = 5_000) else null
                }
            val wiki =
                WikipediaSource { targets, lang ->
                    assertEquals(listOf(WikipediaTarget.Article("de", "Café_8", null, checkLangLinks = true)), targets)
                    SourceAnswer.Answered(
                        WikipediaSummary("Ein Café in Schötz.", "https://de.wikipedia.org/wiki/Caf%C3%A9_8", "de", "Café 8"),
                        "https://wikipedia.org",
                    )
                }
            val pages = controller(data, cache, details = details, wikipedia = wiki, language = "de", clock = TestClock(15_000))
            pages.open(cafe8)
            advanceUntilIdle()
            assertNull(pages.state.value?.card)
            assertEquals(
                "Ein Café in Schötz.",
                pages.state.value
                    ?.wikipedia
                    ?.extract,
            )
            assertEquals("Ein Café in Schötz.", cache.read(cafe8.uri)?.wikipedia?.extract)
        }

    @Test
    fun badPercentEncodingInAlsoOnWikipediaUrlStillLoadsThePage() =
        runTest {
            val badCard =
                PlaceCardInfo(
                    id = "card-bad-pct",
                    uri = "https://www.openstreetmap.org/node/42",
                    name = "100% Café",
                    type = "Café",
                    category = "amenity/cafe",
                    address = null,
                    lat = 47.37,
                    lon = 8.54,
                    description = "Instant description",
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn =
                        listOf(
                            AlsoOnLink("Wikipedia (en)", "https://en.wikipedia.org/wiki/100%_Caf%C3%A9", derived = true),
                            AlsoOnLink("Wikipedia (de)", "https://de.wikipedia.org/wiki/Caf%C3%A9%", derived = true),
                        ),
                    refs = listOf("https://www.openstreetmap.org/node/42"),
                    collections = 0,
                    facts = emptyMap(),
                )
            val data =
                object : PlaceData by FakePlaceData() {
                    override suspend fun card(uris: List<String>) = SourceAnswer.Answered(badCard, "pinakes")
                }
            val place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/42",
                    name = "100% Café",
                    point = GeoPoint(47.37, 8.54),
                    osm = OsmId(OsmType.Node, 42),
                    source = PlaceSource.Pinakes,
                )
            val pages = controller(data, wikipedia = WikipediaSource { _, _ -> SourceAnswer.Answered(null, "wiki") }, language = "en")
            pages.open(place)
            advanceUntilIdle()
            assertEquals(
                "100% Café",
                pages.state.value
                    ?.card
                    ?.name,
            )
            assertNull(pages.state.value?.wikipedia)
        }

    @Test
    fun unreachableWikipediaPreservesCachedSummaryEvenWhenPinakesCardAnswers() =
        runTest {
            val cache = MemoryPlaceCache()
            val place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/relation/3768127",
                    name = "Kunsthaus",
                    point = GeoPoint(47.3702241, 8.5479797),
                    osm = OsmId(OsmType.Relation, 3768127),
                    source = PlaceSource.Pinakes,
                )
            val cachedSummary =
                WikipediaSummary(
                    extract = "Cached German intro.",
                    url = "https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                    lang = "de",
                    title = "Kunsthaus Zürich",
                )
            val card =
                PlaceCardInfo(
                    id = "card-kunsthaus",
                    uri = place.uri,
                    name = "Kunsthaus",
                    type = "Museum",
                    category = "tourism/museum",
                    address = null,
                    lat = 47.3702241,
                    lon = 8.5479797,
                    description = "Pinakes instant summary",
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = listOf(AlsoOnLink("Wikipedia (de)", "https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich", derived = true)),
                    refs = listOf(place.uri),
                    collections = 0,
                    facts = emptyMap(),
                )
            cache.write(
                PlaceSnapshot(
                    uri = place.uri,
                    card = card,
                    social = null,
                    people = emptyList(),
                    posts = emptyList(),
                    photos = emptyList(),
                    savedAt = 10_000,
                    wikipedia = cachedSummary,
                    wikipediaAt = 10_000,
                ),
            )
            val data =
                object : PlaceData by FakePlaceData() {
                    override suspend fun card(uris: List<String>) = SourceAnswer.Answered(card, "pinakes")
                }
            val pages =
                controller(
                    data,
                    cache,
                    wikipedia = WikipediaSource { _, _ -> SourceAnswer.Unreachable },
                    language = "de",
                    clock = TestClock(25_000),
                )
            pages.open(place)
            advanceUntilIdle()
            assertEquals(
                "Cached German intro.",
                pages.state.value
                    ?.wikipedia
                    ?.extract,
            )
            assertEquals(10_000, pages.state.value?.wikipediaAt)
            assertEquals("Cached German intro.", cache.read(place.uri)?.wikipedia?.extract)
            assertEquals(10_000, cache.read(place.uri)?.wikipediaAt)
        }

    @Test
    fun townWithWikidataLoadsWikivoyageTravelGuideCachesItAndExcludesCafe() =
        runTest {
            val cache = MemoryPlaceCache()
            val zurich =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/relation/1682248",
                    name = "Zürich",
                    point = GeoPoint(47.3769, 8.5417),
                    osm = OsmId(OsmType.Relation, 1682248),
                    source = PlaceSource.Pinakes,
                    category = "place/city",
                )
            val zurichCard =
                PlaceCardInfo(
                    id = "card-zurich",
                    uri = zurich.uri,
                    name = "Zürich",
                    type = "City",
                    category = "place/city",
                    address = null,
                    lat = 47.3769,
                    lon = 8.5417,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = listOf(AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q72", derived = true)),
                    refs = listOf(zurich.uri),
                    collections = 0,
                    facts = emptyMap(),
                    typePath = listOf("Thing", "Place", "AdministrativeArea", "City"),
                )
            val data =
                object : PlaceData by FakePlaceData() {
                    override suspend fun card(uris: List<String>) = SourceAnswer.Answered(zurichCard, "pinakes")
                }
            val voyage =
                WikipediaSource { targets, lang ->
                    assertEquals("de", lang)
                    assertEquals(listOf(WikipediaTarget.Wikidata("Q72")), targets)
                    SourceAnswer.Answered(
                        WikipediaSummary(
                            extract = "Zürich ist die grösste Stadt der Schweiz.",
                            url = "https://de.wikivoyage.org/wiki/Z%C3%BCrich",
                            lang = "de",
                            title = "Zürich",
                        ),
                        "https://wikivoyage.org",
                    )
                }
            val pages = controller(data, cache, wikivoyage = voyage, language = "de", clock = TestClock(10_000))
            pages.open(zurich)
            advanceUntilIdle()
            assertEquals(
                "Zürich ist die grösste Stadt der Schweiz.",
                pages.state.value
                    ?.wikivoyage
                    ?.extract,
            )
            assertNull(pages.state.value?.wikivoyageAt)
            assertEquals("Zürich ist die grösste Stadt der Schweiz.", cache.read(zurich.uri)?.wikivoyage?.extract)

            // Reopening offline keeps cached travel guide with its saved date.
            val offlinePages =
                controller(
                    FakePlaceData().apply {
                        pinakesDown = true
                        nexusDown = true
                    },
                    cache,
                    wikivoyage = WikipediaSource { _, _ -> SourceAnswer.Unreachable },
                    language = "de",
                    clock = TestClock(25_000),
                )
            offlinePages.open(zurich)
            advanceUntilIdle()
            assertEquals(
                "Zürich ist die grösste Stadt der Schweiz.",
                offlinePages.state.value
                    ?.wikivoyage
                    ?.extract,
            )
            assertEquals(10_000, offlinePages.state.value?.wikivoyageAt)
            assertEquals(10_000, offlinePages.state.value?.shownAt)

            // A café with a Wikidata link does not query Wikivoyage.
            var voyageCalls = 0
            val cafeCard =
                zurichCard.copy(
                    uri = cafe8.uri,
                    name = "Café 8",
                    type = "CafeOrCoffeeShop",
                    category = "amenity/cafe",
                    typePath = listOf("Thing", "Place", "FoodEstablishment", "CafeOrCoffeeShop"),
                )
            val cafeData =
                object : PlaceData by FakePlaceData() {
                    override suspend fun card(uris: List<String>) = SourceAnswer.Answered(cafeCard, "pinakes")
                }
            val cafePages =
                controller(
                    cafeData,
                    wikivoyage =
                        WikipediaSource { _, _ ->
                            voyageCalls++
                            SourceAnswer.Answered(null, "v")
                        },
                    language = "de",
                )
            cafePages.open(cafe8)
            advanceUntilIdle()
            assertEquals(0, voyageCalls)
            assertNull(cafePages.state.value?.wikivoyage)
        }

    @Test
    fun osmWikipediaTagDiscoversWikidataIdForWikivoyageAndKeepsCachedPreferredLanguageOnPartialFallback() =
        runTest {
            val cache = MemoryPlaceCache()
            val zurich =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/relation/1682248",
                    name = "Zürich",
                    point = GeoPoint(47.3769, 8.5417),
                    osm = OsmId(OsmType.Relation, 1682248),
                    source = PlaceSource.Map,
                    category = "place/city",
                )
            val details = KeptPlaceDetails { KeptDetails(mapOf("wikipedia" to "de:Zürich"), fetchedAt = 5_000) }
            val wiki =
                WikipediaSource { _, _ ->
                    SourceAnswer.Answered(
                        WikipediaSummary(
                            extract = "Zürich ist eine Stadt.",
                            url = "https://de.wikipedia.org/wiki/Z%C3%BCrich",
                            lang = "de",
                            title = "Zürich",
                            wikibaseItem = "Q72",
                        ),
                        "https://wikipedia.org",
                    )
                }
            val voyage =
                WikipediaSource { targets, _ ->
                    assertEquals(listOf(WikipediaTarget.Wikidata("Q72")), targets)
                    SourceAnswer.Answered(
                        WikipediaSummary(
                            extract = "Reiseführer Zürich.",
                            url = "https://de.wikivoyage.org/wiki/Z%C3%BCrich",
                            lang = "de",
                            title = "Zürich",
                        ),
                        "https://wikivoyage.org",
                    )
                }
            val pages =
                controller(
                    FakePlaceData(),
                    cache,
                    details = details,
                    wikipedia = wiki,
                    wikivoyage = voyage,
                    language = "de",
                    clock = TestClock(10_000),
                )
            pages.open(zurich)
            advanceUntilIdle()
            assertEquals(
                "Reiseführer Zürich.",
                pages.state.value
                    ?.wikivoyage
                    ?.extract,
            )

            // When German fails and English answers as partialFallback, the cached German text stays.
            val partialWiki =
                WikipediaSource { _, _ ->
                    SourceAnswer.Answered(
                        WikipediaSummary(
                            "Zurich is a city.",
                            "https://en.wikipedia.org/wiki/Zurich",
                            "en",
                            "Zurich",
                            partialFallback = true,
                        ),
                        "https://wikipedia.org",
                    )
                }
            val partialVoyage =
                WikipediaSource { _, _ ->
                    SourceAnswer.Answered(
                        WikipediaSummary("Zurich guide.", "https://en.wikivoyage.org/wiki/Zurich", "en", "Zurich", partialFallback = true),
                        "https://wikivoyage.org",
                    )
                }
            val partialPages =
                controller(
                    FakePlaceData(),
                    cache,
                    details = details,
                    wikipedia = partialWiki,
                    wikivoyage = partialVoyage,
                    language = "de",
                    clock = TestClock(20_000),
                )
            partialPages.open(zurich)
            advanceUntilIdle()
            assertEquals(
                "Zürich ist eine Stadt.",
                partialPages.state.value
                    ?.wikipedia
                    ?.extract,
            )
            assertEquals(10_000, partialPages.state.value?.wikipediaAt)
            assertEquals(
                "Reiseführer Zürich.",
                partialPages.state.value
                    ?.wikivoyage
                    ?.extract,
            )
            assertEquals(10_000, partialPages.state.value?.wikivoyageAt)
        }

    @Test
    fun followedFallbackShowsTagsAndPostsWhenPinakesAndNexusAreUnreachable() =
        runTest {
            val followed =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> =
                        SourceAnswer.Answered(
                            FollowedPlaceSocial(
                                social = PlaceSocial(listOf(PlaceTag("pastries", 1, listOf("alice"), mine = false)), emptyList(), 1, 0),
                                posts =
                                    listOf(
                                        PlacePost(
                                            "pubky://alice/pub/social/v1/posts/p1",
                                            "alice",
                                            "note",
                                            "Warm croissants",
                                            500,
                                            emptyList(),
                                        ),
                                    ),
                                people = mapOf("alice" to PlacePerson("alice", "Alice", null, followed = true)),
                            ),
                            "homeservers",
                        )

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> = SourceAnswer.Answered(emptyList(), "homeservers")
                }
            val data =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val pages = controller(data, viewer = "me", followed = followed)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertTrue(page.followedFallback)
            assertEquals(setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts), page.failed)
            assertEquals(listOf("pastries"), page.tags.map { it.label })
            assertEquals(listOf("Warm croissants"), page.posts.map { it.content })
            assertEquals("Alice", page.people["alice"]?.name)
            assertNull(page.shownAt)
        }

    @Test
    fun followedFallbackUnreachableKeepsOfflineAreaTagsWithoutFollowedFlag() =
        runTest {
            val unreachable =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> = SourceAnswer.Unreachable

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> = SourceAnswer.Unreachable
                }
            val data =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val pages = controller(data, viewer = "me", kept = KeptSchober(fetchedAt = 5_000), followed = unreachable)
            pages.open(schober)
            advanceUntilIdle()
            val page = pages.state.value!!
            assertFalse(page.followedFallback)
            assertEquals(listOf("kept"), page.tags.map { it.label })
            assertEquals(5_000, page.shownAt)
        }

    @Test
    fun keptTagsShowImmediatelyWhileFollowedHomeserversLoadAndExistingAvatarsStay() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val followed =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> {
                        gate.await()
                        return SourceAnswer.Answered(
                            FollowedPlaceSocial(
                                social = PlaceSocial(listOf(PlaceTag("pastries", 1, listOf("alice"), mine = false)), emptyList(), 1, 0),
                                posts =
                                    listOf(
                                        PlacePost(
                                            "pubky://alice/pub/social/v1/posts/p1",
                                            "alice",
                                            "note",
                                            "Warm croissants",
                                            500,
                                            emptyList(),
                                        ),
                                    ),
                                people = mapOf("alice" to PlacePerson("alice", name = null, avatarUrl = null, followed = true)),
                            ),
                            "homeservers",
                        )
                    }

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> = SourceAnswer.Answered(emptyList(), "homeservers")
                }
            val cache = MemoryPlaceCache()
            // Seed an existing cached person with name and avatar.
            cache.saved[FakePlaceData.SCHOBER] =
                PlaceSnapshot(
                    uri = FakePlaceData.SCHOBER,
                    people = listOf(PlacePerson("alice", "Alice Cached", "https://example.invalid/avatar.png", followed = true)),
                    savedAt = 1_000,
                )
            val data =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val pages = controller(data, cache = cache, viewer = "me", kept = KeptSchober(fetchedAt = 5_000), followed = followed)
            pages.open(schober)
            testScheduler.runCurrent()

            val interim = pages.state.value!!
            assertEquals(listOf("kept"), interim.tags.map { it.label })
            assertTrue(PlacePart.Social in interim.loading)
            assertFalse(interim.followedFallback)

            gate.complete(Unit)
            advanceUntilIdle()

            val settled = pages.state.value!!
            assertFalse(PlacePart.Social in settled.loading)
            assertTrue(settled.followedFallback)
            assertEquals(setOf("kept", "pastries"), settled.tags.map { it.label }.toSet())
            assertEquals("Alice Cached", settled.people["alice"]?.name)
            assertEquals("https://example.invalid/avatar.png", settled.people["alice"]?.avatarUrl)
        }

    @Test
    fun saveDoesNotPersistFollowedFallbackTagsOrPostsAsNexusData() =
        runTest {
            val followed =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> =
                        SourceAnswer.Answered(
                            FollowedPlaceSocial(
                                social = PlaceSocial(listOf(PlaceTag("pastries", 1, listOf("alice"), mine = false)), emptyList(), 1, 0),
                                posts =
                                    listOf(
                                        PlacePost(
                                            "pubky://alice/pub/social/v1/posts/p1",
                                            "alice",
                                            "note",
                                            "Warm croissants",
                                            500,
                                            emptyList(),
                                        ),
                                    ),
                                people = mapOf("alice" to PlacePerson("alice", "Alice", null, followed = true)),
                            ),
                            "homeservers",
                        )

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> = SourceAnswer.Answered(emptyList(), "homeservers")
                }

            // Pinakes answers, Nexus fails: UI shows followed tags/posts, cache saves social = null / socialAt = null / no followed post.
            val cacheNoKept = MemoryPlaceCache()
            val data1 = FakePlaceData().apply { nexusDown = true }
            val pages1 = controller(data1, cache = cacheNoKept, viewer = "me", followed = followed)
            pages1.open(schober)
            advanceUntilIdle()
            assertTrue(pages1.state.value!!.followedFallback)
            assertEquals(
                listOf("pastries"),
                pages1.state.value!!
                    .tags
                    .map { it.label },
            )
            val saved1 = cacheNoKept.saved[FakePlaceData.SCHOBER]!!
            assertEquals(null, saved1.social)
            assertEquals(null, saved1.socialAt)
            assertTrue(saved1.posts.isEmpty())
            assertTrue(saved1.people.none { it.id == "alice" })

            // With kept social loaded first: UI shows kept + pastries, cache keeps kept social & its original date (never now).
            val cacheWithKept = MemoryPlaceCache()
            val pages2 =
                controller(data1, cache = cacheWithKept, viewer = "me", kept = KeptSchober(fetchedAt = 5_000), followed = followed)
            pages2.open(schober)
            advanceUntilIdle()
            assertTrue(pages2.state.value!!.followedFallback)
            assertEquals(
                setOf("kept", "pastries"),
                pages2.state.value!!
                    .tags
                    .map { it.label }
                    .toSet(),
            )
            val saved2 = cacheWithKept.saved[FakePlaceData.SCHOBER]!!
            assertEquals(listOf("kept"), saved2.social?.tags?.map { it.label })
            assertEquals(5_000L, saved2.socialAt)
            assertTrue(saved2.posts.isEmpty())
        }

    @Test
    fun saveKeepsViewerProfileWhenFollowedPostArrivesWithoutNexus() =
        runTest {
            val cache = MemoryPlaceCache()
            cache.saved[FakePlaceData.SCHOBER] =
                PlaceSnapshot(
                    uri = FakePlaceData.SCHOBER,
                    people = listOf(PlacePerson("me", "Me", "https://example.invalid/me.png", followed = false)),
                    savedAt = 1_000,
                    viewer = "me",
                )
            val followed =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> =
                        SourceAnswer.Answered(
                            FollowedPlaceSocial(
                                social = PlaceSocial(emptyList(), emptyList(), 0, 0),
                                posts =
                                    listOf(
                                        PlacePost(
                                            "pubky://alice/pub/social/v1/posts/p1",
                                            "alice",
                                            "note",
                                            "Warm croissants",
                                            500,
                                            emptyList(),
                                        ),
                                    ),
                                people = mapOf("alice" to PlacePerson("alice", "Alice", null, followed = true)),
                            ),
                            "homeservers",
                        )

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> = SourceAnswer.Answered(emptyList(), "homeservers")
                }
            val data = FakePlaceData().apply { nexusDown = true }
            val pages = controller(data, cache = cache, viewer = "me", followed = followed)
            pages.open(schober)
            advanceUntilIdle()

            assertTrue(pages.state.value!!.followedFallback)
            val saved = cache.saved[FakePlaceData.SCHOBER]!!
            val viewerPerson = saved.people.singleOrNull { it.id == "me" }
            assertEquals("Me", viewerPerson?.name)
            assertEquals("https://example.invalid/me.png", viewerPerson?.avatarUrl)
            assertTrue(saved.people.none { it.id == "alice" })
            assertTrue(saved.posts.isEmpty())
        }

    @Test
    fun keptWikiOnlyDetailsLoadAboutAndTravelGuideWithoutShowingEmptyOsmDetailsOrOfflineDate() =
        runTest {
            val monument =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/77",
                    name = "Monument",
                    point = GeoPoint(47.37, 8.54),
                    osm = OsmId(OsmType.Node, 77),
                    source = PlaceSource.Map,
                )
            val details =
                KeptPlaceDetails { osm ->
                    if (osm == monument.osm) {
                        KeptDetails(
                            mapOf("wikidata" to "Q72", "wikivoyage" to "de:Zürich"),
                            fetchedAt = 5_000,
                        )
                    } else {
                        null
                    }
                }
            val wiki =
                WikipediaSource { targets, _ ->
                    assertEquals(listOf(WikipediaTarget.Wikidata("Q72")), targets)
                    SourceAnswer.Answered(
                        WikipediaSummary("Monument intro.", "https://de.wikipedia.org/wiki/Monument", "de", "Monument"),
                        "https://wikipedia.org",
                    )
                }
            val voyage =
                WikipediaSource { targets, _ ->
                    assertEquals(
                        listOf(WikipediaTarget.Article("de", "Zürich", checkLangLinks = true), WikipediaTarget.Wikidata("Q72")),
                        targets,
                    )
                    SourceAnswer.Answered(
                        WikipediaSummary("Zürich guide.", "https://de.wikivoyage.org/wiki/Z%C3%BCrich", "de", "Zürich"),
                        "https://wikivoyage.org",
                    )
                }
            val data = FakePlaceData().apply { nexusDown = true }
            val pages = controller(data, details = details, wikipedia = wiki, wikivoyage = voyage, language = "de")
            pages.open(monument)
            advanceUntilIdle()

            val page = pages.state.value!!
            assertNull(page.osm, "Wikimedia tags alone must not create an empty Details section")
            assertNull(page.shownAt, "offline date must not come from kept Wikimedia tags when Details has no OSM rows")
            assertEquals(
                "Monument intro.",
                page.wikipedia?.extract,
            )
            assertEquals(
                "Zürich guide.",
                page.wikivoyage?.extract,
            )
        }

    @Test
    fun cardWithOsmDetailsStillDiscoversKeptWikiTagsWithoutReplacingCardDetails() =
        runTest {
            val details =
                KeptPlaceDetails { osm ->
                    if (osm == schober.osm) {
                        KeptDetails(
                            mapOf(
                                "phone" to "+41 44 999 99 99",
                                "wikipedia" to "de:Conditorei_Schober",
                                "wikivoyage" to "de:Zürich",
                            ),
                            fetchedAt = 5_000,
                        )
                    } else {
                        null
                    }
                }
            val wiki =
                WikipediaSource { targets, _ ->
                    assertEquals(listOf(WikipediaTarget.Article("de", "Conditorei_Schober", checkLangLinks = true)), targets)
                    SourceAnswer.Answered(
                        WikipediaSummary(
                            "Conditorei Schober intro.",
                            "https://de.wikipedia.org/wiki/Conditorei_Schober",
                            "de",
                            "Conditorei Schober",
                        ),
                        "https://wikipedia.org",
                    )
                }
            val voyage =
                WikipediaSource { targets, _ ->
                    assertEquals(listOf(WikipediaTarget.Article("de", "Zürich", checkLangLinks = true)), targets)
                    SourceAnswer.Answered(
                        WikipediaSummary("Zürich guide.", "https://de.wikivoyage.org/wiki/Z%C3%BCrich", "de", "Zürich"),
                        "https://wikivoyage.org",
                    )
                }
            val withCardDetails = FakePlaceData().apply { schoberFacts = mapOf("opening_hours" to "Mo-Fr 07:00-19:00") }
            val pages = controller(withCardDetails, details = details, wikipedia = wiki, wikivoyage = voyage, language = "de")
            pages.open(schober)
            advanceUntilIdle()

            val page = pages.state.value!!
            assertNull(page.keptDetails, "card's OSM Details still win as a whole")
            assertEquals("Mo-Fr 07:00-19:00", page.osm?.openingHours)
            assertNull(page.osm?.phone)
            assertNull(page.shownAt)
            assertEquals(
                "Conditorei Schober intro.",
                page.wikipedia?.extract,
            )
            assertEquals(
                "Zürich guide.",
                page.wikivoyage?.extract,
            )
        }

    @Test
    fun cardWithOsmDetailsAndOnlyEnglishAlsoOnStillUsesKeptPreferredLanguageTag() =
        runTest {
            val details =
                KeptPlaceDetails { osm ->
                    if (osm == schober.osm) {
                        KeptDetails(mapOf("wikipedia" to "de:Conditorei_Schober"), fetchedAt = 5_000)
                    } else {
                        null
                    }
                }
            val englishOnlyCard =
                PlaceCardInfo(
                    id = "card-schober",
                    uri = schober.uri,
                    name = "Conditorei Schober",
                    type = "Café",
                    category = "amenity/cafe",
                    address = null,
                    lat = 47.372,
                    lon = 8.544,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = listOf(AlsoOnLink("Wikipedia (en)", "https://en.wikipedia.org/wiki/Conditorei_Schober", derived = true)),
                    refs = listOf(schober.uri),
                    collections = 0,
                    facts = mapOf("opening_hours" to "Mo-Fr 07:00-19:00"),
                )
            val data =
                object : PlaceData by FakePlaceData() {
                    override suspend fun card(uris: List<String>) = SourceAnswer.Answered(englishOnlyCard, "pinakes")
                }
            val wiki =
                WikipediaSource { targets, _ ->
                    assertEquals(
                        listOf(
                            WikipediaTarget.Article("de", "Conditorei_Schober", checkLangLinks = true),
                            WikipediaTarget.Article("en", "Conditorei_Schober", "https://en.wikipedia.org/wiki/Conditorei_Schober"),
                        ),
                        targets,
                    )
                    SourceAnswer.Answered(
                        WikipediaSummary(
                            "Deutsche Einleitung.",
                            "https://de.wikipedia.org/wiki/Conditorei_Schober",
                            "de",
                            "Conditorei Schober",
                        ),
                        "https://wikipedia.org",
                    )
                }
            val pages = controller(data, details = details, wikipedia = wiki, language = "de")
            pages.open(schober)
            advanceUntilIdle()

            val page = pages.state.value!!
            assertNull(page.keptDetails)
            assertEquals("Deutsche Einleitung.", page.wikipedia?.extract)
        }

    @Test
    fun overturePlaceLoadsWebsiteAndPhoneFromKeptDetails() =
        runTest {
            val overtureRef =
                PlaceRef(
                    uri = "https://baeckerei-muster.ch",
                    name = "Bäckerei Muster",
                    point = GeoPoint(47.37, 8.54),
                    osm = null,
                    source = PlaceSource.Overture,
                    address = "Marktgasse 5",
                    category = "Bakery",
                    locality = "8001 Zürich",
                    overtureId = "ov-1",
                )
            val details =
                object : KeptPlaceDetails {
                    override fun detailsOf(osm: OsmId): KeptDetails? = null

                    override fun detailsOfOverture(
                        overtureId: String,
                        point: GeoPoint?,
                    ): KeptDetails? =
                        if (overtureId == "ov-1") {
                            KeptDetails(
                                mapOf("website" to "https://baeckerei-muster.ch", "phone" to "+41 44 111 22 33"),
                                fetchedAt = 9_000L,
                            )
                        } else {
                            null
                        }
                }
            val data =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val pages = controller(data, details = details)
            pages.open(overtureRef)
            advanceUntilIdle()

            val page = pages.state.value!!
            assertEquals("https://baeckerei-muster.ch", page.osm?.website)
            assertEquals("+41 44 111 22 33", page.osm?.phone)
            assertEquals(9_000L, page.keptDetails?.fetchedAt)
        }

    @Test
    fun overturePlaceWithoutPubkyUriLoadsDetailsAndAsksPinakesAndNexusNothing() =
        runTest {
            val coLocated1 =
                PlaceRef(
                    uri = "overture:ov-coloc-1",
                    name = "Institute A",
                    point = GeoPoint(47.39675, 8.5487),
                    osm = null,
                    source = PlaceSource.Overture,
                    category = "College university",
                    overtureId = "ov-coloc-1",
                    hasPubkyUri = false,
                )
            val coLocated2 =
                PlaceRef(
                    uri = "overture:ov-coloc-2",
                    name = "Institute B",
                    point = GeoPoint(47.39675, 8.5487),
                    osm = null,
                    source = PlaceSource.Overture,
                    category = "College university",
                    overtureId = "ov-coloc-2",
                    hasPubkyUri = false,
                )
            val details =
                object : KeptPlaceDetails {
                    override fun detailsOf(osm: OsmId): KeptDetails? = null

                    override fun detailsOfOverture(
                        overtureId: String,
                        point: GeoPoint?,
                    ): KeptDetails? =
                        when (overtureId) {
                            "ov-coloc-1" -> KeptDetails(mapOf("phone" to "+41 44 100 00 01"), fetchedAt = 9_000L)
                            "ov-coloc-2" -> KeptDetails(mapOf("phone" to "+41 44 100 00 02"), fetchedAt = 9_000L)
                            else -> null
                        }
                }
            val data = FakePlaceData()
            val pages = controller(data, details = details)

            pages.open(coLocated1)
            advanceUntilIdle()
            val page1 = pages.state.value!!
            assertEquals("Institute A", page1.title)
            assertEquals("+41 44 100 00 01", page1.osm?.phone)
            assertTrue(page1.loading.isEmpty())
            assertTrue(page1.failed.isEmpty())
            assertNull(page1.social)
            assertFalse(page1.nothingOnPubky)
            assertTrue(data.askedCards.isEmpty())
            assertTrue(data.askedLinks.isEmpty())
            assertTrue(data.resolved.isEmpty())

            pages.open(coLocated2)
            advanceUntilIdle()
            val page2 = pages.state.value!!
            assertEquals("Institute B", page2.title)
            assertEquals("+41 44 100 00 02", page2.osm?.phone)
            assertTrue(data.askedCards.isEmpty())
            assertTrue(data.askedLinks.isEmpty())
        }

    @Test
    fun mangroveReviewsLoadCacheReopenOfflineAndClearWhenGone() =
        runTest {
            val cache = MemoryPlaceCache()
            val tremonte =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/1924110438",
                    name = "Famiglia Tremonte",
                    point = GeoPoint(47.369829, 8.5207027),
                    osm = OsmId(OsmType.Node, 1924110438),
                    source = PlaceSource.Map,
                )
            val parsed = parseMangroveReviews(PlaceFixtures.read("mangrove-reviews-tremonte.json"), tremonte.osm)
            val mangrove =
                MangroveSource { subject, osm ->
                    assertEquals("geo:47.36983,8.5207?q=Famiglia%20Tremonte&u=50", subject)
                    assertEquals(tremonte.osm, osm)
                    SourceAnswer.Answered(parsed, "https://api.mangrove.reviews")
                }
            val pages = controller(FakePlaceData(), cache, mangrove = mangrove, clock = TestClock(10_000))
            pages.open(tremonte)
            advanceUntilIdle()

            val online = pages.state.value!!
            assertEquals(parsed, online.mangroveReviews)
            assertNull(online.mangroveAt)
            assertNull(online.shownAt)
            assertEquals(parsed, cache.read(tremonte.uri)?.mangroveReviews)

            // Offline reopening keeps cached reviews and exposes their date via shownAt.
            val offlinePages =
                controller(
                    FakePlaceData().apply {
                        pinakesDown = true
                        nexusDown = true
                    },
                    cache,
                    mangrove = MangroveSource { _, _ -> SourceAnswer.Unreachable },
                    clock = TestClock(20_000),
                )
            offlinePages.open(tremonte)
            advanceUntilIdle()
            val offline = offlinePages.state.value!!
            assertEquals(parsed, offline.mangroveReviews)
            assertEquals(10_000L, offline.mangroveAt)
            assertEquals(10_000L, offline.shownAt)

            // When Mangrove later answers empty, cached reviews clear.
            val clearedPages =
                controller(
                    FakePlaceData(),
                    cache,
                    mangrove = MangroveSource { _, _ -> SourceAnswer.Answered(emptyList(), "https://api.mangrove.reviews") },
                    clock = TestClock(30_000),
                )
            clearedPages.open(tremonte)
            advanceUntilIdle()
            val cleared = clearedPages.state.value!!
            assertTrue(cleared.mangroveReviews.isEmpty())
            val cachedAfterClear = cache.read(tremonte.uri)
            assertEquals(emptyList(), cachedAfterClear?.mangroveReviews.orEmpty())
        }

    @Test
    fun coordinatesPlaceNeverAsksMangrove() =
        runTest {
            var asked = 0
            val pin = droppedPin(47.37, 8.54)
            val pages =
                controller(
                    FakePlaceData(),
                    mangrove =
                        MangroveSource { _, _ ->
                            asked++
                            SourceAnswer.Answered(emptyList(), "https://api.mangrove.reviews")
                        },
                )
            pages.open(pin)
            advanceUntilIdle()
            assertEquals(0, asked)
            val state = pages.state.value!!
            assertTrue(state.mangroveReviews.isEmpty())
        }

    @Test
    fun privateGeoLinksForagingCellsAndUncardedWebLinksNeverAskMangrove() =
        runTest {
            val asked = mutableListOf<String>()
            val mangrove =
                MangroveSource { subject, _ ->
                    asked += subject
                    SourceAnswer.Answered(emptyList(), "https://api.mangrove.reviews")
                }
            val pages = controller(FakePlaceData(), mangrove = mangrove)

            pages.open(ForagingFindCell(4738, 854).toPlaceRef())
            advanceUntilIdle()

            pages.open(
                PlaceRef(
                    uri = "geo:47.3,8.5?q=47.3,8.5(Home)",
                    name = "Home",
                    point = GeoPoint(47.3, 8.5),
                    osm = null,
                    source = PlaceSource.LinkText,
                ),
            )
            advanceUntilIdle()

            pages.open(
                PlaceRef(
                    uri = "https://example.org/private-place",
                    name = null,
                    point = null,
                    osm = null,
                    source = PlaceSource.Pinakes,
                ),
            )
            advanceUntilIdle()
            assertTrue(asked.isEmpty())

            val webCard =
                PlaceCardInfo(
                    id = "card-web",
                    uri = "https://example.org/public-cafe",
                    name = "Public Café",
                    type = "CafeOrCoffeeShop",
                    category = "amenity/cafe",
                    address = null,
                    lat = null,
                    lon = null,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = emptyMap(),
                )
            val cardData =
                object : PlaceData by FakePlaceData() {
                    override suspend fun card(uris: List<String>) = SourceAnswer.Answered(webCard, "pinakes")
                }
            val cardPages = controller(cardData, mangrove = mangrove)
            cardPages.open(
                PlaceRef(
                    uri = "https://example.org/public-cafe",
                    name = null,
                    point = null,
                    osm = null,
                    source = PlaceSource.Pinakes,
                ),
            )
            advanceUntilIdle()
            assertEquals(listOf("https://example.org/public-cafe"), asked)
        }

    @Test
    fun overturePlaceAsksMangroveOnlyWhenItHasPubkyUri() =
        runTest {
            val askedSubjects = mutableListOf<String>()
            val parsed = parseMangroveReviews(PlaceFixtures.read("mangrove-reviews-tremonte.json"))
            val mangrove =
                MangroveSource { subject, osm ->
                    askedSubjects += subject
                    assertNull(osm)
                    SourceAnswer.Answered(parsed, "https://api.mangrove.reviews")
                }

            val withoutUri =
                PlaceRef(
                    uri = "overture:ov-no-uri",
                    name = "Institute A",
                    point = GeoPoint(47.39675, 8.5487),
                    osm = null,
                    source = PlaceSource.Overture,
                    overtureId = "ov-no-uri",
                    hasPubkyUri = false,
                )
            val pagesNoUri = controller(FakePlaceData(), mangrove = mangrove)
            pagesNoUri.open(withoutUri)
            advanceUntilIdle()
            assertTrue(askedSubjects.isEmpty())
            assertTrue(
                pagesNoUri.state.value!!
                    .mangroveReviews
                    .isEmpty(),
            )

            val withUri =
                PlaceRef(
                    uri = "https://baeckerei-muster.ch",
                    name = "Bäckerei Muster",
                    point = GeoPoint(47.37, 8.54),
                    osm = null,
                    source = PlaceSource.Overture,
                    overtureId = "ov-with-uri",
                    hasPubkyUri = true,
                )
            val pagesWithUri = controller(FakePlaceData(), mangrove = mangrove)
            pagesWithUri.open(withUri)
            advanceUntilIdle()
            assertEquals(listOf("geo:47.37,8.54?q=B%C3%A4ckerei%20Muster&u=50"), askedSubjects)
            assertEquals(parsed, pagesWithUri.state.value!!.mangroveReviews)
        }

    @Test
    fun placeRefFactsFromSearchPopulateOsmDetailsUntilCardBringsItsOwn() =
        runTest {
            val data = FakePlaceData()
            val pages = controller(data)
            pages.open(
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/8801",
                    name = "Fastned Berlin",
                    point = GeoPoint(52.52, 13.405),
                    osm = OsmId(OsmType.Node, 8801),
                    source = PlaceSource.Map,
                    category = "Charging station",
                    facts =
                        mapOf(
                            "amenity" to "charging_station",
                            "operator" to "Fastned",
                            "socket:type2_combo" to "2",
                            "socket:type2_combo:output" to "300 kW",
                            "fee" to "yes",
                        ),
                ),
            )
            advanceUntilIdle()
            val osm = pages.state.value?.osm
            assertNotNull(osm)
            assertEquals(listOf("2× CCS 300 kW"), osm.sockets.map { it.displayText() })
            assertEquals("Fastned", osm.operator)
            assertEquals("Paid", osm.fee)
        }

    @Test
    fun oldKeptAreaMergesWithFreshSearchFactsAndWikidataOnlyCardKeepsOsmAndOsmFactsAligned() =
        runTest {
            val osmId = OsmId(OsmType.Node, 270803095)
            val data = FakePlaceData().apply { schoberFacts = mapOf("wikidata" to "Q999999") }
            val oldKept =
                KeptPlaceDetails { id ->
                    if (id == osmId) {
                        KeptDetails(
                            facts = mapOf("opening_hours" to "24/7", "operator" to "Old Operator"),
                            fetchedAt = 100L,
                        )
                    } else {
                        null
                    }
                }
            val pages = PlacePageController(data, null, this, details = oldKept, io = UnconfinedTestDispatcher(testScheduler))
            pages.open(
                PlaceRef(
                    uri = FakePlaceData.SCHOBER,
                    name = "Fastned Station",
                    point = GeoPoint(52.52, 13.405),
                    osm = osmId,
                    source = PlaceSource.Map,
                    category = "Charging station",
                    facts =
                        mapOf(
                            "amenity" to "charging_station",
                            "operator" to "Fastned",
                            "socket:type2_combo" to "2",
                            "socket:type2_combo:output" to "300 kW",
                        ),
                ),
            )
            advanceUntilIdle()
            val state = assertNotNull(pages.state.value)
            val osm = assertNotNull(state.osm)
            assertEquals(listOf("2× CCS 300 kW"), osm.sockets.map { it.displayText() })
            assertEquals("24/7", osm.openingHours)
            assertEquals("Fastned", osm.operator)
            assertEquals("24/7", state.osmFacts?.get("opening_hours"))
            assertEquals("Fastned", state.osmFacts?.get("operator"))
            assertEquals("300 kW", state.osmFacts?.get("socket:type2_combo:output"))
            assertTrue(state.askedPlugs)
        }

    @Test
    fun aMotorhomesLayerDumpStationWithAChargerInItsAmenityListSaysNoMissingPlug() =
        runTest {
            // The Motorhomes layer keeps `amenity` but never asks for `socket:*`: its charger in a `;` list has
            // no plugs to miss, so the page must not say "Plug not known".
            val osmId = OsmId(OsmType.Node, 270803096)
            val data = FakePlaceData().apply { pinakesDown = true }
            val pages = PlacePageController(data, null, this, io = UnconfinedTestDispatcher(testScheduler))
            val dump =
                MotorhomePlace(
                    osm = osmId,
                    lat = 52.52,
                    lon = 13.405,
                    name = "Aire Spree",
                    kind = MotorhomeKind.DumpStation,
                    facts = mapOf("amenity" to "sanitary_dump_station;charging_station"),
                )
            pages.open(dump.toPlaceRef())
            advanceUntilIdle()
            val state = assertNotNull(pages.state.value)
            assertTrue(isChargingStation(state.place.category, null, state.osmFacts))
            assertFalse(state.askedPlugs)
        }

    @Test
    fun oldKeptAreaWithoutPlugQueryLeavesAskedPlugsFalseWhileNewKeptAreaSetsTrue() =
        runTest {
            val osmId = OsmId(OsmType.Node, 270803095)
            val data = FakePlaceData().apply { pinakesDown = true }
            val oldKept =
                KeptPlaceDetails { id ->
                    if (id == osmId) {
                        KeptDetails(mapOf("opening_hours" to "24/7", "operator" to "Old Operator"), 100L, askedPlugs = false)
                    } else {
                        null
                    }
                }
            val oldPages = PlacePageController(data, null, this, details = oldKept, io = UnconfinedTestDispatcher(testScheduler))
            oldPages.open(
                PlaceRef(
                    uri = FakePlaceData.SCHOBER,
                    name = "Old Charger",
                    point = GeoPoint(52.52, 13.405),
                    osm = osmId,
                    source = PlaceSource.Map,
                    category = "Charging station",
                ),
            )
            advanceUntilIdle()
            val oldState = assertNotNull(oldPages.state.value)
            assertFalse(oldState.askedPlugs)

            val newKept =
                KeptPlaceDetails { id ->
                    if (id == osmId) {
                        KeptDetails(mapOf("amenity" to "charging_station", "operator" to "New Operator"), 200L, askedPlugs = true)
                    } else {
                        null
                    }
                }
            val newPages = PlacePageController(data, null, this, details = newKept, io = UnconfinedTestDispatcher(testScheduler))
            newPages.open(
                PlaceRef(
                    uri = FakePlaceData.SCHOBER,
                    name = "New Charger",
                    point = GeoPoint(52.52, 13.405),
                    osm = osmId,
                    source = PlaceSource.Map,
                    category = "Charging station",
                ),
            )
            advanceUntilIdle()
            val newState = assertNotNull(newPages.state.value)
            assertTrue(newState.askedPlugs)
        }

    @Test
    fun chargerFromSearchWithWaitingOpeningHoursCorrectionShowsPlugsAndCorrectedHours() =
        runTest {
            val osmId = OsmId(OsmType.Node, 270803095)
            val data = FakePlaceData().apply { schoberFacts = mapOf("wikidata" to "Q999999") }
            val localEdits =
                MutableStateFlow(
                    mapOf(
                        osmId to
                            LocalOsmEdit(
                                osm = osmId,
                                patch = OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 07:00-22:00")),
                                sent = false,
                                editedAt = 500L,
                            ),
                    ),
                )
            val pages =
                PlacePageController(
                    data,
                    null,
                    backgroundScope,
                    io = UnconfinedTestDispatcher(testScheduler),
                    localOsmEdits = localEdits,
                )
            pages.open(
                PlaceRef(
                    uri = FakePlaceData.SCHOBER,
                    name = "Fastned Charger",
                    point = GeoPoint(47.3722, 8.5446),
                    osm = osmId,
                    source = PlaceSource.Map,
                    category = "Charging station",
                    facts =
                        mapOf(
                            "amenity" to "charging_station",
                            "opening_hours" to "24/7",
                            "operator" to "Fastned",
                            "socket:type2_combo" to "2",
                            "socket:type2_combo:output" to "300 kW",
                        ),
                ),
            )
            advanceUntilIdle()
            val state = assertNotNull(pages.state.value)
            val osm = assertNotNull(state.osm)
            assertEquals(listOf("2× CCS 300 kW"), osm.sockets.map { it.displayText() })
            assertEquals("Mo-Fr 07:00-22:00", osm.openingHours)
            assertEquals("Mo-Fr 07:00-22:00", state.osmFacts?.get("opening_hours"))
            assertEquals("300 kW", state.osmFacts?.get("socket:type2_combo:output"))
            assertEquals("Fastned", osm.operator)
            assertTrue(state.askedPlugs)
            assertEquals(false, state.localOsmEdit?.sent)
        }

    @Test
    fun pinPlaceObservesLocalCreatedPlaceAndAppliesLaterEdit() =
        runTest {
            val pin = GeoPoint(47.3722, 8.5446)
            val createdFlow = MutableStateFlow<List<LocalCreatedOsmPlace>>(emptyList())
            val editsFlow = MutableStateFlow<Map<OsmId, LocalOsmEdit>>(emptyMap())
            val pages = controller(FakePlaceData(), localOsmEdits = editsFlow, localCreatedOsmPlaces = createdFlow)
            val pinRef = PlaceRef("geo:47.3722,8.5446", null, pin, null, PlaceSource.Coordinates)
            pages.open(pinRef)
            advanceUntilIdle()
            assertNull(pages.state.value!!.localCreatedOsmPlace)

            val pending =
                LocalCreatedOsmPlace(
                    id = "c1",
                    point = pin,
                    osm = null,
                    tags = mapOf("amenity" to "cafe", "name" to "Café Luna"),
                    sent = false,
                    createdAt = 100L,
                )
            createdFlow.value = listOf(pending)
            advanceUntilIdle()
            assertEquals("Café Luna", pages.state.value!!.title)
            assertEquals("Café", pages.state.value!!.categoryText())

            val nodeId = OsmId(OsmType.Node, 88001)
            createdFlow.value = listOf(pending.copy(osm = nodeId, sent = true))
            editsFlow.value =
                mapOf(
                    nodeId to
                        LocalOsmEdit(
                            nodeId,
                            OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:00")),
                            sent = true,
                            editedAt = 200L,
                        ),
                )
            advanceUntilIdle()
            assertEquals(
                "Mo-Fr 08:00-18:00",
                pages.state.value!!
                    .osm
                    ?.openingHours,
            )

            // Unpinned (pointIsView) Coordinates links near the created place do not adopt the local created place.
            val unpinned =
                PlaceRef(
                    uri = "https://maps.example/#16/47.3722/8.5446",
                    name = null,
                    point = pin,
                    osm = null,
                    source = PlaceSource.Coordinates,
                    pointIsView = true,
                )
            pages.open(unpinned)
            advanceUntilIdle()
            assertEquals(null, pages.state.value!!.localCreatedOsmPlace)
            pages.close()
        }

    @Test
    fun aTransitStopWithPartialOsmDetailsOnItsCardKeepsOfflineAndSearchVehicleTags() =
        runTest {
            val damOsm = OsmId(OsmType.Node, 9140785825)
            val damPoint = GeoPoint(52.3735765, 4.8915153)
            val damRef =
                PlaceRef(
                    uri = damOsm.url,
                    name = "Dam",
                    point = damPoint,
                    osm = damOsm,
                    source = PlaceSource.Map,
                    category = "Bus stop",
                )
            val partialCard =
                PlaceCardInfo(
                    id = "card-dam",
                    uri = damOsm.url,
                    name = "Dam",
                    type = "BusStop",
                    category = "highway/bus_stop",
                    address = "Dam, 1012 Amsterdam",
                    lat = damPoint.lat,
                    lon = damPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("wheelchair" to "yes"),
                )
            val keptReads = mutableListOf<OsmId>()
            val details =
                KeptPlaceDetails { id ->
                    keptReads += id
                    if (id == damOsm) {
                        KeptDetails(
                            mapOf("tram" to "yes", "bus" to "yes", "opening_hours" to "Mo-Su 05:00-24:00"),
                            fetchedAt = 5_000L,
                        )
                    } else {
                        null
                    }
                }
            val cache = MemoryPlaceCache()
            val data = FakePlaceData().apply { cardsByUri = mapOf(damOsm.url to partialCard) }
            val online = controller(data, cache, details = details)
            online.open(damRef)
            advanceUntilIdle()
            val page = assertNotNull(online.state.value)
            assertNull(page.keptDetails, "card OSM details still win as a whole for Details")
            assertEquals(Wheelchair.Yes, page.osm?.wheelchair)
            assertNull(page.osm?.openingHours, "non-transit kept details stay suppressed when card carries OSM details")
            assertNull(page.shownAt)
            assertEquals("Tram and bus stop", page.categoryText())
            assertEquals(TransitStop("Dam", damPoint, null), page.departureStop)
            assertEquals(listOf(damOsm), keptReads)

            // Reopening offline from the cached partial card preserves kept vehicle tags too.
            keptReads.clear()
            val offline = controller(FakePlaceData().apply { pinakesDown = true }, cache, details = details)
            offline.open(damRef)
            advanceUntilIdle()
            val offlinePage = assertNotNull(offline.state.value)
            assertNull(offlinePage.keptDetails)
            assertEquals(Wheelchair.Yes, offlinePage.osm?.wheelchair)
            assertNull(offlinePage.osm?.openingHours)
            assertEquals("Tram and bus stop", offlinePage.categoryText())
            assertEquals(TransitStop("Dam", damPoint, null), offlinePage.departureStop)
            assertEquals(listOf(damOsm), keptReads)

            // A link opened without category also recovers kept vehicle tags when resolve() returns partial details.
            keptReads.clear()
            val linkRef = PlaceRef(uri = damOsm.url, name = null, point = null, osm = damOsm, source = PlaceSource.LinkText)
            val resolveData = FakePlaceData().apply { resolvedCardsByUri = mapOf(damOsm.url to partialCard) }
            val resolvedPages = controller(resolveData, details = details)
            resolvedPages.open(linkRef)
            advanceUntilIdle()
            val resolvedPage = assertNotNull(resolvedPages.state.value)
            assertNull(resolvedPage.keptDetails)
            assertEquals(Wheelchair.Yes, resolvedPage.osm?.wheelchair)
            assertNull(resolvedPage.osm?.openingHours)
            assertEquals("Tram and bus stop", resolvedPage.categoryText())
            assertEquals(TransitStop("Dam", damPoint, null), resolvedPage.departureStop)
            assertEquals(listOf(damOsm), keptReads)

            // onLocalOsmEditCheck receives keptDetails = null when a transit stop's partial card arrives.
            val editChecks = mutableListOf<KeptDetails?>()
            val checkPages =
                PlacePageController(
                    data = data,
                    cache = null,
                    scope = this,
                    io = StandardTestDispatcher(testScheduler),
                    details = details,
                    onLocalOsmEditCheck = { _, _, checkedKept -> editChecks += checkedKept },
                )
            checkPages.open(damRef)
            advanceUntilIdle()
            assertEquals(listOf<KeptDetails?>(null), editChecks)

            // A stop opened from search with PlaceRef.facts keeps its vehicle tags when a partial card arrives.
            val searchRef = damRef.copy(facts = mapOf("tram" to "yes", "bus" to "yes"))
            val searchPages = controller(data)
            searchPages.open(searchRef)
            advanceUntilIdle()
            val searchPage = assertNotNull(searchPages.state.value)
            assertEquals("Tram and bus stop", searchPage.categoryText())
            assertEquals(TransitStop("Dam", damPoint, null), searchPage.departureStop)

            // A card carrying its own vehicle tags uses them without consulting kept details.
            keptReads.clear()
            val busOnlyCard = partialCard.copy(facts = mapOf("wheelchair" to "yes", "bus" to "yes"))
            val busOnlyPages =
                controller(
                    FakePlaceData().apply { cardsByUri = mapOf(damOsm.url to busOnlyCard) },
                    details = details,
                )
            busOnlyPages.open(searchRef)
            advanceUntilIdle()
            val busOnlyPage = assertNotNull(busOnlyPages.state.value)
            assertEquals("Bus stop", busOnlyPage.categoryText())
            assertEquals(TransitStop("Dam", damPoint, StopKind.Bus), busOnlyPage.departureStop)
            assertEquals(emptyList(), keptReads)

            // A cached partial card replaced by a fresh card with bus=yes drops keptTransitFacts,
            // and replaced by a bare card without OSM details restores keptDetails.
            val replacedWithBus =
                controller(
                    FakePlaceData().apply { cardsByUri = mapOf(damOsm.url to busOnlyCard) },
                    cache,
                    details = details,
                )
            replacedWithBus.open(damRef)
            advanceUntilIdle()
            val busReplacedPage = assertNotNull(replacedWithBus.state.value)
            assertTrue(busReplacedPage.keptTransitFacts.isEmpty())
            assertEquals("Bus stop", busReplacedPage.categoryText())
            assertEquals(TransitStop("Dam", damPoint, StopKind.Bus), busReplacedPage.departureStop)

            val bareCard = partialCard.copy(facts = emptyMap())
            val replacedWithBare =
                controller(
                    FakePlaceData().apply { cardsByUri = mapOf(damOsm.url to bareCard) },
                    cache,
                    details = details,
                )
            replacedWithBare.open(damRef)
            advanceUntilIdle()
            val bareReplacedPage = assertNotNull(replacedWithBare.state.value)
            assertNotNull(bareReplacedPage.keptDetails)
            assertEquals("Mo-Su 05:00-24:00", bareReplacedPage.osm?.openingHours)
            assertEquals("Tram and bus stop", bareReplacedPage.categoryText())

            // A card explicitly tagging bus=no overrides kept bus=yes while keeping tram=yes.
            val noBusCard = partialCard.copy(facts = mapOf("wheelchair" to "yes", "bus" to "no"))
            val noBusPages =
                controller(
                    FakePlaceData().apply { cardsByUri = mapOf(damOsm.url to noBusCard) },
                    details = details,
                )
            noBusPages.open(damRef)
            advanceUntilIdle()
            val noBusPage = assertNotNull(noBusPages.state.value)
            assertEquals("Tram stop", noBusPage.categoryText())
            assertEquals(TransitStop("Dam", damPoint, StopKind.Rail), noBusPage.departureStop)
        }

    @Test
    fun aCachedCardWithoutOsmDetailsReplacedByPartialCardKeepsOfflineVehicleTags() =
        runTest {
            val damOsm = OsmId(OsmType.Node, 9140785825)
            val damPoint = GeoPoint(52.3735765, 4.8915153)
            val damRef =
                PlaceRef(
                    uri = damOsm.url,
                    name = "Dam",
                    point = damPoint,
                    osm = damOsm,
                    source = PlaceSource.Map,
                    category = "Bus stop",
                )
            val bareCard =
                PlaceCardInfo(
                    id = "card-dam",
                    uri = damOsm.url,
                    name = "Dam",
                    type = "BusStop",
                    category = "highway/bus_stop",
                    address = "Dam, 1012 Amsterdam",
                    lat = damPoint.lat,
                    lon = damPoint.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = emptyMap(),
                )
            val partialCard = bareCard.copy(facts = mapOf("wheelchair" to "yes"))
            val details =
                KeptPlaceDetails { id ->
                    if (id == damOsm) KeptDetails(mapOf("tram" to "yes", "bus" to "yes"), fetchedAt = 5_000L) else null
                }
            val cache = MemoryPlaceCache()
            controller(FakePlaceData().apply { cardsByUri = mapOf(damOsm.url to bareCard) }, cache, details = details).apply {
                open(damRef)
                advanceUntilIdle()
            }
            val refreshed =
                controller(
                    FakePlaceData().apply { cardsByUri = mapOf(damOsm.url to partialCard) },
                    cache,
                    details = details,
                )
            refreshed.open(damRef)
            advanceUntilIdle()
            val page = assertNotNull(refreshed.state.value)
            assertNull(page.keptDetails)
            assertEquals("Tram and bus stop", page.categoryText())
            assertEquals(TransitStop("Dam", damPoint, null), page.departureStop)
        }

    @Test
    fun resolvedLoadHandsKeptDetailsToLocalOsmEditCheckUnlessResolvedCardBringsOsmDetails() =
        runTest {
            val osm = OsmId(OsmType.Node, 424242)
            val point = GeoPoint(47.3722, 8.5446)
            val ref = PlaceRef(uri = osm.url, name = "Corner Shop", point = point, osm = osm, source = PlaceSource.Map)
            val kept = KeptDetails(mapOf("opening_hours" to "Mo-Fr 09:00-18:00"), fetchedAt = 5_000L)
            val details = KeptPlaceDetails { id -> if (id == osm) kept else null }
            val checks = mutableListOf<Pair<Map<String, String>?, KeptDetails?>>()

            fun openWith(data: FakePlaceData): PlacePageState {
                checks.clear()
                val pages =
                    PlacePageController(
                        data = data,
                        cache = null,
                        scope = this,
                        io = StandardTestDispatcher(testScheduler),
                        details = details,
                        onLocalOsmEditCheck = { _, cardFacts, checkedKept -> checks += cardFacts to checkedKept },
                    )
                pages.open(ref)
                advanceUntilIdle()
                return assertNotNull(pages.state.value)
            }

            // 1. resolve() answers null -> keptDetails is handed over so a newer offline download clears a sent edit.
            val nullState = openWith(FakePlaceData())
            assertEquals(kept, nullState.keptDetails)
            assertEquals(listOf<Pair<Map<String, String>?, KeptDetails?>>(null to kept), checks)

            val bareCard =
                PlaceCardInfo(
                    id = "card-shop",
                    uri = osm.url,
                    name = "Corner Shop",
                    type = "Shop",
                    category = "shop/convenience",
                    address = "Main St 1",
                    lat = point.lat,
                    lon = point.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = emptyMap(),
                )

            // 2. resolve() answers a card without OSM details -> keptDetails is still handed over.
            val bareState = openWith(FakePlaceData().apply { resolvedCardsByUri = mapOf(osm.url to bareCard) })
            assertEquals(kept, bareState.keptDetails)
            assertEquals(listOf<Pair<Map<String, String>?, KeptDetails?>>(emptyMap<String, String>() to kept), checks)

            // 3. resolve() answers a card with OSM details -> card details win and keptDetails is null.
            val detailedCard = bareCard.copy(facts = mapOf("opening_hours" to "24/7"))
            val detailedState = openWith(FakePlaceData().apply { resolvedCardsByUri = mapOf(osm.url to detailedCard) })
            assertNull(detailedState.keptDetails)
            assertEquals(listOf<Pair<Map<String, String>?, KeptDetails?>>(detailedCard.facts to null), checks)

            // 4. resolve() is unreachable -> keptDetails is still handed over with cardFacts = null.
            val unreachableState = openWith(FakePlaceData().apply { resolveDown = true })
            assertEquals(kept, unreachableState.keptDetails)
            assertEquals(listOf<Pair<Map<String, String>?, KeptDetails?>>(null to kept), checks)
        }

    @Test
    fun resolvedLoadRestoresKeptDetailsWhenCachedCardWithOsmDetailsIsCleared() =
        runTest {
            val osm = OsmId(OsmType.Node, 434343)
            val point = GeoPoint(47.3722, 8.5446)
            val ref = PlaceRef(uri = osm.url, name = "Corner Shop", point = point, osm = osm, source = PlaceSource.Map)
            val cachedDetailedCard =
                PlaceCardInfo(
                    id = "card-shop",
                    uri = osm.url,
                    name = "Corner Shop",
                    type = "Shop",
                    category = "shop/convenience",
                    address = "Main St 1",
                    lat = point.lat,
                    lon = point.lon,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("opening_hours" to "Mo-Fr 07:00-19:00"),
                )
            val kept = KeptDetails(mapOf("opening_hours" to "Mo-Su 08:00-18:00"), fetchedAt = 5_000L)
            val details = KeptPlaceDetails { id -> if (id == osm) kept else null }
            val cache = MemoryPlaceCache()
            controller(
                FakePlaceData().apply { cardsByUri = mapOf(osm.url to cachedDetailedCard) },
                cache,
                details = details,
            ).apply {
                open(ref)
                advanceUntilIdle()
            }

            // Pinakes card() returns null (triggering resolve()), and resolve() returns null:
            // cached detailed card is replaced by null, so offline keptDetails must be restored and checked.
            val checks = mutableListOf<KeptDetails?>()
            val pages =
                PlacePageController(
                    data = FakePlaceData(),
                    cache = cache,
                    scope = this,
                    io = StandardTestDispatcher(testScheduler),
                    details = details,
                    onLocalOsmEditCheck = { _, _, checkedKept -> checks += checkedKept },
                )
            pages.open(ref)
            advanceUntilIdle()
            val state = assertNotNull(pages.state.value)
            assertNull(state.card)
            assertEquals(kept, state.keptDetails)
            assertEquals("Mo-Su 08:00-18:00", state.osm?.openingHours)
            assertEquals(listOf<KeptDetails?>(kept), checks)

            // Same when resolve() returns a bare card without OSM details or is unreachable.
            val bareCard = cachedDetailedCard.copy(facts = emptyMap())
            checks.clear()
            val barePages =
                PlacePageController(
                    data = FakePlaceData().apply { resolvedCardsByUri = mapOf(osm.url to bareCard) },
                    cache = cache,
                    scope = this,
                    io = StandardTestDispatcher(testScheduler),
                    details = details,
                    onLocalOsmEditCheck = { _, _, checkedKept -> checks += checkedKept },
                )
            barePages.open(ref)
            advanceUntilIdle()
            val bareState = assertNotNull(barePages.state.value)
            assertEquals(bareCard, bareState.card)
            assertEquals(kept, bareState.keptDetails)
            assertEquals("Mo-Su 08:00-18:00", bareState.osm?.openingHours)
            assertEquals(listOf<KeptDetails?>(kept), checks)

            checks.clear()
            val unreachablePages =
                PlacePageController(
                    data = FakePlaceData().apply { resolveDown = true },
                    cache = cache,
                    scope = this,
                    io = StandardTestDispatcher(testScheduler),
                    details = details,
                    onLocalOsmEditCheck = { _, _, checkedKept -> checks += checkedKept },
                )
            unreachablePages.open(ref)
            advanceUntilIdle()
            val unreachableState = assertNotNull(unreachablePages.state.value)
            assertNull(unreachableState.card)
            assertEquals(kept, unreachableState.keptDetails)
            assertEquals("Mo-Su 08:00-18:00", unreachableState.osm?.openingHours)
            assertEquals(listOf<KeptDetails?>(kept), checks)
        }

    @Test
    fun sentLocalOsmEditClearsAfterResolveWhenNewerKeptDetailsExistAndStaysWhenOlder() =
        runTest {
            val osm = OsmId(OsmType.Node, 444444)
            val point = GeoPoint(47.3722, 8.5446)
            val ref = PlaceRef(uri = osm.url, name = "Corner Shop", point = point, osm = osm, source = PlaceSource.Map)
            val clock = TestClock(10_000L)
            val edits =
                object : OsmEdits {
                    override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                    override suspend fun fetchNearby(point: GeoPoint) = OsmNearbyFetchResult.Unreachable

                    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> =
                        items.associate { it.id to OsmEditAnswer.Sent(2, emptyMap()) }
                }
            val osmEdits =
                OsmEditController(
                    edits = edits,
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    clock = clock,
                    currentAuth = { OsmNoteAuth("https://api.osm.test", "tok", userId = 42L, signInId = "s1") },
                )
            osmEdits.send(
                pageId = "p1",
                target = OsmEditTarget(osm, "Corner Shop", point),
                patch = OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 09:00-17:00")),
                comment = "hours",
                surveyed = true,
            )
            runCurrent()
            assertNotNull(osmEdits.localEdits.value[osm])

            // Older kept details (fetchedAt <= editedAt) leave the sent local override in place.
            val olderDetails = KeptPlaceDetails { KeptDetails(mapOf("opening_hours" to "Mo-Fr 08:00-16:00"), fetchedAt = 9_000L) }
            val olderData = FakePlaceData()
            val olderPages =
                PlacePageController(
                    data = olderData,
                    cache = null,
                    scope = backgroundScope,
                    clock = clock,
                    io = StandardTestDispatcher(testScheduler),
                    details = olderDetails,
                    localOsmEdits = osmEdits.localEdits,
                    onLocalOsmEditCheck = osmEdits::reconcileWithCard,
                )
            olderPages.open(ref)
            advanceUntilIdle()
            runCurrent()
            val olderState = assertNotNull(olderPages.state.value)
            assertFalse(PlacePart.Card in olderState.loading)
            assertEquals(listOf(osm.url), olderData.resolved)
            assertNotNull(osmEdits.localEdits.value[osm])
            assertEquals("Mo-Fr 09:00-17:00", olderState.osm?.openingHours)

            // Newer kept details (fetchedAt > editedAt) clear the sent local override when resolve() has no OSM details.
            val newerDetails = KeptPlaceDetails { KeptDetails(mapOf("opening_hours" to "Mo-Su 08:00-18:00"), fetchedAt = 20_000L) }
            val newerData = FakePlaceData()
            val newerPages =
                PlacePageController(
                    data = newerData,
                    cache = null,
                    scope = backgroundScope,
                    clock = clock,
                    io = StandardTestDispatcher(testScheduler),
                    details = newerDetails,
                    localOsmEdits = osmEdits.localEdits,
                    onLocalOsmEditCheck = osmEdits::reconcileWithCard,
                )
            newerPages.open(ref)
            advanceUntilIdle()
            runCurrent()
            val newerState = assertNotNull(newerPages.state.value)
            assertFalse(PlacePart.Card in newerState.loading)
            assertEquals(listOf(osm.url), newerData.resolved)
            assertNull(osmEdits.localEdits.value[osm])
            assertNull(newerState.localOsmEdit)
            assertEquals("Mo-Su 08:00-18:00", newerState.osm?.openingHours)
        }

    @Test
    fun aResolvedShortLinkWithTheSameUriReloadsCardSocialAndOsmDetails() =
        runTest {
            val shortUri = "https://maps.app.goo.gl/AbCdEf123"
            val data =
                FakePlaceData().apply {
                    pinakesDown = true
                    nexusDown = true
                }
            val pages = controller(data)
            val unfollowed =
                PlaceRef(
                    uri = shortUri,
                    name = "Conditorei schober",
                    point = null,
                    osm = null,
                    source = PlaceSource.LinkText,
                    offline = true,
                    shortLinkUnfollowed = true,
                )
            pages.open(unfollowed)
            advanceUntilIdle()
            val before = assertNotNull(pages.state.value)
            assertTrue(before.place.shortLinkUnfollowed)
            assertNull(before.card)
            assertTrue(before.offline)

            data.pinakesDown = false
            data.nexusDown = false
            data.cardsByUri =
                mapOf(
                    FakePlaceData.SCHOBER to
                        parsePinakesCard(PlaceFixtures.read("pinakes-card-schober.json")),
                )
            val resolved =
                PlaceRef(
                    uri = shortUri,
                    name = "Conditorei schober",
                    point = GeoPoint(47.3722, 8.5446),
                    osm = OsmId(OsmType.Node, 270803095),
                    source = PlaceSource.Pinakes,
                    offline = false,
                    shortLinkUnfollowed = false,
                )
            pages.open(resolved)
            advanceUntilIdle()

            val after = assertNotNull(pages.state.value)
            assertFalse(after.place.shortLinkUnfollowed)
            assertFalse(after.offline, "resolved short link must clear prior offline failures")
            assertNotNull(after.card, "resolved short link must reload Pinakes card")
            assertNotNull(after.social, "resolved short link must reload Nexus social tags")
        }
}
