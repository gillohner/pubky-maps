@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.android

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import to.pubky.maps.account.SecretStore
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.config.registerBundledAssets
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.droppedPin
import to.pubky.maps.osm.LocalCreatedOsmPlace
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.NotesWaiting
import to.pubky.maps.osm.NotesWaitingScreen
import to.pubky.maps.osm.OsmAccountController
import to.pubky.maps.osm.OsmAccountUi
import to.pubky.maps.osm.OsmAddPlaceRoute
import to.pubky.maps.osm.OsmAuthClient
import to.pubky.maps.osm.OsmCreateTarget
import to.pubky.maps.osm.OsmEditAnswer
import to.pubky.maps.osm.OsmEditBatchItem
import to.pubky.maps.osm.OsmEditController
import to.pubky.maps.osm.OsmEditFetchResult
import to.pubky.maps.osm.OsmEditOutbox
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmEdits
import to.pubky.maps.osm.OsmEditsWaiting
import to.pubky.maps.osm.OsmNearbyFetchResult
import to.pubky.maps.osm.OsmNearbyPlace
import to.pubky.maps.osm.OsmTokenResult
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.osm.OsmUserResult
import to.pubky.maps.osm.StoredOsmConflict
import to.pubky.maps.osm.WaitingOsmEdit
import to.pubky.maps.osm.WaitingOsmEditStatus
import to.pubky.maps.osm.yesNoChipTag
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.CategoryPresets
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.ui.PubkyMapsTheme
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
class OsmAddPlacePageTest {
    @get:Rule
    val compose = createComposeRule()

    private val pin = GeoPoint(47.3722, 8.5446)
    private val mapper = OsmUser(id = 42, displayName = "mapper42")
    private val controllerScopes = mutableListOf<CoroutineScope>()

    @After
    fun cancelControllerScopes() {
        controllerScopes.forEach { it.cancel() }
        controllerScopes.clear()
    }

    private fun controllerScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { controllerScopes += it }

    private fun newEditController(
        edits: OsmEdits,
        outbox: OsmEditOutbox = MemoryEditOutbox(),
    ): OsmEditController =
        OsmEditController(edits, controllerScope(), outbox = outbox, io = Dispatchers.Main).also {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

    private fun nameField() = compose.onNode(hasSetTextAction() and hasText("Name", substring = true))

    private class FakeEdits(
        var nearbyResult: OsmNearbyFetchResult,
        var submitAnswer: OsmEditAnswer,
    ) : OsmEdits {
        val submitted = mutableListOf<OsmEditBatchItem>()

        override suspend fun fetch(osm: OsmId): OsmEditFetchResult = OsmEditFetchResult.Unreachable

        override suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult = nearbyResult

        override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
            submitted += items
            return items.associate { it.id to submitAnswer }
        }
    }

    private class MemoryEditOutbox : OsmEditOutbox {
        val edits = mutableListOf<WaitingOsmEdit>()
        val locals = mutableMapOf<OsmId, LocalOsmEdit>()
        val created = mutableListOf<LocalCreatedOsmPlace>()

        override fun waiting(): List<WaitingOsmEdit> = edits.toList()

        override fun put(edit: WaitingOsmEdit) {
            edits.removeAll { it.id == edit.id }
            edits += edit
        }

        override fun delete(id: String) {
            edits.removeAll { it.id == id }
        }

        override fun setOnItsWay(
            id: String,
            onItsWay: Boolean,
        ) {}

        override fun localEdits(): Map<OsmId, LocalOsmEdit> = locals.toMap()

        override fun putLocalEdit(edit: LocalOsmEdit) {
            locals[edit.osm] = edit
        }

        override fun localCreatedPlaces(): List<LocalCreatedOsmPlace> = created.toList()

        override fun putLocalCreatedPlace(place: LocalCreatedOsmPlace) {
            created.removeAll { it.id == place.id }
            created += place
        }

        override fun deleteLocalCreatedPlace(id: String) {
            created.removeAll { it.id == id }
        }
    }

    private class MemorySecrets(
        initial: Map<String, String> = emptyMap(),
    ) : SecretStore {
        private val map = initial.toMutableMap()

        override suspend fun read(name: String): String? = map[name]

        override suspend fun write(
            name: String,
            value: String,
        ) {
            map[name] = value
        }

        override suspend fun delete(name: String) {
            map.remove(name)
        }
    }

