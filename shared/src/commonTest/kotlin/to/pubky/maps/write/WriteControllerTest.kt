package to.pubky.maps.write

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import to.pubky.maps.account.ARTICLE
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountSession
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.account.FakePubkyCore
import to.pubky.maps.account.FakeWebPagePlaces
import to.pubky.maps.account.HoldingDispatcher
import to.pubky.maps.account.MUSEUM
import to.pubky.maps.account.MemoryAccountCache
import to.pubky.maps.account.MemorySecretStore
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.SecretStore
import to.pubky.maps.account.SignInAgain
import to.pubky.maps.account.SignInStep
import to.pubky.maps.account.UNANSWERED
import to.pubky.maps.account.USER
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.Service
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.config.unopenableSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routes.PrivateRouteCache
import to.pubky.maps.routes.PrivateRouteRecord
import to.pubky.maps.status.ServiceHealth
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val ME = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
private const val OSM = "https://www.openstreetmap.org/node/270803095"
private const val UNREAD_OUTBOX =
    "Pubky Maps could not read your changes on this phone (IllegalStateException). It tries again soon; until then nothing is sent."
private const val GOOGLE = "https://maps.app.goo.gl/x1"
private val SCHOBER = GeoPoint(47.37159, 8.54531)
private const val SCHOBER_SUMMARY = "Café · Napfgasse 4, 8001 Zürich"
private const val TAGGED_COFFEE = "Tagged “coffee”. Public: anyone can read it and see that it is yours."

@OptIn(ExperimentalCoroutinesApi::class)
class WriteControllerTest {
    private val writes = FakePubkyWrites()
    private val store = MemoryWriteStore()
    private val phone = MemoryPhoneStore()
    private val files = MemoryOutboxFiles()
    private val covers = MemoryCollectionCoverStore()
    private val account = MutableStateFlow<AccountState>(AccountState.Loading)
    private var settings = AppSettings()
    private var accountRefreshes = 0

    /** What each account refresh asked for said: whether the homeserver answered just now. */
    private val refreshesAnswered = mutableListOf<Boolean>()
    private var webPages: WebPagePlaces = NoWebPages

    /** The Pinakes server list of the settings. */
    private val pinakes = MutableStateFlow(listOf("https://pinakes.example.org"))

    /** The Pinakes lists the controller follows: [pinakes] unless a test reads them from a settings file. */
    private var pinakesLists: Flow<List<String>> = pinakes

    /** The controller's `io` dispatcher (its disk work and calls into the core) when set. */
    private var diskDispatcher: CoroutineDispatcher? = null
    private val messages = mutableListOf<String>()
    private val actions = mutableListOf<WriteMessage>()
    private var clock = 1_000L
    private val target = WriteTarget(OSM, "Conditorei Schober", SCHOBER)

    private fun signedIn(
        connection: Connection = Connection.Online,
        tags: List<CachedTag> = emptyList(),
    ) {
        account.value = AccountState.SignedIn(AccountUser(ME, "Ada"), CachedAccount(ME, "Ada", 500, tags, emptyList()), connection)
    }

    private val cached: CachedAccount get() = (account.value as AccountState.SignedIn).cached

    /** Calls to the homeserver other than reading the lists. */
    private val sent: List<String> get() = writes.calls.filterNot { it.startsWith("lists(") }

    private fun TestScope.controller(
        writeStore: WriteStore = store,
        pubkyWrites: PubkyWrites = writes,
        outboxFiles: OutboxFiles = files,
        privateRouteCache: PrivateRouteCache? = null,
    ): WriteController {
        val controller =
            WriteController(
                writes = { pubkyWrites },
                store = writeStore,
                phone = phone,
                files = outboxFiles,
                account = account,
                updateAccount = { change ->
                    (account.value as? AccountState.SignedIn)?.let { account.value = it.copy(cached = change(it.cached)) }
                },
                refreshAccount = { answered ->
                    accountRefreshes++
                    refreshesAnswered += answered
                },
                settings = { settings },
                scope = backgroundScope,
                io = diskDispatcher ?: StandardTestDispatcher(testScheduler),
                now = { clock },
                webPages = webPages,
                pinakesServers = pinakesLists,
                covers = covers,
                privateRouteCache = privateRouteCache,
            )
        backgroundScope.launch {
            controller.messages.collect {
                messages += it.text
                actions += it
            }
        }
        runCurrent()
        return controller
    }

    @Test
    fun aTagShowsAtOnceThenGoesToTheHomeserverAndIntoTheCache() =
        runTest {
            signedIn()
            val writer = controller()
            val homeserver = CompletableDeferred<Unit>()
            writes.gate = homeserver

            writer.tag(target, "coffee")
            runCurrent()

            assertEquals(listOf(OwnTag(OSM, "coffee", pending = true)), writer.own.value.tags)
            assertEquals(1, writer.own.value.pending)
            assertEquals(listOf("tag($OSM, coffee)"), sent)

            homeserver.complete(Unit)
            runCurrent()

            assertEquals(emptyList(), store.outbox)
            assertEquals(listOf("coffee"), cached.tags.map { it.label })
            assertEquals(listOf(OwnTag(OSM, "coffee")), writer.own.value.tags)
            assertEquals(listOf(TAGGED_COFFEE), messages, "said with Undo")
        }

    @Test
    fun writesGoOnTheLinkTheUserHad() =
        runTest {
            signedIn()
            val writer = controller()
            val pasted = WriteTarget(GOOGLE, "Pasted place")

            writer.tag(pasted, "view")
            writer.post(pasted, "\u3000 Great view from the top.\u0085")
            writer.save(pasted)
            runCurrent()

            assertEquals(listOf("post($GOOGLE, Great view from the top.)"), writes.builds)
            assertEquals(
                listOf("tag($GOOGLE, view)", "put(/pub/social/v1/posts/P1/P1.json)", "save($GOOGLE)"),
                sent,
                "each write once, in order",
            )
            assertEquals("Pasted place", store.names[GOOGLE], "the name is kept for the Saved screen")
        }

    @Test
    fun removingATagDeletesItFromTheLinkItWasPutOn() =
        runTest {
            signedIn(tags = listOf(CachedTag("/pub/social/v1/tags/T.json", GOOGLE, "coffee", 1)))
            val writer = controller()

            writer.untag(target, links = setOf(OSM, GOOGLE), label = "coffee")
            runCurrent()

            assertEquals(listOf("untag($GOOGLE, coffee)"), sent)
            assertEquals(emptyList(), cached.tags)
        }

    @Test
    fun aWriteWithoutAConnectionWaitsInTheOutboxAndIsSentLater() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Network("no route to host")

            writer.tag(target, "coffee")
            runCurrent()

            assertEquals(1, store.outbox.size)
            assertEquals(listOf(OwnTag(OSM, "coffee", pending = true)), writer.own.value.tags, "it stays on screen")
            assertTrue(writer.own.value.offline)
            assertEquals(listOf(TAGGED_COFFEE, OFFLINE_MESSAGE), messages)

            advanceTimeBy(16.seconds)
            runCurrent()

