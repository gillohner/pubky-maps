package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.distanceMeters

/** A waypoint of a GPX file (`wpt`): a point the file marks, with its name when it has one. */
data class Waypoint(
    val name: String?,
    val point: GeoPoint,
)

/**
 * A track read from a GPX file: its name, its lines (each `trkseg` of its tracks and each of its
 * routes, `rte`), each of at least two points, and its [waypoints]. It has a line or a waypoint.
 */
data class Track(
    val name: String?,
    val lines: List<List<GeoPoint>>,
    val waypoints: List<Waypoint> = emptyList(),
) {
    /** The length of all its lines, in metres; the gaps between them do not count. */
    val length: Double by lazy { lines.sumOf { line -> line.zipWithNext { a, b -> distanceMeters(a, b) }.sum() } }

    /** Every point of every line, and every waypoint's. */
    val points: List<GeoPoint> get() = lines.flatten() + waypoints.map { it.point }
}

/**
 * Reads GPX 1.0 and 1.1 files (GPS Exchange Format) as apps and devices write them: the points of
 * their tracks (`trk`/`trkseg`/`trkpt`) and routes (`rte`/`rtept`). The name is the file's own
 * (`metadata/name`, GPX 1.0's top `name`), else its first track's or route's; and its waypoints
 * (`wpt`), the first [MAX_WAYPOINTS] of them. Times and heights are not read. A small reader of its own, as no XML parser is common to the app's platforms;
 * it reads what GPX uses (elements, attributes, entities, comments, CDATA) and skips the rest.
 */
object Gpx {
    /** The most waypoints read from one file; a file of more is shown with these. */
    const val MAX_WAYPOINTS = 1000

    /**
     * The track in [text], or null when it is no GPX file (its first element is not `gpx`) or it has
     * neither a line of two points nor a waypoint. A point outside the world's coordinates is left out.
     */
    fun read(text: String): Track? {
        val reader = GpxReader()
        if (!XmlScanner(text).scan(reader)) return null
        return reader.track()
    }
}

/** Builds a [Track] from the elements [XmlScanner] finds. */
private class GpxReader : XmlHandler {
    private val path = ArrayList<String>()
    private val lines = ArrayList<List<GeoPoint>>()
    private var line: MutableList<GeoPoint>? = null
    private val waypoints = ArrayList<Waypoint>()

    /** The point of the waypoint open now (null: none, or one without a point), and its name read so far. */
    private var waypoint: GeoPoint? = null
    private var waypointName: String? = null
    private var fileName: String? = null
    private var firstLineName: String? = null
    private var nameText: StringBuilder? = null
    private var isGpx = false

    fun track(): Track? {
        if (!isGpx || (lines.isEmpty() && waypoints.isEmpty())) return null
        return Track(name = fileName ?: firstLineName, lines = lines, waypoints = waypoints)
    }

    override fun start(
        name: String,
        attributes: Map<String, String>,
    ): Boolean {
        // Only the first element decides; what follows the root (a second `gpx`, a stray tag) is read on.
        if (!isGpx) {
            if (name != "gpx") return false
            isGpx = true
        }
        val parent = path.lastOrNull()
        when (name) {
            "trkseg", "rte" -> {
                line = ArrayList()
            }

            "trkpt", "rtept" -> {
                if ((name == "trkpt" && parent == "trkseg") || (name == "rtept" && parent == "rte")) {
                    pointOf(attributes)?.let { line?.add(it) }
                }
            }

            "wpt" -> {
                if (parent == "gpx" && path.size == 1) {
                    waypoint = pointOf(attributes)
                    waypointName = null
                }
            }

            "name" -> {
                if (nameWanted(parent)) nameText = StringBuilder()
            }
        }
        path.add(name)
        return true
    }

    override fun text(text: String) {
        nameText?.append(text)
    }

    override fun end(name: String) {
        if (path.isEmpty()) return
        path.removeAt(path.lastIndex)
        val parent = path.lastOrNull()
        when (name) {
            "trkseg", "rte" -> {
                line?.takeIf { it.size >= 2 }?.let(lines::add)
                line = null
            }

            "wpt" -> {
                // Only the file's own: a waypoint inside another element's extensions is not one.
                if (parent != "gpx" || path.size != 1) return
                val point = waypoint
                if (point != null && waypoints.size < Gpx.MAX_WAYPOINTS) waypoints.add(Waypoint(waypointName, point))
                waypoint = null
                waypointName = null
            }

            "name" -> {
                val read = nameText?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                nameText = null
                if (read != null) {
                    if (parent == "wpt") {
                        if (waypointName == null) waypointName = read
                    } else if (parent == "metadata" || parent == "gpx") {
                        if (fileName == null) fileName = read
                    } else if (firstLineName == null) {
                        firstLineName = read
                    }
                }
            }
        }
    }

    /**
     * A `name` right in `metadata` (GPX 1.1), `gpx` (GPX 1.0), `trk` or `rte` names the file or a line;
     * one right in a waypoint being read names that waypoint.
     */
    private fun nameWanted(parent: String?): Boolean =
        when (parent) {
            "metadata" -> path.size == 2
            "gpx" -> path.size == 1
            "trk", "rte" -> true
            "wpt" -> waypoint != null && path.size == 2
            else -> false
        }

    private fun pointOf(attributes: Map<String, String>): GeoPoint? {
        val lat = attributes["lat"]?.trim()?.toDoubleOrNull() ?: return null
        val lon = attributes["lon"]?.trim()?.toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }
}

