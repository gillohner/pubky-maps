package to.pubky.maps.write

import androidx.compose.runtime.saveable.SaverScope
import to.pubky.maps.you.KeptAttachmentsSaver
import to.pubky.maps.you.KeptPhotoItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class WriteSaversTest {
    private val scope = SaverScope { true }

    @Test
    fun entriesSaverRoundTripsAndRejectsCorruptSavedState() {
        val entries =
            listOf(
                EditCollectionEntry(id = 0, place = "https://www.openstreetmap.org/node/1", note = "Quiet corner"),
                EditCollectionEntry(id = 1, place = "https://www.openstreetmap.org/way/2", note = null),
            )
        val saved = with(EntriesSaver) { scope.save(entries) }
        assertEquals(entries, EntriesSaver.restore(assertNotNull(saved)))

        // Truncated chunk
        assertNull(EntriesSaver.restore(listOf(0, "https://www.openstreetmap.org/node/1")))
        // Wrong element types
        assertNull(EntriesSaver.restore(listOf("bad", "https://www.openstreetmap.org/node/1", null)))
        assertNull(EntriesSaver.restore(listOf(0, 123, null)))
        assertNull(EntriesSaver.restore(listOf(0, "https://www.openstreetmap.org/node/1", 42)))
        // Blank URI or duplicate LazyColumn keys
        assertNull(EntriesSaver.restore(listOf(0, "   ", null)))
        assertNull(
            EntriesSaver.restore(
                listOf(
                    1,
                    "https://www.openstreetmap.org/node/1",
                    null,
                    1,
                    "https://www.openstreetmap.org/node/2",
                    null,
                ),
            ),
        )
    }

    @Test
    fun baselineSaverRoundTripsAndRejectsCorruptSavedState() {
        val baseline =
            CollectionBaseline(
                name = "Coffee in Zürich",
                description = "Morning spots",
                items = listOf("https://www.openstreetmap.org/node/1", "https://www.openstreetmap.org/way/2"),
                notes = mapOf("https://www.openstreetmap.org/node/1" to "Great espresso"),
                names = mapOf("https://www.openstreetmap.org/node/1" to "Schober"),
                coverImage = "pubky://pk/pub/social/v1/files/cover.jpg",
            )
        val saved = with(BaselineSaver) { scope.save(baseline) }
        assertEquals(baseline, BaselineSaver.restore(assertNotNull(saved)))

        val minimal = CollectionBaseline(name = "Empty", description = null, items = emptyList(), notes = emptyMap())
        val savedMinimal = with(BaselineSaver) { scope.save(minimal) }
        assertEquals(minimal, BaselineSaver.restore(assertNotNull(savedMinimal)))

        // Short / truncated lists
        assertNull(BaselineSaver.restore(emptyList<Any?>()))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 0, 0)))
        // Wrong scalar types
        assertNull(BaselineSaver.restore(listOf(123, null, null, 0, 0, 0)))
        assertNull(BaselineSaver.restore(listOf("Name", 45, null, 0, 0, 0)))
        assertNull(BaselineSaver.restore(listOf("Name", null, 99, 0, 0, 0)))
        // Negative / overflowing counts and trailing garbage
        assertNull(BaselineSaver.restore(listOf("Name", null, null, -1, 0, 0)))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, Int.MAX_VALUE, 0, 0)))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 0, -1, 0)))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 0, Int.MAX_VALUE, 0)))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 0, 0, -1)))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 0, 0, Int.MAX_VALUE)))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 0, 0, 0, "extra")))
        // Wrong item/map types
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 1, 7, 0, 0)))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 0, 1, "k", 7, 0)))
        assertNull(BaselineSaver.restore(listOf("Name", null, null, 0, 0, 1, 7, "v")))
    }

    @Test
    fun keptAttachmentsSaverRoundTripsAndRejectsCorruptSavedState() {
        val items =
            listOf(
                KeptPhotoItem(0, EditPostAttachment("pubky://pk/pub/social/v1/files/1.jpg", "Front door")),
                KeptPhotoItem(1, EditPostAttachment("pubky://pk/pub/social/v1/files/2.jpg", null)),
            )
        val saved = with(KeptAttachmentsSaver) { scope.save(items) }
        assertEquals(items, KeptAttachmentsSaver.restore(assertNotNull(saved)))

        // Truncated chunk
        assertNull(KeptAttachmentsSaver.restore(listOf("0", "pubky://pk/pub/social/v1/files/1.jpg")))
        // Non-integer / null ID
        assertNull(KeptAttachmentsSaver.restore(listOf("not-an-int", "pubky://pk/pub/social/v1/files/1.jpg", null)))
        assertNull(KeptAttachmentsSaver.restore(listOf(null, "pubky://pk/pub/social/v1/files/1.jpg", null)))
        assertNull(KeptAttachmentsSaver.restore(listOf(0, "pubky://pk/pub/social/v1/files/1.jpg", null)))
        // Null / blank / wrong-typed file URI or alt
        assertNull(KeptAttachmentsSaver.restore(listOf("0", null, null)))
        assertNull(KeptAttachmentsSaver.restore(listOf("0", "   ", null)))
        assertNull(KeptAttachmentsSaver.restore(listOf("0", 123, null)))
        assertNull(KeptAttachmentsSaver.restore(listOf("0", "pubky://pk/pub/social/v1/files/1.jpg", 99)))
        // Duplicate IDs would crash LazyRow key
        assertNull(
            KeptAttachmentsSaver.restore(
                listOf(
                    "1",
                    "pubky://pk/pub/social/v1/files/1.jpg",
                    null,
                    "1",
                    "pubky://pk/pub/social/v1/files/2.jpg",
                    null,
                ),
            ),
        )
    }

    @Test
    fun placeComposerStateSaverRoundTripsAndRejectsCorruptSavedState() {
        val state =
            PlaceComposerState(
                placeUri = "https://www.openstreetmap.org/node/1",
                open = true,
                text = "Great view",
                rating = 8,
                pickingPlaceUri = "https://www.openstreetmap.org/node/1",
                maxPhotos = 4,
            )
        val saved = with(PlaceComposerState.Saver) { scope.save(state) }
        val restored = assertNotNull(PlaceComposerState.Saver.restore(assertNotNull(saved)))
        assertEquals(state.placeUri, restored.placeUri)
        assertEquals(state.open, restored.open)
        assertEquals(state.text, restored.text)
        assertEquals(state.rating, restored.rating)
        assertEquals(state.pickingPlaceUri, restored.pickingPlaceUri)
        assertEquals(state.maxPhotos, restored.maxPhotos)

        // A stay's spot survives the activity being recreated.
        state.openSleptHere()
        state.updateSpot(SleptSpot.Exact)
        val stay = assertNotNull(PlaceComposerState.Saver.restore(assertNotNull(with(PlaceComposerState.Saver) { scope.save(state) })))
        assertEquals(SleptSpot.Exact, stay.draft.spot)
        assertEquals(ComposerMode.SleptHere, stay.draft.mode)

        // Wrong size
        assertNull(PlaceComposerState.Saver.restore(listOf("uri", true, "hi")))
        assertNull(PlaceComposerState.Saver.restore(listOf("uri", true, "hi", 0, null, null, "extra")))
        // Wrong types
        assertNull(PlaceComposerState.Saver.restore(listOf(123, true, "hi", 0, null, null)))
        assertNull(PlaceComposerState.Saver.restore(listOf(null, "true", "hi", 0, null, null)))
        assertNull(PlaceComposerState.Saver.restore(listOf(null, false, 42, 0, null, null)))
        assertNull(PlaceComposerState.Saver.restore(listOf(null, false, "hi", "8", null, null)))
        assertNull(PlaceComposerState.Saver.restore(listOf(null, false, "hi", 0, 99, null)))
        assertNull(PlaceComposerState.Saver.restore(listOf(null, false, "hi", 0, null, "4")))
        // Out-of-range rating or negative maxPhotos
        assertNull(PlaceComposerState.Saver.restore(listOf(null, false, "hi", -1, null, null)))
        assertNull(PlaceComposerState.Saver.restore(listOf(null, false, "hi", TypedLimits.RATING_MAX_HALF_STARS + 1, null, null)))
        assertNull(PlaceComposerState.Saver.restore(listOf(null, false, "hi", 0, null, -1)))

        // Slept here stay mode fields round-trip across process/activity restore.
        val sleptState =
            PlaceComposerState(placeUri = "https://www.openstreetmap.org/way/123", rating = 9).apply {
                openSleptHere()
                updateNightChoice(SleptNightChoice.Earlier)
                updateEarlierDate("2026-12-20")
                toggleQuiet(SleptQuiet.Quiet)
                toggleLevel(SleptLevel.Sloped)
                toggleLegalSigns(SleptLegalSigns.Allowed)
            }
        val sleptSaved = with(PlaceComposerState.Saver) { scope.save(sleptState) }
        val sleptRestored = assertNotNull(PlaceComposerState.Saver.restore(assertNotNull(sleptSaved)))
        assertEquals(ComposerMode.SleptHere, sleptRestored.draft.mode)
        assertEquals(SleptNightChoice.Earlier, sleptRestored.draft.nightChoice)
        assertEquals("2026-12-20", sleptRestored.draft.earlierDateText)
        assertEquals(SleptQuiet.Quiet, sleptRestored.draft.quiet)
        assertEquals(SleptLevel.Sloped, sleptRestored.draft.level)
        assertEquals(SleptLegalSigns.Allowed, sleptRestored.draft.legalSigns)
        assertEquals(9, sleptRestored.rating)
    }

    @Test
    fun newCollectionDraftSaverRoundTripsAndRejectsCorruptSavedState() {
        val draft = NewCollectionDraft(open = true, name = "Bakery", description = "Croissants")
        val saved = with(NewCollectionDraft.Saver) { scope.save(draft) }
        assertEquals(draft, NewCollectionDraft.Saver.restore(assertNotNull(saved)))

        assertNull(NewCollectionDraft.Saver.restore(listOf(true, "Bakery")))
        assertNull(NewCollectionDraft.Saver.restore(listOf(true, "Bakery", "Desc", "extra")))
        assertNull(NewCollectionDraft.Saver.restore(listOf("true", "Bakery", "Desc")))
        assertNull(NewCollectionDraft.Saver.restore(listOf(true, 1, "Desc")))
        assertNull(NewCollectionDraft.Saver.restore(listOf(true, "Bakery", 2)))
    }

    @Test
    fun accountTakeSaverRoundTripsAndRejectsCorruptSavedState() {
        val take = AccountTake(run = 42L, number = 3)
        val saved = assertNotNull(with(AccountTakeSaver) { scope.save(take) })
        assertEquals(take, AccountTakeSaver.restore(saved))
        assertNull(with(AccountTakeSaver) { scope.save(null) })

        assertNull(AccountTakeSaver.restore(longArrayOf()))
        assertNull(AccountTakeSaver.restore(longArrayOf(42L)))
        assertNull(AccountTakeSaver.restore(longArrayOf(42L, 3L, 1L)))
        assertNull(AccountTakeSaver.restore(longArrayOf(42L, -1L)))
        assertNull(AccountTakeSaver.restore(longArrayOf(42L, Int.MAX_VALUE.toLong() + 1L)))
    }
}