            assertEquals(emptyList(), store.outbox)
            assertEquals(2, sent.size)
            assertFalse(writer.own.value.offline)
            assertEquals(listOf(TAGGED_COFFEE, OFFLINE_MESSAGE), messages, "said once")
        }

    @Test
    fun flushSendsAtOnceWhenThePhoneIsOnlineAgain() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Network("offline")
            writer.post(target, "Best espresso in town.")
            runCurrent()
            assertEquals(1, store.outbox.size)

            writer.flush()
            runCurrent()

            assertEquals(emptyList(), store.outbox)
            assertEquals(
                listOf("Best espresso in town."),
                writer.own.value.posts
                    .map { it.text },
            )
            assertEquals(
                "pubky://$ME/pub/social/v1/posts/P1",
                writer.own.value.posts
                    .single()
                    .uri,
            )
            // Sent again to the same path: a retry after a lost answer makes no second post.
            assertEquals(listOf("put(/pub/social/v1/posts/P1/P1.json)", "put(/pub/social/v1/posts/P1/P1.json)"), sent)
        }

    @Test
    fun aWriteTheHomeserverRefusesIsTakenBackWithAMessage() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Other("label: at most 20 characters")

            writer.tag(target, "coffee")
            runCurrent()

            assertEquals(emptyList(), writer.own.value.tags)
            assertEquals(emptyList(), store.outbox)
            assertEquals(listOf(TAGGED_COFFEE, "Couldn't add the tag “coffee”: label: at most 20 characters"), messages)
        }

    @Test
    fun anEndedSessionDropsTheWriteAndChecksTheAccount() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Auth("grant expired")

            writer.save(target)
            runCurrent()

            assertEquals(emptyList(), store.outbox)
            assertEquals(1, accountRefreshes)
            assertEquals(listOf(true), refreshesAnswered, "the homeserver answered: checked also while shown offline")
            assertEquals(listOf(SESSION_ENDED_MESSAGE), messages)
            assertFalse(
                writer.own.value
                    .forPlace(setOf(OSM))
                    .isSaved,
            )
        }

    @Test
    fun writesWaitWhileTheHomeserverIsUnreachable() =
        runTest {
            signedIn(Connection.Offline)
            val writer = controller()

            writer.tag(target, "coffee")
            runCurrent()
            assertEquals(emptyList(), sent)
            assertEquals(1, writer.own.value.pending)

            signedIn(Connection.Online)
            runCurrent()

            assertEquals(listOf("tag($OSM, coffee)"), sent)
            assertEquals(0, writer.own.value.pending)
        }

    @Test
    fun waitingIsUnknownUntilTheAccountAndItsOutboxAreRead() =
        runTest {
            store.enqueue(WriteOp.Tag(OSM, "cake"))
            val writer = controller()
            assertNull(writer.waiting.value, "a start that still restores the session knows nothing yet")

            signedIn(Connection.Offline)
            runCurrent()
            assertEquals(true, writer.waiting.value, "the outbox read at start waits")

            signedIn(Connection.Online)
            runCurrent()
            assertEquals(listOf("tag($OSM, cake)"), sent)
            assertEquals(false, writer.waiting.value)
        }

    @Test
    fun anOutboxThatCannotBeReadStillPublishesTheSignedInAccount() =
        runTest {
            val unreadable =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> = throw IllegalStateException("disk I/O error")
                }
            val writer = controller(writeStore = unreadable)
            signedIn()
            runCurrent()

            assertEquals(listOf(UNREAD_OUTBOX), messages, "a read that failed is not a change that was lost")
            assertEquals(ME, writer.privateRoutesAccount.value, "a Keep tap waits for this account, not for one that never comes")
            assertFalse(writer.accountSignedOut.value)
            assertNull(writer.waiting.value, "the account is known, while its unread outbox stays unknown")
        }

    @Test
    fun anOutboxThatCouldNotBeReadIsReadAgainAndSentBeforeWritesMadeMeanwhile() =
        runTest {
            var reads = 0
            var failReads = 2
            val flaky =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        reads++
                        if (failReads > 0) {
                            failReads--
                            error("disk I/O error")
                        }
                        return super.queue()
                    }
                }
            flaky.enqueue(WriteOp.Tag(OSM, "cake"))
            signedIn()
            val writer = controller(writeStore = flaky)
            assertEquals(1, reads)
            assertEquals(listOf(UNREAD_OUTBOX), messages)

            writer.tag(target, "coffee")
            runCurrent()
            assertEquals(emptyList(), sent, "nothing goes out before the older writes on disk")
            assertEquals(true, writer.waiting.value, "the new tag waits")

            advanceTimeBy(15.seconds)
            runCurrent()
            assertEquals(2, reads, "read again after a wait")
            assertEquals(emptyList(), sent)

            advanceTimeBy(29.seconds)
            runCurrent()
            assertEquals(2, reads, "the next wait is longer")
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(3, reads)
            assertEquals(listOf("tag($OSM, cake)", "tag($OSM, coffee)"), sent, "in the order they were made")
            assertEquals(emptyList(), flaky.outbox)
            assertEquals(false, writer.waiting.value)
            assertEquals(1, messages.count { it == UNREAD_OUTBOX }, "told once: $messages")

            advanceTimeBy(10.minutes)
            runCurrent()
            assertEquals(3, reads, "no read after one that worked")
        }

    @Test
    fun collectionsThatCouldNotBeReadHoldBackTheOutboxUntilTheyAre() =
        runTest {
            var failLists = true
            val flaky =
                object : MemoryWriteStore() {
                    override fun lists(): List<OwnList> {
                        if (failLists) {
                            failLists = false
                            error("disk I/O error")
                        }
                        return super.lists()
                    }
                }
            flaky.enqueue(WriteOp.Tag(OSM, "cake"))
            signedIn()
            val writer = controller(writeStore = flaky)
            writer.tag(target, "coffee")
            runCurrent()
            assertEquals(emptyList(), sent, "the outbox was read, the rest of the account not yet")
            assertEquals(listOf(UNREAD_OUTBOX), messages.take(1))

            advanceTimeBy(15.seconds)
            runCurrent()
            assertEquals(listOf("tag($OSM, cake)", "tag($OSM, coffee)"), sent)
        }

    @Test
    fun aReadDueForAnAccountThatSignedOutIsDropped() =
        runTest {
            var reads = 0
            val unreadable =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        reads++
                        error("disk I/O error")
                    }
                }
            signedIn()
            val writer = controller(writeStore = unreadable)
            assertEquals(1, reads)

            account.value = AccountState.SignedOut()
            runCurrent()
            advanceTimeBy(10.minutes)
            runCurrent()
            assertEquals(1, reads, "nothing of the signed-out account is read again")
            assertEquals(false, writer.waiting.value)
        }

    @Test
    fun theAppComingToTheFrontReadsAnUnreadOutboxAtOnce() =
        runTest {
            var failReads = true
            val flaky =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        check(!failReads) { "disk I/O error" }
                        return super.queue()
                    }
                }
            flaky.enqueue(WriteOp.Tag(OSM, "cake"))
            signedIn()
            val writer = controller(writeStore = flaky)
            writer.flush()
            runCurrent()
            assertEquals(emptyList(), sent)
            assertEquals(listOf(UNREAD_OUTBOX), messages, "a failed read again is not told again")

            failReads = false
            clock += 5_000L // a later return to the front, not the same moment
            writer.flush()
            runCurrent()
            assertEquals(listOf("tag($OSM, cake)"), sent)
            assertEquals(false, writer.waiting.value)
        }

    @Test
    fun theHomeserverComingBackReadsAnUnreadOutboxAtOnce() =
        runTest {
            var failReads = true
            var reads = 0
            val flaky =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        reads++
                        check(!failReads) { "disk I/O error" }
                        return super.queue()
                    }
                }
            flaky.enqueue(WriteOp.Tag(OSM, "cake"))
            signedIn(Connection.Offline)
            val writer = controller(writeStore = flaky)
            runCurrent()
            assertEquals(1, reads)
            assertEquals(listOf(UNREAD_OUTBOX), messages)

            account.value = (account.value as AccountState.SignedIn).copy(refreshing = true)
            runCurrent()
            assertEquals(1, reads, "a state that is still offline reads nothing at once")

            clock += 5_000L // the homeserver is reached a while after the start, not with it
            signedIn(Connection.Online)
            runCurrent()
            assertEquals(2, reads, "the homeserver reached again reads the outbox at once, not at the 15 s retry")
            account.value = (account.value as AccountState.SignedIn).copy(refreshing = true)
            runCurrent()
            assertEquals(2, reads, "a state that stays online does not read the failing disk again")
            assertEquals(emptyList(), sent)
            assertEquals(listOf(UNREAD_OUTBOX), messages, "a failed read again is not told again")

            failReads = false
            clock += 5_000L // the homeserver lost and reached again later, not the same moment
            signedIn(Connection.Offline)
            runCurrent()
            signedIn(Connection.Online)
            runCurrent()
            assertEquals(3, reads)
            assertEquals(listOf("tag($OSM, cake)"), sent)
            assertEquals(false, writer.waiting.value)
        }

    @Test
    fun aFailingDiskIsReadOnceForTwoTriggersThatComeTogether() =
        runTest {
            var failReads = true
            var reads = 0
            val flaky =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        reads++
                        check(!failReads) { "disk I/O error" }
                        return super.queue()
                    }
                }
            flaky.enqueue(WriteOp.Tag(OSM, "cake"))
            signedIn(Connection.Offline)
            val writer = controller(writeStore = flaky)
            runCurrent()
            assertEquals(1, reads, "the read at start fails; the next retry is due in 15 s")
            clock += 300L
            writer.flush()
            runCurrent()
            assertEquals(1, reads, "the app coming to the front right after the start does not read the failing disk again")

            // The phone comes online: flush reads at once, then the account turns Online once the homeserver answered.
            clock += 10_000L
            advanceTimeBy(10.seconds)
            writer.flush()
            runCurrent()
            assertEquals(2, reads, "flush reads at once, and fails again: the next retry is due in 30 s")
            clock += 4_000L
            advanceTimeBy(4.seconds)
            signedIn(Connection.Online)
            runCurrent()
            assertEquals(2, reads, "turning Online 4 s after flush does not read the failing disk again")
            advanceTimeBy(25.seconds)
            runCurrent()
            assertEquals(2, reads)
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(3, reads, "the retry stays one step on (30 s after flush), not two (1 min)")

            // The other order: Online first, flush right after it.
            clock += 60_000L
            signedIn(Connection.Offline)
            runCurrent()
            signedIn(Connection.Online)
            runCurrent()
            assertEquals(4, reads, "turning Online reads at once")
            clock += 400L
            writer.flush()
            runCurrent()
            assertEquals(4, reads, "flush right after turning Online does not read the failing disk again")

            // Later the disk works: the next flush reads and sends.
            failReads = false
            clock += 5_000L
            writer.flush()
            runCurrent()
            assertEquals(5, reads)
            assertEquals(listOf("tag($OSM, cake)"), sent)
            assertEquals(listOf(UNREAD_OUTBOX), messages, "the failing disk is told once")
            assertEquals(false, writer.waiting.value)
        }

    @Test
    fun aSwitchWhoseOutboxCannotBeReadSendsNothingOfTheEarlierAccount() =
        runTest {
            val other = "o1aba5m5ry7dbsdcr7b3fpmwnsbo6c56yq3kf4kyfd5rbkzjbiay"
            var failQueue = false
            val switching =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        check(!failQueue) { "disk I/O error" }
                        return super.queue()
                    }
                }
            switching.enqueue(WriteOp.Tag(OSM, "cake"))
            val writer = controller(writeStore = switching)
            signedIn(Connection.Offline)
            runCurrent()
            assertEquals(true, writer.waiting.value, "the first account's tag waits for a connection")

            failQueue = true

            fun otherAccount(connection: Connection) =
                AccountState.SignedIn(AccountUser(other, "Bo"), CachedAccount(other, "Bo", 500, emptyList(), emptyList()), connection)
            account.value = otherAccount(Connection.Offline)
            runCurrent()
            assertEquals(other, writer.privateRoutesAccount.value, "private routes follow the new account")
            assertNull(writer.waiting.value, "the earlier account's outbox is gone, while the new one's unread outbox stays unknown")

            account.value = otherAccount(Connection.Online)
            runCurrent()
            assertEquals(emptyList(), sent, "the earlier account's tag never goes out under the new pubky")
        }

    @Test
    fun signInAgainDoesNotSignOutOrDeleteWhenReadingTheOutboxFailed() =
        runTest {
            val core = FakePubkyCore()
            val secrets = MemorySecretStore()
            val cache = MemoryAccountCache()
            var typedPosts = false
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountController =
                AccountController(
                    createCore = { core },
                    secrets = secrets,
                    cache = cache,
                    health = ServiceHealth(),
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { clock },
                    webPages = webPages,
                    typedPosts = { typedPosts },
                )
            accountController.start()
            accountController.onForeground()
            val link = async { accountController.signIn() }
            runCurrent()
            link.await()
            core.signInSteps.trySend(Result.success(SignInStep.SignedIn(AccountSession(USER, "homeserver"), "grant-secret")))
            runCurrent()

            val unreadStore =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> = throw IllegalStateException("disk I/O error")
                }
            unreadStore.enqueue(WriteOp.Tag(OSM, "cake"))
            val writer =
                WriteController(
                    writes = { writes },
                    store = unreadStore,
                    phone = phone,
                    files = files,
                    account = accountController.state,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { settings },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { clock },
                    webPages = webPages,
                    pinakesServers = pinakesLists,
                    covers = covers,
                )
            runCurrent()
            assertNull(writer.waiting.value)

            typedPosts = true
            val result = async { accountController.signInAgain { writer.writesWaiting() } }
            runCurrent()

            assertEquals(SignInAgain.WritesWaiting, result.await())
            assertTrue(accountController.state.value is AccountState.SignedIn, "still signed in")
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION], "session secret kept")
            assertNotNull(cache.stored, "account cache kept")
            assertEquals(1, unreadStore.outbox.size, "unread outbox write kept")
            assertEquals(listOf(false), core.signInsTypedPosts, "no new sign-in started")
        }

    @Test
    fun aQueuedFlushReadForAnAccountAlreadySwitchingAwayDoesNotDeleteTheNextAccountsCovers() =
        runTest {
            val other = "o1aba5m5ry7dbsdcr7b3fpmwnsbo6c56yq3kf4kyfd5rbkzjbiay"
            val otherCover = "pubky://$other/priv/pubky.maps/covers/C1.jpg"
            var failLists = true
            var reads = 0
            val switching =
                object : MemoryWriteStore() {
                    override fun lists(): List<OwnList> {
                        reads++
                        check(!failLists) { "disk I/O error" }
                        return super.lists()
                    }
                }
            val writer = controller(writeStore = switching)
            signedIn(Connection.Offline)
            runCurrent()
            assertEquals(1, reads)

            failLists = false
            switching.putPendingCoverDelete(otherCover)
            writer.flush()
            account.value =
                AccountState.SignedIn(
                    AccountUser(other, "Bo"),
                    CachedAccount(other, "Bo", 500, emptyList(), emptyList()),
                    Connection.Online,
                )
            runCurrent()

            assertEquals(2, reads, "flush for the outgoing account must not read again")
            assertTrue("deleteFile($otherCover)" in writes.calls, "B's cover delete must remain for B to delete: ${writes.calls}")
            assertEquals(emptySet(), switching.coverDeletes)
        }

    @Test
    fun aQueuedFlushReadForAnAccountAlreadySigningOutDoesNotRun() =
        runTest {
            var failLists = true
            var reads = 0
            val flaky =
                object : MemoryWriteStore() {
                    override fun lists(): List<OwnList> {
                        reads++
                        check(!failLists) { "disk I/O error" }
                        return super.lists()
                    }
                }
            val writer = controller(writeStore = flaky)
            signedIn(Connection.Offline)
            runCurrent()
            assertEquals(1, reads)

            failLists = false
            writer.flush()
            account.value = (account.value as AccountState.SignedIn).copy(signingOut = true)
            runCurrent()

            assertEquals(1, reads, "flush for an account that is signing out must not read again")
        }

    @Test
    fun aQueuedCameOnlineReadForAnAccountAlreadySwitchingAwayDoesNotDeleteTheNextAccountsCovers() =
        runTest {
            val other = "o1aba5m5ry7dbsdcr7b3fpmwnsbo6c56yq3kf4kyfd5rbkzjbiay"
            val otherCover = "pubky://$other/priv/pubky.maps/covers/C1.jpg"
            val held = HoldingDispatcher(StandardTestDispatcher(testScheduler))
            diskDispatcher = held
            var failLists = true
            var reads = 0
            val switching =
                object : MemoryWriteStore() {
                    override fun lists(): List<OwnList> {
                        reads++
                        check(!failLists) { "disk I/O error" }
                        return super.lists()
                    }
                }
            val writer = controller(writeStore = switching)
            signedIn(Connection.Offline)
            runCurrent()
            assertEquals(1, reads)

            held.holding = true
            writer.tag(target, "hold")
            runCurrent()
            signedIn(Connection.Online)
            runCurrent()

            failLists = false
            switching.putPendingCoverDelete(otherCover)
            account.value =
                AccountState.SignedIn(
                    AccountUser(other, "Bo"),
                    CachedAccount(other, "Bo", 500, emptyList(), emptyList()),
                    Connection.Online,
                )
            held.release()
            runCurrent()

            assertEquals(2, reads, "cameOnline for the outgoing account must not read again")
            assertTrue("deleteFile($otherCover)" in writes.calls, "B's cover delete must remain for B to delete: ${writes.calls}")
            assertEquals(emptySet(), switching.coverDeletes)
        }

    @Test
    fun aQueuedTimerReadForAnAccountAlreadySwitchingAwayDoesNotDeleteTheNextAccountsCovers() =
        runTest {
            val other = "o1aba5m5ry7dbsdcr7b3fpmwnsbo6c56yq3kf4kyfd5rbkzjbiay"
            val otherCover = "pubky://$other/priv/pubky.maps/covers/C1.jpg"
            val held = HoldingDispatcher(StandardTestDispatcher(testScheduler))
            diskDispatcher = held
            var failLists = true
            var reads = 0
            val switching =
                object : MemoryWriteStore() {
                    override fun lists(): List<OwnList> {
                        reads++
                        check(!failLists) { "disk I/O error" }
                        return super.lists()
                    }
                }
            val writer = controller(writeStore = switching)
            signedIn(Connection.Offline)
            runCurrent()
            assertEquals(1, reads)

            held.holding = true
            writer.tag(target, "hold")
            runCurrent()
            advanceTimeBy(15.seconds)
            runCurrent()

            failLists = false
            switching.putPendingCoverDelete(otherCover)
            account.value =
                AccountState.SignedIn(
                    AccountUser(other, "Bo"),
                    CachedAccount(other, "Bo", 500, emptyList(), emptyList()),
                    Connection.Online,
                )
            held.release()
            runCurrent()

            assertEquals(2, reads, "timer retry for the outgoing account must not read again")
            assertTrue("deleteFile($otherCover)" in writes.calls, "B's cover delete must remain for B to delete: ${writes.calls}")
            assertEquals(emptySet(), switching.coverDeletes)
        }

    @Test
    fun aHalfReadOutboxOnFlushPublishesWaitingAndOwnQueue() =
        runTest {
            var failQueue = true
            val failLists = true
            val flaky =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        check(!failQueue) { "disk I/O error" }
                        return super.queue()
                    }

                    override fun lists(): List<OwnList> {
                        check(!failLists) { "disk I/O error" }
                        return super.lists()
                    }
                }
            flaky.enqueue(WriteOp.Tag(OSM, "cake"))
            signedIn()
            val writer = controller(writeStore = flaky)
            assertNull(writer.waiting.value)

            failQueue = false
            clock += 5_000L // the app comes to the front later, not with the start
            writer.flush()
            runCurrent()

            assertEquals(true, writer.waiting.value, "waiting must become true once the outbox was read, even when lists() fails")
            assertEquals(listOf(OwnTag(OSM, "cake", pending = true)), writer.own.value.tags)
        }

    @Test
    fun aHalfReadOutboxOnRetryTimerPublishesWaitingAndEmptyOutboxAllowsSignInAgain() =
        runTest {
            var failQueue = true
            var failLists = true
            val flaky =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        check(!failQueue) { "disk I/O error" }
                        return super.queue()
                    }

                    override fun lists(): List<OwnList> {
                        check(!failLists) { "disk I/O error" }
                        return super.lists()
                    }
                }
            flaky.enqueue(WriteOp.Tag(OSM, "cake"))
            signedIn()
            val writer = controller(writeStore = flaky)
            assertNull(writer.waiting.value)

            failQueue = false
            advanceTimeBy(15.seconds)
            runCurrent()

            assertEquals(true, writer.waiting.value, "waiting must become true on retry once the outbox was read")
            assertEquals(listOf(OwnTag(OSM, "cake", pending = true)), writer.own.value.tags)

            failLists = false
            advanceTimeBy(30.seconds)
            runCurrent()
            assertEquals(listOf("tag($OSM, cake)"), sent)
            assertEquals(false, writer.waiting.value)

            // Empty outbox after an earlier queue failure: flush half-read sets waiting = false too.
            failQueue = true
            failLists = true
            account.value = AccountState.SignedOut()
            runCurrent()
            signedIn()
            runCurrent()
            assertNull(writer.waiting.value)

            failQueue = false
            clock += 5_000L // the app comes to the front later, not with the start
            writer.flush()
            runCurrent()
            assertEquals(false, writer.waiting.value, "empty outbox read on half-failed retry must publish false")
        }

    @Test
    fun aQueuedWriteForOneAccountIsNotSentWhenTheLiveAccountSwitchesBeforeItsDataLoads() =
        runTest {
            val other = "o1aba5m5ry7dbsdcr7b3fpmwnsbo6c56yq3kf4kyfd5rbkzjbiay"
            val held = HoldingDispatcher(StandardTestDispatcher(testScheduler))
            diskDispatcher = held
            val accountQueues =
                mutableMapOf(
                    ME to listOf(WriteOp.Tag(OSM, "cake")),
                    other to listOf(WriteOp.Tag(OSM, "tea")),
                )
            val perAccountStore =
                object : MemoryWriteStore() {
                    override fun queue(): List<QueuedOp> {
                        outbox.clear()
                        val key = (account.value as? AccountState.SignedIn)?.user?.publicKey
                        accountQueues[key].orEmpty().forEach { enqueue(it) }
                        return super.queue()
                    }
                }
            val writer = controller(writeStore = perAccountStore)
            signedIn(Connection.Offline)
            runCurrent()
            assertEquals(true, writer.waiting.value)
            assertEquals(emptyList(), sent)

            // Live account switches to B (Online) after flush() is queued and before accountChanged(B)
            // runs; hold B's disk load so we also check nothing went out before B loaded.
            held.holding = true
            writer.flush()
            account.value =
                AccountState.SignedIn(
                    AccountUser(other, "Bo"),
                    CachedAccount(other, "Bo", 500, emptyList(), emptyList()),
                    Connection.Online,
                )
            runCurrent()

            assertEquals(emptyList(), sent, "A's tag must not go out under B's live session")

            held.release()
            runCurrent()

            assertEquals(listOf("tag($OSM, tea)"), sent, "only B's own queued write goes out once B is loaded")
        }

    @Test
    fun cancellingDuringAccountLoadDoesNotPublishTheNewAccount() =
        runTest {
            val held = HoldingDispatcher(StandardTestDispatcher(testScheduler))
            val controllerScope = CoroutineScope(backgroundScope.coroutineContext + Job())
            val writer =
                WriteController(
                    writes = { writes },
                    store = store,
                    phone = phone,
                    files = files,
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { settings },
                    scope = controllerScope,
                    io = held,
                    now = { clock },
                    webPages = webPages,
                    pinakesServers = pinakesLists,
                    covers = covers,
                )
            runCurrent()
            assertNull(writer.privateRoutesAccount.value)
            assertFalse(writer.accountSignedOut.value)

            held.holding = true
            signedIn()
            runCurrent()
            assertTrue(held.held > 0, "loadAccount is suspended reading the outbox")

            controllerScope.cancel()
            held.release()
            runCurrent()

            assertNull(writer.privateRoutesAccount.value, "cancelled switch must not advance privateRoutesAccount")
            assertFalse(writer.accountSignedOut.value)
        }

    @Test
    fun waitingFollowsTheOutboxAndEndsWithASignOut() =
        runTest {
            signedIn()
            val writer = controller()
            assertEquals(false, writer.waiting.value)
            writes.failures += CoreFailure.Network("offline")

            writer.tag(target, "coffee")
            runCurrent()
            assertEquals(true, writer.waiting.value, "a write without a connection waits")

            account.value = (account.value as AccountState.SignedIn).copy(signingOut = true)
            runCurrent()
            assertEquals(false, writer.waiting.value, "a signed-out outbox is never sent")

            account.value = AccountState.SignedOut()
            runCurrent()
            assertEquals(false, writer.waiting.value)
        }

    @Test
    fun aFailingPhotoCleanupNeitherStopsSignInNorSignOutCleanupNorTellsOfALostChange() =
        runTest {
            val stuckFiles =
                object : OutboxFiles {
                    val kept = mutableListOf<Set<String>>()

                    override fun write(bytes: ByteArray): String = error("not written here")

                    override fun read(path: String): ByteArray? = null

                    override fun delete(path: String) {}

                    override fun deleteAllBut(keep: Set<String>) {
                        kept += keep
                        error("photo folder unreadable")
                    }
                }
            val routeCache =
                object : PrivateRouteCache {
                    var clears = 0

                    override fun read(): List<PrivateRouteRecord> = emptyList()

                    override fun replace(routes: List<PrivateRouteRecord>) {}

                    override fun put(route: PrivateRouteRecord) {}

                    override fun delete(uri: String) {}

                    override fun clear() {
                        clears++
                    }
                }
            val unusedCover = "pubky://$ME/priv/pubky.maps/covers/OLD.jpg"
            store.putPendingCoverDelete(unusedCover)
            signedIn()
            val writer = controller(outboxFiles = stuckFiles, privateRouteCache = routeCache)
            assertEquals(listOf(emptySet()), stuckFiles.kept, "nothing is queued, so no photo is kept")
            assertTrue(
                "deleteFile($unusedCover)" in writes.calls,
                "the account goes on loading after the photo cleanup failed: ${writes.calls}",
            )
            covers.writeAccountCover("pubky://$ME/priv/pubky.maps/covers/KEPT.jpg", byteArrayOf(1))

            account.value = AccountState.SignedOut()
            runCurrent()

            assertEquals(2, stuckFiles.kept.size, "the sign-out deletes the photos again")
            assertTrue(covers.accountCovers.isEmpty(), "the signed-out account's covers leave the phone")
            assertEquals(1, routeCache.clears, "the signed-out account's private routes leave the phone")
            assertTrue(writer.accountSignedOut.value)
            assertEquals(emptyList(), messages, "no change of the user's was lost")
        }

    @Test
    fun aFailingPhotoCleanupKeepsTheQueuedPhotoAndSendsIt() =
        runTest {
            val stuckFiles =
                object : OutboxFiles {
                    val disk = MemoryOutboxFiles()
                    val kept = mutableListOf<Set<String>>()

                    override fun write(bytes: ByteArray): String = disk.write(bytes)

                    override fun read(path: String): ByteArray? = disk.read(path)

                    override fun delete(path: String) = disk.delete(path)

                    // Deletes what it was not told to keep, then fails.
                    override fun deleteAllBut(keep: Set<String>) {
                        kept += keep
                        disk.deleteAllBut(keep)
                        error("photo folder unreadable")
                    }
                }
            val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1)
            val queued = stuckFiles.write(photo)
            val leftOver = stuckFiles.write(byteArrayOf(2))
            store.enqueue(
                WriteOp.Photo(
                    place = OSM,
                    file = queued,
                    caption = "Queued photo",
                    at = 50L,
                    filePath = "/pub/social/v1/files/QUEUED.jpg",
                    path = "/pub/social/v1/posts/QUEUED/QUEUED.json",
                    uri = "pubky://$ME/pub/social/v1/posts/QUEUED",
                    json = "{}",
                ),
            )
            signedIn()
            controller(outboxFiles = stuckFiles)

            assertEquals(listOf(setOf(queued)), stuckFiles.kept, "the sign-in cleanup keeps the queued photo")
            assertNull(stuckFiles.read(leftOver), "the cleanup deleted the unqueued photo before it failed")
            assertEquals(
                listOf("putFile(/pub/social/v1/files/QUEUED.jpg)", "put(/pub/social/v1/posts/QUEUED/QUEUED.json)"),
                sent,
                "the queued photo goes out after the failed cleanup",
            )
            assertContentEquals(photo, writes.photos.single(), "with its own bytes")
            assertEquals(emptyList(), store.outbox)
            assertEquals(emptyList(), messages, "no change of the user's was lost")
        }

    @Test
    fun theOutboxIsSentAfterTheAppStartsAgain() =
        runTest {
            store.enqueue(WriteOp.Tag(OSM, "cake"))
            store.enqueue(WriteOp.Unsave(GOOGLE))
            signedIn()

            controller()

            assertEquals(listOf("tag($OSM, cake)", "unsave($GOOGLE)"), sent)
            assertEquals(emptyList(), store.outbox)
        }

    @Test
    fun savedPlacesKeptOnThePhoneNeverGoToTheHomeserverAndNeedNoSignIn() =
        runTest {
            settings = AppSettings().withStorage(DataKind.SavedPlaces, StorageChoice.PhoneOnly)
            account.value = AccountState.SignedOut()
            val writer = controller()
            assertFalse(writer.needsSignIn(WriteIntent.Save))

            writer.save(target)
            runCurrent()

            assertEquals(listOf(PhoneSaved(OSM, "Conditorei Schober", 1_000L, SCHOBER)), phone.data.saved)
            assertEquals(
                listOf(SavedEntry(OSM, Kept.Phone, "Conditorei Schober", point = SCHOBER, savedAt = 1_000L)),
                writer.own.value.saved,
            )
            assertEquals(emptyList(), writes.calls)

            writer.unsave(target, setOf(OSM))
            runCurrent()
            assertEquals(emptyList(), phone.data.saved)
            assertEquals(emptyList(), writes.calls)
        }

    @Test
    fun savedPlacesGoPrivatelyToTheHomeserverByDefault() =
        runTest {
            account.value = AccountState.SignedOut()
            val writer = controller()
            assertTrue(writer.needsSignIn(WriteIntent.Save), "the default keeps saved places on the homeserver")

            signedIn()
            runCurrent()
            writer.save(target)
            runCurrent()

            assertEquals(listOf("save($OSM)"), sent)
            assertEquals(listOf(OSM), cached.bookmarks.map { it.place })
            assertEquals(
                Kept.Private,
                writer.own.value.saved
                    .single()
                    .kept,
            )
            assertEquals(emptyList(), phone.data.saved)
        }

    @Test
    fun aPointSavedFromItsOwnPageIsKeptAsOneOnThePhoneUntilSavedFromAnotherPage() =
        runTest {
            signedIn()
            val writer = controller()
            runCurrent()
            val pin = GeoPoint(47.37031, 8.55601)
            val home = WriteTarget("geo:47.37031,8.55601", "Home", pin, pointPage = true)

            // A dropped pin saved on the homeserver: the phone keeps that it is the user's own point.
            writer.save(home)
            runCurrent()
            assertEquals(listOf("save(geo:47.37031,8.55601)"), sent)
            assertEquals(setOf("geo:47.37031,8.55601"), phone.data.pointPlaces)
            assertEquals(setOf("geo:47.37031,8.55601"), writer.own.value.pointPlaces)
            assertEquals(
                SavedEntry("geo:47.37031,8.55601", Kept.Private, "Home", point = pin, pointPage = true, savedAt = 1_000L),
                writer.own.value.saved
                    .single(),
            )
            // Put in a phone list from its page too, and added to it; also after a sign-out and the next start.
            writer.createList(WriteTarget("geo:47.36,8.55", null, pointPage = true), "Walks", Kept.Phone)
            runCurrent()
            val walks =
                writer.own.value.lists
                    .single()
            writer.addToList(WriteTarget("geo:47.35,8.54", null, pointPage = true), walks)
            runCurrent()
            assertEquals(setOf("geo:47.37031,8.55601", "geo:47.36,8.55", "geo:47.35,8.54"), phone.data.pointPlaces)
            writer.removeFromList(WriteTarget("geo:47.35,8.54", null, pointPage = true), setOf("geo:47.35,8.54"), walks)
            runCurrent()
            account.value = AccountState.SignedOut()
            runCurrent()
            assertEquals(
                setOf("geo:47.37031,8.55601", "geo:47.36,8.55", "geo:47.35,8.54"),
                controller()
                    .also { runCurrent() }
                    .own.value.pointPlaces,
                "a place taken out of a list keeps its mark: it may still be saved",
            )

            // The same link saved again from a public page (a link from another app, Pinakes): read as a link again.
            signedIn()
            runCurrent()
            writer.save(WriteTarget("geo:47.37031,8.55601", "Kunsthalle", pin))
            runCurrent()
            assertEquals(setOf("geo:47.36,8.55", "geo:47.35,8.54"), phone.data.pointPlaces)
            assertEquals(
                false,
                writer.own.value.saved
                    .single()
                    .pointPage,
            )
            // Places that are no geo: link are never kept as points.
            writer.save(target.copy(pointPage = true))
            runCurrent()
            assertEquals(setOf("geo:47.36,8.55", "geo:47.35,8.54"), phone.data.pointPlaces)
        }

    @Test
    fun theSavedPageOpensOnlyAPointSavedFromItsOwnPageWithoutAskingAnyServer() =
        runTest {
            signedIn()
            val writer = controller()
            runCurrent()
            // A dropped pin saved from its page, and a geo: link from another app saved from its public page.
            writer.save(WriteTarget("geo:47.37031,8.55601", "Home", pointPage = true))
            writer.save(WriteTarget("geo:47.36,8.55", "Kunsthalle"))
            writer.createList(WriteTarget("geo:47.35,8.54", null, pointPage = true), "Walks", Kept.Phone)
            runCurrent()
            val own = writer.own.value

            val home = savedPagePoint("geo:47.37031,8.55601", "Home", own)
            assertEquals(PlaceSource.Coordinates, home?.source)
            assertEquals("Home", home?.name)
            assertEquals(GeoPoint(47.37031, 8.55601), home?.point)
            assertEquals(PlaceSource.Coordinates, savedPagePoint("geo:47.35,8.54", "Bench", own)?.source, "a list entry too")
            assertNull(savedPagePoint("geo:47.36,8.55", "Kunsthalle", own), "a public geo: place is read as its link is")
            assertNull(savedPagePoint(target.uri, target.name, own))
        }

    @Test
    fun aHomeserverSaveKeepsWhereThePlaceIsForItsPinAndReadsItBackAtTheNextStart() =
        runTest {
            signedIn()
            val writer = controller()
            runCurrent()

            // Opened from a link the core spells otherwise; the homeserver's bookmark comes back as the core spells it.
            writer.save(WriteTarget("https://osm.org/node/270803095", "Conditorei Schober", SCHOBER))
            runCurrent()

            assertEquals(listOf(OSM), cached.bookmarks.map { it.place })
            assertEquals(mapOf(OSM to SCHOBER), store.points())
            assertEquals(
                SCHOBER,
                writer.own.value.saved
                    .single()
                    .point,
            )

            // The next start reads the stored point and name for the bookmark the cache now has.
            val next = controller()
            runCurrent()
            assertEquals(
                SavedEntry(OSM, Kept.Private, "Conditorei Schober", point = SCHOBER, savedAt = 1_000L),
                next.own.value.saved
                    .single(),
            )
        }

    @Test
    fun aSaveKeepsWhatAndWhereThePlaceIsForTheSavedPageAndReadsItBackAtTheNextStart() =
        runTest {
            signedIn()
            val writer = controller()
            runCurrent()

            writer.save(WriteTarget("https://osm.org/node/270803095", "Conditorei Schober", SCHOBER, summary = SCHOBER_SUMMARY))
            runCurrent()

            assertEquals(mapOf(OSM to KeptSummary(SCHOBER_SUMMARY)), store.summaries(), "as the core spells the place")
            assertEquals(
                SCHOBER_SUMMARY,
                writer.own.value.saved
                    .single()
                    .summary,
            )
            val next = controller()
            runCurrent()
            assertEquals(
                SavedEntry(OSM, Kept.Private, "Conditorei Schober", point = SCHOBER, summary = SCHOBER_SUMMARY, savedAt = 1_000L),
                next.own.value.saved
                    .single(),
            )
        }

    @Test
    fun aPlaceSavedOnThePhoneKeepsWhatAndWhereItIs() =
        runTest {
            settings = AppSettings().withStorage(DataKind.SavedPlaces, StorageChoice.PhoneOnly)
            account.value = AccountState.SignedOut()
            val writer = controller()

            writer.save(target.copy(summary = SCHOBER_SUMMARY))
            runCurrent()

            assertEquals(listOf(PhoneSaved(OSM, "Conditorei Schober", 1_000L, SCHOBER, summary = SCHOBER_SUMMARY)), phone.data.saved)
            assertEquals(SCHOBER_SUMMARY, writer.own.value.summaries[OSM], "list entries read it too")
        }

    @Test
    fun aSavedPlaceWithNoSummaryKeepsTheOneItsPageShowsAndAKeptOneStays() =
        runTest {
            // Saved before its card loaded, or on another device.
            phone.data = PhoneData(saved = listOf(PhoneSaved(OSM, "Schober", 7L, SCHOBER)))
            account.value =
                AccountState.SignedIn(
                    AccountUser(ME, "Ada"),
                    CachedAccount(ME, "Ada", 500, emptyList(), listOf(CachedBookmark("/b/1", OSM))),
                    Connection.Online,
                )
            val writer = controller()

            writer.remember(target.copy(summary = SCHOBER_SUMMARY), setOf(OSM))
            writer.remember(WriteTarget(GOOGLE, "Not mine", SCHOBER, summary = "Bar · Somewhere"), setOf(GOOGLE))
            runCurrent()

            assertEquals(
                listOf(SCHOBER_SUMMARY, SCHOBER_SUMMARY),
                writer.own.value.saved
                    .map { it.summary },
                "on the phone and on the homeserver",
            )
            assertEquals(mapOf(OSM to KeptSummary(SCHOBER_SUMMARY)), store.summaries(), "a place not the user's keeps nothing")

            // A page with less to say (offline, no card) does not replace what was kept.
            writer.remember(target.copy(summary = "Altstadt, Zürich", summaryPartial = true), setOf(OSM))
            runCurrent()
            assertEquals(
                listOf(SCHOBER_SUMMARY, SCHOBER_SUMMARY),
                writer.own.value.saved
                    .map { it.summary },
            )
            assertEquals(
                SCHOBER_SUMMARY,
                phone.data.saved
                    .single()
                    .summary,
            )
            assertEquals(emptyList(), sent, "nothing goes to the homeserver")
        }

    @Test
    fun aSummaryTakenWithoutPinakesIsReplacedByTheOneOfAPageWithACard() =
        runTest {
            phone.data = PhoneData(saved = listOf(PhoneSaved(OSM, "Schober", 7L, SCHOBER)))
            signedIn()
            val writer = controller()
            runCurrent()
            val offline = target.copy(summary = "Café · Altstadt, Zürich", summaryPartial = true)

            // Saved while Pinakes could not be reached: the district and town are all the page had.
            writer.save(offline)
            writer.remember(offline, setOf(OSM))
            runCurrent()
            assertEquals(mapOf(OSM to KeptSummary("Café · Altstadt, Zürich", partial = true)), store.summaries())
            assertEquals(
                PhoneSaved(OSM, "Schober", 7L, SCHOBER, "Café · Altstadt, Zürich", summaryPartial = true),
                phone.data.saved.single(),
            )

            // Opened again online: the card's address replaces it, on the phone and on the homeserver.
            writer.remember(target.copy(summary = SCHOBER_SUMMARY), setOf(OSM))
            runCurrent()
            assertEquals(mapOf(OSM to KeptSummary(SCHOBER_SUMMARY)), store.summaries())
            assertEquals(PhoneSaved(OSM, "Schober", 7L, SCHOBER, SCHOBER_SUMMARY), phone.data.saved.single())
            assertEquals(
                listOf(SCHOBER_SUMMARY, SCHOBER_SUMMARY),
                writer.own.value.saved
                    .map { it.summary },
            )

            // A later offline page does not take the full line back.
            writer.remember(offline, setOf(OSM))
            runCurrent()
            assertEquals(mapOf(OSM to KeptSummary(SCHOBER_SUMMARY)), store.summaries())
            assertEquals(
                SCHOBER_SUMMARY,
                phone.data.saved
                    .single()
                    .summary,
            )
        }

    @Test
    fun aHomeSaveUnsavedAndSavedAgainOnlineGetsTheFullSummary() =
        runTest {
            signedIn()
            val writer = controller()
            runCurrent()

            writer.save(target.copy(summary = "Café · Altstadt, Zürich", summaryPartial = true))
            runCurrent()
            writer.unsave(target, setOf(OSM))
            runCurrent()
            writer.save(target.copy(summary = SCHOBER_SUMMARY))
            runCurrent()

            assertEquals(mapOf(OSM to KeptSummary(SCHOBER_SUMMARY)), store.summaries())
            assertEquals(
                SCHOBER_SUMMARY,
                writer.own.value.saved
                    .single()
                    .summary,
            )
        }

    @Test
    fun aListedPlaceKeepsTheSummaryItsPageShowsAndALaterWriteDoesNotReplaceIt() =
        runTest {
            val listed = OwnList("pubky://me/pub/social/v1/posts/L1", Kept.Public, "Coffee", listOf(OSM))
            store.stored = listOf(listed)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), unreadPostIds = listOf("L1")),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            // Added to the list from the Add to list page, whose target carries no summary: the page fills it.
            writer.remember(target.copy(summary = SCHOBER_SUMMARY), setOf(OSM))
            runCurrent()
            assertEquals(SCHOBER_SUMMARY, writer.own.value.summaries[OSM], "the list entry says what and where it is")
            assertEquals(SCHOBER, writer.own.value.points[OSM], "and where it is, for the collection's GPX file")
            assertEquals(mapOf(OSM to SCHOBER), store.points())

            // Tagged later from a page with less to say (offline, no card).
            writer.tag(target.copy(summary = "Altstadt, Zürich", summaryPartial = true), "cake")
            runCurrent()
            assertEquals(mapOf(OSM to KeptSummary(SCHOBER_SUMMARY)), store.summaries())
        }

    @Test
    fun aSavedPlaceWithNoNameOrPointKeepsThoseItsPageShows() =
        runTest {
            // Saved and tagged on another device: the homeserver's bookmark and tag alone.
            val tagged = "https://www.openstreetmap.org/node/2"
            account.value =
                AccountState.SignedIn(
                    AccountUser(ME, "Ada"),
                    CachedAccount(ME, "Ada", 500, listOf(CachedTag("/t/1", tagged, "view", 1)), listOf(CachedBookmark("/b/1", OSM))),
                    Connection.Online,
                )
            val writer = controller()
            assertEquals(listOf(SavedEntry(OSM, Kept.Private, null)), writer.own.value.saved)

            writer.remember(target, setOf(OSM))
            writer.remember(WriteTarget(tagged, "Lindenhof", GeoPoint(47.373, 8.541)), setOf(tagged))
            writer.remember(WriteTarget(GOOGLE, "Not mine", SCHOBER), setOf(GOOGLE))
            runCurrent()

            assertEquals(listOf(SavedEntry(OSM, Kept.Private, "Conditorei Schober", point = SCHOBER)), writer.own.value.saved)
            assertEquals("Lindenhof", writer.own.value.names[tagged], "the Account page names the tagged place")
            assertEquals(mapOf(OSM to "Conditorei Schober", tagged to "Lindenhof"), store.names, "a place not the user's keeps nothing")
            assertEquals(mapOf(OSM to SCHOBER), store.points(), "only saved and collected places keep a point")
            assertEquals(emptyList(), sent, "nothing goes to the homeserver")

            // A name and point already kept stay.
            writer.remember(WriteTarget(OSM, "Schober", GeoPoint(47.0, 8.0)), setOf(OSM))
            runCurrent()
            assertEquals(
                SavedEntry(OSM, Kept.Private, "Conditorei Schober", point = SCHOBER),
                writer.own.value.saved
                    .single(),
            )

            val next = controller()
            runCurrent()
            assertEquals(
                SavedEntry(OSM, Kept.Private, "Conditorei Schober", point = SCHOBER),
                next.own.value.saved
                    .single(),
            )
        }

    @Test
    fun aPlaceSavedOnThePhoneWithNoPointKeepsTheOneItsPageShows() =
        runTest {
            phone.data = PhoneData(saved = listOf(PhoneSaved(OSM, "Schober", 7L)))
            account.value = AccountState.SignedOut()
            val writer = controller()

            writer.remember(target, setOf(OSM))
            runCurrent()

            assertEquals(listOf(PhoneSaved(OSM, "Schober", 7L, SCHOBER)), phone.data.saved, "its own name and save time stay")
            assertEquals(listOf(SavedEntry(OSM, Kept.Phone, "Schober", point = SCHOBER, savedAt = 7L)), writer.own.value.saved)
            assertEquals(emptyMap(), store.names, "signed out, the account's store keeps nothing")
        }

    @Test
    fun aPlaceSavedOnThePhoneWithNoNameKeepsTheOneItsPageShows() =
        runTest {
            phone.data = PhoneData(saved = listOf(PhoneSaved(OSM, null, 7L, SCHOBER)))
            account.value = AccountState.SignedOut()
            val writer = controller()

            writer.remember(WriteTarget(OSM, null, null), setOf(OSM))
            runCurrent()
            assertEquals(listOf(PhoneSaved(OSM, null, 7L, SCHOBER)), phone.data.saved, "a page with no name or point changes nothing")

            writer.remember(WriteTarget(OSM, "Conditorei Schober", GeoPoint(47.0, 8.0)), setOf(OSM))
            runCurrent()
            assertEquals(listOf(PhoneSaved(OSM, "Conditorei Schober", 7L, SCHOBER)), phone.data.saved, "the kept point stays")
        }

    @Test
    fun aPageWithNoNameOrPointKeepsNothingForASavedPlace() =
        runTest {
            account.value =
                AccountState.SignedIn(
                    AccountUser(ME, "Ada"),
                    CachedAccount(ME, "Ada", 500, emptyList(), listOf(CachedBookmark("/b/1", OSM))),
                    Connection.Online,
                )
            val writer = controller()

            writer.remember(WriteTarget(OSM, null, null), setOf(OSM))
            runCurrent()

            assertEquals(emptyMap(), store.names)
            assertEquals(emptyMap(), store.points())
            assertEquals(listOf(SavedEntry(OSM, Kept.Private, null)), writer.own.value.saved)
        }

    @Test
    fun aPageOpenWhileSigningOutKeepsNothingInTheAccountsStore() =
        runTest {
            val onPhone = "https://www.openstreetmap.org/node/3"
            phone.data = PhoneData(saved = listOf(PhoneSaved(onPhone, "Lindenhof", 7L)))
            account.value =
                AccountState.SignedIn(
                    AccountUser(ME, "Ada"),
                    CachedAccount(ME, "Ada", 500, emptyList(), listOf(CachedBookmark("/b/1", OSM))),
                    Connection.Online,
                )
            val writer = controller()

            assertEquals(
                listOf(SavedEntry(OSM, Kept.Private, null)),
                writer.own.value.saved
                    .filter { it.place == OSM },
            )

            // The sign-out has begun (the account's store is about to be cleared) and the writer has
            // not seen it yet: the homeserver bookmark is still the user's. The bookmark's page comes
            // first, as the phone place's publish() would drop the bookmark from what the next one reads.
            account.value = (account.value as AccountState.SignedIn).copy(signingOut = true)
            writer.remember(target, setOf(OSM))
            writer.remember(WriteTarget(onPhone, "Lindenhof", SCHOBER), setOf(onPhone))
            runCurrent()

            assertEquals(emptyMap(), store.names, "the account's store keeps no name")
            assertEquals(emptyMap(), store.points(), "the account's store keeps no point")
            assertEquals(
                listOf(PhoneSaved(onPhone, "Lindenhof", 7L, SCHOBER)),
                phone.data.saved,
                "a place saved on the phone still gets the page's point",
            )
        }

    @Test
    fun signedOutWritesAskForTheSignInFirstAndKeepWhatTheUserWanted() =
        runTest {
            account.value = AccountState.SignedOut()
            val writer = controller()

            assertTrue(writer.needsSignIn(WriteIntent.Tag))
            assertTrue(writer.needsSignIn(WriteIntent.Post))
            assertTrue(writer.needsSignIn(WriteIntent.Photo))
            assertTrue(writer.needsSignIn(WriteIntent.AddToList), "lists are kept privately on the homeserver by default")
            settings = AppSettings().withStorage(DataKind.Lists, StorageChoice.PhoneOnly)
            assertFalse(writer.needsSignIn(WriteIntent.AddToList))

            writer.signInFirst(target, WriteIntent.Tag)
            assertEquals(SignInFirst(target, WriteIntent.Tag), writer.signInFirst.value)
            assertEquals(SignInFirst(target, WriteIntent.Tag), writer.takeSignInFirst())
            assertNull(writer.signInFirst.value)
            assertNull(writer.takeSignInFirst())

            writer.signInFirst(target, WriteIntent.Tag, tagLabel = "coffee")
            assertEquals(SignInFirst(target, WriteIntent.Tag, tagLabel = "coffee"), writer.takeSignInFirst())

            writer.requestInlineTag(target.uri)
            assertEquals(target.uri, writer.inlineTagRequested.value)
            writer.clearInlineTagRequest("https://www.openstreetmap.org/node/999")
            assertEquals(target.uri, writer.inlineTagRequested.value)
            writer.clearInlineTagRequest(target.uri)
            assertNull(writer.inlineTagRequested.value)

            // A write that slips through while signed out goes nowhere.
            writer.tag(target, "coffee")
            runCurrent()
            assertEquals(emptyList(), store.outbox)
            assertEquals(listOf("Sign in to change this."), messages)

            signedIn()
            runCurrent()
            assertFalse(writer.needsSignIn(WriteIntent.Tag))
        }

    @Test
    fun aPhotoWaitsOnThePhoneAndItsBytesAreUploaded() =
        runTest {
            signedIn()
            val writer = controller()
            val homeserver = CompletableDeferred<Unit>()
            writes.gate = homeserver
            val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)

            writer.photo(
                target,
                PreparedPhoto(bytes, "image/jpeg", 4, 3, keptLocation = false, removedLocation = true),
                "\u3000A bench\u0085",
                " \u0085",
            )
            runCurrent()

            val file = files.files.keys.single()
            assertEquals(
                listOf(file),
                writer.own.value
                    .forPlace(setOf(OSM))
                    .photos
                    .map { it.photoFile },
            )
            assertNull(
                writer.own.value.posts
                    .single()
                    .uri,
                "not sent yet",
            )

            homeserver.complete(Unit)
            runCurrent()

            assertEquals(listOf("photos($OSM, image/jpeg:A bench, null)"), writes.builds)
            assertEquals(
                listOf("putFile(/pub/social/v1/files/F6-0.jpg)", "put(/pub/social/v1/posts/I1/I1.json)"),
                sent,
                "the file first",
            )
            assertContentEquals(bytes, writes.photos.single())
            assertEquals(
                "pubky://$ME/pub/social/v1/posts/I1",
                writer.own.value.posts
                    .single()
                    .uri,
            )
        }

    @Test
    fun signingOutForgetsTheOutboxAndItsPhotos() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Network("offline")
            writer.photo(
                target,
                PreparedPhoto(byteArrayOf(1), "image/jpeg", 1, 1, keptLocation = false, removedLocation = false),
                null,
                null,
            )
            runCurrent()
            assertEquals(1, files.files.size)

            // Signing out: first the account is marked signing out, then the cache (and the outbox in
            // it) is cleared and it is signed out.
            account.value = (account.value as AccountState.SignedIn).copy(signingOut = true)
            runCurrent()
            store.outbox.clear()
            account.value = AccountState.SignedOut()
            runCurrent()

            assertEquals(emptyMap(), files.files)
            assertEquals(0, writer.own.value.pending)
            assertEquals(emptyList(), writer.own.value.posts)
        }

    private val coffeeList = OwnList("pubky://me/pub/social/v1/posts/L1", Kept.Public, "Coffee", listOf("geo:1,2"))

    @Test
    fun listsAreReadFromTheHomeserverAndChangedThroughTheCore() =
        runTest {
            writes.scans =
                mapOf(false to ListScan(listOf(coffeeList), otherPostIds = listOf("N1")), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()

            assertEquals(listOf(coffeeList), writer.own.value.lists)
            assertTrue(writer.own.value.listsLoaded)

            writer.addToList(target, coffeeList)
            runCurrent()
            assertEquals(listOf("editList(${coffeeList.uri}, $OSM, remove=false)"), sent)
            val added =
                writer.own.value.lists
                    .single()
            assertEquals(listOf("geo:1,2", OSM), added.items)
            assertEquals(
                listOf(added),
                writer.own.value
                    .forPlace(setOf(OSM))
                    .lists,
            )

            writer.refreshLists()
            runCurrent()
            assertEquals(listOf("N1"), writes.skipped.last { it.isNotEmpty() }, "a post known not to be a list is not read again")
        }

    @Test
    fun aCollectionItemOnAWebPageThatIsNoPlaceCountsAsAnOtherLink() =
        runTest {
            val places = FakeWebPagePlaces()
            webPages = places
            val mixed = coffeeList.copy(items = listOf("geo:1,2", MUSEUM, ARTICLE, UNANSWERED, OSM), otherItems = 1)
            writes.scans = mapOf(false to ListScan(listOf(mixed), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            runCurrent()

            val shown =
                writer.own.value.lists
                    .single()
            assertEquals(listOf("geo:1,2", MUSEUM, UNANSWERED, OSM), shown.items, "a page no Pinakes answers for stays")
            assertEquals(2, shown.otherItems)
            assertEquals(listOf(MUSEUM, ARTICLE, UNANSWERED), places.asked, "map links are never asked about")
            assertEquals(listOf(mixed), store.lists(), "the stored list keeps every item")
        }

    @Test
    fun theCollectionsPagesAreAskedAgainOnceTheUserChangedThePinakesList() =
        runTest {
            val places = FakeWebPagePlaces(answerTime = 1.seconds)
            webPages = places
            val mixed = coffeeList.copy(items = listOf("geo:1,2", MUSEUM, ARTICLE))
            writes.scans = mapOf(false to ListScan(listOf(mixed), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                listOf("geo:1,2", MUSEUM),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertEquals(listOf(MUSEUM, ARTICLE), places.asked)

            // The new list's Pinakes knows the article's page as a place.
            places.answers = mapOf(MUSEUM to true, ARTICLE to true)
            pinakes.value = listOf("https://better.example.org")
            advanceTimeBy(PINAKES_SETTLES)
            runCurrent()
            assertEquals(1, places.askedAgain)
            assertEquals(listOf(MUSEUM, ARTICLE, MUSEUM, ARTICLE), places.asked)
            assertEquals(
                listOf("geo:1,2", MUSEUM),
                writer.own.value.lists
                    .single()
                    .items,
                "hidden while it is asked again",
            )
            assertEquals(1, accountRefreshes, "the bookmarks' and tags' pages are asked by the refresh")
            assertEquals(listOf(false), refreshesAnswered, "no homeserver answered: offline, its next retry asks them")

            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                listOf("geo:1,2", MUSEUM, ARTICLE),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertEquals(listOf(mixed), store.lists(), "the stored list is the same")
        }

    @Test
    fun theUsersOwnPinakesListReadAfterTheSettingsFileCouldNotBeOpenedAsksNothingAgain() =
        runTest {
            val own = "https://pinakes.own.test"
            val stored = (AppSettings().withServerAdded(Service.Pinakes, own, "Own") as AppSettings.AddServerResult.Added).settings
            val (repository, files) = unopenableSettings(stored, backgroundScope)
            pinakesLists = repository.pinakesServers()
            val places = FakeWebPagePlaces()
            webPages = places
            signedIn()
            controller()
            // The app runs on the built-in lists while the file cannot be opened, then reads the user's.
            advanceTimeBy(5.seconds)
            runCurrent()
            files.opens = true
            assertEquals(stored, repository.stored.first())
            advanceTimeBy(1.minutes)
            runCurrent()
            assertEquals(0, places.askedAgain, "the built-in list was no change of the user's")
            assertEquals(0, accountRefreshes)

            // A change the user makes is one.
            repository.update { it.withServerRemoved(Service.Pinakes, own) }
            advanceTimeBy(PINAKES_SETTLES * 2)
            runCurrent()
            assertEquals(1, places.askedAgain)
            assertEquals(1, accountRefreshes)
        }

    @Test
    fun offlineAChangedPinakesListLeavesTheCollectionsAsTheyAreUntilTheNextRead() =
        runTest {
            val places = FakeWebPagePlaces()
            places.isPlace(ARTICLE)
            places.asked.clear()
            webPages = places
            store.putList(coffeeList.copy(items = listOf("geo:1,2", ARTICLE)))
            signedIn(Connection.Offline)
            val writer = controller()
            runCurrent()

            pinakes.value = listOf("https://better.example.org")
            advanceTimeBy(PINAKES_SETTLES)
            runCurrent()

            assertEquals(1, places.askedAgain)
            assertEquals(emptyList(), places.asked, "offline, nothing is asked")
            assertEquals(
                listOf("geo:1,2"),
                writer.own.value.lists
                    .single()
                    .items,
                "hidden until it is asked again",
            )
        }

    @Test
    fun aCollectionOfOnlyPagesThatAreNoPlaceIsLeftOutUnlessJustEdited() =
        runTest {
            webPages = FakeWebPagePlaces()
            val articles = OwnList("pubky://me/pub/social/v1/posts/L2", Kept.Public, "Reading", listOf(ARTICLE))
            val mixed = coffeeList.copy(items = listOf("geo:1,2", ARTICLE))
            val empty = OwnList("pubky://me/pub/social/v1/posts/L3", Kept.Public, "Empty", emptyList())
            writes.scans = mapOf(false to ListScan(listOf(articles, mixed, empty), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            runCurrent()
            assertEquals(
                listOf(mixed.uri, empty.uri),
                writer.own.value.lists
                    .map { it.uri },
            )

            writer.removeFromList(
                WriteTarget("geo:1,2", "Bench"),
                setOf("geo:1,2"),
                writer.own.value.lists
                    .first(),
            )
            runCurrent()
            val edited =
                writer.own.value.lists
                    .first { it.uri == mixed.uri }
            assertEquals(emptyList(), edited.items, "the list stays so its place can be ticked again")
            assertEquals(1, edited.otherItems)

            writes.scans =
                mapOf(
                    false to ListScan(listOf(articles, edited.copy(items = listOf(ARTICLE), otherItems = 0), empty), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            writer.refreshLists()
            runCurrent()
            assertEquals(
                listOf(empty.uri),
                writer.own.value.lists
                    .map { it.uri },
                "the next scan leaves it out",
            )
        }

    @Test
    fun answersGivenBeforeApplyToTheStoredCollectionsWithoutAsking() =
        runTest {
            val places = FakeWebPagePlaces()
            places.isPlace(ARTICLE)
            places.asked.clear()
            webPages = places
            store.putList(coffeeList.copy(items = listOf("geo:1,2", ARTICLE, UNANSWERED)))
            signedIn(Connection.Offline)
            val writer = controller()
            runCurrent()

            assertEquals(
                listOf("geo:1,2", UNANSWERED),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertEquals(emptyList(), places.asked, "offline, nothing is asked")
        }

    @Test
    fun aCoreThatDoesNotLoadForThePageRuleLeavesTheCollectionsAndWritesWorking() =
        runTest {
            webPages =
                object : WebPagePlaces by NoWebPages {
                    override fun needsCard(target: String): Boolean = throw NotImplementedError("libpubky_maps_core.so not found")
                }
            writes.scans = mapOf(false to ListScan(listOf(coffeeList), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            runCurrent()
            assertEquals(listOf(coffeeList), writer.own.value.lists)

            writer.addToList(target, coffeeList)
            runCurrent()
            assertEquals(
                listOf("geo:1,2", OSM),
                writer.own.value.lists
                    .single()
                    .items,
            )
        }

    @Test
    fun theCollectionsShowFirstAndTheAnswersChangeThemOnceTheyCome() =
        runTest {
            val places = FakeWebPagePlaces(answerTime = 1.seconds)
            webPages = places
            val mixed = coffeeList.copy(items = listOf("geo:1,2", ARTICLE))
            val phoneList = OwnList("phone:1", Kept.Phone, "On the phone", listOf(ARTICLE))
            phone.data = PhoneData(lists = listOf(phoneList))
            writes.scans = mapOf(false to ListScan(listOf(mixed), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            runCurrent()
            assertEquals(
                listOf("geo:1,2", ARTICLE),
                writer.own.value.lists
                    .first { it.uri == mixed.uri }
                    .items,
            )

            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                listOf("geo:1,2"),
                writer.own.value.lists
                    .first { it.uri == mixed.uri }
                    .items,
            )
            assertEquals(
                listOf(ARTICLE),
                writer.own.value.lists
                    .first { it.uri == phoneList.uri }
                    .items,
                "lists on the phone are the user's own",
            )
        }

    @Test
    fun aKeptAnswerAndANewOneBothLeaveTheirPagesOut() =
        runTest {
            val places = FakeWebPagePlaces(answerTime = 1.seconds)
            places.isPlace(ARTICLE)
            webPages = places
            val news = "https://news.example.org/a-story"
            writes.scans =
                mapOf(
                    false to ListScan(listOf(coffeeList.copy(items = listOf("geo:1,2", ARTICLE, news))), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()
            assertEquals(
                listOf("geo:1,2", news),
                writer.own.value.lists
                    .single()
                    .items,
                "the kept answer applies at once",
            )

            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                listOf("geo:1,2"),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertEquals(
                2,
                writer.own.value.lists
                    .single()
                    .otherItems,
            )
        }

    @Test
    fun anOlderReadsPageAnswersDoNotShowACollectionANewerReadLeavesOut() =
        runTest {
            val places = FakeWebPagePlaces(answerTime = 5.seconds)
            // The account refresh's check found that the article is no place.
            places.isPlace(ARTICLE)
            webPages = places
            val held = HoldingDispatcher(StandardTestDispatcher(testScheduler))
            diskDispatcher = held
            val museums = OwnList("pubky://me/pub/social/v1/posts/L3", Kept.Public, "Museums", listOf(MUSEUM))
            writes.scans = mapOf(false to ListScan(listOf(coffeeList, museums), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            runCurrent()
            assertEquals(listOf(ARTICLE, MUSEUM), places.asked)

            // A collection of the article made on another device. The next read's result is on the
            // queue, held while it stores the collections (its own check not started yet), when the
            // first read's answer comes.
            val articles = OwnList("pubky://me/pub/social/v1/posts/L2", Kept.Public, "Reading", listOf(ARTICLE))
            writes.scans =
                mapOf(false to ListScan(listOf(coffeeList, museums, articles), emptyList()), true to ListScan(emptyList(), emptyList()))
            writes.listsRead = { private -> if (private) held.holding = true }
            writer.refreshLists()
            runCurrent()
            assertTrue(held.held > 0, "the newer read is storing the collections")
            advanceTimeBy(6.seconds)
            runCurrent()
            assertEquals(listOf(ARTICLE, MUSEUM), places.answered, "the first read's check answered before the newer one's started")
            held.release()
            runCurrent()

            assertEquals(
                listOf(coffeeList.uri, museums.uri),
                writer.own.value.lists
                    .map { it.uri },
            )
        }

    @Test
    fun aPageShownAsNoPlaceStaysSoWhileItIsAskedAgain() =
        runTest {
            // Each answer is forgotten at once, as a not-a-place answer is after an hour.
            val places =
                object : WebPagePlaces by FakeWebPagePlaces(answerTime = 1.seconds) {
                    override suspend fun known(uri: String): PageAnswer? = null
                }
            webPages = places
            val articles = OwnList("pubky://me/pub/social/v1/posts/L2", Kept.Public, "Reading", listOf(ARTICLE))
            writes.scans = mapOf(false to ListScan(listOf(coffeeList, articles), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                listOf(coffeeList.uri),
                writer.own.value.lists
                    .map { it.uri },
            )

            writer.refreshLists()
            runCurrent()
            assertEquals(
                listOf(coffeeList.uri),
                writer.own.value.lists
                    .map { it.uri },
                "it does not show while asked again",
            )
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                listOf(coffeeList.uri),
                writer.own.value.lists
                    .map { it.uri },
            )
        }

    @Test
    fun aPageAnsweredNoPlaceBeforeTheAppStartedStaysHiddenWhileAskedAgainAndShowsAsAPlace() =
        runTest {
            val again = listOf(ARTICLE, MUSEUM, UNANSWERED).associateWith { PageAnswer.NotPlaceToAskAgain }
            webPages = FakeWebPagePlaces(answerTime = 1.seconds, before = again)
            val articles = OwnList("pubky://me/pub/social/v1/posts/L2", Kept.Public, "Reading", listOf(ARTICLE))
            val museums = OwnList("pubky://me/pub/social/v1/posts/L3", Kept.Public, "Museums", listOf(MUSEUM))
            // No Pinakes server answers for this one: the earlier answer stands.
            val down = OwnList("pubky://me/pub/social/v1/posts/L4", Kept.Public, "Down", listOf(UNANSWERED))
            writes.scans =
                mapOf(
                    false to ListScan(listOf(coffeeList, articles, museums, down), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()
            assertEquals(
                listOf(coffeeList.uri),
                writer.own.value.lists
                    .map { it.uri },
                "neither shows while asked again",
            )

            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                listOf(coffeeList.uri, museums.uri),
                writer.own.value.lists
                    .map { it.uri },
                "the one that is a place now shows",
            )
        }

    @Test
    fun aCollectionOnThePhoneWithOnlyAPageAnsweredNoPlaceBeforeTheAppStartedDoesNotShowAtStart() =
        runTest {
            webPages = FakeWebPagePlaces(before = mapOf(ARTICLE to PageAnswer.NotPlaceToAskAgain))
            val articles = OwnList("pubky://me/pub/social/v1/posts/L2", Kept.Public, "Reading", listOf(ARTICLE))
            store.stored = listOf(coffeeList, articles)
            // The homeserver is slow: what shows is the phone's lists.
            writes.listGate = CompletableDeferred()
            signedIn()
            val writer = controller()
            runCurrent()

            assertEquals(
                listOf(coffeeList.uri),
                writer.own.value.lists
                    .map { it.uri },
            )
        }

    @Test
    fun aCollectionWithAnEditWaitingStaysWhenItsOtherPagesAreNoPlace() =
        runTest {
            webPages = FakeWebPagePlaces(answerTime = 1.seconds)
            val articles = OwnList("pubky://me/pub/social/v1/posts/L2", Kept.Public, "Reading", listOf(ARTICLE))
            writes.scans = mapOf(false to ListScan(listOf(articles), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            runCurrent()
            writes.gate = CompletableDeferred()

            writer.addToList(
                target,
                writer.own.value.lists
                    .single(),
            )
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                listOf(OSM),
                writer.own.value.lists
                    .single()
                    .items,
                "the place the user added shows while it is sent",
            )
            assertEquals(
                1,
                writer.own.value.lists
                    .single()
                    .otherItems,
            )
        }

    @Test
    fun aFullListRefusesAnotherPlace() =
        runTest {
            signedIn()
            val writer = controller()
            val full = coffeeList.copy(items = (1..100).map { "geo:$it,1" })

            writer.addToList(target, full)
            runCurrent()

            assertEquals(emptyList(), sent)
            assertEquals(listOf("“Coffee” already holds 100 places, the most a collection can hold."), messages)
        }

    @Test
    fun aListFullWithAnotherAppsLinksRefusesAnotherPlace() =
        runTest {
            signedIn()
            val writer = controller()
            // The spec's cap counts every item: 98 places and 2 pubky.app posts the app does not show.
            val full = coffeeList.copy(items = (1..98).map { "geo:$it,1" }, otherItems = 2)
            assertTrue(full.full)
            assertFalse(full.copy(otherItems = 1).full)

            writer.addToList(target, full)
            runCurrent()

            assertEquals(emptyList(), sent)
            assertEquals(listOf("“Coffee” already holds 98 places and 2 other links, the most a collection can hold."), messages)
        }

    @Test
    fun aListFullWithOnePlaceSaysOnePlace() =
        runTest {
            signedIn()
            val writer = controller()
            val full = coffeeList.copy(items = listOf("geo:1,1"), otherItems = 99)

            writer.addToList(target, full)
            runCurrent()

            assertEquals(emptyList(), sent)
            assertEquals(listOf("“Coffee” already holds 1 place and 99 other links, the most a collection can hold."), messages)
        }

    @Test
    fun aNewListGoesWhereTheUserChose() =
        runTest {
            signedIn()
            val writer = controller()

            writer.createList(target, " Coffee ", Kept.Public)
            writer.createList(target, "Secret", Kept.Private)
            writer.createList(target, "Picnic", Kept.Phone)
            runCurrent()

            assertEquals(listOf("list(Coffee, [$OSM], private=false)", "list(Secret, [$OSM], private=true)"), writes.builds)
            assertEquals(listOf("put(/pub/social/v1/posts/LCoffee/LCoffee.json)", "put(/priv/social/v1/posts/LSecret/LSecret.json)"), sent)
            val onPhone = phone.data.lists.single()
            assertEquals("Picnic", onPhone.name)
            assertEquals(Kept.Phone, onPhone.kept)
            assertEquals(mapOf(OSM to "Conditorei Schober"), onPhone.names)
            assertEquals(
                setOf("Coffee", "Secret", "Picnic"),
                writer.own.value.lists
                    .map { it.name }
                    .toSet(),
            )
        }

    @Test
    fun aNewListIsTrimmedWithTheSpecsWhitespace() =
        runTest {
            signedIn()
            val writer = controller()

            writer.createList(target, "\u0085Coffee\u3000", Kept.Public, description = "\u0085")
            writer.createList(target, "\u2028Picnic\u0085", Kept.Phone, description = "\u00A0Shade\u0085")
            writer.createList(target, "\u0085", Kept.Public)
            runCurrent()

            assertEquals(listOf("list(Coffee, [$OSM], private=false)"), writes.builds, "U+0085 alone is no description")
            assertEquals(
                "Picnic" to "Shade",
                phone.data.lists
                    .single()
                    .let { it.name to it.description },
            )
            assertEquals(
                setOf("Coffee", "Picnic"),
                writer.own.value.lists
                    .map { it.name }
                    .toSet(),
                "a blank name creates nothing",
            )
        }

    @Test
    fun aNewListKeepsItsDescriptionWhereverItGoes() =
        runTest {
            signedIn()
            val writer = controller()
            val homeserver = CompletableDeferred<Unit>()
            writes.gate = homeserver

            writer.createList(target, "Coffee", Kept.Public, description = "  Where to sit with a book ")
            writer.createList(target, "Picnic", Kept.Phone, description = "Shade and a bench")
            writer.createList(target, "Secret", Kept.Private, description = "   ")
            runCurrent()

            assertEquals(
                listOf("list(Coffee, [$OSM], private=false, description=Where to sit with a book)", "list(Secret, [$OSM], private=true)"),
                writes.builds,
                "trimmed into the post; a blank one is none",
            )
            assertEquals(
                "Shade and a bench",
                phone.data.lists
                    .single()
                    .description,
            )
            val shown = mapOf("Coffee" to "Where to sit with a book", "Picnic" to "Shade and a bench", "Secret" to null)
            assertEquals(
                shown,
                writer.own.value.lists
                    .associate { it.name to it.description },
                "while the homeserver has not taken them",
            )
            assertTrue(
                writer.own.value.lists
                    .single { it.name == "Coffee" }
                    .pending,
            )

            homeserver.complete(Unit)
            runCurrent()
            assertEquals(
                shown,
                writer.own.value.lists
                    .associate { it.name to it.description },
                "once it took them",
            )
            assertTrue(
                writer.own.value.lists
                    .none { it.pending },
            )
        }

    @Test
    fun aPlaceOnAPhoneListIsAddedAndRemovedOnThePhone() =
        runTest {
            account.value = AccountState.SignedOut()
            val writer = controller()
            val picnic = OwnList("phone:1", Kept.Phone, "Picnic", emptyList())
            phone.putList(picnic)

            writer.addToList(target, picnic)
            runCurrent()
            assertEquals(
                listOf(OSM),
                phone.data.lists
                    .single()
                    .items,
            )

            // Where it is, for the collection's GPX file: signed out, the account's points are not there.
            assertEquals(
                mapOf(OSM to SCHOBER),
                phone.data.lists
                    .single()
                    .points,
            )

            writer.removeFromList(target, setOf(OSM), phone.data.lists.single())
            runCurrent()
            assertEquals(
                emptyList(),
                phone.data.lists
                    .single()
                    .items,
            )
            assertEquals(
                emptyMap(),
                phone.data.lists
                    .single()
                    .points,
            )
            assertEquals(emptyList(), writes.calls)
        }

    @Test
    fun addingAndRemovingPlacesOnAPhoneCollectionKeepsItsDescription() =
        runTest {
            account.value = AccountState.SignedOut()
            val description = "Quiet cafés with a seat by the window."
            val picnic = OwnList("phone:1", Kept.Phone, "Picnic", emptyList(), description = description)
            phone.putList(picnic)
            val writer = controller()
            val lindenhof = WriteTarget("https://www.openstreetmap.org/node/2", "Lindenhof")
            val bürkli = WriteTarget("https://www.openstreetmap.org/node/3", "Bürkliplatz")
            runCurrent()

            writer.addToList(
                target,
                writer.own.value.lists
                    .single(),
            )
            runCurrent()
            assertEquals(
                listOf(OSM),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertEquals(
                description,
                writer.own.value.lists
                    .single()
                    .description,
            )
            assertEquals(
                description,
                phone.data.lists
                    .single()
                    .description,
            )

            writer.removeFromList(
                target,
                setOf(OSM),
                writer.own.value.lists
                    .single(),
            )
            runCurrent()
            assertEquals(
                emptyList(),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertEquals(
                description,
                writer.own.value.lists
                    .single()
                    .description,
            )
            assertEquals(
                description,
                phone.data.lists
                    .single()
                    .description,
            )

            writer.addManyToList(
                listOf(lindenhof, bürkli),
                writer.own.value.lists
                    .single(),
            )
            runCurrent()
            assertEquals(
                listOf(lindenhof.uri, bürkli.uri),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertEquals(
                description,
                writer.own.value.lists
                    .single()
                    .description,
            )
            assertEquals(
                description,
                phone.data.lists
                    .single()
                    .description,
            )

            writer.removeManyFromList(
                listOf(lindenhof),
                writer.own.value.lists
                    .single(),
            )
            runCurrent()
            assertEquals(
                listOf(bürkli.uri),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertEquals(
                description,
                writer.own.value.lists
                    .single()
                    .description,
            )
            assertEquals(
                description,
                phone.data.lists
                    .single()
                    .description,
            )
        }

    @Test
    fun addingAndRemovingPlacesOnAHomeserverCollectionKeepsItsDescription() =
        runTest {
            val pubDesc = "Where to sit with a book"
            val privDesc = "Weekend stops"
            val pubList = coffeeList.copy(description = pubDesc)
            val privList =
                OwnList("pubky://$ME/priv/social/v1/posts/list2", Kept.Private, "Private spots", emptyList(), description = privDesc)
            writes.scans =
                mapOf(
                    false to ListScan(listOf(pubList), emptyList()),
                    true to ListScan(listOf(privList), emptyList()),
                )
            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()
            val second = WriteTarget("https://www.openstreetmap.org/node/2", "Lindenhof")
            val third = WriteTarget("https://www.openstreetmap.org/node/3", "Bürkliplatz")

            fun list(kept: Kept): OwnList =
                writer.own.value.lists
                    .single { it.kept == kept }

            // While offline/pending, OwnData keeps descriptions on both Public and Private single edits.
            signedIn(connection = Connection.Offline)
            runCurrent()
            writer.addToList(target, list(Kept.Public))
            writer.addToList(target, list(Kept.Private))
            runCurrent()
            assertTrue(list(Kept.Public).pending && list(Kept.Private).pending)
            assertEquals(listOf("geo:1,2", OSM), list(Kept.Public).items)
            assertEquals(listOf(OSM), list(Kept.Private).items)
            assertEquals(pubDesc, list(Kept.Public).description)
            assertEquals(privDesc, list(Kept.Private).description)

            signedIn(connection = Connection.Online)
            runCurrent()
            assertFalse(list(Kept.Public).pending || list(Kept.Private).pending)
            assertEquals(listOf("geo:1,2", OSM), list(Kept.Public).items)
            assertEquals(listOf(OSM), list(Kept.Private).items)
            assertEquals(pubDesc, list(Kept.Public).description)
            assertEquals(privDesc, list(Kept.Private).description)

            signedIn(connection = Connection.Offline)
            runCurrent()
            writer.removeFromList(target, setOf(OSM), list(Kept.Public))
            writer.removeFromList(target, setOf(OSM), list(Kept.Private))
            runCurrent()
            assertTrue(list(Kept.Public).pending && list(Kept.Private).pending)
            assertEquals(listOf("geo:1,2"), list(Kept.Public).items)
            assertEquals(emptyList(), list(Kept.Private).items)
            assertEquals(pubDesc, list(Kept.Public).description)
            assertEquals(privDesc, list(Kept.Private).description)

            signedIn(connection = Connection.Online)
            runCurrent()
            assertFalse(list(Kept.Public).pending || list(Kept.Private).pending)
            assertEquals(listOf("geo:1,2"), list(Kept.Public).items)
            assertEquals(emptyList(), list(Kept.Private).items)
            assertEquals(pubDesc, list(Kept.Public).description)
            assertEquals(privDesc, list(Kept.Private).description)

            // Batch add/remove while queued and once confirmed also keep descriptions.
            signedIn(connection = Connection.Offline)
            runCurrent()
            writer.addManyToList(listOf(second, third), list(Kept.Public))
            writer.addManyToList(listOf(second, third), list(Kept.Private))
            runCurrent()
            assertTrue(list(Kept.Public).pending && list(Kept.Private).pending)
            assertEquals(listOf("geo:1,2", second.uri, third.uri), list(Kept.Public).items)
            assertEquals(listOf(second.uri, third.uri), list(Kept.Private).items)
            assertEquals(pubDesc, list(Kept.Public).description)
            assertEquals(privDesc, list(Kept.Private).description)

            signedIn(connection = Connection.Online)
            runCurrent()
            assertFalse(list(Kept.Public).pending || list(Kept.Private).pending)
            assertEquals(listOf("geo:1,2", second.uri, third.uri), list(Kept.Public).items)
            assertEquals(listOf(second.uri, third.uri), list(Kept.Private).items)
            assertEquals(pubDesc, list(Kept.Public).description)
            assertEquals(privDesc, list(Kept.Private).description)

            signedIn(connection = Connection.Offline)
            runCurrent()
            writer.removeManyFromList(listOf(second), list(Kept.Public))
            writer.removeManyFromList(listOf(second), list(Kept.Private))
            runCurrent()
            assertTrue(list(Kept.Public).pending && list(Kept.Private).pending)
            assertEquals(listOf("geo:1,2", third.uri), list(Kept.Public).items)
            assertEquals(listOf(third.uri), list(Kept.Private).items)
            assertEquals(pubDesc, list(Kept.Public).description)
            assertEquals(privDesc, list(Kept.Private).description)

            signedIn(connection = Connection.Online)
            runCurrent()
            assertFalse(list(Kept.Public).pending || list(Kept.Private).pending)
            assertEquals(listOf("geo:1,2", third.uri), list(Kept.Public).items)
            assertEquals(listOf(third.uri), list(Kept.Private).items)
            assertEquals(pubDesc, list(Kept.Public).description)
            assertEquals(privDesc, list(Kept.Private).description)
        }

    @Test
    fun aPhoneCollectionKeepsWhereItsPlacesAreFromTheirPages() =
        runTest {
            account.value = AccountState.SignedOut()
            val writer = controller()
            writer.createList(target, "Picnic", Kept.Phone)
            runCurrent()
            assertEquals(
                mapOf(OSM to SCHOBER),
                phone.data.lists
                    .single()
                    .points,
                "made from a page that knows its point",
            )

            // A place added before collections kept points (or from a page that did not know it yet)
            // gets its point when its page opens; one kept stays.
            val lindenhof = "https://www.openstreetmap.org/node/2"
            val older =
                phone.data.lists
                    .single()
                    .let { it.copy(items = it.items + lindenhof) }
            phone.putList(older)
            val restarted = controller()
            restarted.remember(WriteTarget(lindenhof, "Lindenhof", GeoPoint(47.373, 8.541)), setOf(lindenhof))
            restarted.remember(WriteTarget(OSM, "Schober", GeoPoint(47.0, 8.0)), setOf(OSM))
            restarted.remember(WriteTarget(GOOGLE, "Not mine", GeoPoint(46.0, 7.0)), setOf(GOOGLE))
            runCurrent()
            assertEquals(
                mapOf(OSM to SCHOBER, lindenhof to GeoPoint(47.373, 8.541)),
                phone.data.lists
                    .single()
                    .points,
            )
            assertEquals(
                mapOf(OSM to SCHOBER, lindenhof to GeoPoint(47.373, 8.541)),
                restarted.own.value.lists
                    .single()
                    .points,
            )
            assertEquals(emptyList(), writes.calls)
        }

    @Test
    fun aListWrittenWhileTheListsAreReadStays() =
        runTest {
            signedIn()
            val writer = controller()
            val reading = CompletableDeferred<Unit>()
            writes.listGate = reading

            writer.refreshLists()
            runCurrent()
            writer.createList(target, "New", Kept.Public)
            runCurrent()
            reading.complete(Unit)
            runCurrent()

            assertEquals(
                listOf("New"),
                writer.own.value.lists
                    .map { it.name },
                "the older scan does not remove it",
            )
            assertEquals(listOf("New"), store.stored.map { it.name })
        }

    @Test
    fun theCollectionsAreKnownOnceTheAccountAndAHomeserverReadAreIn() =
        runTest {
            val read = CompletableDeferred<Unit>()
            writes.listGate = read
            writes.scans = mapOf(false to ListScan(listOf(coffeeList), emptyList()), true to ListScan(emptyList(), emptyList()))
            writes.privateListsFailure = CoreFailure.Other("forbidden")
            val writer = controller()
            assertFalse(writer.own.value.listsKnown, "at start the account may still bring collections")

            signedIn(Connection.Offline)
            runCurrent()
            assertFalse(writer.own.value.listsKnown, "offline the stored copy may lag behind the homeserver")

            signedIn()
            runCurrent()
            assertFalse(writer.own.value.listsKnown, "while the homeserver is read")
            read.complete(Unit)
            runCurrent()
            assertEquals(listOf(coffeeList), writer.own.value.lists)
            assertFalse(writer.own.value.listsLoaded)
            assertTrue(writer.own.value.listsKnown, "a read that could not read /priv is all there is to know")

            val again = CompletableDeferred<Unit>()
            writes.listGate = again
            writer.refreshLists()
            runCurrent()
            assertFalse(writer.own.value.listsKnown, "while the page's own read on opening runs")
            again.complete(Unit)
            runCurrent()
            assertTrue(writer.own.value.listsKnown)

            account.value = AccountState.SignedOut()
            runCurrent()
            assertEquals(emptyList(), writer.own.value.lists)
            assertTrue(writer.own.value.listsKnown, "signed out, this phone's collections are all")
        }

    @Test
    fun eachSignInAndSignOutIsANewTakeOfTheAccountInTheSameRun() =
        runTest {
            val writer = controller()
            assertNull(writer.own.value.take, "at start the account is not known yet")

            signedIn()
            runCurrent()
            val first = assertNotNull(writer.own.value.take)
            writer.refreshLists()
            runCurrent()
            assertEquals(first, writer.own.value.take, "a read of the homeserver is the same take")

            account.value = AccountState.SignedOut()
            runCurrent()
            val out = assertNotNull(writer.own.value.take)
            signedIn()
            runCurrent()
            val again = assertNotNull(writer.own.value.take)
            assertEquals(setOf(first.run), setOf(out.run, again.run), "one run of the app")
            assertEquals(3, setOf(first, out, again).size, "signed in again with the same account is a new take")
        }

    @Test
    fun aHomeserverRefusingPrivateListsStillListsThePublicOnes() =
        runTest {
            writes.scans = mapOf(false to ListScan(listOf(coffeeList), emptyList()), true to ListScan(emptyList(), emptyList()))
            writes.privateListsFailure = CoreFailure.Other("forbidden")
            signedIn()
            val writer = controller()

            assertEquals(listOf(coffeeList), writer.own.value.lists)
            assertFalse(writer.own.value.listsLoaded, "the page says the lists may be out of date")
            // Not read again on every change of the account; only when asked.
            val reads = writes.calls.count { it.startsWith("lists(") }
            signedIn(tags = listOf(CachedTag("/t", OSM, "x", 1)))
            runCurrent()
            assertEquals(reads, writes.calls.count { it.startsWith("lists(") })
        }

    @Test
    fun aCoreThatDoesNotLoadLeavesTheAppRunning() =
        runTest {
            settings = AppSettings().withStorage(DataKind.SavedPlaces, StorageChoice.PhoneOnly)
            account.value = AccountState.SignedOut()
            val writer =
                WriteController(
                    writes = { throw NotImplementedError("libpubky_maps_core.so not found") },
                    store = store,
                    phone = phone,
                    files = files,
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { settings },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { 1_000L },
                    webPages = NoWebPages,
                )
            runCurrent()

            writer.save(target)
            runCurrent()

            assertEquals(listOf(OSM), phone.data.saved.map { it.place })
        }

    @Test
    fun undoTakesATagBackAndPutsARemovedOneBack() =
        runTest {
            signedIn()
            val writer = controller()

            writer.tag(target, "coffee")
            runCurrent()
            assertEquals("Undo", actions.last().actionLabel)
            actions.last().action!!.invoke()
            runCurrent()
            assertEquals(listOf("tag($OSM, coffee)", "untag($OSM, coffee)"), sent)
            assertEquals(emptyList(), writer.own.value.tags)

            writer.untag(target, setOf(OSM), "cake")
            runCurrent()
            assertEquals("Removed your tag “cake”.", messages.last())
            actions.last().action!!.invoke()
            runCurrent()
            assertEquals(listOf("untag($OSM, cake)", "tag($OSM, cake)"), sent.takeLast(2))
        }

    @Test
    fun undoTakesAListChangeBack() =
        runTest {
            writes.scans = mapOf(false to ListScan(listOf(coffeeList), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()

            writer.addToList(target, coffeeList)
            runCurrent()
            assertEquals("Added to “Coffee”. Public: anyone can read it and see that it is yours.", messages.last())
            actions.last().action!!.invoke()
            runCurrent()

            assertEquals(
                listOf("editList(${coffeeList.uri}, $OSM, remove=false)", "editList(${coffeeList.uri}, $OSM, remove=true)"),
                sent,
            )
            assertEquals(
                listOf("geo:1,2"),
                writer.own.value.lists
                    .single()
                    .items,
            )
        }

    @Test
    fun aBusyHomeserverIsNotCalledOfflineAndTryNowSendsAgain() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Network("429 Too Many Requests", busy = true)

            writer.save(target)
            runCurrent()

            assertEquals(listOf(BUSY_MESSAGE), messages)
            assertTrue(writer.own.value.busy)
            assertEquals("Try now", actions.last().actionLabel)
            actions.last().action!!.invoke()
            runCurrent()
            assertEquals(listOf("save($OSM)", "save($OSM)"), sent, "sent again at once, not after the wait")
            assertEquals(emptyList(), store.outbox)
            assertFalse(writer.own.value.busy)
        }

    @Test
    fun theWaitingWriteStaysUntilTheUserGoesBackFromTheSignIn() =
        runTest {
            account.value = AccountState.SignedOut()
            val writer = controller()
            writer.signInFirst(target, WriteIntent.Post)

            // The account page leaving the screen (activity recreated) changes nothing here; only Back does.
            account.value = AccountState.SigningIn(link = "pubkyauth://x")
            runCurrent()
            assertEquals(SignInFirst(target, WriteIntent.Post), writer.signInFirst.value)

            writer.leftSignIn()
            assertNull(writer.signInFirst.value)
        }

    @Test
    fun goingBackAfterSigningInKeepsTheWriteForTheApp() =
        runTest {
            account.value = AccountState.SignedOut()
            val writer = controller()
            writer.signInFirst(target, WriteIntent.Tag)
            signedIn()
            runCurrent()

            writer.leftSignIn()

            assertEquals(SignInFirst(target, WriteIntent.Tag), writer.takeSignInFirst())
        }

    @Test
    fun aListWhosePostCouldNotBeReadStaysAsLastKnown() =
        runTest {
            store.stored = listOf(coffeeList)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), unreadPostIds = listOf("L1")),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()

            assertEquals(listOf(coffeeList), writer.own.value.lists)
            assertEquals(listOf(coffeeList), store.stored)
            assertFalse(writer.own.value.listsLoaded, "the page says the lists may be out of date")
        }

    @Test
    fun theCoreIsBuiltOnTheIoDispatcherNeverOnTheCallers() =
        runTest {
            val io = StandardTestDispatcher(testScheduler, name = "io")
            val builtOn = mutableListOf<ContinuationInterceptor?>()
            signedIn()
            val writer =
                WriteController(
                    writes = {
                        builtOn += currentCoroutineContext()[ContinuationInterceptor]
                        writes
                    },
                    store = store,
                    phone = phone,
                    files = files,
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { settings },
                    scope = backgroundScope,
                    io = io,
                    now = { 1_000L },
                    webPages = NoWebPages,
                )
            runCurrent()
            writer.save(target)
            runCurrent()

            assertTrue(builtOn.isNotEmpty())
            assertTrue(builtOn.all { it === io }, "built on $builtOn")
        }

    @Test
    fun undoPutsAPlaceBackIntoTheFullListItWasTakenFrom() =
        runTest {
            val full = coffeeList.copy(items = (1..99).map { "geo:$it,1" } + OSM)
            writes.scans = mapOf(false to ListScan(listOf(full), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()

            writer.removeFromList(target, setOf(OSM), full)
            runCurrent()
            assertEquals("Removed from “Coffee”.", messages.last())
            actions.last().action!!.invoke()
            runCurrent()

            assertEquals(
                listOf("editList(${full.uri}, $OSM, remove=true)", "editList(${full.uri}, $OSM, remove=false)"),
                sent,
            )
            assertFalse(messages.any { it.contains("already holds") })
        }

    @Test
    fun composeTextOnlySendsOnePost() =
        runTest {
            signedIn()
            val writer = controller()

            writer.compose(target, "  Great coffee.  ", photos = emptyList(), rating = 0)
            runCurrent()

            assertEquals(1, sent.size)
            assertTrue(sent.single().startsWith("put(/pub/social/v1/posts/"))
            assertEquals(
                "Great coffee.",
                writer.own.value.posts
                    .single()
                    .text,
            )
        }

    @Test
    fun composeMultiplePhotosSendsOneImagePostWithAllAttachmentsAndOwnPostPhotos() =
        runTest {
            signedIn()
            val writer = controller()
            val p1 = PreparedPhoto(byteArrayOf(1, 2), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            val p2 = PreparedPhoto(byteArrayOf(3, 4, 5), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            var queuedResult: Boolean? = null

            writer.compose(
                target,
                "Sunny terrace",
                photos = listOf(ComposerPhoto(1, p1, "Table outside"), ComposerPhoto(2, p2, "Coffee")),
                rating = 0,
                onQueued = { queuedResult = it },
            )
            runCurrent()

            assertEquals(true, queuedResult)
            val mine = writer.own.value.forPlace(setOf(OSM))
            assertEquals(1, mine.photos.size, "multiple photos stay in one post")
            val ownPhoto = mine.photos.single()
            assertEquals("Sunny terrace", ownPhoto.text)
            assertEquals(2, ownPhoto.photoFiles.size)
            assertEquals(listOf(ownPhoto.photoFiles[0], ownPhoto.photoFiles[1]), files.files.keys.sorted())
            val row = ownPostRows(mine.photos, emptyList(), ME).single()
            assertEquals("image", row.kind)
            assertEquals(2, row.images.size)
            assertEquals(
                listOf(
                    "putFile(/pub/social/v1/files/F2-0.jpg)",
                    "putFile(/pub/social/v1/files/F3-1.jpg)",
                    "put(/pub/social/v1/posts/I1/I1.json)",
                ),
                sent,
            )
        }

    @Test
    fun composeWithStarsAndPhotosSendsTypedReviewAndPhotos() =
        runTest {
            signedIn()
            val writer = controller()
            val p1 = PreparedPhoto(byteArrayOf(5, 6), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)

            writer.compose(
                target,
                "Best hot chocolate",
                photos = listOf(ComposerPhoto(1, p1, "Cup")),
                rating = 9,
            )
            runCurrent()

            val mine = writer.own.value.forPlace(setOf(OSM))
            val typed = mine.typedPosts.single()
            assertEquals(TypedKind.Rating, typed.kind)
            assertTrue(typed.summary.contains("4.5"))
            assertTrue(typed.summary.contains("Best hot chocolate"))
            assertEquals(1, mine.photos.size)
            assertEquals("", mine.photos.single().text)
            assertTrue(sent.any { it.startsWith("putTyped(") })
        }

    @Test
    fun composeWithStarsAndLongTextSplitsReviewAndPost() =
        runTest {
            signedIn()
            val writer = controller()
            val longText = "a".repeat(TypedLimits.RATING_TEXT + 50)

            writer.compose(target, longText, photos = emptyList(), rating = 8)
            runCurrent()

            assertEquals(1, writer.own.value.typedPosts.size)
            assertEquals(1, writer.own.value.posts.size)
            assertEquals(
                longText,
                writer.own.value.posts
                    .single()
                    .text,
            )
        }

    @Test
    fun sleptHereWithStarsAndTypedPostsQueuesOneObjectThatOneDeleteRemoves() =
        runTest {
            signedIn()
            val writer = controller()
            val composer = PlaceComposerState(placeUri = OSM, open = true)
            composer.openSleptHere()
            composer.toggleQuiet(SleptQuiet.Quiet)
            composer.updateRating(9)

            composer.submit(target, OSM, typedPosts = true, today = LocalDate(2026, 12, 31), compose = writer::compose)
            runCurrent()

            // One stay is one object: its stars are in its text, no separate rating could outlive it.
            val stayText = "Slept here · 2026-12-30\n★ 4.5 · Quiet"
            assertEquals(listOf("post($OSM, $stayText)"), writes.builds)
            assertFalse(sent.any { it.startsWith("putTyped(") })
            assertTrue(
                writer.own.value.typedPosts
                    .isEmpty(),
            )
            val stay =
                writer.own.value.posts
                    .single()
            assertEquals(stayText, stay.text)

            writer.deletePost(target, requireNotNull(stay.uri))
            runCurrent()

            assertTrue(
                writer.own.value.posts
                    .isEmpty(),
            )
            assertTrue(
                writer.own.value.typedPosts
                    .isEmpty(),
            )
        }

    @Test
    fun composeFailureLeavesNothingQueuedOrWrittenAndReportsNotQueued() =
        runTest {
            signedIn()
            val base = FakePubkyWrites()
            val refusingCore =
                object : PubkyWrites by base {
                    override fun buildPhotos(
                        author: String,
                        place: String,
                        photos: List<PhotoAttachmentInput>,
                        caption: String?,
                    ): BuiltPhotoSet = throw CoreFailure.Other("bad photo")
                }
            val writer =
                WriteController(
                    writes = { refusingCore },
                    store = store,
                    phone = phone,
                    files = files,
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { settings },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { 1_000L },
                    webPages = NoWebPages,
                )
            val seenMessages = mutableListOf<String>()
            backgroundScope.launch { writer.messages.collect { seenMessages += it.text } }
            runCurrent()
            val p1 = PreparedPhoto(byteArrayOf(1), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            val p2 = PreparedPhoto(byteArrayOf(2), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            var queuedResult: Boolean? = null

            writer.compose(
                target,
                "Nice",
                photos = listOf(ComposerPhoto(1, p1), ComposerPhoto(2, p2)),
                rating = 0,
                onQueued = { queuedResult = it },
            )
            runCurrent()

            assertEquals(false, queuedResult)
            assertTrue(store.outbox.isEmpty())
            assertTrue(files.files.isEmpty())
            assertTrue(seenMessages.last().contains("bad photo"))
        }

    @Test
    fun composeFilesWriteFailureDeletesPartialFilesAndReportsNotQueued() =
        runTest {
            signedIn()
            val failingFiles =
                object : OutboxFiles {
                    val saved = linkedMapOf<String, ByteArray>()
                    private var writesCount = 0

                    override fun write(bytes: ByteArray): String {
                        writesCount++
                        if (writesCount == 2) error("disk full")
                        val path = "/outbox/$writesCount.photo"
                        saved[path] = bytes
                        return path
                    }

                    override fun read(path: String): ByteArray? = saved[path]

                    override fun delete(path: String) {
                        saved.remove(path)
                    }

                    override fun deleteAllBut(keep: Set<String>) {
                        saved.keys.retainAll(keep)
                    }
                }
            val writer =
                WriteController(
                    writes = { writes },
                    store = store,
                    phone = phone,
                    files = failingFiles,
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { settings },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { 1_000L },
                    webPages = NoWebPages,
                )
            val seenMessages = mutableListOf<String>()
            backgroundScope.launch { writer.messages.collect { seenMessages += it.text } }
            runCurrent()
            val p1 = PreparedPhoto(byteArrayOf(1), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            val p2 = PreparedPhoto(byteArrayOf(2), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            var queuedResult: Boolean? = null

            writer.compose(
                target,
                "Nice",
                photos = listOf(ComposerPhoto(1, p1), ComposerPhoto(2, p2)),
                rating = 0,
                onQueued = { queuedResult = it },
            )
            runCurrent()

            assertEquals(false, queuedResult)
            assertTrue(store.outbox.isEmpty())
            assertTrue(failingFiles.saved.isEmpty(), "first photo written before failure was cleaned up")
            assertTrue(seenMessages.last().contains("disk full"))
        }

    @Test
    fun composeFailureOnSecondEnqueueRollsBackReviewAndDeletesPhotoFiles() =
        runTest {
            signedIn()
            val failingStore =
                object : MemoryWriteStore() {
                    private var calls = 0

                    override fun enqueue(op: WriteOp): QueuedOp {
                        calls++
                        if (calls == 2) error("disk full")
                        return super.enqueue(op)
                    }
                }
            val writer =
                WriteController(
                    writes = { writes },
                    store = failingStore,
                    phone = phone,
                    files = files,
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { settings },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { 1_000L },
                    webPages = NoWebPages,
                )
            val seenMessages = mutableListOf<String>()
            backgroundScope.launch { writer.messages.collect { seenMessages += it.text } }
            runCurrent()
            val p1 = PreparedPhoto(byteArrayOf(1, 2), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            var queuedResult: Boolean? = null

            writer.compose(
                target,
                "Great coffee",
                photos = listOf(ComposerPhoto(1, p1, "Cup")),
                rating = 5,
                onQueued = { queuedResult = it },
            )
            runCurrent()

            assertEquals(false, queuedResult)
            assertTrue(failingStore.outbox.isEmpty(), "queued Review was rolled back when Photo enqueue failed")
            assertTrue(
                writer.own.value.typedPosts
                    .isEmpty(),
            )
            assertTrue(
                writer.own.value.posts
                    .isEmpty(),
            )
            assertTrue(files.files.isEmpty(), "written photo file was deleted")
            assertTrue(sent.isEmpty())
            assertTrue(seenMessages.last().contains("could not store"))
        }

    @Test
    fun legacySinglePhotoOutboxOpSendsAndCleansUpFile() =
        runTest {
            val legacyBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 9)
            val path = files.write(legacyBytes)
            store.enqueue(
                WriteOp.Photo(
                    place = OSM,
                    file = path,
                    caption = "Older photo",
                    at = 50L,
                    filePath = "/pub/social/v1/files/LEGACY.jpg",
                    path = "/pub/social/v1/posts/OLD/OLD.json",
                    uri = "pubky://$ME/pub/social/v1/posts/OLD",
                    json = "{}",
                ),
            )
            val writer = controller()
            signedIn()
            runCurrent()

            assertEquals(
                listOf("putFile(/pub/social/v1/files/LEGACY.jpg)", "put(/pub/social/v1/posts/OLD/OLD.json)"),
                sent,
            )
            assertTrue(store.outbox.isEmpty())
        }

    @Test
    fun composerRequestSetsAndClearsByPlaceUri() =
        runTest {
            val writer = controller()
            assertNull(writer.composerRequested.value)
            writer.requestComposer(OSM)
            assertEquals(OSM, writer.composerRequested.value)
            writer.clearComposerRequest("https://other.example")
            assertEquals(OSM, writer.composerRequested.value)
            writer.clearComposerRequest(OSM)
            assertNull(writer.composerRequested.value)
        }

    @Test
    fun publicIsExplainedOnceOnFirstTagAndNotRepeated() =
        runTest {
            signedIn()
            val writer = controller()
            assertFalse(writer.publicWritesExplained.value)

            writer.tag(target, "coffee")
            runCurrent()
            assertTrue(writer.publicWritesExplained.value)
            assertTrue(phone.flag(PUBLIC_WRITES_EXPLAINED))

            writer.tag(target, "tea")
            runCurrent()
            assertEquals(
                listOf(
                    TAGGED_COFFEE,
                    "Tagged “tea”.",
                ),
                messages,
            )

            // Persisted across restarts and sign-outs.
            account.value = AccountState.SignedOut()
            runCurrent()
            val restarted = controller()
            assertTrue(restarted.publicWritesExplained.value)
        }

    @Test
    fun firstPostThroughComposerMarksPublicExplainedSoNextTagIsShort() =
        runTest {
            signedIn()
            val writer = controller()
            assertFalse(writer.publicWritesExplained.value)

            writer.compose(target, "Lovely terrace", photos = emptyList())
            runCurrent()
            assertTrue(writer.publicWritesExplained.value)
            assertTrue(phone.flag(PUBLIC_WRITES_EXPLAINED))

            writer.tag(target, "coffee")
            runCurrent()
            assertEquals(listOf("Tagged “coffee”."), messages)
        }

    @Test
    fun publicIsExplainedOnceWhenAddingToAnExistingPublicCollection() =
        runTest {
            val privateList = OwnList("pubky://me/pub/social/v1/posts/L2", Kept.Private, "Private", listOf("geo:1,2"))
            writes.scans =
                mapOf(
                    false to ListScan(listOf(coffeeList, privateList), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            assertFalse(writer.publicWritesExplained.value)

            writer.addToList(target, privateList)
            runCurrent()
            assertFalse(writer.publicWritesExplained.value)
            assertFalse(phone.flag(PUBLIC_WRITES_EXPLAINED))
            assertEquals(listOf("Added to “Private”."), messages)

            writer.addToList(target, coffeeList)
            runCurrent()
            assertTrue(writer.publicWritesExplained.value)
            assertTrue(phone.flag(PUBLIC_WRITES_EXPLAINED))
            assertEquals(
                "Added to “Coffee”. Public: anyone can read it and see that it is yours.",
                messages.last(),
            )

            writer.addToList(WriteTarget(GOOGLE, "Other"), coffeeList)
            runCurrent()
            assertEquals("Added to “Coffee”.", messages.last())
        }

    @Test
    fun hidingAndUnhidingAnOverturePlacePersistsOnThePhone() =
        runTest {
            val writer = controller()
            runCurrent()
            assertEquals(emptySet(), writer.hiddenOverture.value)

            writer.hideOverture("ov-stale-1")
            runCurrent()
            assertEquals(setOf("ov-stale-1"), writer.hiddenOverture.value)
            assertEquals(setOf("ov-stale-1"), phone.read().hiddenOverture)

            val restarted = controller()
            runCurrent()
            assertEquals(setOf("ov-stale-1"), restarted.hiddenOverture.value)

            restarted.unhideOverture("ov-stale-1")
            runCurrent()
            assertEquals(emptySet(), restarted.hiddenOverture.value)
            assertEquals(emptySet(), phone.read().hiddenOverture)
        }

    @Test
    fun createEmptyCollectionWorksOnPhoneAndHomeserver() =
        runTest {
            signedIn()
            val writer = controller()
            runCurrent()

            writer.createList(target = null, name = "Weekend", kept = Kept.Phone, description = "Places to visit")
            runCurrent()
            val phoneMade =
                writer.own.value.lists
                    .single { it.kept == Kept.Phone }
            assertEquals("Weekend", phoneMade.name)
            assertEquals("Places to visit", phoneMade.description)
            assertEquals(emptyList(), phoneMade.items)
            assertEquals(listOf(phoneMade), phone.read().lists)

            writer.createList(target = null, name = "Public spots", kept = Kept.Public, description = "")
            runCurrent()
            val publicMade =
                writer.own.value.lists
                    .single { it.kept == Kept.Public }
            assertEquals(emptyList(), publicMade.items)
            assertTrue(writer.publicWritesExplained.value)
            assertTrue(store.names.isEmpty(), "empty collection creation keeps no blank place label")
            assertTrue(writes.builds.any { it == "list(Public spots, [], private=false)" })
        }

    @Test
    fun aCollectionMadeAfterADeletionInTheSameMomentReplacesNoOther() =
        runTest {
            account.value = AccountState.SignedOut()
            val writer = controller()
            for (name in listOf("First", "Second")) writer.createList(target = null, name = name, kept = Kept.Phone)
            runCurrent()
            writer.deleteList(phone.data.lists.single { it.name == "First" })
            writer.createList(target = null, name = "Third", kept = Kept.Phone)
            runCurrent()

            assertEquals(listOf("Second", "Third"), phone.read().lists.map { it.name })
            assertEquals(
                2,
                writer.own.value.lists
                    .distinctBy { it.uri }
                    .size,
            )
        }

    @Test
    fun deleteCollectionRemovesFromPhoneOrHomeserverAndSurvivesInFlightScan() =
        runTest {
            val phoneList = OwnList("phone:1", Kept.Phone, "Phone walk", emptyList())
            phone.putList(phoneList)
            writes.scans =
                mapOf(
                    false to ListScan(listOf(coffeeList), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()
            assertEquals(
                setOf(phoneList.uri, coffeeList.uri),
                writer.own.value.lists
                    .map { it.uri }
                    .toSet(),
            )

            writer.deleteList(phoneList)
            runCurrent()
            assertTrue(phone.read().lists.isEmpty())
            assertEquals(
                listOf(coffeeList.uri),
                writer.own.value.lists
                    .map { it.uri },
            )
            assertEquals("Deleted “Phone walk”.", messages.last())

            // Hold a homeserver scan while deleting the public collection so the stale scan cannot resurrect it.
            val scanGate = CompletableDeferred<Unit>()
            writes.listGate = scanGate
            writer.refreshLists()
            runCurrent()
            writer.deleteList(coffeeList)
            runCurrent()
            assertTrue(
                writer.own.value.lists
                    .isEmpty(),
            )
            assertTrue(writes.calls.any { it == "deleteList(${coffeeList.uri})" })
            assertTrue(store.lists().isEmpty())
            assertEquals("Deleted “Coffee”.", messages.last())

            scanGate.complete(Unit)
            runCurrent()
            assertTrue(
                writer.own.value.lists
                    .isEmpty(),
            )
            assertTrue(store.lists().isEmpty())
        }

    @Test
    fun failedDeleteCollectionReportsPlainErrorAndKeepsCollectionAcrossConcurrentScan() =
        runTest {
            writes.scans =
                mapOf(
                    false to ListScan(listOf(coffeeList), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            // Hold both the scan and the delete call so the scan completes while DeleteList is still queued.
            val scanGate = CompletableDeferred<Unit>()
            val deleteGate = CompletableDeferred<Unit>()
            writes.listGate = scanGate
            writer.refreshLists()
            runCurrent()
            writes.listGate = null
            writes.gate = deleteGate
            writes.failures.addLast(CoreFailure.Other("not allowed"))
            writer.deleteList(coffeeList)
            runCurrent()
            assertTrue(
                writer.own.value.lists
                    .isEmpty(),
            )

            scanGate.complete(Unit)
            runCurrent()
            // Still hidden while DeleteList is in flight, but kept in store until confirmed.
            assertTrue(
                writer.own.value.lists
                    .isEmpty(),
            )
            assertEquals(listOf(coffeeList.uri), store.lists().map { it.uri })

            deleteGate.complete(Unit)
            runCurrent()
            assertTrue("Couldn't delete the collection “Coffee”: not allowed" in messages)
            assertEquals(
                listOf(coffeeList.uri),
                writer.own.value.lists
                    .map { it.uri },
            )
        }

    @Test
    fun removeFromCollectionWithNullSummaryPreservesPartialFlagForUndo() =
        runTest {
            writes.scans =
                mapOf(
                    false to ListScan(listOf(coffeeList), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            writer.addToList(
                WriteTarget(target.uri, target.name, summary = "Zürich", summaryPartial = true),
                coffeeList,
            )
            runCurrent()
            assertTrue(store.placeSummaries.getValue(target.uri).partial)

            // Matches SavedRoute's onRemoveFromList target (summary = null so partial is preserved).
            val removeTarget = WriteTarget(target.uri, target.name, summary = null)
            writer.removeFromList(removeTarget, setOf(target.uri), coffeeList)
            runCurrent()
            assertTrue(store.placeSummaries.getValue(target.uri).partial)

            writer.addToList(removeTarget, coffeeList)
            runCurrent()
            assertTrue(store.placeSummaries.getValue(target.uri).partial)
            assertEquals("Zürich", writer.own.value.summaries[target.uri])
        }

    @Test
    fun updateListRevisesPhoneCollectionWithoutMovingItsPosition() =
        runTest {
            val first =
                OwnList(
                    uri = "phone:first",
                    kept = Kept.Phone,
                    name = "First",
                    items = listOf(target.uri, "geo:47.37,8.54"),
                    notes = mapOf(target.uri to "Old note"),
                    description = "Desc",
                )
            val second = OwnList(uri = "phone:second", kept = Kept.Phone, name = "Second", items = emptyList())
            phone.data = PhoneData(lists = listOf(first, second))
            val writer = controller()
            runCurrent()

            writer.updateList(
                first,
                CollectionRevision(
                    name = "\u0085Renamed\u3000",
                    setDescription = true,
                    description = "   ",
                    order = listOf("geo:47.37,8.54", target.uri),
                    notes = mapOf(target.uri to "   ", "geo:47.37,8.54" to "  Quiet corner  "),
                ),
            )
            runCurrent()

            assertEquals(
                listOf("phone:first", "phone:second"),
                writer.own.value.lists
                    .map { it.uri },
            )
            val updated =
                writer.own.value.lists
                    .first()
            assertEquals("Renamed", updated.name)
            assertEquals(null, updated.description)
            assertEquals(listOf("geo:47.37,8.54", target.uri), updated.items)
            assertEquals(mapOf("geo:47.37,8.54" to "Quiet corner"), updated.notes)
            assertEquals(updated, phone.data.lists.first { it.uri == "phone:first" })
            assertTrue("Saved changes to “Renamed”." in messages)
        }

    @Test
    fun updateListQueuesAndSendsHomeserverRevision() =
        runTest {
            val second = "https://www.openstreetmap.org/node/2"
            val remote =
                OwnList(
                    uri = "pubky://$ME/pub/social/v1/posts/L1",
                    kept = Kept.Public,
                    name = "Coffee",
                    items = listOf(target.uri, second),
                )
            writes.scans =
                mapOf(
                    false to ListScan(listOf(remote), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            val gate = CompletableDeferred<Unit>()
            writes.gate = gate
            writer.updateList(
                remote,
                CollectionRevision(
                    name = "Coffee spots",
                    setDescription = true,
                    description = "Open early",
                    order = listOf(second, target.uri),
                    notes = mapOf(second to "Great terrace"),
                ),
            )
            runCurrent()

            val pending =
                writer.own.value.lists
                    .single()
            assertTrue(pending.pending)
            assertEquals("Coffee spots", pending.name)
            assertEquals(listOf(second, target.uri), pending.items)
            assertEquals(mapOf(second to "Great terrace"), pending.notes)

            gate.complete(Unit)
            runCurrent()

            val sent =
                writer.own.value.lists
                    .single()
            assertFalse(sent.pending)
            assertEquals("Coffee spots", sent.name)
            assertEquals("Open early", sent.description)
            assertEquals(listOf(second, target.uri), sent.items)
            assertEquals(mapOf(second to "Great terrace"), sent.notes)
            assertTrue(writes.calls.any { it.startsWith("reviseList(${remote.uri},") })
            assertEquals(sent, store.lists().single())
        }

    @Test
    fun updateListIgnoresBlankTitleAndNoOpRevision() =
        runTest {
            val remote =
                OwnList(
                    uri = "pubky://$ME/pub/social/v1/posts/L1",
                    kept = Kept.Public,
                    name = "Coffee",
                    items = listOf(target.uri),
                )
            writes.scans =
                mapOf(
                    false to ListScan(listOf(remote), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()
            writes.calls.clear()

            writer.updateList(remote, CollectionRevision(name = "\u0085 "))
            writer.updateList(remote, CollectionRevision())
            runCurrent()

            assertTrue(writes.calls.none { it.startsWith("reviseList") })
        }

    @Test
    fun failedUpdateListReportsPlainErrorAndRevertsOptimisticChanges() =
        runTest {
            val second = "https://www.openstreetmap.org/node/2"
            val remote =
                OwnList(
                    uri = "pubky://$ME/pub/social/v1/posts/L1",
                    kept = Kept.Public,
                    name = "Coffee",
                    items = listOf(target.uri, second),
                    notes = mapOf(target.uri to "Original"),
                )
            writes.scans =
                mapOf(
                    false to ListScan(listOf(remote), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            val gate = CompletableDeferred<Unit>()
            writes.gate = gate
            writes.failures.addLast(CoreFailure.Other("not allowed"))
            writer.updateList(
                remote,
                CollectionRevision(
                    name = "Broken edit",
                    order = listOf(second, target.uri),
                    notes = mapOf(target.uri to "Edited"),
                ),
            )
            runCurrent()
            assertEquals(
                "Broken edit",
                writer.own.value.lists
                    .single()
                    .name,
            )
            assertTrue(
                writer.own.value.lists
                    .single()
                    .pending,
            )

            gate.complete(Unit)
            runCurrent()

            assertTrue("Couldn't update the collection: not allowed" in messages)
            val reverted =
                writer.own.value.lists
                    .single()
            assertFalse(reverted.pending)
            assertEquals("Coffee", reverted.name)
            assertEquals(listOf(target.uri, second), reverted.items)
            assertEquals(mapOf(target.uri to "Original"), reverted.notes)
        }

    @Test
    fun updateListConfirmedDuringConcurrentScanKeepsRevisedVersion() =
        runTest {
            val second = "https://www.openstreetmap.org/node/2"
            val remote =
                OwnList(
                    uri = "pubky://$ME/pub/social/v1/posts/L1",
                    kept = Kept.Public,
                    name = "Coffee",
                    items = listOf(target.uri, second),
                )
            writes.scans =
                mapOf(
                    false to ListScan(listOf(remote), emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            val scanGate = CompletableDeferred<Unit>()
            writes.listGate = scanGate
            writer.refreshLists()
            runCurrent()
            writes.listGate = null

            writer.updateList(
                remote,
                CollectionRevision(name = "Revised", notes = mapOf(second to "Terrace")),
            )
            runCurrent()
            scanGate.complete(Unit)
            runCurrent()

            val kept =
                writer.own.value.lists
                    .single()
            assertEquals("Revised", kept.name)
            assertEquals(mapOf(second to "Terrace"), kept.notes)
        }

    @Test
    fun saveStoresTimestampAndReflectsInSavedEntry() =
        runTest {
            signedIn()
            val writer = controller()

            writer.save(target)
            runCurrent()

            val cachedSaved = cached.bookmarks.single()
            assertEquals(1_000L, cachedSaved.savedAt)
            assertEquals(
                1_000L,
                writer.own.value.saved
                    .single()
                    .savedAt,
            )
        }

    @Test
    fun unsaveManyRemovesPhoneAndHomeserverBookmarksAndUndoRestoresThem() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            phone.save(PhoneSaved(phonePlace, "Phone spot", savedAt = 400L, point = GeoPoint(47.37, 8.54), summary = "Park"))
            phone.putPointPlace(phonePlace)
            signedIn()
            val writer = controller()
            writer.save(WriteTarget(OSM, "Conditorei Schober", SCHOBER, summary = SCHOBER_SUMMARY))
            runCurrent()
            assertEquals(2, writer.own.value.saved.size)

            messages.clear()
            actions.clear()
            val items =
                writer.own.value.saved.map {
                    BookmarkActionTarget(
                        kept = it.kept,
                        target = WriteTarget(it.place, it.name, it.point, it.pointPage, it.summary),
                        savedAt = it.savedAt,
                    )
                }
            writer.unsaveMany(items)
            runCurrent()

            assertTrue(
                writer.own.value.saved
                    .isEmpty(),
            )
            assertTrue(phone.data.saved.isEmpty())
            assertTrue(cached.bookmarks.isEmpty())
            val undo = actions.single { it.text == "Removed 2 bookmarks." }
            assertEquals("Undo", undo.actionLabel)

            undo.action!!.invoke()
            runCurrent()

            assertEquals(2, writer.own.value.saved.size)
            assertEquals(
                400L,
                phone.data.saved
                    .single()
                    .savedAt,
            )
            assertEquals(
                "Park",
                phone.data.saved
                    .single()
                    .summary,
            )
            assertTrue(phonePlace in writer.own.value.pointPlaces)
            assertEquals(1_000L, cached.bookmarks.single().savedAt)
        }

    @Test
    fun unsaveManyUndoPreservesPartialSummaryAndAddManyPreservesPointPage() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            phone.save(
                PhoneSaved(
                    phonePlace,
                    "Phone spot",
                    savedAt = 400L,
                    point = GeoPoint(47.37, 8.54),
                    summary = "Zürich",
                    summaryPartial = true,
                ),
            )
            phone.putPointPlace(phonePlace)
            val phoneList = OwnList("phone:1", Kept.Phone, "Spots", emptyList())
            phone.putList(phoneList)
            signedIn()
            val writer = controller()
            writer.save(WriteTarget(OSM, "Schober", SCHOBER, summary = "Altstadt, Zürich", summaryPartial = true))
            runCurrent()

            actions.clear()
            writer.unsaveMany(
                writer.own.value.saved.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name, it.point, it.pointPage), it.savedAt)
                },
            )
            runCurrent()
            actions.single { it.text == "Removed 2 bookmarks." }.action!!.invoke()
            runCurrent()

            assertTrue(
                phone.data.saved
                    .single()
                    .summaryPartial,
            )
            assertTrue(store.placeSummaries.getValue(OSM).partial)
            writer.remember(
                WriteTarget(phonePlace, "Phone spot", GeoPoint(47.37, 8.54), summary = "Park · Altstadt", summaryPartial = false),
                setOf(phonePlace),
            )
            writer.remember(WriteTarget(OSM, "Schober", SCHOBER, summary = SCHOBER_SUMMARY, summaryPartial = false), setOf(OSM))
            runCurrent()
            assertEquals(
                "Park · Altstadt",
                phone.data.saved
                    .single()
                    .summary,
            )
            assertFalse(
                phone.data.saved
                    .single()
                    .summaryPartial,
            )
            assertEquals(SCHOBER_SUMMARY, store.placeSummaries.getValue(OSM).text)
            assertFalse(store.placeSummaries.getValue(OSM).partial)

            // Adding a dropped-pin bookmark with pointPage = true keeps it in pointPlaces.
            writer.addManyToList(
                listOf(WriteTarget(phonePlace, "Phone spot", GeoPoint(47.37, 8.54), pointPage = true)),
                phoneList,
            )
            runCurrent()
            assertTrue(phonePlace in writer.own.value.pointPlaces)
        }

    @Test
    fun addManyToListSkipsExistingChecksCapacityAndUndoRemovesAdded() =
        runTest {
            val second = "https://www.openstreetmap.org/node/2"
            val third = "https://www.openstreetmap.org/node/3"
            val phoneList = OwnList("phone:1", Kept.Phone, "Phone spots", listOf(OSM))
            phone.putList(phoneList)
            val homeList = OwnList("pubky://$ME/pub/social/v1/posts/0034A", Kept.Public, "Public spots", listOf(OSM))
            writes.scans = mapOf(false to ListScan(listOf(homeList), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            runCurrent()
            val targets =
                listOf(
                    WriteTarget(OSM, "Schober", SCHOBER),
                    WriteTarget(second, "Second", GeoPoint(47.38, 8.55)),
                    WriteTarget(third, "Third", GeoPoint(47.39, 8.56)),
                )
            actions.clear()
            writer.addManyToList(targets, phoneList)
            runCurrent()

            val updatedPhone =
                writer.own.value.lists
                    .first { it.uri == phoneList.uri }
            assertEquals(listOf(OSM, second, third), updatedPhone.items)
            val phoneUndo = actions.single { it.text == "Added 2 places to “Phone spots”." }
            phoneUndo.action!!.invoke()
            runCurrent()
            assertEquals(
                listOf(OSM),
                writer.own.value.lists
                    .first { it.uri == phoneList.uri }
                    .items,
            )

            // Homeserver batch add + Undo
            actions.clear()
            writer.addManyToList(targets, homeList)
            runCurrent()
            assertEquals(
                listOf(OSM, second, third),
                writer.own.value.lists
                    .first { it.uri == homeList.uri }
                    .items,
            )
            val homeUndo = actions.first { it.text.startsWith("Added 2 places to “Public spots”.") }
            homeUndo.action!!.invoke()
            runCurrent()
            assertEquals(
                listOf(OSM),
                writer.own.value.lists
                    .first { it.uri == homeList.uri }
                    .items,
            )

            // Capacity check: 99 items leaves room for 1 only.
            val nearlyFull = phoneList.copy(uri = "phone:99", items = (1..99).map { "https://www.openstreetmap.org/node/$it" })
            phone.putList(nearlyFull)
            messages.clear()
            writer.addManyToList(
                listOf(WriteTarget("https://osm.org/node/200", "A"), WriteTarget("https://osm.org/node/201", "B")),
                nearlyFull,
            )
            runCurrent()
            assertTrue(messages.any { "only fit 1 more place" in it })
        }

    @Test
    fun createListWithPlacesCreatesCollectionWithAllSelectedPlaces() =
        runTest {
            signedIn()
            val writer = controller()
            val t1 = WriteTarget(OSM, "Schober", SCHOBER)
            val t2 = WriteTarget(GOOGLE, "Lindenhof", GeoPoint(47.3729, 8.5408))

            writer.createListWithPlaces(listOf(t1, t2), "Morning walk", Kept.Phone, "Two stops")
            runCurrent()
            val createdPhone =
                writer.own.value.lists
                    .single { it.kept == Kept.Phone }
            assertEquals(listOf(OSM, GOOGLE), createdPhone.items)
            assertEquals("Two stops", createdPhone.description)

            writer.createListWithPlaces(listOf(t1, t2), "Public walk", Kept.Public)
            runCurrent()
            val createdHome =
                writer.own.value.lists
                    .single { it.kept == Kept.Public }
            assertEquals(listOf(OSM, GOOGLE), createdHome.items)
        }

    @Test
    fun addManyToList30PlacesWritesOneVersionRefusalAddsNothingAndUndoWritesOneVersion() =
        runTest {
            val concurrentOther = "https://www.openstreetmap.org/node/999"
            val homeList =
                OwnList(
                    uri = "pubky://$ME/pub/social/v1/posts/0034B",
                    kept = Kept.Public,
                    name = "Big spots",
                    items = listOf(OSM),
                )
            writes.scans = mapOf(false to ListScan(listOf(homeList), emptyList()), true to ListScan(emptyList(), emptyList()))
            signedIn()
            val writer = controller()
            runCurrent()

            val batch = (1001..1030).map { WriteTarget("https://www.openstreetmap.org/node/$it", "Place $it") }
            writes.calls.clear()
            actions.clear()
            var accepted: Boolean? = null
            writer.addManyToList(batch, homeList) { accepted = it }
            runCurrent()

            assertEquals(true, accepted)
            assertEquals(listOf("editListMany(${homeList.uri}, count=30, remove=false)"), writes.calls)
            assertEquals(
                31,
                writer.own.value.lists
                    .single()
                    .items.size,
            )

            // Undo removes all 30 in a single editListMany version.
            writes.calls.clear()
            actions.single { it.text.startsWith("Added 30 places to “Big spots”.") }.action!!.invoke()
            runCurrent()
            assertEquals(listOf("editListMany(${homeList.uri}, count=30, remove=true)"), writes.calls)
            assertEquals(
                listOf(OSM),
                writer.own.value.lists
                    .single()
                    .items,
            )

            // Homeserver refusal drops the single batch op cleanly, keeps concurrent items, and names the error.
            val remoteWithOther = homeList.copy(items = listOf(OSM, concurrentOther))
            writes.scans =
                mapOf(false to ListScan(listOf(remoteWithOther), emptyList()), true to ListScan(emptyList(), emptyList()))
            writer.refreshLists()
            runCurrent()
            messages.clear()
            writes.calls.clear()
            writes.failures.addLast(CoreFailure.Other("a collection holds at most 100 places"))
            writer.addManyToList(batch, remoteWithOther)
            runCurrent()

            assertEquals(1, writes.calls.count { it.startsWith("editListMany(") })
            assertEquals(
                listOf(OSM, concurrentOther),
                writer.own.value.lists
                    .single()
                    .items,
            )
            assertTrue(messages.any { "Couldn't add the places to the collection" in it && "100 places" in it })

            // Local capacity refusal reports accepted = false so selection stays.
            val nearlyFull = homeList.copy(uri = "phone:99", items = (1..99).map { "https://www.openstreetmap.org/node/$it" })
            phone.putList(nearlyFull)
            var fitAccepted: Boolean? = null
            writer.addManyToList(
                listOf(WriteTarget("https://osm.org/node/200", "A"), WriteTarget("https://osm.org/node/201", "B")),
                nearlyFull,
            ) { fitAccepted = it }
            runCurrent()
            assertEquals(false, fitAccepted)
        }

    @Test
    fun unsaveManyMidBatchNetworkFailurePausesAndFlushCompletes() =
        runTest {
            val second = "https://www.openstreetmap.org/node/2"
            val initialBookmarks =
                listOf(
                    CachedBookmark("/priv/social/v1/bookmarks/a.json", OSM, savedAt = 200L),
                    CachedBookmark("/priv/social/v1/bookmarks/b.json", second, savedAt = 300L),
                )
            signedIn()
            account.value = (account.value as AccountState.SignedIn).let { it.copy(cached = it.cached.copy(bookmarks = initialBookmarks)) }
            val writer = controller()
            runCurrent()

            writes.failures.addLast(null)
            writes.failures.addLast(CoreFailure.Network("offline"))
            val items =
                writer.own.value.saved.sortedBy { it.place }.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name), it.savedAt)
                }
            writer.unsaveMany(items)
            runCurrent()
            assertTrue(writer.own.value.offline)
            assertEquals(1, writer.own.value.pending)
            assertEquals(1, cached.bookmarks.size)

            writer.flush()
            runCurrent()
            assertFalse(writer.own.value.offline)
            assertEquals(0, writer.own.value.pending)
            assertTrue(cached.bookmarks.isEmpty())
        }

    @Test
    fun unsaveManyMidBatchRefusalDropsFailedItemAndKeepsItSaved() =
        runTest {
            val second = "https://www.openstreetmap.org/node/2"
            val initialBookmarks =
                listOf(
                    CachedBookmark("/priv/social/v1/bookmarks/a.json", OSM, savedAt = 200L),
                    CachedBookmark("/priv/social/v1/bookmarks/b.json", second, savedAt = 300L),
                )
            signedIn()
            account.value = (account.value as AccountState.SignedIn).let { it.copy(cached = it.cached.copy(bookmarks = initialBookmarks)) }
            val writer = controller()
            runCurrent()

            messages.clear()
            actions.clear()
            writes.failures.addLast(null)
            writes.failures.addLast(CoreFailure.Other("refused"))
            val toRemove =
                listOf(
                    BookmarkActionTarget(Kept.Private, WriteTarget(OSM, "Schober"), savedAt = 200L),
                    BookmarkActionTarget(Kept.Private, WriteTarget(second, "Second"), savedAt = 300L),
                )
            writer.unsaveMany(toRemove)
            runCurrent()

            assertTrue("Couldn't remove the bookmark: refused" in messages)
            assertEquals(listOf(second), cached.bookmarks.map { it.place })
            assertEquals(
                listOf(second),
                writer.own.value.saved
                    .map { it.place },
            )
        }

    @Test
    fun restoreBookmarksPreservesZeroSavedAtOnUndatedBookmarks() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            phone.save(PhoneSaved(phonePlace, "Undated phone", savedAt = 0L, point = GeoPoint(47.37, 8.54)))
            signedIn()
            val bookmark = CachedBookmark("/priv/social/v1/bookmarks/a.json", OSM, savedAt = 0L)
            account.value =
                (account.value as AccountState.SignedIn).let {
                    it.copy(cached = it.cached.copy(bookmarks = listOf(bookmark)))
                }
            val writer = controller()
            runCurrent()

            actions.clear()
            writer.unsaveMany(
                writer.own.value.saved.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name, it.point, it.pointPage), it.savedAt)
                },
            )
            runCurrent()
            actions.single { it.text == "Removed 2 bookmarks." }.action!!.invoke()
            runCurrent()

            assertEquals(
                0L,
                phone.data.saved
                    .single()
                    .savedAt,
            )
            assertEquals(0L, cached.bookmarks.single().savedAt)
        }

    @Test
    fun unsaveManyQueuesHomeserverPartBeforeRemovingPhoneBookmarks() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            phone.save(PhoneSaved(phonePlace, "Phone spot", savedAt = 400L, point = GeoPoint(47.37, 8.54)))
            signedIn()
            val failingOutbox =
                object : MemoryWriteStore() {
                    var failEnqueue = false

                    override fun enqueue(op: WriteOp): QueuedOp {
                        check(!failEnqueue) { "outbox full" }
                        return super.enqueue(op)
                    }
                }
            val writer = controller(writeStore = failingOutbox)
            writer.save(WriteTarget(OSM, "Conditorei Schober", SCHOBER))
            runCurrent()
            failingOutbox.failEnqueue = true

            var accepted: Boolean? = null
            val items =
                writer.own.value.saved.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name, it.point, it.pointPage), it.savedAt)
                }
            writer.unsaveMany(items) { accepted = it }
            runCurrent()

            assertEquals(false, accepted)
            assertEquals(listOf(phonePlace), phone.data.saved.map { it.place })
            assertEquals(
                setOf(phonePlace, OSM),
                writer.own.value.saved
                    .map { it.place }
                    .toSet(),
            )
        }

    @Test
    fun unsaveManyRefusalOnHomeserverKeepsUndoForRemovedPhoneBookmark() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            phone.save(PhoneSaved(phonePlace, "Phone spot", savedAt = 400L, point = GeoPoint(47.37, 8.54), summary = "Park"))
            phone.putPointPlace(phonePlace)
            signedIn()
            val writer = controller()
            writer.save(WriteTarget(OSM, "Conditorei Schober", SCHOBER, summary = SCHOBER_SUMMARY))
            runCurrent()

            messages.clear()
            actions.clear()
            writes.failures.addLast(CoreFailure.Other("refused"))
            var accepted: Boolean? = null
            val items =
                writer.own.value.saved.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name, it.point, it.pointPage, it.summary), it.savedAt)
                }
            writer.unsaveMany(items) { accepted = it }
            runCurrent()

            assertEquals(true, accepted)
            assertTrue(phone.data.saved.isEmpty())
            assertEquals(
                listOf(OSM),
                writer.own.value.saved
                    .map { it.place },
            )
            val refusal = actions.last()
            assertEquals("Couldn't remove the bookmark: refused", refusal.text)
            assertEquals("Undo", refusal.actionLabel)

            refusal.action!!.invoke()
            runCurrent()

            assertEquals(listOf(phonePlace), phone.data.saved.map { it.place })
            assertEquals(
                "Park",
                phone.data.saved
                    .single()
                    .summary,
            )
            assertEquals(
                setOf(phonePlace, OSM),
                writer.own.value.saved
                    .map { it.place }
                    .toSet(),
            )
        }

    @Test
    fun unsaveManyMidBatchRefusalKeepsUndoForPhoneAndConfirmedHomeserverBookmarks() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            val second = "https://www.openstreetmap.org/node/2"
            phone.save(PhoneSaved(phonePlace, "Phone spot", savedAt = 400L, point = GeoPoint(47.37, 8.54)))
            signedIn()
            account.value =
                (account.value as AccountState.SignedIn).let {
                    it.copy(
                        cached =
                            it.cached.copy(
                                bookmarks =
                                    listOf(
                                        CachedBookmark("/priv/social/v1/bookmarks/a.json", OSM, savedAt = 200L),
                                        CachedBookmark("/priv/social/v1/bookmarks/b.json", second, savedAt = 300L),
                                    ),
                            ),
                    )
                }
            val writer = controller()
            runCurrent()

            messages.clear()
            actions.clear()
            writes.failures.addLast(null)
            writes.failures.addLast(CoreFailure.Other("refused"))
            val items =
                listOf(
                    BookmarkActionTarget(Kept.Phone, WriteTarget(phonePlace, "Phone spot", GeoPoint(47.37, 8.54)), savedAt = 400L),
                    BookmarkActionTarget(Kept.Private, WriteTarget(OSM, "Schober"), savedAt = 200L),
                    BookmarkActionTarget(Kept.Private, WriteTarget(second, "Second"), savedAt = 300L),
                )
            writer.unsaveMany(items)
            runCurrent()

            assertEquals(
                listOf(second),
                writer.own.value.saved
                    .map { it.place },
            )
            val refusal = actions.last()
            assertEquals("Couldn't remove the bookmark: refused", refusal.text)
            assertEquals("Undo", refusal.actionLabel)

            refusal.action!!.invoke()
            runCurrent()

            assertEquals(listOf(phonePlace), phone.data.saved.map { it.place })
            assertEquals(setOf(OSM, second), cached.bookmarks.map { it.place }.toSet())
            assertEquals(
                setOf(phonePlace, OSM, second),
                writer.own.value.saved
                    .map { it.place }
                    .toSet(),
            )
        }

    @Test
    fun unsaveManyAuthFailureKeepsUndoForRemovedPhoneBookmarks() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            phone.save(PhoneSaved(phonePlace, "Phone spot", savedAt = 400L, point = GeoPoint(47.37, 8.54)))
            signedIn()
            val writer = controller()
            writer.save(WriteTarget(OSM, "Conditorei Schober", SCHOBER))
            runCurrent()

            messages.clear()
            actions.clear()
            writes.failures.addLast(CoreFailure.Auth("expired"))
            val items =
                writer.own.value.saved.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name, it.point, it.pointPage), it.savedAt)
                }
            writer.unsaveMany(items)
            runCurrent()
            account.value = AccountState.SignedOut()
            runCurrent()

            val authMessage = actions.last()
            assertEquals("Your sign-in has ended, so the change was not sent. Please sign in again.", authMessage.text)
            assertEquals("Undo", authMessage.actionLabel)

            authMessage.action!!.invoke()
            runCurrent()

            assertEquals(listOf(phonePlace), phone.data.saved.map { it.place })
            assertEquals(
                listOf(phonePlace),
                writer.own.value.saved
                    .map { it.place },
            )
        }

    @Test
    fun unsaveManyInitialUndoBeforeRefusalDoesNotOfferDuplicateUndo() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            phone.save(PhoneSaved(phonePlace, "Phone spot", savedAt = 400L, point = GeoPoint(47.37, 8.54)))
            signedIn()
            val writer = controller()
            writer.save(WriteTarget(OSM, "Conditorei Schober", SCHOBER))
            runCurrent()

            messages.clear()
            actions.clear()
            val gate = CompletableDeferred<Unit>()
            writes.gate = gate
            writes.failures.addLast(CoreFailure.Other("refused"))
            val items =
                writer.own.value.saved.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name, it.point, it.pointPage), it.savedAt)
                }
            writer.unsaveMany(items)
            runCurrent()

            actions.single { it.text == "Removed 2 bookmarks." }.action!!.invoke()
            runCurrent()
            actions.clear()
            gate.complete(Unit)
            runCurrent()

            val refusal = actions.single { it.text == "Couldn't remove the bookmark: refused" }
            assertNull(refusal.actionLabel)
            assertEquals(
                setOf(phonePlace, OSM),
                writer.own.value.saved
                    .map { it.place }
                    .toSet(),
            )
        }

    @Test
    fun unsaveManyHomeserverOnlyFirstItemRefusalHasNoUndo() =
        runTest {
            signedIn()
            val writer = controller()
            writer.save(WriteTarget(OSM, "Conditorei Schober", SCHOBER))
            runCurrent()

            messages.clear()
            actions.clear()
            writes.failures.addLast(CoreFailure.Other("refused"))
            val items =
                writer.own.value.saved.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name, it.point, it.pointPage), it.savedAt)
                }
            writer.unsaveMany(items)
            runCurrent()

            val refusal = actions.last()
            assertEquals("Couldn't remove the bookmark: refused", refusal.text)
            assertNull(refusal.actionLabel)
            assertEquals(
                listOf(OSM),
                writer.own.value.saved
                    .map { it.place },
            )
        }

    @Test
    fun unsaveManyHomeserverOnlyFirstRefusalKeepsUndoForRemainingPendingItem() =
        runTest {
            val second = "https://www.openstreetmap.org/node/2"
            signedIn()
            account.value =
                (account.value as AccountState.SignedIn).let {
                    it.copy(
                        cached =
                            it.cached.copy(
                                bookmarks =
                                    listOf(
                                        CachedBookmark("/priv/social/v1/bookmarks/a.json", OSM, savedAt = 200L),
                                        CachedBookmark("/priv/social/v1/bookmarks/b.json", second, savedAt = 300L),
                                    ),
                            ),
                    )
                }
            val writer = controller()
            runCurrent()

            messages.clear()
            actions.clear()
            writes.failures.addLast(CoreFailure.Other("refused"))
            writes.failures.addLast(null)
            val items =
                listOf(
                    BookmarkActionTarget(Kept.Private, WriteTarget(OSM, "Schober"), savedAt = 200L),
                    BookmarkActionTarget(Kept.Private, WriteTarget(second, "Second"), savedAt = 300L),
                )
            writer.unsaveMany(items)
            runCurrent()

            assertEquals(
                listOf(OSM),
                writer.own.value.saved
                    .map { it.place },
            )
            val refusal = actions.last()
            assertEquals("Couldn't remove the bookmark: refused", refusal.text)
            assertEquals("Undo", refusal.actionLabel)

            refusal.action!!.invoke()
            runCurrent()

            assertEquals(setOf(OSM, second), cached.bookmarks.map { it.place }.toSet())
            assertEquals(
                setOf(OSM, second),
                writer.own.value.saved
                    .map { it.place }
                    .toSet(),
            )
        }

    @Test
    fun unsaveManyMixedRefusalUndoWhileLaterItemPendingRestoresPhoneAndPendingHomeserver() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            val second = "https://www.openstreetmap.org/node/2"
            phone.save(PhoneSaved(phonePlace, "Phone spot", savedAt = 400L, point = GeoPoint(47.37, 8.54)))
            signedIn()
            account.value =
                (account.value as AccountState.SignedIn).let {
                    it.copy(
                        cached =
                            it.cached.copy(
                                bookmarks =
                                    listOf(
                                        CachedBookmark("/priv/social/v1/bookmarks/a.json", OSM, savedAt = 200L),
                                        CachedBookmark("/priv/social/v1/bookmarks/b.json", second, savedAt = 300L),
                                    ),
                            ),
                    )
                }
            val writer = controller()
            runCurrent()

            messages.clear()
            actions.clear()
            writes.failures.addLast(CoreFailure.Other("refused"))
            val items =
                listOf(
                    BookmarkActionTarget(Kept.Phone, WriteTarget(phonePlace, "Phone spot", GeoPoint(47.37, 8.54)), savedAt = 400L),
                    BookmarkActionTarget(Kept.Private, WriteTarget(OSM, "Schober"), savedAt = 200L),
                    BookmarkActionTarget(Kept.Private, WriteTarget(second, "Second"), savedAt = 300L),
                )
            val gate = CompletableDeferred<Unit>()
            writes.gate = gate
            writer.unsaveMany(items)
            runCurrent()
            val secondGate = CompletableDeferred<Unit>()
            writes.gate = secondGate
            gate.complete(Unit)
            runCurrent()

            val refusal = actions.last()
            assertEquals("Couldn't remove the bookmark: refused", refusal.text)
            assertEquals("Undo", refusal.actionLabel)

            // Tapping Undo while the later item is still queued restores both the phone item and the pending item.
            refusal.action!!.invoke()
            runCurrent()
            secondGate.complete(Unit)
            runCurrent()

            assertEquals(listOf(phonePlace), phone.data.saved.map { it.place })
            assertEquals(setOf(OSM, second), cached.bookmarks.map { it.place }.toSet())
            assertEquals(
                setOf(phonePlace, OSM, second),
                writer.own.value.saved
                    .map { it.place }
                    .toSet(),
            )
        }

    @Test
    fun unsaveManyNetworkFailureThenLaterRefusalKeepsUndoForRemovedPhoneBookmark() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            phone.save(PhoneSaved(phonePlace, "Phone spot", savedAt = 400L, point = GeoPoint(47.37, 8.54)))
            signedIn()
            val writer = controller()
            writer.save(WriteTarget(OSM, "Conditorei Schober", SCHOBER))
            runCurrent()

            messages.clear()
            actions.clear()
            writes.failures.addLast(CoreFailure.Network("offline"))
            writes.failures.addLast(CoreFailure.Other("refused"))
            val items =
                writer.own.value.saved.map {
                    BookmarkActionTarget(it.kept, WriteTarget(it.place, it.name, it.point, it.pointPage), it.savedAt)
                }
            writer.unsaveMany(items)
            runCurrent()
            assertTrue(writer.own.value.offline)

            writer.flush()
            runCurrent()

            val refusal = actions.last()
            assertEquals("Couldn't remove the bookmark: refused", refusal.text)
            assertEquals("Undo", refusal.actionLabel)

            refusal.action!!.invoke()
            runCurrent()

            assertEquals(listOf(phonePlace), phone.data.saved.map { it.place })
            assertEquals(
                setOf(phonePlace, OSM),
                writer.own.value.saved
                    .map { it.place }
                    .toSet(),
            )
        }

    @Test
    fun restoreBookmarksQueuesHomeserverPartBeforeSavingPhoneBookmarks() =
        runTest {
            val phonePlace = "geo:47.37,8.54"
            signedIn()
            val failingOutbox =
                object : MemoryWriteStore() {
                    override fun enqueue(op: WriteOp): QueuedOp {
                        error("outbox full")
                    }
                }
            val writer = controller(writeStore = failingOutbox)
            writer.restoreBookmarks(
                listOf(
                    BookmarkActionTarget(Kept.Phone, WriteTarget(phonePlace, "Phone spot", GeoPoint(47.37, 8.54)), savedAt = 400L),
                    BookmarkActionTarget(Kept.Private, WriteTarget(OSM, "Conditorei Schober", SCHOBER), savedAt = 1_000L),
                ),
            )
            runCurrent()

            assertTrue(phone.data.saved.isEmpty())
            assertTrue(
                writer.own.value.saved
                    .isEmpty(),
            )
        }

    @Test
    fun homeserverPostsAreLoadedCachedRefreshedAndClearedOnSignOut() =
        runTest {
            val remotePost =
                CachedOwnPost(
                    uri = "pubky://$ME/pub/social/v1/posts/P0",
                    place = OSM,
                    kind = "note",
                    text = "Written on another phone",
                    at = 1_795_500_000_000L,
                )
            val nonPlacePost =
                CachedOwnPost(
                    uri = "pubky://$ME/pub/social/v1/posts/P_NEWS",
                    place = ARTICLE,
                    kind = "note",
                    text = "An article reply",
                    at = 1_795_400_000_000L,
                )
            val places = FakeWebPagePlaces()
            webPages = places
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = listOf(remotePost, nonPlacePost)),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            assertTrue(writer.own.value.postsKnown)
            assertTrue(writer.own.value.postsLoaded)
            assertEquals(
                listOf("Written on another phone"),
                writer.own.value.posts
                    .map { it.text },
            )
            assertEquals(
                listOf(OSM),
                writer.own.value.posts
                    .map { it.place },
            )
            assertEquals(2, store.posts().size, "raw scan kept in store while non-place web pages stay filtered from UI")

            // Refreshing lists later keeps postsKnown true instead of flashing the count off.
            writer.refreshLists()
            assertTrue(writer.own.value.postsKnown)
            runCurrent()
            assertTrue(writer.own.value.postsKnown)

            // Signing out clears posts from OwnData (AccountCache.clear wipes the disk table).
            account.value = AccountState.SignedOut()
            runCurrent()
            assertTrue(
                writer.own.value.posts
                    .isEmpty(),
            )
            assertFalse(writer.own.value.postsLoaded)
            assertTrue(writer.own.value.postsKnown, "signed out, this phone's posts are all")
        }

    @Test
    fun unreadPostFoldersPreserveCachedPostUntilNextScan() =
        runTest {
            val kept = CachedOwnPost("pubky://$ME/pub/social/v1/posts/P_UNREAD", OSM, "note", "Cached note", 100L)
            store.replacePosts(listOf(kept))
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), unreadPostIds = listOf("P_UNREAD"), posts = emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            assertEquals(listOf(kept), store.posts())
            assertEquals(
                listOf("Cached note"),
                writer.own.value.posts
                    .map { it.text },
            )
            assertTrue(writer.own.value.postsKnown)
            assertFalse(writer.own.value.postsLoaded)
        }

    @Test
    fun cappedScanKeepsOlderCachedPostsAndCollectionsUntilComplete() =
        runTest {
            val oldPost = CachedOwnPost("pubky://$ME/pub/social/v1/posts/0034A00000001", OSM, "note", "Older post", 100L)
            val deletedNewPost = CachedOwnPost("pubky://$ME/pub/social/v1/posts/0034A00000009", OSM, "note", "Deleted newer", 200L)
            val oldList = OwnList("pubky://$ME/pub/social/v1/posts/0034A00000002", Kept.Public, "Old trips", listOf(OSM))
            val deletedNewList = OwnList("pubky://$ME/pub/social/v1/posts/0034A00000008", Kept.Public, "Deleted trips", listOf(OSM))
            val newerPost = CachedOwnPost("pubky://$ME/pub/social/v1/posts/0034A00000006", OSM, "note", "Scanned newer", 300L)
            store.replacePosts(listOf(deletedNewPost, oldPost))
            store.replaceLists(false, listOf(deletedNewList, oldList))
            writes.scans =
                mapOf(
                    false to
                        ListScan(
                            lists = emptyList(),
                            otherPostIds = listOf("OTHER1"),
                            posts = listOf(newerPost),
                            complete = false,
                            oldestScannedId = "0034A00000005",
                        ),
                    true to ListScan(emptyList(), emptyList(), complete = true),
                )
            signedIn()
            val writer = controller()
            runCurrent()

            assertFalse(writer.own.value.postsLoaded)
            assertFalse(writer.own.value.listsLoaded)
            assertEquals(listOf(newerPost, oldPost), store.posts())
            assertEquals(
                listOf("Scanned newer", "Older post"),
                writer.own.value.posts
                    .map { it.text },
            )
            assertEquals(listOf(oldList), store.lists())
            assertEquals(
                listOf("Old trips"),
                writer.own.value.lists
                    .map { it.name },
            )

            // Next scan finishes the remainder and marks both complete.
            writes.scans =
                mapOf(
                    false to
                        ListScan(
                            lists = listOf(oldList),
                            otherPostIds = emptyList(),
                            posts = listOf(newerPost, oldPost),
                            complete = true,
                            oldestScannedId = "0034A00000001",
                        ),
                    true to ListScan(emptyList(), emptyList(), complete = true),
                )
            writer.refreshLists()
            runCurrent()

            assertTrue(writer.own.value.postsLoaded)
            assertTrue(writer.own.value.listsLoaded)
        }

    @Test
    fun writesConfirmedWhileScanEndsSurviveInBothActionQueueOrders() =
        runTest {
            // Order 1: sent() -> confirm() runs AFTER listsJob has finished and enqueued listsLoaded()
            // (so listsJob.isActive is false, while listsLoading is still true), BEFORE listsLoaded() runs.
            val privateGate = CompletableDeferred<Unit>()
            writes.listsRead = { isPrivate -> if (!isPrivate) writes.listGate = privateGate }
            signedIn()
            val writer = controller()
            assertTrue(writer.own.value.listsLoading)

            val writeGate = CompletableDeferred<Unit>()
            writes.gate = writeGate
            writer.createList(target, "Late cafe list", Kept.Private)
            runCurrent()

            // listsJob is suspended in lists(private = true) with no suspension points left before
            // returning and enqueuing listsLoaded(). Completing writeGate then privateGate makes
            // StandardTestDispatcher run sendJob (enqueues sent()), then listsJob (enqueues listsLoaded()
            // and finishes so isActive == false), then actions runs sent() before listsLoaded().
            writeGate.complete(Unit)
            privateGate.complete(Unit)
            runCurrent()

            val createdList =
                writer.own.value.lists
                    .single()
            assertEquals("Late cafe list", createdList.name)
            assertEquals(listOf("Late cafe list"), store.lists().map { it.name })

            // Same race for a post confirmed while a new scan ends.
            val postPrivateGate = CompletableDeferred<Unit>()
            writes.scans = mapOf(false to ListScan(emptyList(), emptyList()), true to ListScan(listOf(createdList), emptyList()))
            writes.listGate = null
            writes.listsRead = { isPrivate -> if (!isPrivate) writes.listGate = postPrivateGate }
            val postGate = CompletableDeferred<Unit>()
            writes.gate = postGate
            writer.refreshLists()
            runCurrent()
            writer.post(target, "Post during ending scan")
            runCurrent()

            postGate.complete(Unit)
            postPrivateGate.complete(Unit)
            runCurrent()

            val sentPost =
                writer.own.value.posts
                    .single()
            assertEquals("Post during ending scan", sentPost.text)
            assertEquals(listOf("Post during ending scan"), store.posts().map { it.text })

            // Order 2: listsLoaded() runs BEFORE sent() -> confirm().
            val order2Post = CachedOwnPost(sentPost.uri!!, sentPost.place, "note", sentPost.text, sentPost.at)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = listOf(order2Post)),
                    true to ListScan(listOf(createdList), emptyList()),
                )
            writes.listsRead = {}
            writes.gate = CompletableDeferred()
            writes.listGate = CompletableDeferred()
            writer.refreshLists()
            runCurrent()
            writer.createList(target, "After scan list", Kept.Private)
            writer.post(target, "Post after scan")
            runCurrent()

            writes.listGate!!.complete(Unit)
            runCurrent()
            writes.gate!!.complete(Unit)
            runCurrent()

            assertEquals(
                setOf("Late cafe list", "After scan list"),
                writer.own.value.lists
                    .map { it.name }
                    .toSet(),
            )
            assertEquals(
                setOf("Post during ending scan", "Post after scan"),
                writer.own.value.posts
                    .map { it.text }
                    .toSet(),
            )
        }

    @Test
    fun postAndPhotoDeletedOnAnotherDeviceDoNotReappearAfterRefresh() =
        runTest {
            clock = 1_000L
            signedIn()
            val writer = controller()
            runCurrent()

            writer.post(target, "Written on this phone")
            writer.photo(target, PreparedPhoto(byteArrayOf(1, 2, 3), "image/jpeg", 10, 10, false, false), null, "Phone photo")
            runCurrent()
            assertEquals(2, writer.own.value.posts.size)
            val sentPhotoUri =
                writer.own.value.posts
                    .first { it.isPhoto }
                    .uri!!
            val sentPhotoId = sentPhotoUri.substringAfterLast('/')

            // While that photo folder is unread, it stays cached with its local photo file.
            clock = 2_000L
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), unreadPostIds = listOf(sentPhotoId), posts = emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            writer.refreshLists()
            runCurrent()
            val unreadPhoto =
                writer.own.value.posts
                    .single()
            assertEquals("Phone photo", unreadPhoto.text)
            assertTrue(unreadPhoto.photoFiles.isNotEmpty())

            // Once a scan sees both deleted on the homeserver, neither comes back from confirmed.
            clock = 3_000L
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = emptyList()),
                    true to ListScan(emptyList(), emptyList()),
                )
            writer.refreshLists()
            runCurrent()

            assertTrue(
                writer.own.value.posts
                    .isEmpty(),
            )
            assertTrue(store.posts().isEmpty())
        }

    @Test
    fun rememberCachesPlaceNameForPostedPlaces() =
        runTest {
            val postPlace = "https://www.openstreetmap.org/node/901"
            val photoPlace = "https://www.openstreetmap.org/node/902"
            writes.scans =
                mapOf(
                    false to
                        ListScan(
                            lists = emptyList(),
                            otherPostIds = emptyList(),
                            posts =
                                listOf(
                                    CachedOwnPost("pubky://$ME/pub/social/v1/posts/P901", postPlace, "note", "Great tea", 100L),
                                    CachedOwnPost("pubky://$ME/pub/social/v1/posts/P902", photoPlace, "image", "", 200L),
                                ),
                        ),
                    true to ListScan(emptyList(), emptyList()),
                )
            signedIn()
            val writer = controller()
            runCurrent()
            assertNull(writer.own.value.names[postPlace])
            assertNull(writer.own.value.names[photoPlace])

            writer.remember(WriteTarget(postPlace, "Tea Room"), setOf(postPlace))
            writer.remember(WriteTarget(photoPlace, "Lake Pier"), setOf(photoPlace))
            runCurrent()

            assertEquals("Tea Room", store.names[postPlace])
            assertEquals("Lake Pier", store.names[photoPlace])
            assertEquals("Tea Room", writer.own.value.names[postPlace])
            assertEquals("Lake Pier", writer.own.value.names[photoPlace])
        }

    @Test
    fun updateListWithPhoneCoverStoresAndPrunesLocalCover() =
        runTest {
            val writer = controller()
            val phoneList = OwnList("phone:1", Kept.Phone, "Cafes", listOf(OSM))
            phone.putList(phoneList)
            account.value = AccountState.SignedOut()
            runCurrent()
            // Reload phone store via fresh controller so phoneData holds phone:1.
            val writer2 = controller()
            runCurrent()

            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
            val cover = PreparedPhoto(jpeg, "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            writer2.updateList(phoneList, CollectionRevision(), newCover = cover)
            runCurrent()

            val updated =
                writer2.own.value.lists
                    .single()
            assertTrue(updated.coverImage?.startsWith("file://phone/") == true)
            assertEquals(1, covers.phoneCovers.size)

            // Clearing the cover removes coverImage and prunes the unreferenced local file.
            writer2.updateList(updated, CollectionRevision(setCoverImage = true, coverImage = null))
            runCurrent()

            val cleared =
                writer2.own.value.lists
                    .single()
            assertNull(cleared.coverImage)
            assertTrue(covers.phoneCovers.isEmpty())
        }

    @Test
    fun updateListWithHomeserverCoverQueuesUploadCachesLocallyAndCleansOutboxAfterConfirm() =
        runTest {
            val remote = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "Private list", listOf(OSM))
            store.putList(remote)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(remote), emptyList()),
                )
            signedIn(connection = Connection.Offline)
            val writer = controller()
            runCurrent()

            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
            val cover = PreparedPhoto(jpeg, "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            writer.updateList(remote, CollectionRevision(), newCover = cover)
            runCurrent()

            val expectedUri = "pubky://$ME/priv/pubky.maps/covers/C6.jpg"
            val pendingList =
                writer.own.value.lists
                    .single()
            assertTrue(pendingList.pending)
            assertEquals(expectedUri, pendingList.coverImage)
            assertTrue(
                writer.own.value.collectionCovers[expectedUri]
                    ?.startsWith("file://account/") == true,
            )
            assertEquals(1, files.files.size, "cover bytes wait in outbox-photos while offline")

            // Coming online uploads the file first, then revises the collection and cleans outbox-photos.
            signedIn(connection = Connection.Online)
            runCurrent()

            val putIdx = writes.calls.indexOf("putFile(/priv/pubky.maps/covers/C6.jpg)")
            val reviseIdx = writes.calls.indexOfFirst { it.startsWith("reviseList(${remote.uri},") && "cover=$expectedUri" in it }
            assertTrue(putIdx >= 0 && reviseIdx > putIdx, "file must upload before reviseList: ${writes.calls}")
            assertTrue(files.files.isEmpty(), "outbox cover file cleaned after confirm")
            assertFalse(
                writer.own.value.lists
                    .single()
                    .pending,
            )
        }

    @Test
    fun listsLoadedFetchesPrivateCoverFromHomeserverAndSignOutClearsAccountCovers() =
        runTest {
            val coverUri = "pubky://$ME/priv/social/v1/files/C10.jpg"
            val remote = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "Hidden", listOf(OSM), coverImage = coverUri)
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
            writes.readableFiles = mapOf(coverUri to jpeg)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(remote), emptyList()),
                )
            val phoneCover = covers.writePhoneCover(jpeg)
            phone.putList(OwnList("phone:1", Kept.Phone, "Local", listOf(OSM), coverImage = phoneCover))

            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()

            assertTrue(writes.calls.contains("readFile($coverUri)"))
            assertTrue(
                writer.own.value.collectionCovers[coverUri]
                    ?.startsWith("file://account/") == true,
            )

            account.value = AccountState.SignedOut()
            runCurrent()

            assertTrue(
                writer.own.value.collectionCovers
                    .isEmpty(),
            )
            assertTrue(covers.accountCovers.isEmpty())
            assertTrue(covers.phoneCovers.containsKey(phoneCover), "phone covers survive sign-out")
        }

    @Test
    fun collectionCoverCandidatesPreferLocalCacheAndNeverSendPrivateFilesToNexus() {
        val pubCover = "pubky://$ME/pub/social/v1/files/abc.jpg"
        val privCover = "pubky://$ME/priv/social/v1/files/def.jpg"
        val nexus = listOf("https://nexus.one.example", "https://nexus.two.example")

        assertEquals(
            listOf("file:///cached.img"),
            collectionCoverCandidates(pubCover, mapOf(pubCover to "file:///cached.img"), nexus),
        )
        assertEquals(
            listOf(
                "https://nexus.one.example/v1/static/files/$ME/abc.jpg/main",
                "https://nexus.two.example/v1/static/files/$ME/abc.jpg/main",
            ),
            collectionCoverCandidates(pubCover, emptyMap(), nexus),
        )
        assertTrue(
            collectionCoverCandidates(privCover, emptyMap(), nexus).isEmpty(),
            "private cover files must never fall back to Nexus",
        )
    }

    @Test
    fun transientCoverReadFailureDoesNotSpinAndRetriesOnReconnect() =
        runTest {
            val coverUri = "pubky://$ME/priv/social/v1/files/C11.jpg"
            val remote = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "Hidden", listOf(OSM), coverImage = coverUri)
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
            writes.readableFiles = mapOf(coverUri to jpeg)
            writes.readFileFailures += CoreFailure.Network("timeout")
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(remote), emptyList()),
                )

            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()

            assertEquals(1, writes.calls.count { it == "readFile($coverUri)" }, "transient failure must not spin in a tight loop")
            assertTrue(
                writer.own.value.collectionCovers
                    .isEmpty(),
            )

            signedIn(connection = Connection.Offline)
            runCurrent()
            signedIn(connection = Connection.Online)
            runCurrent()

            assertEquals(2, writes.calls.count { it == "readFile($coverUri)" }, "reconnect retries transient failure")
            assertTrue(
                writer.own.value.collectionCovers[coverUri]
                    ?.startsWith("file://account/") == true,
            )
        }

    @Test
    fun droppedReviseListWithCoverCleansOutboxAndDropsCachedCover() =
        runTest {
            val remote = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "Private list", listOf(OSM))
            store.putList(remote)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(remote), emptyList()),
                )
            signedIn(connection = Connection.Offline)
            val writer = controller()
            runCurrent()

            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
            val cover = PreparedPhoto(jpeg, "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            writer.updateList(remote, CollectionRevision(), newCover = cover)
            runCurrent()

            val expectedUri = "pubky://$ME/priv/pubky.maps/covers/C6.jpg"
            assertEquals(1, files.files.size)
            assertTrue(
                writer.own.value.collectionCovers
                    .containsKey(expectedUri),
            )

            writes.failures += CoreFailure.Other("refused")
            signedIn(connection = Connection.Online)
            runCurrent()

            assertTrue(files.files.isEmpty(), "outbox cover cleaned when ReviseList is dropped")
            assertFalse(
                writer.own.value.collectionCovers
                    .containsKey(expectedUri),
                "unapplied cover removed from collectionCovers",
            )
            val retained =
                writer.own.value.lists
                    .single()
            assertFalse(retained.pending)
            assertNull(retained.coverImage)
        }

    @Test
    fun collectionCoverCandidatesAcceptLegacySingleSlashAndDoubleSlashFileUris() {
        assertEquals(
            listOf("file:///data/user/0/app/phone/a.img"),
            collectionCoverCandidates("file:///data/user/0/app/phone/a.img", emptyMap(), emptyList()),
        )
        assertEquals(
            listOf("file:///data/user/0/app/phone/a.img"),
            collectionCoverCandidates("file:/data/user/0/app/phone/a.img", emptyMap(), emptyList()),
        )
    }

    @Test
    fun collectionShareTextFormatsPlacesInOrderConvertsGeoToOsmHttpsAndCapsAt50() {
        val items = (1..53).map { index -> if (index == 2) "geo:47.37,8.54" else "https://www.openstreetmap.org/node/$index" }
        val names =
            items.associateWith { place ->
                if (place ==
                    "geo:47.37,8.54"
                ) {
                    "Sunny Bench"
                } else {
                    "Place ${place.substringAfterLast('/')}"
                }
            }
        val list =
            OwnList(
                uri = "pubky://$ME/pub/social/v1/posts/L1",
                kept = Kept.Public,
                name = "Weekend Spots",
                items = items,
                description = "Walks and coffee",
                names = names,
            )
        val state = SavedScreenState(places = emptyList(), lists = listOf(list))
        val text = collectionShareText(list, state)

        assertFalse("pubky://" in text, "shared text must not contain a pubky:// URI: $text")
        assertTrue(text.startsWith("Weekend Spots\nWalks and coffee\n\nPlace 1\nhttps://www.openstreetmap.org/node/1"))
        assertTrue("Sunny Bench\nhttps://www.openstreetmap.org/?mlat=47.37&mlon=8.54#map=16/47.37/8.54" in text)
        assertTrue("Place 50\nhttps://www.openstreetmap.org/node/50" in text)
        assertFalse("Place 51" in text)
        assertTrue(text.endsWith("\n\nand 3 more"))
    }

    @Test
    fun replacingRemovingAndDeletingPrivateCollectionCoversDeleteUnreferencedRemoteFilesAfterCompleteScan() =
        runTest {
            val coverA = "pubky://$ME/priv/pubky.maps/covers/A.jpg"
            val list = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "Spots", listOf(OSM), coverImage = coverA)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(list), emptyList()),
                )
            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()

            // Replace coverA with coverB: coverA is deleted from the homeserver once revised.
            val jpegB = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
            writer.updateList(list, CollectionRevision(), newCover = PreparedPhoto(jpegB, "image/jpeg", 4, 3, false, false))
            runCurrent()
            assertTrue("deleteFile($coverA)" in writes.calls, "replaced private cover should be deleted: ${writes.calls}")

            // Delete the collection: its remaining cover is deleted from the homeserver too.
            val revised =
                writer.own.value.lists
                    .single()
            val currentCover = revised.coverImage!!
            writer.deleteList(revised)
            runCurrent()
            assertTrue("deleteFile($currentCover)" in writes.calls, "deleted private collection cover should be deleted: ${writes.calls}")
        }

    @Test
    fun unreferencedCheckKeepsPrivateCoverUsedByAnotherCollectionOrQueuedWrite() =
        runTest {
            val sharedWithCollection = "pubky://$ME/priv/pubky.maps/covers/C1.jpg"
            val sharedWithQueued = "pubky://$ME/priv/pubky.maps/covers/C3.jpg"
            val list1 = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "One", listOf(OSM), coverImage = sharedWithCollection)
            val list2 = OwnList("pubky://$ME/priv/social/v1/posts/L2", Kept.Private, "Two", listOf(OSM), coverImage = sharedWithCollection)
            val list4 = OwnList("pubky://$ME/priv/social/v1/posts/L4", Kept.Private, "Four", listOf(OSM), coverImage = sharedWithQueued)
            val list5 = OwnList("pubky://$ME/priv/social/v1/posts/L5", Kept.Private, "Five", listOf(OSM))
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(list1, list2, list4, list5), emptyList()),
                )
            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()

            writer.updateList(list1, CollectionRevision(setCoverImage = true, coverImage = null))
            runCurrent()

            // Gate sending while queueing list5's revise (referencing sharedWithQueued) followed by deleting list4.
            val gate = CompletableDeferred<Unit>()
            writes.gate = gate
            writer.updateList(list5, CollectionRevision(setCoverImage = true, coverImage = sharedWithQueued))
            writer.deleteList(list4)
            runCurrent()
            gate.complete(Unit)
            runCurrent()

            assertFalse("deleteFile($sharedWithCollection)" in writes.calls, "cover still used by list2 must stay")
            assertFalse("deleteFile($sharedWithQueued)" in writes.calls, "cover referenced by queued ReviseList must stay")
        }

    @Test
    fun publicCoverSharedWithPhotoPostOrOtherAppIsNeverDeletedFromSharedFiles() =
        runTest {
            val sharedFile = "pubky://$ME/pub/social/v1/files/SHARED.jpg"
            val list = OwnList("pubky://$ME/pub/social/v1/posts/L1", Kept.Public, "Spots", listOf(OSM), coverImage = sharedFile)
            // Even when the post using the same file is hidden in other_post_ids (not in cachedPosts),
            // removing or deleting a public collection cover must never delete /pub/social/v1/files/.
            writes.scans =
                mapOf(
                    false to ListScan(listOf(list), otherPostIds = listOf("non-place-photo-post")),
                    true to ListScan(emptyList(), emptyList()),
                )
            // Also include a stale persisted /pub/social/v1/files/ row to confirm it is dropped without deleting.
            store.putPendingCoverDelete(sharedFile)
            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()

            writer.updateList(list, CollectionRevision(setCoverImage = true, coverImage = null))
            runCurrent()
            writer.deleteList(
                writer.own.value.lists
                    .single(),
            )
            runCurrent()

            assertFalse("deleteFile($sharedFile)" in writes.calls, "shared /pub/social/v1/files/ must never be deleted: ${writes.calls}")
            assertTrue(store.pendingCoverDeletes().isEmpty())
        }

    @Test
    fun rechoosingRemovedPrivateCoverWhileDeleteIsInFlightWaitsForDeleteAndKeepsFile() =
        runTest {
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
            val coverPath = "/priv/pubky.maps/covers/C${jpeg.size}.jpg"
            val coverUri = "pubky://$ME$coverPath"
            val list = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "Spots", listOf(OSM), coverImage = coverUri)
            val remoteFiles = mutableMapOf(coverPath to jpeg)
            val deleteStarted = CompletableDeferred<Unit>()
            val allowDeleteFinish = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()

            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(list), emptyList()),
                )
            val gatedWrites =
                object : PubkyWrites by writes {
                    override suspend fun putFile(
                        path: String,
                        bytes: ByteArray,
                    ) {
                        events += "putFile($path, exists=${path in remoteFiles})"
                        if (path !in remoteFiles) {
                            remoteFiles[path] = bytes
                        }
                        writes.putFile(path, bytes)
                    }

                    override suspend fun deleteFile(uri: String) {
                        events += "deleteFile-start($uri)"
                        deleteStarted.complete(Unit)
                        allowDeleteFinish.await()
                        val path = uri.removePrefix("pubky://$ME")
                        remoteFiles.remove(path)
                        events += "deleteFile-end($uri)"
                        writes.deleteFile(uri)
                    }
                }

            signedIn(connection = Connection.Online)
            val writer = controller(pubkyWrites = gatedWrites)
            runCurrent()

            // Remove the cover -> deleteFile starts on the single send line and suspends.
            writer.updateList(list, CollectionRevision(setCoverImage = true, coverImage = null))
            runCurrent()
            assertTrue(deleteStarted.isCompleted, "delete should have started")

            // While deleteFile is still in flight, pick the exact same picture again.
            val revisedWithoutCover =
                writer.own.value.lists
                    .single()
            writer.updateList(
                revisedWithoutCover,
                CollectionRevision(),
                newCover = PreparedPhoto(jpeg, "image/jpeg", 4, 3, false, false),
            )
            runCurrent()

            // Release the in-flight delete; upload must happen after it and keep the file on the homeserver.
            allowDeleteFinish.complete(Unit)
            runCurrent()

            assertTrue(coverPath in remoteFiles, "re-chosen cover file must still exist after serialized delete + upload: $events")
            assertEquals(
                coverUri,
                writer.own.value.lists
                    .single()
                    .coverImage,
            )
            assertEquals(
                listOf("deleteFile-start($coverUri)", "deleteFile-end($coverUri)", "putFile($coverPath, exists=false)"),
                events,
            )
        }

    @Test
    fun incompleteScanDefersPrivateCoverDeleteUntilCompleteScanAndFailureNeverUndoesEdit() =
        runTest {
            val coverA = "pubky://$ME/priv/pubky.maps/covers/OLD.jpg"
            val list = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "Spots", listOf(OSM), coverImage = coverA)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(list), emptyList(), complete = false, oldestScannedId = "0034A"),
                )
            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()

            // Remove cover while post scan was capped (incomplete): keep old cover pending until complete scan.
            writer.updateList(list, CollectionRevision(setCoverImage = true, coverImage = null))
            runCurrent()
            assertFalse("deleteFile($coverA)" in writes.calls, "must not delete before a complete scan")
            assertEquals(setOf(coverA), store.pendingCoverDeletes())
            assertNull(
                writer.own.value.lists
                    .single()
                    .coverImage,
            )

            // Next complete scan runs, delete fails once -> edit stays applied, no error message, retry stays queued.
            writes.deleteFileFailures += CoreFailure.Other("server error")
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(list.copy(coverImage = null)), emptyList(), complete = true),
                )
            messages.clear()
            writer.refreshLists()
            runCurrent()
            assertEquals(1, writes.calls.count { it == "deleteFile($coverA)" })
            assertEquals(setOf(coverA), store.pendingCoverDeletes())
            assertNull(
                writer.own.value.lists
                    .single()
                    .coverImage,
            )
            assertTrue(messages.none { "error" in it.lowercase() || "couldn't" in it.lowercase() })

            // Following complete scan succeeds -> cover is deleted and pending entry removed.
            writer.refreshLists()
            runCurrent()
            assertEquals(2, writes.calls.count { it == "deleteFile($coverA)" })
            assertTrue(store.pendingCoverDeletes().isEmpty())
        }

    @Test
    fun coverFetchedWhileCollectionWasRemovedDoesNotReenterCoverFiles() =
        runTest {
            val coverUri = "pubky://$ME/priv/pubky.maps/covers/C12.jpg"
            val remote = OwnList("pubky://$ME/priv/social/v1/posts/L1", Kept.Private, "Hidden", listOf(OSM), coverImage = coverUri)
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
            val readGate = CompletableDeferred<Unit>()
            writes.readableFiles = mapOf(coverUri to jpeg)
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList()),
                    true to ListScan(listOf(remote), emptyList()),
                )
            val gatedWrites =
                object : PubkyWrites by writes {
                    override suspend fun readFile(uri: String): ByteArray? {
                        readGate.await()
                        return writes.readFile(uri)
                    }
                }

            signedIn(connection = Connection.Online)
            val writer = controller(pubkyWrites = gatedWrites)
            runCurrent()

            // While coverFetchJob is suspended on readFile, delete the collection.
            writer.deleteList(remote)
            runCurrent()
            readGate.complete(Unit)
            runCurrent()

            assertFalse(
                writer.own.value.collectionCovers
                    .containsKey(coverUri),
            )
            assertTrue(covers.accountCovers.isEmpty())
        }

    @Test
    fun editPostQueuesOfflineUpdatesPendingPostsAndDeletesUnusedAddedPhotoOnConfirm() =
        runTest {
            val postUri = "pubky://$ME/pub/social/v1/posts/I1"
            val oldFile = "pubky://$ME/pub/social/v1/files/old.jpg"
            val initial = CachedOwnPost(postUri, OSM, "image", "Original caption", 100L, listOf(oldFile), listOf("Old alt"))
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = listOf(initial)),
                    true to ListScan(emptyList(), emptyList()),
                )

            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()
            writes.failures += CoreFailure.Network("offline")

            val post =
                writer.own.value.posts
                    .single { it.uri == postUri }
            val addedPhoto = PreparedPhoto(byteArrayOf(7, 8, 9), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            writer.editPost(
                target = target,
                post = post,
                newText = "Edited caption",
                keptAttachments = listOf(EditPostAttachment(oldFile, "Updated alt")),
                addedPhotos = listOf(ComposerPhoto(1, addedPhoto, "Fresh slice")),
            )
            runCurrent()

            // Immediate optimistic UI while offline: edited text, kept + added attachments & alts, pending = true.
            val pendingPost =
                writer.own.value.posts
                    .single { it.uri == postUri }
            assertEquals("Edited caption", pendingPost.text)
            assertTrue(pendingPost.pending)
            assertTrue(pendingPost.edited)
            assertEquals(listOf("Updated alt", "Fresh slice"), pendingPost.attachmentAlts)
            assertEquals(1, files.files.size, "added photo written to outbox while offline")
            assertEquals(1, pendingPost.photoFiles.size)

            // Flush when back online sends editPost, clears outbox + pending, and cleans outbox photo file.
            clock += 100L
            writer.flush()
            runCurrent()

            assertTrue(sent.any { it.startsWith("editPost($postUri, text=Edited caption, keep=1, add=1)") })
            val confirmed =
                writer.own.value.posts
                    .single { it.uri == postUri }
            assertFalse(confirmed.pending)
            assertTrue(confirmed.edited)
            assertEquals("Edited caption", confirmed.text)
            assertEquals(listOf("Updated alt", "Fresh slice"), confirmed.attachmentAlts)
            assertEquals(2, confirmed.attachments.size)
            assertTrue(confirmed.photoFiles.isEmpty(), "deleted outbox files must not linger on confirmed EditPost")
            assertTrue(files.files.isEmpty(), "outbox photo file deleted after confirm")
        }

    @Test
    fun deletePostQueuesOfflineHidesImmediatelyAndDoesNotDeleteSharedSocialFiles() =
        runTest {
            val postUri = "pubky://$ME/pub/social/v1/posts/I2"
            val sharedFile = "pubky://$ME/pub/social/v1/files/shared.jpg"
            val initial = CachedOwnPost(postUri, OSM, "image", "Photo to remove", 100L, listOf(sharedFile))
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = listOf(initial)),
                    true to ListScan(emptyList(), emptyList()),
                )

            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()
            assertEquals(1, writer.own.value.posts.size)
            writes.failures += CoreFailure.Network("offline")

            writer.deletePost(target, postUri)
            runCurrent()

            assertTrue(
                writer.own.value.posts
                    .isEmpty(),
            )
            assertTrue(postUri in writer.own.value.deletedPosts)
            assertEquals(1, writer.own.value.pending)

            clock += 100L
            writer.flush()
            runCurrent()

            assertTrue("deletePost($postUri)" in sent)
            assertFalse(sent.any { it.startsWith("deleteFile(") }, "shared /pub/social/v1/files/ must never be deleted")
            assertTrue(
                writer.own.value.posts
                    .isEmpty(),
            )
        }

    @Test
    fun editPostRefusedByHomeserverRestoresPreviousPostAndEmitsErrorMessage() =
        runTest {
            val postUri = "pubky://$ME/pub/social/v1/posts/N1"
            val initial = CachedOwnPost(postUri, OSM, "note", "Valid text", 100L, emptyList())
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = listOf(initial)),
                    true to ListScan(emptyList(), emptyList()),
                )
            val refusingWrites =
                object : PubkyWrites by writes {
                    override suspend fun editPost(
                        postUri: String,
                        text: String,
                        keepAttachments: List<EditPostAttachment>?,
                        addPhotos: List<PhotoAttachmentInput>,
                        baseAttachments: List<String>?,
                    ): CachedOwnPost = throw CoreFailure.Other("Post content invalid")
                }

            signedIn(connection = Connection.Online)
            val writer = controller(pubkyWrites = refusingWrites)
            runCurrent()
            messages.clear()

            val post =
                writer.own.value.posts
                    .single { it.uri == postUri }
            writer.editPost(target, post, newText = "Refused update", keptAttachments = null, addedPhotos = emptyList())
            runCurrent()

            val restored =
                writer.own.value.posts
                    .single { it.uri == postUri }
            assertEquals("Valid text", restored.text)
            assertFalse(restored.pending)
            assertTrue(store.outbox.isEmpty())
            assertTrue(messages.any { "Post content invalid" in it }, "messages: $messages")
        }

    @Test
    fun editPostCallsOnQueuedFalseWithMessageWhenPhotoFileStoreThrowsOrValidationFails() =
        runTest {
            val postUri = "pubky://$ME/pub/social/v1/posts/I1"
            val oldFile = "pubky://$ME/pub/social/v1/files/old.jpg"
            val noteUri = "pubky://$ME/pub/social/v1/posts/N1"
            val initialPhoto = CachedOwnPost(postUri, OSM, "image", "Original caption", 100L, listOf(oldFile))
            val initialNote = CachedOwnPost(noteUri, OSM, "note", "Original note", 90L, emptyList())
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = listOf(initialPhoto, initialNote)),
                    true to ListScan(emptyList(), emptyList()),
                )

            val failingFiles =
                object : OutboxFiles {
                    override fun write(bytes: ByteArray): String = throw IllegalStateException("disk full")

                    override fun read(path: String): ByteArray? = null

                    override fun delete(path: String) {}

                    override fun deleteAllBut(keep: Set<String>) {}
                }
            signedIn(connection = Connection.Online)
            val writer = controller(outboxFiles = failingFiles)
            messages.clear()

            val photoPost =
                writer.own.value.posts
                    .single { it.uri == postUri }
            val notePost =
                writer.own.value.posts
                    .single { it.uri == noteUri }
            val addedPhoto = PreparedPhoto(byteArrayOf(7, 8, 9), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)

            // File store throwing emits message, invokes onQueued(false), and leaves outbox empty.
            val queuedResults = mutableListOf<Boolean>()
            writer.editPost(
                target = target,
                post = photoPost,
                newText = "Edited caption",
                keptAttachments = listOf(EditPostAttachment(oldFile, "Alt")),
                addedPhotos = listOf(ComposerPhoto(1, addedPhoto, "New photo")),
                onQueued = { queuedResults += it },
            )
            runCurrent()
            assertEquals(listOf(false), queuedResults)
            assertTrue(store.outbox.isEmpty())
            assertTrue(messages.any { "disk full" in it }, "messages: $messages")

            // Validation failures each emit a user-visible message and invoke onQueued(false).
            val invalidCases =
                listOf(
                    Triple(photoPost.copy(uri = null), "Text", emptyList<EditPostAttachment>()),
                    Triple(notePost, "x".repeat(POST_MAX + 1), null),
                    Triple(notePost, "   ", null),
                    Triple(photoPost, "Caption", emptyList()),
                )
            for ((casePost, caseText, caseKept) in invalidCases) {
                messages.clear()
                var queued: Boolean? = null
                writer.editPost(
                    target = target,
                    post = casePost,
                    newText = caseText,
                    keptAttachments = caseKept,
                    onQueued = { queued = it },
                )
                runCurrent()
                assertEquals(false, queued)
                assertTrue(messages.isNotEmpty(), "expected message for invalid edit $caseText")
            }

            // Overlong alt text also emits a message and invokes onQueued(false).
            messages.clear()
            var altQueued: Boolean? = null
            writer.editPost(
                target = target,
                post = photoPost,
                newText = "Caption",
                keptAttachments = listOf(EditPostAttachment(oldFile, "a".repeat(ALT_MAX + 1))),
                onQueued = { altQueued = it },
            )
            runCurrent()
            assertEquals(false, altQueued)
            assertTrue(messages.any { "$ALT_MAX" in it }, "messages: $messages")
        }

    @Test
    fun editPlusEditAndEditPlusDeleteFlushInOrderAndCleanOutboxFiles() =
        runTest {
            val postUri = "pubky://$ME/pub/social/v1/posts/I1"
            val oldFile = "pubky://$ME/pub/social/v1/files/old.jpg"
            val delUri = "pubky://$ME/pub/social/v1/posts/I2"
            val initial = CachedOwnPost(postUri, OSM, "image", "Original", 100L, listOf(oldFile), listOf("Old"))
            val toDelete = CachedOwnPost(delUri, OSM, "image", "Second", 90L, listOf(oldFile), listOf(null))
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = listOf(initial, toDelete)),
                    true to ListScan(emptyList(), emptyList()),
                )

            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()
            repeat(4) { writes.failures += CoreFailure.Network("offline") }

            val p1 =
                writer.own.value.posts
                    .single { it.uri == postUri }
            val photoA = PreparedPhoto(byteArrayOf(1, 2, 3), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            writer.editPost(
                target = target,
                post = p1,
                newText = "Edit 1",
                keptAttachments = listOf(EditPostAttachment(oldFile, "Old")),
                addedPhotos = listOf(ComposerPhoto(1, photoA, "Alt A")),
            )
            runCurrent()

            val p1AfterFirst =
                writer.own.value.posts
                    .single { it.uri == postUri }
            val photoB = PreparedPhoto(byteArrayOf(4, 5, 6, 7), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            writer.editPost(
                target = target,
                post = p1AfterFirst,
                newText = "Edit 2",
                keptAttachments =
                    p1AfterFirst.attachments.mapIndexed { idx, uri ->
                        EditPostAttachment(uri, p1AfterFirst.attachmentAlts.getOrNull(idx))
                    },
                addedPhotos = listOf(ComposerPhoto(2, photoB, "Alt B")),
            )
            runCurrent()

            assertEquals(2, store.outbox.size)
            assertEquals(2, files.files.size)
            assertEquals(
                "Edit 2",
                writer.own.value.posts
                    .single { it.uri == postUri }
                    .text,
            )

            // Queue edit + delete for delUri as well.
            val p2 =
                writer.own.value.posts
                    .single { it.uri == delUri }
            writer.editPost(
                target = target,
                post = p2,
                newText = "Edit before delete",
                keptAttachments = listOf(EditPostAttachment(oldFile, null)),
                addedPhotos = listOf(ComposerPhoto(3, photoA, "")),
            )
            writer.deletePost(target, delUri)
            runCurrent()

            assertEquals(4, store.outbox.size)
            assertTrue(delUri in writer.own.value.deletedPosts)

            // Flush back online: edits and delete send in order and clean up all outbox files.
            writes.failures.clear()
            writes.calls.clear()
            clock += 100L
            writer.flush()
            runCurrent()

            assertTrue(store.outbox.isEmpty())
            assertTrue(files.files.isEmpty())
            assertEquals(
                listOf(postUri),
                writer.own.value.posts
                    .map { it.uri },
            )
            assertEquals(
                "Edit 2",
                writer.own.value.posts
                    .single()
                    .text,
            )
            assertEquals(
                3,
                writer.own.value.posts
                    .single()
                    .attachments.size,
            )
            val editCalls = sent.filter { it.startsWith("editPost($postUri") }
            assertEquals(2, editCalls.size)
            assertTrue("Edit 1" in editCalls[0] && "Edit 2" in editCalls[1], "calls: $editCalls")
            val delIndex = sent.indexOfFirst { it.startsWith("editPost($delUri") }
            val deleteIndex = sent.indexOf("deletePost($delUri)")
            assertTrue(delIndex >= 0 && deleteIndex > delIndex, "sent: $sent")
        }

    @Test
    fun editPostAndDeletePostHandle401Auth429RateLimitAnd5xxServerFailures() =
        runTest {
            val editUri = "pubky://$ME/pub/social/v1/posts/E1"
            val delUri = "pubky://$ME/pub/social/v1/posts/D1"
            val oldFile = "pubky://$ME/pub/social/v1/files/old.jpg"
            writes.scans =
                mapOf(
                    false to
                        ListScan(
                            emptyList(),
                            emptyList(),
                            posts =
                                listOf(
                                    CachedOwnPost(editUri, OSM, "image", "Original edit", 100L, listOf(oldFile)),
                                    CachedOwnPost(delUri, OSM, "note", "Original delete", 90L, emptyList()),
                                ),
                        ),
                    true to ListScan(emptyList(), emptyList()),
                )

            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()

            // 429 (busy) and 5xx (busy) on EditPost keep it queued in the outbox with busy=true and outbox file intact.
            val editTarget =
                writer.own.value.posts
                    .single { it.uri == editUri }
            val addedPhoto = PreparedPhoto(byteArrayOf(7, 8, 9), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)
            writes.failures += CoreFailure.Network("429 Too Many Requests", busy = true)
            messages.clear()
            writer.editPost(
                target = target,
                post = editTarget,
                newText = "Edited text",
                keptAttachments = listOf(EditPostAttachment(oldFile, null)),
                addedPhotos = listOf(ComposerPhoto(1, addedPhoto, "")),
            )
            runCurrent()
            assertEquals(1, store.outbox.size)
            assertEquals(1, files.files.size)
            assertTrue(writer.own.value.busy)
            assertTrue(writer.own.value.offline)
            assertTrue(messages.any { "busy" in it.lowercase() }, "messages: $messages")

            // 5xx retry stays queued.
            writes.failures += CoreFailure.Network("HTTP 503", busy = true)
            clock += 100L
            writer.flush()
            runCurrent()
            assertEquals(1, store.outbox.size)
            assertEquals(1, files.files.size)
            assertTrue(writer.own.value.busy)

            // 401 Auth drops the queued EditPost, cleans outbox file, restores previous post, and tells the user.
            writes.failures += CoreFailure.Auth("401 unauthorized")
            messages.clear()
            clock += 100L
            writer.flush()
            runCurrent()
            assertTrue(store.outbox.isEmpty())
            assertTrue(files.files.isEmpty())
            assertEquals(
                "Original edit",
                writer.own.value.posts
                    .single { it.uri == editUri }
                    .text,
            )
            assertTrue(messages.any { "sign in again" in it.lowercase() }, "messages: $messages")

            // A successful write clears the once-per-outage notice gate before testing DeletePost.
            writer.tag(target, "ok")
            runCurrent()

            // 429 and 5xx on DeletePost keep it queued and post hidden, then 401 drops and restores it.
            writes.failures += CoreFailure.Network("429 Too Many Requests", busy = true)
            messages.clear()
            writer.deletePost(target, delUri)
            runCurrent()
            assertEquals(1, store.outbox.size)
            assertTrue(delUri in writer.own.value.deletedPosts)
            assertTrue(writer.own.value.busy)
            assertTrue(messages.any { "busy" in it.lowercase() }, "messages: $messages")

            writes.failures += CoreFailure.Network("HTTP 502", busy = true)
            clock += 100L
            writer.flush()
            runCurrent()
            assertEquals(1, store.outbox.size)
            assertTrue(delUri in writer.own.value.deletedPosts)

            writes.failures += CoreFailure.Auth("401 unauthorized")
            messages.clear()
            clock += 100L
            writer.flush()
            runCurrent()
            assertTrue(store.outbox.isEmpty())
            assertFalse(delUri in writer.own.value.deletedPosts)
            assertTrue(
                writer.own.value.posts
                    .any { it.uri == delUri },
            )
            assertTrue(messages.any { "sign in again" in it.lowercase() }, "messages: $messages")
        }

    @Test
    fun editPostPreservesConcurrentlyAddedAttachmentWhenBaseAttachmentsProvided() =
        runTest {
            val postUri = "pubky://$ME/pub/social/v1/posts/C1"
            val f1 = "pubky://$ME/pub/social/v1/files/f1.jpg"
            val f2Concurrent = "pubky://$ME/pub/social/v1/files/f2.jpg"
            val initial = CachedOwnPost(postUri, OSM, "image", "Cached", 100L, listOf(f1), listOf("First"))
            writes.scans =
                mapOf(
                    false to ListScan(emptyList(), emptyList(), posts = listOf(initial)),
                    true to ListScan(emptyList(), emptyList()),
                )

            signedIn(connection = Connection.Online)
            val writer = controller()
            runCurrent()
            val cachedPost =
                writer.own.value.posts
                    .single { it.uri == postUri }

            // Another app adds f2Concurrent on the homeserver before our edit sends.
            writes.scans =
                mapOf(
                    false to
                        ListScan(
                            emptyList(),
                            emptyList(),
                            posts = listOf(initial.copy(attachments = listOf(f1, f2Concurrent), attachmentAlts = listOf("First", "Other"))),
                        ),
                    true to ListScan(emptyList(), emptyList()),
                )

            writer.editPost(
                target = target,
                post = cachedPost,
                newText = "Edited caption",
                keptAttachments = listOf(EditPostAttachment(f1, "Updated")),
                addedPhotos = emptyList(),
                baseAttachments = listOf(f1),
            )
            runCurrent()

            val updated =
                writer.own.value.posts
                    .single { it.uri == postUri }
            assertEquals("Edited caption", updated.text)
            assertEquals(listOf(f1, f2Concurrent), updated.attachments)
            assertEquals(listOf("Updated", "Other"), updated.attachmentAlts)
        }

    @Test
    fun rememberUpdatesGenericOrBusStopSummaryWhenRefinedToTramStop() =
        runTest {
            val stop = "https://www.openstreetmap.org/node/6841654483"
            val damPoint = GeoPoint(52.3735426, 4.8936043)
            phone.data = PhoneData(saved = listOf(PhoneSaved(stop, "Dam", 7L, damPoint, "Bus stop · Dam, Amsterdam")))
            signedIn()
            val writer = controller()
            runCurrent()
            // Also save to the homeserver store so KeptSummary.replacedBy is covered for both stores.
            writer.save(WriteTarget(stop, "Dam", damPoint, summary = "Bus stop · Dam, Amsterdam"))
            runCurrent()

            writer.remember(
                WriteTarget(stop, "Dam", damPoint, summary = "Tram stop · Dam, Amsterdam"),
                setOf(stop),
            )
            runCurrent()
            assertEquals(
                "Tram stop · Dam, Amsterdam",
                phone.data.saved
                    .single()
                    .summary,
            )
            assertEquals(KeptSummary("Tram stop · Dam, Amsterdam"), store.summaries()[stop])

            // An address-less offline stop label never overwrites the existing address, and a tram stop does not revert to Bus stop.
            writer.remember(WriteTarget(stop, "Dam", damPoint, summary = "Tram and bus stop"), setOf(stop))
            writer.remember(WriteTarget(stop, "Dam", damPoint, summary = "Bus stop · Dam, Amsterdam"), setOf(stop))
            runCurrent()
            assertEquals(
                "Tram stop · Dam, Amsterdam",
                phone.data.saved
                    .single()
                    .summary,
            )
            assertEquals(KeptSummary("Tram stop · Dam, Amsterdam"), store.summaries()[stop])
        }
}

private class MemoryCollectionCoverStore : CollectionCoverStore {
    val phoneCovers = mutableMapOf<String, ByteArray>()
    val accountCovers = mutableMapOf<String, Pair<String, ByteArray>>()
    private var nextId = 0

    override fun uri(coverUri: String): String? = accountCovers[coverUri]?.first

    override fun writePhoneCover(bytes: ByteArray): String {
        val uri = "file://phone/${++nextId}.img"
        phoneCovers[uri] = bytes
        return uri
    }

    override fun writeAccountCover(
        coverUri: String,
        bytes: ByteArray,
    ): String {
        val local = "file://account/${++nextId}.img"
        accountCovers[coverUri] = local to bytes
        return local
    }

    override fun pruneAccountCovers(keepCoverUris: Set<String>) {
        accountCovers.keys.retainAll(keepCoverUris)
    }

    override fun prunePhoneCovers(keepFileUris: Set<String>) {
        phoneCovers.keys.retainAll(keepFileUris)
    }

    override fun clearAccountCovers() {
        accountCovers.clear()
    }
}
