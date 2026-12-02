package to.pubky.maps.android.tracks

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import to.pubky.maps.tracks.TrackFile
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
class AndroidTrackReaderTest {
    private val resolver = RuntimeEnvironment.getApplication().contentResolver

    /** A provider that knows its files' names and sizes, as a file manager's or Downloads' does. */
    class NamingProvider : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any?>(uri.lastPathSegment, size))
            }

        override fun getType(uri: Uri) = "application/gpx+xml"

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0

        companion object {
            var size: Long? = null
        }
    }

    private fun file(
        name: String,
        bytes: ByteArray,
        authority: String = "files.test",
    ): Uri {
        val uri = Uri.parse("content://$authority/$name")
        shadowOf(resolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        return uri
    }

    @Test
    fun aFileIsReadWithItsName() {
        Robolectric.setupContentProvider(NamingProvider::class.java, "files.test")
        val text = "<gpx>Zürich</gpx>"
        NamingProvider.size = text.encodeToByteArray().size.toLong()
        val uri = file("Ride.gpx", text.encodeToByteArray())
        assertEquals(TrackFile.Read("Ride.gpx", text), runBlocking { AndroidTrackReader(resolver).read(uri.toString()) })
    }

    @Test
    fun aFileWhoseProviderTellsNothingIsReadWithoutAName() {
        val uri = file("x", "<gpx/>".encodeToByteArray(), authority = "nameless.test")
        assertEquals(TrackFile.Read(null, "<gpx/>"), runBlocking { AndroidTrackReader(resolver).read(uri.toString()) })
    }

    @Test
    fun aFileLargerThanTheLimitIsNotKept() {
        Robolectric.setupContentProvider(NamingProvider::class.java, "files.test")
        // The provider says it is larger: not opened.
        NamingProvider.size = 11
        val big = file("big.gpx", ByteArray(5))
        assertEquals(TrackFile.TooLarge, runBlocking { AndroidTrackReader(resolver, maxBytes = 10).read(big.toString()) })
        // The provider does not know: read until it turns out larger.
        NamingProvider.size = null
        val unknown = file("unknown.gpx", ByteArray(11))
        assertEquals(TrackFile.TooLarge, runBlocking { AndroidTrackReader(resolver, maxBytes = 10).read(unknown.toString()) })
        val fits = file("fits.gpx", ByteArray(10) { 'a'.code.toByte() })
        assertEquals(
            TrackFile.Read("fits.gpx", "aaaaaaaaaa"),
            runBlocking { AndroidTrackReader(resolver, maxBytes = 10).read(fits.toString()) },
        )
    }
}
