package to.pubky.maps.offline

/** Ktor's Darwin engine maps NSURLErrorTimedOut to Ktor's own SocketTimeoutException. */
internal actual fun isPlatformTimeout(e: Throwable): Boolean = false
