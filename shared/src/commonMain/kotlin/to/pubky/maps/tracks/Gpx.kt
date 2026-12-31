package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.osmIdFromUrl
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * A waypoint of a GPX file (`wpt`): a point the file marks, with its name and its [description]
 * (as [Gpx.waypointText] makes it) when it has them, and the OpenStreetMap place it is ([osm]) when
 * one of its links is that place's address (as Pubky Maps' own Collection files write it).
 */
data class Waypoint(
    val name: String?,
    val point: GeoPoint,
    val description: String? = null,
    val osm: OsmId? = null,
)

/** How far a track goes up and down along its lines, in metres; the gaps between them do not count. */
data class Climb(
    val up: Double,
    val down: Double,
)

/**
 * How high a track is along its length, for its chart: [heights] at [Gpx.PROFILE_SAMPLES] even steps
 * from its start to its end (the gaps between its lines do not count, as for its length), each the
 * mean of the heights read in that step, else the height between the points around it; and the
 * [lowest] and [highest] height read.
 */
data class ElevationProfile(
    val heights: List<Double>,
    val lowest: Double,
    val highest: Double,
)

/**
 * A track read from a GPX file: its name, its lines (each `trkseg` of its tracks and each of its
 * routes, `rte`), each of at least two points, and its [waypoints]. It has a line or a waypoint.
 * [climb] and [profile] are known when every line has a height (`ele`) at two of its points or more
 * (the profile also needs a length). [duration] is how long the lines took, known when each of them
 * has a time (`time`) at two of its points or more (as [Gpx.lineDuration] gives it); a file without times
 * (most planned routes) has none. [started] is the first time of its first line, known with [duration]
 * (the same check that its times are a recording's keeps out a wrong date). [waypointsInFile] is how
 * many waypoints the file has, more than [waypoints] when it has more than [Gpx.MAX_WAYPOINTS].
 * [copyright] is the file's own (GPX 1.1 `metadata/copyright`), so a copy cut from it keeps the credit.
 */
data class Track(
    val name: String?,
    val lines: List<List<GeoPoint>>,
    val waypoints: List<Waypoint> = emptyList(),
    val climb: Climb? = null,
    val profile: ElevationProfile? = null,
    val waypointsInFile: Int = waypoints.size,
    val duration: Duration? = null,
    val started: Instant? = null,
    val copyright: GpxCopyright? = null,
) {
    /** The length of all its lines, in metres; the gaps between them do not count. */
    val length: Double by lazy { lines.sumOf { line -> line.zipWithNext { a, b -> distanceMeters(a, b) }.sum() } }

    /** True when trimming 200 m from both ends still leaves a non-empty line outside the end circles. */
    val canTrimEnds: Boolean by lazy { canTrimGpxEnds(lines) }

    /**
     * How far along the track each point of each line is, in metres from its start (the gaps between
     * lines do not count): worked out once, so a drag along the profile finds its point by a search.
     */
    private val alongs: List<DoubleArray> by lazy {
        var along = 0.0
        lines.map { line ->
            DoubleArray(line.size) { i ->
                if (i > 0) along += distanceMeters(line[i - 1], line[i])
                along
            }
        }
    }

    /** The point [along] metres along its lines, each after the other; the last point past their length. */
    internal fun pointAlong(along: Double): GeoPoint {
        for ((index, line) in lines.withIndex()) {
            val at = alongs[index]
            if (along > at.last()) continue
            // The first point at or past [along]; the mark is between it and the one before.
            var low = 0
            var high = at.lastIndex
            while (low < high) {
                val mid = (low + high) / 2
                if (at[mid] < along) low = mid + 1 else high = mid
            }
            if (low == 0) return line[0]
            val a = line[low - 1]
            val b = line[low]
            val step = at[low] - at[low - 1]
            val t = if (step > 0.0) (along - at[low - 1]) / step else 0.0
            return GeoPoint(lat = a.lat + (b.lat - a.lat) * t, lon = a.lon + (b.lon - a.lon) * t)
        }
        return lines.last().last()
    }

    /** Every point of every line, and every waypoint's. */
    val points: List<GeoPoint> get() = lines.flatten() + waypoints.map { it.point }

    /** Returns a copy of this track running in the opposite direction (lines, climb and elevation profile reversed). */
    fun reversed(): Track {
        if (lines.isEmpty()) return this
        return copy(
            lines = lines.asReversed().map { it.asReversed() },
            climb = climb?.let { Climb(up = it.down, down = it.up) },
            profile = profile?.let { it.copy(heights = it.heights.asReversed()) },
        )
    }
}

/**
 * Reads GPX 1.0 and 1.1 files (GPS Exchange Format) as apps and devices write them: the points of
 * their tracks (`trk`/`trkseg`/`trkpt`) and routes (`rte`/`rtept`). The name is the file's own
 * (`metadata/name`, GPX 1.0's top `name`), else its first track's or route's; and its waypoints
 * (`wpt`), the first [MAX_WAYPOINTS] of them (and how many it has), with their names, descriptions (`desc`, else `cmt`)
 * and the OpenStreetMap place a link names (GPX 1.1's `link href`, GPX 1.0's `url`); its first `metadata/copyright`
 * that names an author (with its `year` and `license`);
 * the lines' heights (`ele`) give the [Track.climb] and their times (`time`) the [Track.duration]. A small reader of its own, as no XML parser is common to the app's platforms;
 * it reads what GPX uses (elements, attributes, entities, comments, CDATA) and skips the rest.
 */
object Gpx {
    /** The most waypoints read from one file; a file of more is shown with these, and its card says how many it has. */
    const val MAX_WAYPOINTS = 1000

    /**
     * How much a height has to change before it counts as going up or down, in metres. A recording's
     * GPS heights jitter by a few metres from point to point, which summed would add hundreds of
     * metres of climb to a flat ride; a planned route's heights (from a terrain model) change smoothly
     * and lose at most this much at each turn from up to down.
     */
    const val CLIMB_STEP = 5.0

    /**
     * How many heights a track's [ElevationProfile] has: one per 3 to 4 dp of a phone's card, a line
     * that looks smooth, and a mean over a long recording's 1,000 points each.
     */
    const val PROFILE_SAMPLES = 100

    /**
     * The longest waypoint description kept, in characters: a page of text, where a description is
     * a line or a paragraph (a place's summary, a cache's hint); the rest is cut at a word.
     */
    const val MAX_DESCRIPTION = 2_000

