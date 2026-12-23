package to.pubky.maps.write

import to.pubky.maps.place.PlacePageState

/** The spec's label length, in characters (code points). */
const val TAG_LABEL_MAX = 20

/** At most this many suggested labels are offered under the inline tag field. */
private const val MAX_SUGGESTIONS = 6

/** The inline tag field shows its character counter only from this length up to [TAG_LABEL_MAX]. */
internal const val TAG_COUNTER_FROM = 16

private val TAG_DELIMITERS = charArrayOf(' ', ',', '\n', '\u3000')

/** Latin letters with diacritics and ligatures, folded to ASCII so "café" and "cafe" are one tag. */
private val FOLDS: Map<Char, String> =
    buildMap {
        fun put(
            ascii: String,
            letters: String,
        ) = letters.forEach { put(it, ascii) }
        put("a", "àáâãäåāăąǎ")
        put("c", "çćĉċč")
        put("d", "ďđ")
        put("e", "èéêëēĕėęě")
        put("g", "ĝğġģ")
        put("h", "ĥħ")
        put("i", "ìíîïĩīĭįıǐ")
        put("j", "ĵ")
        put("k", "ķ")
        put("l", "ĺļľŀł")
        put("n", "ñńņňŉ")
        put("o", "òóôõöøōŏőǒ")
        put("r", "ŕŗř")
        put("s", "śŝşšș")
        put("t", "ţťŧț")
        put("u", "ùúûüũūŭůűųǔ")
        put("w", "ŵ")
        put("y", "ýÿŷ")
        put("z", "źżž")
        put("ss", "ß")
        put("ae", "æ")
        put("oe", "œ")
        put("th", "þ")
    }

/** [text] lower-cased with Latin diacritics folded to ASCII; other scripts stay as they are. */
fun asciiFold(text: String): String =
    buildString {
        text.lowercase().forEach { c -> append(FOLDS[c] ?: c) }
    }

/** Why a typed label cannot be a tag, or the label it becomes. */
sealed interface LabelResult {
    data class Valid(
        val label: String,
    ) : LabelResult

    data class Invalid(
        val reason: String,
    ) : LabelResult
}

/**
 * The tag label for what the user typed, by the spec's rules: trimmed by the spec's whitespace, folded to
 * ASCII and lower case, the spec's whitespace inside becomes `-`, `:` and `,` are dropped (the spec forbids
 * them and whitespace), 1 to 20 characters.
 */
fun tagLabel(text: String): LabelResult {
    val folded = foldTagLabel(text)
    val length = codePointCount(folded)
    return when {
        folded.isEmpty() -> LabelResult.Invalid("Type a word for the tag.")
        length > TAG_LABEL_MAX -> LabelResult.Invalid("A tag has at most $TAG_LABEL_MAX characters ($length now).")
        else -> LabelResult.Valid(folded)
    }
}

private fun foldTagLabel(text: String): String {
    // The spec's whitespace, not the regex engine's `\s` (ASCII only): a no-break or an ideographic
    // space inside a label would make the core refuse it.
    val dashed =
        buildString {
            asciiFold(frozenTrim(text)).forEach { c ->
                when {
                    c == ':' || c == ',' -> Unit
                    isFrozenWhitespace(c) || c == '_' -> append('-')
                    else -> append(c)
                }
            }
        }
    return dashed.replace(Regex("-{2,}"), "-").trim('-')
}

/** Line shown under the inline tag field: only when nothing usable is left, or from 16 of 20 characters. */
internal data class InlineTagFeedback(
    val text: String,
    val isError: Boolean,
)

/**
 * What shows under the inline tag field for [text]: null while blank or valid under [TAG_COUNTER_FROM]
 * (normalisation happens silently), `"n / 20"` from [TAG_COUNTER_FROM] (red past [TAG_LABEL_MAX]), or
 * an error when non-whitespace typing leaves nothing usable.
 */
internal fun inlineTagFeedback(text: String): InlineTagFeedback? {
    if (frozenTrim(text).isEmpty()) return null
    val folded = foldTagLabel(text)
    if (folded.isEmpty()) return InlineTagFeedback("Type a word for the tag.", isError = true)
    val length = codePointCount(folded)
    return when {
        length > TAG_LABEL_MAX -> InlineTagFeedback(countText(length, TAG_LABEL_MAX), isError = true)
        length >= TAG_COUNTER_FROM -> InlineTagFeedback(countText(length, TAG_LABEL_MAX), isError = false)
        else -> null
    }
}

internal data class InlineTagInputResult(
    val text: String,
    val submit: String? = null,
)

internal data class InlineTagDoneResult(
    val text: String,
    val submit: String? = null,
    val close: Boolean = false,
)

/**
 * Handles typing in the inline tag field: appending a space, comma or newline submits the valid label
 * (unless already in [mine]) and clears the field to stay open; invalid text remains so its error shows.
 */
internal fun inlineTagInput(
    previous: String,
    updated: String,
    mine: Set<String>,
): InlineTagInputResult {
    if (updated.length > previous.length && updated.last() in TAG_DELIMITERS) {
        val candidate = updated.dropLast(1)
        if (frozenTrim(candidate).isEmpty()) return InlineTagInputResult(text = "")
        return when (val result = tagLabel(candidate)) {
            is LabelResult.Valid -> InlineTagInputResult(text = "", submit = result.label.takeUnless { it in mine })
            is LabelResult.Invalid -> InlineTagInputResult(text = candidate)
        }
    }
    return InlineTagInputResult(text = updated)
}

/**
 * Handles keyboard Done in the inline tag field: empty closes the field; valid submits (unless in
 * [mine]) and clears while staying open; invalid keeps the text so its error shows.
 */
internal fun inlineTagDone(
    text: String,
    mine: Set<String>,
): InlineTagDoneResult {
    if (frozenTrim(text).isEmpty()) return InlineTagDoneResult(text = "", close = true)
    return when (val result = tagLabel(text)) {
        is LabelResult.Valid -> InlineTagDoneResult(text = "", submit = result.label.takeUnless { it in mine })
        is LabelResult.Invalid -> InlineTagDoneResult(text = text)
    }
}

/**
 * Labels to offer with one tap: the place's own top tags on Pubky (that the user did not use yet),
 * then the words of its OpenStreetMap category and cuisine and of the category the map showed, each
 * as a valid label, without repeats.
 */
fun tagSuggestions(
    page: PlacePageState?,
    mine: Set<String>,
): List<String> {
    val fromPubky =
        page
            ?.social
            ?.tags
            .orEmpty()
            .sortedByDescending { it.count }
            .map { it.label }
    val card = page?.card
    val categoryWords =
        listOfNotNull(
            card?.category?.substringAfter('/'),
            page?.place?.category,
        ) + page?.osm?.cuisine.orEmpty()
    return (fromPubky + categoryWords)
        .mapNotNull { (tagLabel(it) as? LabelResult.Valid)?.label }
        .filter { it !in mine && it !in NOT_LABELS }
        .distinct()
        .take(MAX_SUGGESTIONS)
}

/** OSM values that say nothing as a tag. */
private val NOT_LABELS = setOf("yes", "no", "point", "other", "unknown")
