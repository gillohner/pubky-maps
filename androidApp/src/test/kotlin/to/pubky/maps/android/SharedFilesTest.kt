package to.pubky.maps.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import to.pubky.maps.android.tracks.shareFile
import to.pubky.maps.android.tracks.sharedFilesAuthority
import to.pubky.maps.android.tracks.writeSharedFile
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.SharedFile
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * A shared file (a route's GPX) is written into the cache's shared/ folder off the main thread and
 * handed to the share sheet as a `content://` uri of the app's file provider that the app picked may
 * read, under the file's own name.
 */
@RunWith(RobolectricTestRunner::class)
class SharedFilesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val gpx = SharedFile("To Kunsthaus by car.gpx", GPX_MIME_TYPE, "<gpx version=\"1.1\"></gpx>\n")

    @Test
    fun aSharedFileOpensTheShareSheetWithItsContentUri() {
        runBlocking { app.shareFile(gpx) }
        val chooser = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION") // getParcelableExtra(String, Class) is API 33+; the app runs from 26.
        val send = checkNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals(GPX_MIME_TYPE, send.type)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        @Suppress("DEPRECATION")
        val uri = checkNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals("content", uri.scheme)
        assertEquals(sharedFilesAuthority(app), uri.authority)
        assertEquals("To Kunsthaus by car.gpx", uri.lastPathSegment)
        // The chooser hands the grant of the clip on to the app picked.
        assertEquals(uri, send.clipData?.getItemAt(0)?.uri)
        assertEquals(gpx.text, File(app.cacheDir, "shared/To Kunsthaus by car.gpx").readText())
    }

    @Test
    fun filesSharedOverADayAgoAreDeletedWhenTheNextIsWritten() {
        val dir = createTempDirectory("shared").toFile()
        val now = 1_795_608_000_000L
        val old = File(dir, "From Kunsthaus on foot.gpx").apply { writeText("old") }
        old.setLastModified(now - 25 * 3_600_000L)
        val recent = File(dir, "To Zürich HB by bike.gpx").apply { writeText("recent") }
        recent.setLastModified(now - 3_600_000L)
        val written = checkNotNull(writeSharedFile(dir, gpx, now))
        assertEquals(gpx.text, written.readText())
        assertFalse(old.exists())
        assertTrue(recent.exists())
        // The same name again replaces it.
        writeSharedFile(dir, gpx.copy(text = "again"), now)
        assertEquals("again", written.readText())
        dir.deleteRecursively()
    }

    @Test
    fun aFileThatCannotBeWrittenIsNone() {
        // A file where the folder should be: nothing can go into it.
        val parent = createTempDirectory("shared").toFile()
        val notADir = File(parent, "shared").apply { writeText("") }
        assertEquals(null, writeSharedFile(notADir, gpx, 0L))
        parent.deleteRecursively()
    }
}