    /**
     * The most of a waypoint description's text (with its HTML) read, in characters; the rest is not
     * read. HTML's tags and spaces can be many times its text, so its first [MAX_DESCRIPTION] characters
     * are in it, and a description of megabytes does not keep the file from opening.
     */
    const val MAX_DESCRIPTION_READ = 32 * MAX_DESCRIPTION

    /** Heights outside this range (metres) are no height on Earth: a wrong value, left out. */
    private val EARTH_HEIGHTS = -500.0..9_000.0

    /** [text] of an `ele` element as a height, or null when it is none. */
    internal fun height(text: String): Double? = text.trim().toDoubleOrNull()?.takeIf { it in EARTH_HEIGHTS }

    /**
     * The longest one line of a track may take. A line is recorded in one go (a device starts a new
     * segment when it stops recording); a span longer than this is a wrong date (a GPS receiver's
     * first fix, a clock not yet set), not a walk.
     */
    val LONGEST_LINE = 7.days

    /**
     * [text] of a `time` element as an instant: an XML date and time (`2026-11-30T09:12:33Z`, with a
     * fraction of a second or an offset such as `+01:00`); one without an offset is read as UTC, so
     * the times of one file still count the time between them. Null when it is none.
     */
    internal fun time(text: String): Instant? {
        val trimmed = text.trim()
        val clock = trimmed.indexOfFirst { it == 'T' || it == 't' }
        if (clock < 0) return null
        // Parsed once: a failed parse throws, which costs far more than a read one over a large file.
        val zoned = trimmed.substring(clock + 1).any { it == 'Z' || it == 'z' || it == '+' || it == '-' }
        return parseInstant(if (zoned) trimmed else trimmed + "Z")
    }

    private fun parseInstant(text: String): Instant? =
        try {
            Instant.parse(text)
        } catch (_: IllegalArgumentException) {
            null
        }

    /**
     * How long one line took, from the first time read on its points to the last: null when it has
     * none or one, or when the last is not after the first or more than [LONGEST_LINE] after it.
     */
    internal fun lineDuration(
        first: Instant?,
        last: Instant?,
        times: Int,
    ): Duration? {
        if (first == null || last == null || times < 2) return null
        return (last - first).takeIf { it.isPositive() && it <= LONGEST_LINE }
    }

    /**
     * The climb of one line from its points' [heights] in order (a point without one left out): a
     * height counts once it is [CLIMB_STEP] or more above or below the last one counted.
     */
    internal fun climbOf(heights: List<Double>): Climb {
        var up = 0.0
        var down = 0.0
        var last = heights.firstOrNull() ?: return Climb(0.0, 0.0)
        for (height in heights) {
            val change = height - last
            if (change >= CLIMB_STEP) {
                up += change
                last = height
            } else if (change <= -CLIMB_STEP) {
                down -= change
                last = height
            }
        }
        return Climb(up, down)
    }

    /**
     * The profile of a track [length] metres long whose heights are [heights], read at [at] metres
     * along it (in order), or null with fewer than two heights or no length.
     */
    internal fun profileOf(
        at: List<Double>,
        heights: List<Double>,
        length: Double,
    ): ElevationProfile? {
        if (heights.size < 2 || length <= 0.0) return null
        val step = length / PROFILE_SAMPLES
        val samples = ArrayList<Double>(PROFILE_SAMPLES)
        // The first height not in a step yet; the last step takes what is left (a rounding's few
        // millimetres past the length).
        var next = 0
        for (sample in 0 until PROFILE_SAMPLES) {
            val end = if (sample == PROFILE_SAMPLES - 1) Double.POSITIVE_INFINITY else step * (sample + 1)
            var sum = 0.0
            var count = 0
            while (next < at.size && at[next] < end) {
                sum += heights[next]
                count++
                next++
            }
            samples += if (count > 0) sum / count else heightAt(at, heights, step * (sample + 0.5), next)
        }
        return ElevationProfile(samples, heights.min(), heights.max())
    }

    /**
     * The height [distance] metres along, in a step with no height read: between the last height
     * before it and the first after it ([after], its index), or the nearest one at either end.
     */
    private fun heightAt(
        at: List<Double>,
        heights: List<Double>,
        distance: Double,
        after: Int,
    ): Double {
        if (after == 0) return heights.first()
        if (after >= at.size) return heights.last()
        val from = at[after - 1]
        val to = at[after]
        val share = if (to > from) ((distance - from) / (to - from)).coerceIn(0.0, 1.0) else 0.0
        return heights[after - 1] + share * (heights[after] - heights[after - 1])
    }

    /** Whether [tag] is a tag of the HTML that descriptions use. */
    internal fun isHtmlTag(tag: String): Boolean = HTML_TAG.matches(tag)

    /**
     * Whether [fragment] (starting with `<`, with no `>` after it) is the cut prefix of an HTML tag
     * that [HTML_TAG] drops (`<`, `</`, `<s`, `<span class="x"`, `</sp`, `<br/`): dropped at the
     * [MAX_DESCRIPTION_READ] cut so escaped or CDATA HTML never leaves a trailing `<s` fragment.
     */
    internal fun isIncompleteHtmlTag(fragment: String): Boolean {
        if (!fragment.startsWith('<')) return false
        if (fragment == "<" || fragment == "</") return true
        val start = if (fragment.startsWith("</")) 2 else 1
        var end = start
        while (end < fragment.length && fragment[end].isLetterOrDigit()) end++
        if (end == start) return false
        val name = fragment.substring(start, end).lowercase()
        if (end == fragment.length) return HTML_TAG_NAMES.any { it.startsWith(name) }
        return name in HTML_TAG_NAMES && (fragment[end].isWhitespace() || (fragment[end] == '/' && end + 1 == fragment.length))
    }

