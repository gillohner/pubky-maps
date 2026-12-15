package to.pubky.maps.account

/** Length of a pubky in z-base-32. */
private const val Z32_LENGTH = 52

/**
 * How a person reads a public key: its z-base-32 form shortened to its first and last four characters,
 * e.g. `8pin…mfye`. A full key written with a `pubky` prefix (`pubky<z32>`, the SDK's display form) is
 * read as its z32, so a key never shows with the prefix.
 */
fun shortPubkyId(publicKey: String): String {
    val z32 = publicKey.removePrefix("pubky").takeIf { it.length == Z32_LENGTH } ?: publicKey
    return if (z32.length <= 12) z32 else "${z32.take(4)}…${z32.takeLast(4)}"
}
