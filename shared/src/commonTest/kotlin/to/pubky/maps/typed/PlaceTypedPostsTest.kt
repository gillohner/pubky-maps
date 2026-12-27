package to.pubky.maps.typed

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.place.FollowedConfirmations
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.ViewTag
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.TypedKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaceTypedPostsTest {
    private val nexus = FakeTypedNexus()
    private val reader = FakeTypedPostReader()
    private var enabled = true

    private fun TestScope.place() = PlaceTypedPosts(nexus, reader = { reader }, enabled = { enabled }, scope = backgroundScope)

    @Test
    fun nexusPostsAreReadFromTheirAuthorsHomeserversNeverFromNexus() =
        runTest {
            val known = post(ME, "A")
            val theirs = post(FRIEND, "B", TypedContent.Condition("amenity=bench", ConditionIs.Broken, null, 99_000))
            val gone = post(OTHER, "C")
            nexus.posts[NODE] = listOf(listed(known), listed(theirs), listed(gone))
            nexus.counts[NODE] = mapOf(TypedKind.Paid to 4, TypedKind.Condition to 1)
            reader.versions[listed(theirs).versionUri] = theirs
            val place = place()

            place.open(listOf(NODE), known = setOf(known.uri))
            runCurrent()

            val state = place.state.value!!
            assertEquals(listOf(theirs), state.posts, "the known one is not read again, the gone one left out")
            assertEquals(mapOf(TypedKind.Paid to 4, TypedKind.Condition to 1), state.counts)
            assertTrue(reader.calls.none { it.contains(known.uri) })
        }

    @Test
    fun aVersionWhoseAddressIsAnotherPostsIsLeftOut() =
        runTest {
            val theirs = post(FRIEND, "B")
            nexus.posts[NODE] = listOf(listed(theirs))
            reader.versions[listed(theirs).versionUri] = post(FRIEND, "other")
            val place = place()

            place.open(listOf(NODE), known = emptySet())
            runCurrent()

            assertEquals(emptyList(), place.state.value!!.posts)
        }

    @Test
    fun aPostAboutAnotherPlaceIsLeftOutWhateverNexusSays() =
        runTest {
            val elsewhere = post(FRIEND, "B", parent = "https://www.openstreetmap.org/node/99")
            nexus.posts[NODE] = listOf(listed(elsewhere))
            reader.versions[listed(elsewhere).versionUri] = elsewhere
            val place = place()

            place.open(listOf(NODE), known = emptySet())
            runCurrent()

            assertEquals(emptyList(), place.state.value!!.posts)
        }

    @Test
    fun linksAreAskedAsTheCoreSpellsThemEachOnce() =
        runTest {
            val place = place()

            place.open(listOf("http://osm.org/node/1", NODE), known = emptySet())
            runCurrent()

            assertEquals(listOf("posts($NODE)", "counts($NODE)"), nexus.asked.sorted().reversed())
        }

    @Test
    fun theSameLinksAreNotAskedAgain() =
        runTest {
            val place = place()
            place.open(listOf(NODE), known = emptySet())
            runCurrent()

            place.open(listOf(NODE), known = emptySet())
            runCurrent()

            assertEquals(2, nexus.asked.size)
        }

    @Test
    fun switchedOffNothingIsAsked() =
        runTest {
            enabled = false
            val place = place()

            place.open(listOf(NODE), known = emptySet())
            runCurrent()

            assertNull(place.state.value)
            assertEquals(emptyList(), nexus.asked)
        }

    @Test
    fun noServerAnsweringIsSaid() =
        runTest {
            nexus.down = true
            val place = place()

            place.open(listOf(NODE), known = emptySet())
            runCurrent()

            assertTrue(place.state.value!!.unreachable)
        }

    @Test
    fun nexusOnlyAddsPostsAndNeverHidesOne() {
        val index = listOf(post(ME, "A", at = 2_000))
        val nexusOnly = post(FRIEND, "B", at = 3_000)
        val merged = mergeTypedPosts(index, own = emptyList(), nexus = listOf(nexusOnly, index[0].copy(parent = "changed")))
        assertEquals(listOf(nexusOnly, index[0]), merged, "by address; the index's copy wins")
        assertEquals(listOf(nexusOnly), mergeTypedPosts(index, emptyList(), listOf(nexusOnly), deleted = setOf(index[0].uri)))
    }

    @Test
    fun theForkNexusAnswersAreReadAsTheApiSays() {
        val json =
            """
            [{"id":"0034GTJ9NFM00","author":"$FRIEND","namespace":"maps","kind":"payment",
              "uri":"pubky://$FRIEND/pub/maps/v1/posts/0034GTJ9NFM00","edit_id":"0034GTJ9NFM00",
              "version_uri":"pubky://$FRIEND/pub/maps/v1/posts/0034GTJ9NFM00/0034GTJ9NFM00.json",
              "parent":"$NODE","embed":null,"indexed_at":1796385600000},
             {"id":"X","author":"$FRIEND","namespace":"other","kind":"payment","uri":"pubky://$FRIEND/pub/other/v1/posts/X",
              "version_uri":"pubky://$FRIEND/pub/other/v1/posts/X/X.json","indexed_at":1}]
            """.trimIndent()
        val posts = parseNexusTypedPosts(json)
        assertEquals(1, posts.size)
        assertEquals(TypedKind.Paid, posts[0].kind)
        assertEquals(1796385600000, posts[0].indexedAt)
        assertEquals(
            mapOf(TypedKind.Condition to 1, TypedKind.Paid to 3),
            parseNexusTypedCounts("""{"namespace":"maps","counts":{"condition":1,"payment":3,"tip":2},"latest":{}}"""),
        )
    }

    @Test
    fun conditionConfirmationsFallBackToFollowsWhenNexusRouteIsNotKnownOrUnreachable() =
        runTest {
            val cond = post(OTHER, "0034GTJ9NFM00", TypedContent.Condition("amenity=bench", ConditionIs.Broken, null, 99_000))
            nexus.posts[NODE] = listOf(listed(cond))
            reader.versions[listed(cond).versionUri] = cond
            var directCalls = 0

            fun makePlace() =
                PlaceTypedPosts(
                    nexus,
                    reader = { reader },
                    enabled = { true },
                    scope = backgroundScope,
                    followedConfirmations = { _, uris ->
                        directCalls++
                        assertEquals(setOf(cond.uri), uris)
                        SourceAnswer.Answered(
                            FollowedConfirmations(
                                byPost = mapOf(cond.uri to listOf(ViewTag("still-there", listOf(FRIEND), 1, null))),
                                people = mapOf(FRIEND to PlacePerson(FRIEND, "Anna", avatarUrl = null, followed = true)),
                            ),
                            "homeservers",
                        )
                    },
                    peopleLoader = { ids, _ ->
                        SourceAnswer.Answered(ids.map { PlacePerson(it, "Loaded-$it", avatarUrl = null, followed = false) }, "nexus")
                    },
                )

            // 404/405 "not known" falls back to direct homeserver scan.
            nexus.postTagsNotKnown = true
            val notKnownPlace = makePlace()
            notKnownPlace.open(listOf(NODE), known = emptySet(), viewer = ME)
            runCurrent()
            assertEquals(1, directCalls)
            assertEquals(listOf(ViewTag("still-there", listOf(FRIEND), 1, null)), notKnownPlace.state.value!!.followedTags[cond.uri])
            assertEquals(
                "Anna",
                notKnownPlace.state.value!!
                    .people[FRIEND]
                    ?.name,
            )

            // Unreachable (5xx / network failure) also falls back to direct homeserver scan.
            nexus.postTagsNotKnown = false
            nexus.postTagsDown = true
            val downPlace = makePlace()
            downPlace.open(listOf(NODE), known = emptySet(), viewer = ME)
            runCurrent()
            assertEquals(2, directCalls)
            assertEquals(listOf(ViewTag("still-there", listOf(FRIEND), 1, null)), downPlace.state.value!!.followedTags[cond.uri])
        }

    @Test
    fun empty200PostTagsFromNexusDoesNotTriggerFollowedHomeserverScan() =
        runTest {
            val cond = post(OTHER, "0034GTJ9NFM00", TypedContent.Condition("amenity=bench", ConditionIs.Broken, null, 99_000))
            nexus.posts[NODE] = listOf(listed(cond))
            reader.versions[listed(cond).versionUri] = cond
            var directCalls = 0
            val place =
                PlaceTypedPosts(
                    nexus,
                    reader = { reader },
                    enabled = { true },
                    scope = backgroundScope,
                    followedConfirmations = { _, _ ->
                        directCalls++
                        SourceAnswer.Answered(FollowedConfirmations(emptyMap(), emptyMap()), "homeservers")
                    },
                )

            place.open(listOf(NODE), known = emptySet(), viewer = ME)
            runCurrent()

            assertEquals(0, directCalls, "200 empty answer from Nexus means nobody confirmed yet, not missing route")
            assertEquals(emptyMap(), place.state.value!!.followedTags)
        }

    @Test
    fun addingConfirmUrisKeepsLoadedPostsAndAsksNamespacedOnce() =
        runTest {
            val nexusCond = post(OTHER, "0034GTJ9NFM00", TypedContent.Condition("amenity=bench", ConditionIs.Broken, null, 99_000))
            val newConfirmUri = "pubky://$ME/pub/maps/v1/posts/0034GTJ9NFM99"
            nexus.posts[NODE] = listOf(listed(nexusCond))
            nexus.counts[NODE] = mapOf(TypedKind.Condition to 1)
            reader.versions[listed(nexusCond).versionUri] = nexusCond
            nexus.postTags[newConfirmUri] =
                ResourceView(
                    id = "r1",
                    uri = newConfirmUri,
                    tags = listOf(ViewTag("still-there", listOf(FRIEND), 1, null)),
                    replies = 0,
                    embeds = 0,
                )
            val place = place()

            place.open(listOf(NODE), known = emptySet(), viewer = ME)
            runCurrent()
            val before = place.state.value!!
            assertEquals(listOf(nexusCond), before.posts)

            val observed = mutableListOf<NexusTypedState?>()
            val collector =
                backgroundScope.launch {
                    place.state.collect { observed += it }
                }
            runCurrent()

            place.open(listOf(NODE), known = setOf(newConfirmUri), confirmUris = setOf(newConfirmUri), viewer = ME)
            runCurrent()
            collector.cancel()

            assertTrue(observed.all { it?.posts == listOf(nexusCond) }, "posts must never leave state when confirmUris grows")
            assertEquals(1, nexus.asked.count { it == "posts($NODE)" }, "namespaced must be asked only once")
            assertEquals(listOf(ViewTag("still-there", listOf(FRIEND), 1, null)), place.state.value!!.postTags[newConfirmUri])
        }

    @Test
    fun httpTypedNexusPostTagsDistinguishesNotKnownEmpty200AndUnreachable() =
        runTest {
            val condUri = "pubky://$FRIEND/pub/maps/v1/posts/0034GTJ9NFM00"
            val missingRoute =
                HttpClient(MockEngine) {
                    engine { addHandler { respond("not found", HttpStatusCode.NotFound) } }
                }
            val missing = HttpTypedNexus(missingRoute) { listOf("https://nexus.example") }
            assertEquals(PostTagsAnswer.NotKnown, missing.postTags(listOf(condUri), ME))

            val methodNotAllowed =
                HttpClient(MockEngine) {
                    engine { addHandler { respond("method not allowed", HttpStatusCode.MethodNotAllowed) } }
                }
            assertEquals(
                PostTagsAnswer.NotKnown,
                HttpTypedNexus(methodNotAllowed) { listOf("https://nexus.example") }.postTags(listOf(condUri), ME),
            )

            val serverError =
                HttpClient(MockEngine) {
                    engine { addHandler { respond("boom", HttpStatusCode.InternalServerError) } }
                }
            assertEquals(
                PostTagsAnswer.Unreachable,
                HttpTypedNexus(serverError) { listOf("https://nexus.example") }.postTags(listOf(condUri), ME),
            )

            // 404 on first server falls back to second server that answers 200 [].
            val fallbackClient =
                HttpClient(MockEngine) {
                    engine {
                        addHandler { request ->
                            if (request.url.host == "old.example") {
                                respond("not found", HttpStatusCode.NotFound)
                            } else {
                                respond("[]", HttpStatusCode.OK)
                            }
                        }
                    }
                }
            val fallbackResult =
                HttpTypedNexus(
                    fallbackClient,
                ) { listOf("https://old.example", "https://new.example") }.postTags(listOf(condUri), ME)
            assertEquals(PostTagsAnswer.Answered(emptyList()), fallbackResult)

            val validJson =
                """
                [{"details":{"id":"r1","uri":"$condUri","author":"$FRIEND","indexed_at":1,"kind":"post","content":"{}"},
                  "counts":{"tags":1,"unique_tags":1,"replies":0,"reposts":0},
                  "tags":[{"label":"still-there","taggers":["$FRIEND"],"taggers_count":2,"relationship":{"tagged":false}}]}]
                """.trimIndent()
            val okClient =
                HttpClient(MockEngine) {
                    engine { addHandler { respond(validJson, HttpStatusCode.OK) } }
                }
            val ok = HttpTypedNexus(okClient) { listOf("https://nexus.example") }
            val parsed = ok.postTags(listOf(condUri), ME) as PostTagsAnswer.Answered
            assertEquals(
                2,
                parsed.views
                    .single()
                    .tags
                    .single()
                    .count,
            )
            assertEquals(
                "still-there",
                parsed.views
                    .single()
                    .tags
                    .single()
                    .label,
            )
        }
}
