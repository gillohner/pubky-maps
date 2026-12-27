package to.pubky.maps.write

import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ME = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
private const val OSM = "https://www.openstreetmap.org/node/1"
private const val GOOGLE = "https://maps.app.goo.gl/abc"
private const val NEW_LIST = "pubky://me/priv/social/v1/posts/L2"

class OwnDataTest {
    private fun data(
        cached: CachedAccount? = CachedAccount(ME, null, 100, emptyList(), emptyList()),
        queue: List<WriteOp> = emptyList(),
        confirmed: List<Confirmed> = emptyList(),
        lists: List<OwnList> = emptyList(),
        phone: PhoneData = PhoneData(),
        points: Map<String, GeoPoint> = emptyMap(),
        labels: Map<String, String> = mapOf(OSM to "Schober"),
        cachedPosts: List<CachedOwnPost> = emptyList(),
    ) = ownData(
        viewer = ME,
        cached = cached,
        lists = lists,
        phone = phone,
        queue = queue.mapIndexed { i, op -> QueuedOp(i.toLong(), op) },
        confirmed = confirmed,
        labels = labels,
        points = points,
        cachedPosts = cachedPosts,
        normalize = { it.replace("https://osm.org/", "https://www.openstreetmap.org/") },
    )

    @Test
    fun aQueuedTagShowsAsPendingAndAQueuedUntagHidesTheStoredOne() {
        val cached = CachedAccount(ME, null, 100, listOf(CachedTag("/t/1", "https://osm.org/node/1", "coffee", 1)), emptyList())

        val own = data(cached, queue = listOf(WriteOp.Tag(OSM, "cake"), WriteOp.Untag(OSM, "coffee")))

        assertEquals(listOf(OwnTag(OSM, "cake", pending = true)), own.tags)
        assertEquals(2, own.pending)
        assertEquals(setOf("cake"), own.forPlace(setOf(OSM)).labels)
    }

    @Test
    fun aWriteMadeAfterTheCacheWasReadStaysUntilARefreshHasIt() {
        val tag = Confirmed(WriteOp.Tag(OSM, "cake"), at = 200)

        assertEquals(listOf(OwnTag(OSM, "cake")), data(confirmed = listOf(tag)).tags)
        // A refresh that began after the write read it from the homeserver (or saw it gone).
        val later = CachedAccount(ME, null, 300, emptyList(), emptyList())
        assertEquals(emptyList(), data(later, confirmed = listOf(tag)).tags)
    }

    @Test
    fun aSavedPlaceIsNamedByANameKeptUnderAnotherSpellingOfItsLink() {
        // Saved from an osm.org link: the name was kept as the link was written, the homeserver's bookmark
        // comes back as the core spells it.
        val cached = CachedAccount(ME, null, 100, emptyList(), listOf(CachedBookmark("/b/1", OSM)))
        val labels = mapOf("https://osm.org/node/1" to "Schober")

        val own = data(cached, labels = labels)
        assertEquals(listOf(SavedEntry(OSM, Kept.Private, "Schober")), own.saved)
        assertEquals("Schober", own.names[OSM])

        val pending = data(queue = listOf(WriteOp.Save(OSM)), labels = labels)
        assertEquals("Schober", pending.saved.single().name, "a save still to be sent, spelled by the core")
    }

    @Test
    fun savedPlacesComeFromTheHomeserverAndThePhoneWithTheirNames() {
        val cached = CachedAccount(ME, null, 100, emptyList(), listOf(CachedBookmark("/b/1", OSM)))
        val phone = PhoneData(saved = listOf(PhoneSaved("geo:1,2", "Lake", 5)))

        val own = data(cached, queue = listOf(WriteOp.Save(GOOGLE)), phone = phone)

        assertEquals(
            listOf(
                // By name, else by link.
                SavedEntry(GOOGLE, Kept.Private, null, pending = true),
                SavedEntry("geo:1,2", Kept.Phone, "Lake", point = GeoPoint(1.0, 2.0), savedAt = 5L),
                SavedEntry(OSM, Kept.Private, "Schober"),
            ),
            own.saved,
        )
        assertTrue(own.forPlace(setOf(OSM)).isSaved)
        assertTrue(!own.forPlace(setOf("geo:9,9")).isSaved)
    }

