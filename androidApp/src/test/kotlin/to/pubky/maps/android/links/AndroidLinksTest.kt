package to.pubky.maps.android.links

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidLinksTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun viewIntentsGiveTheirUri() {
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.37,8.54?q=Test"))
        assertEquals("geo:47.37,8.54?q=Test", geo.mapLinkText())
        val google = Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.app.goo.gl/AbCdEf123"))
        assertEquals("https://maps.app.goo.gl/AbCdEf123", google.mapLinkText())
    }

    @Test
    fun sendIntentsGiveTheirTextWithTheSubject() {
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "https://maps.apple/p/AbC.dEf")
                .putExtra(Intent.EXTRA_SUBJECT, "Café Sprüngli")
        assertEquals("Café Sprüngli\nhttps://maps.apple/p/AbC.dEf", send.mapLinkText())
    }

    @Test
    fun otherIntentsGiveNothing() {
        assertNull(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).mapLinkText())
        assertNull(Intent(Intent.ACTION_SEND).setType("text/plain").mapLinkText())
    }

    @Test
    fun ringReturnsGoToTheAccountAndMapLinksToTheMap() {
        val ring = Intent(Intent.ACTION_VIEW, Uri.parse("pubkymaps://auth/success?nonce=abc"))
        assertEquals(IncomingIntent.RingReturn("pubkymaps://auth/success?nonce=abc"), ring.incoming())
        val osm = Intent(Intent.ACTION_VIEW, Uri.parse("pubkymaps://osm?code=c1&state=s1"))
        assertEquals(IncomingIntent.OsmReturn("pubkymaps://osm?code=c1&state=s1"), osm.incoming())
        assertTrue(
            "manifest handles pubkymaps://osm",
            appTakes(osm.addCategory(Intent.CATEGORY_DEFAULT).addCategory(Intent.CATEGORY_BROWSABLE)),
        )
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.37,8.54"))
        assertEquals(IncomingIntent.MapLink("geo:47.37,8.54"), link.incoming())
        // Reopened from Recents, the task replays the intent that started it: already handled.
        assertNull(Intent(link).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).incoming())
        assertNull(Intent(ring).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).incoming())
        assertNull(Intent(Intent.ACTION_MAIN).incoming())
    }

    @Test
    fun aGpxFileOpenedOrSharedGoesToTheTracks() {
        val file = Uri.parse("content://com.android.providers.downloads.documents/document/42")
        val opened = Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/gpx+xml")
        assertEquals(IncomingIntent.TrackFile(file.toString()), opened.incoming())
        val shared =
            Intent(Intent.ACTION_SEND)
                .setType("application/gpx+xml")
                .putExtra(Intent.EXTRA_STREAM, file)
        assertEquals(IncomingIntent.TrackFile(file.toString()), shared.incoming())
        // Reopened from Recents: already handled.
        assertNull(Intent(opened).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).incoming())
        // A file:// uri the app has no permission to read, and a shared file of another type, are not tracks.
        assertNull(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("file:///sdcard/a.gpx"), "application/gpx+xml").trackFileUri())
        assertNull(Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, file).trackFileUri())
        assertNull(Intent(Intent.ACTION_SEND).setType("application/gpx+xml").trackFileUri())
        // Shared text with a map link stays a map link.
        val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "geo:47.37,8.54")
        assertEquals(IncomingIntent.MapLink("geo:47.37,8.54"), text.incoming())
    }

    @Test
    fun theManifestTakesGpxFilesOnly() {
        val file = Uri.parse("content://com.android.providers.downloads.documents/document/42")
        for (type in listOf("application/gpx+xml", "application/gpx", "application/x-gpx+xml")) {
            val opened = Intent(Intent.ACTION_VIEW).setDataAndType(file, type).addCategory(Intent.CATEGORY_DEFAULT)
            assertTrue("open $type", appTakes(opened))
            val shared = Intent(Intent.ACTION_SEND).setType(type).addCategory(Intent.CATEGORY_DEFAULT)
            assertTrue("share $type", appTakes(shared))
        }
        // Not every file: the app is offered for GPX files only.
        for (type in listOf("application/octet-stream", "application/pdf", "text/xml")) {
            val opened = Intent(Intent.ACTION_VIEW).setDataAndType(file, type).addCategory(Intent.CATEGORY_DEFAULT)
            assertFalse("open $type", appTakes(opened))
            val shared = Intent(Intent.ACTION_SEND).setType(type).addCategory(Intent.CATEGORY_DEFAULT)
            assertFalse("share $type", appTakes(shared))
        }
    }

    /** True when the app's manifest takes [intent] (with the app as its only possible target). */
    private fun appTakes(intent: Intent): Boolean =
        context.packageManager
            .queryIntentActivities(intent.setPackage(context.packageName), 0)
            .any { it.activityInfo.name == "to.pubky.maps.android.MainActivity" }

    private fun view(url: String) =
        Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_DEFAULT)
            .addCategory(Intent.CATEGORY_BROWSABLE)

    @Test
    fun theManifestTakesEachMapAppsLinks() {
        for (url in listOf(
            "geo:47.37,8.54?q=Test",
            "om://map?v=1&ll=47.37,8.54&n=Test",
            "cm://map?v=1&ll=47.37,8.54",
            "ge0://B4srhdHVVt/Berlin",
            "https://www.google.com/maps/place/Z%C3%BCrich+HB/@47.37,8.53,17z",
            "https://google.com/maps?q=47.37,8.54",
            "https://maps.google.com/?q=28.118860,98.008069",
            "http://maps.google.com/maps?q=loc:47.37,8.54",
            "https://maps.app.goo.gl/AbCdEf123",
            "https://goo.gl/maps/Cji0V",
            "https://maps.apple.com/place?coordinate=47.37,8.54&name=Test",
            "https://maps.apple.com/?ll=47.37,8.54&q=Test",
            "https://maps.apple/p/AbC.dEf",
            "https://waze.com/ul?ll=47.37,8.54",
            "https://www.waze.com/ul/hu0qjd2eyk",
            "https://www.waze.com/live-map?h=u0qjd2eyk",
            "https://www.waze.com/de/live-map/directions?to=ll.47.37%2C8.54",
            "https://www.openstreetmap.org/node/240109189",
            "https://osm.org/way/50637691",
            "https://www.openstreetmap.org/relation/146656",
            "https://www.openstreetmap.org/?mlat=52.5&mlon=13.4",
            "https://osm.org/go/0GAjIv8h?m",
            "https://osmand.net/map?pin=52.51,13.39",
            "https://osmand.net/go?lat=52.5&lon=13.4&z=17",
            "https://omaps.app/B4srhdHVVt/Berlin",
            "https://ge0.me/B4srhdHVVt/Berlin",
            "https://comaps.at/B4srhdHVVt/Berlin",
            "https://share.here.com/l/52.51,13.37,Name?z=16",
            "https://share.here.com/r/mylocation/47.37,8.54,Office?m=d",
            "https://www.here.com/location?map=52.51,13.37,16,normal&msg=Name",
        )) {
            assertTrue(url, appTakes(view(url)))
        }
        val shared = Intent(Intent.ACTION_SEND).setType("text/plain").addCategory(Intent.CATEGORY_DEFAULT)
        assertTrue("shared text", appTakes(shared))
        // Pages of those sites that are not maps stay with the browser.
        for (url in listOf(
            "https://www.google.com/",
            "https://www.google.com/search?q=pizza",
            "https://www.openstreetmap.org/user/someone",
            "https://www.openstreetmap.org/changeset/1",
            "https://www.waze.com/",
            "https://osmand.net/docs",
            "https://example.com/maps",
        )) {
            assertFalse(url, appTakes(view(url)))
        }
    }

    @Test
    fun installedAppsAndGeoHandlers() {
        val apps = AndroidInstalledApps(context)
        assertFalse(apps.isInstalled("app.organicmaps"))
        assertFalse(apps.canOpenGeo())
        val pm = shadowOf(context.packageManager)
        pm.installPackage(PackageInfo().apply { packageName = "app.organicmaps" })
        assertTrue(apps.isInstalled("app.organicmaps"))
        val map = ComponentName("app.organicmaps", "app.organicmaps.MwmActivity")
        pm.addActivityIfNotPresent(map)
        pm.addIntentFilterForActivity(
            map,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("geo")
            },
        )
        assertTrue(apps.canOpenGeo())
    }
}
