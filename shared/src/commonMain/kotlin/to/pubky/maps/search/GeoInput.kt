package to.pubky.maps.search

import to.pubky.maps.links.GeoPoint
import kotlin.math.abs
import kotlin.math.floor

/** What the search bar holds when it is not plain search text. */
sealed interface GeoInput {
    /** A point: typed coordinates, a `geo:` URI or a plus code. */
    data class Point(
        val point: GeoPoint,
        /** A label the input carried (`geo:0,0?q=47.1,8.2(Home)`). */
        val label: String? = null,
        val zoom: Double? = null,
    ) : GeoInput

    /** A `geo:` URI that only searches (`geo:0,0?q=Kunsthaus`): search for [text]. */
    data class Query(
        val text: String,
    ) : GeoInput
}

/**
 * Reads coordinates in the forms map apps accept: decimal (`47.37, 8.54`, `47.37 8.54`,
 * `47.37N 8.54E`), degrees, minutes and seconds (`47°22'N 8°32'E`, `47°22'12.5"N 8°32'4"E`), `geo:`
 * URIs (with `z=`, `q=lat,lon(label)` or `q=text`) and plus codes (`8FVC9G8F+6X`, also with a town
 * after or before it, which it does not need, or a `(label)` after it; a short one like `9G8F+6X` is placed near [reference],
 * the map centre). A `geo:` URI's `q=` holding any of these forms is that point too, also with a
 * `(label)` after it; there a full plus code's `+` is its own (`q=8FVC9G8F+6X`, `q=8FVC9G8F+`,
 * `q=8FVC9G8F+6X+Zürich`, `q=Zürich+8FVC9G8F+6X`), not a space, and a space in place of `+` in a
 * full code (`q=8FVC9G8F 6X`) reads the same (a short code needs `%2B`: `q=3584+CX` is a postcode). Null for anything else.
 *
 * Two bare numbers count as coordinates only with a comma between them or a decimal point in both,
 * so "8001 2" stays a text search.
 */
fun parseGeoInput(
    text: String,
    reference: GeoPoint? = null,
): GeoInput? {
    val input = text.trim()
    if (input.isEmpty() || input.length > MAX_INPUT) return null
    if (input.startsWith("geo:", ignoreCase = true)) return parseGeoUri(input, reference)
    parsePlusCode(input, reference)?.let { return GeoInput.Point(it, zoom = PLUS_CODE_ZOOM) }
    plusCodeWithLabel(input, reference)?.let { return it }
    fullPlusCodeWithTown(input)?.let { return GeoInput.Point(it, zoom = PLUS_CODE_ZOOM) }
    return parseCoordinates(input)?.let { GeoInput.Point(it) }
}

/**
 * A plus code, or a full one with its town, with a `(label)` after it, as a `geo:` URI's `q=` carries
 * one (`9G8F+6X (Home)`, `8FVC9G8F+6X(Home`, its `)` maybe not typed yet): the code's point with that
 * label. Text after the `)` makes it no label, as in a `geo:` URI.
 */
private fun plusCodeWithLabel(
    input: String,
    reference: GeoPoint?,
): GeoInput.Point? {
    val (code, label) = splitBarLabel(input) ?: return null
    val point = parsePlusCode(code, reference) ?: fullPlusCodeWithTown(code) ?: return null
    return GeoInput.Point(point, label = label, zoom = PLUS_CODE_ZOOM)
}

/**
 * Splits a bar input at a trailing `(label)` (whose closing `)` may still be missing), returning
 * the non-empty part before `(` and the trimmed label (or null when empty). Text after `)` makes
 * it no label, returning null.
 */
private fun splitBarLabel(input: String): Pair<String, String?>? {
    val open = input.indexOf('(')
    if (open <= 0) return null
    val rawLabel = input.substring(open + 1).trim()
    if (')' in rawLabel && !rawLabel.endsWith(')')) return null
    val before = input.substring(0, open).trim()
    if (before.isEmpty()) return null
    return before to rawLabel.removeSuffix(")").trim().ifEmpty { null }
}

/**
 * A full plus code with a town after or before it (`8FVC9G8F+6X Zürich`, `Zürich 8FVC9G8F+6X`), or only
 * its postcode (`8FVC9G8F+6X 8001`): the code's point, as a full code needs no town.
 */
private fun fullPlusCodeWithTown(input: String): GeoPoint? =
    codeAndTown(input, townNeedsLetter = false)
        ?.takeIf { (code, _) -> code.indexOf('+') == OLC_SEPARATOR_POSITION }
        ?.let { (code, _) -> parsePlusCode(code, null) }

/**
 * A `geo:` query part ([raw], not decoded) read with one `+`, typed or `%2B`, as a plus code's and every
 * other `+` as a space: once for each `+` right after 2 to 8 plus-code characters that start a word
 * (`q=9G8F+6X+Zürich` reads as `9G8F+6X Zürich`, `q=Zürich+8FVC9G8F+6X+Switzerland` as
 * `Zürich 8FVC9G8F+6X Switzerland`), as no shape tells which `+` is the code's.
 */
private fun typedPlusCodeReadings(raw: String): List<String> {
    val typed = plusCodeText(raw)
    return typed.indices
        .filter { plus ->
            typed[plus] == '+' &&
                typed.substring(0, plus).let { before ->
                    val word = before.substring(before.indexOfLast { it == '+' || it == ',' || it.isWhitespace() } + 1)
                    mayBePlusCodeStart(word, PLUS_CODE_WORD_LENGTHS, needsLetter = false)
                }
        }.map { plus -> typed.substring(0, plus).replace('+', ' ') + "+" + typed.substring(plus + 1).replace('+', ' ') }
}

