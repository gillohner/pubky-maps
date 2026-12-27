package to.pubky.maps.write

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.account.toFailure
import to.pubky.maps.core.CollectionEdit
import to.pubky.maps.core.CollectionItem
import to.pubky.maps.core.CoreException
import to.pubky.maps.core.OwnCollection
import to.pubky.maps.core.PhotoAttachment
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.buildBookmark
import to.pubky.maps.core.buildCollection
import to.pubky.maps.core.buildCollectionCoverFile
import to.pubky.maps.core.buildPhotoFile
import to.pubky.maps.core.buildPhotoPost
import to.pubky.maps.core.buildReview
import to.pubky.maps.core.buildTag
import to.pubky.maps.core.defaultCoreConfig
import to.pubky.maps.core.editCollection
import to.pubky.maps.core.editPlacePost
import to.pubky.maps.core.maxPostAttachments
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val AUTHOR = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
private const val PLACE = "https://www.openstreetmap.org/node/270803095"
private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + "JFIF".encodeToByteArray()

/**
 * The objects the writes send, built by the real Rust core (a build for this machine, loaded through
 * JNA) with the spec builders the session calls use, and [UniffiPubkyWrites] without a session.
 */
class RealCoreWritesTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun spellingAndBuildingNeedNoCore() {
        // The writes are made at every start: what they do there must not build the core (its DHT node).
        val writes = UniffiPubkyWrites { error("the core was built") }

