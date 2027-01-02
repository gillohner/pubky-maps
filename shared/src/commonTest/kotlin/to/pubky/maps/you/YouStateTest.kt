package to.pubky.maps.you

import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routes.SavedRoute
import to.pubky.maps.routes.SavedRouteKind
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTag
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.TypedKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YouStateTest {
    private val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
    private val user = AccountUser(pk, "Ada Lovelace", "https://example.invalid/ada.png")
    private val coop1 = "https://www.openstreetmap.org/node/1"
    private val coop2 = "https://www.openstreetmap.org/node/2"
    private val cafe = "https://www.openstreetmap.org/node/3"

    @Test
    fun signedOutKeepsOnlyPhoneBookmarksAndCollections() {
        val own =
            OwnData(
                saved =
                    listOf(
                        SavedEntry(coop1, Kept.Phone, "Coop", point = GeoPoint(47.37, 8.54)),
                        SavedEntry(cafe, Kept.Private, "Cafe", pending = true),
                    ),
                lists =
                    listOf(
                        OwnList("phone:1", Kept.Phone, "Phone spots", listOf(coop1)),
                        OwnList("pubky://$pk/pub/social/v1/posts/0034B", Kept.Public, "Online spots", listOf(cafe)),
                    ),
                posts = listOf(OwnPost(cafe, "Nice espresso", at = 20L, uri = "pubky://$pk/pub/social/v1/posts/1")),
                tags = listOf(OwnTag(cafe, "coffee")),
            )

        val route =
            SavedRoute(
                id = "r1",
                name = "Morning bike",
                kind = SavedRouteKind.Planned,
                mode = TravelMode.Bike,
                meters = 3200.0,
                seconds = 600.0,
                savedAt = 50L,
            )
        val state = youUiState(AccountState.SignedOut(), own, placeLabel = { it }, savedRoutes = listOf(route))

        assertEquals(listOf("Coop"), state.bookmarks.map { it.title })
        assertEquals(listOf("Phone spots"), state.collections.map { it.name })
        assertEquals(listOf("Morning bike"), state.routes.map { it.name })
        assertTrue(state.posts.isEmpty())
        assertTrue(state.tags.isEmpty())
        assertEquals(0, state.pendingWrites)
    }

    @Test
    fun pendingBookmarksPhoneItemsNewestCollectionsPostsAndTagsAppearFirst() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                saved =
                    listOf(
                        SavedEntry(coop1, Kept.Private, "Coop", point = GeoPoint(47.3711, 8.5411)),
                        SavedEntry(coop2, Kept.Phone, "Coop", point = GeoPoint(47.3822, 8.5522)),
                        SavedEntry(cafe, Kept.Private, "Cafe", pending = true),
                    ),
                lists =
                    listOf(
                        OwnList("pubky://$pk/pub/social/v1/posts/0034A", Kept.Public, "Older", listOf(cafe)),
                        OwnList("phone:10", Kept.Phone, "Newer", emptyList()),
                        OwnList("pubky://$pk/priv/social/v1/posts/0034Z", Kept.Private, "Draft", emptyList(), pending = true),
                    ),
                posts =
                    listOf(
                        OwnPost(coop1, "Quiet corner", at = 100L, uri = null),
                        OwnPost(cafe, "", at = 300L, uri = "pubky://$pk/pub/social/v1/posts/p2", photoFile = "/tmp/p.jpg"),
                    ),
                typedPosts =
                    listOf(
                        OwnTypedPost(cafe, TypedDraft.Rating(rating = 10, text = "Best"), at = 200L, uri = "u"),
                    ),
                tags =
                    listOf(
                        OwnTag(coop1, "older", pending = false),
                        OwnTag(cafe, "newest", pending = true),
                    ),
                names = mapOf(coop1 to "Coop", coop2 to "Coop", cafe to "Cafe"),
                pending = 2,
            )
        val cached =
            CachedAccount(
                publicKey = pk,
                name = user.name,
                refreshedAt = 1L,
                tags = listOf(CachedTag("/pub/social/v1/tags/1.json", coop1, "older", 10L)),
                bookmarks = emptyList(),
            )

        val state =
            youUiState(
                account = AccountState.SignedIn(user, cached, Connection.Online),
                own = own,
                placeLabel = { accountPlaceLabel(it, own.names) { s -> s } },
            )

        assertEquals(listOf("Cafe", "Coop", "Coop"), state.bookmarks.map { it.title })
        // Duplicate names show coordinates to tell them apart cleanly.
        assertEquals("47.3822, 8.5522", state.bookmarks[1].supporting)
        assertEquals("47.3711, 8.5411", state.bookmarks[2].supporting)
        assertEquals(listOf("Draft", "Newer", "Older"), state.collections.map { it.name })
        assertEquals(listOf("1 photo", "★ 5 · Best", "Quiet corner"), state.posts.map { it.text })
        assertEquals(listOf("newest", "older"), state.tags.map { it.label })
        assertEquals(2, state.pendingWrites)
    }

    @Test
    fun signingOutHidesHomeserverDataImmediately() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                saved = listOf(SavedEntry(coop1, Kept.Phone, "Phone"), SavedEntry(cafe, Kept.Private, "Online")),
                lists =
                    listOf(
                        OwnList("phone:1", Kept.Phone, "Phone list", listOf(coop1)),
                        OwnList("u", Kept.Public, "Online list", emptyList()),
                    ),
                posts = listOf(OwnPost(cafe, "Hi", at = 1L, uri = "u")),
                tags = listOf(OwnTag(cafe, "coffee")),
            )
        val cached = CachedAccount(pk, user.name, 1L, emptyList(), emptyList())
        val state = youUiState(AccountState.SignedIn(user, cached, Connection.Online, signingOut = true), own, { it })

        assertEquals(listOf("Phone"), state.bookmarks.map { it.title })
        assertEquals(listOf("Phone list"), state.collections.map { it.name })
        assertTrue(state.posts.isEmpty())
        assertTrue(state.tags.isEmpty())
        assertFalse(state.postsKnown)
        assertTrue(state.tagCloud.isEmpty())
    }

    @Test
    fun postsKnownCountsHomeserverPostsAndMapsAttachments() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                offline = false,
                posts =
                    listOf(
                        OwnPost(
                            cafe,
                            "",
                            at = 500L,
                            uri = "pubky://$pk/pub/social/v1/posts/p3",
                            attachments = listOf("pubky://$pk/pub/social/v1/files/a.jpg", "pubky://$pk/pub/social/v1/files/b.jpg"),
                            kind = "image",
                        ),
                    ),
                names = mapOf(cafe to "Cafe"),
            )
        val cached = CachedAccount(pk, user.name, 1L, emptyList(), emptyList())
        val settings = AppSettings()
        val state = youUiState(AccountState.SignedIn(user, cached, Connection.Offline), own, { own.names[it] ?: it }, settings = settings)

        assertTrue(state.postsKnown)
        assertTrue(state.offline)
        assertEquals(ServerDefaults.lists[Service.Nexus].map { it.url }, state.nexusServers)
        val item = state.posts.single()
        assertEquals("2 photos", item.text)
        assertFalse(item.hasText)
        assertTrue(item.photo)
        assertEquals(2, item.photoAttachments.size)
    }

    @Test
    fun tagCloudGroupsByLabelOrdersByCountThenPendingAndTellsSameNamedPlacesApart() {
        val park = "https://www.openstreetmap.org/node/4"
        val own =
            OwnData(
                viewer = pk,
                known = true,
                tags =
                    listOf(
                        OwnTag(coop1, "groceries", pending = false),
                        OwnTag(park, "views", pending = false),
                        OwnTag(coop2, "groceries", pending = false),
                        OwnTag(cafe, "coffee", pending = true),
                        OwnTag(coop1, "coffee", pending = false),
                        OwnTag(coop1, "coffee", pending = true),
                        OwnTag(park, "quiet", pending = true),
                        OwnTag(cafe, "groceries", pending = false),
                    ),
                names = mapOf(coop1 to "Coop", coop2 to "Coop", cafe to "Café Henrici", park to "Lindenhof"),
                summaries = mapOf(cafe to "Café · Niederdorfstrasse 1, Zürich"),
                points = mapOf(coop1 to GeoPoint(47.3711, 8.5411), coop2 to GeoPoint(47.3822, 8.5522)),
            )
        val cached = CachedAccount(pk, user.name, 1L, emptyList(), emptyList())

        val state =
            youUiState(
                account = AccountState.SignedIn(user, cached, Connection.Online),
                own = own,
                placeLabel = { accountPlaceLabel(it, own.names) { s -> s } },
            )

        // groceries (3 places) > coffee (2 places, deduplicated, pending) > quiet (1, pending) > views (1, synced).
        assertEquals(listOf("groceries", "coffee", "quiet", "views"), state.tagCloud.map { it.label })
        assertEquals(listOf(3, 2, 1, 1), state.tagCloud.map { it.count })
        assertEquals(listOf(false, true, true, false), state.tagCloud.map { it.hasPending })

        val groceries = state.tagCloud.first()
        assertEquals(listOf("Coop", "Coop", "Café Henrici"), groceries.places.map { it.placeName })
        assertEquals("47.3711, 8.5411", groceries.places[0].supporting)
        assertEquals("47.3822, 8.5522", groceries.places[1].supporting)
        assertEquals("Café\u00A0· Niederdorfstrasse 1, Zürich", groceries.places[2].supporting)

        val coffee = state.tagCloud[1]
        assertEquals(listOf(coop1, cafe), coffee.places.map { it.place })
        assertTrue(coffee.places.all { it.pending })
    }

    @Test
    fun tagCloudBreaksTiesByPendingAtEqualCountTwoAndTracksTagsKnown() {
        val park = "https://www.openstreetmap.org/node/4"
        val cached = CachedAccount(pk, user.name, 1L, emptyList(), emptyList())
        val own =
            OwnData(
                viewer = pk,
                known = true,
                tags =
                    listOf(
                        OwnTag(coop1, "synced-two", pending = false),
                        OwnTag(coop2, "synced-two", pending = false),
                        OwnTag(cafe, "pending-two", pending = true),
                        OwnTag(park, "pending-two", pending = false),
                    ),
                names = mapOf(coop1 to "Coop", coop2 to "Coop", cafe to "Café", park to "Park"),
            )

        assertFalse(youUiState(AccountState.Loading, OwnData(), { it }).tagsKnown)
        assertFalse(youUiState(AccountState.SignedIn(user, cached, Connection.Online), OwnData(known = false), { it }).tagsKnown)
        assertTrue(
            youUiState(AccountState.SignedIn(user, cached, Connection.Online, signingOut = true), OwnData(known = false), { it }).tagsKnown,
        )

        val state = youUiState(AccountState.SignedIn(user, cached, Connection.Online), own, { it })
        assertTrue(state.tagsKnown)
        assertEquals(listOf("pending-two", "synced-two"), state.tagCloud.map { it.label })
        assertEquals(listOf(true, false), state.tagCloud.map { it.hasPending })
    }

    @Test
    fun withTypedPostsOffYouListsOwnRatingsWithDeleteAndHidesOtherTypedPosts() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                typedPosts =
                    listOf(
                        OwnTypedPost(
                            cafe,
                            TypedDraft.Rating(rating = 9, text = "Great"),
                            at = 300L,
                            uri = "pubky://$pk/pub/social/v1/posts/r1",
                        ),
                        OwnTypedPost(cafe, TypedDraft.Rating(rating = 6, text = "Pending"), at = 200L, uri = null),
                        OwnTypedPost(
                            cafe,
                            TypedDraft.Paid(true, listOf(PaidHow.Lightning)),
                            at = 100L,
                            uri = "pubky://$pk/pub/maps/v1/posts/p1",
                        ),
                    ),
                names = mapOf(cafe to "Cafe"),
            )
        val cached = CachedAccount(pk, user.name, 1L, emptyList(), emptyList())
        val account = AccountState.SignedIn(user, cached, Connection.Online)

        val offState = youUiState(account, own, placeLabel = { own.names[it] ?: it }, settings = AppSettings(typedPosts = false))
        assertEquals(listOf("★ 4.5 · Great", "★ 3 · Pending"), offState.posts.map { it.text })
        assertTrue(offState.posts[0].canDelete)
        assertFalse(offState.posts[1].canDelete)

        val onState = youUiState(account, own, placeLabel = { own.names[it] ?: it }, settings = AppSettings(typedPosts = true))
        assertEquals(listOf("★ 4.5 · Great", "★ 3 · Pending", "Paid with Lightning"), onState.posts.map { it.text })
        assertTrue(onState.posts[0].canDelete)
        assertFalse(onState.posts[1].canDelete)
        assertTrue(onState.posts[2].canDelete, "a sent payment can be deleted, as on the place page")
        assertTrue(onState.posts[2].isMapsTyped)

        val notAllowed = AccountState.SignedIn(user, cached, Connection.Online, typedPostsGranted = false)
        val notAllowedState = youUiState(notAllowed, own, placeLabel = { own.names[it] ?: it }, settings = AppSettings(typedPosts = true))
        assertEquals(listOf(true, false, false), notAllowedState.posts.map { it.canDelete }, "only ratings without the maps permission")
    }

    @Test
    fun typedIndexOwnMapsKindsMergeDeduplicateAndFilterBySettingAndAuthor() {
        val otherAuthor = "y4euc58yekpqjh9x4m6h4c3d3f7r7f7h7p7r7s7t7u7v7w7x7y7z"
        val paidUri = "pubky://$pk/pub/maps/v1/posts/pay1"
        val deletedUri = "pubky://$pk/pub/maps/v1/posts/cond-del"
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                posts = listOf(OwnPost(cafe, "Nice patio", at = 500L, uri = "pubky://$pk/pub/social/v1/posts/n1")),
                typedPosts =
                    listOf(
                        OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = 400L, uri = paidUri),
                    ),
                deletedTypedPosts = setOf(deletedUri),
                names = mapOf(cafe to "Cafe"),
            )
        val indexed =
            listOf(
                TypedPostView(
                    uri = paidUri,
                    author = pk,
                    createdAt = 400L,
                    parent = cafe,
                    content = TypedContent.Paid(true, listOf(PaidHow.Lightning), at = 400L),
                ),
                TypedPostView(
                    uri = "pubky://$pk/pub/maps/v1/posts/cond1",
                    author = pk,
                    createdAt = 350L,
                    parent = cafe,
                    content = TypedContent.Condition("amenity=toilets", ConditionIs.Ok, expiresAt = 999L),
                ),
                TypedPostView(
                    uri = deletedUri,
                    author = pk,
                    createdAt = 340L,
                    parent = cafe,
                    content = TypedContent.Condition("amenity=bench", ConditionIs.Broken, expiresAt = 999L),
                ),
                TypedPostView(
                    uri = "pubky://$pk/pub/maps/v1/posts/haz1",
                    author = pk,
                    createdAt = 320L,
                    parent = cafe,
                    content = TypedContent.Hazard(HazardKind.Obstacle, heading = 120, note = "Branch", expiresAt = 999L),
                ),
                TypedPostView(
                    uri = "pubky://$pk/pub/maps/v1/posts/found1",
                    author = pk,
                    createdAt = 300L,
                    parent = cafe,
                    content = TypedContent.Found("Cantharellus cibarius", vernacularName = "Chanterelle"),
                ),
                TypedPostView(
                    uri = "pubky://$pk/pub/maps/v1/posts/facts1",
                    author = pk,
                    createdAt = 250L,
                    parent = cafe,
                    content = TypedContent.Facts(mapOf("wheelchair" to "yes")),
                ),
                TypedPostView(
                    uri = "pubky://$pk/pub/social/v1/posts/rat1",
                    author = pk,
                    createdAt = 200L,
                    parent = cafe,
                    content = TypedContent.Rating(8, "Solid"),
                ),
                TypedPostView(
                    uri = "pubky://$otherAuthor/pub/maps/v1/posts/other1",
                    author = otherAuthor,
                    createdAt = 600L,
                    parent = cafe,
                    content = TypedContent.Paid(false, listOf(PaidHow.Onchain), at = 600L),
                ),
            )
        val cached = CachedAccount(pk, user.name, 1L, emptyList(), emptyList())
        val account = AccountState.SignedIn(user, cached, Connection.Online)

        val onState =
            youUiState(
                account = account,
                own = own,
                placeLabel = { own.names[it] ?: it },
                settings = AppSettings(typedPosts = true),
                typedIndex = indexed,
            )
        assertEquals(
            listOf(null, TypedKind.Paid, TypedKind.Condition, TypedKind.Hazard, TypedKind.Found, TypedKind.Facts, TypedKind.Rating),
            onState.posts.map { it.typedKind },
        )
        assertEquals(listOf(true, true, true, true, true, true, true), onState.posts.map { it.canDelete })
        assertEquals(listOf(false, true, true, true, true, true, false), onState.posts.map { it.isMapsTyped })
        val notAllowedState =
            youUiState(
                account = account.copy(typedPostsGranted = false),
                own = own,
                placeLabel = { own.names[it] ?: it },
                settings = AppSettings(typedPosts = true),
                typedIndex = indexed,
            )
        assertEquals(listOf(true, false, false, false, false, false, true), notAllowedState.posts.map { it.canDelete })
        assertEquals(listOf(true, false, false, false, false, false, false), onState.posts.map { it.canEdit })

        val offState =
            youUiState(
                account = account,
                own = own,
                placeLabel = { own.names[it] ?: it },
                settings = AppSettings(typedPosts = false),
                typedIndex = indexed,
            )
        assertEquals(listOf(null, TypedKind.Rating), offState.posts.map { it.typedKind })
    }

    @Test
    fun postsFilterMatchesEachKindSeparately() {
        val sample =
            listOf(
                YouPostItem(cafe, "Cafe", "Note", 1L, typedKind = null),
                YouPostItem(cafe, "Cafe", "★ 4", 2L, typedKind = TypedKind.Rating),
                YouPostItem(cafe, "Cafe", "Paid", 3L, typedKind = TypedKind.Paid),
                YouPostItem(cafe, "Cafe", "OK", 4L, typedKind = TypedKind.Condition),
                YouPostItem(cafe, "Cafe", "Obstacle", 5L, typedKind = TypedKind.Hazard),
                YouPostItem(cafe, "Cafe", "Facts", 6L, typedKind = TypedKind.Facts),
                YouPostItem(cafe, "Cafe", "Found", 7L, typedKind = TypedKind.Found),
            )
        assertEquals(7, sample.count { PostsFilter.All.matches(it) })
        assertEquals(listOf("Note"), sample.filter { PostsFilter.Posts.matches(it) }.map { it.text })
        assertEquals(listOf("★ 4"), sample.filter { PostsFilter.Ratings.matches(it) }.map { it.text })
        assertEquals(listOf("Paid"), sample.filter { PostsFilter.Payments.matches(it) }.map { it.text })
        assertEquals(listOf("OK"), sample.filter { PostsFilter.Conditions.matches(it) }.map { it.text })
        assertEquals(listOf("Obstacle"), sample.filter { PostsFilter.Hazards.matches(it) }.map { it.text })
        assertEquals(listOf("Facts"), sample.filter { PostsFilter.Facts.matches(it) }.map { it.text })
        assertEquals(listOf("Found"), sample.filter { PostsFilter.Finds.matches(it) }.map { it.text })
    }

    @Test
    fun postRowKeysStayStableAcrossFiltersAndDisambiguatePendingDuplicates() {
        val note = YouPostItem(cafe, "Cafe", "Note", 10L, uri = "pubky://$pk/pub/social/v1/posts/n1")
        val paid = YouPostItem(cafe, "Cafe", "Paid", 20L, typedKind = TypedKind.Paid, uri = "pubky://$pk/pub/maps/v1/posts/p1")
        val pendingA = YouPostItem(cafe, "Cafe", "Same", 30L, uri = null)
        val pendingB = YouPostItem(cafe, "Cafe", "Same", 30L, uri = null)

        val allKeys = postRowKeys(listOf(pendingA, pendingB, paid, note))
        val filteredKeys = postRowKeys(listOf(paid))
        assertEquals(allKeys[2], filteredKeys[0])
        assertEquals(4, allKeys.distinct().size)
    }

    @Test
    fun ownPostsExposeEditDeleteEditableCaptionAndRawPostAlts() {
        val noteUri = "pubky://$pk/pub/social/v1/posts/n1"
        val captionlessPhotoUri = "pubky://$pk/pub/social/v1/posts/i1"
        val pendingUri = null
        val own =
            OwnData(
                viewer = pk,
                known = true,
                posts =
                    listOf(
                        OwnPost(cafe, "Edited note", at = 300L, uri = noteUri, edited = true),
                        OwnPost(
                            coop1,
                            "",
                            at = 250L,
                            uri = "pubky://$pk/pub/social/v1/posts/i0",
                            attachments = listOf("pubky://$pk/pub/social/v1/files/s.jpg"),
                            attachmentAlts = listOf("Patio"),
                            kind = "image",
                            pending = false,
                        ),
                        OwnPost(
                            coop1,
                            "",
                            at = 200L,
                            uri = captionlessPhotoUri,
                            attachments = listOf("pubky://$pk/pub/social/v1/files/a.jpg", "pubky://$pk/pub/social/v1/files/b.jpg"),
                            attachmentAlts = listOf("Barista", null),
                            kind = "image",
                            pending = true,
                            edited = true,
                        ),
                        OwnPost(coop2, "Queued post", at = 100L, uri = pendingUri, pending = true),
                    ),
                names = mapOf(cafe to "Café", coop1 to "Coop", coop2 to "Bench"),
            )
        val cached = CachedAccount(pk, user.name, 1L, emptyList(), emptyList())
        val online = AccountState.SignedIn(user, cached, Connection.Online)
        val offline = AccountState.SignedIn(user, cached, Connection.Offline)

        val onlinePosts = youUiState(online, own, placeLabel = { own.names[it] ?: it }).posts
        assertEquals(4, onlinePosts.size)

        val noteItem = onlinePosts[0]
        assertTrue(noteItem.canEdit)
        assertTrue(noteItem.canDelete)
        assertTrue(noteItem.rawPost?.edited == true)
        assertEquals("Edited note", noteItem.editableText)

        val syncedPhotoItem = onlinePosts[1]
        assertEquals("1 photo", syncedPhotoItem.text)
        assertEquals("", syncedPhotoItem.editableText, "caption-less photo post must edit as empty string, not placeholder text")
        assertTrue(syncedPhotoItem.canEdit)
        assertTrue(syncedPhotoItem.canDelete)
        assertEquals(listOf("Patio"), syncedPhotoItem.rawPost?.attachmentAlts)

        val photoItem = onlinePosts[2]
        assertEquals("2 photos", photoItem.text)
        assertEquals("", photoItem.editableText, "caption-less photo post must edit as empty string, not placeholder text")
        assertFalse(photoItem.canEdit, "pending edits lock further editing until sent")
        assertFalse(photoItem.canDelete, "pending edits lock deleting until sent")
        assertTrue(photoItem.pending)
        assertTrue(photoItem.rawPost?.edited == true)
        assertEquals(listOf("Barista", null), photoItem.rawPost.attachmentAlts)

        val queuedItem = onlinePosts[3]
        assertFalse(queuedItem.canEdit, "unsent post without URI cannot be edited on homeserver yet")
        assertFalse(queuedItem.canDelete)
        assertTrue(queuedItem.pending)

        // Works offline too (edits and deletes queue through the outbox).
        val offlinePosts = youUiState(offline, own, placeLabel = { own.names[it] ?: it }).posts
        assertTrue(offlinePosts[0].canEdit)
        assertTrue(offlinePosts[0].canDelete)
    }

    @Test
    fun bookmarksOnPhoneAndListsOnPhoneFollowStorageChoices() {
        assertFalse(youUiState(AccountState.SignedOut(), OwnData(), { it }, settings = null).bookmarksOnPhone)
        assertFalse(youUiState(AccountState.SignedOut(), OwnData(), { it }, settings = null).listsOnPhone)

        val defaultState = youUiState(AccountState.SignedOut(), OwnData(), { it }, settings = AppSettings())
        assertFalse(defaultState.bookmarksOnPhone)
        assertFalse(defaultState.listsOnPhone)

        val phoneBookmarks =
            youUiState(
                AccountState.SignedOut(),
                OwnData(),
                { it },
                settings = AppSettings(storageChoices = mapOf(DataKind.SavedPlaces to StorageChoice.PhoneOnly)),
            )
        assertTrue(phoneBookmarks.bookmarksOnPhone)
        assertFalse(phoneBookmarks.listsOnPhone)

        val phoneListsPublicIgnored =
            youUiState(
                AccountState.SignedOut(),
                OwnData(),
                { it },
                settings =
                    AppSettings(
                        storageChoices =
                            mapOf(
                                DataKind.SavedPlaces to StorageChoice.HomeserverPrivate,
                                DataKind.Lists to StorageChoice.PhoneOnly,
                            ),
                    ),
            )
        assertFalse(phoneListsPublicIgnored.bookmarksOnPhone)
        assertTrue(phoneListsPublicIgnored.listsOnPhone)

        val publicLists =
            youUiState(
                AccountState.SignedOut(),
                OwnData(),
                { it },
                settings = AppSettings(storageChoices = mapOf(DataKind.Lists to StorageChoice.Public)),
            )
        assertFalse(publicLists.listsOnPhone)
    }
}