/** What [XmlScanner] reports, element by element; names without their namespace prefix. */
private interface XmlHandler {
    /** An element starts; false stops the scan. */
    fun start(
        name: String,
        attributes: Map<String, String>,
    ): Boolean

    /** Text inside the element open now, its entities decoded. */
    fun text(text: String)

    fun end(name: String)
}

/** Walks the elements of an XML text, forgiving: what it cannot read it skips. */
private class XmlScanner(
    private val text: String,
) {
    private var at = 0

    /** Reports every element to [handler]; false when [handler] stopped it (at the first element). */
    fun scan(handler: XmlHandler): Boolean {
        while (at < text.length) {
            val open = text.indexOf('<', at)
            if (open < 0) {
                handler.text(decode(text.substring(at)))
                return true
            }
            if (open > at) handler.text(decode(text.substring(at, open)))
            at = open
            when {
                text.startsWith("<!--", at) -> {
                    skipPast("-->")
                }

                text.startsWith("<![CDATA[", at) -> {
                    val end = text.indexOf("]]>", at + 9)
                    val stop = if (end < 0) text.length else end
                    handler.text(text.substring(at + 9, stop))
                    at = if (end < 0) text.length else end + 3
                }

                text.startsWith("<?", at) -> {
                    skipPast("?>")
                }

                text.startsWith("<!", at) -> {
                    skipDeclaration()
                }

                text.startsWith("</", at) -> {
                    val close = text.indexOf('>', at)
                    if (close < 0) return true
                    handler.end(localName(text.substring(at + 2, close).trim()))
                    at = close + 1
                }

                else -> {
                    if (!startTag(handler)) return false
                }
            }
        }
        return true
    }

    /** Reads `<name attr="value" …>` or `<name …/>` at [at]; false when [handler] stopped. */
    private fun startTag(handler: XmlHandler): Boolean {
        var i = at + 1
        val nameStart = i
        while (i < text.length && !text[i].isWhitespace() && text[i] != '>' && text[i] != '/') i++
        val name = localName(text.substring(nameStart, i))
        val attributes = HashMap<String, String>()
        var selfClosing = false
        while (i < text.length) {
            val c = text[i]
            when {
                c == '>' -> {
                    i++
                    break
                }

                c == '/' -> {
                    selfClosing = true
                    i++
                }

                c.isWhitespace() -> {
                    i++
                }

                else -> {
                    val keyStart = i
                    while (i < text.length && text[i] != '=' && text[i] != '>' && !text[i].isWhitespace() && text[i] != '/') i++
                    val key = localName(text.substring(keyStart, i))
                    while (i < text.length && text[i].isWhitespace()) i++
                    if (i < text.length && text[i] == '=') {
                        i++
                        while (i < text.length && text[i].isWhitespace()) i++
                        val quote = text.getOrNull(i)
                        if (quote == '"' || quote == '\'') {
                            val end = text.indexOf(quote, i + 1)
                            val stop = if (end < 0) text.length else end
                            attributes[key] = decode(text.substring(i + 1, stop))
                            i = if (end < 0) text.length else end + 1
                        }
                    }
                }
            }
        }
        at = i
        if (name.isEmpty()) return true
        if (!handler.start(name, attributes)) return false
        if (selfClosing) handler.end(name)
        return true
    }

    /** A `<!DOCTYPE …>`, whose internal subset in `[…]` may hold `>`. */
    private fun skipDeclaration() {
        var depth = 0
        var i = at + 2
        while (i < text.length) {
            when (text[i]) {
                '[' -> depth++
                ']' -> depth--
                '>' -> if (depth <= 0) break
            }
            i++
        }
        at = (i + 1).coerceAtMost(text.length)
    }

    private fun skipPast(end: String) {
        val found = text.indexOf(end, at)
        at = if (found < 0) text.length else found + end.length
    }

    private fun localName(name: String): String = name.substringAfterLast(':')
}

/** [text] with XML's entities and character references read: `&amp;`, `&#233;`, `&#xE9;`. */
private fun decode(text: String): String {
    if ('&' !in text) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        // Looked for within the longest entity only: a long text of `&` without `;` stays linear.
        val end = if (c == '&') entityEnd(text, i) else -1
        if (end < 0) {
            out.append(c)
            i++
            continue
        }
        val entity = text.substring(i + 1, end)
        val read =
            when {
                entity == "amp" -> "&"
                entity == "lt" -> "<"
                entity == "gt" -> ">"
                entity == "quot" -> "\""
                entity == "apos" -> "'"
                entity.startsWith("#x") || entity.startsWith("#X") -> entity.drop(2).toIntOrNull(16)?.let(::codePoint)
                entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let(::codePoint)
                else -> null
            }
        if (read == null) {
            out.append(c)
            i++
        } else {
            out.append(read)
            i = end + 1
        }
    }
    return out.toString()
}

/** Where the entity starting at [at] (`&`) ends (its `;`) within 10 characters, or -1. */
private fun entityEnd(
    text: String,
    at: Int,
): Int {
    val last = minOf(text.length - 1, at + 10)
    for (i in at + 1..last) if (text[i] == ';') return i
    return -1
}

/** The character of a Unicode code point, a surrogate pair beyond the first plane; null when there is none. */
private fun codePoint(code: Int): String? =
    when {
        code < 0 || code > 0x10FFFF || code in 0xD800..0xDFFF -> {
            null
        }

        code < 0x10000 -> {
            code.toChar().toString()
        }

        else -> {
            val v = code - 0x10000
            charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
        }
    }