    @Test
    fun aSavedPlaceIsWhereItWasSavedElseWhereItsGeoLinkSays() {
        val kunsthaus = GeoPoint(47.37038, 8.54831)
        val lake = GeoPoint(47.35, 8.55)
        val cached =
            CachedAccount(
                ME,
                null,
                100,
                emptyList(),
                listOf(CachedBookmark("/b/1", OSM), CachedBookmark("/b/2", "https://www.openstreetmap.org/way/7")),
            )
        val phone =
            PhoneData(
                saved =
                    listOf(
                        PhoneSaved("https://www.openstreetmap.org/node/5", "Bench", 5, lake),
                        PhoneSaved("geo:47.1,8.5?z=17", null, 6),
                        PhoneSaved("geo:0,0?q=Zürich", null, 7),
                    ),
            )

        val own =
            data(
                cached,
                // A queued save is written as the link was opened; its point is stored as the core spells it.
                queue = listOf(WriteOp.Save("geo:46.9,7.4"), WriteOp.Save("https://osm.org/node/2")),
                phone = phone,
                points = mapOf(OSM to kunsthaus, "https://www.openstreetmap.org/node/2" to lake),
            )

        val points = own.saved.associate { it.place to it.point }
        assertEquals(kunsthaus, points[OSM], "stored with the save")
        assertEquals(lake, points["https://www.openstreetmap.org/node/2"], "a queued save shows its pin at once")
        assertEquals(GeoPoint(46.9, 7.4), points["geo:46.9,7.4"], "a geo: link carries its point")
        assertEquals(lake, points["https://www.openstreetmap.org/node/5"], "kept on the phone with its point")
        assertEquals(GeoPoint(47.1, 8.5), points["geo:47.1,8.5?z=17"])
        assertNull(points["geo:0,0?q=Zürich"], "a geo: search names no point")
        assertNull(points["https://www.openstreetmap.org/way/7"], "saved elsewhere, without a point: no pin")
    }

    @Test
    fun listsShowQueuedChanges() {
        val list = OwnList("pubky://me/pub/social/v1/posts/L1", Kept.Public, "Coffee", listOf("https://osm.org/node/1"))

        val own =
            data(
                lists = listOf(list),
                queue =
                    listOf(
                        WriteOp.EditList(OSM, list.uri, remove = true),
                        WriteOp.CreateList(GOOGLE, "New", true, "/priv/x", NEW_LIST, "{}"),
                    ),
            )

        val edited = own.lists.first { it.uri == list.uri }
        assertEquals(emptyList(), edited.items)
        assertTrue(edited.pending)
        val created = own.lists.first { it.uri == NEW_LIST }
        assertEquals(Kept.Private, created.kept)
        assertEquals(listOf(GOOGLE), created.items)
        assertEquals(listOf(created), own.forPlace(setOf(GOOGLE)).lists)
        assertEquals(setOf(list.uri, NEW_LIST), own.forPlace(setOf(GOOGLE)).allLists)
    }

    @Test
    fun emptyCreateListAndDeleteListUpdateOwnLists() {
        val kept = OwnList("pubky://me/pub/social/v1/posts/L1", Kept.Public, "Coffee", listOf(OSM))
        val queuedDeleted = OwnList("pubky://me/pub/social/v1/posts/L2", Kept.Public, "Old", listOf(OSM))
        val confirmedDeleted = OwnList("pubky://me/priv/social/v1/posts/L3", Kept.Private, "Gone", emptyList())
        val deleteConfirmed = WriteOp.DeleteList(list = confirmedDeleted.uri, name = confirmedDeleted.name)

        val own =
            data(
                lists = listOf(kept, queuedDeleted, confirmedDeleted),
                confirmed = listOf(Confirmed(deleteConfirmed, at = 10L)),
                queue =
                    listOf(
                        WriteOp.CreateList("", "Empty", true, "/priv/x", NEW_LIST, "{}"),
                        WriteOp.DeleteList(list = queuedDeleted.uri, name = queuedDeleted.name),
                    ),
            )

        val created = own.lists.first { it.uri == NEW_LIST }
        assertEquals(emptyList(), created.items)
        assertTrue(created.pending)
        assertEquals(setOf(kept.uri, NEW_LIST), own.lists.map { it.uri }.toSet())
    }

