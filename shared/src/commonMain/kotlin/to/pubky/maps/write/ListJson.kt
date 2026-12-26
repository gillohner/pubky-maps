package to.pubky.maps.write

/** A list's description as sent, kept and shown: trimmed with the spec's whitespace, null when there is
 * none (the spec refuses a blank one). */
internal fun listDescription(description: String?): String? = description?.let(::frozenTrim)?.ifEmpty { null }

/** A collection place note as sent, kept and shown: trimmed with the spec's whitespace, null when blank. */
internal fun listItemNote(note: String?): String? = note?.let(::frozenTrim)?.ifEmpty { null }

/** A list's name as sent: trimmed with the spec's whitespace, null when it is blank (the spec refuses it). */
internal fun listName(name: String): String? = frozenTrim(name).ifEmpty { null }

/** Whether a list post URI is under `/priv`, and its post id; null when it is not a post URI. */
internal fun listAddress(uri: String): Pair<Boolean, String>? {
    val private = "/priv/social/v1/posts/" in uri
    val marker = if (private) "/priv/social/v1/posts/" else "/pub/social/v1/posts/"
    if (!uri.startsWith("pubky://") || marker !in uri) return null
    val id = uri.substringAfter(marker).takeIf { it.isNotEmpty() && '/' !in it } ?: return null
    return private to id
}
