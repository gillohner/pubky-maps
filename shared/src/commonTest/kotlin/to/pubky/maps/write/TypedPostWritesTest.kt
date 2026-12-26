package to.pubky.maps.write

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ME = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
private const val OSM = "https://www.openstreetmap.org/node/270803095"

/** Typed posts (experimental) through the outbox. */
@OptIn(ExperimentalCoroutinesApi::class)
class TypedPostWritesTest {
    private val writes = FakePubkyWrites()
    private val store = MemoryWriteStore()
    private val account = MutableStateFlow<AccountState>(AccountState.Loading)
    private val messages = mutableListOf<String>()
    private val target = WriteTarget(OSM, "Conditorei Schober", GeoPoint(47.37159, 8.54531))

    private fun signedIn(connection: Connection = Connection.Online) {
        account.value = AccountState.SignedIn(AccountUser(ME, "Ada"), CachedAccount(ME, "Ada", 500, emptyList(), emptyList()), connection)
    }

    private val sent: List<String> get() = writes.calls.filterNot { it.startsWith("lists(") || it.startsWith("ownRatings(") }

    private fun TestScope.controller(typedPosts: Boolean = true): WriteController {
        val controller =
            WriteController(
                writes = { writes },
                store = store,
                phone = MemoryPhoneStore(),
                files = MemoryOutboxFiles(),
                account = account,
                updateAccount = {},
                refreshAccount = {},
                settings = { AppSettings(typedPosts = typedPosts) },
                scope = backgroundScope,
                io = StandardTestDispatcher(testScheduler),
                now = { 1_000L },
                webPages = NoWebPages,
                pinakesServers = MutableStateFlow(emptyList()),
            )
        backgroundScope.launch { controller.messages.collect { messages += it.text } }
        runCurrent()
        return controller
    }

    @Test
    fun aTypedPostIsBuiltTrimmedQueuedAndSentToItsPath() =
        runTest {
            signedIn()
            val writer = controller()

            writer.typedPost(target, TypedDraft.Rating(7, "  Good coffee  "))
            runCurrent()

            assertEquals(listOf("typed($OSM, ${TypedDraft.Rating(7, "Good coffee")})"), writes.builds)
            assertEquals(listOf("putTyped(/pub/social/v1/posts/T1/T1.json)"), sent)
            val own =
                writer.own.value
                    .forPlace(setOf(OSM))
                    .typedPosts
            assertEquals(1, own.size)
            assertEquals(TypedKind.Rating, own[0].kind)
            assertEquals("★ 3.5 · Good coffee", own[0].summary)
            assertEquals(TypedDraft.Rating(7, "Good coffee"), own[0].draft)
            assertEquals("pubky://$ME/pub/social/v1/posts/T1", own[0].uri, "sent: it has its address")
            assertTrue(store.queue().isEmpty())
        }

    @Test
    fun offlineATypedPostWaitsInTheOutboxAndIsShownAsWaiting() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Network("offline")

            writer.typedPost(target, TypedDraft.Paid(true, listOf(PaidHow.Lightning)))
            runCurrent()