    @Test
    fun postsWrittenHereShowNewestFirstUntilNexusHasThem() {
        val post = WriteOp.Post(OSM, "Good", at = 10, path = "/p/P1", uri = "pubky://me/pub/social/v1/posts/P1", json = "{}")
        val sent = Confirmed(post, at = 11, uri = post.uri)
        val waiting =
            WriteOp.Photo(
                OSM,
                "/outbox/1.photo",
                null,
                at = 20,
                filePath = "/f/1.jpg",
                path = "/p/I1",
                uri = "pubky://me/pub/social/v1/posts/I1",
                json = "{}",
            )

        val own = data(confirmed = listOf(sent), queue = listOf(waiting)).forPlace(setOf(OSM))

        assertEquals(listOf("Good"), own.posts.map { it.text })
        assertEquals(listOf("/outbox/1.photo"), own.photos.map { it.photoFile })
        val nexus = listOf(PlacePost("pubky://me/pub/social/v1/posts/P1", ME, "note", "Good", 12, emptyList()))
        val rows = ownPostRows(own.posts + own.photos, nexus, ME)
        assertEquals(1, rows.size, "the sent post is in Nexus' answer, only the waiting photo is added")
        assertTrue(rows[0].pending)
        assertEquals("file:///outbox/1.photo", rows[0].images.single().url)
    }

    @Test
    fun ownPostRowsSortsTextAndNewerPhotoPostsNewestFirst() {
        val olderText = WriteOp.Post(OSM, "Older text", at = 10, path = "/p/P1", uri = "pubky://me/pub/social/v1/posts/P1", json = "{}")
        val newerPhoto =
            WriteOp.Photo(
                OSM,
                "/outbox/1.photo",
                "Newer photo",
                at = 20,
                filePath = "/f/1.jpg",
                path = "/p/I1",
                uri = "pubky://me/pub/social/v1/posts/I1",
                json = "{}",
            )
        val own =
            data(
                confirmed = listOf(Confirmed(olderText, at = 11, uri = olderText.uri)),
                queue = listOf(newerPhoto),
            ).forPlace(setOf(OSM))

        val rows = ownPostRows(own.posts + own.photos, emptyList(), ME)
        assertEquals(listOf("Newer photo", "Older text"), rows.map { it.content })
        assertEquals(listOf(20L, 10L), rows.map { it.indexedAt })
    }

    @Test
    fun thePointsAreThePhonesBookmarksAndSignedInTheAccountsByTheCoresSpelling() {
        val lake = GeoPoint(47.3, 8.5)
        val schober = GeoPoint(47.37171, 8.54513)
        val phone =
            PhoneData(
                saved = listOf(PhoneSaved("geo:1,2", null, 5, point = lake)),
                lists =
                    listOf(
                        OwnList(
                            "phone:1",
                            Kept.Phone,
                            "Picnic",
                            listOf("https://osm.org/node/1"),
                            points =
                                mapOf("https://osm.org/node/1" to schober),
                        ),
                    ),
            )
        val own = data(phone = phone, points = mapOf(GOOGLE to GeoPoint(46.0, 7.0)))
        assertEquals(mapOf("geo:1,2" to lake, GOOGLE to GeoPoint(46.0, 7.0)), own.points)
        // A phone collection's own points, under the core's spelling of its places.
        assertEquals(mapOf(OSM to schober), own.lists.single().points)

        val signedOut =
            ownData(
                viewer = null,
                cached = null,
                lists = emptyList(),
                phone = phone,
                queue = emptyList(),
                confirmed = emptyList(),
                labels = emptyMap(),
                points = mapOf(GOOGLE to GeoPoint(46.0, 7.0)),
                normalize = { it },
            )
        assertEquals(mapOf("geo:1,2" to lake), signedOut.points, "the account's points are not shown signed out")
    }

