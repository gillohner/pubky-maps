package to.pubky.maps.android

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountSession
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.Connection
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.account.Page
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.PubkyCore
import to.pubky.maps.account.RingCallback
import to.pubky.maps.account.SavedPlace
import to.pubky.maps.account.SecretStore
import to.pubky.maps.account.SignInLink
import to.pubky.maps.account.SignInStep
import to.pubky.maps.account.Signer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.cache.SqlAccountCache
import to.pubky.maps.cache.db.CacheDatabase
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.links.TravelMode
import to.pubky.maps.osm.NoteAnswer
import to.pubky.maps.osm.NoteController
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmNotes
import to.pubky.maps.osm.SqlNoteOutbox
import to.pubky.maps.osm.WaitingNote
import to.pubky.maps.osm.db.NoteOutboxDatabase
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListScan
import to.pubky.maps.write.OutboxFiles
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.PhotoAttachmentInput
import to.pubky.maps.write.PubkyWrites
import to.pubky.maps.write.SqlPhoneStore
import to.pubky.maps.write.SqlWriteStore
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteTarget
import to.pubky.maps.write.db.PhoneDataDatabase

/** The writes are sent again when a network returns, not on every report about the same network or the initial default at start. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NetworkReturnsTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)!!
    private var calls = 0
    private val returns = NetworkReturns { calls++ }

    @Suppress("DEPRECATION")
    private val wifi = ShadowNetwork.newInstance(ConnectivityManager.TYPE_WIFI)

    @Suppress("DEPRECATION")
    private val mobile = ShadowNetwork.newInstance(ConnectivityManager.TYPE_MOBILE)

    private fun capabilities(validated: Boolean): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().also { capabilities ->
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (validated) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

    @Suppress("DEPRECATION")
    private fun setActiveDefaultNetwork(
        network: Network?,
        validated: Boolean = false,
    ) {
        val shadow = shadowOf(connectivity)
        shadow.clearAllNetworks()
        if (network == null) return
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, true)
        shadow.setDefaultNetworkActive(true)
        shadow.addNetwork(network, info)
        shadow.setActiveNetworkInfo(info)
        shadow.setNetworkCapabilities(network, capabilities(validated))
        assertEquals(network, connectivity.activeNetwork)
    }

    @Test
    fun aNewDefaultNetworkAndItsValidationEachSendAgain() {
        returns.onAvailable(wifi)
        assertEquals(1, calls)

        returns.onCapabilitiesChanged(wifi, capabilities(validated = false))
        assertEquals("not yet checked by Android: nothing to send on", 1, calls)

        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals("Android found it reaches the internet", 2, calls)
    }

    @Test
    fun moreReportsAboutAValidatedNetworkSendNothing() {
        returns.onAvailable(wifi)
        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals(2, calls)

        repeat(5) { returns.onCapabilitiesChanged(wifi, capabilities(validated = true)) }
        assertEquals("signal strength and bandwidth reports", 2, calls)
    }

    @Test
    fun aNetworkThatLostItsInternetAndGotItBackSendsAgain() {
        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        returns.onCapabilitiesChanged(wifi, capabilities(validated = false))
        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals(2, calls)
    }

    @Test
    fun aNetworkThatIsLostAndComesBackSendsAgain() {
        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        returns.onLost(wifi)
        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals(2, calls)
    }

    @Test
    fun aSwitchToAnotherNetworkSendsAgain() {
        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        returns.onAvailable(mobile)
        returns.onCapabilitiesChanged(mobile, capabilities(validated = true))
        assertEquals(3, calls)
    }

    @Test
    fun aNetworkThatIsTheDefaultAgainSendsWhenItIsValidatedAgain() {
        // Wi-Fi validated, then mobile data is the default; Wi-Fi may lose its internet meanwhile
        // without this callback hearing of it, and is checked again when it is the default again.
        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        returns.onAvailable(mobile)
        returns.onCapabilitiesChanged(mobile, capabilities(validated = true))
        returns.onAvailable(wifi)
        returns.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals(5, calls)
    }

    @Test
    fun registeringWithAnAlreadyValidatedDefaultNetworkSkipsItsInitialReport() {
        setActiveDefaultNetwork(wifi, validated = true)
        val callback = registerNetworkReturns(connectivity) { calls++ }
        assertTrue(callback in shadowOf(connectivity).networkCallbacks)

        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals("initial callback for the already-default network is ignored", 0, calls)

        callback.onCapabilitiesChanged(wifi, capabilities(validated = false))
        callback.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals("regaining validation later fires", 1, calls)

        callback.onLost(wifi)
        callback.onAvailable(wifi)
        assertEquals("reconnecting after loss fires", 2, calls)

        callback.onAvailable(mobile)
        assertEquals("switching networks fires", 3, calls)
    }

    @Test
    fun registeringWithAnUnvalidatedDefaultNetworkFiresOnlyOnceValidated() {
        setActiveDefaultNetwork(wifi, validated = false)
        val callback = registerNetworkReturns(connectivity) { calls++ }

        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(validated = false))
        assertEquals("already-default unvalidated network does not fire onAvailable", 0, calls)

        callback.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals("fires once Android validates it", 1, calls)
    }

    @Test
    fun registeringWhileOfflineFiresAsSoonAsANetworkConnects() {
        setActiveDefaultNetwork(null)
        val callback = registerNetworkReturns(connectivity) { calls++ }

        callback.onAvailable(wifi)
        assertEquals(1, calls)
        callback.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals(2, calls)
    }

    @Test
    fun anInitialDefaultNetworkLostBeforeItsFirstReportStillFiresWhenItReturns() {
        setActiveDefaultNetwork(wifi, validated = true)
        val callback = registerNetworkReturns(connectivity) { calls++ }

        callback.onLost(wifi)
        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(validated = true))
        assertEquals(2, calls)
    }

    @Test
    fun sendWaitingNowWiringSkipsStartUpDoubleRestoreAndFlushesAllOnRealNetworkReturn() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val user = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
            val accountDriver = AndroidSqliteDriver(CacheDatabase.Schema, context, null)
            val phoneDriver = AndroidSqliteDriver(PhoneDataDatabase.Schema, context, null)
            val noteDriver = AndroidSqliteDriver(NoteOutboxDatabase.Schema, context, null)
            try {
                val secrets =
                    object : SecretStore {
                        val map = mutableMapOf(SecretStore.SESSION to "grant-secret")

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
                val cache = SqlAccountCache(accountDriver).apply { begin(user) }
                cache.replace(CachedAccount(user, "Ada", 500, emptyList(), emptyList()))
                val health = ServiceHealth()
                var restoreCount = 0
                val firstRestore = CompletableDeferred<Unit>()
                var allowRestore = false
                val core =
                    object : PubkyCore {
                        override fun startSignIn(
                            typedPosts: Boolean,
                            signer: Signer,
                        ) = SignInLink("pubkyauth://x", "n", "p", signer)

                        override fun resumeSignIn(pendingState: String) = SignInLink("pubkyauth://x", "n", "p")

                        override suspend fun awaitSignIn(): SignInStep = throw CoreFailure.Cancelled("cancelled")

                        override fun cancelSignIn() = Unit

                        override fun ringCallback(
                            url: String,
                            nonce: String,
                        ): RingCallback? = null

                        override suspend fun installedSession(): SignInStep.SignedIn? = null

                        override suspend fun restoreSession(secret: String): AccountSession {
                            restoreCount++
                            if (restoreCount == 1) firstRestore.await()
                            if (!allowRestore) throw CoreFailure.Network("homeserver unreachable")
                            return AccountSession(user, "homeserver")
                        }

                        override suspend fun signOut(): Boolean = true

                        override fun forgetSession() = Unit

                        override suspend fun publicGet(uri: String): ByteArray = throw CoreFailure.NotFound("not found")

                        override suspend fun get(path: String): ByteArray = throw CoreFailure.NotFound("not found")

                        override suspend fun list(
                            dir: String,
                            cursor: String?,
                        ) = Page(emptyList<String>(), null)

                        override suspend fun listBookmarks(cursor: String?) = Page(emptyList<SavedPlace>(), null)

                        override fun mayBeMapPlace(target: String): Boolean = true
                    }
                val webPages =
                    object : WebPagePlaces {
                        override fun needsCard(target: String): Boolean = false

                        override suspend fun known(uri: String): PageAnswer? = null

                        override suspend fun forget() = Unit

                        override suspend fun askAgain() = Unit

                        override suspend fun isPlace(uri: String): Boolean? = null

                        override suspend fun save() = Unit
                    }
                val account =
                    AccountController(
                        createCore = { core },
                        secrets = secrets,
                        cache = cache,
                        health = health,
                        scope = backgroundScope,
                        io = dispatcher,
                        now = { 1_000L },
                        webPages = webPages,
                    )

                val sentTags = mutableListOf<String>()
                var allowWrite = false
                val writesCore =
                    object : PubkyWrites {
                        override suspend fun tag(
                            place: String,
                            label: String,
                        ): CachedTag {
                            if (!allowWrite) throw CoreFailure.Network("offline")
                            sentTags += "$place:$label"
                            return CachedTag("/pub/social/v1/tags/t.json", place, label, 1_000L)
                        }

                        override suspend fun untag(
                            place: String,
                            label: String,
                        ) = Unit

                        override fun buildPost(
                            author: String,
                            place: String,
                            text: String,
                        ) = BuiltWrite("", "", "")

                        override val maxPhotoAttachments: Int = 10

                        override fun buildPhotos(
                            author: String,
                            place: String,
                            photos: List<PhotoAttachmentInput>,
                            caption: String?,
                        ) = BuiltPhotoSet(emptyList(), BuiltWrite("", "", ""))

                        override fun buildList(
                            author: String,
                            name: String,
                            description: String?,
                            places: List<String>,
                            private: Boolean,
                        ) = BuiltWrite("", "", "")

                        override fun buildTypedPost(
                            author: String,
                            place: String,
                            draft: TypedDraft,
                        ) = BuiltWrite("", "", "")

                        override suspend fun putTypedPost(
                            path: String,
                            json: String,
                        ) = Unit

                        override suspend fun deleteTypedPost(uri: String) = Unit

                        override suspend fun put(
                            path: String,
                            json: String,
                        ) = Unit

                        override suspend fun putFile(
                            path: String,
                            bytes: ByteArray,
                        ) = Unit

                        override suspend fun editList(
                            listUri: String,
                            place: String,
                            remove: Boolean,
                        ) = OwnList("", Kept.Private, "", emptyList(), true)

                        override suspend fun editListMany(
                            listUri: String,
                            places: List<String>,
                            remove: Boolean,
                        ) = OwnList("", Kept.Private, "", emptyList(), true)

                        override suspend fun reviseList(
                            listUri: String,
                            revision: CollectionRevision,
                        ) = OwnList("", Kept.Private, "", emptyList(), true)

                        override suspend fun deleteList(listUri: String) = Unit

                        override suspend fun lists(
                            private: Boolean,
                            skip: List<String>,
                        ) = ListScan(emptyList(), emptyList())

                        override suspend fun save(place: String) = CachedBookmark("", place)

                        override suspend fun unsave(place: String) = Unit

                        override fun normalize(place: String): String = place
                    }
                val files =
                    object : OutboxFiles {
                        override fun write(bytes: ByteArray): String = ""

                        override fun read(path: String): ByteArray? = null

                        override fun delete(path: String) = Unit

                        override fun deleteAllBut(keep: Set<String>) = Unit
                    }
                val writes =
                    WriteController(
                        writes = { writesCore },
                        store = SqlWriteStore(accountDriver),
                        phone = SqlPhoneStore(phoneDriver),
                        files = files,
                        account = account.state,
                        updateAccount = { change -> account.updateCached(change) },
                        refreshAccount = { answered -> account.refreshAfterChange(answered) },
                        settings = { AppSettings() },
                        scope = backgroundScope,
                        io = dispatcher,
                        now = { 1_000L },
                        webPages = webPages,
                    )

                val sentNotes = mutableListOf<String>()
                var allowNote = false
                val osmNotes =
                    OsmNotes { target, text ->
                        if (!allowNote) {
                            NoteAnswer.Unreachable
                        } else {
                            sentNotes += "${target.name}:$text"
                            NoteAnswer.Sent
                        }
                    }
                val noteOutbox = SqlNoteOutbox(noteDriver)
                noteOutbox.put(WaitingNote("n1", NoteTarget(GeoPoint(47.37, 8.54), "Café"), "Closed", 1_000L))
                val notes = NoteController(osmNotes, backgroundScope, outbox = noteOutbox, io = dispatcher)

                // Queue a write while offline, and start the account restore in flight.
                writes.tag(WriteTarget("https://www.openstreetmap.org/node/1", "Café", GeoPoint(47.37, 8.54)), "coffee")
                account.start()
                runCurrent()
                assertEquals(1, restoreCount)

                // Register with Wi-Fi already active and validated, then simulate Android's initial callback.
                setActiveDefaultNetwork(wifi, validated = true)
                val callback = registerNetworkReturns(connectivity) { sendWaitingNow(account, writes, notes) }
                callback.onAvailable(wifi)
                callback.onCapabilitiesChanged(wifi, capabilities(validated = true))
                runCurrent()

                // Complete the failing start-up restore: must NOT retry a second time!
                firstRestore.complete(Unit)
                runCurrent()
                assertEquals("initial callback must not double start-up restore", 1, restoreCount)
                assertEquals(Connection.Offline, (account.state.value as AccountState.SignedIn).connection)
                assertEquals(emptyList<String>(), sentTags)
                assertEquals(emptyList<String>(), sentNotes)

                // Now the network truly returns after a loss: all three recover/flush!
                allowRestore = true
                allowWrite = true
                allowNote = true
                callback.onLost(wifi)
                callback.onAvailable(wifi)
                runCurrent()

                assertEquals(2, restoreCount)
                assertEquals(Connection.Online, (account.state.value as AccountState.SignedIn).connection)
                assertEquals(listOf("https://www.openstreetmap.org/node/1:coffee"), sentTags)
                assertEquals(listOf("Café:Closed"), sentNotes)

                // With the account already Online, a write that failed with Network waits on its timer
                // until a network return flushes WriteController directly without waiting for the timer.
                allowWrite = false
                writes.tag(WriteTarget("https://www.openstreetmap.org/node/2", "Bakery", GeoPoint(47.37, 8.55)), "bread")
                runCurrent()
                assertEquals(1, sentTags.size)

                allowWrite = true
                callback.onAvailable(mobile)
                runCurrent()
                assertEquals(
                    listOf("https://www.openstreetmap.org/node/1:coffee", "https://www.openstreetmap.org/node/2:bread"),
                    sentTags,
                )

                // A network return also retries an open unfollowed short map link, and skips once closed.
                var shortLinkConnected = false
                val askedShortLinks = mutableListOf<Pair<String, List<String>>>()
                val shortLinks =
                    object : MapLinks {
                        override fun read(text: String) =
                            OpenedLink(
                                sourceUri = "https://maps.app.goo.gl/xyz",
                                provider = LinkProvider.Google,
                                name = null,
                                point = null,
                                pointIsView = false,
                                osm = null,
                                zoom = null,
                                query = null,
                                fromPinakes = false,
                            )

                        override suspend fun open(
                            text: String,
                            pinakesServers: List<String>,
                        ): OpenedLink {
                            askedShortLinks += text to pinakesServers
                            return if (!shortLinkConnected) {
                                read(text).copy(shortLinkUnfollowed = true)
                            } else {
                                read(text).copy(
                                    name = "Bellevue",
                                    point = GeoPoint(47.3671, 8.5451),
                                    shortLinkUnfollowed = false,
                                )
                            }
                        }

                        override fun placeLink(
                            format: LinkFormat,
                            place: LinkTarget,
                        ): String? = null

                        override fun directionsLink(
                            format: LinkFormat,
                            place: LinkTarget,
                            mode: TravelMode,
                        ): String? = null
                    }
                val linkedPlaces = LinkedPlaces(shortLinks, backgroundScope, connected = { shortLinkConnected })
                val fallback = ServerFallback()
                // The fuel-price server paused after an error on the dead connection is asked again once it returns.
                val fuelPriceFallback = ServerFallback(backOffOnFailure = true)
                fuelPriceFallback.first(listOf("https://fuel")) { throw IllegalStateException("dead connection") }
                assertNotNull(fuelPriceFallback.nextAttemptAt(listOf("https://fuel")))
                val fullCallback =
                    registerNetworkReturns(connectivity) {
                        onNetworkReturn(
                            scope = backgroundScope,
                            account = account,
                            writes = writes,
                            notes = notes,
                            osmEdits = null,
                            errorCooldowns = listOf(fallback, fuelPriceFallback),
                            linkedPlaces = linkedPlaces,
                            pinakesServers = { listOf("https://p1") },
                        )
                    }
                linkedPlaces.open("https://maps.app.goo.gl/xyz", listOf("https://p1"))
                runCurrent()
                val initialPlace = linkedPlaces.state.value.place
                assertNotNull(initialPlace)
                assertTrue(initialPlace!!.shortLinkUnfollowed)

                fullCallback.onLost(wifi)
                shortLinkConnected = true
                fullCallback.onAvailable(wifi)
                runCurrent()
                val retriedPlace = linkedPlaces.state.value.place
                assertNotNull(retriedPlace)
                assertFalse(retriedPlace!!.shortLinkUnfollowed)
                assertEquals("Bellevue", retriedPlace.name)
                assertNull(fuelPriceFallback.nextAttemptAt(listOf("https://fuel")))

                shortLinkConnected = false
                fullCallback.onLost(wifi)
                linkedPlaces.open("https://maps.app.goo.gl/xyz", listOf("https://p1"))
                runCurrent()
                linkedPlaces.close()
                shortLinkConnected = true
                fullCallback.onAvailable(mobile)
                runCurrent()
                assertEquals(3, askedShortLinks.size)
            } finally {
                accountDriver.close()
                phoneDriver.close()
                noteDriver.close()
            }
        }
}
