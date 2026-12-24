package to.pubky.maps.place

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
            maxPosts: Int,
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
            val index = FollowedPlaceIndex(reader = { reader }, io = StandardTestDispatcher(testScheduler))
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
            val index = FollowedPlaceIndex(reader = { reader }, io = StandardTestDispatcher(testScheduler))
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
                    io = StandardTestDispatcher(testScheduler),
                    offlineMode = { true },
                )
            assertIs<SourceAnswer.Unreachable>(index.socialOf(listOf("geo:47.375,8.542"), "me"))
            assertTrue(reader.scanned.isEmpty())
        }
}
