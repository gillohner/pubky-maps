package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import kotlin.math.abs
import kotlin.math.roundToLong

/** A file handed to another app through the system's share sheet: its [name] with its extension, its [mimeType] and its [text]. */
data class SharedFile(
    val name: String,
    val mimeType: String,
    val text: String,
)

/** The type a GPX file is shared as: the one [Gpx] files are opened by (and most apps that read GPX ask for). */
const val GPX_MIME_TYPE = "application/gpx+xml"

/**
 * Writes GPX 1.1 files (GPS Exchange Format), as watches, bike computers and other map apps read them.
 * A line goes in as a track (`trk`, one `trkseg`), not a route (`rte`): every app that reads GPX shows
 * a track as it is, where a route's points are taken by some as points to route between again.
 */
object GpxWriter {
    /**
     * A GPX file of one track named [name], with the points of [line] in order, optional [waypoints]
     * (written before `<trk>` per GPX 1.1 order), and the [copyright] of the data it was made from
     * (OpenStreetMap's: whoever passes the file on keeps the credit).
     */
    fun track(
        name: String,
        line: List<GeoPoint>,
        copyright: GpxCopyright? = null,
        waypoints: List<GpxWaypoint> = emptyList(),
    ): String = multiSegmentTrack(name, if (line.isEmpty()) emptyList() else listOf(line), copyright, waypoints)

    /**
     * A GPX file of one track named [name] (no name when null) with multiple segments ([lines]),
     * optional [waypoints], and the [copyright] of the data it was made from.
     */
    fun multiSegmentTrack(
        name: String?,
        lines: List<List<GeoPoint>>,
        copyright: GpxCopyright? = null,
        waypoints: List<GpxWaypoint> = emptyList(),
    ): String =
        buildString {
            head(name, copyright)
            appendWaypoints(waypoints)
            append("  <trk>\n")
            name?.let { append("    <name>").append(escaped(it)).append("</name>\n") }
            for (line in lines) {
                if (line.size < 2) continue
                append("    <trkseg>\n")
                for (point in line) {
                    append("      <trkpt lat=\"")
                        .append(degrees(point.lat))
                        .append("\" lon=\"")
                        .append(degrees(point.lon))
                        .append("\"/>\n")
                }
                append("    </trkseg>\n")
            }
            append("  </trk>\n")
            append("</gpx>\n")
        }

    /**
     * A GPX file named [name] of [waypoints] (`wpt`) alone, in their order, each with its name, its
     * description and its link when it has them, the [copyright] of the data they came from and the
     * file's own [description] (a collection's) when it has one.
     */
    fun waypoints(
        name: String,
        waypoints: List<GpxWaypoint>,
        copyright: GpxCopyright? = null,
        description: String? = null,
    ): String =
        buildString {
            head(name, copyright, description)
            appendWaypoints(waypoints)
            append("</gpx>\n")
        }

    private fun StringBuilder.appendWaypoints(waypoints: List<GpxWaypoint>) {
        for (waypoint in waypoints) {
            append("  <wpt lat=\"")
                .append(degrees(waypoint.point.lat))
                .append("\" lon=\"")
                .append(degrees(waypoint.point.lon))
                .append("\">\n")
            // In the order GPX 1.1 sets: name, desc, link.
            append("    <name>").append(escaped(waypoint.name)).append("</name>\n")
            waypoint.description?.let { append("    <desc>").append(escaped(it)).append("</desc>\n") }
            waypoint.link?.let { append("    <link href=\"").append(escaped(it)).append("\"/>\n") }
            append("  </wpt>\n")
        }
    }

