package to.pubky.maps.typed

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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class TypedPostIndexTest {
    private val reader = FakeTypedPostReader()
    private val store = MemoryTypedIndexStore()
    private val account = MutableStateFlow<AccountState>(AccountState.SignedOut())
    private val enabled = MutableStateFlow(true)
    private val deletes = MutableStateFlow<Set<String>>(emptySet())
    private var clock = 1_000_000L

    private fun signedIn(connection: Connection = Connection.Online) {
        account.value = AccountState.SignedIn(AccountUser(ME, "Ada"), CachedAccount(ME, "Ada", 1, emptyList(), emptyList()), connection)
    }

    private fun TestScope.index(limits: TypedIndexLimits = TypedIndexLimits()): TypedPostIndex =
        TypedPostIndex(
            reader = { reader },
            store = store,
            account = account,
            enabled = enabled,
            scope = backgroundScope,
            io = StandardTestDispatcher(testScheduler),
            now = { clock },
            limits = limits,
            deleted = deletes,
        ).also {
            it.start()
            runCurrent()
        }

    @Test
    fun theUsersAndTheirFollowsPostsAreReadKeptAndNewestFirst() =
        runTest {
            reader.posts[ME] = listOf(post(ME, "A", at = 3_000))
            reader.posts[FRIEND] = listOf(post(FRIEND, "B", at = 5_000), post(FRIEND, "C", at = 1_000))
            reader.follows = listOf(FRIEND, OTHER)
            reader.failing += OTHER
            val index = index()

            signedIn()
            runCurrent()

            assertEquals(
                listOf("B", "A", "C"),
                index.state.value.posts
                    .map { it.uri.substringAfterLast('/') },
            )
            assertEquals(clock, index.state.value.readAt)
            assertEquals(ME, store.stored?.viewer)
            assertEquals(3, store.stored?.posts?.size, "kept on the phone, a person whose homeserver failed left out")
        }

    @Test
    fun switchedOffNothingIsReadOrKept() =
        runTest {
            enabled.value = false
            reader.posts[ME] = listOf(post(ME, "A"))
            index()

            signedIn()
            runCurrent()

            assertEquals(emptyList(), reader.calls)
            assertNull(store.stored)
        }

    @Test
    fun offlineTheKeptIndexReadsAndNothingIsAsked() =
        runTest {
            store.stored = StoredTypedIndex(ME, 500, listOf(post(ME, "A")))
            val index = index()

            signedIn(Connection.Offline)
            runCurrent()

            assertEquals(
                listOf("A"),
                index.state.value.posts
                    .map { it.uri.substringAfterLast('/') },
            )
            assertEquals(emptyList(), reader.calls)
        }

    @Test
    fun anOwnHomeserverThatCannotBeReachedKeepsWhatWasKept() =
        runTest {
            store.stored = StoredTypedIndex(ME, 500, listOf(post(ME, "A")))
            reader.failing += ME
            val index = index()

            signedIn()
            runCurrent()

            assertEquals(
                listOf("A"),
                index.state.value.posts
                    .map { it.uri.substringAfterLast('/') },
            )
            assertEquals(500, index.state.value.readAt)
        }

    @Test
    fun aFreshIndexIsNotReadAgainUntilItIsStale() =
        runTest {
            val index = index()
            signedIn()
            runCurrent()
            val reads = reader.calls.count { it.startsWith("own") }

            index.refresh()
            runCurrent()
            assertEquals(reads, reader.calls.count { it.startsWith("own") })

            clock += 16.minutes.inWholeMilliseconds
            index.refresh()
            runCurrent()
            assertEquals(reads + 1, reader.calls.count { it.startsWith("own") })
        }

    @Test
    fun theReadIsBoundedPerPersonPeopleAndInAll() =
        runTest {
            reader.posts[ME] = (1..5).map { post(ME, "M$it", at = it.toLong()) }
            reader.follows = (1..10).map { "user$it" }
            reader.follows.forEach { user -> reader.posts[user] = (1..5).map { post(user, "$user-$it", at = 100L + it) } }
            val index = index(TypedIndexLimits(perUser = 2, followed = 3, total = 6, parallel = 2))

            signedIn()
            runCurrent()

            assertTrue(reader.calls.contains("own(2)"))
            assertTrue(reader.calls.count { it.startsWith("of(") } <= 3, "at most 3 people")
            assertTrue(reader.calls.contains("of(user1, 2)"))
            assertEquals(6, index.state.value.posts.size, "and no more than 6 posts in all")
        }

    @Test
    fun switchingOffStopsARunningReadAndDropsTheKeptIndex() =
        runTest {
            store.stored = StoredTypedIndex(ME, 500, listOf(post(ME, "A")))
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            reader.gate = gate
            val index = index()
            signedIn()
            runCurrent()
            assertTrue(reader.calls.contains("own(20)"), "a read is running")

            enabled.value = false
            runCurrent()
            gate.complete(Unit)
            runCurrent()

            assertEquals(emptyList(), index.state.value.posts)
            assertNull(store.stored, "the kept index names who the user follows: it goes")
            assertEquals(1, reader.calls.size, "nothing more is read")
        }

    @Test
    fun followsThatCannotBeReadKeepEveryonesPosts() =
        runTest {
            store.stored = StoredTypedIndex(ME, 500, listOf(post(FRIEND, "B"), post(ME, "old")))
            reader.posts[ME] = listOf(post(ME, "A"))
            reader.followsFail = true
            val index = index()

            signedIn()
            runCurrent()

            assertEquals(
                listOf("A", "B"),
                index.state.value.posts
                    .map { it.uri.substringAfterLast('/') }
                    .sorted(),
            )
        }

    @Test
    fun aPostForgottenWhileAReadRunsDoesNotComeBack() =
        runTest {
            reader.posts[ME] = listOf(post(ME, "A"), post(ME, "B"))
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            reader.gate = gate
            val index = index()
            signedIn()
            runCurrent()

            deletes.value = setOf(post(ME, "A").uri)
            gate.complete(Unit)
            runCurrent()

            assertEquals(
                listOf("B"),
                index.state.value.posts
                    .map { it.uri.substringAfterLast('/') },
            )
            assertEquals(listOf("B"), store.stored?.posts?.map { it.uri.substringAfterLast('/') })
        }

    @Test
    fun aDeletedPostIsForgottenAlsoInTheKeptCopy() =
        runTest {
            reader.posts[ME] = listOf(post(ME, "A"), post(ME, "B"))
            val index = index()
            signedIn()
            runCurrent()

            deletes.value = setOf(post(ME, "A").uri)
            runCurrent()

            assertEquals(
                listOf("B"),
                index.state.value.posts
                    .map { it.uri.substringAfterLast('/') },
            )
            assertEquals(listOf("B"), store.stored?.posts?.map { it.uri.substringAfterLast('/') })
        }

    @Test
    fun signingOutDropsTheKeptIndex() =
        runTest {
            reader.posts[ME] = listOf(post(ME, "A"))
            val index = index()
            signedIn()
            runCurrent()

            account.value = AccountState.SignedOut()
            runCurrent()

            assertNull(store.stored)
            assertEquals(emptyList(), index.state.value.posts)
        }

    @Test
    fun anotherAccountsKeptIndexIsNotShown() =
        runTest {
            store.stored = StoredTypedIndex(FRIEND, 500, listOf(post(FRIEND, "B")))
            enabled.value = true
            reader.failing += ME
            val index = index()

            signedIn()
            runCurrent()

            assertEquals(emptyList(), index.state.value.posts)
            assertNull(store.stored)
        }

    @Test
    fun postsAboutAPlaceAreFoundByItsLinks() {
        val posts = listOf(post(ME, "A", parent = "http://osm.org/node/1"), post(ME, "B", parent = "geo:1,1"))
        val normalize = { link: String -> if (link == "http://osm.org/node/1") NODE else link }
        assertEquals(listOf(posts[0]), postsAbout(posts, setOf(NODE), normalize))
    }

    @Test
    fun followsAreKeptInStateAndLoadedOffline() =
        runTest {
            reader.follows = listOf(FRIEND, OTHER)
            val index = index()
            signedIn()
            runCurrent()
            assertEquals(setOf(FRIEND, OTHER), index.state.value.follows)
            assertEquals(setOf(FRIEND, OTHER), store.stored?.follows)

            // Restart offline: follows are restored from the kept index.
            account.value = AccountState.SignedOut()
            runCurrent()
            store.stored = StoredTypedIndex(ME, 500, emptyList(), setOf(FRIEND))
            reader.failing += ME
            signedIn(Connection.Offline)
            runCurrent()
            assertEquals(setOf(FRIEND), index.state.value.follows)
        }

    @Test
    fun forgettingADeletedPostKeepsPersistedFollows() =
        runTest {
            val own = post(ME, "A")
            reader.posts[ME] = listOf(own)
            reader.follows = listOf(FRIEND)
            val index = index()
            signedIn()
            runCurrent()
            assertEquals(setOf(FRIEND), store.stored?.follows)

            deletes.value = setOf(own.uri)
            runCurrent()
            assertEquals(setOf(FRIEND), store.stored?.follows)
        }
}
