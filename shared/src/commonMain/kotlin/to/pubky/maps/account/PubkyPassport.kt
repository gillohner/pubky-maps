package to.pubky.maps.account

import androidx.compose.runtime.Composable

/**
 * Pubky Passport's page that approves the sign-in [link]: `<origin>/authorize#d=<link>`, the link
 * URL-encoded exactly once (as `encodeURIComponent`), in the fragment, so it never reaches Passport's
 * server or a log (Passport refuses a query string there).
 */
fun passportAuthorizeUrl(
    origin: String,
    link: String,
): String = "${origin.trimEnd('/')}/authorize#d=${encodeUriComponent(link)}"

private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()"
private const val HEX = "0123456789ABCDEF"

/** JavaScript's `encodeURIComponent`: every UTF-8 byte but its unreserved characters as `%XX`. */
internal fun encodeUriComponent(value: String): String =
    buildString {
        for (byte in value.encodeToByteArray()) {
            val b = byte.toInt() and 0xFF
            val char = b.toChar()
            if (b < 0x80 && char in UNRESERVED) {
                append(char)
            } else {
                append('%').append(HEX[b shr 4]).append(HEX[b and 0x0F])
            }
        }
    }

/**
 * Opens a web page in a browser tab over the app, the browser's own storage with it (Passport keeps its
 * identities there; never a web view of the app). False when no browser took it.
 */
@Composable
expect fun rememberBrowserTabOpener(): (url: String) -> Boolean