    /**
     * A waypoint's description as its page shows it, from the [text] of its `desc` or `cmt`, or null
     * when it says nothing. Some apps write HTML there: its tags are dropped (a line break, paragraph,
     * list item, quote or table row ends a line; table cells are apart by a space). HTML's common entities
     * read as their characters, also in a text without tags. Spaces in a line are one, blank lines
     * between paragraphs at most one, and a text longer than [MAX_DESCRIPTION] is cut at a word, with "…".
     */
    internal fun waypointText(text: String): String? {
        val plain =
            if (HTML_TAG.containsMatchIn(text)) {
                val marked =
                    text
                        .replace(BLOCK_MARK.toString(), "")
                        .replace(CELL_MARK.toString(), "")
                        .replace(HTML_LINE_BREAK, "\n")
                        .replace(HTML_BLOCK_EDGE, BLOCK_MARK.toString())
                        .replace(HTML_CELL_EDGE, CELL_MARK.toString())
                // Before the other tags go: only the spaces right before a cell tag go with it.
                breakBeforeBlocks(cellsApart(marked).replace(HTML_TAG, ""))
            } else {
                text
            }
        val lines = htmlEntitiesRead(plain).lines().map { it.replace(SPACES, " ").trim() }
        val kept = ArrayList<String>()
        for (line in lines) {
            if (line.isNotEmpty() || kept.lastOrNull()?.isNotEmpty() == true) kept += line
        }
        val joined = kept.joinToString("\n").trim()
        if (joined.isEmpty()) return null
        if (joined.length <= MAX_DESCRIPTION) return joined
        val cut = joined.take(MAX_DESCRIPTION)
        // A word that ends right at the limit stays; else the cut goes back to the last space, or, with
        // none in the second half, stays where it is but not inside a character (an emoji, a flag, an accent).
        val word = if (joined[MAX_DESCRIPTION].isWhitespace()) MAX_DESCRIPTION else cut.lastIndexOfAny(charArrayOf(' ', '\n'))
        val shown = if (word > MAX_DESCRIPTION / 2) cut.take(word) else joined.take(cutEnd(joined, MAX_DESCRIPTION))
        return shown.trimEnd() + "…"
    }

    private val HTML_TAG_NAMES =
        setOf(
            "a",
            "b",
            "i",
            "u",
            "s",
            "q",
            "em",
            "strong",
            "small",
            "big",
            "font",
            "span",
            "sup",
            "sub",
            "mark",
            "abbr",
            "del",
            "ins",
            "strike",
            "tt",
            "nobr",
            "wbr",
            "p",
            "br",
            "hr",
            "div",
            "center",
            "blockquote",
            "pre",
            "code",
            "ul",
            "ol",
            "li",
            "dl",
            "dt",
            "dd",
            "h1",
            "h2",
            "h3",
            "h4",
            "h5",
            "h6",
            "table",
            "caption",
            "thead",
            "tbody",
            "tfoot",
            "tr",
            "td",
            "th",
            "col",
            "colgroup",
            "section",
            "article",
            "figure",
            "figcaption",
            "img",
        )

    /**
     * A tag of the HTML that descriptions use (text, links, lists, tables, sections, images), to its
     * `>`; other text in angle brackets ("<since 1875>", "3 < 5") is none.
     */
    private val HTML_TAG =
        Regex(
            "</?(?:${HTML_TAG_NAMES.joinToString("|")})(?:\\s[^<>]*)?/?>",
            RegexOption.IGNORE_CASE,
        )

    /** A line break, with the line break the file may have after it, so it ends one line, not two. */
    private val HTML_LINE_BREAK = Regex("<br(?:\\s[^<>]*)?/?>[ \t]*\r?\n?", RegexOption.IGNORE_CASE)

    /**
     * The start or end of a paragraph, block, list, list item, heading, quote, table, table row, section
     * or a rule, with the line break the file may have after it: it starts a line when text is before it
     * on its line, so "Intro<p>More" and "<li>One<li>Two" (with no end tags) are two lines, and an empty
     * paragraph ("<p></p>") adds no blank line.
     */
    private val HTML_BLOCK_EDGE =
        Regex(
            "</?(?:p|div|center|blockquote|ul|ol|li|dl|dt|dd|h[1-6]|hr|table|caption|tr|" +
                "section|article|figure|figcaption)(?:\\s[^<>]*)?/?>[ \t]*\r?\n?",
            RegexOption.IGNORE_CASE,
        )

    /**
     * The start or end of a table cell with the spaces and line breaks after it; [cellsApart] drops those
     * before it. It starts at its `<`: a pattern that starts with spaces would try each space of a long
     * run again from the next one, a time that grows with the square of the run.
     */
    private val HTML_CELL_EDGE = Regex("</?t[dh](?:\\s[^<>]*)?/?>\\s*", RegexOption.IGNORE_CASE)

    /** Where a block started or ended in a text whose tags are dropped, until [breakBeforeBlocks] reads it. */
    private const val BLOCK_MARK = '\u0000'

    /** Where a table cell started or ended in a text whose tags are dropped, until [cellsApart] reads it. */
    private const val CELL_MARK = '\u0001'

    /**
     * [text] with each [CELL_MARK] and the spaces and line breaks before it one space, so the cells of a
     * row are apart by a space, also when the file has each on a line of its own. One pass: a character
     * is dropped at most once.
     */
    private fun cellsApart(text: String): String {
        if (CELL_MARK !in text) return text
        return buildString {
            for (c in text) {
                if (c == CELL_MARK) {
                    while (isNotEmpty() && last() in REGEX_SPACES) setLength(length - 1)
                    append(' ')
                } else {
                    append(c)
                }
            }
        }
    }

    /** The characters that `\s` matches in [HTML_CELL_EDGE]. */
    private const val REGEX_SPACES = " \t\n\u000B\u000C\r"

    /** [text] with each [BLOCK_MARK] a new line when text is before it on its line, else nothing. */
    private fun breakBeforeBlocks(text: String): String =
        buildString {
            var lineHasText = false
            for (c in text) {
                when {
                    c == BLOCK_MARK -> {
                        if (lineHasText) append('\n')
                        lineHasText = false
                    }

                    c == '\n' -> {
                        append(c)
                        lineHasText = false
                    }

                    else -> {
                        append(c)
                        if (!c.isWhitespace()) lineHasText = true
                    }
                }
            }
        }