    /** The XML declaration, the opening `gpx` and the file's `metadata`: its [name], [description] and [copyright]. */
    private fun StringBuilder.head(
        name: String?,
        copyright: GpxCopyright?,
        description: String? = null,
    ) {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"Pubky Maps\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        append("  <metadata>\n")
        // In the order GPX 1.1 sets: name, desc, author, copyright.
        name?.let { append("    <name>").append(escaped(it)).append("</name>\n") }
        description?.takeIf { it.isNotBlank() }?.let { append("    <desc>").append(escaped(it)).append("</desc>\n") }
        val cleanAuthor =
            copyright
                ?.let { Gpx.validCopyrightAuthor(it.author) }
                ?.let(::escaped)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        if (cleanAuthor != null) {
            // In the order GPX 1.1 sets: year, license.
            append("    <copyright author=\"").append(cleanAuthor).append("\">\n")
            Gpx.validCopyrightYear(copyright.year)?.let {
                append("      <year>").append(escaped(it)).append("</year>\n")
            }
            Gpx.validCopyrightLicense(copyright.license)?.let {
                append("      <license>").append(escaped(it)).append("</license>\n")
            }
            append("    </copyright>\n")
        }
        append("  </metadata>\n")
    }

    /** OpenStreetMap's credit and licence, for a file made from its data. */
    val OpenStreetMap = GpxCopyright(author = "OpenStreetMap contributors", license = "https://opendatacommons.org/licenses/odbl/")

    /** [text] as XML text and attribute values take it. */
    internal fun escaped(text: String): String =
        buildString(text.length) {
            for (c in text) {
                when (c) {
                    '&' -> append("&amp;")

                    '<' -> append("&lt;")

                    '>' -> append("&gt;")

                    '"' -> append("&quot;")

                    '\'' -> append("&apos;")

                    // XML 1.0 has no place for the other control characters, not even escaped.
                    '\t', '\n', '\r' -> append(c)

                    else -> if (c >= ' ') append(c)
                }
            }
        }

    /**
     * "47.376887", "-0.5", "8": [value] in degrees to six decimals (about 10 cm, as precise as the
     * routing server's line), without the zeros at its end. Written by hand: the common code has no
     * number format, and a "1.0E-4" would be no GPX coordinate.
     */
    internal fun degrees(value: Double): String {
        val micro = (value * MICRO).roundToLong()
        val whole = abs(micro) / MICRO.toLong()
        val fraction = (abs(micro) % MICRO.toLong()).toString().padStart(DECIMALS, '0').trimEnd('0')
        val sign = if (micro < 0) "-" else ""
        return if (fraction.isEmpty()) "$sign$whole" else "$sign$whole.$fraction"
    }

    private const val MICRO = 1_000_000.0
    private const val DECIMALS = 6
}

/** A waypoint of a GPX file [GpxWriter.waypoints] writes: its [name], [point], [description] and a web [link] to it. */
data class GpxWaypoint(
    val name: String,
    val point: GeoPoint,
    val description: String? = null,
    val link: String? = null,
)

/** The `copyright` of a GPX file: who holds the rights to its data ([author]), the [license]'s address and the [year]. */
data class GpxCopyright(
    val author: String,
    val license: String?,
    val year: String? = null,
)

/**
 * "Kunsthaus by car.gpx": [name] as a file's name other apps show and keep, with `.gpx`. The
 * characters file systems refuse (`/ \ : * ? " < > |` and control characters) become "-", and a very
 * long name is cut; a name with nothing left is [fallback].
 */
fun gpxFileName(
    name: String,
    fallback: String = "Route",
): String {
    val safe =
        name
            .map { c -> if (c < ' ' || c in "/\\:*?\"<>|") '-' else c }
            .joinToString("")
            .trim()
            .trim('.')
            // Not inside a character (an emoji, a flag, an accent) at the cut.
            .let { it.take(cutEnd(it, MAX_FILE_NAME)) }
            .trim()
    return (safe.ifEmpty { fallback }) + ".gpx"
}

/** Most file systems take 255 bytes; a name in letters of 2-3 bytes each still fits with `.gpx`. */
private const val MAX_FILE_NAME = 80
