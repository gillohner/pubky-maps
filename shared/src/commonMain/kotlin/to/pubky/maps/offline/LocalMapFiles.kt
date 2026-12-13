package to.pubky.maps.offline

/**
 * Map files kept on the phone that answer for an address of their own: a style, its fonts and
 * sprite, and the tiles of region packs ([to.pubky.maps.offline.regions.PmtilesArchive]). The map
 * asks for them as for a server's, and [OfflineMapResources] answers from here instead of the
 * network, with or without a connection.
 */
interface LocalMapFiles {
    /**
     * Whether [url] is one of these files' addresses. MapLibre asks on its own threads for every
     * request of the map, so this must answer at once, without reading the disk.
     */
    fun holds(url: String): Boolean

    /** The file at [url], an address [holds] took. May block on disk. */
    suspend fun read(url: String): LocalMapFile
}

sealed interface LocalMapFile {
    class Bytes(
        val bytes: ByteArray,
    ) : LocalMapFile

    /** A tile outside the packs on the phone: the map draws nothing there and reports no error. */
    data object Empty : LocalMapFile

    /** No such file on the phone. */
    data object Missing : LocalMapFile
}