    /**
     * [text] with HTML's entities read in one pass, so "&amp;lt;" reads "&lt;": the named ones of
     * [HTML_ENTITIES] (XML's five and `&nbsp;` in any case) and numeric references (`&#233;`, `&#xE9;`).
     * An unknown name, a reference to a control character or to no character stays as written.
     */
    private fun htmlEntitiesRead(text: String): String {
        if ('&' !in text) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val end = if (text[i] == '&') entityEnd(text, i) else -1
            val read = if (end < 0) null else htmlEntity(text.substring(i + 1, end))
            if (read == null) {
                out.append(text[i])
                i++
            } else {
                out.append(read)
                i = end + 1
            }
        }
        return out.toString()
    }

    /** The character the entity [name] (between `&` and `;`) stands for, or null. */
    private fun htmlEntity(name: String): String? =
        when {
            name.startsWith("#x") || name.startsWith("#X") -> name.drop(2).htmlNumber(16)?.let(::htmlCharacter)
            name.startsWith("#") -> name.drop(1).htmlNumber(10)?.let(::htmlCharacter)
            else -> HTML_ENTITIES[name] ?: name.lowercase().takeIf { it in ANY_CASE_ENTITIES }?.let(HTML_ENTITIES::get)
        }

    /** The number of a numeric reference's digits in [radix]; null when one is no digit (no sign, as browsers read it). */
    private fun String.htmlNumber(radix: Int): Int? =
        takeIf { it.isNotEmpty() && it.all { c -> c.digitToIntOrNull(radix) != null } }?.toIntOrNull(radix)

    /**
     * The character of a numeric reference: 128 to 159 as Windows-1252 has them (`&#146;` is "’"), as
     * browsers read them; null for another control character than a tab or a line break.
     */
    private fun htmlCharacter(code: Int): String? =
        when {
            code in 0x80..0x9F -> WINDOWS_1252[code - 0x80].takeIf { it != ' ' }?.toString()
            (code < 0x20 && code != 0x09 && code != 0x0A && code != 0x0D) || code == 0x7F -> null
            else -> codePoint(code)
        }

    /** Windows-1252's characters for 128 to 159, a space where it has none. */
    private const val WINDOWS_1252 = "€ ‚ƒ„…†‡ˆ‰Š‹Œ Ž  ‘’“”•–—˜™š›œ žŸ"

    /** The named entities read in any case, as HTML writers vary them ("&NBSP;", "&AMP;"). */
    private val ANY_CASE_ENTITIES = setOf("amp", "lt", "gt", "quot", "apos", "nbsp")

    /**
     * The named entities an HTML text uses: XML's five, Latin-1's (`&nbsp;` to `&yuml;`, U+00A0 to
     * U+00FF, as HTML 4 named them), HTML 4's names of Windows-1252's other characters ("œ", "‰", "‹") and
     * common typography (dashes, quotes, "…", "€", "•", "™").
     */
    private val HTML_ENTITIES: Map<String, String> =
        buildMap {
            put("amp", "&")
            put("lt", "<")
            put("gt", ">")
            put("quot", "\"")
            put("apos", "'")
            LATIN_1_ENTITIES.split(' ').forEachIndexed { at, entity -> put(entity, (0xA0 + at).toChar().toString()) }
            put("OElig", "Œ")
            put("oelig", "œ")
            put("Scaron", "Š")
            put("scaron", "š")
            put("Yuml", "Ÿ")
            put("fnof", "ƒ")
            put("circ", "ˆ")
            put("tilde", "˜")
            put("dagger", "†")
            put("Dagger", "‡")
            put("permil", "‰")
            put("lsaquo", "‹")
            put("rsaquo", "›")
            put("ndash", "–")
            put("mdash", "—")
            put("lsquo", "‘")
            put("rsquo", "’")
            put("sbquo", "‚")
            put("ldquo", "“")
            put("rdquo", "”")
            put("bdquo", "„")
            put("hellip", "…")
            put("bull", "•")
            put("euro", "€")
            put("trade", "™")
        }

    /** HTML 4's names of U+00A0 to U+00FF, in their order. */
    private const val LATIN_1_ENTITIES =
        "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr " +
            "deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest " +
            "Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml " +
            "ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig " +
            "agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml " +
            "eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"

    /**
     * Cleans [raw] for a GPX 1.1 `metadata/copyright/@author`: drops XML-disallowed control
     * characters and returns null when blank.
     */
    internal fun validCopyrightAuthor(raw: String?): String? {
        if (raw == null) return null
        val cleaned =
            buildString(raw.length) {
                for (c in raw) {
                    if (c == '\t' || c == '\n' || c == '\r' || c >= ' ') append(c)
                }
            }.trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    /**
     * [raw] trimmed when it is a valid GPX 1.1 `xsd:gYear` (four or more digits, optional leading
     * `-`, optional `Z` or `±HH:MM` zone, never year `0000`), else null.
     */
    internal fun validCopyrightYear(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!GPX_YEAR.matches(trimmed)) return null
        val digits =
            trimmed
                .trimStart('-')
                .substringBefore('Z')
                .substringBefore('+')
                .substringBefore('-')
        if (digits.all { it == '0' }) return null
        return trimmed
    }

    /**
     * [raw] trimmed when it is a valid GPX 1.1 `xsd:anyURI` (no whitespace, control characters,
     * disallowed URI punctuation, broken `%` escapes, or unsafe schemes, and a non-empty host on
     * `http`/`https`), else null.
     */
    internal fun validCopyrightLicense(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        var i = 0
        while (i < trimmed.length) {
            val c = trimmed[i]
            if (c <= ' ' || c.isWhitespace() || c == '\u007F' || c in '\u0080'..'\u009F' || c in INVALID_URI_CHARS) {
                return null
            }
            if (c == '%') {
                if (i + 2 >= trimmed.length || !isHexDigit(trimmed[i + 1]) || !isHexDigit(trimmed[i + 2])) {
                    return null
                }
                i += 3
                continue
            }
            i++
        }
        val sep = trimmed.indexOfAny(charArrayOf(':', '/', '?', '#'))
        if (sep >= 0 && trimmed[sep] == ':') {
            val scheme = trimmed.substring(0, sep)
            if (!URI_SCHEME.matches(scheme)) return null
            val lowerScheme = scheme.lowercase()
            if (lowerScheme in DISALLOWED_LICENSE_SCHEMES) return null
            if (lowerScheme == "http" || lowerScheme == "https") {
                val rest = trimmed.substring(sep + 1)
                if (!rest.startsWith("//")) return null
                val authority =
                    rest
                        .substring(2)
                        .substringBefore('/')
                        .substringBefore('?')
                        .substringBefore('#')
                val afterUser = authority.substringAfter('@')
                val hostValid =
                    if (afterUser.startsWith('[')) {
                        afterUser.indexOf(']') > 1
                    } else {
                        afterUser.substringBefore(':').isNotEmpty()
                    }
                if (!hostValid) return null
            }
        }
        return trimmed
    }

    private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private val GPX_YEAR = Regex("""-?(?:[1-9][0-9]{3,}|0[0-9]{3})(?:Z|[+-](?:0[0-9]|1[0-3]):[0-5][0-9]|[+-]14:00)?""")
    private const val INVALID_URI_CHARS = "<>\"{}|\\^`"
    private val URI_SCHEME = Regex("""[A-Za-z][A-Za-z0-9+.-]*""")
    private val DISALLOWED_LICENSE_SCHEMES = setOf("javascript", "vbscript", "data", "file")

    private val SPACES = Regex("[ \t\u00A0]+")

    /**
     * The track in [text], or null when it is no GPX file (its first element is not `gpx`) or it has
     * neither a line of two points nor a waypoint. A point outside the world's coordinates is left out.
     */
    fun read(text: String): Track? {
        val scanner = XmlScanner(text)
        val reader = GpxReader()
        if (!scanner.scan(reader)) return null
        return reader.track()
    }

    /**
     * Returns [rawGpx] with [title] inserted as the file's `<name>` when [rawGpx] parses as GPX
     * without a name, keeping all existing points, heights, timestamps, extensions and waypoints
     * unchanged. Returns [rawGpx] untouched when it already has a name, is not GPX, or [title] is blank.
     */
    internal fun insertTitleIfUnnamed(
        rawGpx: String,
        title: String,
    ): String {
        val cleanTitle = title.trim().ifEmpty { return rawGpx }
        val escaped = GpxWriter.escaped(cleanTitle).trim()
        if (escaped.isEmpty()) return rawGpx
        val scanner = XmlScanner(rawGpx)
        val reader = GpxReader()
        val finder = NamePlacementScanner(scanner)
        val combined =
            object : XmlHandler {
                override fun start(
                    name: String,
                    attributes: Map<String, String>,
                ): Boolean = reader.start(name, attributes) && finder.start(name, attributes)

                override fun text(text: String) {
                    reader.text(text)
                    finder.text(text)
                }

                override fun end(name: String) {
                    reader.end(name)
                    finder.end(name)
                }
            }
        if (!scanner.scan(combined)) return rawGpx
        val parsed = reader.track() ?: return rawGpx
        if (parsed.name != null) return rawGpx
        return finder.apply(rawGpx, escaped)
    }
}

