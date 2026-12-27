package to.pubky.maps.account

import kotlinx.coroutines.test.runTest
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccountLoaderTest {
    private val core = FakePubkyCore()

    private fun tag(
        name: String,
        place: String,
        label: String,
        createdAt: Long,
    ) {
        core.files["/pub/social/v1/tags/$name.json"] =
            """{"uri":"$place","label":"$label","created_at":$createdAt,"x-extra":1}""".encodeToByteArray()
    }

    @Test
    fun theProfileNameComesFromTheSpecsPathOrTheOlderOne() =
        runTest {
            core.files["pubky://$USER/pub/pubky.app/profile.json"] = """{"name":"  Old Ada "}""".encodeToByteArray()
            assertEquals("Old Ada", AccountLoader(core) { 0 }.load(USER).name)

            core.files["pubky://$USER/pub/social/v1/profile.json"] = """{"name":"Ada","links":[]}""".encodeToByteArray()
            assertEquals("Ada", AccountLoader(core) { 0 }.load(USER).name)
        }

    @Test
    fun noProfileOrAnEmptyNameIsNoName() =
        runTest {
            assertNull(AccountLoader(core) { 0 }.load(USER).name)
            core.files["pubky://$USER/pub/social/v1/profile.json"] = """{"name":" "}""".encodeToByteArray()
            assertNull(AccountLoader(core) { 0 }.load(USER).name)
        }

    @Test
    fun everyPageOfTagsIsReadNewestFirstAndBrokenFilesAreSkipped() =
        runTest {
            tag("a", "https://www.openstreetmap.org/node/1", "coffee", 30)
            tag("b", "geo:47.1,8.5", "bench", 10)
            tag("c", "https://www.openstreetmap.org/way/2", "quiet", 20)
            core.files["/pub/social/v1/tags/d.json"] = "not json".encodeToByteArray()
            // Listed but gone by the time it is read.
            core.tagPaths = listOf("a", "b", "c", "d", "e").map { "/pub/social/v1/tags/$it.json" }

            val loaded = AccountLoader(core) { 77 }.load(USER)

            assertEquals(listOf("coffee", "quiet", "bench"), loaded.tags.map { it.label })
            assertEquals("geo:47.1,8.5", loaded.tags.last().place)
            assertEquals(77, loaded.refreshedAt)
        }

    @Test
    fun tagsOtherAppsPutOnTheirOwnObjectsAreNotTheUsersPlaceTags() =
        runTest {
            tag("a", "https://www.openstreetmap.org/node/1", "coffee", 30)
            tag("b", "pubky://$USER/pub/pubky.app/posts/0034A0000001", "funny", 20)
            tag("c", "pubky://$USER/pub/pubky.app/profile.json", "friend", 10)
            tag("d", "geo:47.1,8.5", "bench", 5)
            core.tagPaths = listOf("a", "b", "c", "d").map { "/pub/social/v1/tags/$it.json" }

            assertEquals(listOf("coffee", "bench"), AccountLoader(core) { 0 }.load(USER).tags.map { it.label })
        }

    private fun path(name: String) = "/pub/social/v1/tags/$name.json"

    @Test
    fun aRefreshReadsOnlyTheTagFilesTheLastOneDidNotKnow() =
        runTest {
            tag("a", "https://www.openstreetmap.org/node/1", "coffee", 30)
            tag("b", "pubky://$USER/pub/pubky.app/posts/0034A0000001", "funny", 20)
            core.files[path("c")] = "not json".encodeToByteArray()
            tag("d", "geo:47.1,8.5", "bench", 5)
            core.tagPaths = listOf("a", "b", "c", "d").map(::path)
            val first = AccountLoader(core) { 0 }.load(USER)
            assertEquals(listOf("coffee", "bench"), first.tags.map { it.label })
            assertEquals(mapOf(path("b") to "pubky://$USER/pub/pubky.app/posts/0034A0000001"), first.otherTags)

            // A new tag, and one place tag deleted; the file with no tag is read again (a later version
            // may read it).
            tag("e", "geo:1,2", "view", 40)
            core.tagPaths = listOf("a", "b", "c", "e").map(::path)
            core.gets.clear()
            val second = AccountLoader(core) { 0 }.load(USER, known = first)

            assertEquals(listOf(path("c"), path("e")), core.gets.sorted())
            assertEquals(listOf("view", "coffee"), second.tags.map { it.label })
            assertEquals(first.otherTags, second.otherTags)

            // An other app's tag deleted.
            core.tagPaths = listOf("a", "e").map(::path)
            assertEquals(emptyMap(), AccountLoader(core) { 0 }.load(USER, known = second).otherTags)
        }

    @Test
    fun theTagFilesBeyondOneRefreshsReadsAreReadByTheNextRefresh() =
        runTest {
            // A heavy pubky.app user: more tags on posts than one refresh reads, a place tag listed last.
            val others = List(MAX_TAG_READS + 10) { "p$it" }
            others.forEach { tag(it, "pubky://$USER/pub/pubky.app/posts/$it", "funny", 1) }
            tag("zz", "https://www.openstreetmap.org/node/1", "coffee", 30)
            core.tagPaths = (others + "zz").map(::path)
            core.listPageSize = 100

            val first = AccountLoader(core) { 100 }.load(USER, known = CachedAccount(USER, null, 50, emptyList(), emptyList()))
            assertEquals(MAX_TAG_READS, core.gets.size)
            assertEquals(emptyList(), first.tags)
            assertEquals(MAX_TAG_READS, first.otherTags.size)
            // A tag written since the last refresh may be among the files left: its write still shows.
            assertEquals(50, first.refreshedAt)

            core.gets.clear()
            val second = AccountLoader(core) { 200 }.load(USER, known = first)
            assertEquals(11, core.gets.size)
            assertEquals(listOf("coffee"), second.tags.map { it.label })
            assertEquals(others.size, second.otherTags.size)
            assertEquals(200, second.refreshedAt)

            core.gets.clear()
            assertEquals(second.copy(refreshedAt = 300), AccountLoader(core) { 300 }.load(USER, known = second))
            assertEquals(emptyList(), core.gets)
        }

    @Test
    fun aKnownFileWhoseTargetTheRuleNowJudgesOtherwiseIsReadAgain() =
        runTest {
            tag("a", "geo:47.1,8.5", "bench", 5)
            tag("b", "pubky://$USER/pub/pubky.app/posts/0034A0000001", "funny", 20)
            core.tagPaths = listOf("a", "b").map(::path)
            // What an earlier version kept: a rule that took the post and left out geo: links.
            val known =
                CachedAccount(
                    USER,
                    null,
                    null,
                    tags = listOf(CachedTag(path("b"), "pubky://$USER/pub/pubky.app/posts/0034A0000001", "funny", 20)),
                    bookmarks = emptyList(),
                    otherTags = mapOf(path("a") to "geo:47.1,8.5"),
                )

            val loaded = AccountLoader(core) { 0 }.load(USER, known = known)

            assertEquals(listOf(path("a"), path("b")), core.gets.sorted())
            assertEquals(listOf("bench"), loaded.tags.map { it.label })
            assertEquals(mapOf(path("b") to "pubky://$USER/pub/pubky.app/posts/0034A0000001"), loaded.otherTags)
        }

    @Test
    fun anotherAccountsTagFilesAreReadAgain() =
        runTest {
            tag("a", "geo:47.1,8.5", "bench", 5)
            core.tagPaths = listOf(path("a"))
            val other = AccountLoader(core) { 0 }.load(OTHER_USER)
            core.gets.clear()

            assertEquals(listOf("bench"), AccountLoader(core) { 0 }.load(USER, known = other).tags.map { it.label })
            assertEquals(listOf(path("a")), core.gets)
        }

    @Test
    fun savedPlacesAreListedInPlaceOrder() =
        runTest {
            core.bookmarks =
                listOf(SavedPlace("geo:1,2", "/priv/social/v1/bookmarks/b.json"), SavedPlace("geo:0,1", "/priv/social/v1/bookmarks/a.json"))

            assertEquals(listOf("geo:0,1", "geo:1,2"), AccountLoader(core) { 0 }.load(USER).bookmarks.map { it.place })
        }

    @Test
    fun anEmptyPageOfSavedPlacesWithACursorIsNotTheEnd() =
        runTest {
            // The core's page after 20 listing pages of other apps' bookmarks: no place, more to come.
            core.bookmarkPages =
                listOf(
                    listOf(SavedPlace("geo:0,1", "/priv/social/v1/bookmarks/a.json")),
                    emptyList(),
                    listOf(SavedPlace("geo:1,2", "/priv/social/v1/bookmarks/~b.json")),
                )

            assertEquals(listOf("geo:0,1", "geo:1,2"), AccountLoader(core) { 0 }.load(USER).bookmarks.map { it.place })
        }

    @Test
    fun aListingWhoseCursorNeverEndsStopsAfterTheLastAllowedRead() =
        runTest {
            core.bookmarkPages = List(MAX_PAGE_READS + 50) { emptyList() }

            assertEquals(emptyList(), AccountLoader(core) { 0 }.load(USER).bookmarks)
            assertEquals(MAX_PAGE_READS, core.bookmarkReads)
        }

    @Test
    fun theShortIdShowsTheStartAndTheEndOfTheKeyWithoutAPrefix() {
        assertEquals("8pin…5ewo", shortPubkyId(USER))
    }

    @Test
    fun aKeyWithTheOldPubkyPrefixShowsWithoutIt() {
        assertEquals("8pin…5ewo", shortPubkyId("pubky$USER"))
    }

    @Test
    fun aShortTextShowsWhole() {
        assertEquals("abcdef", shortPubkyId("abcdef"))
    }

    @Test
    fun profileImageResolvesPubkyFileBlobAndClearsWhenRemoved() =
        runTest {
            val store = MemoryAvatarStore()
            val fileUri = "pubky://$USER/pub/pubky.app/files/avatar1"
            val blobUri = "pubky://$USER/pub/pubky.app/blobs/blob1"
            val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
            core.files["pubky://$USER/pub/social/v1/profile.json"] =
                """{"name":"Ada","image":"$fileUri"}""".encodeToByteArray()
            core.files[fileUri] = """{"src":"$blobUri","content_type":"image/png","size":${png.size}}""".encodeToByteArray()
            core.files[blobUri] = png

            val loaded = AccountLoader(core, store, now = { 0 }).loadProfiled(USER)
            assertEquals("mem://$USER", loaded.avatarUrl)
            assertEquals(png.toList(), store.stored[USER]?.toList())

            // Non-image payload is refused and clears previously stored avatar.
            core.files[blobUri] = "not-an-image".encodeToByteArray()
            val invalid = AccountLoader(core, store, now = { 0 }).loadProfiled(USER)
            assertNull(invalid.avatarUrl)
            assertNull(store.stored[USER])
        }

    @Test
    fun httpsProfileImageIsKeptDirectly() =
        runTest {
            val store = MemoryAvatarStore()
            store.write(USER, byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            core.files["pubky://$USER/pub/social/v1/profile.json"] =
                """{"name":"Ada","image":"https://example.invalid/ada.png"}""".encodeToByteArray()

            val loaded = AccountLoader(core, store, now = { 0 }).loadProfiled(USER)
            assertEquals("https://example.invalid/ada.png", loaded.avatarUrl)
            assertNull(store.stored[USER])
        }

    @Test
    fun webpAvatarIsAcceptedOversizedRefusedAndNetworkErrorPreservesCached() =
        runTest {
            val store = MemoryAvatarStore()
            val blobUri = "pubky://$USER/pub/pubky.app/blobs/webp1"
            val webp =
                byteArrayOf(
                    0x52,
                    0x49,
                    0x46,
                    0x46,
                    0x10,
                    0x00,
                    0x00,
                    0x00,
                    0x57,
                    0x45,
                    0x42,
                    0x50,
                    0x56,
                    0x50,
                    0x38,
                    0x20,
                )
            core.files["pubky://$USER/pub/social/v1/profile.json"] =
                """{"name":"Ada","image":"$blobUri"}""".encodeToByteArray()
            core.files[blobUri] = webp

            val valid = AccountLoader(core, store, now = { 0 }).loadProfiled(USER)
            assertEquals("mem://$USER", valid.avatarUrl)
            assertEquals(webp.toList(), store.stored[USER]?.toList())

            // Network error fetching the avatar returns null without deleting the stored copy.
            val netFailCore =
                object : PubkyCore by core {
                    override suspend fun publicGetBounded(
                        uri: String,
                        maxBytes: Int,
                    ): ByteArray = if (uri == blobUri) throw CoreFailure.Network("offline") else core.publicGetBounded(uri, maxBytes)
                }
            val netError = AccountLoader(netFailCore, store, now = { 0 }).loadProfiled(USER)
            assertNull(netError.avatarUrl)
            assertEquals(webp.toList(), store.stored[USER]?.toList())

            // Oversized avatar payload is refused and clears the stored copy.
            core.files[blobUri] = ByteArray(MAX_AVATAR_BYTES + 1)
            val oversized = AccountLoader(core, store, now = { 0 }).loadProfiled(USER)
            assertNull(oversized.avatarUrl)
            assertNull(store.stored[USER])
        }

    @Test
    fun nonPrimitiveFieldsInProfileDoNotBreakTagsAndBookmarksRefresh() =
        runTest {
            val store = MemoryAvatarStore()
            tag("a", "https://www.openstreetmap.org/node/1", "coffee", 30)
            core.tagPaths = listOf(path("a"))
            core.bookmarks = listOf(SavedPlace("geo:1,2", "/priv/social/v1/bookmarks/a.json"))
            core.files["pubky://$USER/pub/social/v1/profile.json"] =
                """{"name":{"first":"Ada"},"image":["https://example.invalid/a.png"]}""".encodeToByteArray()

            val loaded = AccountLoader(core, store, now = { 0 }).loadProfiled(USER)

            assertNull(loaded.account.name)
            assertNull(loaded.avatarUrl)
            assertEquals(listOf("coffee"), loaded.account.tags.map { it.label })
            assertEquals(listOf("geo:1,2"), loaded.account.bookmarks.map { it.place })
        }

    @Test
    fun wrongTypedFieldsInAvatarFileMetadataAreInvalidOrMissing() =
        runTest {
            val store = MemoryAvatarStore()
            val fileUri = "pubky://$USER/pub/pubky.app/files/avatar1"
            val blobUri = "pubky://$USER/pub/pubky.app/blobs/blob1"
            val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
            tag("a", "https://www.openstreetmap.org/node/1", "coffee", 30)
            core.tagPaths = listOf(path("a"))
            core.files["pubky://$USER/pub/social/v1/profile.json"] =
                """{"name":"Ada","image":"$fileUri"}""".encodeToByteArray()
            core.files[blobUri] = png

            val badFiles =
                listOf(
                    """{"src":"$blobUri","content_type":"image/png","size":{"bytes":11}}""",
                    """{"src":"$blobUri","content_type":"image/png","size":"11"}""",
                    """{"src":"$blobUri","content_type":["image/png"],"size":11}""",
                    """{"src":{"uri":"$blobUri"},"content_type":"image/png","size":11}""",
                    """{"src":"$blobUri","content_type":123,"size":11}""",
                    """{"src":["$blobUri"],"content_type":"image/png","size":[11]}""",
                )
            for (badFile in badFiles) {
                store.write(USER, png)
                core.files[fileUri] = badFile.encodeToByteArray()
                val loaded = AccountLoader(core, store, now = { 0 }).loadProfiled(USER)
                assertEquals("Ada", loaded.account.name)
                assertNull(loaded.avatarUrl, "expected invalid avatar for $badFile")
                assertNull(store.stored[USER], "expected stored avatar cleared for $badFile")
                assertEquals(listOf("coffee"), loaded.account.tags.map { it.label })
            }
        }

    @Test
    fun oversizedOrRejectedProfileAndTagFilesAreSkippedWithoutFailingTheRefresh() =
        runTest {
            core.files["pubky://$USER/pub/pubky.app/profile.json"] = """{"name":"Fallback Ada"}""".encodeToByteArray()
            tag("good", "https://www.openstreetmap.org/node/1", "coffee", 30)
            core.tagPaths = listOf(path("good"), path("oversized"))
            val guarded =
                object : PubkyCore by core {
                    override suspend fun publicGet(uri: String): ByteArray {
                        if (uri.endsWith("/pub/social/v1/profile.json")) throw CoreFailure.Other("too large")
                        return core.publicGet(uri)
                    }

                    override suspend fun get(path: String): ByteArray {
                        if (path == path("oversized")) throw CoreFailure.Other("too large")
                        return core.get(path)
                    }
                }

            val loaded = AccountLoader(guarded) { 0 }.load(USER)

            assertEquals("Fallback Ada", loaded.name)
            assertEquals(listOf("coffee"), loaded.tags.map { it.label })
        }

    @Test
    fun bookmarksKeepKnownTimestampsAndStampNewlySyncedOnes() =
        runTest {
            val firstPath = "/priv/social/v1/bookmarks/first.json"
            val secondPath = "/priv/social/v1/bookmarks/second.json"
            core.bookmarks = listOf(SavedPlace("geo:1,2", firstPath))

            // Initial load without prior cache or with null refreshedAt leaves existing bookmarks unstamped (0L).
            val initial = AccountLoader(core) { 1_000L }.load(USER, known = null)
            assertEquals(0L, initial.bookmarks.single().savedAt)

            val begunCache = CachedAccount(USER, name = null, refreshedAt = null, tags = emptyList(), bookmarks = emptyList())
            val firstSignIn = AccountLoader(core) { 1_000L }.load(USER, known = begunCache)
            assertEquals(0L, firstSignIn.bookmarks.single().savedAt)

            // Preserves locally stamped timestamp and stamps newly discovered bookmark on later refresh.
            val known = firstSignIn.copy(refreshedAt = 1_000L, bookmarks = listOf(CachedBookmark(firstPath, "geo:1,2", savedAt = 500L)))
            core.bookmarks = listOf(SavedPlace("geo:1,2", firstPath), SavedPlace("geo:3,4", secondPath))
            val refreshed = AccountLoader(core) { 2_500L }.load(USER, known = known)
            val byPath = refreshed.bookmarks.associateBy { it.path }
            assertEquals(500L, byPath.getValue(firstPath).savedAt)
            assertEquals(2_500L, byPath.getValue(secondPath).savedAt)
        }

    @Test
    fun conditionConfirmationsGoIntoPostTagsAndMigrateFromOtherTagsOnce() =
        runTest {
            val postUri = "pubky://$OTHER_USER/pub/maps/v1/posts/0034GTJ9NFM00"
            tag("p", postUri, "still-there", 50)
            tag("g", "geo:47.1,8.5", "bench", 10)
            core.tagPaths = listOf(path("p"), path("g"))
            // Simulate a v12 cache that kept the typed post confirmation in otherTags.
            val v12 =
                CachedAccount(
                    USER,
                    null,
                    100L,
                    tags = listOf(CachedTag(path("g"), "geo:47.1,8.5", "bench", 10)),
                    bookmarks = emptyList(),
                    otherTags = mapOf(path("p") to postUri),
                )

            val loaded = AccountLoader(core) { 200L }.load(USER, known = v12)

            assertEquals(listOf(path("p")), core.gets)
            assertEquals(listOf("bench"), loaded.tags.map { it.label })
            assertEquals(emptyMap(), loaded.otherTags)
            assertEquals(listOf(CachedTag(path("p"), postUri, "still-there", 50)), loaded.postTags)

            // Subsequent refresh does not re-read the migrated post confirmation tag.
            core.gets.clear()
            val next = AccountLoader(core) { 300L }.load(USER, known = loaded)
            assertEquals(emptyList(), core.gets)
            assertEquals(loaded.postTags, next.postTags)
        }
}

private class MemoryAvatarStore : AvatarStore {
    val stored = mutableMapOf<String, ByteArray>()

    override fun uri(publicKey: String): String? = if (publicKey in stored) "mem://$publicKey" else null

    override fun write(
        publicKey: String,
        bytes: ByteArray,
    ): String {
        stored[publicKey] = bytes
        return "mem://$publicKey"
    }

    override fun clear() {
        stored.clear()
    }
}
