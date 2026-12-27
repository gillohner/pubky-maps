package to.pubky.maps.place

import android.content.Context
import kotlinx.coroutines.Dispatchers
import okio.Buffer
import okio.BufferedSource
import okio.FileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path.Companion.toOkioPath
import okio.Source
import okio.buffer
import okio.source
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.searchHttpClient
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.GZIPInputStream

private const val MAX_CHARGER_FEED_UNCOMPRESSED_BYTES: Long = 64L * 1024L * 1024L

/** Creates the Android [ChargerStatusRepository] backed by `noBackupFilesDir/charger-status/`. */
fun androidChargerStatusRepository(
    context: Context,
    appVersion: String,
    servers: () -> List<ServerEntry>,
    hasNetwork: () -> Boolean = { true },
): ChargerStatusRepository =
    ChargerStatusRepository(
        source = HttpChargerStatusSource(searchHttpClient(appVersion), ServerFallback(backOffOnFailure = true, hasNetwork = hasNetwork)),
        cache =
            FileChargerStatusDiskCache(
                fileSystem = FileSystem.SYSTEM,
                dir = File(context.noBackupFilesDir, "charger-status").toOkioPath(),
            ),
        servers = servers,
        openFeedSource = ::openChargerFeedSource,
        countryOf = { point ->
            CountryLanguages.ensureLoaded(Dispatchers.IO)
            CountryLanguages.countryCodeOf(point)
        },
    )

/** Opens gzipped or plain GeoJSON bytes as a bounded [BufferedSource] without allocating a 38 MB String. */
internal fun openChargerFeedSource(bytes: ByteArray): BufferedSource {
    val isGzip = bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
    if (!isGzip) {
        if (bytes.size.toLong() > MAX_CHARGER_FEED_UNCOMPRESSED_BYTES) {
            throw IOException("Charger feed exceeds $MAX_CHARGER_FEED_UNCOMPRESSED_BYTES bytes")
        }
        return Buffer().write(bytes)
    }
    val rawSource = GZIPInputStream(ByteArrayInputStream(bytes)).source()
    return BoundedSource(rawSource, MAX_CHARGER_FEED_UNCOMPRESSED_BYTES).buffer()
}

private class BoundedSource(
    delegate: Source,
    private val limitBytes: Long,
) : ForwardingSource(delegate) {
    private var readTotal = 0L

    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        val read = super.read(sink, byteCount)
        if (read > 0L) {
            readTotal += read
            if (readTotal > limitBytes) {
                throw IOException("Charger feed unpacks to more than $limitBytes bytes")
            }
        }
        return read
    }
}