/**
 * Readings of [text] (already query-decoded) with whitespace after a valid 8-character full plus
 * code (with a letter, so digits-only numbers stay searches) and 1 to 7 plus-code characters
 * replaced by `+` (`"8FVC9G8F 6X"` -> `"8FVC9G8F+6X"`, `"8FVC9G8F 6"` -> `"8FVC9G8F+6"`).
 */
private fun spacePlusCodeReadings(text: String): List<String> {
    val readings = ArrayList<String>()
    var i = 0
    while (i < text.length) {
        val match = FULL_PLUS_CODE_WITH_SPACE.find(text, i) ?: break
        val prefix = match.groups[2]!!
        if (prefix.value.any { it.isLetter() } && parsePlusCode("${prefix.value}+22", null) != null) {
            val suffixStart = match.groups[3]!!.range.first
            readings += text.substring(0, prefix.range.last + 1) + "+" + text.substring(suffixStart)
        }
        i = prefix.range.last + 1
    }
    return readings
}

private val FULL_PLUS_CODE_WITH_SPACE =
    Regex(
        "(^|[\\s,])([23456789CFGHJMPQRVWX]{8})\\s+([23456789CFGHJMPQRVWX]{1,7})(?=$|[\\s,(])",
        RegexOption.IGNORE_CASE,
    )

/**
 * A short plus code with the town it lies near, as Google Maps copies a place's plus code
 * (`9G8F+6X Zürich, Switzerland`, or the town first: `Zürich 9G8F+6X`): the code alone names a spot
 * only within about 100 km, the town gives the rest ([plusCodeNearTown]).
 */
data class PlusCodeNearTown(
    /** The short code, in capitals (`9G8F+6X`). */
    val code: String,
    /** The text after or before it, the town and maybe its country (`Zürich, Switzerland`). */
    val town: String,
) {
    /** The code's point placed near [town]'s point. */
    fun placedNear(town: GeoPoint): GeoInput.Point? = parsePlusCode(code, town)?.let { GeoInput.Point(it, zoom = PLUS_CODE_ZOOM) }
}

/**
 * Reads a short plus code with its town ([PlusCodeNearTown]): a code [parseGeoInput] would read near
 * the map centre (4 or 6 characters before its `+`, at least 2 after it), then a space or a comma and
 * text with a letter (`9G8F+6X Zürich`, `9G8F+6X, Zürich, Switzerland`), or such text before the code
 * (`Zürich 9G8F+6X`, `Zürich, Switzerland, 9G8F+6X`), also with more after it (`Zürich 9G8F+6X,
 * Switzerland`, `Zürich 9G8F+6X (Home)`). Null for anything else, also for a code with only a `(label)`
 * after it or a full code ([parseGeoInput] reads it with a town as its own point).
 */
fun plusCodeNearTown(text: String): PlusCodeNearTown? {
    val input = text.trim()
    if (input.length > MAX_INPUT) return null
    val (code, town) = codeAndTown(input) ?: return null
    if (code.indexOf('+') == OLC_SEPARATOR_POSITION) return null
    return PlusCodeNearTown(code, town)
}

/**
 * A plus code (4, 6 or 8 characters before its `+`) and the town after it, or the town before it, as
 * [plusCodeNearTown] reads them. Text after a code that follows its town is part of the town
 * (`Zürich 9G8F+6X, Switzerland` is near `Zürich, Switzerland`), but for a `(label)`
 * (`Zürich 9G8F+6X (Home)` is near `Zürich`): either way the code is no search text.
 */
private fun codeAndTown(
    input: String,
    townNeedsLetter: Boolean = true,
): Pair<String, String>? {
    if (input.length > MAX_INPUT) return null
    val (code, town) =
        CODE_AND_TOWN.matchEntire(input)?.let { it.groupValues[1].uppercase() to it.groupValues[2] }
            ?: TOWN_AND_CODE.matchEntire(input)?.let { m ->
                val (before, code, after) = m.destructured
                code.uppercase() to if (after.isEmpty() || after.startsWith('(')) before else "$before, $after"
            }
            ?: return null
    if (code.indexOf('+') % 2 != 0 || (townNeedsLetter && town.none { it.isLetter() }) || town.startsWith('(')) return null
    // A code that places nowhere (`22+22`, a first pair past the poles) is no code.
    if (parsePlusCode(code, GeoPoint(0.0, 0.0)) == null) return null
    return code to town
}

private val CODE_AND_TOWN =
    Regex("^([23456789CFGHJMPQRVWX]{4,8}\\+[23456789CFGHJMPQRVWX]{2,7})[\\s,]+(\\S.*)$", RegexOption.IGNORE_CASE)

/**
 * The town first (`Zürich 9G8F+6X`, `Zürich, 9G8F+6X`), maybe with more after the code: its country
 * or a label (`Zürich 9G8F+6X, Switzerland`, `Zürich 9G8F+6X(Home)`). A comma or space at the very
 * end is no text after it yet.
 */
