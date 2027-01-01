package to.pubky.maps.write

import kotlinx.datetime.LocalDate
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A stay "Within about 100 m" never sends a photo that says the spot to the metre. */
class StayPhotoLocationTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val soi = bytes(0xFF, 0xD8)
    private val jfif = bytes(0xFF, 0xE0, 0x00, 0x06, 'J'.code, 'F'.code, 'I'.code, 'F'.code)
    private val exif = bytes(0xFF, 0xE1, 0x00, 0x08, 'E'.code, 'x'.code, 'i'.code, 'f'.code, 0, 0)
    private val comment = bytes(0xFF, 0xFE, 0x00, 0x04, 'h'.code, 'i'.code)
    private val iptc = bytes(0xFF, 0xED, 0x00, 0x04, 0x1C, 0x02)

    // A wide-colour photo's profile: dropping it would wash out its colours.
    private val colourProfile = bytes(0xFF, 0xE2, 0x00, 0x06, 'I'.code, 'C'.code, 'C'.code, '_'.code)
    private val quantTable = bytes(0xFF, 0xDB, 0x00, 0x04, 0x01, 0x02)

    // The scan's data may hold what looks like an APP1 marker: it is image data and kept as it is.
    private val scan = bytes(0xFF, 0xDA, 0x00, 0x03, 0x01, 0x11, 0xFF, 0x00, 0xFF, 0xE1, 0x22, 0xFF, 0xD9)

    private val located = soi + jfif + exif + colourProfile + iptc + comment + quantTable + scan
    private val clean = soi + jfif + colourProfile + quantTable + scan

    private fun photo(keptLocation: Boolean) =
        PreparedPhoto(
            bytes = if (keptLocation) located else clean,
            mimeType = "image/jpeg",
            width = 4,
            height = 3,
            keptLocation = keptLocation,
            removedLocation = false,
        )

    private val pin = WriteTarget("geo:51.50733,-0.12765", null, GeoPoint(51.50733, -0.12765), pointPage = true)
    private val site = WriteTarget("https://www.openstreetmap.org/node/1", "Site", GeoPoint(35.6762, 139.6503))

    /** Someone's stay spot on Pubky (not the user's own point): no Spot choice, the stay goes on its link. */
    private val spot = WriteTarget("geo:-1.292,36.822", null, GeoPoint(-1.292, 36.822))
    private val today = LocalDate(2027, 1, 1)

    private fun sentPhotos(
        target: WriteTarget,
        setUp: PlaceComposerState.() -> Unit,
    ): List<PreparedPhoto>? {
        val state = PlaceComposerState(placeUri = target.uri)
        state.setUp()
        var sent: List<PreparedPhoto>? = null
        state.submit(target = target, targetUri = target.uri, typedPosts = false, today = today) { _, _, photos, _, _ ->
            sent = photos.map { it.photo }
        }
        return sent
    }

    @Test
    fun metadataSegmentsAreDroppedAndThePictureIsKept() {
        assertContentEquals(clean, jpegWithoutMetadata(located))
        assertContentEquals(clean, jpegWithoutMetadata(clean))
    }

    @Test
    fun aJpegThatIsNotLaidOutAsExpectedIsNotCleaned() {
        assertNull(jpegWithoutMetadata(bytes(1, 2, 3)))
        assertNull(jpegWithoutMetadata(soi + exif.copyOf(6)))
        assertNull(jpegWithoutMetadata(soi + jfif))
        assertNull(PreparedPhoto(soi, "image/jpeg", 4, 3, keptLocation = true, removedLocation = false).withoutLocation())
    }

    @Test
    fun aPhotoWithoutASpotIsSentAsItIs() {
        val plain = photo(keptLocation = false)
        assertSame(plain, plain.withoutLocation())
        val cleaned = assertNotNull(photo(keptLocation = true).withoutLocation())
        assertContentEquals(clean, cleaned.bytes)
        assertFalse(cleaned.keptLocation)
        assertTrue(cleaned.removedLocation)
    }

    @Test
    fun aRoundedStaySendsItsPhotosWithoutTheirSpotWhateverTheOrder() {
        // Photo first, then Slept here (Within about 100 m is the default).
        val photoFirst =
            sentPhotos(pin) {
                onPhotoResult(PhotoResult.Ready(photo(keptLocation = true)))
                openSleptHere()
            }
        // A photo added under Exact point, then switched to Within about 100 m.
        val switched =
            sentPhotos(pin) {
                openSleptHere()
                updateSpot(SleptSpot.Exact)
                onPhotoResult(PhotoResult.Ready(photo(keptLocation = true)))
                updateSpot(SleptSpot.Rounded)
            }
        for (sent in listOf(photoFirst, switched)) {
            val only = assertNotNull(sent).single()
            assertContentEquals(clean, only.bytes)
            assertFalse(only.keptLocation)
        }
    }

    @Test
    fun exactPointOrdinaryPostsAndPlacesKeepThePhotosSpot() {
        val exact =
            sentPhotos(pin) {
                openSleptHere()
                updateSpot(SleptSpot.Exact)
                onPhotoResult(PhotoResult.Ready(photo(keptLocation = true)))
            }
        val post =
            sentPhotos(pin) {
                open()
                onPhotoResult(PhotoResult.Ready(photo(keptLocation = true)))
            }
        val siteStay =
            sentPhotos(site) {
                openSleptHere()
                onPhotoResult(PhotoResult.Ready(photo(keptLocation = true)))
            }
        for (sent in listOf(exact, post, siteStay)) {
            val only = assertNotNull(sent).single()
            assertContentEquals(located, only.bytes)
            assertTrue(only.keptLocation)
        }
    }

    @Test
    fun aStayOnAPointSomeonePutOnPubkySendsItsPhotosWithoutTheirSpot() {
        val stay =
            sentPhotos(spot) {
                onPhotoResult(PhotoResult.Ready(photo(keptLocation = true)))
                openSleptHere()
            }
        val only = assertNotNull(stay).single()
        assertContentEquals(clean, only.bytes)
        assertFalse(only.keptLocation)
        // An ordinary Post there keeps what Photo locations says.
        val post =
            sentPhotos(spot) {
                open()
                onPhotoResult(PhotoResult.Ready(photo(keptLocation = true)))
            }
        assertContentEquals(located, assertNotNull(post).single().bytes)
        val draft = PlaceComposerDraft(mode = ComposerMode.SleptHere)
        assertTrue(draft.photosWithoutLocation(spotChoice = false, geoPoint = true))
        assertFalse(draft.photosWithoutLocation(spotChoice = false, geoPoint = false))
        assertFalse(draft.copy(spot = SleptSpot.Exact).photosWithoutLocation(spotChoice = true, geoPoint = true))
        assertFalse(draft.copy(mode = ComposerMode.Post).photosWithoutLocation(spotChoice = false, geoPoint = true))
    }

    @Test
    fun aPhotoWhoseSpotCannotBeRemovedOnAPointSomeonePutOnPubkyOffersNoExactPoint() {
        val broken = PreparedPhoto(soi, "image/jpeg", 4, 3, keptLocation = true, removedLocation = false)
        val state = PlaceComposerState(placeUri = spot.uri)
        state.openSleptHere()
        state.onPhotoResult(PhotoResult.Ready(broken))
        var sent = false
        state.submit(target = spot, targetUri = spot.uri, typedPosts = false, today = today) { _, _, _, _, _ -> sent = true }
        assertFalse(sent)
        assertEquals("A photo's location could not be removed. Remove the photo.", state.draft.error)
    }

    @Test
    fun aPhotoWhoseSpotCannotBeRemovedStopsThePostWithAReason() {
        val broken = PreparedPhoto(soi, "image/jpeg", 4, 3, keptLocation = true, removedLocation = false)
        val state = PlaceComposerState(placeUri = pin.uri)
        state.openSleptHere()
        state.onPhotoResult(PhotoResult.Ready(broken))
        var sent = false
        state.submit(target = pin, targetUri = pin.uri, typedPosts = false, today = today) { _, _, _, _, _ -> sent = true }
        assertFalse(sent)
        assertTrue(state.open)
        assertEquals("A photo's location could not be removed. Remove the photo or choose Exact point.", state.draft.error)
        assertFalse(state.posting)
    }

    @Test
    fun onlyAStayOnAGeoPointIsAStayOnAPoint() {
        val stay = formatSleptHerePost(LocalDate(2026, 12, 31), rating = 8)
        assertTrue(isStayOnPoint("geo:-23.551,-46.633", stay))
        assertTrue(isStayOnPoint("GEO:35.676,139.650", stay))
        assertFalse(isStayOnPoint("https://www.openstreetmap.org/node/1", stay))
        assertFalse(isStayOnPoint("geo:-23.551,-46.633", "Nice view"))
    }
}