    private fun signedInOsmAccount(): OsmAccountUi {
        val serverUrl = "https://master.apis.dev.openstreetmap.org"
        val auth =
            object : OsmAuthClient {
                override suspend fun exchangeCode(
                    serverUrl: String,
                    clientId: String,
                    code: String,
                    codeVerifier: String,
                ): OsmTokenResult = OsmTokenResult.Token("tok")

                override suspend fun fetchUser(
                    serverUrl: String,
                    accessToken: String,
                ): OsmUserResult = OsmUserResult.User(mapper)

                override suspend fun revokeToken(
                    serverUrl: String,
                    clientId: String,
                    accessToken: String,
                ): Boolean = true
            }
        val secrets =
            MemorySecrets(
                mapOf(
                    SecretStore.OSM_SESSION to
                        """{"serverUrl":"$serverUrl","serverName":"OpenStreetMap dev","clientId":"cid","accessToken":"tok","user":{"id":42,"displayName":"mapper42"}}""",
                ),
            )
        val ctrl =
            OsmAccountController(
                authClient = auth,
                secrets = secrets,
                scope = controllerScope(),
                io = Dispatchers.Main,
            ).also {
                it.start()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
        return OsmAccountUi(
            controller = ctrl,
            activeServer = { ServerEntry("OpenStreetMap dev", serverUrl, oauthClientId = "cid") },
        )
    }

    @Test
    fun nearbyMatchBlocksReviewUntilConfirmedAndAllowsUpdateInstead() {
        val existing =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 555),
                name = "Café Luna",
                categoryLabel = "Café",
                primaryKey = "amenity",
                primaryValue = "cafe",
                point = pin,
                distanceMeters = 12.0,
                tags = mapOf("amenity" to "cafe", "name" to "Café Luna"),
            )
        val edits = FakeEdits(OsmNearbyFetchResult.Loaded(listOf(existing)), OsmEditAnswer.Sent(1L, emptyMap(), OsmId(OsmType.Node, 9001)))
        val controller = newEditController(edits)
        val account = signedInOsmAccount()
        val switched = mutableListOf<OsmEditTarget>()

        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlaceRoute(
                    osmEdits = controller,
                    point = pin,
                    onClose = {},
                    onSwitchToEdit = { switched += it },
                    onOpenOsmAccount = {},
                    osmAccount = account,
                    activeServerName = "OpenStreetMap dev",
                    activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Café").performScrollTo().performClick()
        nameField().performScrollTo().performTextReplacement("Café Luna")
        compose.waitForIdle()

        compose.onNodeWithText("Already on OpenStreetMap nearby").assertExists()
        compose.onAllNodesWithText("Café Luna").assertCountEquals(2)
        compose.onNodeWithText("Café\u00A0· 12\u00A0m away").assertExists()
        compose.onNodeWithText("Review").assertIsNotEnabled()

        // Tapping Update instead switches to editing Node/555.
        compose.onNodeWithText("Update instead").performScrollTo().performClick()
        assertEquals(OsmId(OsmType.Node, 555), switched.single().osm)
    }