private val TOWN_AND_CODE =
    Regex(
        "^(.*?[^\\s,])[\\s,]+([23456789CFGHJMPQRVWX]{4,8}\\+[23456789CFGHJMPQRVWX]{2,7})(?:(?:[\\s,]+|(?=\\())(\\S.*))?$",
        RegexOption.IGNORE_CASE,
    )

/**
 * A plus code shaped as [codeAndTown] reads one with a town (4, 6 or 8 characters before its `+`, at
 * least 2 after it), then digits, hyphens, spaces and commas only: the postcode before the town
 * (`9G8F+6X 8001`, `8FVC9G8F+6X, 8001`, `9G8F+6X 00-950`).
 */
private val CODE_AND_POSTCODE =
    Regex("^(?:[23456789CFGHJMPQRVWX]{2}){2,4}\\+[23456789CFGHJMPQRVWX]{2,7}[\\s,]+\\d[\\d\\s,-]*$", RegexOption.IGNORE_CASE)

/**
 * True when [text] may be a point that is still being typed, which [parseGeoInput] does not read yet:
 * - coordinates (`47.`, `-33`, `47.37,`, `47.37, 8.`, `47°22'`): digits with a decimal point, a comma,
 *   a semicolon, a degree, minute or second sign or a leading `+`/`-`, and nothing else but spaces
 *   and single hemisphere letters, but no sign right after a digit (`12.05-14.30` is a range, searched
 *   as text);
 * - a plus code before its `+` (`9G8`, `CFG`, `8FVC9G8F`: 3 to 8 characters of the plus-code
 *   alphabet with a letter), just after it (`8FVC9G8F+6`), with the comma before its town
 *   (`8FVC9G8F+6X,`), with the postcode before its town (`9G8F+6X 8001`, until the town's first
 *   letter), edited before its town (`9G8F+6 Zürich`), before a `(label)` (`9G8F+6(H`, `9G8F+ (Home)`),
 *   or being typed after its town (`Zürich 9G8F`,
 *   `Zürich 9G8F+6`, from its 4th character until it is whole, or with its `+` and text after it:
 *   `Zürich 9G8F+6, Switzerland`);
 * - a `geo:` URI whose `q=` holds one of these, also with its `+` as typed (`q=8FVC9G8F+6`,
 *   `q=9G8F+6X`), with a space inside a full code (`q=8FVC9G8F 6`, `q=8FVC9G8F%206`), with a
 *   percent escape not typed to its end (`q=47.37%2`, the start of `%2C`, a comma) or with a
 *   label after it (`q=9G8F+6X(Ho`, `q=9G8F+6X+%28Ho`; text after the label's `)` makes it a
 *   search, as [parseGeoInput] reads it).
 *
 * Search does not ask for such text as the user types, so a pause halfway through a point does not
 * send its first part. Whole numbers (`8001`, `8001 2`) and other words (`E35`, `N47`, `A12`,
 * `1.5 km`) stay text searches. Some road names, postcodes and short words are made of plus-code
 * characters (`M25`, `WC2H`, `3584CX`, `CHF`): they wait for Search too, also as the last word after
 * others from 4 characters on (`London WC2H`), as no shape tells them from a short code. A plus code
 * that starts with digits only (`2222+22`) reads as a postcode until its first letter or `+`.
 */
fun mayBePointBeingTyped(text: String): Boolean {
    val input = text.trim()
    if (input.isEmpty() || input.length > MAX_INPUT) return false
    if (input.startsWith("geo:", ignoreCase = true)) return mayBeGeoQueryPointBeingTyped(input)
    return mayBeBarPointBeingTyped(input)
}

private fun mayBeBarPointBeingTyped(input: String): Boolean = mayBeCoordinatesBeingTyped(input) || mayBePlusCodeBeingTyped(input)

/**
 * True when the `q=` of a `geo:` URI, or its part before a label, may be a point being typed
 * (`q=9G8F+6X(Ho`: a short code's `+` may be a space, so [parseGeoInput] reads no point there, but
 * the code and the map centre would name it).
 */
private fun mayBeGeoQueryPointBeingTyped(input: String): Boolean {
    val raw = geoUriParts(input).query["q"] ?: return false
    return mayBeQueryPartPointBeingTyped(raw) || mayBeQueryPartPointBeingTyped(withoutLabel(raw).first)
}

/**
 * A query part as search reads it (`+` a space) and with its `+` as typed (a plus code's) or a
 * space inside a full plus code; one that ends in a percent escape not typed to its end (`%`, `%2`
 * of `%2C`, `%C2` of `%C2%B0`, a degree sign) is held when the text before it would be, as it is
 * or with a mark after it.
 */
private fun mayBeQueryPartPointBeingTyped(raw: String): Boolean {
    // A code's `+` typed (or a space inside a full code), then a postcode or a town after a `+`
    // that is a space (`q=8FVC9G8F+6X+8001`, `q=9G8F+6X+Zürich`), or a town before the code
    // (`q=Zürich+9G8F+6`, `q=Zürich+9G8F+6X`): a short code's `+` may be a space, so no point is
    // read, but the code would go out with the map centre.
    val decoded = decodeQueryPart(raw).trim()
    val typed = queryTypingCandidates(raw, decoded)
    if (typed.any { it.isNotEmpty() && mayBeBarPointBeingTyped(it) }) return true
    if (plusCodeNearTown(decoded) == null && typed.any { plusCodeNearTown(it) != null }) return true
    // The escape not typed to its end may become a coordinate's mark (`47%C2` is `47°` being typed),
    // a plus code's `+` (`9G8F%2`) or a label's `(` (`8FVC9G8F+6X%2`, the start of `%28`).
    val finished = withoutUnfinishedEscape(raw)
    if (finished == raw) return false
    val before = queryTypingCandidates(finished, decodeQueryPart(finished).trim()).filter { it.isNotEmpty() }
    return before.any { mayBeBarPointBeingTyped(it) || mayBeBarPointBeingTyped("$it,") }
}

