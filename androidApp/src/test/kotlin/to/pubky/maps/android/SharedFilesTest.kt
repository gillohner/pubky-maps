package to.pubky.maps.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        val chooser1 = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_CHOOSER, chooser1.action)
        @Suppress("DEPRECATION") // getParcelableExtra(String, Class) is API 33+; the app runs from 26.
        val send1 = checkNotNull(chooser1.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_SEND, send1.action)
        assertEquals(GPX_MIME_TYPE, send1.type)
        assertTrue(send1.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        @Suppress("DEPRECATION")
        val uri1 = checkNotNull(send1.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals("content", uri1.scheme)
        assertEquals(sharedFilesAuthority(app), uri1.authority)
        assertEquals("To Kunsthaus by car.gpx", uri1.lastPathSegment)
        // The chooser hands the grant of the clip on to the app picked.
        assertEquals(uri1, send1.clipData?.getItemAt(0)?.uri)
        assertFalse(File(app.cacheDir, "shared/To Kunsthaus by car.gpx").exists())

        // Sharing the same file name again gives a fresh address so an older grant stays isolated.
        runBlocking { app.shareFile(gpx.copy(text = "<gpx version=\"1.1\" second=\"true\"></gpx>\n")) }
        val chooser2 = checkNotNull(shadowOf(app).nextStartedActivity)

        @Suppress("DEPRECATION")
        val send2 = checkNotNull(chooser2.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))

        @Suppress("DEPRECATION")
        val uri2 = checkNotNull(send2.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals("To Kunsthaus by car.gpx", uri2.lastPathSegment)
        assertNotEquals(uri1, uri2)
    }

    @Test
    fun filesSharedOverADayAgoAreDeletedWhenTheNextIsWritten() {
        val dir = createTempDirectory("shared").toFile()
        val now = 1_795_608_000_000L
        val oldDir = File(dir, "old-share").apply { mkdirs() }
        val old = File(oldDir, "From Kunsthaus on foot.gpx").apply { writeText("old") }
        old.setLastModified(now - 25 * 3_600_000L)
        oldDir.setLastModified(now - 25 * 3_600_000L)
        val recentDir = File(dir, "recent-share").apply { mkdirs() }
        val recent = File(recentDir, "To Zürich HB by bike.gpx").apply { writeText("recent") }
        recent.setLastModified(now - 3_600_000L)
        recentDir.setLastModified(now - 3_600_000L)
        val written = checkNotNull(writeSharedFile(dir, gpx, now))
        assertEquals(gpx.text, written.readText())
        assertEquals("To Kunsthaus by car.gpx", written.name)
        assertNotEquals(dir, written.parentFile)
        assertEquals(dir, written.parentFile?.parentFile)
        assertFalse(oldDir.exists())
        assertTrue(recent.exists())
        // The same file name again gets its own subfolder and leaves the recent one intact.
        val second = checkNotNull(writeSharedFile(dir, gpx.copy(text = "again"), now))
        assertEquals("again", second.readText())
        assertEquals(gpx.text, written.readText())
        assertNotEquals(written.parentFile, second.parentFile)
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
