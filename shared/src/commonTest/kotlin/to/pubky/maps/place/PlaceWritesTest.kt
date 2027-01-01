package to.pubky.maps.place

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.droppedPin
import to.pubky.maps.osm.LocalCreatedOsmPlace
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.write.FakePubkyWrites
import to.pubky.maps.write.MemoryOutboxFiles
import to.pubky.maps.write.MemoryPhoneStore
import to.pubky.maps.write.MemoryWriteStore
import to.pubky.maps.write.NoWebPages
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteIntent
import to.pubky.maps.write.WriteTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ME = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
private const val OSM_URI = "https://www.openstreetmap.org/node/270803095"
private const val ALIAS_URI = "https://example.org/place/schober"
private val SCHOBER_POINT = GeoPoint(47.37159, 8.54531)

@OptIn(ExperimentalCoroutinesApi::class)
class PlaceWritesTest {
    private val pubkyWrites = FakePubkyWrites()
    private val store = MemoryWriteStore()
    private val phone = MemoryPhoneStore()
    private val files = MemoryOutboxFiles()
    private val account = MutableStateFlow<AccountState>(AccountState.SignedOut())
    private var settings = AppSettings()

    private fun signedIn(
        connection: Connection = Connection.Online,
        bookmarks: List<CachedBookmark> = emptyList(),
        tags: List<CachedTag> = emptyList(),
    ) {
        account.value =
            AccountState.SignedIn(
                AccountUser(ME, "Ada"),
                CachedAccount(ME, "Ada", 500, tags, bookmarks),
                connection,
            )
    }

    private fun TestScope.controller(): WriteController =
        WriteController(
            writes = { pubkyWrites },
            store = store,
            phone = phone,
            files = files,
            account = account,
            updateAccount = { change ->
                (account.value as? AccountState.SignedIn)?.let { account.value = it.copy(cached = change(it.cached)) }
            },
            refreshAccount = {},
            settings = { settings },
            scope = backgroundScope,
            io = StandardTestDispatcher(testScheduler),
            now = { 1_000L },
            webPages = NoWebPages,
        )

