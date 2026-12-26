package to.pubky.maps.osm

/** Cryptographically random bytes for OAuth 2 PKCE verifiers and `state` nonces. */
internal expect fun secureRandomBytes(count: Int): ByteArray