private fun queryTypingCandidates(
    raw: String,
    decoded: String,
): List<String> = listOf(decoded, plusCodeText(raw)) + typedPlusCodeReadings(raw) + spacePlusCodeReadings(decoded)

/** [raw] without the escapes at its end that are not a whole character yet. */
private fun withoutUnfinishedEscape(raw: String): String {
    var cut = raw.replace(UNFINISHED_ESCAPE, "")
    // A character of 2 to 4 bytes is as many escapes; its first ones alone decode to U+FFFD.
    while (ESCAPE_AT_END.containsMatchIn(cut) && decodeQueryPart(cut).endsWith('\uFFFD')) cut = cut.dropLast(ESCAPE_LENGTH)
    return cut
}

/** A `%` at the end with less than its two hex digits after it. */
private val UNFINISHED_ESCAPE = Regex("%[0-9A-Fa-f]?$")
private val ESCAPE_AT_END = Regex("%[0-9A-Fa-f]{2}$")
private const val ESCAPE_LENGTH = 3

/** A query part with its `+` as typed and none at its ends (`q=8FVC9G8F+6X+` while a town is added). */
private fun plusCodeText(raw: String): String = decodeQueryPart(raw, plusIsSpace = false).trim { it == '+' || it.isWhitespace() }

/**
 * [plusCodeText] with the `+` it ends in (`q=8FVC9G8F+`, also `q=+8FVC9G8F++`): a full code with nothing
 * after its `+` is its area, as in the bar. Null when [raw] ends in no `+`.
 */
private fun plusCodeAreaText(raw: String): String? =
    "${plusCodeText(raw)}+".takeIf { decodeQueryPart(raw, plusIsSpace = false).trimEnd().endsWith('+') }

private fun mayBeCoordinatesBeingTyped(input: String): Boolean {
    if (!input.all { it.isDigit() || it in COORDINATE_MARKS || it in COORDINATE_FILLER || it.uppercaseChar() in HEMISPHERES }) {
        return false
    }
    // "SEW 5" is a word, not three hemisphere letters.
    if (input.zipWithNext().any { (a, b) -> a.isLetter() && b.isLetter() }) return false
    // A sign right after a digit ("12.05-1") joins a range: no coordinates read so ([SECOND_STARTS]).
    if (SIGN_AFTER_DIGIT.containsMatchIn(input)) return false
    val signed = SIGNED_NUMBER.containsMatchIn(input)
    return input.any { it.isDigit() } && (signed || input.any { it in COORDINATE_MARKS })
}

private fun mayBePlusCodeBeingTyped(input: String): Boolean =
    mayBePlusCodeTextBeingTyped(input) ||
        splitBarLabel(input)?.first?.let(::mayBePlusCodeTextBeingTyped) == true

private fun mayBePlusCodeTextBeingTyped(input: String): Boolean =
    // A comma after a code comes before its town (`9G8F+6X, Zürich`).
    PLUS_CODE.matches(input.trimEnd { it == ',' || it.isWhitespace() }) ||
        // So may a postcode (`9G8F+6X 8001 Zürich`): the code waits for the town's first letter.
        CODE_AND_POSTCODE.matches(input) ||
        mayBePlusCodeStart(input, PLUS_CODE_START_LENGTHS) ||
        // A code with a town that [plusCodeNearTown] does not read (yet) is no code with a town.
        (codeAndTown(input) == null && (mayBePlusCodeBeforeTown(input) || mayBePlusCodeAfterTown(input)))

/**
 * Characters of the plus-code alphabet, as many as [lengths] and with a letter unless not [needsLetter]:
 * the start of a code, before its `+`.
 */
private fun mayBePlusCodeStart(
    word: String,
    lengths: IntRange,
    needsLetter: Boolean = true,
): Boolean = word.length in lengths && word.all { it.uppercaseChar() in OLC_ALPHABET } && (!needsLetter || word.any { it.isLetter() })

/**
 * A code with its `+` as the first word, then text with a letter: the code edited after its town was
 * typed (`9G8F+6 Zürich`, `9G8+6X Zürich`).
 */
private fun mayBePlusCodeBeforeTown(input: String): Boolean {
    val wordEnd = input.indexOfFirst { it == ',' || it.isWhitespace() }
    if (wordEnd <= 0) return false
    val town = input.substring(wordEnd).trimStart { it == ',' || it.isWhitespace() }
    // A trailing `(label)` without text after `)` goes through [splitBarLabel]; `(Home) x` is not a town.
    return PLUS_CODE.matches(input.substring(0, wordEnd)) && town.any { it.isLetter() } && !town.startsWith('(')
}

