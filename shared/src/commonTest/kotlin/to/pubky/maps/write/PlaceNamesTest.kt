package to.pubky.maps.write

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ME = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
private const val ZURICH = "https://www.openstreetmap.org/relation/1682248"
private const val SCHOBER = "https://www.openstreetmap.org/node/270803095"
private const val HENRICI = "https://www.openstreetmap.org/node/1"
private const val PIN = "geo:47.37,8.54"
private val ZURICH_POINT = GeoPoint(47.37445, 8.54104)

/** The names of places bookmarked, tagged or collected where this phone never opened them, from their cards. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceNamesTest {
    private val writes = FakePubkyWrites()
    private val store = MemoryWriteStore()
    private val phone = MemoryPhoneStore()
    private val account = MutableStateFlow<AccountState>(AccountState.Loading)

    /** Every card asked for, in order. */
    private val asked = mutableListOf<String>()
    private var cards: Map<String, PlaceCardInfo> = emptyMap()

    /** No server answers while true. */
    private var unreachable = false

    /** When set, every card read waits for it. */
    private var gate: CompletableDeferred<Unit>? = null

    private val placeCards =
        PlaceCards { place ->
            asked += place
            gate?.await()
            if (unreachable) SourceAnswer.Unreachable else SourceAnswer.Answered(cards[place], "pinakes")
        }

    private fun signedIn(
        bookmarks: List<String> = emptyList(),
        tags: List<String> = emptyList(),
        connection: Connection = Connection.Online,
        refreshedAt: Long = 500,
    ) {
        account.value =
            AccountState.SignedIn(
                AccountUser(ME, "Ada"),
                CachedAccount(
                    ME,
                    "Ada",
                    refreshedAt,
                    tags.map { CachedTag("/pub/social/v1/tags/${it.hashCode()}", it, "coffee", 1) },
                    bookmarks.map { CachedBookmark("/priv/social/v1/bookmarks/${it.hashCode()}", it) },
                ),
                connection,
            )
    }

    private fun TestScope.controller(withCards: Boolean = true): WriteController {
        val controller =
            WriteController(
                writes = { writes },
                store = store,
                phone = phone,
                files = MemoryOutboxFiles(),
                account = account,
                updateAccount = {},
                refreshAccount = {},
                settings = { AppSettings() },
                scope = backgroundScope,
                io = StandardTestDispatcher(testScheduler),
                now = { 1_000L },
                webPages = NoWebPages,
                cards = placeCards.takeIf { withCards },
            )
        runCurrent()
        return controller
    }

    @Test
    fun aBookmarkAndATagFromAnotherPhoneAreNamedByTheirCards() =
        runTest {
            cards = mapOf(ZURICH to card(ZURICH, "Zürich", ZURICH_POINT), SCHOBER to card(SCHOBER, "Conditorei schober"))
            signedIn(bookmarks = listOf(ZURICH), tags = listOf(SCHOBER))
            val controller = controller()
            runCurrent()

            val own = controller.own.value
            val bookmark = own.saved.single()
            assertEquals("Zürich", bookmark.name, "the Bookmarks page's row")
            assertEquals(ZURICH_POINT, bookmark.point, "its pin on the map")
            assertEquals("Conditorei schober", own.names[SCHOBER], "the Account page's tag row")
            assertEquals(mapOf(ZURICH to "Zürich", SCHOBER to "Conditorei schober"), store.names, "kept for the next start")
            assertEquals(ZURICH_POINT, store.placePoints[ZURICH])
        }

    @Test
    fun theAccountPageNamesATagRowByItsCard() =
        runTest {
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            signedIn(tags = listOf("https://osm.org/relation/1682248"))
            val controller = controller()
            runCurrent()

            // As the homeserver spells it; the Account page compares it as the core spells it.
            assertEquals("Zürich", accountPlaceLabel("https://osm.org/relation/1682248", controller.own.value.names, writes::normalize))
        }

    @Test
    fun aCardIsReadOncePerStartAndNotForANamedPlace() =
        runTest {
            store.names[HENRICI] = "Café Henrici"
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            signedIn(bookmarks = listOf(ZURICH, HENRICI, SCHOBER))
            controller()
            runCurrent()
            assertEquals(
                setOf(ZURICH, SCHOBER),
                asked.toSet(),
                "Henrici has its name; Schober's card is asked although Pinakes does not know it",
            )
            assertEquals(2, asked.size)

            // The next refresh asks nothing again.
            signedIn(bookmarks = listOf(ZURICH, HENRICI, SCHOBER), refreshedAt = 600)
            runCurrent()
            assertEquals(2, asked.size, "asked once per start: $asked")
        }

    @Test
    fun aPlaceNoServerAnsweredForIsAskedAgainAtTheNextRefresh() =
        runTest {
            unreachable = true
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"), SCHOBER to card(SCHOBER, "Conditorei schober"))
            signedIn(bookmarks = listOf(ZURICH, SCHOBER))
            val controller = controller()
            runCurrent()
            assertTrue(asked.size in 1..2, "a round stops asking once no server answers: $asked")
            assertNull(
                controller.own.value.saved
                    .first()
                    .name,
            )

            unreachable = false
            asked.clear()
            signedIn(bookmarks = listOf(ZURICH, SCHOBER), refreshedAt = 600)
            runCurrent()
            assertEquals(setOf(ZURICH, SCHOBER), asked.toSet())
            assertEquals(
                setOf("Zürich", "Conditorei schober"),
                controller.own.value.saved
                    .map { it.name }
                    .toSet(),
            )
        }

    @Test
    fun nothingIsAskedOfflineForAPointOrForWhatStaysOnThePhone() =
        runTest {
            phone.data = PhoneData(saved = listOf(PhoneSaved(HENRICI, null, 1)))
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            signedIn(bookmarks = listOf(ZURICH), connection = Connection.Offline)
            controller()
            runCurrent()
            assertEquals(emptyList(), asked, "offline")

            signedIn(bookmarks = listOf(ZURICH, PIN))
            runCurrent()
            assertEquals(listOf(ZURICH), asked, "a geo: point is named by its coordinates; the phone's own bookmark never leaves it")
        }

    @Test
    fun aHomeserverCollectionsItemsAreNamedOnceTheCollectionsAreRead() =
        runTest {
            cards = mapOf(SCHOBER to card(SCHOBER, "Conditorei schober"))
            val list = OwnList("pubky://$ME/pub/social/v1/posts/L1", Kept.Public, "Cafés", listOf(SCHOBER))
            writes.scans = mapOf(true to ListScan(emptyList(), emptyList()), false to ListScan(listOf(list), emptyList()))
            signedIn()
            val controller = controller()
            runCurrent()

            assertEquals(listOf(SCHOBER), asked)
            assertEquals("Conditorei schober", controller.own.value.names[SCHOBER])
        }

    @Test
    fun aSignOutWhileTheCardsAreReadKeepsNoName() =
        runTest {
            gate = CompletableDeferred()
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            signedIn(bookmarks = listOf(ZURICH))
            val controller = controller()
            runCurrent()
            assertEquals(listOf(ZURICH), asked)

            account.value = AccountState.SignedOut()
            runCurrent()
            gate?.complete(Unit)
            runCurrent()

            assertEquals(emptyMap(), store.names)
            assertEquals(emptyMap(), controller.own.value.names)
        }

    @Test
    fun aNameTheUsersPageGaveMeanwhileStays() =
        runTest {
            gate = CompletableDeferred()
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            signedIn(bookmarks = listOf(ZURICH))
            val controller = controller()
            runCurrent()

            controller.remember(WriteTarget(ZURICH, "Stadt Zürich"), setOf(ZURICH))
            runCurrent()
            gate?.complete(Unit)
            runCurrent()

            assertEquals(
                "Stadt Zürich",
                controller.own.value.saved
                    .single()
                    .name,
            )
        }

    @Test
    fun aCardThatIsNoPlaceNamesNothing() =
        runTest {
            cards = mapOf(ZURICH to card(ZURICH, "An article", point = null))
            signedIn(bookmarks = listOf(ZURICH))
            val controller = controller()
            runCurrent()

            assertEquals(listOf(ZURICH), asked)
            assertNull(
                controller.own.value.saved
                    .single()
                    .name,
            )
        }

    @Test
    fun moreThanARoundAreNamedRoundAfterRoundEachAskedOnce() =
        runTest {
            val places = (1..120).map { "https://www.openstreetmap.org/node/$it" }
            cards = places.associateWith { card(it, "Place ${it.substringAfterLast('/')}") }
            signedIn(bookmarks = places)
            val controller = controller()
            runCurrent()
            // A refresh while the rounds run starts no round of its own.
            signedIn(bookmarks = places, refreshedAt = 600)
            runCurrent()

            assertEquals(places.size, asked.size, "each asked once")
            assertEquals(places.toSet(), asked.toSet())
            assertTrue(
                controller.own.value.saved
                    .all { it.name != null },
            )
        }

    @Test
    fun aCardsPointDoesNotReplaceOneKept() =
        runTest {
            val kept = GeoPoint(47.0, 8.0)
            store.placePoints[ZURICH] = kept
            cards = mapOf(ZURICH to card(ZURICH, "Zürich", ZURICH_POINT))
            signedIn(bookmarks = listOf(ZURICH))
            val controller = controller()
            runCurrent()

            assertEquals(
                "Zürich",
                controller.own.value.saved
                    .single()
                    .name,
            )
            assertEquals(
                kept,
                controller.own.value.saved
                    .single()
                    .point,
            )
        }

    @Test
    fun withoutCardsThePlacesKeepTheirLinks() =
        runTest {
            signedIn(bookmarks = listOf(ZURICH))
            val controller = controller(withCards = false)
            runCurrent()

            assertNull(
                controller.own.value.saved
                    .single()
                    .name,
            )
        }

    @Test
    fun namelessPlacesAreTheHomeserversInPageOrder() {
        val own =
            OwnData(
                viewer = ME,
                saved = listOf(SavedEntry(ZURICH, Kept.Private, null), SavedEntry(HENRICI, Kept.Phone, null)),
                tags = listOf(OwnTag(SCHOBER, "coffee"), OwnTag(ZURICH, "city"), OwnTag(PIN, "here")),
                lists =
                    listOf(
                        OwnList("phone:1", Kept.Phone, "Mine", listOf(HENRICI)),
                        OwnList("pubky://$ME/pub/social/v1/posts/L1", Kept.Public, "Cafés", listOf(SCHOBER, "https://kunsthaus.ch/")),
                    ),
            )
        assertEquals(listOf(ZURICH, SCHOBER, "https://kunsthaus.ch/"), namelessPlaces(own))
        assertEquals(listOf(ZURICH), namelessPlaces(own.copy(names = mapOf(SCHOBER to "Schober", "https://kunsthaus.ch/" to "Kunsthaus"))))
        assertEquals(emptyList(), namelessPlaces(own.copy(viewer = null)), "signed out")
    }

    private fun card(
        uri: String,
        name: String?,
        point: GeoPoint? = GeoPoint(47.37, 8.54),
    ) = PlaceCardInfo(
        id = uri.hashCode().toString(),
        uri = uri,
        name = name,
        type = null,
        category = null,
        address = null,
        lat = point?.lat,
        lon = point?.lon,
        description = null,
        image = null,
        credits = emptyList(),
        attribution = null,
        alsoOn = emptyList(),
        refs = emptyList(),
        collections = 0,
        facts = emptyMap(),
    )
}
