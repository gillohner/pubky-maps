package to.pubky.maps.android.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.compose.runtime.saveable.SaverScope
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.write.PhotoResult
import to.pubky.maps.write.PlaceComposerState
import to.pubky.maps.write.SleptSpot
import to.pubky.maps.write.WriteTarget
import java.io.ByteArrayInputStream
import java.io.File

/**
 * A stay "Within about 100 m" on a point of its own: a camera photo prepared with Photo locations set
 * to Public reaches the outbox without its GPS spot, in whatever order the stay was set up.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StayPhotoLocationTest {
    private val pin = WriteTarget("geo:-1.29207,36.82195", null, GeoPoint(-1.29207, 36.82195), pointPage = true)
    private val today = LocalDate(2027, 1, 1)

    /** A camera JPEG taken in Nairobi, prepared as with Photo locations set to Public. */
    private fun preparedWithSpot() =
        PhotoPreparer.prepare(cameraPhoto(), keepLocation = true).also {
            assertTrue("the prepared photo kept its spot", it.keptLocation)
            assertTrue("the prepared photo holds GPS", hasGps(it.bytes))
        }

    private fun cameraPhoto(): ByteArray {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40, 120, 200)) }
        val file = File.createTempFile("camera", ".jpg")
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "1/1,17/1,314520/10000")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "S")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "36/1,49/1,190200/10000")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
                saveAttributes()
            }
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    private fun hasGps(bytes: ByteArray) = ExifInterface(ByteArrayInputStream(bytes)).getLatLong(FloatArray(2))

    private fun sent(state: PlaceComposerState): List<ByteArray> {
        var bytes: List<ByteArray>? = null
        state.submit(target = pin, targetUri = pin.uri, typedPosts = false, today = today) { _, _, photos, _, _ ->
            bytes = photos.map { it.photo.bytes }
        }
        return requireNotNull(bytes) { "the stay was sent" }
    }

    private fun assertNoSpot(sent: List<ByteArray>) {
        assertEquals(1, sent.size)
        assertFalse("the sent photo holds no GPS", hasGps(sent.single()))
        // Still a photo: the picture itself is untouched.
        assertNotNull(BitmapFactory.decodeByteArray(sent.single(), 0, sent.single().size))
    }

    @Test
    fun photoFirstThenSleptHere() {
        val state = PlaceComposerState(placeUri = pin.uri)
        state.open()
        state.onPhotoResult(PhotoResult.Ready(preparedWithSpot()))
        state.openSleptHere()
        assertNoSpot(sent(state))
    }

    @Test
    fun aPhotoAddedUnderExactPointThenSwitchedToWithinAbout100m() {
        val state = PlaceComposerState(placeUri = pin.uri)
        state.openSleptHere()
        state.updateSpot(SleptSpot.Exact)
        state.onPhotoResult(PhotoResult.Ready(preparedWithSpot()))
        state.updateSpot(SleptSpot.Rounded)
        assertNoSpot(sent(state))
    }

    @Test
    fun aDraftRestoredAfterAndroidClosedTheApp() {
        val before = PlaceComposerState(placeUri = pin.uri, open = true)
        before.openSleptHere()
        before.pickingPlaceUri = pin.uri
        val saved = requireNotNull(with(PlaceComposerState.Saver) { SaverScope { true }.save(before) })
        val restored = requireNotNull(PlaceComposerState.Saver.restore(saved))
        // The camera hands its photo to the restored composer.
        restored.onPhotoResult(PhotoResult.Ready(preparedWithSpot()))
        assertNoSpot(sent(restored))
    }

    @Test
    fun exactPointKeepsTheSpot() {
        val state = PlaceComposerState(placeUri = pin.uri)
        state.openSleptHere()
        state.updateSpot(SleptSpot.Exact)
        state.onPhotoResult(PhotoResult.Ready(preparedWithSpot()))
        assertTrue("an exact stay keeps the spot the user chose to share", hasGps(sent(state).single()))
    }
}