private const val GPX_10_NAMESPACE = "http://www.topografix.com/GPX/1/0"

/** Tracks the open element path with case-insensitive fallback matching for closing tags. */
private class XmlElementStack {
    val path = ArrayList<String>()
    private val openByName = HashMap<String, Int>()
    private val openByLowerName = HashMap<String, Int>()

    fun push(name: String) {
        path.add(name)
        openByName[name] = (openByName[name] ?: 0) + 1
        name.lowercase().let { openByLowerName[it] = (openByLowerName[it] ?: 0) + 1 }
    }

    inline fun popTo(
        name: String,
        onPop: (closedName: String, parent: String?) -> Unit,
    ): Boolean {
        val lower = name.lowercase()
        val open =
            when {
                (openByName[name] ?: 0) > 0 -> path.lastIndexOf(name)
                (openByLowerName[lower] ?: 0) > 0 -> path.indexOfLast { it.lowercase() == lower }
                else -> -1
            }
        if (open < 0) return false
        while (path.size > open) {
            val closed = path.removeAt(path.lastIndex)
            openByName[closed] = (openByName[closed] ?: 1) - 1
            closed.lowercase().let { openByLowerName[it] = (openByLowerName[it] ?: 1) - 1 }
            onPop(closed, path.lastOrNull())
        }
        return true
    }
}

/** Finds where a missing file-level `<name>` belongs inside the first root `<gpx>` element. */
private class NamePlacementScanner(
    private val scanner: XmlScanner,
) : XmlHandler {
    private val stack = XmlElementStack()
    private var sawRoot = false
    private var finishedRoot = false
    private var gpxTagEnd = -1
    private var gpxSelfClosing = false
    private var gpxPrefix = ""
    private var isGpx10 = false
    private var metadataTagStart = -1
    private var metadataTagEnd = -1
    private var metadataRawName = ""
    private var metadataSelfClosing = false
    private var metadataSelfClosingSlash = -1
    private var metadataPrefix = ""
    private var emptyNameStart = -1
    private var emptyNameEnd = -1
    private var emptyNamePrefix = ""
    private var candidateNameStart = -1
    private var candidateNamePrefix = ""
    private var candidateNameDepth = -1
    private var candidateNameText: StringBuilder? = null

    override fun start(
        name: String,
        attributes: Map<String, String>,
    ): Boolean {
        if (finishedRoot) return true
        if (!sawRoot) {
            if (name != "gpx") return false
            sawRoot = true
            gpxTagEnd = scanner.tagEnd
            gpxSelfClosing = scanner.tagSelfClosing
            gpxPrefix = prefixOf(scanner.tagRawName)
            val ns = if (gpxPrefix.isEmpty()) attributes["xmlns"] else attributes[gpxPrefix]
            isGpx10 = attributes["version"]?.trim() == "1.0" || ns?.trim() == GPX_10_NAMESPACE
        } else if (!isGpx10 && stack.path.size == 1 && stack.path[0] == "gpx" && name == "metadata" && metadataTagStart < 0) {
            metadataTagStart = scanner.tagStart
            metadataTagEnd = scanner.tagEnd
            metadataRawName = scanner.tagRawName
            metadataSelfClosing = scanner.tagSelfClosing
            metadataSelfClosingSlash = scanner.tagSelfClosingSlash
            metadataPrefix = prefixOf(scanner.tagRawName)
        } else if (emptyNameStart < 0 && name == "name") {
            val inContainer =
                (isGpx10 && stack.path.size == 1 && stack.path[0] == "gpx") ||
                    (!isGpx10 && stack.path.size == 2 && stack.path[0] == "gpx" && stack.path[1] == "metadata")
            if (inContainer) {
                candidateNameStart = scanner.tagStart
                candidateNamePrefix = prefixOf(scanner.tagRawName)
                candidateNameDepth = stack.path.size + 1
                candidateNameText = StringBuilder()
            }
        }
        stack.push(name)
        return true
    }

    override fun text(text: String) {
        if (!finishedRoot) candidateNameText?.append(text)
    }

    override fun end(name: String) {
        if (finishedRoot) return
        stack.popTo(name) { closed, _ ->
            if (closed == "name" && candidateNameStart >= 0 && stack.path.size + 1 == candidateNameDepth) {
                val explicitClose = name.equals("name", ignoreCase = true) && scanner.tagEnd > candidateNameStart
                if (explicitClose && candidateNameText?.toString()?.isBlank() == true && emptyNameStart < 0) {
                    emptyNameStart = candidateNameStart
                    emptyNameEnd = scanner.tagEnd
                    emptyNamePrefix = candidateNamePrefix
                }
                candidateNameStart = -1
                candidateNameDepth = -1
                candidateNameText = null
            }
        }
        if (sawRoot && stack.path.isEmpty()) finishedRoot = true
    }

    fun apply(
        rawGpx: String,
        escapedTitle: String,
    ): String {
        if (emptyNameStart >= 0) {
            val p = prefixColon(emptyNamePrefix)
            return rawGpx.substring(0, emptyNameStart) +
                "<${p}name>$escapedTitle</${p}name>" +
                rawGpx.substring(emptyNameEnd)
        }
        if (!isGpx10 && metadataTagStart >= 0) {
            val p = prefixColon(metadataPrefix)
            val nl = newlineAt(rawGpx, metadataTagEnd)
            return if (metadataSelfClosing && metadataSelfClosingSlash > metadataTagStart) {
                val openPart = rawGpx.substring(metadataTagStart, metadataSelfClosingSlash).trimEnd()
                val body =
                    if (nl != null) {
                        ">$nl    <${p}name>$escapedTitle</${p}name>$nl  </$metadataRawName>"
                    } else {
                        "><${p}name>$escapedTitle</${p}name></$metadataRawName>"
                    }
                rawGpx.substring(0, metadataTagStart) + openPart + body + rawGpx.substring(metadataTagEnd)
            } else {
                val insert = if (nl != null) "$nl    <${p}name>$escapedTitle</${p}name>" else "<${p}name>$escapedTitle</${p}name>"
                rawGpx.substring(0, metadataTagEnd) + insert + rawGpx.substring(metadataTagEnd)
            }
        }
        if (gpxTagEnd >= 0 && !gpxSelfClosing) {
            val p = prefixColon(gpxPrefix)
            val nl = newlineAt(rawGpx, gpxTagEnd)
            val insert =
                when {
                    isGpx10 && nl != null -> "$nl  <${p}name>$escapedTitle</${p}name>"
                    isGpx10 -> "<${p}name>$escapedTitle</${p}name>"
                    nl != null -> "$nl  <${p}metadata>$nl    <${p}name>$escapedTitle</${p}name>$nl  </${p}metadata>"
                    else -> "<${p}metadata><${p}name>$escapedTitle</${p}name></${p}metadata>"
                }
            return rawGpx.substring(0, gpxTagEnd) + insert + rawGpx.substring(gpxTagEnd)
        }
        return rawGpx
    }

    private fun prefixOf(rawName: String): String {
        val colon = rawName.indexOf(':')
        return if (colon > 0) rawName.substring(0, colon) else ""
    }

    private fun prefixColon(prefix: String): String = if (prefix.isEmpty()) "" else "$prefix:"

    private fun newlineAt(
        text: String,
        index: Int,
    ): String? =
        when {
            text.startsWith("\r\n", index) -> "\r\n"
            text.startsWith("\n", index) -> "\n"
            else -> null
        }
}

