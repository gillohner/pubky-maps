package to.pubky.maps.write

import to.pubky.maps.settings.TypedPostsGrant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaceComposerDraftTest {
    private val samplePhoto =
        PreparedPhoto(
            bytes = byteArrayOf(1, 2, 3),
            mimeType = "image/jpeg",
            width = 4,
            height = 3,
            keptLocation = false,
            removedLocation = false,
        )

    @Test
    fun emptyDraftCannotPost() {
        val draft = PlaceComposerDraft()
        assertFalse(draft.canPost(typedPosts = false))
        assertFalse(draft.canPost(typedPosts = true))
    }

    @Test
    fun blankTextCannotPost() {
        assertFalse(PlaceComposerDraft(text = "   \n\t ").canPost(typedPosts = false))
        assertFalse(canPost("  \u0085  "))
    }

    @Test
    fun textWithinLimitCanPostAndCountsCodePoints() {
        assertTrue(PlaceComposerDraft(text = "  \uD83D\uDE00\uD83D\uDE00  ").canPost(typedPosts = false))
        assertEquals(2, postLength("  \uD83D\uDE00\uD83D\uDE00  "))
        assertTrue(PlaceComposerDraft(text = "a".repeat(POST_MAX)).canPost(typedPosts = false))
        assertFalse(PlaceComposerDraft(text = "a".repeat(POST_MAX + 1)).canPost(typedPosts = false))
    }

    @Test
    fun photosAloneCanPostAndReceiveUniqueIds() {
        val draft = PlaceComposerDraft().withPhotos(listOf(samplePhoto, samplePhoto))
        assertEquals(listOf(1, 2), draft.photos.map { it.id })
        assertTrue(draft.canPost(typedPosts = false))

        val trimmed = draft.withoutPhoto(1).withPhotos(listOf(samplePhoto))
        assertEquals(listOf(2, 3), trimmed.photos.map { it.id })
    }

    @Test
    fun altOverLimitBlocksPostingEvenWithText() {
        val draft =
            PlaceComposerDraft(text = "Nice coffee")
                .withPhotos(listOf(samplePhoto))
                .withAlt(1, "a".repeat(ALT_MAX + 1))
        assertFalse(draft.canPost(typedPosts = false))
        assertTrue(draft.withAlt(1, "a".repeat(ALT_MAX)).canPost(typedPosts = false))
        assertNull(photoAlt("  \u0085 "))
        assertEquals(2, altLength("  \uD83D\uDE00\uD83D\uDE00 "))
    }

    @Test
    fun preparingBlocksPosting() {
        val draft = PlaceComposerDraft(text = "Nice", preparing = true)
        assertFalse(draft.canPost(typedPosts = false))
    }

    @Test
    fun starsEnablePostingOnlyWhenTypedPostsOnAndGranted() {
        val rated = PlaceComposerDraft(rating = 4)
        assertFalse(rated.canPost(typedPosts = false))
        assertTrue(rated.canPost(typedPosts = true, grant = TypedPostsGrant.Allowed))
        assertFalse(rated.canPost(typedPosts = true, grant = TypedPostsGrant.NotAllowed))

        // Unrated text or photos still post even when typed posts are not granted.
        assertTrue(PlaceComposerDraft(text = "Lovely").canPost(typedPosts = true, grant = TypedPostsGrant.NotAllowed))
    }

    @Test
    fun withPhotosRespectsLimitDropsExtrasAndExplains() {
        val initial = PlaceComposerDraft().withPhotos(listOf(samplePhoto, samplePhoto), maxPhotos = 3)
        assertEquals(2, initial.photos.size)
        assertNull(initial.error)

        val capped = initial.withPhotos(listOf(samplePhoto, samplePhoto, samplePhoto), maxPhotos = 3)
        assertEquals(3, capped.photos.size)
        assertEquals("Up to 3 photos per post (2 skipped).", capped.error)
        assertTrue(capped.canPost(typedPosts = false, maxPhotos = 3))
        assertFalse(capped.canPost(typedPosts = false, maxPhotos = 2))
    }

    @Test
    fun postingBlocksCanPostAndIgnoresSecondSubmitAndEdits() {
        val state = PlaceComposerState(placeUri = "https://www.openstreetmap.org/node/1")
        state.open()
        state.updateText("Great cake")
        state.updateRating(4)
        state.onPhotoResult(PhotoResult.Ready(listOf(samplePhoto)))
        assertFalse(PlaceComposerDraft(text = "Nice", posting = true).canPost(typedPosts = false))

        var composeCalls = 0
        lateinit var finishCompose: (Boolean) -> Unit
        val target = WriteTarget("https://www.openstreetmap.org/node/1", "Schober")

        fun callSubmit() {
            state.submit(
                target = target,
                targetUri = target.uri,
                typedPosts = true,
            ) { _, _, _, _, onQueued ->
                composeCalls++
                finishCompose = onQueued
            }
        }

        callSubmit()
        assertEquals(1, composeCalls)
        assertFalse(state.open)
        assertTrue(state.posting)
        // Second call before onQueued (while closed / sliding out) does nothing.
        callSubmit()
        assertEquals(1, composeCalls)

        // Reopening while posting keeps Post disabled and ignores edits.
        state.open()
        assertTrue(state.posting)
        assertFalse(state.activeDraft().canPost(typedPosts = true))
        state.updateText("Edited meanwhile")
        state.updateRating(1)
        state.removePhoto(1)
        assertEquals("Great cake", state.text)
        assertEquals(4, state.rating)
        assertEquals(1, state.draft.photos.size)
        callSubmit()
        assertEquals(1, composeCalls)

        // Failure re-enables Post with the draft intact.
        finishCompose(false)
        assertFalse(state.posting)
        assertTrue(state.open)
        assertTrue(state.activeDraft().canPost(typedPosts = true))

        // Success clears the draft and posting flag.
        callSubmit()
        assertEquals(2, composeCalls)
        finishCompose(true)
        assertFalse(state.posting)
        assertFalse(state.open)
        assertEquals("", state.text)
        assertEquals(0, state.rating)
        assertTrue(state.draft.photos.isEmpty())
    }

    @Test
    fun switchingPlacesClearsPostingFlagWhenOnQueuedFinishesOnAnotherPlace() {
        val placeA = "https://www.openstreetmap.org/node/1"
        val placeB = "https://www.openstreetmap.org/node/2"
        val state = PlaceComposerState(placeUri = placeA)
        state.open()
        state.updateText("Nice view")
        lateinit var finishA: (Boolean) -> Unit
        state.submit(
            target = WriteTarget(placeA, "Place A"),
            targetUri = placeA,
            typedPosts = false,
        ) { _, _, _, _, onQueued ->
            finishA = onQueued
        }

        state.switchPlace(placeB)
        assertFalse(state.posting)
        state.open()
        state.updateText("Place B draft")

        finishA(true)
        // Place B's draft and open sheet are untouched, while Place A's posting flag is cleared.
        assertTrue(state.open)
        assertEquals("Place B draft", state.text)
        assertFalse(state.isPosting(placeA))

        state.switchPlace(placeA)
        assertFalse(state.posting)
        state.open()
        state.updateText("Fresh post")
        assertTrue(state.activeDraft().canPost(typedPosts = false))
    }
}
