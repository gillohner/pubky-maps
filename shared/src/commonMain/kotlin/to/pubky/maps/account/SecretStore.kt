package to.pubky.maps.account

/**
 * Small secrets kept on this phone only, encrypted with a key the user's device holds (Android:
 * Keystore). Values are never logged.
 */
interface SecretStore {
    suspend fun read(name: String): String?

    suspend fun write(
        name: String,
        value: String,
    )

    /** Throws when [name] stays stored. */
    suspend fun delete(name: String)

    /** Whether [name] is stored, without reading it: also one that could not be decrypted. */
    suspend fun has(name: String): Boolean = read(name) != null

    /**
     * Marks [name] as present without needing encryption, for presence-only flags such as
     * [SIGNED_OUT] checked with [has]; does not need to be readable with [read].
     */
    suspend fun mark(name: String) = write(name, "")

    companion object {
        /** The session's credential, while signed in. */
        const val SESSION = "session"

        /** A running sign-in's state, only while it runs. */
        const val PENDING_SIGN_IN = "pending-sign-in"

        /** Empty; from a sign-out's start until [SESSION] and [PENDING_SIGN_IN] are gone. No sign-in under it. */
        const val SIGNED_OUT = "signed-out"

        /** The OpenStreetMap OAuth 2 session, while signed in. */
        const val OSM_SESSION = "osm-session"

        /** A running OpenStreetMap OAuth 2 PKCE sign-in, only while it runs. */
        const val OSM_PENDING_SIGN_IN = "osm-pending-sign-in"
    }
}