/**
 * The town written first, then a plus code being typed as the last word, also with a comma after it
 * (`Zürich 9G8F`, `Zürich 9G8F+`, `Zürich, 9G8F+6`, `Zürich 9G8+6X`): the code waits from its 4th
 * character until it is whole. Its first 3 may go out with the town, as house numbers and the end of
 * postcodes look the same (`Musterstraße 23c`, `London EC1V 9HX`). Any text before it counts
 * (`8001 9G8F`): the code would go out with it all the same. A code with its `+` waits as any later
 * word too, edited with text after it (`Zürich 9G8F+6, Switzerland`).
 */
private fun mayBePlusCodeAfterTown(input: String): Boolean {
    val words = input.split(WORD_BREAK).filter { it.isNotEmpty() }
    if (words.size < 2) return false
    return words.drop(1).any { PLUS_CODE.matches(it) } || mayBePlusCodeStart(words.last(), PLUS_CODE_AFTER_TOWN_START_LENGTHS)
}

private val WORD_BREAK = Regex("[\\s,]+")

/** A decimal point, a separator between the two numbers, or a degree, minute or second sign. */
private const val COORDINATE_MARKS = ".,;°º'′’\"″”"
private const val COORDINATE_FILLER = "+- "
private const val HEMISPHERES = "NSEW"

/** A number with its sign (`-33`, `N -33`): no place is searched by such a name. */
private val SIGNED_NUMBER = Regex("(^|\\s)[+-]\\d")
private val SIGN_AFTER_DIGIT = Regex("\\d[+-]")

/**
 * A plus code's characters before its `+` (8 for a full code, 4 or 6 for a short one), from the
 * third on: a short code is placed near the map centre, which every search request sends, so its
 * first 3 characters (`9G8` of `9G8F+6X`) name a strip of about 300 m by 4 km around the point.
 * Under 3 characters nothing is searched as you type.
 */
private val PLUS_CODE_START_LENGTHS = 3..8

/** A plus code's characters before its `+` in [typedPlusCodeReadings], as [PLUS_CODE] reads them. */
private val PLUS_CODE_WORD_LENGTHS = 2..8

/** [PLUS_CODE_START_LENGTHS] for a code typed after its town ([mayBePlusCodeAfterTown]). */
private val PLUS_CODE_AFTER_TOWN_START_LENGTHS = 4..8

private const val MAX_INPUT = 256
private const val PLUS_CODE_ZOOM = 18.0

// Degrees, then optional minutes and seconds: 4 groups (degrees, the part from the degree sign on,
// minutes, seconds).
private const val DMS =
    "([+-]?\\d{1,3}(?:\\.\\d+)?)\\s*(°\\s*(?:(\\d{1,2}(?:\\.\\d+)?)\\s*'\\s*(?:(\\d{1,2}(?:\\.\\d+)?)\\s*\"\\s*)?)?)?"

// The second number starts after a space, a mark, a letter or a separator, never right after a digit
// of the first: one number is never split in two ("47°" is no 4, 7; "47.37698.54" no 47.3769, 8.54),
// and a sign right after a digit joins a range ("12.05-14.30" opening hours, "1.5-2.5" km).
private const val SECOND_STARTS = "(?<!\\d)"

// Hemisphere letters before the numbers ("N 47.37 E 8.54") or after them ("47.37N 8.54E", or none).
private val PREFIXED_PAIR = Regex("^([NSEW])\\s*$DMS\\s*([,;]?)\\s*([NSEW])\\s*$DMS$", RegexOption.IGNORE_CASE)
private val SUFFIXED_PAIR =
    Regex("^$DMS\\s*([NSEW])?\\s*([,;]?)\\s*$SECOND_STARTS$DMS\\s*([NSEW])?$", RegexOption.IGNORE_CASE)

private fun parseCoordinates(input: String): GeoPoint? = readCoordinates(input)?.point

/**
 * True when [text] reads as a point ([parseGeoInput]) that ends in a longitude whose hemisphere letter
 * may still follow: a latitude with its letter after it, then a longitude with no letter and no sign
 * (`40.446 N 79.982`, `40°26.767' N 79°58.933'`, also in a `geo:` URI's `q=` with nothing after it).
 * Read as it is, the longitude is east, so `40.446 N 79.982` is in China until ` W` moves it to
 * Pittsburgh: while typing, the search shows no pin for it; Search still opens it as it reads.
 */
fun mayBeLongitudeBeforeItsLetter(text: String): Boolean {
    val input = text.trim()
    if (input.isEmpty() || input.length > MAX_INPUT) return false
    if (!input.startsWith("geo:", ignoreCase = true)) return readCoordinates(input)?.letterMayFollow == true
    // In a `geo:` URI only a `q=` that ends it: anything typed after the longitude (`&z=`, a label) ends it.
    val raw = geoUriParts(input).query["q"] ?: return false
    if (!input.endsWith(raw)) return false
    return readCoordinates(decodeQueryPart(raw).trim())?.letterMayFollow == true
}

/** Coordinates as read, and whether the longitude's hemisphere letter may still follow ([mayBeLongitudeBeforeItsLetter]). */
private class CoordinatesRead(
    val point: GeoPoint,
    val letterMayFollow: Boolean,
)