/** Builds a [Track] from the elements [XmlScanner] finds. */
private class GpxReader : XmlHandler {
    private val stack = XmlElementStack()
    private val path: List<String> get() = stack.path
    private val lines = ArrayList<List<GeoPoint>>()
    private var line: MutableList<GeoPoint>? = null

    /** The heights of [line]'s points read so far; [climb] summed over the lines kept, null once one has too few. */
    private var heights = ArrayList<Double>()

    /** For each of [heights], the index in [line] of the point it is the height of. */
    private var heightPoints = ArrayList<Int>()
    private var climb: Climb? = Climb(0.0, 0.0)

    /**
     * The heights of the lines kept and how far along the track (in metres, the gaps not counted)
     * each was read, for the profile; emptied once [climb] is null. [lengthKept]: the lines' length.
     */
    private val profileAt = ArrayList<Double>()
    private val profileHeights = ArrayList<Double>()
    private var lengthKept = 0.0

    /**
     * Where in the path the line's point being read is (its index), while it was kept: an `ele` and
     * a `time` right in it are its height and its time. Null otherwise.
     */
    private var keptPointAt: Int? = null
    private var heightText: StringBuilder? = null

    /** Whether the kept point being read has had its `ele`, its `time`: its first of each is its own. */
    private var pointHeightRead = false
    private var pointTimeRead = false

    /**
     * The first and the last time read on [line]'s points, and how many; [duration] summed over the
     * lines kept, null once one has no duration ([Gpx.lineDuration]); [started] the first time of the
     * first line kept.
     */
    private var firstTime: Instant? = null
    private var lastTime: Instant? = null
    private var times = 0
    private var duration: Duration? = Duration.ZERO
    private var started: Instant? = null
    private var timeText: StringBuilder? = null
    private val waypoints = ArrayList<Waypoint>()

    /** How many waypoints with a point the file has, those past [Gpx.MAX_WAYPOINTS] too. */
    private var waypointsInFile = 0

    /**
     * The point of the waypoint open now (null: none, or one without a point), its name read so far,
     * and its `desc` and `cmt` (each its first) once read; [waypointText] is the one being read.
     */
    private var waypoint: GeoPoint? = null
    private var waypointName: String? = null
    private var waypointDesc: String? = null
    private var waypointComment: String? = null
    private var waypointText: StringBuilder? = null
    private var waypointTextFull = false

    /** The OpenStreetMap place of the waypoint open now: its first link that names one. [urlText]: a GPX 1.0 `url` being read. */
    private var waypointOsm: OsmId? = null
    private var urlText: StringBuilder? = null
    private var fileName: String? = null
    private var firstLineName: String? = null
    private var nameText: StringBuilder? = null
    private var isGpx = false
    private var finishedRoot = false

    /**
     * The file's first `metadata/copyright` that names an author, once read ([copyright]); [copyrightAuthor]
     * is the author of the one open, [copyrightPart] the `year` or `license` right in it being read.
     */
    private var copyrightOpen = false
    private var copyrightAuthor: String? = null
    private var copyrightYear: String? = null
    private var copyrightLicense: String? = null
    private var copyrightPart: StringBuilder? = null
    private var copyright: GpxCopyright? = null