    @Test
    fun writeTargetResolvesBareHouseNumberAndKeepsNamedPoiNumber() {
        val bareCardWithFacts =
            PlacePageState(
                place = PlaceRef(OSM_URI, "22", SCHOBER_POINT, OsmId(OsmType.Node, 270803095), PlaceSource.Map),
                card =
                    testCard(
                        name = "22",
                        category = "place/house",
                        facts = mapOf("addr:street" to "Gotthardstrasse", "addr:housenumber" to "22"),
                    ),
                loading = emptySet(),
            )
        assertEquals("Gotthardstrasse 22", bareCardWithFacts.writeTarget.name)

        val bareRefWithAddress =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = OSM_URI,
                        name = "22",
                        point = SCHOBER_POINT,
                        osm = OsmId(OsmType.Node, 270803095),
                        source = PlaceSource.Photon,
                        address = "Seestrasse 22, 8002 Zürich",
                        category = "House",
                    ),
                loading = emptySet(),
            )
        assertEquals("Seestrasse 22", bareRefWithAddress.writeTarget.name)

        val restaurant22 =
            PlacePageState(
                place = PlaceRef(OSM_URI, "22", SCHOBER_POINT, OsmId(OsmType.Node, 270803095), PlaceSource.Map),
                card =
                    testCard(
                        name = "22",
                        category = "amenity/restaurant",
                        address = "Dorfstrasse 22, 8001 Zürich",
                        facts = mapOf("amenity" to "restaurant", "addr:street" to "Dorfstrasse", "addr:housenumber" to "22"),
                    ),
                loading = emptySet(),
            )
        assertEquals("22", restaurant22.writeTarget.name)

        val bareCardWithQueryTitle =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = OSM_URI,
                        name = null,
                        point = SCHOBER_POINT,
                        osm = OsmId(OsmType.Node, 270803095),
                        source = PlaceSource.LinkText,
                        query = "Bahnhofstrasse 22",
                        pointIsView = true,
                    ),
                card = testCard(name = "22", category = "place/house", facts = mapOf("addr:housenumber" to "22")),
                loading = emptySet(),
            )
        assertEquals("Bahnhofstrasse 22", bareCardWithQueryTitle.writeTarget.name)
        assertEquals(SCHOBER_POINT, bareCardWithQueryTitle.writeTarget.point)

        val viewOnlyWithoutCard =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://maps.google.com/?ll=47.37,8.54",
                        name = "Zürich",
                        point = SCHOBER_POINT,
                        osm = null,
                        source = PlaceSource.LinkText,
                        pointIsView = true,
                    ),
                loading = emptySet(),
            )
        assertNull(viewOnlyWithoutCard.writeTarget.point)
    }

    @Test
    fun writeTargetUsesCreatedOsmPlaceNameWhenNamedAndKeepsUnnamedNull() {
        val pinUri = "geo:47.37159,8.54531"
        val pin = PlaceRef(pinUri, null, SCHOBER_POINT, null, PlaceSource.Coordinates)
        val namedCreated =
            PlacePageState(
                place = pin,
                loading = emptySet(),
                localCreatedOsmPlace =
                    LocalCreatedOsmPlace(
                        id = "created-1",
                        point = SCHOBER_POINT,
                        osm = OsmId(OsmType.Node, -1),
                        tags = mapOf("amenity" to "cafe", "name" to "Café Aurora"),
                        sent = false,
                        createdAt = 1_000L,
                    ),
            )
        assertEquals("Café Aurora", namedCreated.writeTarget.name)
        assertTrue(namedCreated.writeTarget.pointPage)

        val unnamedCreated =
            PlacePageState(
                place = pin,
                loading = emptySet(),
                localCreatedOsmPlace =
                    LocalCreatedOsmPlace(
                        id = "created-2",
                        point = SCHOBER_POINT,
                        osm = OsmId(OsmType.Node, -2),
                        tags = mapOf("amenity" to "bench"),
                        sent = false,
                        createdAt = 1_000L,
                    ),
            )
        assertNull(unnamedCreated.writeTarget.name, "unnamed created place must not store its category as a place name")
        assertEquals("Bench", unnamedCreated.writeTarget.summary)

        val editedCreated =
            namedCreated.copy(
                localOsmEdit =
                    LocalOsmEdit(
                        osm = OsmId(OsmType.Node, -1),
                        patch = OsmEditPatch(setTags = mapOf("name" to "Café Aurora Neu")),
                        sent = false,
                        editedAt = 2_000L,
                    ),
            )
        assertEquals("Café Aurora Neu", editedCreated.writeTarget.name)
        assertEquals("Café Aurora Neu", editedCreated.title)

        val savedPin = PlaceRef(pinUri, "Home", SCHOBER_POINT, null, PlaceSource.Coordinates)
        val savedPinWithUnnamedCreated = unnamedCreated.copy(place = savedPin)
        assertEquals("Home", savedPinWithUnnamedCreated.writeTarget.name)
        assertEquals("Home", savedPinWithUnnamedCreated.title)

        val savedPinWithNamedCreated = namedCreated.copy(place = savedPin)
        assertEquals("Café Aurora", savedPinWithNamedCreated.writeTarget.name)
        assertEquals("Café Aurora", savedPinWithNamedCreated.title)

        val barePin = PlacePageState(place = pin, loading = emptySet())
        assertNull(barePin.writeTarget.name)
        assertTrue(barePin.writeTarget.pointPage)

        val unnamedMapPlace =
            PlacePageState(
                place = PlaceRef(OSM_URI, null, SCHOBER_POINT, OsmId(OsmType.Node, 270803095), PlaceSource.Map),
                loading = emptySet(),
            )
        assertNull(unnamedMapPlace.writeTarget.name)
        assertFalse(unnamedMapPlace.writeTarget.pointPage)
    }

    @Test
    fun writeTargetCarriesLoadingSummaryPartialFlagAndDepartureCategory() {
        val stopRef =
            PlaceRef(
                uri = OSM_URI,
                name = "Dam",
                point = SCHOBER_POINT,
                osm = OsmId(OsmType.Node, 270803095),
                source = PlaceSource.Map,
                address = "Dam, Amsterdam",
                category = "Bus stop",
            )
        val loadingCard = PlacePageState(place = stopRef, loading = setOf(PlacePart.Card))
        assertNull(loadingCard.writeTarget.summary)
        assertFalse(loadingCard.writeTarget.summaryPartial)

        val offlineNoAddress =
            PlacePageState(
                place = stopRef.copy(address = null, locality = "Centrum, Amsterdam"),
                loading = emptySet(),
                failed = setOf(PlacePart.Card),
            )
        val partialTarget = offlineNoAddress.writeTarget
        assertEquals("Bus stop · Centrum, Amsterdam", partialTarget.summary)
        assertTrue(partialTarget.summaryPartial)

        val tramDepartures =
            DeparturesState(
                stop = TransitStop("Dam", SCHOBER_POINT, StopKind.Bus),
                board =
                    StopBoard(
                        stop = "Dam",
                        departures =
                            listOf(
                                Departure(line = "17", to = "Centraal", planned = 1_000L, mode = TransitLegMode.Tram),
                            ),
                    ),
            )
        val loadedStop = PlacePageState(place = stopRef, loading = emptySet())
        assertEquals("Tram stop · Dam, Amsterdam", loadedStop.writeTarget(tramDepartures).summary)
        assertFalse(loadedStop.writeTarget(tramDepartures).summaryPartial)
    }

    @Test
    fun placeWriteActionsSaveAndUnsaveAcrossNormalizedAliasLinks() =
        runTest {
            signedIn()
            val writes = controller()
            runCurrent()

            val page =
                PlacePageState(
                    place = PlaceRef(ALIAS_URI, "Conditorei Schober", SCHOBER_POINT, OsmId(OsmType.Node, 270803095), PlaceSource.LinkText),
                    card = testCard(uri = OSM_URI, name = "Conditorei Schober", category = "amenity/cafe"),
                    loading = emptySet(),
                )
            val writesOpened = mutableListOf<Pair<WriteTarget, WriteIntent>>()

            val actionsBeforeSave =
                placeWriteActions(
                    page = page,
                    own = writes.own.value,
                    writes = writes,
                    onWrite = { target, intent -> writesOpened += target to intent },
                )
            assertFalse(actionsBeforeSave.own.isSaved)
            actionsBeforeSave.onToggleSave()
            runCurrent()

            assertEquals(1, pubkyWrites.calls.count { it == "save($ALIAS_URI)" })
            assertTrue(
                writes.own.value.saved
                    .any { it.place == ALIAS_URI },
            )

            // Once saved under the alias link, opening via the canonical OSM link still sees isSaved and unsaves by all links.
            val canonicalPage =
                PlacePageState(
                    place = PlaceRef(OSM_URI, "Conditorei Schober", SCHOBER_POINT, OsmId(OsmType.Node, 270803095), PlaceSource.Map),
                    card = testCard(uri = OSM_URI, name = "Conditorei Schober", category = "amenity/cafe", refs = listOf(ALIAS_URI)),
                    loading = emptySet(),
                )
            val actionsWhileSaved =
                placeWriteActions(
                    page = canonicalPage,
                    own = writes.own.value,
                    writes = writes,
                    onWrite = { target, intent -> writesOpened += target to intent },
                )
            assertTrue(actionsWhileSaved.own.isSaved)
            actionsWhileSaved.onToggleSave()
            runCurrent()

            assertEquals(1, pubkyWrites.calls.count { it == "unsave($ALIAS_URI)" })
            assertTrue(
                writes.own.value.saved
                    .isEmpty(),
            )
            assertTrue(writesOpened.isEmpty())
        }

    @Test
    fun placeWriteActionsTagToggleUsesOwnLabelsWhenKnownAndFallsBackToPageMineTagsWhenNull() =
        runTest {
            signedIn()
            val writes = controller()
            runCurrent()

            // When signed in with own.labels known (empty set), a stale page tag with mine=true still calls tag(), not untag().
            val pageWithStaleMine =
                PlacePageState(
                    place = PlaceRef(OSM_URI, "Conditorei Schober", SCHOBER_POINT, OsmId(OsmType.Node, 270803095), PlaceSource.Map),
                    social =
                        PlaceSocial(
                            tags = listOf(PlaceTag("coffee", count = 1, taggers = listOf(ME), mine = true)),
                            resourceIds = emptyList(),
                            replyCount = 0,
                            embedCount = 0,
                        ),
                    loading = emptySet(),
                )
            val signedInActions =
                placeWriteActions(
                    page = pageWithStaleMine,
                    own = writes.own.value,
                    writes = writes,
                    onWrite = { _, _ -> },
                )
            signedInActions.onToggleTag("coffee")
            runCurrent()
            assertEquals(listOf("tag($OSM_URI, coffee)"), pubkyWrites.calls.filter { it.startsWith("tag(") || it.startsWith("untag(") })

            // When ownPlace.labels is null (not yet loaded in OwnData), mine=true on PlaceTag triggers untag().
            val unloadedOwn = OwnData(viewer = ME)
            val actionsWithNullLabels =
                placeWriteActions(
                    page = pageWithStaleMine,
                    own = unloadedOwn,
                    writes = writes,
                    onWrite = { _, _ -> },
                )
            assertNull(actionsWithNullLabels.own.labels)
            actionsWithNullLabels.onToggleTag("coffee")
            runCurrent()
            assertEquals(
                listOf("tag($OSM_URI, coffee)", "untag($OSM_URI, coffee)"),
                pubkyWrites.calls.filter { it.startsWith("tag(") || it.startsWith("untag(") },
            )
        }

    @Test
    fun aPinShowsTheUsersStaysOnItsRoundedPointAndNothingElseOfIt() =
        runTest {
            val writes = controller()
            runCurrent()
            val pin = PlacePageState(place = droppedPin(13.75633, 100.50177), loading = emptySet())
            val rounded = "geo:13.756,100.502"
            val stay = OwnPost(rounded, "Slept here · 2026-12-30\nQuiet", 3L, "pubky://$ME/pub/pubky.app/posts/3")
            val roundedPhotoStay = OwnPost(rounded, "Slept here · 2026-12-29", 2L, null, photoFiles = listOf("/outbox/1.jpg"))
            val onPin = OwnPost(pin.place.uri, "Shade until noon", 1L, "pubky://$ME/pub/pubky.app/posts/1")
            val roundedNote = OwnPost(rounded, "Someone else's view", 4L, "pubky://$ME/pub/pubky.app/posts/4")
            val own = OwnData(viewer = ME, posts = listOf(stay, roundedPhotoStay, onPin, roundedNote))

            val actions = placeWriteActions(page = pin, own = own, writes = writes, onWrite = { _, _ -> }, onOpenSleptHere = {})
            assertEquals(listOf(stay, onPin), actions.own.posts)
            assertEquals(listOf(roundedPhotoStay), actions.own.photos)
            assertNotNull(actions.onSleptHere)

            // A pin already on a rounded point lists each stay once.
            val roundPin = PlacePageState(place = droppedPin(13.756, 100.502), loading = emptySet())
            assertEquals(
                listOf(stay),
                placeWriteActions(page = roundPin, own = OwnData(viewer = ME, posts = listOf(stay)), writes = writes, onWrite = {
                    _,
                    _,
                    ->
                }).own.posts,
            )

            // A place of a map keeps only what is written on its own links.
            val site =
                PlacePageState(
                    place = PlaceRef(OSM_URI, "Site", GeoPoint(13.75633, 100.50177), OsmId(OsmType.Node, 1), PlaceSource.Map),
                    loading = emptySet(),
                )
            assertTrue(placeWriteActions(page = site, own = own, writes = writes, onWrite = { _, _ -> }).own.posts.isEmpty())
        }

    @Test
    fun aPointSomeonePutOnPubkyOffersSleptHereOnItsOwnLink() =
        runTest {
            val writes = controller()
            runCurrent()
            // Someone's stay spot outside Nairobi, opened from the map's Pubky places.
            val spot =
                PlacePageState(
                    place = PlaceRef("geo:-1.292,36.822", "-1.292, 36.822", GeoPoint(-1.292, 36.822), null, PlaceSource.Pinakes),
                    loading = emptySet(),
                )
            val actions =
                placeWriteActions(page = spot, own = OwnData(viewer = ME), writes = writes, onWrite = {
                    _,
                    _,
                    ->
                }, onOpenSleptHere = {})
            assertNotNull(actions.onSleptHere)
            // Not the user's own point: the stay goes on the spot's link, with no Spot choice to round it.
            val target = spot.writeTarget()
            assertEquals("geo:-1.292,36.822", target.uri)
            assertFalse(target.pointPage)
            // Another app's link to a café names it: no stay row for everyone there.
            val cafe = spot.copy(place = spot.place.copy(uri = "geo:51.5074,-0.1278?q=Caf%C3%A9", source = PlaceSource.LinkText))
            assertNull(
                placeWriteActions(page = cafe, own = OwnData(viewer = ME), writes = writes, onWrite = {
                    _,
                    _,
                    ->
                }, onOpenSleptHere = {}).onSleptHere,
            )
        }

    @Test
    fun placeWriteActionsRouteWritesAndSignInGates() =
        runTest {
            settings =
                AppSettings(
                    storageChoices = mapOf(DataKind.SavedPlaces to StorageChoice.HomeserverPrivate, DataKind.Tags to StorageChoice.Public),
                )
            val writes = controller()
            runCurrent()

            val page =
                PlacePageState(
                    place = PlaceRef(OSM_URI, "Conditorei Schober", SCHOBER_POINT, OsmId(OsmType.Node, 270803095), PlaceSource.Map),
                    loading = emptySet(),
                )
            var composerOpens = 0
            val writeCalls = mutableListOf<Pair<WriteTarget, WriteIntent>>()

            val signedOutActions =
                placeWriteActions(
                    page = page,
                    own = writes.own.value,
                    writes = writes,
                    onWrite = { target, intent -> writeCalls += target to intent },
                    typedPosts = false,
                    onOpenComposer = { composerOpens++ },
                    onOpenSleptHere = { composerOpens++ },
                )
            assertTrue(signedOutActions.signInToTag)
            assertNull(signedOutActions.onTypedPost)

            signedOutActions.onToggleTag("cozy")
            runCurrent()
            val pendingSignIn = writes.signInFirst.value
            assertNotNull(pendingSignIn)
            assertEquals(WriteIntent.Tag, pendingSignIn.intent)
            assertEquals("cozy", pendingSignIn.tagLabel)
            assertEquals(0, composerOpens)
            assertTrue(writeCalls.isEmpty())

            signedOutActions.onPost()
            assertEquals(WriteIntent.Post, writes.signInFirst.value?.intent)
            signedOutActions.onPhoto()
            assertEquals(WriteIntent.Photo, writes.signInFirst.value?.intent)
            signedOutActions.onAddToList()
            assertEquals(WriteIntent.AddToList, writes.signInFirst.value?.intent)
            val stayPage = page.copy(place = page.place.copy(facts = mapOf("amenity" to "parking")))
            val staySignedOut =
                placeWriteActions(
                    page = stayPage,
                    own = writes.own.value,
                    writes = writes,
                    onWrite = { target, intent -> writeCalls += target to intent },
                    typedPosts = false,
                    onOpenComposer = { composerOpens++ },
                    onOpenSleptHere = { composerOpens++ },
                )
            staySignedOut.onSleptHere?.invoke()
            assertEquals(WriteIntent.SleptHere, writes.signInFirst.value?.intent)

            // Signed in: composer, AddToList, and optional TypedPost open directly, and status flags propagate.
            signedIn(connection = Connection.Offline)
            runCurrent()
            val signedInOwn =
                writes.own.value.copy(
                    offline = true,
                    busy = true,
                    deletedPosts = setOf("pubky://deleted/1"),
                )
            val signedInActions =
                placeWriteActions(
                    page = page,
                    own = signedInOwn,
                    writes = writes,
                    onWrite = { target, intent -> writeCalls += target to intent },
                    typedPosts = true,
                    onOpenComposer = { composerOpens++ },
                )
            assertFalse(signedInActions.signInToTag)
            assertTrue(signedInActions.waiting)
            assertTrue(signedInActions.busy)
            assertEquals(setOf("pubky://deleted/1"), signedInActions.ownPostsDeleted)

            signedInActions.onPost()
            signedInActions.onPhoto()
            signedInActions.onAddToList()
            signedInActions.onTypedPost?.invoke()

            assertEquals(2, composerOpens)
            assertEquals(
                listOf(page.writeTarget to WriteIntent.AddToList, page.writeTarget to WriteIntent.TypedPost),
                writeCalls,
            )
        }

    private fun testCard(
        uri: String = OSM_URI,
        name: String? = null,
        category: String? = null,
        address: String? = null,
        refs: List<String> = emptyList(),
        facts: Map<String, String> = emptyMap(),
    ) = PlaceCardInfo(
        id = "1",
        uri = uri,
        name = name,
        type = null,
        category = category,
        address = address,
        lat = SCHOBER_POINT.lat,
        lon = SCHOBER_POINT.lon,
        description = null,
        image = null,
        credits = emptyList(),
        attribution = null,
        alsoOn = emptyList(),
        refs = refs,
        collections = 0,
        facts = facts,
    )
}