            val queued = store.queue().single().op
            assertTrue(
                queued is WriteOp.TypedPost &&
                    queued.draft == TypedDraft.Paid(true, listOf(PaidHow.Lightning)) &&
                    queued.place == OSM,
            )
            val own =
                writer.own.value
                    .forPlace(setOf(OSM))
                    .typedPosts
                    .single()
            assertNull(own.uri, "not sent yet")
            assertEquals("Paid with Lightning", own.summary)
        }

    @Test
    fun aTypedPostTheHomeserverRefusesIsTakenBackWithAMessage() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Other("this sign-in does not allow typed posts")

            writer.typedPost(target, TypedDraft.Condition("amenity=drinking_water", ConditionIs.Dry, null))
            runCurrent()

            assertTrue(store.queue().isEmpty())
            assertTrue(
                writer.own.value.typedPosts
                    .isEmpty(),
            )
            assertEquals(
                listOf("Couldn't post “Drinking water: dry”: this sign-in does not allow typed posts"),
                messages,
            )
        }

    @Test
    fun signingInAgainKnowsWhetherWritesWaitOnlyOnceTheOutboxIsRead() =
        runTest {
            val writer = controller()
            assertNull(writer.writesWaiting(), "not read yet: a sign-out must wait")

            signedIn()
            runCurrent()
            assertEquals(false, writer.writesWaiting())

            writes.failures += CoreFailure.Network("offline")
            writer.typedPost(target, TypedDraft.Paid(true, listOf(PaidHow.Lightning)))
            runCurrent()
            assertEquals(true, writer.writesWaiting())
            assertEquals(false, (null as WriteController?).writesWaiting(), "no writes at all: nothing waits")
        }

    @Test
    fun aTypedPostIsDeletedThroughTheOutboxAndHiddenAtOnce() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Network("offline")
            val uri = "pubky://$ME/pub/maps/v1/posts/X"

            writer.deleteTypedPost(target, uri)
            runCurrent()

            assertEquals(setOf(uri), writer.own.value.deletedTypedPosts, "hidden while it waits")
            assertTrue(store.queue().single().op is WriteOp.DeleteTypedPost)

            writer.flush()
            runCurrent()
            assertEquals(listOf("deleteTyped($uri)", "deleteTyped($uri)"), sent)
            assertTrue(store.queue().isEmpty())
            assertEquals(setOf(uri), writer.own.value.deletedTypedPosts, "and once deleted")
            assertEquals(setOf(uri), writer.own.value.sentTypedPostDeletes, "the kept index may forget it now")
        }

    @Test
    fun aWaitingOldFormatTypedPostInTheOutboxIsTakenBackWithAMessage() =
        runTest {
            val retired =
                WriteOp.RetiredTypedPost(
                    place = OSM,
                    label = "Review",
                    reason = "Your waiting Review used an older format and was taken back. Post it again if still needed.",
                )
            store.enqueue(retired)
            val writer = controller()

            signedIn()
            runCurrent()

            assertTrue(store.queue().isEmpty())
            assertTrue(sent.isEmpty(), "old-format post must never be sent")
            assertEquals(listOf(retired.reason), messages)
        }

    @Test
    fun aRefusedDeleteLeavesThePostShown() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Other("this sign-in does not allow typed posts")
            val uri = "pubky://$ME/pub/maps/v1/posts/X"

            writer.deleteTypedPost(target, uri)
            runCurrent()

            assertTrue(store.queue().isEmpty())
            assertTrue(
                writer.own.value.deletedTypedPosts
                    .isEmpty(),
                "it is still on the homeserver: shown again",
            )
            assertTrue(
                writer.own.value.sentTypedPostDeletes
                    .isEmpty(),
                "and kept in the index",
            )
            assertEquals(listOf("Couldn't delete the typed post: this sign-in does not allow typed posts"), messages)
        }

    @Test
    fun signedOutATypedPostNeedsTheSignInFirst() =
        runTest {
            account.value = AccountState.SignedOut()
            val writer = controller()

            assertTrue(writer.needsSignIn(WriteIntent.TypedPost))
        }

    @Test
    fun aWrittenRatingPersistsAcrossSwitchOffAndRestartAndDeletesFromStore() =
        runTest {
            signedIn()
            val firstRun = controller(typedPosts = true)
            firstRun.typedPost(target, TypedDraft.Rating(8, "Great coffee"))
            runCurrent()
            val rating =
                firstRun.own.value.typedPosts
                    .single()
            val uri = rating.uri!!
            assertEquals(listOf(rating), store.ratings())

            // App restarts with the switch off and homeserver unreachable: cached rating stays listed.
            val restartedOffline =
                WriteController(
                    writes = { writes },
                    store = store,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account =
                        MutableStateFlow(
                            AccountState.SignedIn(
                                AccountUser(ME, "Ada"),
                                CachedAccount(ME, "Ada", 500, emptyList(), emptyList()),
                                Connection.Offline,
                            ),
                        ),
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = false) },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { 2_000L },
                    webPages = NoWebPages,
                    pinakesServers = MutableStateFlow(emptyList()),
                )
            runCurrent()
            assertEquals(listOf(rating), restartedOffline.own.value.typedPosts)

            // Online restart with empty local store still lists it from /pub/social/v1/posts/ via ownRatings.
            store.replaceRatings(emptyList())
            writes.ownRatings = listOf(rating)
            writes.calls.clear()
            val restartedOnline = controller(typedPosts = false)
            assertEquals(listOf(rating), restartedOnline.own.value.typedPosts)
            assertTrue(writes.calls.any { it.startsWith("ownRatings(") })

            restartedOnline.deleteTypedPost(target, uri)
            runCurrent()
            assertTrue(
                restartedOnline.own.value.typedPosts
                    .isEmpty(),
            )
            assertTrue(store.ratings().isEmpty())
            assertTrue("deleteTyped($uri)" in writes.calls)
        }

    @Test
    fun typedPostNotifiesOnBuiltTrueWhenBuiltAndFalseWhenRefused() =
        runTest {
            signedIn()
            val writer = controller()
            var builtResult: Boolean? = null
            writer.typedPost(target, TypedDraft.Paid(true, listOf(PaidHow.Lightning))) { builtResult = it }
            runCurrent()
            assertEquals(true, builtResult)

            val signedOutWriter =
                WriteController(
                    writes = { writes },
                    store = store,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = MutableStateFlow(AccountState.SignedOut()),
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = true) },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { 1_000L },
                    webPages = NoWebPages,
                    pinakesServers = MutableStateFlow(emptyList()),
                )
            runCurrent()
            var refusedResult: Boolean? = null
            signedOutWriter.typedPost(target, TypedDraft.Paid(true, listOf(PaidHow.Lightning))) { refusedResult = it }
            runCurrent()
            assertFalse(refusedResult!!)
        }
}
