package to.pubky.maps.place

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class FollowedPlacesTest {
    private class TestClock(
        var ms: Long = 1_000_000L,
    ) : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(ms)
    }

    private class FakeReader(
        var followsList: List<String> = listOf("alice", "bob"),
        var followsFail: Boolean = false,
        val users: MutableMap<String, FollowedUserScan> = mutableMapOf(),
        val failingUsers: MutableSet<String> = mutableSetOf(),
    ) : FollowedPlaceReader {
        val scanned = mutableListOf<String>()

        override suspend fun follows(): List<String> {
            if (followsFail) throw CoreFailure.Network("homeserver unreachable")
            return followsList
        }

        override suspend fun scanUser(
            user: String,
            maxTags: Int,
            tagsCursor: String?,
            maxPosts: Int,
            budgetMs: Int,
        ): FollowedUserScan {
            scanned += user
            if (user in failingUsers) throw CoreFailure.Network("user homeserver unreachable")
            return users[user] ?: FollowedUserScan(user, null, emptyList(), emptyList())
        }

        override fun normalizeUri(uri: String): String = uri.replace("https://osm.org/", "https://www.openstreetmap.org/")
    }

    @Test
    fun unreachableFollowsListReturnsUnreachableWithoutCache() =
        runTest {
            val reader = FakeReader(followsFail = true)
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                )
            assertIs<SourceAnswer.Unreachable>(index.socialOf(listOf("https://www.openstreetmap.org/node/1"), "me"))
        }

    @Test
    fun scansTagsPostsAndProfilesForNormalizedPlaceLinks() =
        runTest {
            val reader =
                FakeReader(
                    followsList = listOf("alice", "bob", "me"),
                    users =
                        mutableMapOf(
                            "alice" to
                                FollowedUserScan(
                                    user = "alice",
                                    name = "Alice",
                                    tags =
                                        listOf(
                                            FollowedTagItem("https://www.openstreetmap.org/node/42", "coffee", 100),
                                            FollowedTagItem("https://www.openstreetmap.org/node/99", "park", 100),
                                        ),
                                    posts =
                                        listOf(
                                            FollowedPostItem(
                                                "p1",
                                                "pubky://alice/pub/social/v1/posts/p1",
                                                "https://www.openstreetmap.org/node/42",
                                                "note",
                                                "Great flat white",
                                                200,
                                            ),
                                        ),
                                ),
                            "bob" to
                                FollowedUserScan(
                                    user = "bob",
                                    name = "Bob",
                                    tags = listOf(FollowedTagItem("https://www.openstreetmap.org/node/42", "coffee", 150)),
                                    posts =
                                        listOf(
                                            FollowedPostItem(
                                                "p2",
                                                "pubky://bob/pub/social/v1/posts/p2",
                                                "https://www.openstreetmap.org/node/42",
                                                "note",
                                                "Quiet patio",
                                                300,
                                            ),
                                        ),
                                ),
                            "me" to
                                FollowedUserScan(
                                    user = "me",
                                    name = "Me",
                                    tags = listOf(FollowedTagItem("https://www.openstreetmap.org/node/42", "coffee", 180)),
                                    posts = emptyList(),
                                ),
                        ),
                )
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                )
            val answer = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("https://osm.org/node/42"), "me"))
            val result = answer.value
            assertEquals(listOf("coffee"), result.social.tags.map { it.label })
            val coffee = result.social.tags.single()
            assertEquals(3, coffee.count)
            assertTrue(coffee.mine)
            assertEquals(listOf("p2", "p1"), result.posts.map { it.uri.substringAfterLast('/') })
            assertEquals("Alice", result.people["alice"]?.name)
            assertTrue(result.people["alice"]?.followed == true)
        }

    @Test
    fun partialFailureKeepsAnsweringUsersAndBoundsRotateAcrossRefreshes() =
        runTest {
            val clock = TestClock()
            val reader =
                FakeReader(
                    followsList = listOf("u1", "u2", "u3"),
                    users =
                        mutableMapOf(
                            "u1" to FollowedUserScan("u1", "One", listOf(FollowedTagItem("geo:47.37,8.54", "quiet", 10)), emptyList()),
                            "u3" to FollowedUserScan("u3", "Three", listOf(FollowedTagItem("geo:47.37,8.54", "bench", 20)), emptyList()),
                        ),
                    failingUsers = mutableSetOf("u2"),
                )
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    clock = clock,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(maxFollowed = 2, staleAfter = 10.minutes),
                )
            val first = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.37,8.54"), "me"))
            assertEquals(
                listOf("quiet"),
                first.value.social.tags
                    .map { it.label },
            )
            assertEquals(listOf("u1", "u2"), reader.scanned)

            // Within staleAfter, cached scan is reused without asking homeservers again.
            index.socialOf(listOf("geo:47.37,8.54"), "me")
            assertEquals(listOf("u1", "u2"), reader.scanned)

            // After staleAfter, rotation advances to u3 and merges with previous u1.
            clock.ms += 11.minutes.inWholeMilliseconds
            val second = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.37,8.54"), "me"))
            assertEquals(listOf("u1", "u2", "u3", "u1"), reader.scanned)
            assertEquals(
                setOf("quiet", "bench"),
                second.value.social.tags
                    .map { it.label }
                    .toSet(),
            )
        }

    @Test
    fun placesInAreaIncludesGeoAndKnownPointsAndDropsOutside() =
        runTest {
            val reader =
                FakeReader(
                    followsList = listOf("alice"),
                    users =
                        mutableMapOf(
                            "alice" to
                                FollowedUserScan(
                                    user = "alice",
                                    name = "Alice",
                                    tags =
                                        listOf(
                                            FollowedTagItem("geo:47.375,8.542?q=47.375,8.542(Spot)", "view", 1),
                                            FollowedTagItem("geo:46.9,7.4", "far", 1),
                                            FollowedTagItem("https://www.openstreetmap.org/node/42", "coffee", 1),
                                        ),
                                    posts = emptyList(),
                                ),
                        ),
                )
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    offlineMode = { false },
                    knownPoint = { uri ->
                        if (uri == "https://www.openstreetmap.org/node/42") {
                            KnownPlacePoint(GeoPoint(47.372, 8.544), name = "Schober")
                        } else {
                            null
                        }
                    },
                )
            val area = GeoBox(8.5, 47.35, 8.56, 47.40)
            val answer = assertIs<SourceAnswer.Answered<List<MapPlace>>>(index.placesIn(area, "me"))
            assertEquals(
                setOf("geo:47.375,8.542?q=47.375,8.542(Spot)", "https://www.openstreetmap.org/node/42"),
                answer.value.map { it.uri }.toSet(),
            )
            assertEquals("Spot", answer.value.first { it.uri.startsWith("geo:") }.name)
            assertEquals("Schober", answer.value.first { it.uri.endsWith("/42") }.name)
        }

    @Test
    fun offlineModeSuppressesNetworkScans() =
        runTest {
            val reader =
                FakeReader(
                    followsList = listOf("alice"),
                    users =
                        mutableMapOf(
                            "alice" to
                                FollowedUserScan(
                                    user = "alice",
                                    name = "Alice",
                                    tags = listOf(FollowedTagItem("geo:47.375,8.542", "view", 1)),
                                    posts = emptyList(),
                                ),
                        ),
                )
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    offlineMode = { true },
                )
            assertIs<SourceAnswer.Unreachable>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertTrue(reader.scanned.isEmpty())
        }

    @Test
    fun callerCancelledMidScanDoesNotCancelSharedScanAndNextCallerReusesIt() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val scanStarted = CompletableDeferred<Unit>()
            val scanned = mutableListOf<String>()
            val reader =
                object : FollowedPlaceReader {
                    override suspend fun follows(): List<String> = listOf("alice")

                    override suspend fun scanUser(
                        user: String,
                        maxTags: Int,
                        tagsCursor: String?,
                        maxPosts: Int,
                        budgetMs: Int,
                    ): FollowedUserScan {
                        scanned += user
                        scanStarted.complete(Unit)
                        gate.await()
                        return FollowedUserScan(
                            user = user,
                            name = "Alice",
                            tags = listOf(FollowedTagItem("geo:47.375,8.542", "quiet", 10)),
                            posts = emptyList(),
                        )
                    }

                    override fun normalizeUri(uri: String): String = uri
                }
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    offlineMode = { false },
                )
            val caller1 = launch { index.socialOf(listOf("geo:47.375,8.542"), "me") }
            scanStarted.await()
            caller1.cancel()
            gate.complete(Unit)
            val answer = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(
                listOf("quiet"),
                answer.value.social.tags
                    .map { it.label },
            )
            assertEquals(listOf("alice"), scanned)
        }

    @Test
    fun failedScanWaitsForCooldownUnlessForcedAndKeepsOldCacheAge() =
        runTest {
            val clock = TestClock()
            val reader =
                FakeReader(
                    followsList = listOf("alice"),
                    users =
                        mutableMapOf(
                            "alice" to
                                FollowedUserScan("alice", "Alice", listOf(FollowedTagItem("geo:47.375,8.542", "quiet", 10)), emptyList()),
                        ),
                )
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    clock = clock,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(staleAfter = 10.minutes, retryCooldown = 90.seconds),
                    offlineMode = { false },
                )
            assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(1, reader.scanned.size)

            // Expire cache, then fail: two calls right after make only one scan attempt, and old data stays without extending age.
            clock.ms += 11.minutes.inWholeMilliseconds
            reader.followsFail = true
            val staleFallback = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(
                listOf("quiet"),
                staleFallback.value.social.tags
                    .map { it.label },
            )
            reader.followsFail = false
            // Within cooldown: does not re-scan yet.
            clock.ms += 30_000
            index.socialOf(listOf("geo:47.375,8.542"), "me")
            assertEquals(1, reader.scanned.size)

            // Past cooldown without force: re-scans automatically because the failed refresh did not extend readAtMs.
            clock.ms += 61_000
            index.socialOf(listOf("geo:47.375,8.542"), "me")
            assertEquals(2, reader.scanned.size)

            // Force (Try again) bypasses cooldown after another failed stale refresh.
            clock.ms += 11.minutes.inWholeMilliseconds
            reader.followsFail = true
            index.socialOf(listOf("geo:47.375,8.542"), "me")
            reader.followsFail = false
            clock.ms += 10_000
            index.socialOf(listOf("geo:47.375,8.542"), "me", force = true)
            assertEquals(3, reader.scanned.size)
        }

    @Test
    fun tagCursorContinuesAcrossRefreshesAndMergesTags() =
        runTest {
            val clock = TestClock()
            val seenCursors = mutableListOf<String?>()
            val reader =
                object : FollowedPlaceReader {
                    override suspend fun follows(): List<String> = listOf("alice")

                    override suspend fun scanUser(
                        user: String,
                        maxTags: Int,
                        tagsCursor: String?,
                        maxPosts: Int,
                        budgetMs: Int,
                    ): FollowedUserScan {
                        seenCursors += tagsCursor
                        return if (tagsCursor == null) {
                            FollowedUserScan(
                                user = user,
                                name = "Alice",
                                tags = listOf(FollowedTagItem("geo:47.375,8.542", "first", 1)),
                                posts = emptyList(),
                                tagsNextCursor = "c1",
                            )
                        } else {
                            FollowedUserScan(
                                user = user,
                                name = "Alice",
                                tags = listOf(FollowedTagItem("geo:47.375,8.542", "second", 2)),
                                posts = emptyList(),
                                tagsNextCursor = null,
                            )
                        }
                    }

                    override fun normalizeUri(uri: String): String = uri
                }
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    clock = clock,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(staleAfter = 10.minutes),
                    offlineMode = { false },
                )
            val r1 = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(
                listOf("first"),
                r1.value.social.tags
                    .map { it.label },
            )

            clock.ms += 11.minutes.inWholeMilliseconds
            val r2 = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(listOf(null, "c1"), seenCursors)
            assertEquals(
                setOf("first", "second"),
                r2.value.social.tags
                    .map { it.label }
                    .toSet(),
            )
        }

    @Test
    fun hangingPersonDoesNotBlockRestOfFollows() =
        runTest {
            val users = listOf("u0", "u1", "u2", "u3", "u4", "u5")
            val reader =
                object : FollowedPlaceReader {
                    override suspend fun follows(): List<String> = users

                    override suspend fun scanUser(
                        user: String,
                        maxTags: Int,
                        tagsCursor: String?,
                        maxPosts: Int,
                        budgetMs: Int,
                    ): FollowedUserScan {
                        if (user == "u0") awaitCancellation()
                        return FollowedUserScan(
                            user = user,
                            name = user,
                            tags = listOf(FollowedTagItem("geo:47.375,8.542", "tag-$user", 10)),
                            posts = emptyList(),
                        )
                    }

                    override fun normalizeUri(uri: String): String = uri
                }
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(parallel = 4, perUserTimeout = 4.seconds, budget = 12.seconds),
                    offlineMode = { false },
                )
            val answer = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(
                setOf("tag-u1", "tag-u2", "tag-u3", "tag-u4", "tag-u5"),
                answer.value.social.tags
                    .map { it.label }
                    .toSet(),
            )
        }

    @Test
    fun allFourInitialPeopleHangingStillReachesLaterPeopleAndAdvancesNextScan() =
        runTest {
            val users = listOf("u0", "u1", "u2", "u3", "u4", "u5")
            val hanging = setOf("u0", "u1", "u2", "u3")

            // Case 1: per-user timeout (4s) frees all 4 workers before budget (12s), so u4 and u5 answer in the first scan.
            val readerWithinBudget =
                object : FollowedPlaceReader {
                    override suspend fun follows(): List<String> = users

                    override suspend fun scanUser(
                        user: String,
                        maxTags: Int,
                        tagsCursor: String?,
                        maxPosts: Int,
                        budgetMs: Int,
                    ): FollowedUserScan {
                        if (user in hanging) awaitCancellation()
                        return FollowedUserScan(
                            user = user,
                            name = user,
                            tags = listOf(FollowedTagItem("geo:47.375,8.542", "tag-$user", 10)),
                            posts = emptyList(),
                        )
                    }

                    override fun normalizeUri(uri: String): String = uri
                }
            val index1 =
                FollowedPlaceIndex(
                    reader = { readerWithinBudget },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(parallel = 4, perUserTimeout = 4.seconds, budget = 12.seconds),
                    offlineMode = { false },
                )
            val firstAnswer = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index1.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(
                setOf("tag-u4", "tag-u5"),
                firstAnswer.value.social.tags
                    .map { it.label }
                    .toSet(),
            )

            // Case 2: even when budget expires before any of the 4 hanging workers finishes, the next scan starts after them.
            val scannedOrder = mutableListOf<String>()
            val readerShortBudget =
                object : FollowedPlaceReader {
                    override suspend fun follows(): List<String> = users

                    override suspend fun scanUser(
                        user: String,
                        maxTags: Int,
                        tagsCursor: String?,
                        maxPosts: Int,
                        budgetMs: Int,
                    ): FollowedUserScan {
                        scannedOrder += user
                        if (user in hanging) awaitCancellation()
                        return FollowedUserScan(
                            user = user,
                            name = user,
                            tags = listOf(FollowedTagItem("geo:47.375,8.542", "tag-$user", 10)),
                            posts = emptyList(),
                        )
                    }

                    override fun normalizeUri(uri: String): String = uri
                }
            val index2 =
                FollowedPlaceIndex(
                    reader = { readerShortBudget },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(parallel = 4, perUserTimeout = 4.seconds, budget = 2.seconds),
                    offlineMode = { false },
                )
            assertIs<SourceAnswer.Unreachable>(index2.socialOf(listOf("geo:47.375,8.542"), "me"))
            val nextAnswer =
                assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(
                    index2.socialOf(listOf("geo:47.375,8.542"), "me", force = true),
                )
            assertEquals(
                setOf("tag-u4", "tag-u5"),
                nextAnswer.value.social.tags
                    .map { it.label }
                    .toSet(),
            )
            // The forced second scan begins with u4 and u5 instead of restarting on u0..u3.
            assertEquals(listOf("u4", "u5"), scannedOrder.drop(4).take(2))
        }

    @Test
    fun fullTagScanAndPostRangeDropDeletedItems() =
        runTest {
            val clock = TestClock()
            var phase = 1
            val reader =
                object : FollowedPlaceReader {
                    override suspend fun follows(): List<String> = listOf("alice")

                    override suspend fun scanUser(
                        user: String,
                        maxTags: Int,
                        tagsCursor: String?,
                        maxPosts: Int,
                        budgetMs: Int,
                    ): FollowedUserScan =
                        when (phase) {
                            1 -> {
                                FollowedUserScan(
                                    user = user,
                                    name = "Alice",
                                    tags =
                                        listOf(
                                            FollowedTagItem("geo:47.375,8.542", "deleted-tag", 1),
                                            FollowedTagItem("geo:47.375,8.542", "kept-tag", 2),
                                        ),
                                    posts =
                                        listOf(
                                            FollowedPostItem("p3", "p3", "geo:47.375,8.542", "note", "deleted inside range", 300),
                                            FollowedPostItem("p2", "p2", "geo:47.375,8.542", "note", "still here", 200),
                                            FollowedPostItem("p0", "p0", "geo:47.375,8.542", "note", "older before range", 50),
                                        ),
                                    tagsNextCursor = null,
                                )
                            }

                            else -> {
                                FollowedUserScan(
                                    user = user,
                                    name = "Alice",
                                    tags = listOf(FollowedTagItem("geo:47.375,8.542", "kept-tag", 2)),
                                    posts = listOf(FollowedPostItem("p2", "p2", "geo:47.375,8.542", "note", "still here", 200)),
                                    tagsNextCursor = null,
                                    tagsComplete = true,
                                    postsRangeComplete = true,
                                    postsFolderEnded = false,
                                    postsOldestMs = 200L,
                                )
                            }
                        }

                    override fun normalizeUri(uri: String): String = uri
                }
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    clock = clock,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(staleAfter = 10.minutes),
                    offlineMode = { false },
                )
            val r1 = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(
                setOf("deleted-tag", "kept-tag"),
                r1.value.social.tags
                    .map { it.label }
                    .toSet(),
            )
            assertEquals(listOf("p3", "p2", "p0"), r1.value.posts.map { it.uri })

            phase = 2
            clock.ms += 11.minutes.inWholeMilliseconds
            val r2 = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(
                listOf("kept-tag"),
                r2.value.social.tags
                    .map { it.label },
            )
            // p3 fell in [200..inf) and was deleted; p0 (< 200) fell outside the range read and stays.
            assertEquals(listOf("p2", "p0"), r2.value.posts.map { it.uri })
        }

    @Test
    fun cutoffReadNeverDropsItemsAndOrdinaryPostsKeepOlderPlacePosts() =
        runTest {
            val clock = TestClock()
            var phase = 1
            val reader =
                object : FollowedPlaceReader {
                    override suspend fun follows(): List<String> = listOf("alice")

                    override suspend fun scanUser(
                        user: String,
                        maxTags: Int,
                        tagsCursor: String?,
                        maxPosts: Int,
                        budgetMs: Int,
                    ): FollowedUserScan =
                        when (phase) {
                            // Phase 1: full initial state (2 tags, p2 at 200 and p0 at 50).
                            1 -> {
                                FollowedUserScan(
                                    user = user,
                                    name = "Alice",
                                    tags =
                                        listOf(
                                            FollowedTagItem("geo:47.375,8.542", "tag-1", 1),
                                            FollowedTagItem("geo:47.375,8.542", "tag-2", 2),
                                        ),
                                    posts =
                                        listOf(
                                            FollowedPostItem("p2", "p2", "geo:47.375,8.542", "note", "newer place post", 200),
                                            FollowedPostItem("p0", "p0", "geo:47.375,8.542", "note", "older place post", 50),
                                        ),
                                    tagsComplete = true,
                                    postsRangeComplete = true,
                                    postsFolderEnded = true,
                                )
                            }

                            // Phase 2: cut-off read (tagsComplete = false, postsRangeComplete = false) -> additive only, nothing dropped.
                            2 -> {
                                FollowedUserScan(
                                    user = user,
                                    name = "Alice",
                                    tags = listOf(FollowedTagItem("geo:47.375,8.542", "tag-3", 3)),
                                    posts = listOf(FollowedPostItem("p3", "p3", "geo:47.375,8.542", "note", "brand new", 300)),
                                    tagsNextCursor = null,
                                    tagsComplete = false,
                                    postsRangeComplete = false,
                                    postsFolderEnded = false,
                                )
                            }

                            // Phase 3: newest 30 folders are all non-place posts down to oldestMs = 150, folder did NOT end ->
                            // p3 (300) and p2 (200) inside [150..inf) are replaced (dropped), while older p0 (50 < 150) stays!
                            3 -> {
                                FollowedUserScan(
                                    user = user,
                                    name = "Alice",
                                    tags =
                                        listOf(
                                            FollowedTagItem("geo:47.375,8.542", "tag-1", 1),
                                            FollowedTagItem("geo:47.375,8.542", "tag-2", 2),
                                            FollowedTagItem("geo:47.375,8.542", "tag-3", 3),
                                        ),
                                    posts = emptyList(),
                                    tagsComplete = true,
                                    postsRangeComplete = true,
                                    postsFolderEnded = false,
                                    postsOldestMs = 150L,
                                )
                            }

                            // Phase 4: folder ended with 0 posts -> even older p0 is removed.
                            else -> {
                                FollowedUserScan(
                                    user = user,
                                    name = "Alice",
                                    tags = emptyList(),
                                    posts = emptyList(),
                                    tagsComplete = true,
                                    postsRangeComplete = true,
                                    postsFolderEnded = true,
                                    postsOldestMs = null,
                                )
                            }
                        }

                    override fun normalizeUri(uri: String): String = uri
                }
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    clock = clock,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(staleAfter = 10.minutes),
                    offlineMode = { false },
                )
            index.socialOf(listOf("geo:47.375,8.542"), "me")

            phase = 2
            clock.ms += 11.minutes.inWholeMilliseconds
            val afterCutoff = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(
                setOf("tag-1", "tag-2", "tag-3"),
                afterCutoff.value.social.tags
                    .map { it.label }
                    .toSet(),
            )
            assertEquals(listOf("p3", "p2", "p0"), afterCutoff.value.posts.map { it.uri })

            phase = 3
            clock.ms += 11.minutes.inWholeMilliseconds
            val afterOrdinary = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertEquals(listOf("p0"), afterOrdinary.value.posts.map { it.uri })

            phase = 4
            clock.ms += 11.minutes.inWholeMilliseconds
            val afterEnded = assertIs<SourceAnswer.Answered<FollowedPlaceSocial>>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertTrue(
                afterEnded.value.social.tags
                    .isEmpty(),
            )
            assertTrue(afterEnded.value.posts.isEmpty())
        }

    @Test
    fun confirmationsOfAggregatesPostTagsFromFollowedUsers() =
        runTest {
            val condUri = "pubky://w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y/pub/maps/v1/posts/0034GTJ9NFM00"
            val reader =
                FakeReader(
                    followsList = listOf("alice", "bob"),
                    users =
                        mutableMapOf(
                            "alice" to
                                FollowedUserScan(
                                    user = "alice",
                                    name = "Alice",
                                    tags = emptyList(),
                                    posts = emptyList(),
                                    postTags = listOf(FollowedTagItem(condUri, "still-there", 1_000L)),
                                ),
                            "bob" to
                                FollowedUserScan(
                                    user = "bob",
                                    name = "Bob",
                                    tags = emptyList(),
                                    posts = emptyList(),
                                    postTags = listOf(FollowedTagItem(condUri, "gone", 2_000L)),
                                ),
                        ),
                )
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    io = StandardTestDispatcher(testScheduler),
                    offlineMode = { false },
                )
            val answer = assertIs<SourceAnswer.Answered<FollowedConfirmations>>(index.confirmationsOf(setOf(condUri), "me"))
            val viewTags = answer.value.byPost[condUri].orEmpty()
            assertEquals(setOf("still-there", "gone"), viewTags.map { it.label }.toSet())
            assertEquals("Alice", answer.value.people["alice"]?.name)
            assertEquals("Bob", answer.value.people["bob"]?.name)
        }

    @Test
    fun confirmationsOfPreservesPostTagsAcrossPagedScans() =
        runTest {
            val condA = "pubky://w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y/pub/maps/v1/posts/0034GTJ9NFM01"
            val condB = "pubky://w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y/pub/maps/v1/posts/0034GTJ9NFM02"
            val clock = TestClock()
            var page = 1
            val reader =
                object : FollowedPlaceReader {
                    override suspend fun follows() = listOf("alice")

                    override suspend fun scanUser(
                        user: String,
                        maxTags: Int,
                        tagsCursor: String?,
                        maxPosts: Int,
                        budgetMs: Int,
                    ) = if (page == 1) {
                        FollowedUserScan(
                            user = user,
                            name = "Alice",
                            tags = emptyList(),
                            posts = emptyList(),
                            tagsNextCursor = "c1",
                            tagsComplete = false,
                            postTags = listOf(FollowedTagItem(condA, "still-there", 1_000L)),
                        )
                    } else {
                        FollowedUserScan(
                            user = user,
                            name = "Alice",
                            tags = emptyList(),
                            posts = emptyList(),
                            tagsNextCursor = "c2",
                            tagsComplete = false,
                            postTags = listOf(FollowedTagItem(condB, "gone", 2_000L)),
                        )
                    }

                    override fun normalizeUri(uri: String) = uri
                }
            val index =
                FollowedPlaceIndex(
                    reader = { reader },
                    scope = backgroundScope,
                    clock = clock,
                    io = StandardTestDispatcher(testScheduler),
                    limits = FollowedScanLimits(staleAfter = 10.minutes),
                    offlineMode = { false },
                )
            index.confirmationsOf(setOf(condA), "me")
            page = 2
            clock.ms += 11.minutes.inWholeMilliseconds
            val merged = assertIs<SourceAnswer.Answered<FollowedConfirmations>>(index.confirmationsOf(setOf(condA, condB), "me"))
            assertEquals(
                "still-there",
                merged.value.byPost[condA]
                    ?.singleOrNull()
                    ?.label,
            )
            assertEquals(
                "gone",
                merged.value.byPost[condB]
                    ?.singleOrNull()
                    ?.label,
            )
        }
}