    @Test
    fun signedOutThereIsNoHomeserverDataButThePhonesStays() {
        val phone = PhoneData(saved = listOf(PhoneSaved("geo:1,2", null, 5)))

        val own =
            ownData(
                viewer = null,
                cached = null,
                lists = emptyList(),
                phone = phone,
                queue = listOf(QueuedOp(1, WriteOp.Tag(OSM, "x"))),
                confirmed = emptyList(),
                labels = emptyMap(),
                normalize = { it },
            )

        assertNull(own.viewer)
        assertEquals(emptyList(), own.tags)
        assertEquals(0, own.pending)
        assertEquals(listOf("geo:1,2"), own.saved.map { it.place })
        assertNull(own.forPlace(setOf(OSM)).tags, "the user's tags are not known")
    }

    @Test
    fun theUsersOwnTagsCorrectNexusWhichLagsBehind() {
        val nexus =
            listOf(
                PlaceTag("coffee", 3, listOf("a", "b", "c"), mine = false),
                PlaceTag("cake", 1, listOf(ME), mine = true),
                PlaceTag("cozy", 2, listOf(ME, "a"), mine = true),
            )

        val merged = mergeOwnTags(nexus, mine = setOf("coffee", "cozy", "terrace"), viewer = ME)

        assertEquals(
            listOf(
                PlaceTag("coffee", 4, listOf(ME, "a", "b", "c"), mine = true),
                PlaceTag("cozy", 2, listOf(ME, "a"), mine = true),
                PlaceTag("terrace", 1, listOf(ME), mine = true),
            ),
            merged,
        )
        assertEquals(nexus, mergeOwnTags(nexus, mine = null, viewer = ME), "unknown own tags leave Nexus' word")
    }

    @Test
    fun listsShowQueuedRevisionAndKeepConcurrentPlaceAdditions() {
        val second = "https://www.openstreetmap.org/node/2"
        val concurrent = "https://www.openstreetmap.org/node/3"
        val list =
            OwnList(
                uri = "pubky://me/pub/social/v1/posts/L1",
                kept = Kept.Public,
                name = "Coffee",
                items = listOf("https://osm.org/node/1", second, concurrent),
                notes = mapOf("https://osm.org/node/1" to "Old note"),
                description = "Morning spots",
            )
        val revision =
            CollectionRevision(
                name = "Best Coffee",
                setDescription = true,
                description = null,
                order = listOf(second, "https://osm.org/node/1"),
                notes = mapOf("https://osm.org/node/1" to null, second to "Window seats"),
            )

        val own =
            data(
                lists = listOf(list),
                queue = listOf(WriteOp.ReviseList(list = list.uri, revision = revision)),
            )

        val revised = own.lists.single()
        assertEquals("Best Coffee", revised.name)
        assertNull(revised.description)
        assertEquals(listOf(second, OSM, concurrent), revised.items)
        assertEquals(mapOf(second to "Window seats"), revised.notes)
        assertTrue(revised.pending)
    }

