package to.pubky.maps.config

/** What an address answered when asked, before it joins a server list, whether it is the list's service. */
sealed interface ServerCheck {
    /** It answered as the service. */
    data object Accepted : ServerCheck

    /** It answered, but not as a server the app can use: [reason] says why, and it is not added. */
    data class Refused(
        val reason: String,
    ) : ServerCheck

    /**
     * It did not answer: no connection, a timeout or a server error. It may be down for a while or the
     * phone offline, so the user may add it anyway; [reason] says what happened.
     */
    data class Unreachable(
        val reason: String,
    ) : ServerCheck
}

/**
 * Asks an address whether it is a server of [kind] (a name the user knows, as "Pinakes") before it
 * joins a server list.
 */
class ServerChecker(
    val kind: String,
    val check: suspend (url: String) -> ServerCheck,
)
