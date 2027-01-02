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
import to.pubky.maps.you.YouPostItem
import to.pubky.maps.you.postDeleteHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    private val sent: List<String> get() = writes.calls.filterNot { it.startsWith("lists(") }

    private var clock = 1_000L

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
                now = { clock },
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
    fun aHazardThatExpiredWhileWaitingIsDroppedBeforeSendingAndTheUserIsTold() =
        runTest {
            signedIn()
            val writer = controller()
            val spot = GeoPoint(-1.28333, 36.81667)
            writes.failures += CoreFailure.Network("offline")

            writer.typedPost(WriteTarget("geo:-1.28333,36.81667", null, spot, pointPage = true), TypedDraft.Hazard(HazardKind.Obstacle, 90))
            runCurrent()
            assertEquals(1, store.queue().size, "waits offline")
            val tries = sent.size

            // Back online 5 hours later: an obstacle lasts 4 hours, so the report would publish a spot nobody needs.
            clock += 5 * 3_600_000L
            writer.flush()
            runCurrent()

            assertEquals(tries, sent.size, "never sent")
            assertTrue(store.queue().isEmpty())
            assertTrue(
                writer.own.value.typedPosts
                    .isEmpty(),
            )
            assertEquals(EXPIRED_HAZARD_MESSAGE, messages.last())
        }

    @Test
    fun aHazardStillActiveWhenBackOnlineIsSent() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Network("offline")

            writer.typedPost(target, TypedDraft.Hazard(HazardKind.Closure, null))
            runCurrent()
            clock += 5 * 3_600_000L
            writer.flush()
            runCurrent()

            assertTrue(store.queue().isEmpty())
            assertEquals(2, sent.count { it.startsWith("putTyped(") }, "the offline try, then the send")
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
    fun deletingAPaymentFromYouPostsGoesThroughTheTypedPostDelete() =
        runTest {
            signedIn()
            val writer = controller()
            writes.failures += CoreFailure.Network("offline")
            val uri = "pubky://$ME/pub/maps/v1/posts/P"
            val item =
                YouPostItem(OSM, "Conditorei Schober", "Paid with Lightning", 1L, typedKind = TypedKind.Paid, uri = uri, canDelete = true)

            assertNotNull(postDeleteHandler(writer)).invoke(item)
            runCurrent()

            assertEquals(WriteOp.DeleteTypedPost(OSM, uri), store.queue().single().op, "not a place post delete")
            assertEquals(listOf("deleteTyped($uri)"), sent)
            assertEquals(setOf(uri), writer.own.value.deletedTypedPosts)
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

            // Online restart with empty local store still lists it from the single /pub/social/v1/posts/ lists scan.
            store.replaceRatings(emptyList())
            writes.scans =
                mapOf(true to ListScan(emptyList(), emptyList()), false to ListScan(emptyList(), emptyList(), ratings = listOf(rating)))
            writes.calls.clear()
            val restartedOnline = controller(typedPosts = false)
            assertEquals(listOf(rating), restartedOnline.own.value.typedPosts)
            assertEquals(1, writes.calls.count { it == "lists(private=false)" }, "only the one public scan runs")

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
    fun ratingScanSkips250OrdinaryPostsOnSecondRunAndKeepsUnreadOrBeyondCapRatingsAndRemovesRemoteDeletes() =
        runTest {
            val ratingId = "0034A00000000"
            val ratingUri = "pubky://$ME/pub/social/v1/posts/$ratingId"
            val rating = OwnTypedPost(OSM, TypedDraft.Rating(9, "Espresso"), at = 100L, uri = ratingUri)
            val ordinaryIds = (1..250).map { index -> "0034A00001${index.toString().padStart(3, '0')}" }
            var ratingPresent = true
            var unreadRating = false
            var completeScan = true
            var oldestScannedId: String? = null
            var readFolders = 0

            val scanWrites =
                object : PubkyWrites by writes {
                    override suspend fun lists(
                        private: Boolean,
                        skip: List<String>,
                    ): ListScan {
                        writes.calls += "lists(private=$private)"
                        if (private) return ListScan(emptyList(), emptyList())
                        val skipSet = skip.toSet()
                        val unskippedOrdinary = ordinaryIds.filterNot { it in skipSet }
                        readFolders += unskippedOrdinary.size
                        val ratings =
                            if (!unreadRating && ratingPresent && completeScan && ratingId !in skipSet) {
                                readFolders++
                                listOf(rating)
                            } else {
                                emptyList()
                            }
                        return ListScan(
                            lists = emptyList(),
                            otherPostIds = unskippedOrdinary,
                            unreadPostIds = if (unreadRating) listOf(ratingId) else emptyList(),
                            ratings = ratings,
                            complete = completeScan,
                            oldestScannedId = oldestScannedId,
                        )
                    }
                }

            fun TestScope.startController(typedPosts: Boolean = false): WriteController {
                val c =
                    WriteController(
                        writes = { scanWrites },
                        store = store,
                        phone = MemoryPhoneStore(),
                        files = MemoryOutboxFiles(),
                        account = account,
                        updateAccount = {},
                        refreshAccount = {},
                        settings = { AppSettings(typedPosts = typedPosts) },
                        scope = backgroundScope,
                        io = StandardTestDispatcher(testScheduler),
                        now = { 2_000L },
                        webPages = NoWebPages,
                        pinakesServers = MutableStateFlow(emptyList()),
                    )
                runCurrent()
                return c
            }

            // 1. First scan reads the 250 ordinary posts + 1 older rating and remembers the 250 ordinary IDs.
            signedIn()
            val first = startController()
            assertEquals(251, readFolders)
            assertEquals(listOf(rating), first.own.value.typedPosts)
            assertEquals(ordinaryIds.toSet(), store.otherPosts(false).toSet())
            assertFalse(ratingId in store.otherPosts(false))

            // 2. Restart and run a second scan: 0 ordinary posts are read again; rating stays on You.
            readFolders = 0
            val second = startController()
            assertEquals(1, readFolders, "second scan reads only the rating folder, 0 ordinary posts")
            assertEquals(listOf(rating), second.own.value.typedPosts)

            // 3. Unread rating folder keeps the cached rating.
            unreadRating = true
            second.refreshLists()
            runCurrent()
            assertEquals(listOf(rating), second.own.value.typedPosts)

            // 4. Incomplete (capped) scan stopping newer than the rating keeps the older cached rating.
            unreadRating = false
            completeScan = false
            oldestScannedId = "0034A00001001"
            second.refreshLists()
            runCurrent()
            assertEquals(listOf(rating), second.own.value.typedPosts)

            // 5. Complete scan when rating was deleted on another device removes it from You and the cache.
            completeScan = true
            oldestScannedId = null
            ratingPresent = false
            second.refreshLists()
            runCurrent()
            assertTrue(
                second.own.value.typedPosts
                    .isEmpty(),
            )
            assertTrue(store.ratings().isEmpty())
        }

    @Test
    fun ratingWrittenOrDeletedWhileScanRunsIsKeptOrStaysGone() =
        runTest {
            val existingUri = "pubky://$ME/pub/social/v1/posts/0034A00000000"
            val existing = OwnTypedPost(OSM, TypedDraft.Rating(8, "Old"), at = 100L, uri = existingUri)
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            writes.listGate = gate
            writes.scans =
                mapOf(
                    true to ListScan(emptyList(), emptyList()),
                    false to ListScan(emptyList(), emptyList(), ratings = listOf(existing)),
                )
            signedIn()
            val writer = controller(typedPosts = true)
            assertTrue(writer.own.value.listsLoading)

            // Write a new rating and delete the existing rating while the scan is in flight.
            writer.typedPost(target, TypedDraft.Rating(10, "New"))
            writer.deleteTypedPost(target, existingUri)
            runCurrent()
            val writtenUri = "pubky://$ME/pub/social/v1/posts/T1"
            assertEquals(
                listOf(writtenUri),
                writer.own.value.typedPosts
                    .map { it.uri },
            )

            // Scan finishes with stale result containing `existing` and lacking `writtenUri`.
            gate.complete(Unit)
            runCurrent()
            assertEquals(
                listOf(writtenUri),
                writer.own.value.typedPosts
                    .map { it.uri },
            )
            assertEquals(listOf(writtenUri), store.ratings().map { it.uri })

            // Also: a rating written and then deleted while the next scan runs stays gone.
            val gate2 = kotlinx.coroutines.CompletableDeferred<Unit>()
            writes.listGate = gate2
            writes.scans =
                mapOf(
                    true to ListScan(emptyList(), emptyList()),
                    false to ListScan(emptyList(), emptyList(), ratings = listOf(existing)),
                )
            writer.refreshLists()
            runCurrent()
            writer.typedPost(target, TypedDraft.Rating(6, "Transient"))
            runCurrent()
            val transientUri = "pubky://$ME/pub/social/v1/posts/T2"
            writer.deleteTypedPost(target, transientUri)
            runCurrent()
            gate2.complete(Unit)
            runCurrent()
            assertFalse(
                writer.own.value.typedPosts
                    .any { it.uri == transientUri },
            )
            assertFalse(store.ratings().any { it.uri == transientUri })
        }

    @Test
    fun sameSessionWrittenRatingDeletedRemotelyLeavesAfterCompleteScanAndQueuedDeleteKeepsCacheUntilConfirmed() =
        runTest {
            var nowMs = 1_000L
            signedIn()
            val writer =
                WriteController(
                    writes = { writes },
                    store = store,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = true) },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { nowMs },
                    webPages = NoWebPages,
                    pinakesServers = MutableStateFlow(emptyList()),
                )
            runCurrent()

            // Write a rating in this session, then simulate remote deletion before a later complete scan.
            writer.typedPost(target, TypedDraft.Rating(9, "Great"))
            runCurrent()
            val uri =
                writer.own.value.typedPosts
                    .single()
                    .uri!!
            assertEquals(listOf(uri), store.ratings().map { it.uri })

            nowMs = 2_000L
            writes.scans = mapOf(true to ListScan(emptyList(), emptyList()), false to ListScan(emptyList(), emptyList()))
            writer.refreshLists()
            runCurrent()
            assertTrue(
                writer.own.value.typedPosts
                    .isEmpty(),
                "remote delete must clear same-session rating",
            )
            assertTrue(store.ratings().isEmpty())

            // Offline queued delete of a cached rating hides it in ownData() while keeping store.ratings() until confirmed.
            val cached = OwnTypedPost(OSM, TypedDraft.Rating(7, "Cached"), at = 500L, uri = "pubky://$ME/pub/social/v1/posts/C1")
            store.putRating(cached)
            val restarted =
                WriteController(
                    writes = { writes },
                    store = store,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = false) },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { nowMs },
                    webPages = NoWebPages,
                    pinakesServers = MutableStateFlow(emptyList()),
                )
            runCurrent()
            writes.scans =
                mapOf(
                    true to ListScan(emptyList(), emptyList()),
                    false to ListScan(emptyList(), emptyList(), ratings = listOf(cached)),
                )
            restarted.refreshLists()
            runCurrent()
            assertEquals(listOf(cached), restarted.own.value.typedPosts)

            // Opening the rated place populates its missing name into store.labels() too.
            restarted.remember(target, setOf(OSM))
            runCurrent()
            assertEquals("Conditorei Schober", store.labels()[OSM])

            writes.failures += CoreFailure.Network("offline")
            restarted.deleteTypedPost(target, cached.uri!!)
            runCurrent()
            assertTrue(
                restarted.own.value.typedPosts
                    .isEmpty(),
                "queued delete hides cached rating immediately",
            )
            assertEquals(listOf(cached), store.ratings(), "cache stays until the homeserver confirms delete")

            restarted.flush()
            runCurrent()
            assertTrue(store.ratings().isEmpty())
            assertTrue(
                restarted.own.value.typedPosts
                    .isEmpty(),
            )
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
                    now = { clock },
                    webPages = NoWebPages,
                    pinakesServers = MutableStateFlow(emptyList()),
                )
            runCurrent()
            var refusedResult: Boolean? = null
            signedOutWriter.typedPost(target, TypedDraft.Paid(true, listOf(PaidHow.Lightning))) { refusedResult = it }
            runCurrent()
            assertFalse(refusedResult!!)
        }

    @Test
    fun togglingConditionConfirmationSwitchesSidesRemovesWithUndoAndKeepsPlaceTagsClean() =
        runTest {
            signedIn()
            val writer = controller()
            val condUri = "pubky://$ME/pub/maps/v1/posts/0034GTJ9NFM00"

            // Confirm Still there: written as social tag on condUri, never listed under place tags.
            writer.toggleConditionConfirmation(target, condUri, "still-there")
            runCurrent()
            assertTrue(
                writer.own.value.tags
                    .isEmpty(),
                "condition confirmations never pollute place tags",
            )
            assertEquals(listOf(OwnPostTag(condUri, "still-there")), writer.own.value.postTags)
            assertEquals(listOf("tag($condUri, still-there)"), sent)

            // Switch to Gone: removes still-there and adds gone.
            writer.toggleConditionConfirmation(target, condUri, "gone")
            runCurrent()
            assertEquals(listOf(OwnPostTag(condUri, "gone")), writer.own.value.postTags)
            assertEquals(
                listOf("tag($condUri, still-there)", "untag($condUri, still-there)", "tag($condUri, gone)"),
                sent,
            )

            // Tapping Gone again removes it with Undo.
            val msgs = mutableListOf<WriteMessage>()
            val collector = launch { writer.messages.collect { msgs += it } }
            runCurrent()
            writer.toggleConditionConfirmation(target, condUri, "gone")
            runCurrent()
            assertTrue(
                writer.own.value.postTags
                    .isEmpty(),
            )
            assertEquals("untag($condUri, gone)", sent.last())

            msgs.last().action?.invoke()
            runCurrent()
            assertEquals(listOf(OwnPostTag(condUri, "gone")), writer.own.value.postTags)
            assertEquals("tag($condUri, gone)", sent.last())
            collector.cancel()
        }

    @Test
    fun oneWayConfirmationOnResumeDoesNotToggleOffAndRemovalWhenNotKnownTracksRemovedPostTags() =
        runTest {
            val condUri = "pubky://$ME/pub/maps/v1/posts/0034GTJ9NFM00"
            // Account already had still-there from another device when sign-in finishes.
            account.value =
                AccountState.SignedIn(
                    AccountUser(ME, "Ada"),
                    CachedAccount(
                        ME,
                        "Ada",
                        500,
                        emptyList(),
                        emptyList(),
                        postTags =
                            listOf(
                                to.pubky.maps.cache
                                    .CachedTag("/t/1", condUri, "still-there", 10L),
                            ),
                    ),
                    Connection.Online,
                )
            val writer = controller()
            writer.toggleConditionConfirmation(target, condUri, "still-there", toggle = false)
            runCurrent()
            assertEquals(listOf(OwnPostTag(condUri, "still-there")), writer.own.value.postTags)

            // Before AccountLoader finishes (refreshedAt == null -> known == false), removing from Nexus fallback records removedPostTags.
            account.value =
                AccountState.SignedIn(
                    AccountUser(ME, "Ada"),
                    CachedAccount(ME, "Ada", null, emptyList(), emptyList()),
                    Connection.Online,
                )
            runCurrent()
            assertFalse(writer.own.value.known)
            writer.toggleConditionConfirmation(target, condUri, "still-there", fallbackMine = setOf("still-there"))
            runCurrent()
            assertTrue((condUri to "still-there") in writer.own.value.removedPostTags)
        }

    @Test
    fun submitHazardReportTracksSendingSentFailedAndClearHazardReport() =
        runTest {
            signedIn()
            val hazardTarget = WriteTarget("geo:35.68123,139.76712", null, GeoPoint(35.68123, 139.76712), pointPage = true)
            val draft = TypedDraft.Hazard(HazardKind.Ice, heading = 90, note = "Black ice")

            val ioScheduler = StandardTestDispatcher(testScheduler)
            val writer =
                WriteController(
                    writes = { writes },
                    store = store,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = true) },
                    scope = backgroundScope,
                    io = ioScheduler,
                    now = { clock },
                    webPages = NoWebPages,
                    pinakesServers = MutableStateFlow(emptyList()),
                )
            runCurrent()

            // First submission enters Sending synchronously, then transitions to Sent when IO completes.
            val firstId = writer.submitHazardReport(hazardTarget, draft)
            assertEquals(HazardReportState(firstId, HazardReportPhase.Sending), writer.hazardReport.value)
            runCurrent()
            assertEquals(HazardReportState(firstId, HazardReportPhase.Sent), writer.hazardReport.value)

            // clearHazardReport ignores mismatched IDs and clears matching IDs.
            writer.clearHazardReport(firstId + 99L)
            assertEquals(HazardReportState(firstId, HazardReportPhase.Sent), writer.hazardReport.value)
            writer.clearHazardReport(firstId)
            assertEquals(null, writer.hazardReport.value)

            // Clearing while Sending (e.g., guidance ended) drops completion so a later report is untouched.
            val cancelledId = writer.submitHazardReport(hazardTarget, draft)
            assertEquals(HazardReportState(cancelledId, HazardReportPhase.Sending), writer.hazardReport.value)
            writer.clearHazardReport(cancelledId)
            assertEquals(null, writer.hazardReport.value)
            runCurrent()
            assertEquals(null, writer.hazardReport.value)

            // Signed-out submission fails and publishes Failed.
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
                    now = { clock },
                    webPages = NoWebPages,
                    pinakesServers = MutableStateFlow(emptyList()),
                )
            runCurrent()
            val failedId = signedOutWriter.submitHazardReport(hazardTarget, draft)
            assertEquals(HazardReportState(failedId, HazardReportPhase.Sending), signedOutWriter.hazardReport.value)
            runCurrent()
            assertEquals(HazardReportState(failedId, HazardReportPhase.Failed), signedOutWriter.hazardReport.value)
            signedOutWriter.clearHazardReport()
            assertEquals(null, signedOutWriter.hazardReport.value)

            // If marking the public-writes flag throws after the outbox already stored the post, report Sent (never prompt a duplicate retry).
            val failingFlagPhone =
                object : PhoneStore by MemoryPhoneStore() {
                    override fun setFlag(name: String) {
                        error("disk full")
                    }
                }
            val flagFailWriter =
                WriteController(
                    writes = { writes },
                    store = store,
                    phone = failingFlagPhone,
                    files = MemoryOutboxFiles(),
                    account = account,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = true) },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    now = { clock },
                    webPages = NoWebPages,
                    pinakesServers = MutableStateFlow(emptyList()),
                )
            runCurrent()
            val queuedId = flagFailWriter.submitHazardReport(hazardTarget, draft)
            runCurrent()
            assertEquals(HazardReportState(queuedId, HazardReportPhase.Sent), flagFailWriter.hazardReport.value)
        }
}
