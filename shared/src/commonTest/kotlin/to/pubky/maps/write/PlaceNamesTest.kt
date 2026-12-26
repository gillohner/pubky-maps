package to.pubky.maps.write

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.WebPagePlaces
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
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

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

    /** Links every server refuses (as Pinakes answers 400 to a link with no scheme): no server answers for them. */
    private var refused: Set<String> = emptySet()

    /** Links no server answers for the first time they are asked (a timeout, a 5xx): answered after. */
    private val failOnce = mutableSetOf<String>()

    /** No server answers once this many cards were asked for. */
    private var downAfter = Int.MAX_VALUE

    /** While true, each card read waits for its own entry here, in the order they start. */
    private var holding = false
    private val holds = mutableListOf<CompletableDeferred<Unit>>()

    /** When set, every card read waits for it. */
    private var gate: CompletableDeferred<Unit>? = null

    private val placeCards =
        PlaceCards { place ->
            asked += place
            gate?.await()
            if (holding) CompletableDeferred<Unit>().also { holds += it }.await()
            if (unreachable || place in refused || failOnce.remove(place) || asked.size > downAfter) {
                SourceAnswer.Unreachable
            } else {
                SourceAnswer.Answered(cards[place], "pinakes")
            }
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

    /** The phone's clock (epoch ms). */
    private var clock = 1_000L

    /** A run of the app: cancelling it is the app ending, the stores staying. */
    private fun TestScope.appRun(): CoroutineScope =
        CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))

    /**
     * The Pinakes server list of the settings; not a StateFlow, so an equal list emitted again reaches
     * the controller, as one does when other settings change in the app.
     */
    private val pinakes = MutableSharedFlow<List<String>>(replay = 1).apply { tryEmit(listOf("https://pinakes.example.org")) }

    /** How often the controller asked the account to be read again. */
    private var accountRefreshes = 0

    private fun TestScope.controller(
        withCards: Boolean = true,
        run: CoroutineScope = backgroundScope,
        webPages: WebPagePlaces = NoWebPages,
    ): WriteController {
        val controller =
            WriteController(
                writes = { writes },
                store = store,
                phone = phone,
                files = MemoryOutboxFiles(),
                account = account,
                updateAccount = {},
                refreshAccount = { accountRefreshes++ },
                settings = { AppSettings() },
                scope = run,
                io = StandardTestDispatcher(testScheduler),
                now = { clock },
                webPages = webPages,
                cards = placeCards.takeIf { withCards },
                pinakesServers = pinakes,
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
    fun aNamesRoundSavesTheWebPageAnswersItsReadsGave() =
        runTest {
            // The cards come through the web pages' checks in the app: their answers are written after the round.
            var saves = 0
            val pages =
                object : WebPagePlaces by NoWebPages {
                    override suspend fun save() {
                        saves++
                    }
                }
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            signedIn(bookmarks = listOf(ZURICH))
            controller(webPages = pages)
            runCurrent()

            assertEquals(listOf(ZURICH), asked)
            assertEquals(1, saves)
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
            store.placePoints[HENRICI] = GeoPoint(47.37, 8.54)
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            signedIn(bookmarks = listOf(ZURICH, HENRICI, SCHOBER))
            controller()
            runCurrent()
            assertEquals(
                setOf(ZURICH, SCHOBER),
                asked.toSet(),
                "Henrici has its name and point; Schober's card is asked although Pinakes does not know it",
            )
            assertEquals(2, asked.size)

            // The next refresh asks nothing again.
            signedIn(bookmarks = listOf(ZURICH, HENRICI, SCHOBER), refreshedAt = 600)
            runCurrent()
            assertEquals(2, asked.size, "asked once per start: $asked")
        }

    @Test
    fun aPlacePinakesKnowsNoNameForIsNotAskedAgainAfterARestartForAWeek() =
        runTest {
            // Schober is not in Pinakes; Zürich's card is no place (an article): both name nothing.
            cards = mapOf(ZURICH to card(ZURICH, "An article", point = null))
            signedIn(bookmarks = listOf(ZURICH, SCHOBER, HENRICI), tags = listOf(HENRICI))
            refused = setOf(HENRICI)
            val first = appRun()
            controller(run = first)
            runCurrent()
            assertEquals(setOf(ZURICH, SCHOBER, HENRICI), asked.toSet())
            assertEquals(mapOf(ZURICH to 1_000L, SCHOBER to 1_000L), store.nameless, "answered with no name; Henrici not answered")
            first.cancel()

            // A cold start a day later asks only the place no server answered for.
            refused = emptySet()
            clock = 1_000L + 1.days.inWholeMilliseconds
            asked.clear()
            val second = appRun()
            controller(run = second)
            runCurrent()
            assertEquals(listOf(HENRICI), asked)
            assertEquals(setOf(ZURICH, SCHOBER, HENRICI), store.nameless.keys)
            second.cancel()

            // A week after the answers, Pinakes is asked again: OSM may have named the place since.
            cards = mapOf(SCHOBER to card(SCHOBER, "Conditorei schober"))
            clock = 1_000L + 7.days.inWholeMilliseconds + 1
            asked.clear()
            val controller = controller()
            runCurrent()
            assertEquals(setOf(ZURICH, SCHOBER), asked.toSet())
            assertEquals("Conditorei schober", controller.own.value.names[SCHOBER])
            assertEquals(setOf(ZURICH, HENRICI), store.nameless.keys, "Zürich answered again; Henrici's answer a day younger")
        }

    @Test
    fun aPlaceAnsweredWithNoNameIsAskedAgainOnceTheUserChangedThePinakesList() =
        runTest {
            // Answered with no name before this start, by the list the user had then.
            store.nameless[ZURICH] = 900L
            signedIn(bookmarks = listOf(ZURICH, SCHOBER))
            val controller = controller()
            runCurrent()
            assertEquals(listOf(SCHOBER), asked, "Zürich was answered with no name before")
            assertEquals(setOf(ZURICH, SCHOBER), store.nameless.keys)

            pinakes.tryEmit(listOf("https://pinakes.example.org"))
            runCurrent()
            advanceTimeBy(PINAKES_SETTLES * 2)
            runCurrent()
            assertEquals(listOf(SCHOBER), asked, "the same list asks nothing again")
            assertEquals(0, accountRefreshes)

            // A Pinakes that knows both places comes first in the list.
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"), SCHOBER to card(SCHOBER, "Conditorei schober"))
            pinakes.tryEmit(listOf("https://better.example.org", "https://pinakes.example.org"))
            runCurrent()
            advanceTimeBy(PINAKES_SETTLES - 1.milliseconds)
            runCurrent()
            assertEquals(listOf(SCHOBER), asked, "not while the list may still be edited")
            advanceTimeBy(1.milliseconds)
            runCurrent()

            assertEquals(setOf(ZURICH, SCHOBER), asked.drop(1).toSet())
            assertEquals("Zürich", nameOf(controller, ZURICH))
            assertEquals("Conditorei schober", nameOf(controller, SCHOBER))
            assertEquals(emptyMap(), store.nameless, "the earlier list's answers are gone from the phone too")
            assertEquals(1, accountRefreshes, "the refresh asks about the bookmarked and tagged web pages again")
        }

    @Test
    fun editsOfThePinakesListInARowAskAgainOnce() =
        runTest {
            signedIn(bookmarks = listOf(ZURICH))
            controller()
            runCurrent()
            assertEquals(listOf(ZURICH), asked)

            pinakes.tryEmit(listOf("https://pinakes.example.org", "https://better.example.org"))
            runCurrent()
            advanceTimeBy(PINAKES_SETTLES / 2)
            pinakes.tryEmit(listOf("https://better.example.org", "https://pinakes.example.org"))
            runCurrent()
            advanceTimeBy(PINAKES_SETTLES * 2)
            runCurrent()

            assertEquals(listOf(ZURICH, ZURICH), asked)
            assertEquals(1, accountRefreshes)
        }

    @Test
    fun aRoundReadingWhenThePinakesListChangesKeepsNoAnswer() =
        runTest {
            holding = true
            signedIn(bookmarks = listOf(ZURICH))
            val controller = controller()
            runCurrent()
            assertEquals(listOf(ZURICH), asked)

            pinakes.tryEmit(listOf("https://better.example.org"))
            advanceTimeBy(PINAKES_SETTLES)
            runCurrent()
            assertEquals(listOf(ZURICH, ZURICH), asked, "asked again at once, not after the round reading")
            // The earlier list's read answers no name (were it still running).
            holds[0].complete(Unit)
            runCurrent()
            assertEquals(emptyMap(), store.nameless)

            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            holds[1].complete(Unit)
            runCurrent()
            assertEquals("Zürich", nameOf(controller, ZURICH))
            assertEquals(emptyMap(), store.nameless)
        }

    @Test
    fun aPinakesListChangedWhileSignedOutAsksNothing() =
        runTest {
            account.value = AccountState.SignedOut()
            controller()
            runCurrent()

            pinakes.tryEmit(listOf("https://better.example.org"))
            advanceTimeBy(PINAKES_SETTLES * 2)
            runCurrent()

            assertEquals(emptyList(), asked)
            assertEquals(0, accountRefreshes)
        }

    @Test
    fun aDiskThatCannotKeepTheAnswersStopsNeitherTheSignInNorTheRounds() =
        runTest {
            store.namelessFails = true
            // The reads wait until the messages are collected and the collections were read.
            gate = CompletableDeferred()
            val places = (1..NAME_READS_PER_ROUND + 10).map { "https://www.openstreetmap.org/node/$it" }
            cards = mapOf(places.last() to card(places.last(), "Café Henrici"))
            signedIn(bookmarks = places)
            val controller = controller()
            val messages = mutableListOf<WriteMessage>()
            backgroundScope.launch { controller.messages.collect { messages += it } }
            runCurrent()
            gate?.complete(Unit)
            runCurrent()

            assertEquals(places.toSet(), asked.toSet(), "the round after an unkept one runs")
            assertEquals(places.size, asked.size, "each asked once in this run")
            assertEquals("Café Henrici", controller.own.value.names[places.last()])
            assertEquals(true, controller.own.value.listsKnown, "the sign-in went on")
            assertEquals(emptyList(), messages, "nothing the user changed was lost")
        }

    @Test
    fun anAnswerTimedAfterNowIsAskedAgain() =
        runTest {
            // The clock was set back since the answer.
            store.nameless[SCHOBER] = 5_000L
            store.nameless[ZURICH] = 1_000L
            signedIn(bookmarks = listOf(ZURICH, SCHOBER))
            controller()
            runCurrent()

            assertEquals(listOf(SCHOBER), asked)
            assertEquals(mapOf(ZURICH to 1_000L, SCHOBER to 1_000L), store.nameless)
        }

    @Test
    fun aPlaceNoServerAnsweredForIsAskedAgainAtTheNextRefresh() =
        runTest {
            unreachable = true
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"), SCHOBER to card(SCHOBER, "Conditorei schober"))
            signedIn(bookmarks = listOf(ZURICH, SCHOBER))
            val controller = controller()
            runCurrent()
            // Two rounds (the account's, then its collections'), each asking each place once.
            assertEquals(listOf(SCHOBER, ZURICH, SCHOBER, ZURICH), asked, "nothing answered, so nothing counts as asked")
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
    fun aLinkTheServersRefuseDoesNotKeepThePlacesAfterItFromBeingNamed() =
        runTest {
            // One first in page order, so every round would start with it; six in all, each between
            // answered ones; more places than a round holds.
            val bad = listOf(0, 105, 110, 115, 120, 125).map { "https://www.openstreetmap.org/node/$it bad" }
            val places = (101..100 + NAME_READS_PER_ROUND + 10).map { "https://www.openstreetmap.org/node/$it" }
            refused = bad.toSet()
            cards = places.associateWith { card(it, "Place ${it.substringAfterLast('/')}") }
            signedIn(bookmarks = bad + places)
            val controller = controller()
            runCurrent()

            assertEquals(
                places.associateWith { "Place ${it.substringAfterLast('/')}" },
                controller.own.value.saved
                    .filter { it.place !in bad }
                    .associate { it.place to it.name },
            )
            assertEquals(places, asked.filter { it !in bad }.sorted(), "each answered place asked once")
            assertEquals(bad.toSet(), asked.filter { it in bad }.toSet())

            // The refused links are asked again, the named places not; three failing in a row stop the
            // round. The run's last round asked the first three (they failed longest ago; the collections
            // read came while the account's round ran, so it started no run of its own), so this one asks
            // the other three: those that failed longest ago come first.
            val before = asked.size
            signedIn(bookmarks = bad + places, refreshedAt = 600)
            runCurrent()
            assertEquals(bad.drop(3), asked.drop(before))
        }

    @Test
    fun aPlaceWhoseReadFailedOnceBehindThreeRefusedLinksIsAskedFirstNextTime() =
        runTest {
            val bad = (1..3).map { "https://www.openstreetmap.org/node/$it bad" }
            // After the refused links in page order (sorted by link).
            val once = "https://www.openstreetmap.org/node/4"
            val named = "https://www.openstreetmap.org/node/5"
            refused = bad.toSet()
            failOnce += once
            cards = listOf(once, named).associateWith { card(it, "Place ${it.substringAfterLast('/')}") }
            signedIn(bookmarks = bad + listOf(once, named))
            val controller = controller()
            runCurrent()
            // The account's round: the three refused links first in page order stop it. Its collections'
            // round asks the two not asked yet first (one read fails, one is named), then the refused
            // links, which stop it again.
            assertEquals(bad + listOf(once, named) + bad, asked)
            assertNull(nameOf(controller, once))

            // The next refresh asks first the place that failed longest ago, not the refused links
            // ahead of it in page order (which would stop this round, and every later one, before it).
            asked.clear()
            signedIn(bookmarks = bad + listOf(once, named), refreshedAt = 600)
            runCurrent()
            assertEquals(listOf(once) + bad, asked)
            assertEquals("Place 4", nameOf(controller, once))
        }

    @Test
    fun threeFailedReadsInARowStopTheRoundAndTheFailedAreAskedAfterTheOthersNextTime() =
        runTest {
            val places = (101..110).map { "https://www.openstreetmap.org/node/$it" }
            cards = places.associateWith { card(it, "Place ${it.substringAfterLast('/')}") }
            // Pinakes goes down after the first two answers.
            downAfter = 2
            signedIn(bookmarks = places)
            val controller = controller()
            runCurrent()
            // The account's round: two answered, three failed in a row, nothing more asked. Its
            // collections' round asks the places not asked yet first, and stops after three as well.
            assertEquals(places.take(8), asked)
            assertEquals(
                mapOf(places[0] to "Place 101", places[1] to "Place 102"),
                controller.own.value.saved
                    .filter { it.name != null }
                    .associate { it.place to it.name },
            )

            // Back up: the next refresh asks the places not asked yet first, then those that failed.
            downAfter = Int.MAX_VALUE
            asked.clear()
            signedIn(bookmarks = places, refreshedAt = 600)
            runCurrent()
            assertEquals(places.drop(8) + places.subList(2, 8), asked)
            assertTrue(
                controller.own.value.saved
                    .all { it.name != null },
            )
        }

    @Test
    fun readsThatWaitForTheNetworkCostAtMostThreeWhilePinakesIsDown() =
        runTest {
            val places = (101..110).map { "https://www.openstreetmap.org/node/$it" }
            unreachable = true
            holding = true
            signedIn(bookmarks = places)
            controller()
            runCurrent()
            assertEquals(places.take(3), asked, "three at once")

            // Each failure frees a slot, but no read was answered yet: no other read starts.
            repeat(3) {
                holds[it].complete(Unit)
                runCurrent()
                assertEquals(3, asked.size, "after ${it + 1} failed: $asked")
            }
        }

    @Test
    fun aRoundThatStoppedStartsNoReadWhenOneStillRunningIsAnswered() =
        runTest {
            val places = (101..110).map { "https://www.openstreetmap.org/node/$it" }
            cards = places.associateWith { card(it, "Place ${it.substringAfterLast('/')}") }
            refused = places.subList(1, 4).toSet()
            holding = true
            signedIn(bookmarks = places)
            val controller = controller()
            runCurrent()
            assertEquals(places.take(3), asked)

            // 101 answered, then 102, 103 and 104 fail in a row while 105 and 106 run.
            repeat(4) {
                holds[it].complete(Unit)
                runCurrent()
            }
            assertEquals(places.take(6), asked)
            // 105 is answered after the stop: still no read starts.
            holds[4].complete(Unit)
            holds[5].complete(Unit)
            runCurrent()
            assertEquals(places.take(6), asked)
            assertEquals(
                setOf("Place 101", "Place 105", "Place 106"),
                controller.own.value.saved
                    .mapNotNull { it.name }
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
            // And its point, for the collection's GPX file.
            assertEquals(GeoPoint(47.37, 8.54), store.placePoints[SCHOBER])
            assertEquals(GeoPoint(47.37, 8.54), controller.own.value.points[SCHOBER])
        }

    @Test
    fun aNamedCollectionItemOrBookmarkWithoutAPointIsReadForItsPoint() =
        runTest {
            // Named on this phone before collection items kept points; Henrici has its point already.
            store.names[SCHOBER] = "Schober"
            store.names[ZURICH] = "Zürich"
            store.names[HENRICI] = "Café Henrici"
            store.placePoints[HENRICI] = GeoPoint(47.0, 8.0)
            cards = mapOf(SCHOBER to card(SCHOBER, "Conditorei schober"), ZURICH to card(ZURICH, "City of Zürich", ZURICH_POINT))
            val list = OwnList("pubky://$ME/pub/social/v1/posts/L1", Kept.Public, "Cafés", listOf(SCHOBER, HENRICI))
            writes.scans = mapOf(true to ListScan(emptyList(), emptyList()), false to ListScan(listOf(list), emptyList()))
            signedIn(bookmarks = listOf(ZURICH), tags = listOf(HENRICI))
            val controller = controller()
            runCurrent()

            assertEquals(setOf(ZURICH, SCHOBER), asked.toSet(), "Henrici has its name and point")
            assertEquals(2, asked.size)
            val own = controller.own.value
            assertEquals(GeoPoint(47.37, 8.54), own.points[SCHOBER], "for the collection's GPX file")
            assertEquals(ZURICH_POINT, own.saved.single().point, "the bookmark's badge on the map")
            assertEquals(mapOf(SCHOBER to "Schober", ZURICH to "Zürich", HENRICI to "Café Henrici"), store.names, "the names kept stay")
            assertEquals(emptyMap(), store.nameless, "answered with what they were read for")

            // Known now: the next start asks nothing.
            asked.clear()
            controller()
            runCurrent()
            assertEquals(emptyList(), asked)
        }

    @Test
    fun aNamedPlaceAnsweredWithNoPointIsNotAskedAgainAfterARestartForAWeek() =
        runTest {
            store.names[ZURICH] = "Zürich"
            store.names[SCHOBER] = "Schober"
            // Zürich's card is a place with a name but no point; Schober is only tagged, so its point is not wanted.
            cards = mapOf(ZURICH to card(ZURICH, "Zürich", point = null, type = "Place"))
            signedIn(bookmarks = listOf(ZURICH), tags = listOf(SCHOBER))
            val first = appRun()
            controller(run = first)
            runCurrent()
            assertEquals(listOf(ZURICH), asked)
            assertEquals(mapOf(ZURICH to 1_000L), store.nameless, "answered without the point it was read for")
            first.cancel()

            clock = 1_000L + 1.days.inWholeMilliseconds
            asked.clear()
            val second = appRun()
            controller(run = second)
            runCurrent()
            assertEquals(emptyList(), asked, "not asked again within the week")
            second.cancel()

            cards = mapOf(ZURICH to card(ZURICH, "Zürich", ZURICH_POINT))
            clock = 1_000L + 7.days.inWholeMilliseconds + 1
            asked.clear()
            val controller = controller()
            runCurrent()
            assertEquals(listOf(ZURICH), asked, "asked again after the week: OSM may have it now")
            assertEquals(
                ZURICH_POINT,
                controller.own.value.saved
                    .single()
                    .point,
            )
        }

    @Test
    fun aCollectionsReadWhileARoundFindsPinakesDownAsksNothingMoreUntilTheNextRefresh() =
        runTest {
            // The account's round asks only Zürich, which no server answers for: the round finds
            // Pinakes down. Its collections, read while it runs, bring Schober.
            refused = setOf(ZURICH)
            holding = true
            cards = mapOf(SCHOBER to card(SCHOBER, "Conditorei schober"))
            val list = OwnList("pubky://$ME/pub/social/v1/posts/L1", Kept.Public, "Cafés", listOf(SCHOBER))
            writes.scans = mapOf(true to ListScan(emptyList(), emptyList()), false to ListScan(listOf(list), emptyList()))
            signedIn(bookmarks = listOf(ZURICH))
            val controller = controller()
            runCurrent()
            assertEquals(listOf(ZURICH), asked)
            assertEquals(
                listOf(SCHOBER),
                controller.own.value.lists
                    .flatMap { it.items },
                "the collections were read while the round ran",
            )

            // The collections read started no round of its own; a round with none answered counts as
            // Pinakes down (here for one refused link), so none starts after it either: were Pinakes down,
            // another round would cost up to three more reads that fail.
            holding = false
            holds.single().complete(Unit)
            runCurrent()
            assertEquals(listOf(ZURICH), asked)
            assertNull(controller.own.value.names[SCHOBER])

            // The next refresh asks Schober first (it was not asked yet), then Zürich, refused again; one
            // was answered, so the round after asks Zürich alone, finds Pinakes down and stops.
            signedIn(bookmarks = listOf(ZURICH), refreshedAt = 600)
            runCurrent()
            assertEquals(listOf(ZURICH, SCHOBER, ZURICH, ZURICH), asked)
            assertEquals("Conditorei schober", controller.own.value.names[SCHOBER])
        }

    @Test
    fun aCollectionsReadWhileARoundRunsIsAskedByTheRoundAfterIt() =
        runTest {
            holding = true
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"), SCHOBER to card(SCHOBER, "Conditorei schober"))
            val list = OwnList("pubky://$ME/pub/social/v1/posts/L1", Kept.Public, "Cafés", listOf(SCHOBER))
            writes.scans = mapOf(true to ListScan(emptyList(), emptyList()), false to ListScan(listOf(list), emptyList()))
            signedIn(bookmarks = listOf(ZURICH))
            val controller = controller()
            runCurrent()
            // A refresh of the same account while the round runs starts no round of its own either.
            signedIn(bookmarks = listOf(ZURICH), refreshedAt = 600)
            runCurrent()
            assertEquals(listOf(ZURICH), asked, "the collections were read and the account refreshed while the round ran")
            assertEquals(
                listOf(SCHOBER),
                controller.own.value.lists
                    .flatMap { it.items },
                "the collections were read while the round ran",
            )

            holding = false
            holds.single().complete(Unit)
            runCurrent()
            // Zürich was answered: the next round asks what the collections brought.
            assertEquals(listOf(ZURICH, SCHOBER), asked)
            assertEquals("Conditorei schober", controller.own.value.names[SCHOBER])
        }

    @Test
    fun aSignOutWhileTheCardsAreReadKeepsNoName() =
        runTest {
            gate = CompletableDeferred()
            cards = mapOf(ZURICH to card(ZURICH, "Zürich"))
            signedIn(bookmarks = listOf(ZURICH, SCHOBER))
            val controller = controller()
            runCurrent()
            assertEquals(setOf(ZURICH, SCHOBER), asked.toSet())

            account.value = AccountState.SignedOut()
            runCurrent()
            gate?.complete(Unit)
            runCurrent()

            assertEquals(emptyMap(), store.names)
            assertEquals(emptyMap(), store.nameless, "Schober's answer is about the account signed out")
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
    fun placesToReadAreTheHomeserversInPageOrder() {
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
        assertEquals(listOf(ZURICH, SCHOBER, "https://kunsthaus.ch/"), placesToRead(own))
        val named = own.copy(names = mapOf(ZURICH to "Zürich", SCHOBER to "Schober", "https://kunsthaus.ch/" to "Kunsthaus"))
        assertEquals(
            listOf(ZURICH, SCHOBER, "https://kunsthaus.ch/"),
            placesToRead(named),
            "named, but the bookmark and the collection's items have no point",
        )
        val placed =
            named.copy(
                saved = listOf(SavedEntry(ZURICH, Kept.Private, "Zürich", point = ZURICH_POINT), SavedEntry(HENRICI, Kept.Phone, null)),
                points = mapOf(SCHOBER to GeoPoint(47.37, 8.54)),
            )
        assertEquals(listOf("https://kunsthaus.ch/"), placesToRead(placed), "Zürich and Schober are placed")
        val tagged = placed.copy(tags = placed.tags + OwnTag(HENRICI, "cake"), names = placed.names + (HENRICI to "Café Henrici"))
        assertEquals(listOf("https://kunsthaus.ch/"), placesToRead(tagged), "a named tag's point is not wanted")
        assertEquals(emptyList(), placesToRead(tagged.copy(points = placed.points + ("https://kunsthaus.ch/" to ZURICH_POINT))))
        assertEquals(emptyList(), placesToRead(own.copy(viewer = null)), "signed out")

        val withPost =
            own.copy(
                posts = listOf(OwnPost("https://kunsthaus.ch/", "Nice building", at = 10L, uri = "pubky://$ME/pub/social/v1/posts/P1")),
                saved = emptyList(),
                tags = emptyList(),
                lists = emptyList(),
            )
        assertEquals(listOf("https://kunsthaus.ch/"), placesToRead(withPost))

        val withMapsTypedPost =
            own.copy(
                typedPosts =
                    listOf(
                        OwnTypedPost("https://kunsthaus.ch/", TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = 10L, uri = "t1"),
                    ),
                saved = emptyList(),
                tags = emptyList(),
                lists = emptyList(),
            )
        assertEquals(listOf("https://kunsthaus.ch/"), placesToRead(withMapsTypedPost))
        assertEquals(
            listOf("https://kunsthaus.ch/", SCHOBER),
            placesToRead(withMapsTypedPost, extraPlaces = listOf(SCHOBER)),
        )
    }

    @Test
    fun watchTypedPlacesNamesIndexedPlacesOnlineAndWhenOpened() =
        runTest {
            cards = mapOf(SCHOBER to card(SCHOBER, "Conditorei Schober"))
            signedIn()
            val c = controller()
            runCurrent()
            assertEquals(emptyList(), asked)

            // Supplied from TypedPostIndex: read online via Pinakes and stored in own.names.
            c.watchTypedPlaces(listOf(SCHOBER))
            runCurrent()
            assertEquals(listOf(SCHOBER), asked)
            assertEquals("Conditorei Schober", c.own.value.names[SCHOBER])

            // When Pinakes had no card for another indexed place, opening its page remembers its name.
            c.watchTypedPlaces(listOf(SCHOBER, HENRICI))
            runCurrent()
            c.remember(WriteTarget(HENRICI, "Café Henrici"), setOf(HENRICI))
            runCurrent()
            assertEquals("Café Henrici", c.own.value.names[HENRICI])
        }

    private fun nameOf(
        controller: WriteController,
        place: String,
    ) = controller.own.value.saved
        .single { it.place == place }
        .name

    private fun card(
        uri: String,
        name: String?,
        point: GeoPoint? = GeoPoint(47.37, 8.54),
        type: String? = null,
    ) = PlaceCardInfo(
        id = uri.hashCode().toString(),
        uri = uri,
        name = name,
        type = type,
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
