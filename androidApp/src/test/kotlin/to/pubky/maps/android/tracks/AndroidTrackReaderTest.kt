package to.pubky.maps.android.tracks

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.TrackFile
import java.io.ByteArrayInputStream
import java.nio.charset.Charset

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

    @Test
    fun anIso88591OrWindows1252GpxDecodesNonAsciiAndUpdatesXmlEncodingForUtf8Sharing() {
        val cp1252 = Charset.forName("windows-1252")
        val isoRaw =
            "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n" +
                "<gpx><trk><name>Zürich – Café</name><desc>encoding='ISO-8859-1' stay</desc></trk></gpx>"
        val isoBytes = isoRaw.toByteArray(cp1252)
        val isoUri = file("iso.gpx", isoBytes, authority = "enc.test")
        val isoRead = runBlocking { AndroidTrackReader(resolver).read(isoUri.toString()) }
        assertEquals(
            TrackFile.Read(
                null,
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                    "<gpx><trk><name>Zürich – Café</name><desc>encoding='ISO-8859-1' stay</desc></trk></gpx>",
            ),
            isoRead,
        )

        val winRaw =
            "<?xml version='1.0' encoding='windows-1252' standalone='yes'?>\n" +
                "<gpx><wpt lat=\"47.37\" lon=\"8.54\"><name>Bäckerei ’s 5€</name></wpt></gpx>"
        val winUri = file("win.gpx", winRaw.toByteArray(cp1252), authority = "enc.test")
        assertEquals(
            TrackFile.Read(
                null,
                "<?xml version='1.0' encoding='UTF-8' standalone='yes'?>\n" +
                    "<gpx><wpt lat=\"47.37\" lon=\"8.54\"><name>Bäckerei ’s 5€</name></wpt></gpx>",
            ),
            runBlocking { AndroidTrackReader(resolver).read(winUri.toString()) },
        )
    }

    @Test
    fun anUndeclaredNonUtf8GpxFallsBackFromStrictUtf8ToWindows1252() {
        val cp1252 = Charset.forName("windows-1252")
        val text = "<gpx><trk><name>Straße Zürich – Mont Blanc</name></trk></gpx>"
        val uri = file("undeclared.gpx", text.toByteArray(cp1252), authority = "enc.test")
        assertEquals(
            TrackFile.Read(null, text),
            runBlocking { AndroidTrackReader(resolver).read(uri.toString()) },
        )
    }

    @Test
    fun utf8AndUtf16BomsAndUnknownEncodingFallBackCleanly() {
        val body = "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n<gpx><trk><name>Üetliberg</name></trk></gpx>"
        val expected = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx><trk><name>Üetliberg</name></trk></gpx>"
        val utf16LeBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + body.toByteArray(Charsets.UTF_16LE)
        val utf16BeBom = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + body.toByteArray(Charsets.UTF_16BE)
        assertEquals(
            TrackFile.Read(null, expected),
            runBlocking { AndroidTrackReader(resolver).read(file("le.gpx", utf16LeBom, authority = "bom.test").toString()) },
        )
        assertEquals(
            TrackFile.Read(null, expected),
            runBlocking { AndroidTrackReader(resolver).read(file("be.gpx", utf16BeBom, authority = "bom.test").toString()) },
        )

        val utf8WithLowercaseHeader = "<?xml version=\"1.0\" encoding=\"utf-8\"?><gpx><trk><name>Üetliberg</name></trk></gpx>"
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + utf8WithLowercaseHeader.toByteArray(Charsets.UTF_8)
        assertEquals(
            TrackFile.Read(null, utf8WithLowercaseHeader),
            runBlocking { AndroidTrackReader(resolver).read(file("u8bom.gpx", utf8Bom, authority = "bom.test").toString()) },
        )

        val unknownDeclared = "<?xml version=\"1.0\" encoding=\"X-NO-SUCH-CHARSET\"?><gpx><trk><name>Zürich</name></trk></gpx>"
        val unknownBytes = unknownDeclared.toByteArray(Charset.forName("windows-1252"))
        assertEquals(
            TrackFile.Read(null, "<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx><trk><name>Zürich</name></trk></gpx>"),
            runBlocking { AndroidTrackReader(resolver).read(file("unk.gpx", unknownBytes, authority = "bom.test").toString()) },
        )

        // UTF-8 BOM + non-UTF-8 encoding declaration rewrites the header to UTF-8.
        val bomWithIsoHeader =
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><gpx><trk><name>Zürich</name></trk></gpx>"
                    .toByteArray(Charsets.UTF_8)
        assertEquals(
            TrackFile.Read(null, "<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx><trk><name>Zürich</name></trk></gpx>"),
            runBlocking { AndroidTrackReader(resolver).read(file("u8iso.gpx", bomWithIsoHeader, authority = "bom.test").toString()) },
        )
    }

    @Test
    fun bomlessUtf16EdgeCasesAndGpxParsingWorkCleanly() {
        val cp1252 = Charset.forName("windows-1252")

        // Empty file.
        assertEquals("", decodeGpxBytes(ByteArray(0)))

        // BOM-less UTF-16LE and UTF-16BE (both <?xml and <gpx starts).
        val xmlUtf16 = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><gpx><trk><name>Üetliberg</name></trk></gpx>"
        val xmlUtf8 = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx><trk><name>Üetliberg</name></trk></gpx>"
        assertEquals(xmlUtf8, decodeGpxBytes(xmlUtf16.toByteArray(Charsets.UTF_16LE)))
        assertEquals(xmlUtf8, decodeGpxBytes(xmlUtf16.toByteArray(Charsets.UTF_16BE)))
        val bareUtf16 = "<gpx><trk><name>Zürich</name></trk></gpx>"
        assertEquals(bareUtf16, decodeGpxBytes(bareUtf16.toByteArray(Charsets.UTF_16LE)))
        assertEquals(bareUtf16, decodeGpxBytes(bareUtf16.toByteArray(Charsets.UTF_16BE)))

        // Leading whitespace before <?xml and <?xml-stylesheet?> untouched.
        val leadingWs = "\n  <?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><gpx><trk><name>Café</name></trk></gpx>"
        assertEquals(
            "\n  <?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx><trk><name>Café</name></trk></gpx>",
            decodeGpxBytes(leadingWs.toByteArray(cp1252)),
        )
        val stylesheet = "<?xml-stylesheet type=\"text/xsl\" encoding=\"ISO-8859-1\"?><gpx><trk><name>Café</name></trk></gpx>"
        assertEquals(stylesheet, decodeGpxBytes(stylesheet.toByteArray(cp1252)))

        // Explicit UTF-8 / JVM UTF-8 alias with invalid UTF-8 bytes falls back to Windows-1252.
        val mislabelledUtf8 = "<?xml version=\"1.0\" encoding=\"utf_8\"?><gpx><trk><name>Zürich</name></trk></gpx>"
        assertEquals(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx><trk><name>Zürich</name></trk></gpx>",
            decodeGpxBytes(mislabelledUtf8.toByteArray(cp1252)),
        )

        // Truncated UTF-8 BOM, odd-length UTF-16, and undefined Windows-1252 byte 0x81 never throw.
        decodeGpxBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte()))
        decodeGpxBytes(byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0x00))
        decodeGpxBytes(byteArrayOf(0x81.toByte(), 'a'.code.toByte()))

        // Decoded ISO-8859-1 GPX parses end-to-end in Gpx.read with intact track and waypoint names.
        val fullGpx =
            "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n" +
                "<gpx version=\"1.1\"><metadata><name>Zürich – Café</name></metadata>" +
                "<wpt lat=\"47.37\" lon=\"8.54\"><name>Bäckerei ’s</name></wpt></gpx>"
        val parsed = Gpx.read(decodeGpxBytes(fullGpx.toByteArray(cp1252)))
        assertNotNull(parsed)
        assertEquals("Zürich – Café", parsed?.name)
        assertEquals(listOf("Bäckerei ’s"), parsed?.waypoints?.map { it.name })
    }
}