        assertEquals("https://www.openstreetmap.org/node/270803095", writes.normalize("https://osm.org/node/270803095"))
        assertTrue(writes.buildPost(AUTHOR, PLACE, "Nice").json.isNotEmpty())
        assertTrue(writes.buildList(AUTHOR, "Coffee", null, listOf(PLACE), private = false).json.isNotEmpty())
        assertTrue(
            writes
                .buildPhoto(AUTHOR, PLACE, JPEG, "image/jpeg", "The bar", null)
                .post.json
                .isNotEmpty(),
        )
        // A call to the homeserver asks for it.
        assertEquals("the core was built", assertFailsWith<IllegalStateException> { runBlocking { writes.unsave(PLACE) } }.message)
    }

    private fun core(): PubkyMapsCore =
        runBlocking {
            val config = defaultCoreConfig()
            config.dhtEnabled = false
            config.pkarrRelays = listOf("http://127.0.0.1:9")
            config.authRelayUrls = listOf("http://127.0.0.1:9/inbox")
            PubkyMapsCore.create(config)
        }

    @Test
    fun aTagIsAPublicTagObjectOnTheLink() {
        val tag = buildTag(AUTHOR, "https://osm.org/node/270803095", "Cafe")

        assertTrue(tag.path.startsWith("/pub/social/v1/tags/"), tag.path)
        assertEquals("pubky://$AUTHOR${tag.path}", tag.uri)
        val body = json(tag.json)
        assertEquals(PLACE, body["uri"]!!.jsonPrimitive.content, "the core spells the OSM link canonically")
        assertEquals("cafe", body["label"]!!.jsonPrimitive.content)
        // The same link and label always have the same address, so sending it twice changes nothing.
        assertEquals(tag.path, buildTag(AUTHOR, PLACE, "cafe").path)
    }

    @Test
    fun aPostIsANoteReplyingToThePlace() {
        val post = buildReview(AUTHOR, PLACE, "Best espresso in town.")

        assertTrue(post.path.startsWith("/pub/social/v1/posts/${post.id}/"), post.path)
        val body = json(post.json)
        assertEquals("note", body["kind"]!!.jsonPrimitive.content)
        assertEquals(PLACE, body["parent"]!!.jsonPrimitive.content)
    }

    @Test
    fun aPhotoIsAnImagePostEmbeddingThePlace() {
        val uploaded = buildPhotoFile(AUTHOR, JPEG, "image/jpeg")
        assertTrue(uploaded.path.startsWith("/pub/social/v1/files/") && uploaded.path.endsWith(".jpg"), uploaded.path)
        val file = uploaded.uri
        val post = buildPhotoPost(AUTHOR, PLACE, listOf(PhotoAttachment(file, "The bar")), null)

        val body = json(post.json)
        assertEquals("image", body["kind"]!!.jsonPrimitive.content)
        assertEquals(PLACE, body["embed"]!!.jsonPrimitive.content)
        assertTrue(post.json.contains(file))
        assertTrue(post.json.contains("The bar"))
    }

    @Test
    fun multiplePhotosBuildOneImagePostWithinTheSpecsAttachmentLimit() {
        val writes = UniffiPubkyWrites { error("the core was built") }
        assertEquals(maxPostAttachments().toInt(), writes.maxPhotoAttachments)
        val second = JPEG + "view2".encodeToByteArray()
        val built =
            writes.buildPhotos(
                AUTHOR,
                PLACE,
                listOf(
                    PhotoAttachmentInput(JPEG, "image/jpeg", "Front"),
                    PhotoAttachmentInput(second, "image/jpeg", "Terrace"),
                ),
                "Two shots in one post",
            )
        assertEquals(2, built.filePaths.size)
        val body = json(built.post.json)
        assertEquals("image", body["kind"]!!.jsonPrimitive.content)
        assertEquals("Two shots in one post", body["content"]!!.jsonPrimitive.content)
        val attachments = body["attachments"]!!.jsonArray
        assertEquals(2, attachments.size)
        assertEquals("Front", attachments[0].jsonObject["alt"]!!.jsonPrimitive.content)
        assertEquals("Terrace", attachments[1].jsonObject["alt"]!!.jsonPrimitive.content)
    }

    @Test
    fun aSavedPlaceIsAPrivateBookmark() {
        val bookmark = buildBookmark(AUTHOR, PLACE)

        assertTrue(bookmark.path.startsWith("/priv/social/v1/bookmarks/"), bookmark.path)
    }

    @Test
    fun aListIsACollectionPostTheAppFindsByItsAddress() {
        val list = buildCollection(AUTHOR, "Coffee", null, listOf(CollectionItem("https://osm.org/node/270803095", null)))

        val body = json(list.json)
        assertEquals("collection", body["kind"]!!.jsonPrimitive.content)
        assertTrue(PLACE in body["content"]!!.jsonPrimitive.content, "the core spells the OSM link canonically")
        assertEquals(false to list.id, listAddress(list.uri))
        assertEquals(true to list.id, listAddress(list.uri.replace("/pub/", "/priv/")))

        val empty = buildCollection(AUTHOR, "Empty", "Nothing yet", emptyList())
        val emptyContent = json(json(empty.json)["content"]!!.jsonPrimitive.content)
        assertEquals("Empty", emptyContent["name"]!!.jsonPrimitive.content)
        assertEquals(0, emptyContent["items"]!!.jsonArray.size)
    }

    @Test
    fun aListsDescriptionGoesInItsPostAndIsReadBack() {
        val writes = core().let { core -> UniffiPubkyWrites { core } }
        val list = writes.buildList(AUTHOR, "Coffee", "Where to sit with a book", listOf("https://osm.org/node/270803095"), private = false)

        val content = json(json(list.json)["content"]!!.jsonPrimitive.content)
        assertEquals("Coffee", content["name"]!!.jsonPrimitive.content)
        assertEquals("Where to sit with a book", content["description"]!!.jsonPrimitive.content, "the spec's field, as pubky.app reads it")
        assertFailsWith<CoreFailure> { writes.buildList(AUTHOR, "Coffee", "x".repeat(501), listOf(PLACE), private = false) }
    }

    @Test
    fun aListTrimmedWithTheSpecsWhitespaceIsOneTheCoreTakes() {
        val writes = core().let { core -> UniffiPubkyWrites { core } }
        for (c in SPEC_WHITESPACE) {
            val code = c.code.toString(16)
            val list = writes.buildList(AUTHOR, listName("${c}Coffee$c")!!, listDescription("${c}Where$c"), listOf(PLACE), private = false)
            val content = json(json(list.json)["content"]!!.jsonPrimitive.content)
            assertEquals("Coffee", content["name"]!!.jsonPrimitive.content, code)
            assertEquals("Where", content["description"]!!.jsonPrimitive.content, code)

            val blank = writes.buildList(AUTHOR, "Coffee", listDescription("$c$c"), listOf(PLACE), private = false)
            assertEquals(null, json(json(blank.json)["content"]!!.jsonPrimitive.content)["description"], "a blank one is none: $code")
            assertEquals(null, listName("$c"), code)
            assertFailsWith<CoreFailure>("the core refuses a name of only U+$code") {
                writes.buildList(AUTHOR, "$c", null, listOf(PLACE), private = false)
            }
        }
    }

    @Test
    fun tagsPostsAndPhotosTrimmedWithTheSpecsWhitespaceAreOnesTheCoreTakes() {
        val writes = core().let { core -> UniffiPubkyWrites { core } }
        for (c in SPEC_WHITESPACE) {
            val code = "U+" + c.code.toString(16)
            val label = (tagLabel("${c}Good${c}coffee$c") as LabelResult.Valid).label
            assertEquals("good-coffee", json(buildTag(AUTHOR, PLACE, label).json)["label"]!!.jsonPrimitive.content, code)

            val post = writes.buildPost(AUTHOR, PLACE, frozenTrim("${c}Nice$c"))
            assertEquals("Nice", json(post.json)["content"]!!.jsonPrimitive.content, code)
            assertFalse(canPost("$c"), code)
            assertFailsWith<CoreFailure>("the core refuses a post of only $code") { writes.buildPost(AUTHOR, PLACE, "$c") }

            val file = buildPhotoFile(AUTHOR, JPEG, "image/jpeg").uri
            val photo = json(buildPhotoPost(AUTHOR, PLACE, listOf(PhotoAttachment(file, photoAlt("${c}The bar$c"))), null).json)
            assertEquals(
                "The bar",
                photo["attachments"]!!
                    .jsonArray[0]
                    .jsonObject["alt"]!!
                    .jsonPrimitive.content,
                code,
            )
        }
    }

    @Test
    fun aListReadFromTheHomeserverKeepsItsDescription() {
        fun read(description: String?) =
            OwnCollection(
                "L1",
                "L1",
                "pubky://$AUTHOR/priv/social/v1/posts/L1",
                true,
                "Coffee",
                description,
                null,
                listOf(CollectionItem(PLACE, null)),
                2u,
            ).toOwnList()

        assertEquals(
            OwnList(
                "pubky://$AUTHOR/priv/social/v1/posts/L1",
                Kept.Private,
                "Coffee",
                listOf(PLACE),
                description = "Where to sit",
                otherItems = 2,
                notes = mapOf(PLACE to "Best cortado"),
                coverImage = "pubky://$AUTHOR/priv/social/v1/files/cover.jpg",
            ),
            OwnCollection(
                "L1",
                "L1",
                "pubky://$AUTHOR/priv/social/v1/posts/L1",
                true,
                "Coffee",
                " Where to sit ",
                " pubky://$AUTHOR/priv/social/v1/files/cover.jpg ",
                listOf(CollectionItem(PLACE, " Best cortado ")),
                2u,
            ).toOwnList(),
        )
        assertEquals(null, read("  ").description, "a blank one is none")
    }

    @Test
    fun reviseCollectionThroughRealCoreUpdatesDetailsOrderAndNotes() {
        val second = "https://www.openstreetmap.org/node/2"
        val created =
            buildCollection(
                AUTHOR,
                "Coffee",
                "Old desc",
                listOf(CollectionItem(PLACE, null), CollectionItem(second, "Old note")),
            )
        val edited =
            editCollection(
                AUTHOR,
                created.id,
                created.editId!!,
                created.json,
                CollectionEdit.Revise(
                    name = "Best Coffee",
                    setDescription = true,
                    description = "New desc",
                    setCoverImage = false,
                    coverImage = null,
                    order = listOf(second, PLACE),
                    notes = listOf(CollectionItem(PLACE, "Quiet garden"), CollectionItem(second, "   ")),
                ),
            )!!
        val content = json(json(edited.json)["content"]!!.jsonPrimitive.content)
        assertEquals("Best Coffee", content["name"]!!.jsonPrimitive.content)
        assertEquals("New desc", content["description"]!!.jsonPrimitive.content)
        val items = content["items"]!!.jsonArray
        assertEquals(second, items[0].jsonObject["uri"]!!.jsonPrimitive.content)
        assertEquals(null, items[0].jsonObject["note"])
        assertEquals(PLACE, items[1].jsonObject["uri"]!!.jsonPrimitive.content)
        assertEquals("Quiet garden", items[1].jsonObject["note"]!!.jsonPrimitive.content)
    }

    @Test
    fun editListManyThroughRealCoreAddsAndRemoves30PlacesInOneEditVersion() {
        val created = buildCollection(AUTHOR, "Spots", null, listOf(CollectionItem(PLACE, "Keep")))
        val batch = (1..30).map { "https://www.openstreetmap.org/node/$it" }
        val added =
            editCollection(
                AUTHOR,
                created.id,
                created.editId!!,
                created.json,
                CollectionEdit.AddMany(batch),
            )!!
        val afterAdd = json(json(added.json)["content"]!!.jsonPrimitive.content)["items"]!!.jsonArray
        assertEquals(31, afterAdd.size)
        assertEquals(PLACE, afterAdd[0].jsonObject["uri"]!!.jsonPrimitive.content)
        assertEquals("Keep", afterAdd[0].jsonObject["note"]!!.jsonPrimitive.content)

        val removed =
            editCollection(
                AUTHOR,
                created.id,
                added.editId!!,
                added.json,
                CollectionEdit.RemoveMany(batch),
            )!!
        val afterRemove = json(json(removed.json)["content"]!!.jsonPrimitive.content)["items"]!!.jsonArray
        assertEquals(1, afterRemove.size)
        assertEquals(PLACE, afterRemove[0].jsonObject["uri"]!!.jsonPrimitive.content)
    }

    @Test
    fun editListAddAndRemoveThroughRealCoreKeepCollectionDescription() {
        val description = "Where to sit with a book"
        val second = "https://www.openstreetmap.org/node/2"
        val third = "https://www.openstreetmap.org/node/3"
        val writes = UniffiPubkyWrites { error("the core was built") }
        val builtPrivate = writes.buildList(AUTHOR, "Private", description, listOf(PLACE), private = true)
        assertTrue(builtPrivate.path.startsWith("/priv/"))
        assertEquals(description, json(json(builtPrivate.json)["content"]!!.jsonPrimitive.content)["description"]!!.jsonPrimitive.content)

        val created = buildCollection(AUTHOR, "Coffee", description, listOf(CollectionItem(PLACE, null)))

        val added =
            editCollection(
                AUTHOR,
                created.id,
                created.editId!!,
                created.json,
                CollectionEdit.Add(second, null),
            )!!
        val addedContent = json(json(added.json)["content"]!!.jsonPrimitive.content)
        assertEquals(description, addedContent["description"]!!.jsonPrimitive.content)
        assertEquals(listOf(PLACE, second), addedContent["items"]!!.jsonArray.map { it.jsonObject["uri"]!!.jsonPrimitive.content })

        val removed =
            editCollection(
                AUTHOR,
                created.id,
                added.editId!!,
                added.json,
                CollectionEdit.Remove(second),
            )!!
        val removedContent = json(json(removed.json)["content"]!!.jsonPrimitive.content)
        assertEquals(description, removedContent["description"]!!.jsonPrimitive.content)
        assertEquals(listOf(PLACE), removedContent["items"]!!.jsonArray.map { it.jsonObject["uri"]!!.jsonPrimitive.content })

        val addedMany =
            editCollection(
                AUTHOR,
                created.id,
                removed.editId!!,
                removed.json,
                CollectionEdit.AddMany(listOf(second, third)),
            )!!
        val addedManyContent = json(json(addedMany.json)["content"]!!.jsonPrimitive.content)
        assertEquals(description, addedManyContent["description"]!!.jsonPrimitive.content)
        assertEquals(
            listOf(PLACE, second, third),
            addedManyContent["items"]!!.jsonArray.map { it.jsonObject["uri"]!!.jsonPrimitive.content },
        )

        val removedMany =
            editCollection(
                AUTHOR,
                created.id,
                addedMany.editId!!,
                addedMany.json,
                CollectionEdit.RemoveMany(listOf(second)),
            )!!
        val removedManyContent = json(json(removedMany.json)["content"]!!.jsonPrimitive.content)
        assertEquals(description, removedManyContent["description"]!!.jsonPrimitive.content)
        assertEquals(
            listOf(PLACE, third),
            removedManyContent["items"]!!.jsonArray.map { it.jsonObject["uri"]!!.jsonPrimitive.content },
        )
    }

    @Test
    fun buildCoverFileAndReviseCollectionCoverThroughRealCore() {
        val writes = UniffiPubkyWrites { error("the core was built") }
        val pubBuilt = writes.buildCoverFile(AUTHOR, JPEG, "image/jpeg", private = false)
        val privBuilt = writes.buildCoverFile(AUTHOR, JPEG, "image/jpeg", private = true)
        assertTrue(pubBuilt.path.startsWith("/pub/social/v1/files/"))
        assertTrue(pubBuilt.uri.startsWith("pubky://$AUTHOR/pub/social/v1/files/"))
        assertTrue(privBuilt.path.startsWith("/priv/pubky.maps/covers/"))
        assertTrue(privBuilt.uri.startsWith("pubky://$AUTHOR/priv/pubky.maps/covers/"))

        val created = buildCollection(AUTHOR, "Coffee", null, listOf(CollectionItem(PLACE, null)))
        val withCover =
            editCollection(
                AUTHOR,
                created.id,
                created.editId!!,
                created.json,
                CollectionEdit.Revise(
                    name = null,
                    setDescription = false,
                    description = null,
                    setCoverImage = true,
                    coverImage = pubBuilt.uri,
                    order = null,
                    notes = emptyList(),
                ),
            )!!
        val content = json(json(withCover.json)["content"]!!.jsonPrimitive.content)
        assertEquals(pubBuilt.uri, content["cover_image"]!!.jsonPrimitive.content)

        val cleared =
            editCollection(
                AUTHOR,
                created.id,
                withCover.editId!!,
                withCover.json,
                CollectionEdit.Revise(
                    name = null,
                    setDescription = false,
                    description = null,
                    setCoverImage = true,
                    coverImage = null,
                    order = null,
                    notes = emptyList(),
                ),
            )!!
        assertEquals(null, json(json(cleared.json)["content"]!!.jsonPrimitive.content)["cover_image"])
    }

    @Test
    fun directoryCollectionCoverStoreStoresPrunesAndClearsByScope() {
        val root = Files.createTempDirectory("collection-covers-test").toFile()
        try {
            val store = DirectoryCollectionCoverStore(root)
            val phoneA = store.writePhoneCover(JPEG)!!
            val jpegB = JPEG + byteArrayOf(0x01, 0x02)
            val phoneB = store.writePhoneCover(jpegB)!!
            assertTrue(phoneA.startsWith("file://"), "expected file:// URI for phone cover, got $phoneA")
            assertEquals(listOf(phoneA), collectionCoverCandidates(phoneA, emptyMap(), emptyList()))
            assertEquals(null, store.writePhoneCover(byteArrayOf(1, 2, 3)), "non-image bytes refused")

            store.prunePhoneCovers(setOf(phoneA))
            assertTrue(java.io.File(java.net.URI(phoneA)).isFile)
            assertFalse(java.io.File(java.net.URI(phoneB)).isFile)

            val uri1 = "pubky://$AUTHOR/priv/pubky.maps/covers/a.jpg"
            val uri2 = "pubky://$AUTHOR/pub/social/v1/files/b.jpg"
            val acc1 = store.writeAccountCover(uri1, JPEG)!!
            val acc2 = store.writeAccountCover(uri2, jpegB)!!
            assertTrue(acc1.startsWith("file://"), "expected file:// URI for account cover, got $acc1")
            assertEquals(acc1, store.uri(uri1))
            assertEquals(acc2, store.uri(uri2))
            assertEquals(listOf(acc1), collectionCoverCandidates(uri1, mapOf(uri1 to acc1), emptyList()))

            store.pruneAccountCovers(setOf(uri1))
            assertEquals(acc1, store.uri(uri1))
            assertEquals(null, store.uri(uri2))

            store.clearAccountCovers()
            assertEquals(null, store.uri(uri1))
            assertTrue(java.io.File(java.net.URI(phoneA)).isFile, "sign-out account clear leaves phone covers")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun editPlacePostBuildsVersionForNoteAndPhotoAndRefusesNoOpOrInvalidEdits() {
        val note = buildReview(AUTHOR, PLACE, "Original review")
        val noteEditId = requireNotNull(note.editId) { "new review needs editId" }

        val editedNote = editPlacePost(AUTHOR, note.id, noteEditId, note.json, "Updated review", null)!!
        assertEquals("/pub/social/v1/posts/${note.id}/$noteEditId.json", note.path, "initial path matches head edit id")
        assertTrue(editedNote.editId!! > noteEditId, "edit version strictly increases")
        val editedNoteBody = json(editedNote.json)
        assertEquals("note", editedNoteBody["kind"]!!.jsonPrimitive.content)
        assertEquals("Updated review", editedNoteBody["content"]!!.jsonPrimitive.content)
        assertEquals(PLACE, editedNoteBody["parent"]!!.jsonPrimitive.content)

        // Repeating the exact same note text returns null (no-op).
        assertEquals(
            null,
            editPlacePost(AUTHOR, note.id, editedNote.editId!!, editedNote.json, "Updated review", null),
        )
        // Blank note is refused.
        assertFailsWith<CoreException.Validation> {
            editPlacePost(AUTHOR, note.id, noteEditId, note.json, "   ", null)
        }
        // Adding attachments to a note post is refused.
        val photo1 = buildPhotoFile(AUTHOR, JPEG, "image/jpeg")
        assertFailsWith<CoreException.Validation> {
            editPlacePost(AUTHOR, note.id, noteEditId, note.json, "With photo", listOf(PhotoAttachment(photo1.uri, "Alt")))
        }

        val imagePost = buildPhotoPost(AUTHOR, PLACE, listOf(PhotoAttachment(photo1.uri, "Counter")), "First caption")
        val imageEditId = requireNotNull(imagePost.editId)
        val photo2 = buildPhotoFile(AUTHOR, JPEG + byteArrayOf(0x01, 0x02), "image/jpeg")
        val editedImage =
            editPlacePost(
                AUTHOR,
                imagePost.id,
                imageEditId,
                imagePost.json,
                "",
                listOf(
                    PhotoAttachment(photo1.uri, "Espresso bar"),
                    PhotoAttachment(photo2.uri, null),
                ),
            )!!
        val editedImageBody = json(editedImage.json)
        assertEquals("image", editedImageBody["kind"]!!.jsonPrimitive.content)
        assertEquals("", editedImageBody["content"]!!.jsonPrimitive.content)
        val atts = editedImageBody["attachments"]!!.jsonArray
        assertEquals(2, atts.size)
        assertEquals(photo1.uri, atts[0].jsonObject["uri"]!!.jsonPrimitive.content)
        assertEquals("Espresso bar", atts[0].jsonObject["alt"]!!.jsonPrimitive.content)
        assertEquals(photo2.uri, atts[1].jsonObject["uri"]!!.jsonPrimitive.content)

        // Clearing all photos on an image post is refused.
        assertFailsWith<CoreException.Validation> {
            editPlacePost(AUTHOR, imagePost.id, imageEditId, imagePost.json, "Only caption", emptyList())
        }
    }

    @Test
    fun writesWithoutASessionAskForTheSignIn() =
        runBlocking {
            val writes = core().let { core -> UniffiPubkyWrites { core } }

            assertFailsWith<CoreFailure.Auth> { writes.tag(PLACE, "cafe") }
            assertFailsWith<CoreFailure.Auth> { writes.save(PLACE) }
            assertFailsWith<CoreFailure.Auth> { writes.editPost("pubky://$AUTHOR/pub/social/v1/posts/p1", "Updated", null, emptyList()) }
            assertFailsWith<CoreFailure.Auth> { writes.deletePost("pubky://$AUTHOR/pub/social/v1/posts/p1") }
            assertFailsWith<CoreFailure.Auth> {
                writes.deleteFile("pubky://$AUTHOR/priv/pubky.maps/covers/a.jpg")
            }
            assertFailsWith<CoreFailure.Other> {
                writes.deleteFile("pubky://$AUTHOR/pub/social/v1/files/a.jpg")
            }
            assertEquals(PLACE, writes.normalize("https://osm.org/node/270803095"))
            assertEquals("not a place", writes.normalize("not a place"), "kept as it is when the core cannot read it")
        }

    @Test
    fun coreHttpStatusExceptionsMapToAuthBusyAndOtherFailures() {
        val auth = CoreException.Auth("401 unauthorized").toFailure()
        assertTrue(auth is CoreFailure.Auth)

        val rateLimited = CoreException.RateLimited("429 too many requests").toFailure()
        assertTrue(rateLimited is CoreFailure.Network && rateLimited.busy)

        val server503 = CoreException.Server(503u, "503 unavailable").toFailure()
        assertTrue(server503 is CoreFailure.Network && server503.busy)

        val server400 = CoreException.Server(400u, "bad request").toFailure()
        assertTrue(server400 is CoreFailure.Other)
    }
}
