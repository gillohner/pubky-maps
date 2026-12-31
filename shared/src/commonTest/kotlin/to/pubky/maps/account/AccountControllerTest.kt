package to.pubky.maps.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class AccountControllerTest {
    private val core = FakePubkyCore()
    private val secrets = MemorySecretStore()
    private val cache = MemoryAccountCache()
    private val health = ServiceHealth()

    private fun TestScope.controller(
        webPages: WebPagePlaces = FakeWebPagePlaces(),
        io: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        avatars: AvatarStore = NoAvatarStore,
        secrets: SecretStore = this@AccountControllerTest.secrets,
        createCore: suspend () -> PubkyCore = { core },
    ): AccountController =
        AccountController(
            createCore = createCore,
            secrets = secrets,
            cache = cache,
            health = health,
            scope = backgroundScope,
            io = io,
            now = { 1_000L },
            webPages = webPages,
            avatars = avatars,
        )

    private fun profile(
        publicKey: String,
        name: String,
    ) {
        core.files["pubky://$publicKey/pub/social/v1/profile.json"] = """{"name":"$name","bio":null}""".encodeToByteArray()
    }

    private suspend fun TestScope.signIn(account: AccountController): String {
        val link = async { account.signIn() }
        runCurrent()
        return link.await()!!
    }

    private fun approve(
        publicKey: String = USER,
        secret: String = "grant-secret",
    ) {
        core.signInSteps.trySend(Result.success(SignInStep.SignedIn(AccountSession(publicKey, "homeserver"), secret)))
    }

    @Test
    fun withNothingStoredTheAccountIsSignedOut() =
        runTest {
            val account = controller()
            account.start()
            runCurrent()

            assertEquals(AccountState.SignedOut(), account.state.value)
        }

    @Test
    fun signInShowsTheLinkKeepsItsStateAndWaitsForRingOnlyInTheForeground() =
        runTest {
            val account = controller()
            account.start()
            val link = signIn(account)

            assertEquals(core.link(1).url, link)
            assertEquals(AccountState.SigningIn(link), account.state.value)
            assertEquals("state1", secrets.values[SecretStore.PENDING_SIGN_IN])
            assertEquals(0, core.awaiting, "no wait in the background")

            account.onForeground()
            runCurrent()
            assertEquals(1, core.awaiting)

            account.onBackground()
            runCurrent()
            assertEquals(0, core.awaiting, "the wait stops when the app leaves the screen")
        }

    @Test
    fun ringsApprovalSignsInStoresTheSecretAndReadsTheProfile() =
        runTest {
            profile(USER, "Ada")
            core.tagPaths = listOf("/pub/social/v1/tags/a.json")
            core.files["/pub/social/v1/tags/a.json"] =
                """{"uri":"https://www.openstreetmap.org/node/1","label":"coffee","created_at":5}""".encodeToByteArray()
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)

            approve(secret = "grant-secret")
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(AccountUser(USER, "Ada"), state.user)
            assertEquals(Connection.Online, state.connection)
            assertEquals(listOf("coffee"), state.cached.tags.map { it.label })
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION])
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN], "the flow's state is deleted after it")
            assertEquals("Ada", cache.stored?.name)
        }

    @Test
    fun aBookmarkedWebPageThatIsNoPlaceIsLeftOutOfTheCachedBookmarks() =
        runTest {
            core.bookmarks =
                listOf(
                    SavedPlace(ARTICLE, "/priv/social/v1/bookmarks/a.json"),
                    SavedPlace(MUSEUM, "/priv/social/v1/bookmarks/b.json"),
                    SavedPlace(UNANSWERED, "/priv/social/v1/bookmarks/c.json"),
                    SavedPlace("geo:47.1,8.5", "/priv/social/v1/bookmarks/d.json"),
                )
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)

            approve()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(listOf("geo:47.1,8.5", UNANSWERED, MUSEUM), state.cached.bookmarks.map { it.place })
            assertEquals(listOf("geo:47.1,8.5", UNANSWERED, MUSEUM), cache.stored?.bookmarks?.map { it.place })
        }

    @Test
    fun aTagOnAWebPageThatIsNoPlaceIsLeftOutOfTheCachedTags() =
        runTest {
            val tags = listOf(ARTICLE to "read", MUSEUM to "art", UNANSWERED to "later", "geo:47.1,8.5" to "bench")
            core.tagPaths = tags.indices.map { "/pub/social/v1/tags/$it.json" }
            // Newest first, as the tags are listed: the page no server answers for comes after the others.
            tags.forEachIndexed { i, (place, label) ->
                core.files["/pub/social/v1/tags/$i.json"] =
                    """{"uri":"$place","label":"$label","created_at":${tags.size - i}}""".encodeToByteArray()
            }
            val places = FakeWebPagePlaces()
            val account = controller(webPages = places)
            account.start()
            account.onForeground()
            signIn(account)

            approve()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(listOf("art", "later", "bench"), state.cached.tags.map { it.label })
            assertEquals(listOf("art", "later", "bench"), cache.stored?.tags?.map { it.label })
            assertEquals(listOf(ARTICLE, MUSEUM, UNANSWERED), places.asked, "map links are never asked about")
        }

    @Test
    fun theHomeserversDataShowsBeforePinakesAnswersAndAWriteMeanwhileStays() =
        runTest {
            core.bookmarks =
                listOf(
                    SavedPlace(ARTICLE, "/priv/social/v1/bookmarks/a.json"),
                    SavedPlace("geo:47.1,8.5", "/priv/social/v1/bookmarks/d.json"),
                )
            val account = controller(webPages = FakeWebPagePlaces(answerTime = 5.seconds))
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()

            val shown = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(listOf("geo:47.1,8.5", ARTICLE), shown.cached.bookmarks.map { it.place })
            assertEquals(false, shown.refreshing)
            val written = CachedBookmark("/priv/social/v1/bookmarks/e.json", "geo:1,2")
            account.updateCached { it.copy(bookmarks = it.bookmarks + written) }
            runCurrent()
            advanceTimeBy(6.seconds)
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(listOf("geo:47.1,8.5", "geo:1,2"), state.cached.bookmarks.map { it.place })
            assertEquals(listOf("geo:47.1,8.5", "geo:1,2"), cache.stored?.bookmarks?.map { it.place })
        }

    @Test
    fun aPageAnsweredNoPlaceBeforeTheAppStartedNeverShowsWhileItIsAskedAgain() =
        runTest {
            core.bookmarks =
                listOf(
                    SavedPlace(ARTICLE, "/priv/social/v1/bookmarks/a.json"),
                    SavedPlace(MUSEUM, "/priv/social/v1/bookmarks/b.json"),
                    SavedPlace("geo:47.1,8.5", "/priv/social/v1/bookmarks/d.json"),
                )
            // Both were answered no place over an hour ago, before this start (MUSEUM's card is a place now).
            val again = mapOf(ARTICLE to PageAnswer.NotPlaceToAskAgain, MUSEUM to PageAnswer.NotPlaceToAskAgain)
            val places = FakeWebPagePlaces(answerTime = 5.seconds, before = again)
            val account = controller(webPages = places)
            val shown = mutableListOf<List<String>>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                account.state.collect { state ->
                    (state as? AccountState.SignedIn)?.let { shown += it.cached.bookmarks.map { b -> b.place } }
                }
            }
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()

            assertEquals(listOf("geo:47.1,8.5"), assertIs<AccountState.SignedIn>(account.state.value).cached.bookmarks.map { it.place })
            assertEquals(listOf(ARTICLE, MUSEUM), places.asked)
            advanceTimeBy(6.seconds)
            runCurrent()

            assertEquals(
                listOf("geo:47.1,8.5", MUSEUM),
                assertIs<AccountState.SignedIn>(account.state.value).cached.bookmarks.map { it.place },
            )
            assertEquals(listOf("geo:47.1,8.5", MUSEUM), cache.stored?.bookmarks?.map { it.place })
            assertTrue(shown.none { ARTICLE in it }, "the page that is still no place never showed: $shown")
        }

    @Test
    fun aPageThatIsAPlaceNowDoesNotComeBackOverAWriteSinceTheRefreshButAtTheNextRefresh() =
        runTest {
            core.bookmarks =
                listOf(
                    SavedPlace(MUSEUM, "/priv/social/v1/bookmarks/b.json"),
                    SavedPlace("geo:47.1,8.5", "/priv/social/v1/bookmarks/d.json"),
                )
            val places = FakeWebPagePlaces(answerTime = 5.seconds, before = mapOf(MUSEUM to PageAnswer.NotPlaceToAskAgain))
            val account = controller(webPages = places)
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()
            // The user unbookmarks it meanwhile, from its place page.
            account.updateCached { it.copy(bookmarks = it.bookmarks.filterNot { b -> b.place == MUSEUM }) }
            runCurrent()
            core.bookmarks = core.bookmarks.filterNot { it.place == MUSEUM }
            advanceTimeBy(6.seconds)
            runCurrent()
            assertEquals(listOf("geo:47.1,8.5"), assertIs<AccountState.SignedIn>(account.state.value).cached.bookmarks.map { it.place })

            core.bookmarks = core.bookmarks + SavedPlace(MUSEUM, "/priv/social/v1/bookmarks/b.json")
            account.refresh()
            runCurrent()
            assertEquals(
                setOf("geo:47.1,8.5", MUSEUM),
                assertIs<AccountState.SignedIn>(account.state.value)
                    .cached.bookmarks
                    .map { it.place }
                    .toSet(),
                "its place answer is kept",
            )
        }

    @Test
    fun aSignOutForgetsTheWebPageAnswers() =
        runTest {
            val places = FakeWebPagePlaces()
            val account = controller(webPages = places)
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()

            account.signOut()
            runCurrent()

            assertIs<AccountState.SignedOut>(account.state.value)
            assertEquals(1, places.forgotten)
        }

    @Test
    fun aNewRefreshStartsTheChecksOverAndASignOutStopsThem() =
        runTest {
            core.bookmarks = listOf(SavedPlace(ARTICLE, "/priv/social/v1/bookmarks/a.json"))
            val places = FakeWebPagePlaces(answerTime = 5.seconds)
            val account = controller(webPages = places)
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()
            advanceTimeBy(1.seconds)

            account.refresh()
            runCurrent()
            advanceTimeBy(4.5.seconds)
            runCurrent()
            assertEquals(listOf(ARTICLE, ARTICLE), places.asked)
            assertEquals(emptyList(), places.answered, "the first refresh's check was stopped")
            assertEquals(listOf(ARTICLE), assertIs<AccountState.SignedIn>(account.state.value).cached.bookmarks.map { it.place })

            account.signOut()
            runCurrent()
            advanceTimeBy(10.seconds)
            runCurrent()
            assertEquals(emptyList(), places.answered, "the sign-out stopped the second one")
            assertIs<AccountState.SignedOut>(account.state.value)
            assertNull(cache.stored)
        }

    @Test
    fun anOlderRefreshsPageAnswersDoNotBringBackWhatANewerRefreshNoLongerHas() =
        runTest {
            core.bookmarks =
                listOf(
                    SavedPlace(MUSEUM, "/priv/social/v1/bookmarks/b.json"),
                    SavedPlace("geo:47.1,8.5", "/priv/social/v1/bookmarks/d.json"),
                )
            // Answered no place over an hour ago; its card is a place now, which the first refresh's check finds.
            val places = FakeWebPagePlaces(answerTime = 5.seconds, before = mapOf(MUSEUM to PageAnswer.NotPlaceToAskAgain))
            val io = HoldingDispatcher(StandardTestDispatcher(testScheduler))
            val account = controller(webPages = places, io = io)
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()
            assertEquals(listOf(MUSEUM), places.asked)

            // Unbookmarked on another device. The next refresh's result is on the queue, held while it
            // stores the data (its own check not started yet), when the first check's answer comes.
            core.bookmarks = core.bookmarks.filterNot { it.place == MUSEUM }
            io.holding = true
            account.refresh()
            runCurrent()
            assertTrue(io.held > 0, "the newer refresh is storing its data")
            advanceTimeBy(6.seconds)
            runCurrent()
            assertEquals(listOf(MUSEUM), places.answered, "the first refresh's check answered before the newer one's started")
            io.release()
            runCurrent()

            assertEquals(listOf("geo:47.1,8.5"), assertIs<AccountState.SignedIn>(account.state.value).cached.bookmarks.map { it.place })
            assertEquals(listOf("geo:47.1,8.5"), cache.stored?.bookmarks?.map { it.place })
        }

    @Test
    fun aRefreshWhilePinakesHangsIsNotHeldBack() =
        runTest {
            core.bookmarks = listOf(SavedPlace(UNANSWERED, "/priv/social/v1/bookmarks/a.json"))
            val account = controller(webPages = FakeWebPagePlaces(hanging = setOf(UNANSWERED)))
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()
            core.bookmarks = core.bookmarks + SavedPlace("geo:1,2", "/priv/social/v1/bookmarks/b.json")

            account.refresh()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(listOf("geo:1,2", UNANSWERED), state.cached.bookmarks.map { it.place })
            advanceTimeBy(CHECKS_BUDGET * 2)
            runCurrent()
            assertEquals(
                listOf("geo:1,2", UNANSWERED),
                assertIs<AccountState.SignedIn>(account.state.value).cached.bookmarks.map { it.place },
            )
        }

    @Test
    fun aPinakesListChangeDuringARefreshBringsBackAPageThatIsAPlaceUnderTheNewList() =
        runTest {
            core.bookmarks =
                listOf(
                    SavedPlace(ARTICLE, "/priv/social/v1/bookmarks/a.json"),
                    SavedPlace("geo:47.1,8.5", "/priv/social/v1/bookmarks/d.json"),
                )
            val places = FakeWebPagePlaces()
            val account = controller(webPages = places)
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()
            assertEquals(listOf("geo:47.1,8.5"), assertIs<AccountState.SignedIn>(account.state.value).cached.bookmarks.map { it.place })

            // A refresh has read the kept answers (the article: no place) and is still running when
            // the user's new Pinakes list, which knows the article as a place, asks the pages again.
            val gate = CompletableDeferred<Unit>()
            places.knownGate = gate
            account.refresh()
            runCurrent()
            places.answers += ARTICLE to true
            places.askAgain()
            account.refreshAfterChange()
            runCurrent()
            places.knownGate = null
            gate.complete(Unit)
            runCurrent()

            assertEquals(3, core.loads, "one more refresh followed the running one")
            assertEquals(
                setOf(ARTICLE, "geo:47.1,8.5"),
                assertIs<AccountState.SignedIn>(account.state.value)
                    .cached.bookmarks
                    .map { it.place }
                    .toSet(),
            )
            assertEquals(
                setOf(ARTICLE, "geo:47.1,8.5"),
                cache.stored
                    ?.bookmarks
                    ?.map { it.place }
                    ?.toSet(),
            )
        }

    @Test
    fun aRefreshAfterAChangeFollowsTheRunningOneOnceAndAPlainRefreshCountsTheRunningOne() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(1, core.loads, "the restore read the data once")

            account.refreshAfterChange()
            runCurrent()
            assertEquals(2, core.loads, "with none running, it reads once")

            // The Bookmarks page opened while a refresh runs takes that one's data.
            var gate = CompletableDeferred<Unit>()
            core.listGate = gate
            account.refresh()
            runCurrent()
            account.refresh()
            runCurrent()
            core.listGate = null
            gate.complete(Unit)
            runCurrent()
            assertEquals(3, core.loads, "a plain refresh while one ran made none")

            gate = CompletableDeferred()
            core.listGate = gate
            account.refresh()
            runCurrent()
            account.refreshAfterChange()
            account.refreshAfterChange()
            runCurrent()
            core.listGate = null
            gate.complete(Unit)
            runCurrent()

            assertEquals(5, core.loads, "two changes while one ran made one more refresh")
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection)
            assertEquals(false, state.refreshing)
        }

    @Test
    fun aRefreshAfterAChangeAlsoFollowsARunningOneThatGotAnAnswerItCannotRead() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            profile(USER, "Ada")
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(1, core.loads)

            val gate = CompletableDeferred<Unit>()
            core.listGate = gate
            core.listFailure = CoreFailure.Other("a Tag folder this version cannot read")
            account.refresh()
            runCurrent()
            account.refreshAfterChange()
            runCurrent()
            core.listGate = null
            gate.complete(Unit)
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(3, core.loads, "the refresh asked for followed the one that failed")
            assertEquals("Ada", state.user.name, "the one that followed read the data")
            assertEquals(Connection.Online, state.connection)
            assertEquals(false, state.refreshing)
        }

    @Test
    fun aRefreshAfterAChangeFollowsARunningOneWhoseResultRunsBeforeItsJobEnds() =
        runTest {
            followsARefreshStillCountedAsRunning(failure = null)
        }

    @Test
    fun aRefreshAfterAChangeFollowsARunningOneThatGotAnAnswerItCannotReadWhileItsJobRuns() =
        runTest {
            followsARefreshStillCountedAsRunning(failure = CoreFailure.Other("a Tag folder this version cannot read"))
        }

    /**
     * A refresh runs when a change asks for another; its result ([failure] or the data) reaches the
     * queue while its job still counts as active: the refresh asked for follows it all the same.
     */
    private suspend fun TestScope.followsARefreshStillCountedAsRunning(failure: CoreFailure?) {
        secrets.values[SecretStore.SESSION] = "grant-secret"
        cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
        core.restore = { AccountSession(USER, "homeserver") }
        val account = controller()
        account.start()
        runCurrent()
        assertEquals(1, core.loads)

        val gate = CompletableDeferred<Unit>()
        val hold = JobEndHold(backgroundScope.coroutineContext.job)
        core.listGate = gate
        core.listFailure = failure
        core.jobEndHold = hold
        account.refresh()
        runCurrent()
        // Only a refresh after the running one (which read the profile already) can read this.
        profile(USER, "Ada")
        account.refreshAfterChange()
        runCurrent()
        core.listGate = null
        gate.complete(Unit)
        runCurrent()

        assertEquals(true, hold.held?.isActive, "the refresh's job still counts as active")
        assertEquals(3, core.loads, "the refresh asked for followed while the ended one's job was still active")
        hold.release.complete(Unit)
        runCurrent()
        assertEquals(false, hold.held?.isActive)
        assertEquals(3, core.loads)
        val state = assertIs<AccountState.SignedIn>(account.state.value)
        assertEquals("Ada", state.user.name, "the one that followed read the data")
        assertEquals(Connection.Online, state.connection)
        assertEquals(false, state.refreshing)
    }

    @Test
    fun aRefreshStartedBeforeAnEndedOnesResultRanStaysTheRunningOne() =
        runTest {
            refreshStartedBeforeAnEndedOnesResult(aEnds = null)
        }

    @Test
    fun aRefreshStartedBeforeTheResultOfOneThatGotAnAnswerItCannotReadStaysTheRunningOne() =
        runTest {
            refreshStartedBeforeAnEndedOnesResult(aEnds = CoreFailure.Other("a Tag folder this version cannot read"))
        }

    @Test
    fun aRefreshStartedBeforeTheResultOfOneThatFoundTheHomeserverUnreachableStaysTheRunningOne() =
        runTest {
            refreshStartedBeforeAnEndedOnesResult(aEnds = CoreFailure.Network("unreachable"))
        }

    /**
     * Refresh A ends (with the data, or [aEnds]: an answer this version cannot read, or no answer)
     * while the queue is busy, and a refresh asked before A's result reached the queue starts B ahead
     * of that result: B stays the running refresh, shown as refreshing and online, and a change waits
     * for it.
     */
    private suspend fun TestScope.refreshStartedBeforeAnEndedOnesResult(aEnds: CoreFailure?) {
        secrets.values[SecretStore.SESSION] = "grant-secret"
        cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
        core.restore = { AccountSession(USER, "homeserver") }
        val io = HoldingDispatcher(StandardTestDispatcher(testScheduler))
        val account = controller(io = io)
        account.start()
        runCurrent()
        assertEquals(1, core.loads)

        // Refresh A runs; the queue is busy storing an edit when A ends, and a refresh asked
        // before A's result reached the queue starts B once the queue is free, ahead of that result.
        var gate = CompletableDeferred<Unit>()
        core.listGate = gate
        account.refresh()
        runCurrent()
        assertEquals(2, core.loads)
        io.holding = true
        account.updateCached { it.copy(name = "Ada") }
        runCurrent()
        assertTrue(io.held > 0, "the queue is storing the edit")
        account.refresh()
        // A reads this tag after its gate; B, held at its gate, does not.
        core.tagPaths = listOf("/pub/social/v1/tags/a.json")
        core.files["/pub/social/v1/tags/a.json"] =
            """{"uri":"https://www.openstreetmap.org/node/1","label":"coffee","created_at":5}""".encodeToByteArray()
        core.listFailure = aEnds
        core.listGate = null
        gate.complete(Unit)
        runCurrent()
        assertEquals(2, core.loads, "nothing started while the queue was busy")
        gate = CompletableDeferred()
        core.listGate = gate
        val refreshing = mutableListOf<Boolean>()
        val collect =
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                account.state.collect { state ->
                    (state as? AccountState.SignedIn)?.let { refreshing += it.refreshing }
                }
            }
        io.release()
        runCurrent()
        collect.cancel()
        assertEquals(3, core.loads, "B started")
        assertTrue(
            refreshing.isNotEmpty() && refreshing.all { it },
            "B started before A's result ran, so refreshing stayed true: $refreshing",
        )
        val afterA = assertIs<AccountState.SignedIn>(account.state.value)
        if (aEnds == null) assertEquals(listOf("coffee"), afterA.cached.tags.map { it.label }, "A's result ran")
        assertEquals(true, afterA.refreshing, "B still reads, so the Account page shows it refreshing")
        assertEquals(Connection.Online, afterA.connection, "B's answer, not A's, tells whether the homeserver is reachable")
        assertEquals(emptySet(), health.missing.value)

        // A's result ran after B started: B still holds off another refresh, so a change made
        // now waits for B and follows it once.
        account.refreshAfterChange()
        runCurrent()
        assertEquals(3, core.loads, "the change waits for B")
        core.listGate = null
        gate.complete(Unit)
        runCurrent()
        assertEquals(4, core.loads, "one refresh followed B")
        val state = assertIs<AccountState.SignedIn>(account.state.value)
        assertEquals(Connection.Online, state.connection)
        assertEquals(false, state.refreshing)
    }

    @Test
    fun aWriteThatCannotBeStoredWhileARefreshReadsKeepsItShownRefreshing() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(1, core.loads)

            // The refresh reads the profile before it waits for the Tag folder.
            profile(USER, "Ada")
            val gate = CompletableDeferred<Unit>()
            core.listGate = gate
            account.refresh()
            runCurrent()
            assertEquals(true, assertIs<AccountState.SignedIn>(account.state.value).refreshing)
            // The phone cannot store a tag the user wrote while the refresh waits for the homeserver.
            cache.replaceFailure = IllegalStateException("database or disk is full")
            account.updateCached { it.copy(tags = it.tags + CachedTag("/pub/social/v1/tags/d.json", "geo:1,2", "view", 9)) }
            runCurrent()
            cache.replaceFailure = null
            assertEquals(true, assertIs<AccountState.SignedIn>(account.state.value).refreshing, "the refresh still reads")
            account.refresh()
            runCurrent()
            assertEquals(2, core.loads, "a tap meanwhile starts no second refresh")

            core.listGate = null
            gate.complete(Unit)
            runCurrent()
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals("Ada", state.user.name, "the refresh's data shows")
            assertEquals(false, state.refreshing)
            assertEquals(Connection.Online, state.connection)
        }

    @Test
    fun ringsReturnLinkForThisSignInIsShownAndOthersAreIgnored() =
        runTest {
            val account = controller()
            account.start()
            account.onForeground()
            val link = signIn(account)

            account.onRingCallback("pubkymaps://auth/success?nonce=someone-else")
            account.onRingCallback("https://example.com/auth/cancel?nonce=nonce1")
            runCurrent()
            assertEquals(AccountState.SigningIn(link), account.state.value)

            account.onRingCallback("pubkymaps://auth/success?nonce=nonce1")
            runCurrent()
            assertEquals(AccountState.SigningIn(link, returned = true), account.state.value)
            assertEquals(1, core.awaiting, "still waiting for the approval on the relay")
        }

    @Test
    fun cancelInRingEndsTheSignInAndDeletesItsState() =
        runTest {
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)

            account.onRingCallback("pubkymaps://auth/cancel?nonce=nonce1")
            runCurrent()

            assertEquals(AccountState.SignedOut("The sign-in was cancelled in Pubky Ring."), account.state.value)
            assertEquals(listOf("nonce1"), core.cancelled)
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN])
            assertEquals(0, core.awaiting)
        }

    @Test
    fun cancelHereEndsTheSignInWithoutANotice() =
        runTest {
            val account = controller()
            account.start()
            signIn(account)

            account.cancelSignIn()
            runCurrent()

            assertEquals(AccountState.SignedOut(), account.state.value)
            assertEquals(listOf("nonce1"), core.cancelled)
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN])
        }

    @Test
    fun anErrorInRingEndsTheSignInWithANotice() =
        runTest {
            val account = controller()
            account.start()
            signIn(account)

            account.onRingCallback("pubkymaps://auth/error?nonce=nonce1")
            runCurrent()

            assertEquals(AccountState.SignedOut("Pubky Ring could not sign you in. Please try again."), account.state.value)
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN])
        }

    @Test
    fun anUnreachableRelayOrAnExpiredLinkEndsTheSignInWithANotice() =
        runTest {
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)
            core.signInSteps.trySend(Result.failure(CoreFailure.Network("the sign-in relay is unreachable")))
            runCurrent()
            assertEquals(
                AccountState.SignedOut("Can't reach the sign-in relay. Check your connection and try again."),
                account.state.value,
            )
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN])

            signIn(account)
            core.signInSteps.trySend(Result.failure(CoreFailure.Auth("expired")))
            runCurrent()
            assertEquals(AccountState.SignedOut("The sign-in link expired. Please start again."), account.state.value)
        }

    @Test
    fun aRelayChangeShowsAndKeepsTheNewLink() =
        runTest {
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)

            core.signInSteps.trySend(Result.success(SignInStep.RelayChanged(core.link(7))))
            runCurrent()

            assertEquals(AccountState.SigningIn(core.link(7).url, relayChanged = true), account.state.value)
            assertEquals("state7", secrets.values[SecretStore.PENDING_SIGN_IN])
            assertEquals(1, core.awaiting, "waits again, on the new relay")
            // The new flow's return link counts, the old one no longer does.
            account.onRingCallback("pubkymaps://auth/cancel?nonce=nonce1")
            runCurrent()
            assertIs<AccountState.SigningIn>(account.state.value)
            account.onRingCallback("pubkymaps://auth/success?nonce=nonce7")
            runCurrent()
            assertEquals(true, (account.state.value as AccountState.SigningIn).returned)
        }

    @Test
    fun aPassportSignInIsStartedForPassportAndStaysOneOnANewRelayAndAfterARestart() =
        runTest {
            val first = controller()
            first.start()
            first.onForeground()
            val link = async { first.signIn(Signer.PubkyPassport) }
            runCurrent()

            assertEquals(core.link(1, Signer.PubkyPassport).url, link.await())
            assertEquals(listOf(Signer.PubkyPassport), core.signInsSigners)
            assertEquals(AccountState.SigningIn(core.link(1).url, signer = Signer.PubkyPassport), first.state.value)
            assertEquals(1, core.awaiting, "waits on the relay as for Ring")
            // A Ring sign-in started meanwhile does not get Passport's link (Passport's has no return links).
            val ring = async { first.signIn() }
            runCurrent()
            assertNull(ring.await())
            assertEquals(listOf(Signer.PubkyPassport), core.signInsSigners, "no second sign-in started")

            core.signInSteps.trySend(Result.success(SignInStep.RelayChanged(core.link(7, Signer.PubkyPassport))))
            runCurrent()
            assertEquals(
                AccountState.SigningIn(core.link(7).url, relayChanged = true, signer = Signer.PubkyPassport),
                first.state.value,
            )

            // A new process picks it up as Passport's from the stored state.
            val second = controller { FakePubkyCore() }
            second.start()
            runCurrent()
            assertEquals(Signer.PubkyPassport, (second.state.value as AccountState.SigningIn).signer)
        }

    @Test
    fun aKilledProcessContinuesTheSignInFromItsStoredState() =
        runTest {
            val first = controller()
            first.start()
            val link = signIn(first)

            // A new process: a new core and controller, the same stored secrets.
            val restarted = FakePubkyCore()
            val second = controller { restarted }
            second.start()
            runCurrent()
            assertEquals(AccountState.SigningIn(link), second.state.value)

            second.onForeground()
            runCurrent()
            assertEquals(1, restarted.awaiting)
            restarted.signInSteps.trySend(Result.success(SignInStep.SignedIn(AccountSession(USER, null), "grant-secret")))
            runCurrent()
            assertIs<AccountState.SignedIn>(second.state.value)
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN])
        }

    @Test
    fun ringsReturnLinkThatStartedTheProcessIsHandledAfterTheResume() =
        runTest {
            val first = controller()
            first.start()
            signIn(first)

            val second = controller { FakePubkyCore() }
            // As in MainActivity.onCreate right after Application.onCreate: queued in that order.
            second.start()
            second.onRingCallback("pubkymaps://auth/cancel?nonce=nonce1")
            runCurrent()

            assertEquals(AccountState.SignedOut("The sign-in was cancelled in Pubky Ring."), second.state.value)
            assertNull(secrets.values[SecretStore.PENDING_SIGN_IN])
        }

    @Test
    fun anApprovalThatArrivedWhileTheWaitWasCancelledIsTakenFromTheCore() =
        runTest {
            val account = controller()
            account.start()
            signIn(account)
            core.installed = SignInStep.SignedIn(AccountSession(USER, null), "grant-secret")

            account.onForeground()
            runCurrent()

            assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION])
            assertEquals(0, core.awaiting)
        }

    @Test
    fun aStoredSessionShowsTheCachedUserAtOnceAndStaysSignedInWhileTheHomeserverIsUnreachable() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            val tag = CachedTag("/pub/social/v1/tags/a.json", "geo:47.1,8.5", "bench", 1)
            cache.stored = CachedAccount(USER, "Ada", 500, listOf(tag), emptyList())
            val account = controller()

            account.start()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(AccountUser(USER, "Ada"), state.user)
            assertEquals(Connection.Offline, state.connection)
            assertEquals(listOf(tag), state.cached.tags)
            assertEquals(setOf(ServicePart.Homeserver), health.missing.value)
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION], "the session is kept for later")
            assertEquals(listOf("grant-secret"), core.restored)
        }

    @Test
    fun aRefreshReadsOnlyTheTagFilesTheStoredDataDoesNotKnow() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            val tag = CachedTag("/pub/social/v1/tags/a.json", "geo:47.1,8.5", "bench", 1)
            val post = "pubky://$USER/pub/pubky.app/posts/0034A0000001"
            cache.stored = CachedAccount(USER, "Ada", 500, listOf(tag), emptyList(), mapOf("/pub/social/v1/tags/b.json" to post))
            core.tagPaths = listOf("a", "b", "c").map { "/pub/social/v1/tags/$it.json" }
            core.files["/pub/social/v1/tags/c.json"] =
                """{"uri":"https://www.openstreetmap.org/node/1","label":"coffee","created_at":5}""".encodeToByteArray()
            core.restore = { AccountSession(USER, "homeserver") }
            val account = controller()

            account.start()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection)
            assertEquals(listOf("/pub/social/v1/tags/c.json"), core.gets)
            assertEquals(listOf("coffee", "bench"), state.cached.tags.map { it.label })
            assertEquals(mapOf("/pub/social/v1/tags/b.json" to post), cache.stored?.otherTags)

            // A tag the user writes keeps them for the next refresh.
            account.updateCached { it.copy(tags = it.tags + CachedTag("/pub/social/v1/tags/d.json", "geo:1,2", "view", 9)) }
            runCurrent()
            assertEquals(mapOf("/pub/social/v1/tags/b.json" to post), cache.stored?.otherTags)
        }

    @Test
    fun theRestoreIsRetriedInTheForegroundUntilTheHomeserverAnswers() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            profile(USER, "Ada")
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(Connection.Offline, (account.state.value as AccountState.SignedIn).connection)

            core.restore = { AccountSession(USER, "homeserver") }
            advanceTimeBy(16.seconds)
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection)
            assertEquals("Ada", state.user.name)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(2, core.restored.size)
        }

    @Test
    fun aConnectionThatComesBackRetriesTheHomeserverAtOnceInsteadOfAfterTheNextWait() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            profile(USER, "Ada")
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            // Offline long enough that the next retry is 5 minutes away.
            advanceTimeBy((15 + 30 + 60 + 120 + 1).seconds)
            runCurrent()
            assertEquals(5, core.restored.size)

            core.restore = { AccountSession(USER, "homeserver") }
            account.onNetworkAvailable()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection)
            assertEquals("Ada", state.user.name)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(6, core.restored.size)
        }

    @Test
    fun theMapsTryAgainRetriesTheHomeserverAtOnce() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            profile(USER, "Ada")
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(1, core.restored.size)
            assertEquals(setOf(ServicePart.Homeserver), health.missing.value)

            core.restore = { AccountSession(USER, "homeserver") }
            health.tryAgain()
            runCurrent()

            assertEquals(2, core.restored.size)
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun aConnectionThatComesBackInTheBackgroundIsTriedOnceWithoutRetriesOnATimer() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(1, core.restored.size)

            account.onNetworkAvailable()
            runCurrent()
            assertEquals(2, core.restored.size)
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            advanceTimeBy(600.seconds)
            runCurrent()
            assertEquals(2, core.restored.size, "no retries on a timer in the background")
        }

    @Test
    fun aRetryAskedForWhileAnAttemptRunsFollowsAtOnceWhenThatAttemptFails() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            val account = controller()
            account.start()
            runCurrent()
            val gate = CompletableDeferred<Unit>()
            core.restore = {
                gate.await()
                throw CoreFailure.Network("made before the network worked")
            }

            // The network is the default (the attempt starts), then Android has validated it.
            account.onNetworkAvailable()
            runCurrent()
            account.onNetworkAvailable()
            runCurrent()
            assertEquals(2, core.restored.size, "one attempt at a time")

            core.restore = { AccountSession(USER, "homeserver") }
            gate.complete(Unit)
            runCurrent()

            assertEquals(3, core.restored.size)
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
        }

    @Test
    fun aConnectionThatComesBackReadsTheDataAgainWhenTheSessionWasRestoredBeforeTheHomeserverWentAway() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            profile(USER, "Ada")
            core.restore = { AccountSession(USER, "homeserver") }
            core.failReads = CoreFailure.Network("unreachable")
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            core.failReads = null
            account.onNetworkAvailable()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection)
            assertEquals("Ada", state.user.name)
            assertEquals(1, core.restored.size, "the session stays; only the data is read again")
        }

    /** [core], counting each read of the data (its first step reads the profile at its first path), also one that fails. */
    private fun countingReads(): Pair<PubkyCore, () -> Int> {
        var reads = 0

        fun record(uri: String) {
            if (uri.endsWith(PROFILE_PATHS.first())) reads++
        }
        val counting =
            object : PubkyCore by core {
                override suspend fun publicGet(uri: String): ByteArray {
                    record(uri)
                    return core.publicGet(uri)
                }

                override suspend fun publicGetBounded(
                    uri: String,
                    maxBytes: Int,
                ): ByteArray {
                    record(uri)
                    return core.publicGetBounded(uri, maxBytes)
                }
            }
        return counting to { reads }
    }

    @Test
    fun aChangeWhileTheHomeserverIsUnreachableLeavesTheReadToTheNextRetry() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            profile(USER, "Ada")
            core.restore = { AccountSession(USER, "homeserver") }
            core.failReads = CoreFailure.Network("unreachable")
            val (counting, reads) = countingReads()
            val account = controller(createCore = { counting })
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)
            assertEquals(1, reads())

            // The Pinakes server list changed 5 s into the 15 s wait.
            advanceTimeBy(5.seconds)
            account.refreshAfterChange()
            runCurrent()
            assertEquals(1, reads(), "no attempt that would fail")
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            // The retry comes at 15 s as it would have, not one wait further off at 5 + 30 s, and reads the data.
            core.failReads = null
            advanceTimeBy(10.seconds)
            runCurrent()
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(2, reads())
            assertEquals(Connection.Online, state.connection)
            assertEquals("Ada", state.user.name)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun aWriteRefusedAsSignedOutWhileShownOfflineChecksTheSessionAtOnce() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            core.failReads = CoreFailure.Network("a 503 while the write was on its way")
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            // The write then came back refused as signed out: the homeserver answers.
            core.failReads = CoreFailure.Auth("grant expired")
            account.refreshAfterChange(answered = true)
            runCurrent()

            assertEquals(
                AccountState.SignedOut("Your sign-in has ended. Please sign in again."),
                account.state.value,
                "not after the 15 s wait",
            )
            assertNull(secrets.values[SecretStore.SESSION])
        }

    @Test
    fun aChangeWhileARetryReadsTheUnreachableHomeserverIsReadAgainAfterIt() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            core.failReads = CoreFailure.Network("unreachable")
            val (counting, reads) = countingReads()
            val account = controller(createCore = { counting })
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(1, reads())

            // The retry reads while still shown offline; the change comes before its answer.
            core.failReads = null
            val gate = CompletableDeferred<Unit>()
            core.listGate = gate
            advanceTimeBy(16.seconds)
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)
            account.refreshAfterChange()
            runCurrent()
            profile(USER, "Ada")
            core.listGate = null
            gate.complete(Unit)
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(3, reads(), "one more read after the retry's, which may predate the change")
            assertEquals("Ada", state.user.name, "only the read after the change has the profile")
            assertEquals(Connection.Online, state.connection)
            assertEquals(false, state.refreshing)
        }

    @Test
    fun aConnectionThatComesBackWhileTheHomeserverAnswersChangesNothing() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            core.restore = { AccountSession(USER, "homeserver") }
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
            core.failReads = CoreFailure.Network("would show as offline if read again")

            account.onNetworkAvailable()
            runCurrent()

            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
            assertEquals(1, core.restored.size)
        }

    @Test
    fun anEndedSessionSignsOutAndDeletesWhatThePhoneHad() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { throw CoreFailure.Auth("revoked") }
            val account = controller()

            account.start()
            runCurrent()

            assertEquals(AccountState.SignedOut("Your sign-in has ended. Please sign in again."), account.state.value)
            assertNull(secrets.values[SecretStore.SESSION])
            assertNull(cache.stored)
        }

    @Test
    fun signOutRevokesTheSessionAndDeletesWhatThePhoneHad() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            val account = controller()
            account.start()
            runCurrent()

            account.signOut()
            runCurrent()

            assertEquals(AccountState.SignedOut(), account.state.value)
            assertNull(secrets.values[SecretStore.SESSION])
            assertNull(cache.stored)
            assertEquals(1, core.forgotten)
        }

    @Test
    fun signOutWithoutTheHomeserverSaysTheSignInIsStillListedInRing() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            val account = controller()
            account.start()
            runCurrent()

            account.signOut()
            runCurrent()

            val state = assertIs<AccountState.SignedOut>(account.state.value)
            assertTrue(state.notice!!.contains("could not be revoked"))
            assertNull(secrets.values[SecretStore.SESSION])
            assertNull(cache.stored)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun aSessionWithNothingCachedIsLoadingUntilItIsRestored() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            var answer: () -> AccountSession = { throw CoreFailure.Network("unreachable") }
            core.restore = { answer() }
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(AccountState.Loading, account.state.value)

            answer = { AccountSession(OTHER_USER, null) }
            advanceTimeBy(16.seconds)
            runCurrent()
            assertEquals(OTHER_USER, (account.state.value as AccountState.SignedIn).user.publicKey)
        }

    @Test
    fun aCoreThatCannotLoadMakesSignInUnavailable() =
        runTest {
            val account = controller { throw Error("libpubky_maps_core.so not found") }
            account.start()
            runCurrent()
            // Nothing stored: the start needs no core, so it does not try one.
            assertEquals(AccountState.SignedOut(), account.state.value)

            // Opening the Account page tries it, before Sign in can be tapped.
            account.prepareSignIn()
            runCurrent()

            val state = assertIs<AccountState.Unavailable>(account.state.value)
            assertTrue(state.reason.contains("not available"))
            assertNull(account.signIn())
        }

    @Test
    fun aCoreThatCannotLoadMakesAStoredSignInUnavailableAtStart() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            val account = controller { throw Error("libpubky_maps_core.so not found") }
            account.start()
            runCurrent()

            assertIs<AccountState.Unavailable>(account.state.value)
        }

    @Test
    fun aStartWithNothingStoredBuildsNoCoreUntilTheAccountPageOrASignInNeedsIt() =
        runTest {
            var built = 0
            val account = controller(createCore = { core.also { built++ } })
            account.start()
            account.onForeground()
            account.onNetworkAvailable()
            runCurrent()
            assertEquals(AccountState.SignedOut(), account.state.value)
            assertEquals(0, built, "a user who never signs in runs no core (no DHT node)")

            account.prepareSignIn()
            runCurrent()
            assertEquals(1, built)
            assertEquals(AccountState.SignedOut(), account.state.value)

            // The page opened again and the sign-in reuse the one core.
            account.prepareSignIn()
            val link = signIn(account)
            assertEquals(1, built)
            assertEquals(AccountState.SigningIn(link), account.state.value)
        }

    @Test
    fun aSignInTapBuildsTheCoreWhenThePageDidNot() =
        runTest {
            var built = 0
            val account = controller(createCore = { core.also { built++ } })
            account.start()
            account.onForeground()
            runCurrent()

            val link = signIn(account)
            approve()
            runCurrent()

            assertEquals(1, built)
            assertEquals(core.link(1).url, link)
            assertEquals(USER, assertIs<AccountState.SignedIn>(account.state.value).user.publicKey)
        }

    @Test
    fun aSignInLeftRunningBuildsTheCoreAtStart() =
        runTest {
            secrets.values[SecretStore.PENDING_SIGN_IN] = "state4"
            var built = 0
            val account = controller(createCore = { core.also { built++ } })
            account.start()
            runCurrent()

            assertEquals(1, built)
            assertEquals(AccountState.SigningIn(core.link(4).url), account.state.value)
        }

    @Test
    fun aPrepareWhileSignedInBuildsNothingMore() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            core.restore = { AccountSession(USER, "homeserver") }
            var built = 0
            val account = controller(createCore = { core.also { built++ } })
            account.start()
            runCurrent()
            account.prepareSignIn()
            runCurrent()

            assertEquals(1, built)
            assertIs<AccountState.SignedIn>(account.state.value)
        }

    @Test
    fun aNewUserWithNothingWrittenYetIsOnlineNotOffline() =
        runTest {
            // No profile, no tags folder, no saved places: the homeserver answers 404 for each.
            val account = controller()
            account.start()
            account.onForeground()
            signIn(account)
            approve()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection)
            assertEquals(false, state.refreshing)
            assertEquals(emptySet(), health.missing.value)
            assertNull(state.user.name)
        }

    @Test
    fun aRefreshThatEndsAfterTheSignOutChangesNothing() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            core.tagPaths = listOf("/pub/social/v1/tags/a.json")
            val gate = CompletableDeferred<Unit>()
            core.listGate = gate
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(true, (account.state.value as AccountState.SignedIn).refreshing)

            account.signOut()
            runCurrent()
            core.failReads = CoreFailure.Auth("not signed in")
            gate.complete(Unit)
            runCurrent()

            assertEquals(AccountState.SignedOut(), account.state.value)
        }

    @Test
    fun aSecretThatCannotBeStoredEndsTheSignInWithANoticeInsteadOfACrash() =
        runTest {
            secrets.writeFailure = IllegalStateException("keystore")
            val account = controller()
            account.start()

            val link = async { account.signIn() }
            runCurrent()

            assertNull(link.await())
            val state = assertIs<AccountState.SignedOut>(account.state.value)
            assertTrue(state.notice!!.contains("could not be stored"))
            // The queue still works.
            secrets.writeFailure = null
            assertEquals(core.link(2).url, signIn(account))
        }

    @Test
    fun aSecretStoreThatFailsDuringARestoreRetryIsRetriedInsteadOfCrashing() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(Connection.Offline, (account.state.value as AccountState.SignedIn).connection)

            // The retry's read of the stored session fails (the Keystore does not answer).
            secrets.readFailure = IllegalStateException("keystore busy")
            advanceTimeBy(16.seconds)
            runCurrent()
            assertEquals(Connection.Offline, (account.state.value as AccountState.SignedIn).connection)
            assertEquals(setOf(ServicePart.Homeserver), health.missing.value)
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION], "the session is kept")

            // The next retry reads it and the homeserver answers.
            secrets.readFailure = null
            core.restore = { AccountSession(USER, "homeserver") }
            advanceTimeBy(31.seconds)
            runCurrent()
            assertEquals(Connection.Online, (account.state.value as AccountState.SignedIn).connection)
        }

    /** [secrets] whose first [failures] reads of the secret [name] throw, as a Keystore that does not answer. */
    private inner class FlakyReads(
        private val name: String,
        private val failures: Int,
    ) : SecretStore by secrets {
        val reads = mutableMapOf<String, Int>()

        override suspend fun read(name: String): String? {
            val n = reads.getOrElse(name) { 0 } + 1
            reads[name] = n
            if (name == this.name && n <= failures) throw IllegalStateException("Keystore did not answer")
            return secrets.read(name)
        }
    }

    @Test
    fun aStoredSessionWhoseFirstReadFailsIsStillRestored() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            core.restore = { AccountSession(USER, "homeserver") }
            val flaky = FlakyReads(SecretStore.SESSION, failures = 1)
            val account = controller(secrets = flaky)
            account.start()
            runCurrent()
            assertEquals(AccountState.Loading, account.state.value, "the second read waits a moment")

            advanceTimeBy(SECRET_READ_RETRY)
            runCurrent()
            assertEquals(USER, assertIs<AccountState.SignedIn>(account.state.value).user.publicKey)
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION])
        }

    @Test
    fun aRunningSignInWhoseFirstReadFailsStillWaitsForRing() =
        runTest {
            secrets.values[SecretStore.PENDING_SIGN_IN] = "state4"
            val flaky = FlakyReads(SecretStore.PENDING_SIGN_IN, failures = 1)
            val account = controller(secrets = flaky)
            account.start()
            advanceTimeBy(SECRET_READ_RETRY)
            runCurrent()

            assertEquals(AccountState.SigningIn(core.link(4).url), account.state.value)
            assertEquals(2, flaky.reads[SecretStore.PENDING_SIGN_IN])
        }

    @Test
    fun aStoredSessionThatCannotBeReadTwiceStartsSignedOutWithANoticeAndStays() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            core.restore = { AccountSession(USER, "homeserver") }
            val flaky = FlakyReads(SecretStore.SESSION, failures = 2)
            val account = controller(secrets = flaky)
            account.start()
            advanceTimeBy(SECRET_READ_RETRY)
            runCurrent()

            val notice = assertIs<AccountState.SignedOut>(account.state.value).notice.orEmpty()
            assertTrue(notice.contains("could not be read") && notice.contains("Restart the app"), notice)
            assertEquals(2, flaky.reads[SecretStore.SESSION])
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION], "kept for the next start")
        }

    @Test
    fun aLeftoverSignInThatCannotBeReadDoesNotHideAReadableSession() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            secrets.values[SecretStore.PENDING_SIGN_IN] = "state4"
            core.restore = { AccountSession(USER, "homeserver") }
            val flaky = FlakyReads(SecretStore.PENDING_SIGN_IN, failures = 2)
            val account = controller(secrets = flaky)
            account.start()
            advanceTimeBy(SECRET_READ_RETRY)
            runCurrent()

            assertEquals(USER, assertIs<AccountState.SignedIn>(account.state.value).user.publicKey)
            assertEquals(null, flaky.reads[SecretStore.PENDING_SIGN_IN], "a leftover is deleted unread")
            assertEquals(null, secrets.values[SecretStore.PENDING_SIGN_IN])
            assertEquals("grant-secret", secrets.values[SecretStore.SESSION])
        }

    @Test
    fun aRunningSignInThatCannotBeReadTwiceStartsSignedOutWithANoticeAndStays() =
        runTest {
            secrets.values[SecretStore.PENDING_SIGN_IN] = "state4"
            val flaky = FlakyReads(SecretStore.PENDING_SIGN_IN, failures = 2)
            val account = controller(secrets = flaky)
            account.start()
            advanceTimeBy(SECRET_READ_RETRY)
            runCurrent()

            val notice = assertIs<AccountState.SignedOut>(account.state.value).notice.orEmpty()
            assertTrue(notice.contains("could not be read") && notice.contains("Restart the app"), notice)
            assertEquals(2, flaky.reads[SecretStore.PENDING_SIGN_IN])
            assertEquals("state4", secrets.values[SecretStore.PENDING_SIGN_IN], "kept for the next start")
        }

    @Test
    fun aCacheThatCannotBeWrittenAfterARefreshEndsTheRefresh() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            profile(USER, "Ada L.")
            cache.replaceFailure = IllegalStateException("database is locked")
            val (counting, reads) = countingReads()
            val account = controller(createCore = { counting })

            account.start()
            account.onForeground()
            runCurrent()

            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(false, state.refreshing, "Refresh works again")
            assertEquals("Ada", state.user.name, "what the phone has is shown")
            // The homeserver answered: no retries on a timer.
            advanceTimeBy(600.seconds)
            runCurrent()
            assertEquals(1, reads())
            // And a later refresh that can write goes through.
            cache.replaceFailure = null
            account.refresh()
            runCurrent()
            assertEquals("Ada L.", (account.state.value as AccountState.SignedIn).user.name)
        }

    @Test
    fun aWriteThatCannotBeStoredAfterARefreshFoundTheHomeserverUnreachableShowsNoRefresh() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, null, null, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            val account = controller()
            account.start()
            runCurrent()
            // The refresh's job still counts as active when its result has run (as it can in the app).
            val hold = JobEndHold(backgroundScope.coroutineContext.job)
            core.jobEndHold = hold
            core.listFailure = CoreFailure.Network("unreachable")
            account.refresh()
            runCurrent()
            assertEquals(true, hold.held?.isActive)
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            // A write the phone cannot store leaves Refresh shown, not a progress bar of a refresh
            // that has ended.
            cache.replaceFailure = IllegalStateException("database or disk is full")
            account.updateCached { it.copy(name = "Ada") }
            runCurrent()
            cache.replaceFailure = null
            assertEquals(false, assertIs<AccountState.SignedIn>(account.state.value).refreshing)
            // And Refresh works (a listing that fails counts no load).
            assertEquals(1, core.loads)
            account.refresh()
            runCurrent()
            assertEquals(2, core.loads)
            hold.release.complete(Unit)
            runCurrent()
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
        }

    @Test
    fun aRetryThatReadsTheDataButCannotStoreItIsTriedAgainAfterTheNextWait() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            core.failReads = CoreFailure.Network("unreachable")
            val (counting, reads) = countingReads()
            val account = controller(createCore = { counting })
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            // The 15 s retry reads the data, and the phone cannot store it (a full disk).
            core.failReads = null
            profile(USER, "Ada L.")
            cache.replaceFailure = IllegalStateException("database or disk is full")
            advanceTimeBy(16.seconds)
            runCurrent()
            assertEquals(2, reads())
            val failed = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Offline, failed.connection, "what is shown is still the phone's old copy")
            assertEquals(false, failed.refreshing)
            assertEquals(setOf(ServicePart.Homeserver), health.missing.value)

            // The next retry comes one wait (30 s) later, not only at the next foreground or network change.
            cache.replaceFailure = null
            advanceTimeBy(28.seconds)
            runCurrent()
            assertEquals(2, reads())
            advanceTimeBy(3.seconds)
            runCurrent()
            assertEquals(3, reads())
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection)
            assertEquals("Ada L.", state.user.name)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun aRestoreRetryThatCannotOpenTheCacheIsTriedAgainAfterTheNextWait() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            profile(USER, "Ada L.")
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            // The 15 s retry restores the session, and the phone cannot open its copy of the data.
            core.restore = { AccountSession(USER, "homeserver") }
            cache.beginFailure = IllegalStateException("database is locked")
            advanceTimeBy(16.seconds)
            runCurrent()
            assertEquals(2, core.restored.size)
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)
            assertEquals(setOf(ServicePart.Homeserver), health.missing.value)

            // The next retry comes one wait (30 s) later and reads the data with the session restored then.
            cache.beginFailure = null
            advanceTimeBy(28.seconds)
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)
            advanceTimeBy(3.seconds)
            runCurrent()
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(2, core.restored.size, "the session stays; only the data is read again")
            assertEquals(Connection.Online, state.connection)
            assertEquals("Ada L.", state.user.name)
        }

    @Test
    fun aStartWhoseRestoreCannotOpenTheCacheIsTriedAgainAfterTheFirstWait() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            profile(USER, "Ada L.")
            // The restore's job still counts as running when its result runs on the queue.
            val hold = JobEndHold(backgroundScope.coroutineContext.job)
            core.restore = {
                hold.hold()
                AccountSession(USER, "homeserver")
            }
            cache.beginFailure = IllegalStateException("database is locked")
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(true, hold.held?.isActive)
            assertEquals(Connection.Connecting, assertIs<AccountState.SignedIn>(account.state.value).connection)

            cache.beginFailure = null
            advanceTimeBy(14.seconds)
            runCurrent()
            assertEquals(Connection.Connecting, assertIs<AccountState.SignedIn>(account.state.value).connection)
            advanceTimeBy(2.seconds)
            runCurrent()
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection, "not Connecting until a refresh tap")
            assertEquals("Ada L.", state.user.name)
            assertEquals(1, core.restored.size, "the session stays; only the data is read again")
            hold.release.complete(Unit)
        }

    /** Signed in from the cache at a start in the background, the restore reached the homeserver and could not open the cache. */
    private fun TestScope.restoredButNotStored(): AccountController {
        secrets.values[SecretStore.SESSION] = "grant-secret"
        cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
        profile(USER, "Ada L.")
        core.restore = { AccountSession(USER, "homeserver") }
        cache.beginFailure = IllegalStateException("database is locked")
        val account = controller()
        account.start()
        runCurrent()
        assertEquals(1, core.restored.size)
        assertEquals(Connection.Connecting, assertIs<AccountState.SignedIn>(account.state.value).connection)
        assertEquals(emptySet(), health.missing.value, "the homeserver answered")
        cache.beginFailure = null
        return account
    }

    @Test
    fun aStartInTheBackgroundWhoseRestoreCannotOpenTheCacheIsTriedWhenTheAppComesToTheForeground() =
        runTest {
            val account = restoredButNotStored()

            advanceTimeBy(600.seconds)
            runCurrent()
            assertEquals(
                Connection.Connecting,
                assertIs<AccountState.SignedIn>(account.state.value).connection,
                "no retries on a timer in the background",
            )

            account.onForeground()
            runCurrent()
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection, "not Connecting until a refresh tap")
            assertEquals("Ada L.", state.user.name)
            assertEquals(1, core.restored.size, "the session stays; only the data is read again")
        }

    @Test
    fun aWaitTheBackgroundStoppedAfterARestoreThatCannotOpenTheCacheIsTriedWhenTheAppComesBack() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            profile(USER, "Ada L.")
            core.restore = { AccountSession(USER, "homeserver") }
            cache.beginFailure = IllegalStateException("database is locked")
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            // The next attempt waits 15 s, and the app leaves the foreground before.
            assertEquals(Connection.Connecting, assertIs<AccountState.SignedIn>(account.state.value).connection)
            cache.beginFailure = null
            advanceTimeBy(10.seconds)
            account.onBackground()
            advanceTimeBy(600.seconds)
            runCurrent()
            assertEquals(Connection.Connecting, assertIs<AccountState.SignedIn>(account.state.value).connection)

            account.onForeground()
            runCurrent()
            val state = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals(Connection.Online, state.connection, "not Connecting until a refresh tap")
            assertEquals("Ada L.", state.user.name)
            assertEquals(1, core.restored.size, "the session stays; only the data is read again")
        }

    @Test
    fun aConnectionThatComesBackInTheBackgroundReadsTheDataOfARestoreThatCouldNotOpenTheCache() =
        runTest {
            val account = restoredButNotStored()

            account.onNetworkAvailable()
            runCurrent()
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
        }

    @Test
    fun aConnectionThatComesBackWhileARestoreThatCannotOpenTheCacheWaitsLeavesTheWaitAsItIs() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            profile(USER, "Ada L.")
            core.restore = { AccountSession(USER, "homeserver") }
            cache.beginFailure = IllegalStateException("database is locked")
            val account = controller()
            account.start()
            account.onForeground()
            runCurrent()
            cache.beginFailure = null

            // The homeserver answered: a network that comes back 5 s into the 15 s wait does not cut it short.
            advanceTimeBy(5.seconds)
            account.onNetworkAvailable()
            runCurrent()
            assertEquals(Connection.Connecting, assertIs<AccountState.SignedIn>(account.state.value).connection)
            advanceTimeBy(11.seconds)
            runCurrent()
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
        }

    @Test
    fun aWriteThatCannotBeStoredWhileARetryReadsLeavesTheNextWaitToThatRetry() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            core.failReads = CoreFailure.Network("unreachable")
            val (counting, reads) = countingReads()
            val account = controller(createCore = { counting })
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(1, reads())

            // The network comes back; its retry waits for a slow homeserver.
            core.failReads = null
            val gate = CompletableDeferred<Unit>()
            core.listGate = gate
            account.onNetworkAvailable()
            runCurrent()
            assertEquals(2, reads())
            // Meanwhile the phone cannot store a tag the user wrote.
            cache.replaceFailure = IllegalStateException("database or disk is full")
            account.updateCached { it.copy(tags = it.tags + CachedTag("/pub/social/v1/tags/d.json", "geo:1,2", "view", 9)) }
            runCurrent()
            cache.replaceFailure = null
            // Then the retry does not reach the homeserver.
            core.listFailure = CoreFailure.Network("unreachable")
            core.listGate = null
            gate.complete(Unit)
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            // The next retry is the first wait (15 s) after the network came back, not one wait further off.
            advanceTimeBy(14.seconds)
            runCurrent()
            assertEquals(2, reads())
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(3, reads())
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
            // And no second wait left from the write reads again.
            advanceTimeBy(600.seconds)
            runCurrent()
            assertEquals(3, reads())
        }

    @Test
    fun aNetworkThatCameBackDuringARetryThatCouldNotStoreItsDataAsksForNoRetryAtOnceLater() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            core.failReads = CoreFailure.Network("unreachable")
            val (counting, reads) = countingReads()
            val account = controller(createCore = { counting })
            account.start()
            account.onForeground()
            runCurrent()

            // The 15 s retry reads; the network comes back while it waits for a slow homeserver.
            core.failReads = null
            val gate = CompletableDeferred<Unit>()
            core.listGate = gate
            advanceTimeBy(16.seconds)
            runCurrent()
            account.onNetworkAvailable()
            runCurrent()
            // It reached the homeserver, and the phone cannot store what it read.
            cache.replaceFailure = IllegalStateException("database or disk is full")
            core.listGate = null
            gate.complete(Unit)
            runCurrent()
            assertEquals(2, reads())
            cache.replaceFailure = null

            // The next retry (15 s: the network came back) does not reach it either.
            core.failReads = CoreFailure.Network("unreachable")
            advanceTimeBy(16.seconds)
            runCurrent()
            assertEquals(3, reads())
            // That failure waits 30 s; the network's ask was answered by the read that reached the homeserver.
            core.failReads = null
            runCurrent()
            assertEquals(3, reads(), "no read at once")
            advanceTimeBy(28.seconds)
            runCurrent()
            assertEquals(3, reads())
            advanceTimeBy(3.seconds)
            runCurrent()
            assertEquals(4, reads())
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
        }

    @Test
    fun aWriteThatCannotBeStoredWhileShownOfflineLeavesTheRunningWaitAsItIs() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            core.failReads = CoreFailure.Network("unreachable")
            val (counting, reads) = countingReads()
            val account = controller(createCore = { counting })
            account.start()
            account.onForeground()
            runCurrent()
            assertEquals(1, reads())

            // 5 s into the 15 s wait, the phone cannot store a tag the user wrote.
            advanceTimeBy(5.seconds)
            cache.replaceFailure = IllegalStateException("database or disk is full")
            account.updateCached { it.copy(tags = it.tags + CachedTag("/pub/social/v1/tags/d.json", "geo:1,2", "view", 9)) }
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)

            // The retry comes at 15 s as it would have, not one wait further off at 5 + 30 s.
            cache.replaceFailure = null
            core.failReads = null
            advanceTimeBy(9.seconds)
            runCurrent()
            assertEquals(1, reads())
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(2, reads())
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
        }

    @Test
    fun aSignOutThatCannotClearTheCacheEndsSignedOutWithANotice() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            val account = controller()
            account.start()
            runCurrent()
            cache.clearFailure = IllegalStateException("database is locked")

            account.signOut()
            runCurrent()

            val state = assertIs<AccountState.SignedOut>(account.state.value)
            assertTrue(state.notice!!.contains("could not delete everything"))
            assertNull(secrets.values[SecretStore.SESSION], "the session is gone")
            assertEquals(1, core.forgotten)

            // The next start finishes it: no stored session, so the cache is cleared.
            cache.clearFailure = null
            val next = controller()
            next.start()
            runCurrent()
            assertEquals(AccountState.SignedOut(), next.state.value)
            assertNull(cache.stored)
        }

    @Test
    fun aSignOutWhileOfflineThatCannotClearTheCacheLeavesNoHomeserverLine() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            // The homeserver does not answer: signed in from the cache, the map names it.
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(Connection.Offline, assertIs<AccountState.SignedIn>(account.state.value).connection)
            assertEquals(setOf(ServicePart.Homeserver), health.missing.value)
            cache.clearFailure = IllegalStateException("database is locked")

            account.signOut()
            runCurrent()

            assertIs<AccountState.SignedOut>(account.state.value)
            assertEquals(emptySet(), health.missing.value, "nobody is signed in, so no homeserver is missing")
        }

    @Test
    fun aWriteTheHomeserverTookShowsInTheCachedDataAtOnce() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.restore = { AccountSession(USER, "homeserver") }
            val account = controller()
            account.start()
            runCurrent()
            val tag = CachedTag("/pub/social/v1/tags/T.json", "https://www.openstreetmap.org/node/1", "coffee", 7)

            account.updateCached { it.copy(tags = it.tags + tag) }
            runCurrent()

            assertEquals(listOf(tag), assertIs<AccountState.SignedIn>(account.state.value).cached.tags)
            assertEquals(listOf(tag), cache.stored!!.tags)
        }

    @Test
    fun aCacheUpdateWhileSignedOutChangesNothing() =
        runTest {
            val account = controller()
            account.start()
            runCurrent()

            account.updateCached { it.copy(name = "Eve") }
            runCurrent()

            assertEquals(AccountState.SignedOut(), account.state.value)
            assertNull(cache.stored)
        }

    @Test
    fun linksAndSecretsNeverShowInLogs() {
        val link = FakePubkyCore().link(1)
        assertEquals("SignInLink(<redacted>)", link.toString())
        assertEquals(false, AccountState.SigningIn(link.url).toString().contains("secret"))
        assertEquals(false, SignInStep.SignedIn(AccountSession(USER, null), "grant-secret").toString().contains("grant-secret"))
    }

    @Test
    fun avatarNetworkErrorRetainsCachedAvatarAndSignOutClearsIt() =
        runTest {
            val avatars =
                object : AvatarStore {
                    val map = mutableMapOf<String, ByteArray>()

                    override fun uri(publicKey: String): String? = map[publicKey]?.let { "mem://$publicKey" }

                    override fun write(
                        publicKey: String,
                        bytes: ByteArray,
                    ): String {
                        map[publicKey] = bytes
                        return "mem://$publicKey"
                    }

                    override fun clear() {
                        map.clear()
                    }
                }
            val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)
            val blobUri = "pubky://$USER/pub/pubky.app/blobs/a"
            avatars.write(USER, png)
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            core.files["pubky://$USER/pub/social/v1/profile.json"] =
                """{"name":"Ada","image":"$blobUri"}""".encodeToByteArray()
            core.restore = { AccountSession(USER, "homeserver") }

            val blobFailCore =
                object : PubkyCore by core {
                    override suspend fun publicGetBounded(
                        uri: String,
                        maxBytes: Int,
                    ): ByteArray =
                        if (uri == blobUri) throw CoreFailure.Network("avatar unreachable") else core.publicGetBounded(uri, maxBytes)
                }
            val account = controller(avatars = avatars, createCore = { blobFailCore })
            account.start()
            account.onForeground()
            runCurrent()

            val online = assertIs<AccountState.SignedIn>(account.state.value)
            assertEquals("mem://$USER", online.user.avatarUrl)

            account.signOut()
            runCurrent()
            assertIs<AccountState.SignedOut>(account.state.value)
            assertNull(avatars.uri(USER))
        }

    @Test
    fun aRealNetworkReturnWhileStartUpRestoreRunsRetriesAtOnceWhenTheRestoreFails() =
        runTest {
            secrets.values[SecretStore.SESSION] = "grant-secret"
            cache.stored = CachedAccount(USER, "Ada", 500, emptyList(), emptyList())
            profile(USER, "Ada")
            val firstAttempt = CompletableDeferred<Unit>()
            core.restore = {
                if (core.restored.size == 1) {
                    firstAttempt.await()
                    throw CoreFailure.Network("offline before the network came back")
                }
                AccountSession(USER, "homeserver")
            }
            val account = controller()
            account.start()
            runCurrent()
            assertEquals(1, core.restored.size)

            account.onNetworkAvailable()
            runCurrent()
            assertEquals(1, core.restored.size, "one restore at a time")

            firstAttempt.complete(Unit)
            runCurrent()

            assertEquals(2, core.restored.size)
            assertEquals(Connection.Online, assertIs<AccountState.SignedIn>(account.state.value).connection)
        }
}