private fun readCoordinates(input: String): CoordinatesRead? {
    val normalized =
        input
            .replace('′', '\'')
            .replace('’', '\'')
            .replace('″', '"')
            .replace('”', '"')
            .replace("''", "\"")
            .replace('º', '°')
    val first: Coordinate
    val second: Coordinate
    val separator: String
    val prefixed = PREFIXED_PAIR.matchEntire(normalized)
    if (prefixed != null) {
        val g = prefixed.groupValues
        first = coordinate(g[1], g[2], g[3], g[4], g[5]) ?: return null
        separator = g[6]
        second = coordinate(g[7], g[8], g[9], g[10], g[11]) ?: return null
    } else {
        val g = SUFFIXED_PAIR.matchEntire(normalized)?.groupValues ?: return null
        first = coordinate(g[5], g[1], g[2], g[3], g[4]) ?: return null
        separator = g[6]
        second = coordinate(g[11], g[7], g[8], g[9], g[10]) ?: return null
    }
    // "N 47.37 E 8.54" names both before them; a sign ("-79.982") is a longitude's whole direction.
    val letterMayFollow = first.isLatitude && second.hemisphere == null && !second.signed
    // "47° 22" and "47°22'1" are minutes and seconds being typed, not a longitude: a bare number
    // after a first coordinate that may go on is its next part.
    if (first.awaitsNextPart && separator.isEmpty() && second.mayBeAPart) return null
    val marked = first.hemisphere != null || second.hemisphere != null || first.hasDegreeSign || second.hasDegreeSign
    if (!marked && separator.isEmpty() && !(first.hasDecimals && second.hasDecimals)) return null
    val (lat, lon) =
        when {
            first.isLongitude && second.isLatitude -> second to first
            first.isLongitude || second.isLatitude -> return null
            else -> first to second
        }
    val point = geoPointOrNull(lat.value, lon.value) ?: return null
    return CoordinatesRead(point, letterMayFollow)
}

private class Coordinate(
    val value: Double,
    val hemisphere: Char?,
    val hasDegreeSign: Boolean,
    val hasDecimals: Boolean,
    /** Written with a `+` or `-`: no hemisphere letter goes with it. */
    val signed: Boolean,
    /**
     * Whole degrees with a degree sign (`47°`) or whole minutes (`47°22'`), with no hemisphere
     * letter after them: their minutes or seconds may follow.
     */
    val awaitsNextPart: Boolean,
    /** A bare number that may be minutes or seconds: no sign, at most 2 digits before its decimals, no marks. */
    val mayBeAPart: Boolean,
) {
    val isLatitude get() = hemisphere == 'N' || hemisphere == 'S'
    val isLongitude get() = hemisphere == 'E' || hemisphere == 'W'
}

private fun coordinate(
    hemisphereLetter: String,
    degrees: String,
    degreePart: String,
    minutes: String,
    seconds: String,
): Coordinate? {
    val hemisphere = hemisphereLetter.firstOrNull()?.uppercaseChar()
    val deg = degrees.toDoubleOrNull() ?: return null
    val min = minutes.toDoubleOrNull() ?: 0.0
    val sec = seconds.toDoubleOrNull() ?: 0.0
    if (min >= MINUTES || sec >= MINUTES) return null
    // A sign and a hemisphere together ("-47 N") are contradictory; minutes after decimal degrees too.
    if (hemisphere != null && degrees.startsWith('-')) return null
    if ((minutes.isNotEmpty()) && '.' in degrees) return null
    val magnitude = abs(deg) + min / MINUTES + sec / (MINUTES * MINUTES)
    val negative = degrees.startsWith('-') || hemisphere == 'S' || hemisphere == 'W'
    return Coordinate(
        value = if (negative) -magnitude else magnitude,
        hemisphere = hemisphere,
        hasDegreeSign = degreePart.isNotEmpty(),
        hasDecimals = '.' in degrees,
        signed = degrees.first() in "+-",
        awaitsNextPart = degreePart.isNotEmpty() && hemisphere == null && seconds.isEmpty() && '.' !in minutes.ifEmpty { degrees },
        mayBeAPart = degreePart.isEmpty() && hemisphere == null && degrees.first().isDigit() && degrees.substringBefore('.').length <= 2,
    )
}

private const val MINUTES = 60.0

private val GEO_POINT = Regex("^([+-]?\\d{1,3}(?:\\.\\d+)?),([+-]?\\d{1,3}(?:\\.\\d+)?)(?:,[+-]?\\d+(?:\\.\\d+)?)?$")

// The label's `)` may be missing: `q=47.37,8.54(Ho` is still the point (and is not searched for while
// the label is typed).
private val GEO_QUERY_POINT =
    Regex("^\\s*([+-]?\\d{1,3}(?:\\.\\d+)?)\\s*,\\s*([+-]?\\d{1,3}(?:\\.\\d+)?)\\s*(?:\\((.*)\\)|\\(([^)]*))?\\s*$")

/** A `geo:` URI's path parts (`;` split) and its query's values by name, not decoded yet. */
private class GeoUriParts(
    val path: List<String>,
    val query: Map<String, String>,
)

private fun geoUriParts(input: String): GeoUriParts {
    val rest = input.substring(4)
    val query =
        rest
            .substringAfter('?', "")
            .split('&')
            .filter { '=' in it }
            .associate { decodeQueryPart(it.substringBefore('=')).lowercase() to it.substringAfter('=') }
    return GeoUriParts(rest.substringBefore('?').split(';'), query)
}