    fun track(): Track? {
        if (!isGpx || (lines.isEmpty() && waypoints.isEmpty())) return null
        return Track(
            name = fileName ?: firstLineName,
            lines = lines,
            waypoints = waypoints,
            climb = climb.takeIf { lines.isNotEmpty() },
            profile = if (climb != null && lines.isNotEmpty()) Gpx.profileOf(profileAt, profileHeights, lengthKept) else null,
            waypointsInFile = waypointsInFile,
            duration = duration.takeIf { lines.isNotEmpty() },
            started = started.takeIf { duration != null },
            copyright = copyright,
        ).also { it.canTrimEnds }
    }

    /**
     * Adds the heights of [kept], a line just kept, to the profile at how far along the track each
     * point is; once a line has too few heights for the [climb], the profile is none and is let go.
     */
    private fun addToProfile(kept: List<GeoPoint>) {
        if (climb == null) {
            profileAt.clear()
            profileHeights.clear()
            return
        }
        var along = lengthKept
        var point = 0
        for (i in heights.indices) {
            while (point < heightPoints[i]) {
                along += distanceMeters(kept[point], kept[point + 1])
                point++
            }
            profileAt.add(along)
            profileHeights.add(heights[i])
        }
        lengthKept += kept.zipWithNext { a, b -> distanceMeters(a, b) }.sum()
    }

    override fun start(
        name: String,
        attributes: Map<String, String>,
    ): Boolean {
        // Only the first element decides; once the root `</gpx>` closes, file-level metadata and
        // waypoints stop so trailing markup cannot spoof them, while trailing `<gpx>` tracks still read.
        if (!isGpx) {
            if (name != "gpx") return false
            isGpx = true
        }
        val parent = path.lastOrNull()
        when (name) {
            "trkseg", "rte" -> {
                if (path.firstOrNull() == "gpx") {
                    line = ArrayList()
                    heights = ArrayList()
                    heightPoints = ArrayList()
                    firstTime = null
                    lastTime = null
                    times = 0
                }
            }

            "trkpt", "rtept" -> {
                if ((name == "trkpt" && parent == "trkseg") || (name == "rtept" && parent == "rte")) {
                    val point = pointOf(attributes)
                    val kept = line
                    keptPointAt = if (point != null && kept != null) path.size else null
                    pointHeightRead = false
                    pointTimeRead = false
                    if (point != null) kept?.add(point)
                }
            }

            "ele" -> {
                // Only right in the kept point: a point inside its extensions is none of the line's.
                if (keptPointAt != null && keptPointAt == path.size - 1 && !pointHeightRead) heightText = StringBuilder()
            }

            "time" -> {
                // As for its height: only right in the kept point, and its first.
                if (keptPointAt != null && keptPointAt == path.size - 1 && !pointTimeRead) timeText = StringBuilder()
            }

            "wpt" -> {
                if (!finishedRoot && parent == "gpx" && path.size == 1) {
                    waypoint = pointOf(attributes)
                    waypointName = null
                    waypointDesc = null
                    waypointComment = null
                    waypointOsm = null
                }
            }

            "link" -> {
                // Only right in a waypoint being read, as for its description; GPX 1.1 puts the address in `href`.
                if (inWaypointRead(parent) && waypointOsm == null) waypointOsm = attributes["href"]?.let(::osmIdFromUrl)
            }

            "url" -> {
                // GPX 1.0 has the address as the element's text.
                if (inWaypointRead(parent) && waypointOsm == null) urlText = StringBuilder()
            }

            "desc", "cmt" -> {
                // Only right in a waypoint being read: a description in its extensions is another thing's.
                // Past the waypoints kept, nothing is read.
                if (inWaypointRead(parent)) {
                    waypointText = StringBuilder()
                    waypointTextFull = false
                }
            }

            "name" -> {
                if (nameWanted(parent)) nameText = StringBuilder()
            }

            "copyright" -> {
                // The file's own, right in the first `<gpx>`'s metadata; trailing or nested ones are ignored.
                if (!finishedRoot && parent == "metadata" && path.size == 2 && path.firstOrNull() == "gpx" && copyright == null) {
                    copyrightOpen = true
                    copyrightAuthor = Gpx.validCopyrightAuthor(attributes["author"])
                    copyrightYear = null
                    copyrightLicense = null
                }
            }

            "year", "license" -> {
                if (copyrightOpen && parent == "copyright" && path.size == 3 && path.firstOrNull() == "gpx") {
                    copyrightPart = StringBuilder()
                }
            }
        }
        // Some apps write a description's HTML as markup, not as text: it reads as the HTML it is.
        waypointText?.let { if (path.size > 2) appendHtmlTag(it, "<$name>") }
        stack.push(name)
        return true
    }

    /**
     * Adds [tag] to a description being read when it is HTML that descriptions use; another element
     * adds nothing. Only whole tags are appended so the cap never leaves a broken fragment like `<spa`.
     */
    private fun appendHtmlTag(
        text: StringBuilder,
        tag: String,
    ) {
        if (waypointTextFull || !Gpx.isHtmlTag(tag)) return
        if (text.length + tag.length > Gpx.MAX_DESCRIPTION_READ) {
            waypointTextFull = true
            return
        }
        text.append(tag)
    }

    /**
     * Adds [read] to a description being read, up to [Gpx.MAX_DESCRIPTION_READ] characters in all,
     * backing off a trailing high surrogate and dropping any incomplete trailing HTML tag at the cut
     * so a surrogate pair or escaped/CDATA tag is never split.
     */
    private fun appendRead(
        text: StringBuilder,
        read: String,
    ) {
        if (waypointTextFull) return
        val room = Gpx.MAX_DESCRIPTION_READ - text.length
        if (read.length <= room) {
            text.append(read)
            return
        }
        // Once the cap cuts text or skips a tag/emoji, stop reading so later chunks cannot slip past it.
        waypointTextFull = true
        var cut = room
        if (cut > 0 && read[cut - 1].isHighSurrogate()) cut--
        if (cut > 0) text.append(read, 0, cut)
        dropIncompleteTrailingTag(text)
    }

    private fun dropIncompleteTrailingTag(text: StringBuilder) {
        val lastOpen = text.lastIndexOf('<')
        if (lastOpen < 0 || lastOpen <= text.lastIndexOf('>')) return
        if (Gpx.isIncompleteHtmlTag(text.substring(lastOpen))) text.setLength(lastOpen)
    }

    override fun text(text: String) {
        nameText?.append(text)
        heightText?.append(text)
        timeText?.append(text)
        waypointText?.let { appendRead(it, text) }
        urlText?.append(text)
        // Read copyright `year` and `license` text only directly inside those elements, never from nested tags.
        if (path.size == 4) copyrightPart?.append(text)
    }

