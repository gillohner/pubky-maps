package to.pubky.maps.offline

import java.net.SocketTimeoutException

/** Whether [e] is a JVM/Android platform socket timeout (connect, TLS handshake, or read). */
internal actual fun isPlatformTimeout(e: Throwable): Boolean = e is SocketTimeoutException
