package to.pubky.maps.offline.regions

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import to.pubky.maps.offline.regions.PmtilesArchive.Companion.toIntOrThrow
import kotlin.math.min

/**
 * Streams tiles from a remote PMTiles version 3 archive using bounded HTTP Range reads ([readRange]).
 *
 * The first request fetches up to [INITIAL_READ_BYTES] (16 KB, covering the header and almost
 * every root directory in a single round trip); leaf directories and decoded tiles are cached in
 * memory so panning and zooming avoid repeating requests.
 */
class RemotePmtilesArchive(
    private val size: Long,
    private val readRange: suspend (offset: Long, length: Int) -> ByteArray,
    private val gunzip: (bytes: ByteArray, limit: Int) -> ByteArray,
) {
    private class Index(
        val header: PmtilesHeader,
        val root: Directory,
    )

    private val initMutex = Mutex()
    private val leafMutex = Mutex()
    private val tileMutex = Mutex()
    private var index: Index? = null
    private val leaves = LeafCache(PmtilesArchive.LEAF_CACHE_SIZE)
    private val tiles = LinkedHashMap<Long, ByteArray>()

    /**
     * Returns the unpacked tile bytes at [z]/[x]/[y], or null when the archive does not contain
     * that tile. Throws [PmtilesFormatException] on malformed PMTiles data or [okio.IOException] on
     * transport errors.
     */
    suspend fun tile(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? {
        val loaded = ensureIndex()
        val header = loaded.header
        if (z < header.minZoom || z > header.maxZoom) return null
        val id = PmtilesArchive.tileId(z, x, y) ?: return null
        tileMutex.withLock { tiles.remove(id)?.also { tiles[id] = it } }?.let { return it }
        var directory = loaded.root
        repeat(PmtilesArchive.MAX_DEPTH) {
            val entry = directory.find(id)
            if (entry < 0) return null
            val offset = directory.offsets[entry]
            val length = directory.lengths[entry]
            val run = directory.runLengths[entry]
            if (run != 0L) {
                if (id - directory.tileIds[entry] >= run) return null
                val absoluteOffset =
                    validatedSectionOffset(
                        header.tileDataOffset,
                        header.tileDataLength,
                        offset,
                        length,
                        PmtilesArchive.MAX_TILE_BYTES,
                    )
                val stored = readExact(absoluteOffset, length)
                val unpacked = unpackTileBytes(header, stored, gunzip)
                cacheTile(id, unpacked)
                return unpacked
            }
            directory = leaf(header, offset, length)
        }
        throw PmtilesFormatException("The pack's directories are nested deeper than ${PmtilesArchive.MAX_DEPTH}")
    }

    private suspend fun ensureIndex(): Index {
        index?.let { return it }
        return initMutex.withLock {
            index?.let { return@withLock it }
            if (size < PmtilesArchive.HEADER_LENGTH) throw PmtilesFormatException("The file is too short for a pack")
            val headLen = min(size, INITIAL_READ_BYTES).toInt()
            val initial = readExact(0L, headLen)
            val header = PmtilesHeader.parse(initial)
            val rootLength = header.rootDirectoryLength.toIntOrThrow()
            val rootEnd =
                validatedSectionOffset(
                    0L,
                    size,
                    header.rootDirectoryOffset,
                    rootLength,
                    PmtilesArchive.MAX_DIRECTORY_BYTES,
                ) + rootLength
            val rootBytes =
                if (rootEnd <= initial.size.toLong()) {
                    initial.copyOfRange(header.rootDirectoryOffset.toInt(), rootEnd.toInt())
                } else {
                    readExact(header.rootDirectoryOffset, rootLength)
                }
            Index(header, parseDirectoryBytes(header, rootBytes, gunzip)).also { index = it }
        }
    }

    private suspend fun leaf(
        header: PmtilesHeader,
        offset: Long,
        length: Int,
    ): Directory {
        leaves.get(offset)?.let { return it }
        return leafMutex.withLock {
            leaves.get(offset)?.let { return@withLock it }
            val absoluteOffset =
                validatedSectionOffset(
                    header.leafDirectoriesOffset,
                    header.leafDirectoriesLength,
                    offset,
                    length,
                    PmtilesArchive.MAX_DIRECTORY_BYTES,
                )
            val stored = readExact(absoluteOffset, length)
            parseDirectoryBytes(header, stored, gunzip).also { leaves.put(offset, it) }
        }
    }

    private suspend fun cacheTile(
        id: Long,
        bytes: ByteArray,
    ) {
        tileMutex.withLock {
            tiles.remove(id)
            tiles[id] = bytes
            while (tiles.size > TILE_CACHE_SIZE) {
                val oldest = tiles.entries.firstOrNull()?.key ?: break
                tiles.remove(oldest)
            }
        }
    }

    private suspend fun readExact(
        offset: Long,
        length: Int,
    ): ByteArray {
        if (offset < 0 || offset > size - length) throw PmtilesFormatException("The pack ends before byte ${offset + length}")
        val bytes = readRange(offset, length)
        if (bytes.size != length) throw PmtilesFormatException("Expected $length bytes at $offset, got ${bytes.size}")
        return bytes
    }

    companion object {
        internal const val INITIAL_READ_BYTES = 16_384L
        internal const val TILE_CACHE_SIZE = 64
    }
}