    @Test
    fun cachedHomeserverPostsMergeByUriWithConfirmedAndPendingAndPreserveLocalPhotos() {
        val sentUri = "pubky://$ME/pub/social/v1/posts/P1"
        val oldUri = "pubky://$ME/pub/social/v1/posts/P0"
        val photoOp =
            WriteOp.Photo(
                "https://osm.org/node/1",
                "/outbox/1.photo",
                "Local caption",
                at = 200,
                filePath = "/pub/social/v1/files/F1.jpg",
                path = "/pub/social/v1/posts/P1/P1.json",
                uri = sentUri,
                json = "{}",
            )
        val cachedPosts =
            listOf(
                CachedOwnPost(
                    sentUri,
                    "https://osm.org/node/1",
                    "image",
                    "Local caption",
                    200,
                    listOf("pubky://$ME/pub/social/v1/files/F1.jpg"),
                ),
                CachedOwnPost(oldUri, OSM, "note", "Earlier note", 100),
            )
        val pendingOp = WriteOp.Post(OSM, "Waiting", at = 300, path = "/p/P2", uri = "pubky://$ME/pub/social/v1/posts/P2", json = "{}")

        val own =
            data(confirmed = listOf(Confirmed(photoOp, at = 205, uri = sentUri)), queue = listOf(pendingOp), cachedPosts = cachedPosts)

        assertEquals(listOf("Waiting", "Local caption", "Earlier note"), own.posts.map { it.text })
        assertEquals(listOf(null, sentUri, oldUri), own.posts.map { it.uri })
        assertEquals(listOf("/outbox/1.photo"), own.posts[1].photoFiles, "local file stays available alongside remote attachment")

        val forPlace = own.forPlace(setOf(OSM))
        assertEquals(listOf("Waiting", "Earlier note"), forPlace.posts.map { it.text })
        assertEquals(listOf("Local caption"), forPlace.photos.map { it.text })

        val remoteOnlyOwn =
            data(cachedPosts = listOf(CachedOwnPost(oldUri, OSM, "image", "", 100, listOf("pubky://$ME/pub/social/v1/files/F2.jpg"))))
        assertEquals(1, remoteOnlyOwn.forPlace(setOf(OSM)).photos.size)
        val rows =
            ownPostRows(
                remoteOnlyOwn.forPlace(setOf(OSM)).photos,
                emptyList(),
                ME,
                nexusServers = listOf("https://nexus.example.org"),
            )
        assertEquals(
            "https://nexus.example.org/v1/static/files/$ME/F2.jpg/feed",
            rows
                .single()
                .images
                .single()
                .thumbnailUrl,
        )
    }

    @Test
    fun confirmedPostsOlderThanTheLastPostScanCountOnlyWhileCached() {
        val deletedPost =
            WriteOp.Post(
                OSM,
                "Deleted text",
                at = 90,
                path = "/p/P1",
                uri = "pubky://$ME/pub/social/v1/posts/P1",
                json = "{}",
            )
        val deletedPhoto =
            WriteOp.Photo(
                OSM,
                "/outbox/1.photo",
                "Deleted photo",
                at = 95,
                filePath = "/f/1.jpg",
                path = "/p/P2",
                uri = "pubky://$ME/pub/social/v1/posts/P2",
                json = "{}",
            )
        val keptPhoto =
            WriteOp.Photo(
                OSM,
                "/outbox/2.photo",
                "Kept photo",
                at = 98,
                filePath = "/f/2.jpg",
                path = "/p/P3",
                uri = "pubky://$ME/pub/social/v1/posts/P3",
                json = "{}",
            )
        val freshPost = WriteOp.Post(OSM, "After scan", at = 250, path = "/p/P4", uri = "pubky://$ME/pub/social/v1/posts/P4", json = "{}")

        val own =
            ownData(
                viewer = ME,
                cached = CachedAccount(ME, "Ada", 500, emptyList(), emptyList()),
                lists = emptyList(),
                phone = PhoneData(),
                queue = emptyList(),
                confirmed =
                    listOf(
                        Confirmed(deletedPost, at = 100, uri = deletedPost.uri),
                        Confirmed(deletedPhoto, at = 100, uri = deletedPhoto.uri),
                        Confirmed(keptPhoto, at = 100, uri = keptPhoto.uri),
                        Confirmed(freshPost, at = 250, uri = freshPost.uri),
                    ),
                labels = emptyMap(),
                cachedPosts =
                    listOf(
                        CachedOwnPost(
                            keptPhoto.uri,
                            OSM,
                            "image",
                            "Kept photo",
                            98,
                            listOf("pubky://$ME/f/2.jpg"),
                        ),
                    ),
                postsScannedAt = 200L,
                normalize = { it },
            )

        assertEquals(listOf(freshPost.uri, keptPhoto.uri), own.posts.map { it.uri })
        assertEquals(listOf("/outbox/2.photo"), own.posts[1].photoFiles)
    }