/** `geo:lat,lon[,alt][;params][?z=..&q=..]` (RFC 5870 plus Android's `q` and `z`). */
private fun parseGeoUri(
    input: String,
    reference: GeoPoint?,
): GeoInput? {
    val parts = geoUriParts(input)
    val pathParts = parts.path
    val crs = pathParts.drop(1).firstOrNull { it.startsWith("crs=", ignoreCase = true) }?.substringAfter('=')
    if (crs != null && !crs.equals("wgs84", ignoreCase = true)) return null
    val zoom =
        parts.query["z"]
            ?.let(::decodeQueryPart)
            ?.toDoubleOrNull()
            ?.takeIf { it in 1.0..MAX_GEO_ZOOM }
    val rawQ = parts.query["q"]
    val q = rawQ?.let(::decodeQueryPart)?.trim().orEmpty()
    if (q.isNotEmpty()) {
        val m = GEO_QUERY_POINT.matchEntire(q)
        if (m != null) {
            val point = geoPointOrNull(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()) ?: return null
            val label = m.groupValues[3].ifEmpty { m.groupValues[4] }
            return GeoInput.Point(point, label = label.trim().ifEmpty { null }, zoom = zoom)
        }
        // A plus code or other coordinates may carry a label too (`q=8FVC9G8F+6X(Home)`, its `)` not
        // typed yet or typed): the point is read without it, so a label being typed sends nothing.
        val (pointRaw, label) = withoutLabel(rawQ.orEmpty())
        val pointText = decodeQueryPart(pointRaw).trim()
        // A plus code: `%2B` is its `+`, and so is a `+` typed into a full one (8 characters before
        // it, also with nothing after it: `q=8FVC9G8F+`, or a space in place of `+`: `q=8FVC9G8F 6X`).
        // In a short one a `+` may be a space (`q=3584+CX`, a postcode): that stays a search. A full
        // code with a town after or before it is the code's point, as in the bar
        // (`q=8FVC9G8F%2B6X+Zürich`, `q=8FVC9G8F+6X+Zürich`, `q=Zürich+8FVC9G8F+6X`): none is sent
        // to a search service.
        val code =
            parsePlusCode(pointText, reference)
                ?: listOfNotNull(plusCodeText(pointRaw), plusCodeAreaText(pointRaw))
                    .firstNotNullOfOrNull { typed ->
                        typed.takeIf { it.indexOf('+') == OLC_SEPARATOR_POSITION }?.let { parsePlusCode(it, null) }
                    }
                ?: (typedPlusCodeReadings(pointRaw) + spacePlusCodeReadings(pointText))
                    .firstNotNullOfOrNull { reading ->
                        parsePlusCode(reading, null) ?: fullPlusCodeWithTown(reading)
                    }
        if (code != null) return GeoInput.Point(code, label = label, zoom = zoom ?: PLUS_CODE_ZOOM)
        parseCoordinates(pointText)?.let { return GeoInput.Point(it, label = label, zoom = zoom) }
        // A short code with its town is looked up by the town without the label (`q=Lugano+2X32%2BXJ(Home)`,
        // also while the label is typed): with it, the code would be search text and go out.
        if (plusCodeNearTown(pointText) != null) return GeoInput.Query(pointText)
        return GeoInput.Query(q)
    }
    val m = GEO_POINT.matchEntire(pathParts.first()) ?: return null
    val point = geoPointOrNull(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()) ?: return null
    // Android writes geo:0,0 for "no point".
    if (point.lat == 0.0 && point.lon == 0.0) return null
    return GeoInput.Point(point, zoom = zoom)
}

private const val MAX_GEO_ZOOM = 23.0

/**
 * A query part ([raw], not decoded) split at its label's `(` (`%28` too): the part before it and the
 * label, decoded, without its `)` and null when empty. Text after the label's `)` (`(Home) x`) makes it
 * no label, as for decimal coordinates: then the whole part comes back and no label.
 */
private fun withoutLabel(raw: String): Pair<String, String?> {
    val open = LABEL_START.find(raw) ?: return raw to null
    // A label's character whose escapes are not all typed yet (`Caf%C3` of `Caf%C3%A9`) is left out.
    val label = decodeQueryPart(withoutUnfinishedEscape(raw.substring(open.range.last + 1))).trim()
    if (')' in label && !label.endsWith(')')) return raw to null
    return raw.substring(0, open.range.first) to label.removeSuffix(")").trim().ifEmpty { null }
}

private val LABEL_START = Regex("\\(|%28")

/** Percent-decoding of a query part, `+` as a space unless not [plusIsSpace]. Malformed escapes stay as typed. */
private fun decodeQueryPart(
    part: String,
    plusIsSpace: Boolean = true,
): String {
    val bytes = ArrayList<Byte>(part.length)
    var i = 0
    while (i < part.length) {
        val c = part[i]
        val hex = if (c == '%' && i + 2 <= part.lastIndex) part.substring(i + 1, i + 3).toIntOrNull(HEX) else null
        when {
            hex != null -> {
                bytes += hex.toByte()
                i += 3
            }

            c == '+' && plusIsSpace -> {
                bytes += ' '.code.toByte()
                i++
            }

            else -> {
                c.toString().encodeToByteArray().forEach { bytes += it }
                i++
            }
        }
    }
    return bytes.toByteArray().decodeToString()
}

private const val HEX = 16