    @Test
    fun confirmDifferentPlaceAndCreateOnlineSubmitsNodeAndShowsThankYou() {
        val existing =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 555),
                name = "Café Luna",
                categoryLabel = "Café",
                primaryKey = "amenity",
                primaryValue = "cafe",
                point = pin,
                distanceMeters = 12.0,
                tags = mapOf("amenity" to "cafe", "name" to "Café Luna"),
            )
        val edits =
            FakeEdits(
                OsmNearbyFetchResult.Loaded(listOf(existing)),
                OsmEditAnswer.Sent(1L, mapOf("amenity" to "cafe", "name" to "Café Luna"), OsmId(OsmType.Node, 9001)),
            )
        val controller = newEditController(edits)
        val account = signedInOsmAccount()

        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlaceRoute(
                    osmEdits = controller,
                    point = pin,
                    onClose = {},
                    onSwitchToEdit = {},
                    onOpenOsmAccount = {},
                    osmAccount = account,
                    activeServerName = "OpenStreetMap dev",
                    activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Café").performScrollTo().performClick()
        compose.onNodeWithText("Choose what kind of place this is.").assertDoesNotExist()
        nameField().performScrollTo().performTextReplacement("Café Luna")
        compose.onNodeWithText("Review").assertIsNotEnabled()

        compose
            .onNodeWithText("This is a different place")
            .performScrollTo()
            .assertIsOff()
            .performClick()
            .assertIsOn()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Review changes").assertExists()
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Thank you, your place is on OpenStreetMap").assertExists()
        val sentItem = edits.submitted.single()
        assertEquals("cafe", sentItem.patch.setTags["amenity"])
        assertEquals("Café Luna", sentItem.patch.setTags["name"])
        assertEquals(true, sentItem.createTarget?.nearbyConfirmed)
        assertTrue("Node/555" in sentItem.createTarget?.confirmedOsmIds.orEmpty())
    }

    @Test
    fun aCampsitesServicesAreAnsweredWithYesOrNoAndSentAsTheTagsTheOvernightFiltersRead() {
        // A campsite near Nikko: power yes, no showers, the fee tapped and taken back.
        val nikko = GeoPoint(36.7199, 139.6982)
        val edits =
            FakeEdits(
                OsmNearbyFetchResult.Loaded(emptyList()),
                OsmEditAnswer.Sent(1L, mapOf("tourism" to "camp_site"), OsmId(OsmType.Node, 9002)),
            )
        val controller = newEditController(edits)
        val account = signedInOsmAccount()
        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlaceRoute(
                    osmEdits = controller,
                    point = nikko,
                    onClose = {},
                    onSwitchToEdit = {},
                    onOpenOsmAccount = {},
                    osmAccount = account,
                    activeServerName = "OpenStreetMap dev",
                    activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                    languages = { listOf("en") },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Services").assertDoesNotExist()

        compose.onNode(hasSetTextAction() and hasText("Search place type", substring = true)).performTextReplacement("camp")
        compose.onNodeWithText("Camp site").performScrollTo().performClick()
        nameField().performScrollTo().performTextReplacement("Camp Nikko")
        compose.onNodeWithText("Services").performScrollTo().assertExists()

        fun chip(
            label: String,
            yes: Boolean,
        ) = compose.onNodeWithTag(yesNoChipTag(label, yes)).performScrollTo()
        chip("Fee", yes = true)
            .performClick()
            .assertIsSelected()
            .performClick()
            .assertIsNotSelected()
        chip("Power hookup", yes = true).performClick()
        chip("Showers", yes = false).performClick()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Power hookup").assertExists()
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.waitForIdle()

        val tags =
            edits.submitted
                .single()
                .patch.setTags
        assertEquals("camp_site", tags["tourism"])
        assertEquals("yes", tags["power_supply"])
        assertEquals("no", tags["shower"])
        assertEquals(null, tags["fee"])
        assertEquals(null, tags["motorhome"])
    }

    @Test
    fun fromTheOvernightViewTheSiteTypesComeFirstAndACarParkIsSentWithMotorhomesAllowed() {
        // A lay-by car park outside Nairobi, picked with Add a spot in the Overnight view.
        val nairobi = GeoPoint(-1.3032, 36.7073)
        val edits =
            FakeEdits(
                OsmNearbyFetchResult.Loaded(emptyList()),
                OsmEditAnswer.Sent(1L, mapOf("amenity" to "parking"), OsmId(OsmType.Node, 9003)),
            )
        val controller = newEditController(edits)
        val account = signedInOsmAccount()
        var overnight by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                key(overnight) {
                    OsmAddPlaceRoute(
                        osmEdits = controller,
                        point = nairobi,
                        onClose = {},
                        onSwitchToEdit = {},
                        onOpenOsmAccount = {},
                        osmAccount = account,
                        activeServerName = "OpenStreetMap dev",
                        activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                        languages = { listOf("en") },
                        overnight = overnight,
                    )
                }
            }
        }
        compose.waitForIdle()
        // From any other page the everyday types come first and no site is offered before a search.
        compose.onNodeWithText("Restaurant").assertExists()
        compose.onNodeWithText("Camp site").assertDoesNotExist()
        compose.onNodeWithText("Parking").assertDoesNotExist()

        overnight = true
        compose.waitForIdle()
        // The chips read line by line: the three site types, then the everyday ones.
        val reading = listOf("Camp site", "Caravan site", "Parking", "Restaurant")
        val places = reading.map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot }
        assertEquals(reading, reading.zip(places).sortedWith(compareBy({ it.second.top }, { it.second.left })).map { it.first })

        compose.onNodeWithText("Parking").performScrollTo().performClick()
        compose.onNodeWithTag(yesNoChipTag("Motorhomes allowed", true)).performScrollTo().assertIsSelected()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.waitForIdle()

        val tags =
            edits.submitted
                .single()
                .patch.setTags
        assertEquals("parking", tags["amenity"])
        assertEquals("yes", tags["motorhome"])
    }

    @Test
    fun offlineUnnamedCategoryQueuesAndDuplicateWaitingReopensWithCreateAnyway() {
        val outbox = MemoryEditOutbox()
        val edits = FakeEdits(OsmNearbyFetchResult.Unreachable, OsmEditAnswer.Unreachable)
        val controller = newEditController(edits, outbox)
        val account = signedInOsmAccount()

        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlaceRoute(
                    osmEdits = controller,
                    point = pin,
                    onClose = {},
                    onSwitchToEdit = {},
                    onOpenOsmAccount = {},
                    osmAccount = account,
                    activeServerName = "OpenStreetMap dev",
                    activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                )
            }
        }
        compose.waitForIdle()

        compose
            .onNodeWithText(
                "Could not check nearby OpenStreetMap places offline. The app checks OpenStreetMap before creating.",
            ).assertExists()
        compose.onNodeWithText("Toilets").performClick()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Your new place waits on this phone").assertExists()
        assertEquals(1, outbox.waiting().size)
        assertEquals(
            "toilets",
            outbox
                .waiting()
                .single()
                .createTarget
                ?.primaryValue,
        )
    }

    @Test
    fun notesWaitingRowShowsDuplicateNearbyAndCallsOnOpenEdit() {
        val dupPlace =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 321),
                name = "Public Toilets",
                categoryLabel = "Toilets",
                primaryKey = "amenity",
                primaryValue = "toilets",
                point = pin,
                distanceMeters = 8.0,
                tags = mapOf("amenity" to "toilets", "name" to "Public Toilets"),
            )
        val heldWaiting =
            WaitingOsmEdit(
                id = "dup1",
                target = null,
                patch = OsmEditPatch(setTags = mapOf("amenity" to "toilets")),
                comment = "Add Toilets",
                surveyed = false,
                writtenAt = 100L,
                serverUrl = "https://master.apis.dev.openstreetmap.org",
                userId = 42L,
                status = WaitingOsmEditStatus.DuplicateNearby,
                conflict = StoredOsmConflict.fromNearby(OsmEditAnswer.NearbyDuplicate(listOf(dupPlace))),
                createTarget = OsmCreateTarget(pin, null, "Toilets", "amenity", "toilets"),
            )
        val waitingList = OsmEditsWaiting(listOf(heldWaiting))
        val openedIds = mutableListOf<String>()
        val notesModel = NotesWaiting(emptyList(), null)
        compose.setContent {
            PubkyMapsTheme {
                NotesWaitingScreen(
                    waiting = notesModel,
                    onTryNow = {},
                    onDelete = {},
                    onBack = {},
                    waitingEdits = waitingList,
                    onOpenEdit = { openedIds += it.id },
                )
            }
        }
        compose.onNodeWithText("Possible match found on OpenStreetMap nearby. Tap to review.").performClick()
        assertEquals(listOf("dup1"), openedIds)
    }

    @Test
    fun duplicateWaitingReopensWithSendDisabledUntilCreateAnyway() {
        val dupPlace =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 321),
                name = "Public Toilets",
                categoryLabel = "Toilets",
                primaryKey = "amenity",
                primaryValue = "toilets",
                point = pin,
                distanceMeters = 8.0,
                tags = mapOf("amenity" to "toilets", "name" to "Public Toilets"),
            )
        val heldWaiting =
            WaitingOsmEdit(
                id = "dup1",
                target = null,
                patch = OsmEditPatch(setTags = mapOf("amenity" to "toilets")),
                comment = "Add Toilets",
                surveyed = false,
                writtenAt = 100L,
                serverUrl = "https://master.apis.dev.openstreetmap.org",
                userId = 42L,
                status = WaitingOsmEditStatus.DuplicateNearby,
                conflict = StoredOsmConflict.fromNearby(OsmEditAnswer.NearbyDuplicate(listOf(dupPlace))),
                createTarget = OsmCreateTarget(pin, null, "Toilets", "amenity", "toilets"),
            )
        val dupOutbox = MemoryEditOutbox().apply { put(heldWaiting) }
        val dupEdits =
            FakeEdits(
                OsmNearbyFetchResult.Loaded(emptyList()),
                OsmEditAnswer.Sent(1L, mapOf("amenity" to "toilets"), OsmId(OsmType.Node, 999)),
            )
        val dupController = newEditController(dupEdits, dupOutbox)
        val account = signedInOsmAccount()
        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlaceRoute(
                    osmEdits = dupController,
                    point = pin,
                    onClose = {},
                    onSwitchToEdit = {},
                    onOpenOsmAccount = {},
                    osmAccount = account,
                    activeServerName = "OpenStreetMap dev",
                    activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                    waitingEditId = "dup1",
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Nearby matches on OpenStreetMap").assertExists()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithText("Create new place anyway").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Thank you, your place is on OpenStreetMap").assertExists()
        assertTrue(
            dupEdits.submitted
                .single()
                .createTarget
                ?.nearbyConfirmed == true,
        )
    }

    @Test
    fun liveDuplicateReviewEditChangesMergesNearbyMatchesOnForm() {
        val lateMatch =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 777),
                name = "Nord Bakery",
                categoryLabel = "Bakery",
                primaryKey = "shop",
                primaryValue = "bakery",
                point = pin,
                distanceMeters = 9.0,
                tags = mapOf("shop" to "bakery", "name" to "Nord Bakery"),
            )
        val edits =
            FakeEdits(
                OsmNearbyFetchResult.Loaded(emptyList()),
                OsmEditAnswer.NearbyDuplicate(listOf(lateMatch)),
            )
        val controller = newEditController(edits)
        val account = signedInOsmAccount()

        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlaceRoute(
                    osmEdits = controller,
                    point = pin,
                    onClose = {},
                    onSwitchToEdit = {},
                    onOpenOsmAccount = {},
                    osmAccount = account,
                    activeServerName = "OpenStreetMap dev",
                    activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Bakery").performClick()
        nameField().performTextReplacement("Nord Bakery")
        compose.onNodeWithContentDescription("Close").assertExists()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Send").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Nearby matches on OpenStreetMap").assertExists()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        compose.onNodeWithText("Edit changes").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Already on OpenStreetMap nearby").assertExists()
        compose.onNodeWithText("This is a different place").assertExists()
        compose.onNodeWithText("Review").assertIsNotEnabled()
    }

    @Test
    fun stateRestorationPreservesAddPlaceDraftAcrossRecreation() {
        val restoration = StateRestorationTester(compose)
        val edits = FakeEdits(OsmNearbyFetchResult.Loaded(emptyList()), OsmEditAnswer.Unreachable)
        val controller = newEditController(edits)
        val account = signedInOsmAccount()

        restoration.setContent {
            PubkyMapsTheme {
                OsmAddPlaceRoute(
                    osmEdits = controller,
                    point = pin,
                    onClose = {},
                    onSwitchToEdit = {},
                    onOpenOsmAccount = {},
                    osmAccount = account,
                    activeServerName = "OpenStreetMap dev",
                    activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Bakery").performClick()
        nameField().performTextReplacement("Nord Bakery")
        compose.onNodeWithText("Opening hours").performScrollTo().performTextReplacement("Mo-Fr 07:00-18:00")
        compose.waitForIdle()

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        compose.onNodeWithText("Nord Bakery").assertExists()
        compose.onNodeWithText("Mo-Fr 07:00-18:00").assertExists()
        compose.onNodeWithText("Review").assertIsEnabled()
    }

    @Test
    fun placePageShowsAddMissingPlaceOnPinAndLocalCreatedPlaceDetails() {
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate(2026, 12, 26), LocalTime(10, 0)),
                nowMillis = 1_700_000_000_000L,
                timeZone = TimeZone.of("Europe/Zurich"),
                language = "en",
                distance = "120 m",
            )
        var addClicked = 0
        var editClicked = 0
        val pinRef = droppedPin(pin.lat, pin.lon)

        var currentRef by mutableStateOf(pinRef)
        var showCreated by mutableStateOf(false)
        val sentCreated =
            LocalCreatedOsmPlace(
                id = "c1",
                point = pin,
                osm = OsmId(OsmType.Node, 88001),
                tags = mapOf("amenity" to "cafe", "name" to "Café Luna", "opening_hours" to "Mo-Fr 08:00-18:00"),
                sent = true,
                createdAt = 100L,
            )

        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(
                    page =
                        PlacePageState(
                            place = currentRef,
                            loading = emptySet(),
                            localCreatedOsmPlace = sentCreated.takeIf { showCreated },
                        ),
                    context = context,
                    actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = {},
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                            onReportProblem = {},
                            onAddPlace = { addClicked++ },
                            onEditPlace = { editClicked++ },
                        ),
                )
            }
        }
        compose.onNodeWithText("Add a missing place").performScrollTo().performClick()
        assertEquals(1, addClicked)

        // Overture never shows Add a missing place.
        currentRef = PlaceRef("https://example.com", "Overture Café", pin, null, PlaceSource.Overture, overtureId = "ov-1")
        compose.waitForIdle()
        compose.onNodeWithText("Add a missing place").assertDoesNotExist()

        // Sent created place shows name, category, details, "Added to OpenStreetMap", and Correct this place.
        currentRef = pinRef
        showCreated = true
        compose.waitForIdle()
        compose.onNodeWithText("Café Luna").assertExists()
        compose.onNodeWithText("Added to OpenStreetMap. The map updates later.").assertExists()
        compose.onNodeWithText("Correct this place").performScrollTo().performClick()
        assertEquals(1, editClicked)
    }

    @Test
    fun reviewPageForNewPlaceShowsOnlyValuesAndQuickPicksIncludeUtilityPlaces() {
        val quickTen =
            to.pubky.maps.search
                .osmPlaceCategories()
                .take(10)
                .map { it.label }
        assertTrue(quickTen.containsAll(listOf("Toilets", "Drinking water", "Bench", "Charging station")))

        val edits = FakeEdits(OsmNearbyFetchResult.Loaded(emptyList()), OsmEditAnswer.Unreachable)
        val controller = newEditController(edits)
        val account = signedInOsmAccount()
        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlaceRoute(
                    osmEdits = controller,
                    point = pin,
                    onClose = {},
                    onSwitchToEdit = {},
                    onOpenOsmAccount = {},
                    osmAccount = account,
                    activeServerName = "OpenStreetMap dev",
                    activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Toilets").performScrollTo().performClick()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Review changes").assertExists()
        compose.onNodeWithText("Before:", substring = true).assertDoesNotExist()
        compose.onNodeWithText("After:", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Toilets").assertExists()
    }

    @Test
    fun notesWaitingShowsMaybeSentAndReopensWithSendAgainAndDelete() {
        val heldMaybeSent =
            WaitingOsmEdit(
                id = "maybe-1",
                target = null,
                patch = OsmEditPatch(setTags = mapOf("amenity" to "toilets")),
                comment = "Add Toilets",
                surveyed = false,
                writtenAt = 100L,
                serverUrl = "https://master.apis.dev.openstreetmap.org",
                userId = 42L,
                status = WaitingOsmEditStatus.MaybeSent,
                errorReason = "Maybe already on the map. Check before you send again.",
                createTarget = OsmCreateTarget(pin, null, "Toilets", "amenity", "toilets", nearbyConfirmed = true),
            )
        val waitingList = OsmEditsWaiting(listOf(heldMaybeSent))
        val openedIds = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()

        val outbox = MemoryEditOutbox().apply { put(heldMaybeSent) }
        val edits =
            FakeEdits(
                OsmNearbyFetchResult.Loaded(emptyList()),
                OsmEditAnswer.Sent(1L, mapOf("amenity" to "toilets"), OsmId(OsmType.Node, 998)),
            )
        val controller = newEditController(edits, outbox)
        val account = signedInOsmAccount()
        var reopened by mutableStateOf(false)
        var closed = 0

        compose.setContent {
            PubkyMapsTheme {
                if (!reopened) {
                    NotesWaitingScreen(
                        waiting = NotesWaiting(emptyList(), null),
                        onTryNow = {},
                        onDelete = {},
                        onBack = {},
                        waitingEdits = waitingList,
                        onDeleteEdit = { deletedIds += it },
                        onOpenEdit = {
                            openedIds += it.id
                            reopened = true
                        },
                    )
                } else {
                    OsmAddPlaceRoute(
                        osmEdits = controller,
                        point = pin,
                        onClose = { closed++ },
                        onSwitchToEdit = {},
                        onOpenOsmAccount = {},
                        osmAccount = account,
                        activeServerName = "OpenStreetMap dev",
                        activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                        waitingEditId = "maybe-1",
                    )
                }
            }
        }
        compose.onNodeWithText("Try now").assertDoesNotExist()
        compose.onNodeWithText("Maybe already on the map. Check before you send again.").performClick()
        assertEquals(listOf("maybe-1"), openedIds)

        compose.waitForIdle()
        compose.onNodeWithText("Maybe already on the map. Check before you send again.").assertExists()
        compose.onNodeWithText("Delete waiting place").assertExists()
        compose.onNodeWithText("Send again").assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Thank you, your place is on OpenStreetMap").assertExists()
        assertEquals(1, edits.submitted.size)
        assertEquals(0, closed)
    }

    @Test
    fun filteringPlaceTypesNeverReadsPresetAssetsOnMainThreadAndUpdatesWhenLoaded() {
        val mainThread = Thread.currentThread()
        val mainThreadReads = CopyOnWriteArrayList<String>()
        val anyReads = CopyOnWriteArrayList<String>()
        val gate = CountDownLatch(1)
        val presetsVersionBefore = CategoryPresets.version.value
        val app = ApplicationProvider.getApplicationContext<Application>()
        CategoryPresets.clearLoadedForTest()
        registerBundledAssets { path ->
            anyReads += path
            if (Thread.currentThread() === mainThread) {
                mainThreadReads += path
            } else {
                gate.await(30, TimeUnit.SECONDS)
            }
            listOf(
                File("../androidApp/src/main/assets/$path"),
                File("androidApp/src/main/assets/$path"),
                File("src/main/assets/$path"),
            ).firstOrNull { it.isFile }?.readBytes()
        }
        try {
            val outbox = MemoryEditOutbox()
            val edits =
                FakeEdits(
                    OsmNearbyFetchResult.Loaded(emptyList()),
                    OsmEditAnswer.Sent(1L, mapOf("amenity" to "pharmacy"), OsmId(OsmType.Node, 999)),
                )
            val controller = newEditController(edits, outbox)
            val account = signedInOsmAccount()
            compose.setContent {
                PubkyMapsTheme {
                    OsmAddPlaceRoute(
                        osmEdits = controller,
                        point = pin,
                        onClose = {},
                        onSwitchToEdit = {},
                        onOpenOsmAccount = {},
                        osmAccount = account,
                        activeServerName = "OpenStreetMap dev",
                        activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                        languages = { listOf("de", "en") },
                    )
                }
            }
            compose.waitForIdle()
            compose
                .onNode(hasSetTextAction() and hasText("Search place type", substring = true))
                .performScrollTo()
                .performTextReplacement("apotheke")
            compose.waitForIdle()
            compose.onNodeWithText("Pharmacy").assertDoesNotExist()
            assertEquals(emptyList<String>(), mainThreadReads)

            gate.countDown()
            runBlocking {
                withTimeout(30_000) {
                    CategoryPresets.version.first { it > presetsVersionBefore }
                }
            }
            compose.waitUntil(timeoutMillis = 30_000) {
                compose.onAllNodesWithText("Pharmacy").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Pharmacy").assertExists()
            assertEquals(emptyList<String>(), mainThreadReads)
            assertTrue(anyReads.isNotEmpty())
        } finally {
            gate.countDown()
            CategoryPresets.clearLoadedForTest()
            registerBundledAssets { path -> app.assets.open(path).use { it.readBytes() } }
        }
    }

    @Test
    @Config(qualifiers = "en")
    fun filteringPlaceTypesLoadsCountryLanguagesOffMainThreadAndMatchesLocalLanguage() {
        verifyCountryLanguageLazyLoad(
            placePoint = pin,
            localQuery = "apotheke",
            expectedLabel = "Pharmacy",
            presetsFirst = true,
        )
    }

    @Test
    @Config(qualifiers = "en")
    fun filteringPlaceTypesMatchesTokyoJapaneseAfterCountriesLoadFirstAndPresetsFinishLater() {
        verifyCountryLanguageLazyLoad(
            placePoint = GeoPoint(35.6812, 139.7671),
            localQuery = "薬局",
            expectedLabel = "Pharmacy",
            presetsFirst = false,
        )
    }

    private fun verifyCountryLanguageLazyLoad(
        placePoint: GeoPoint,
        localQuery: String,
        expectedLabel: String,
        presetsFirst: Boolean,
    ) {
        val mainThread = Thread.currentThread()
        val mainThreadReads = CopyOnWriteArrayList<String>()
        val anyReads = CopyOnWriteArrayList<String>()
        val presetsGate = CountDownLatch(1)
        val countriesGate = CountDownLatch(1)
        val app = ApplicationProvider.getApplicationContext<Application>()
        CategoryPresets.clearLoadedForTest()
        CountryLanguages.clearLoadedForTest()
        val presetsVersionBefore = CategoryPresets.version.value
        val countriesVersionBefore = CountryLanguages.version.value
        registerBundledAssets { path ->
            anyReads += path
            if (Thread.currentThread() === mainThread) {
                mainThreadReads += path
            } else {
                when (path) {
                    "search/id-presets.tsv.gz" -> presetsGate.await(30, TimeUnit.SECONDS)
                    "search/countries.tsv.gz" -> countriesGate.await(30, TimeUnit.SECONDS)
                }
            }
            listOf(
                File("../androidApp/src/main/assets/$path"),
                File("androidApp/src/main/assets/$path"),
                File("src/main/assets/$path"),
            ).firstOrNull { it.isFile }?.readBytes()
        }
        try {
            val outbox = MemoryEditOutbox()
            val edits =
                FakeEdits(
                    OsmNearbyFetchResult.Loaded(emptyList()),
                    OsmEditAnswer.Sent(1L, mapOf("amenity" to "pharmacy"), OsmId(OsmType.Node, 999)),
                )
            val controller = newEditController(edits, outbox)
            val account = signedInOsmAccount()
            compose.setContent {
                PubkyMapsTheme {
                    OsmAddPlaceRoute(
                        osmEdits = controller,
                        point = placePoint,
                        onClose = {},
                        onSwitchToEdit = {},
                        onOpenOsmAccount = {},
                        osmAccount = account,
                        activeServerName = "OpenStreetMap dev",
                        activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                    )
                }
            }
            compose.waitForIdle()
            compose
                .onNode(hasSetTextAction() and hasText("Search place type", substring = true))
                .performScrollTo()
                .performTextReplacement(localQuery)
            compose.waitForIdle()
            compose.onNodeWithText(expectedLabel).assertDoesNotExist()
            assertEquals(emptyList<String>(), mainThreadReads)

            if (presetsFirst) {
                presetsGate.countDown()
                runBlocking {
                    withTimeout(30_000) {
                        CategoryPresets.version.first { it > presetsVersionBefore }
                    }
                }
                assertTrue("search/id-presets.tsv.gz" in anyReads)
                compose.waitForIdle()
                compose.onNodeWithText(expectedLabel).assertDoesNotExist()
                countriesGate.countDown()
                runBlocking {
                    withTimeout(30_000) {
                        CountryLanguages.version.first { it > countriesVersionBefore }
                    }
                }
            } else {
                countriesGate.countDown()
                runBlocking {
                    withTimeout(30_000) {
                        CountryLanguages.version.first { it > countriesVersionBefore }
                    }
                }
                assertTrue("search/countries.tsv.gz" in anyReads)
                compose.waitForIdle()
                compose.onNodeWithText(expectedLabel).assertDoesNotExist()
                presetsGate.countDown()
                runBlocking {
                    withTimeout(30_000) {
                        CategoryPresets.version.first { it > presetsVersionBefore }
                    }
                }
            }

            compose.waitUntil(timeoutMillis = 30_000) {
                compose.onAllNodesWithText(expectedLabel).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(expectedLabel).assertExists()
            assertEquals(emptyList<String>(), mainThreadReads)
            assertTrue("search/id-presets.tsv.gz" in anyReads)
            assertTrue("search/countries.tsv.gz" in anyReads)
        } finally {
            presetsGate.countDown()
            countriesGate.countDown()
            CategoryPresets.clearLoadedForTest()
            CountryLanguages.clearLoadedForTest()
            registerBundledAssets { path -> app.assets.open(path).use { it.readBytes() } }
        }
    }

    @Test
    @Config(qualifiers = "en")
    fun disposingAddPlaceRouteMidLoadDoesNotDeadlockSubsequentLazyLoad() {
        val presetsEntered = CountDownLatch(1)
        val countriesEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstPresetsFailed = CountDownLatch(1)
        val firstCountriesFailed = CountDownLatch(1)
        val secondPresetsRead = CountDownLatch(1)
        val secondCountriesRead = CountDownLatch(1)
        val failFirst = AtomicBoolean(true)
        val presetsVersionBefore = CategoryPresets.version.value
        val countriesVersionBefore = CountryLanguages.version.value
        val app = ApplicationProvider.getApplicationContext<Application>()
        CategoryPresets.clearLoadedForTest()
        CountryLanguages.clearLoadedForTest()
        registerBundledAssets { path ->
            // readBundledAssetText falls back from .tsv.gz to .tsv for AGP-merged APK assets,
            // so intercept both extensions on the first attempt before allowing the retry.
            if (failFirst.get()) {
                when (path) {
                    "search/id-presets.tsv.gz" -> {
                        presetsEntered.countDown()
                        release.await(30, TimeUnit.SECONDS)
                        return@registerBundledAssets null
                    }

                    "search/id-presets.tsv" -> {
                        firstPresetsFailed.countDown()
                        return@registerBundledAssets null
                    }

                    "search/countries.tsv.gz" -> {
                        countriesEntered.countDown()
                        release.await(30, TimeUnit.SECONDS)
                        return@registerBundledAssets null
                    }

                    "search/countries.tsv" -> {
                        firstCountriesFailed.countDown()
                        return@registerBundledAssets null
                    }
                }
            } else {
                when (path) {
                    "search/id-presets.tsv.gz", "search/id-presets.tsv" -> secondPresetsRead.countDown()
                    "search/countries.tsv.gz", "search/countries.tsv" -> secondCountriesRead.countDown()
                }
            }
            app.assets.open(path).use { it.readBytes() }
        }
        try {
            val outbox = MemoryEditOutbox()
            val edits =
                FakeEdits(
                    OsmNearbyFetchResult.Loaded(emptyList()),
                    OsmEditAnswer.Sent(1L, mapOf("amenity" to "pharmacy"), OsmId(OsmType.Node, 999)),
                )
            val controller = newEditController(edits, outbox)
            val account = signedInOsmAccount()
            var show by mutableStateOf(true)
            compose.setContent {
                PubkyMapsTheme {
                    if (show) {
                        OsmAddPlaceRoute(
                            osmEdits = controller,
                            point = pin,
                            onClose = {},
                            onSwitchToEdit = {},
                            onOpenOsmAccount = {},
                            osmAccount = account,
                            activeServerName = "OpenStreetMap dev",
                            activeServerUrl = "https://master.apis.dev.openstreetmap.org",
                        )
                    }
                }
            }
            compose.waitForIdle()
            assertTrue(presetsEntered.await(30, TimeUnit.SECONDS))
            assertTrue(countriesEntered.await(30, TimeUnit.SECONDS))

            show = false
            compose.waitForIdle()
            // Keep the same mutex/generation (no clearLoadedForTest()) so reopening proves IO unlocks it.
            release.countDown()
            assertTrue(firstPresetsFailed.await(30, TimeUnit.SECONDS))
            assertTrue(firstCountriesFailed.await(30, TimeUnit.SECONDS))
            assertEquals(presetsVersionBefore, CategoryPresets.version.value)
            assertEquals(countriesVersionBefore, CountryLanguages.version.value)
            failFirst.set(false)

            show = true
            compose.waitForIdle()
            compose
                .onNode(hasSetTextAction() and hasText("Search place type", substring = true))
                .performScrollTo()
                .performTextReplacement("apotheke")
            assertTrue(secondPresetsRead.await(30, TimeUnit.SECONDS))
            assertTrue(secondCountriesRead.await(30, TimeUnit.SECONDS))
            runBlocking {
                withTimeout(30_000) {
                    CategoryPresets.version.first { it > presetsVersionBefore }
                    CountryLanguages.version.first { it > countriesVersionBefore }
                }
            }
            compose.waitUntil(timeoutMillis = 30_000) {
                compose.onAllNodesWithText("Pharmacy").fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            release.countDown()
            CategoryPresets.clearLoadedForTest()
            CountryLanguages.clearLoadedForTest()
            registerBundledAssets { path -> app.assets.open(path).use { it.readBytes() } }
        }
    }
}