    @Test
    fun queuedAndConfirmedEditsAndDeletesUpdatePostsAndSuppressStaleNexusRows() {
        val noteUri = "pubky://$ME/pub/social/v1/posts/N1"
        val photoUri = "pubky://$ME/pub/social/v1/posts/I1"
        val deletedUri = "pubky://$ME/pub/social/v1/posts/D1"
        val oldFile = "pubky://$ME/pub/social/v1/files/old.jpg"
        val newFileOutbox = "/outbox/edit-2.photo"

        val cachedPosts =
            listOf(
                CachedOwnPost(noteUri, OSM, "note", "Original note", 10L, emptyList()),
                CachedOwnPost(
                    photoUri,
                    OSM,
                    "image",
                    "Old caption",
                    20L,
                    listOf(oldFile),
                    listOf("Old alt"),
                ),
                CachedOwnPost(deletedUri, OSM, "note", "To delete", 30L, emptyList()),
            )
        val queue =
            listOf(
                WriteOp.EditPost(
                    place = OSM,
                    postUri = photoUri,
                    text = "Edited caption",
                    at = 50L,
                    keepAttachments = listOf(oldFile),
                    keepAttachmentAlts = listOf("New alt"),
                    addUploads = listOf(WriteOp.PhotoUpload(newFileOutbox, "/f/edit-2.jpg")),
                    addAttachmentAlts = listOf("Added alt"),
                ),
                WriteOp.DeletePost(place = OSM, uri = deletedUri),
            )
        val confirmed =
            listOf(
                Confirmed(
                    op =
                        WriteOp.EditPost(
                            place = OSM,
                            postUri = noteUri,
                            text = "Edited note",
                            at = 40L,
                        ),
                    at = 41L,
                    uri = noteUri,
                ),
            )

        val own = data(cachedPosts = cachedPosts, queue = queue, confirmed = confirmed)
        assertTrue(deletedUri in own.deletedPosts)
        assertEquals(2, own.pending)
        assertEquals(listOf(photoUri, noteUri), own.posts.map { it.uri })

        val editedPhoto = own.posts[0]
        assertTrue(editedPhoto.pending)
        assertTrue(editedPhoto.edited)
        assertEquals("Edited caption", editedPhoto.text)
        val uploadedUri = "pubky://$ME/f/edit-2.jpg"
        assertEquals(listOf(oldFile, uploadedUri), editedPhoto.attachments)
        assertEquals(listOf("New alt", "Added alt"), editedPhoto.attachmentAlts)
        assertEquals(listOf(newFileOutbox), editedPhoto.photoFiles)
        assertEquals(mapOf(uploadedUri to newFileOutbox), editedPhoto.localFiles)

        val editedNote = own.posts[1]
        assertFalse(editedNote.pending)
        assertTrue(editedNote.edited)
        assertEquals("Edited note", editedNote.text)

        val forPlace = own.forPlace(setOf(OSM))
        val staleNexus =
            listOf(
                PlacePost(deletedUri, ME, "note", "To delete", 30L, emptyList()),
                PlacePost(noteUri, ME, "note", "Original note", 10L, emptyList()),
                PlacePost(photoUri, ME, "image", "Old caption", 20L, emptyList()),
            )
        val hiddenUris = own.deletedPosts + (forPlace.posts + forPlace.photos).filter { it.edited || it.pending }.mapNotNull { it.uri }
        val rows =
            ownPostRows(
                forPlace.posts + forPlace.photos,
                staleNexus.filterNot { it.uri in hiddenUris },
                ME,
                nexusServers = listOf("https://nexus.example.org"),
            )
        assertEquals(listOf(photoUri, noteUri), rows.map { it.uri })
        assertEquals("Edited caption", rows[0].content)
        assertEquals(
            listOf(
                "https://nexus.example.org/v1/static/files/$ME/old.jpg/main",
                "file://$newFileOutbox",
            ),
            rows[0].images.map { it.url },
        )
        assertEquals("Edited note", rows[1].content)
        assertTrue(rows[0].pending)
        assertFalse(rows[1].pending)
    }