// Open Location Code (plus codes), https://github.com/google/open-location-code (spec: Apache-2.0).
private const val OLC_ALPHABET = "23456789CFGHJMPQRVWX"
private const val OLC_SEPARATOR_POSITION = 8
private const val OLC_PAIR_LENGTH = 10
private const val OLC_GRID_COLUMNS = 4
private const val OLC_GRID_ROWS = 5
private const val OLC_MAX_LENGTH = 15
private val OLC_PAIR_RESOLUTIONS = doubleArrayOf(20.0, 1.0, 0.05, 0.0025, 0.000125)
private val PLUS_CODE = Regex("^[23456789CFGHJMPQRVWX]{2,8}\\+[23456789CFGHJMPQRVWX]{0,7}$", RegexOption.IGNORE_CASE)

/** The centre of a full plus code, or of a short one placed nearest to [reference]. */
internal fun parsePlusCode(
    input: String,
    reference: GeoPoint?,
): GeoPoint? {
    val code = input.uppercase()
    if (!PLUS_CODE.matches(code)) return null
    val separator = code.indexOf('+')
    if (separator % 2 != 0) return null
    val digitsAfter = code.length - separator - 1
    if (digitsAfter == 1) return null
    return if (separator == OLC_SEPARATOR_POSITION) {
        decodeFullPlusCode(code)
    } else {
        // A short code needs its area: the reference point gives the dropped first digits.
        if (digitsAfter < 2) return null
        recoverShortPlusCode(code, reference ?: return null)
    }
}

private fun decodeFullPlusCode(code: String): GeoPoint? {
    val digits = code.replace("+", "")
    if (digits.length > OLC_MAX_LENGTH) return null
    val first = OLC_ALPHABET.indexOf(digits[0])
    val second = OLC_ALPHABET.indexOf(digits[1])
    // The first digit encodes latitude in 20-degree bands (9 of them), the second longitude (18).
    if (first * OLC_PAIR_RESOLUTIONS[0] >= LAT_SPAN || second * OLC_PAIR_RESOLUTIONS[0] >= LON_SPAN) return null
    var lat = -LAT_SPAN / 2
    var lon = -LON_SPAN / 2
    var latSize = OLC_PAIR_RESOLUTIONS[0]
    var lonSize = OLC_PAIR_RESOLUTIONS[0]
    val pairDigits = minOf(digits.length, OLC_PAIR_LENGTH)
    for (i in 0 until pairDigits step 2) {
        val res = OLC_PAIR_RESOLUTIONS[i / 2]
        lat += OLC_ALPHABET.indexOf(digits[i]) * res
        lon += OLC_ALPHABET.indexOf(digits[i + 1]) * res
        latSize = res
        lonSize = res
    }
    for (i in OLC_PAIR_LENGTH until digits.length) {
        val d = OLC_ALPHABET.indexOf(digits[i])
        latSize /= OLC_GRID_ROWS
        lonSize /= OLC_GRID_COLUMNS
        lat += (d / OLC_GRID_COLUMNS) * latSize
        lon += (d % OLC_GRID_COLUMNS) * lonSize
    }
    return geoPointOrNull(
        lat = (lat + latSize / 2).coerceAtMost(LAT_SPAN / 2),
        lon = normalizeLongitude(lon + lonSize / 2),
    )
}

private fun recoverShortPlusCode(
    short: String,
    reference: GeoPoint,
): GeoPoint? {
    val dropped = OLC_SEPARATOR_POSITION - short.indexOf('+')
    val prefix = encodePlusCodePairs(reference, dropped)
    val decoded = decodeFullPlusCode(prefix + short) ?: return null
    // The area the dropped digits name; move to the neighbouring area when that is nearer.
    val resolution = OLC_PAIR_RESOLUTIONS[dropped / 2 - 1]
    val half = resolution / 2
    var lat = decoded.lat
    var lon = decoded.lon
    if (reference.lat + half < lat && lat - resolution >= -LAT_SPAN / 2) {
        lat -= resolution
    } else if (reference.lat - half > lat && lat + resolution <= LAT_SPAN / 2) {
        lat += resolution
    }
    if (reference.lon + half < lon) {
        lon -= resolution
    } else if (reference.lon - half > lon) {
        lon += resolution
    }
    return geoPointOrNull(lat, normalizeLongitude(lon))
}

/** The first [length] digits (whole pairs) of the plus code of [point]. */
private fun encodePlusCodePairs(
    point: GeoPoint,
    length: Int,
): String {
    var lat = point.lat.coerceIn(-LAT_SPAN / 2, LAT_SPAN / 2) + LAT_SPAN / 2
    var lon = normalizeLongitude(point.lon) + LON_SPAN / 2
    if (lat >= LAT_SPAN) lat = LAT_SPAN - OLC_PAIR_RESOLUTIONS.last() / 2
    val out = StringBuilder()
    for (i in 0 until length / 2) {
        val res = OLC_PAIR_RESOLUTIONS[i]
        val latDigit = floor(lat / res).toInt().coerceIn(0, OLC_ALPHABET.length - 1)
        val lonDigit = floor(lon / res).toInt().coerceIn(0, OLC_ALPHABET.length - 1)
        lat -= latDigit * res
        lon -= lonDigit * res
        out.append(OLC_ALPHABET[latDigit]).append(OLC_ALPHABET[lonDigit])
    }
    return out.toString()
}

private const val LAT_SPAN = 180.0
private const val LON_SPAN = 360.0

private fun normalizeLongitude(lon: Double): Double {
    var l = lon
    while (l < -LON_SPAN / 2) l += LON_SPAN
    while (l >= LON_SPAN / 2) l -= LON_SPAN
    return l
}
