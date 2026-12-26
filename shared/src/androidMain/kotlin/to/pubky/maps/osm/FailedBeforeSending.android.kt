package to.pubky.maps.osm

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/**
 * The failures of Android's HttpURLConnection that come before any byte of the request goes out: the
 * name not found (no network, or no DNS), the connection refused or with no route, the TLS handshake
 * failed, or connecting timed out. Ktor's Android engine opens a note's connection (to write its form)
 * before it wraps timeouts, so a TCP connect timeout comes as a plain [SocketTimeoutException].
 * Once connected, OkHttp 2.7 on Android runs the TLS handshake under the 60 s read timeout, so a
 * stalled handshake hits [osmHttpClient]'s 15 s request timeout first (`NoAnswer`); once the form
 * went out, a plain [SocketTimeoutException] cannot come because the engine closes the connection
 * on request timeout. A reset after connecting is not one of them: the server may have the note.
 */
internal actual fun failedBeforeSending(e: Throwable): Boolean =
    e is UnknownHostException ||
        e is ConnectException ||
        e is NoRouteToHostException ||
        e is SSLHandshakeException ||
        e is SocketTimeoutException