    @Test
    fun editPlusEditAndEditPlusDeleteInOutboxAndConcurrentPhotoPreservation() {
        val postUri = "pubky://$ME/pub/social/v1/posts/I2"
        val deleteTargetUri = "pubky://$ME/pub/social/v1/posts/I3"
        val f1 = "pubky://$ME/pub/social/v1/files/f1.jpg"
        val f2 = "pubky://$ME/pub/social/v1/files/f2.jpg"
        val f3Concurrent = "pubky://$ME/pub/social/v1/files/f3.jpg"
        val addedA = "/outbox/a.photo"
        val addedB = "/outbox/b.photo"
        val addedAUrl = "pubky://$ME/f/a.jpg"
        val addedBUrl = "pubky://$ME/f/b.jpg"

        // cachedPosts has f3Concurrent (from a newer scan), while queued edits started from [f1, f2].
        val cachedPosts =
            listOf(
                CachedOwnPost(
                    postUri,
                    OSM,
                    "image",
                    "Initial",
                    10L,
                    listOf(f1, f2, f3Concurrent),
                    listOf("Alt 1", "Alt 2", "Concurrent alt"),
                ),
                CachedOwnPost(deleteTargetUri, OSM, "note", "Will delete", 20L, emptyList()),
            )

        val queue =
            listOf(
                WriteOp.EditPost(
                    place = OSM,
                    postUri = postUri,
                    text = "First edit",
                    at = 10L,
                    keepAttachments = listOf(f2),
                    keepAttachmentAlts = listOf("Alt 2 v1"),
                    addUploads = listOf(WriteOp.PhotoUpload(addedA, "/f/a.jpg")),
                    addAttachmentAlts = listOf("Added A"),
                    baseAttachments = listOf(f1, f2),
                ),
                WriteOp.EditPost(
                    place = OSM,
                    postUri = postUri,
                    text = "Second edit",
                    at = 10L,
                    keepAttachments = listOf(f2, addedAUrl),
                    keepAttachmentAlts = listOf("Alt 2 v2", "Added A edited"),
                    addUploads = listOf(WriteOp.PhotoUpload(addedB, "/f/b.jpg")),
                    addAttachmentAlts = listOf("Added B"),
                    baseAttachments = listOf(f2, addedAUrl),
                ),
                WriteOp.EditPost(
                    place = OSM,
                    postUri = deleteTargetUri,
                    text = "Edited before delete",
                    at = 20L,
                ),
                WriteOp.DeletePost(place = OSM, uri = deleteTargetUri),
            )

        val own = data(cachedPosts = cachedPosts, queue = queue)
        assertTrue(deleteTargetUri in own.deletedPosts)
        assertEquals(listOf(postUri), own.posts.map { it.uri })

        val result = own.posts.single()
        assertEquals("Second edit", result.text)
        assertTrue(result.pending)
        assertTrue(result.edited)
        // f1 was removed by Edit #1, f2 kept with Edit #2's alt, f3Concurrent preserved from newer scan,
        // addedA kept from Edit #1 (with local outbox path), addedB appended from Edit #2.
        assertEquals(listOf(f2, addedAUrl, f3Concurrent, addedBUrl), result.attachments)
        assertEquals(listOf("Alt 2 v2", "Added A edited", "Concurrent alt", "Added B"), result.attachmentAlts)
        assertEquals(mapOf(addedAUrl to addedA, addedBUrl to addedB), result.localFiles)
    }
}