    /**
     * An element ends at the end tag of its name: one left open inside it (a `<br>` in a description,
     * an `ele` without its end) ends with it, and an end tag with no element of its name open is none.
     * An end tag in another case than its start (`<trkpt>…</TRKPT>`) ends it when no element of its
     * exact name is open, so the points after it are not read as inside it.
     */
    override fun end(name: String) {
        val closed =
            stack.popTo(name) { closedName, parent ->
                endLast(closedName, parent)
            }
        if (!closed) waypointText?.let { appendHtmlTag(it, "</$name>") }
        if (isGpx && stack.path.isEmpty()) finishedRoot = true
    }

    private fun endLast(
        name: String,
        parent: String?,
    ) {
        // An element inside the description being read; the description itself ends right in its waypoint.
        waypointText?.let { if (path.size > 2) appendHtmlTag(it, "</$name>") }
        when (name) {
            "trkseg", "rte" -> {
                line?.takeIf { it.size >= 2 }?.let {
                    lines.add(it)
                    val sum = climb
                    climb =
                        if (sum == null || heights.size < 2) {
                            null
                        } else {
                            Gpx.climbOf(heights).let { line -> Climb(sum.up + line.up, sum.down + line.down) }
                        }
                    addToProfile(it)
                    val took = duration
                    val lineTook = Gpx.lineDuration(firstTime, lastTime, times)
                    duration = if (took == null || lineTook == null) null else took + lineTook
                    if (lines.size == 1) started = firstTime
                }
                line = null
            }

            "trkpt", "rtept" -> {
                if (keptPointAt == path.size) keptPointAt = null
            }

            "ele" -> {
                heightText?.let { text ->
                    val kept = line
                    val height = Gpx.height(text.toString())
                    if (kept != null && height != null) {
                        heights.add(height)
                        // The kept point is the last one of its line so far.
                        heightPoints.add(kept.lastIndex)
                    }
                    // A point's first height is its own; a second `ele` in it is not read.
                    pointHeightRead = true
                }
                heightText = null
            }

            "time" -> {
                timeText?.let { text ->
                    Gpx.time(text.toString())?.let { time ->
                        if (firstTime == null) firstTime = time
                        lastTime = time
                        times++
                    }
                    pointTimeRead = true
                }
                timeText = null
            }

            "wpt" -> {
                // Only the file's own: a waypoint inside another element's extensions is not one.
                if (parent != "gpx" || path.size != 1) return
                val point = waypoint
                if (point != null) waypointsInFile++
                if (point != null && waypoints.size < Gpx.MAX_WAYPOINTS) {
                    // `desc` is written for the person reading, `cmt` for the device: the comment only without one.
                    waypoints.add(Waypoint(waypointName, point, waypointDesc ?: waypointComment, waypointOsm))
                }
                waypoint = null
                waypointName = null
                waypointDesc = null
                waypointComment = null
                waypointOsm = null
            }

            "url" -> {
                urlText?.let { text -> if (waypointOsm == null) waypointOsm = osmIdFromUrl(text.toString()) }
                urlText = null
            }

            "desc", "cmt" -> {
                if (parent != "wpt" || path.size != 2) return
                val read = waypointText?.toString()?.let(Gpx::waypointText)
                waypointText = null
                waypointTextFull = false
                if (read != null) {
                    if (name == "desc" && waypointDesc == null) waypointDesc = read
                    if (name == "cmt" && waypointComment == null) waypointComment = read
                }
            }

            "year", "license" -> {
                // Only the part right in the copyright: one nested inside it is not its own.
                if (parent == "copyright" && path.size == 3 && path.firstOrNull() == "gpx") {
                    copyrightPart?.let { part ->
                        val raw = part.toString()
                        if (name == "year") {
                            copyrightYear = copyrightYear ?: Gpx.validCopyrightYear(raw)
                        } else {
                            copyrightLicense = copyrightLicense ?: Gpx.validCopyrightLicense(raw)
                        }
                    }
                    copyrightPart = null
                }
            }

            "copyright" -> {
                if (copyrightOpen && parent == "metadata" && path.size == 2 && path.firstOrNull() == "gpx") {
                    // GPX 1.1 requires the author; a copyright without one names nobody to credit.
                    copyright = copyrightAuthor?.let { GpxCopyright(author = it, license = copyrightLicense, year = copyrightYear) }
                    copyrightOpen = false
                    copyrightPart = null
                }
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
     * Whether an element starting in [parent] is right in a waypoint being read (not in its
     * extensions); past the waypoints kept, nothing is read.
     */
    private fun inWaypointRead(parent: String?): Boolean =
        parent == "wpt" && path.size == 2 && waypoint != null && waypoints.size < Gpx.MAX_WAYPOINTS

    /**
     * A `name` right in `metadata` (GPX 1.1), `gpx` (GPX 1.0), `trk` or `rte` names the file or a line;
     * one right in a waypoint being read names that waypoint.
     */
    private fun nameWanted(parent: String?): Boolean =
        when (parent) {
            "metadata" -> !finishedRoot && path.size == 2 && path.firstOrNull() == "gpx"
            "gpx" -> !finishedRoot && path.size == 1
            "trk", "rte" -> !finishedRoot && path.size == 2 && path.firstOrNull() == "gpx"
            "wpt" -> !finishedRoot && waypoint != null && path.size == 2 && path.firstOrNull() == "gpx"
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
    var tagStart = 0
        private set
    var tagEnd = 0
        private set
    var tagSelfClosing = false
        private set
    var tagSelfClosingSlash = -1
        private set
    var tagRawName = ""
        private set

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
                    val rawEndName = text.substring(at + 2, close).trim()
                    tagStart = at
                    tagEnd = close + 1
                    tagSelfClosing = false
                    tagSelfClosingSlash = -1
                    tagRawName = rawEndName
                    handler.end(localName(rawEndName))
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
        val rawName = text.substring(nameStart, i)
        val name = localName(rawName)
        val attributes = HashMap<String, String>()
        var selfClosing = false
        var selfClosingSlash = -1
        while (i < text.length) {
            val c = text[i]
            when {
                c == '>' -> {
                    i++
                    break
                }

                c == '/' -> {
                    selfClosing = true
                    selfClosingSlash = i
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
        tagStart = at
        tagEnd = i
        tagSelfClosing = selfClosing
        tagSelfClosingSlash = selfClosingSlash
        tagRawName = rawName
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
