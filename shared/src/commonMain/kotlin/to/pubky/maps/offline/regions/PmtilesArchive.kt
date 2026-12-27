package to.pubky.maps.offline.regions

import okio.FileHandle
import okio.FileSystem
import okio.Path
import kotlin.concurrent.Volatile

/**
 * The map tiles of a region pack: one PMTiles file (version 3), read in place.
 *
 * A pack holds every vector tile of zoom 0 to 14 that touches its region, cut whole from the planet
 * file, so a tile two neighbouring packs share is the same in both. The file starts with a header
 * of [HEADER_LENGTH] bytes; a tile is found by its place on a Hilbert curve ([tileId]) in the root
 * directory, which names the tile's bytes or a leaf directory that does (at most [MAX_DEPTH]
 * directories deep). Packs are written with gzip for the directories and the tiles, the one
 * compression MapLibre's own PMTiles reader takes too (parts stored without compression are read
 * as they are). [gunzip] unpacks both: it is given the gzip bytes and the most bytes they may
 * unpack to ([MAX_DIRECTORY_BYTES], [MAX_TILE_BYTES]), and must throw rather than give more, so a
 * damaged or hostile pack cannot fill the phone's memory.
 *
 * Every call reads from disk and blocks. Reads may run at the same time from several threads.
 */
class PmtilesArchive private constructor(
    private val file: FileHandle,
    private val size: Long,
    val header: PmtilesHeader,
    private val root: Directory,
    private val gunzip: (bytes: ByteArray, limit: Int) -> ByteArray,
) : AutoCloseable {
    private val leaves = LeafCache(LEAF_CACHE_SIZE)

    /**
     * The tile at [z]/[x]/[y] unpacked (a Mapbox Vector Tile for a map pack), or null when the pack
     * has none: a zoom it does not hold, a place outside the world or outside its region.
     */
    fun tile(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? {
        if (z < header.minZoom || z > header.maxZoom) return null
        val id = tileId(z, x, y) ?: return null
        var directory = root
        repeat(MAX_DEPTH) {
            val entry = directory.find(id)
            if (entry < 0) return null
            val offset = directory.offsets[entry]
            val length = directory.lengths[entry]
            val run = directory.runLengths[entry]
            if (run != 0L) {
                if (id - directory.tileIds[entry] >= run) return null
                val stored = read(header.tileDataOffset, header.tileDataLength, offset, length, MAX_TILE_BYTES)
                return unpackTileBytes(header, stored, gunzip)
            }
            directory = leaf(offset, length)
        }
        throw PmtilesFormatException("The pack's directories are nested deeper than $MAX_DEPTH")
    }

    override fun close() = file.close()

    private fun leaf(
        offset: Long,
        length: Int,
    ): Directory =
        leaves.get(offset)
            ?: parseDirectoryBytes(
                header,
                read(header.leafDirectoriesOffset, header.leafDirectoriesLength, offset, length, MAX_DIRECTORY_BYTES),
                gunzip,
            ).also { leaves.put(offset, it) }

    /** [length] bytes at [offset] of the section that starts at [sectionOffset] and is [sectionLength] long. */
    private fun read(
        sectionOffset: Long,
        sectionLength: Long,
        offset: Long,
        length: Int,
        limit: Int,
    ): ByteArray {
        val absoluteOffset = validatedSectionOffset(sectionOffset, sectionLength, offset, length, limit)
        return readAt(absoluteOffset, length)
    }

    private fun readAt(
        offset: Long,
        length: Int,
    ): ByteArray {
        if (offset < 0 || offset > size - length) throw PmtilesFormatException("The pack ends before byte ${offset + length}")
        val bytes = ByteArray(length)
        var done = 0
        while (done < length) {
            val read = file.read(offset + done, bytes, done, length - done)
            if (read <= 0) throw PmtilesFormatException("The pack ends before byte ${offset + length}")
            done += read
        }
        return bytes
    }

    companion object {
        const val HEADER_LENGTH = 127

        /** The spec's limit: a root directory and up to three levels of leaf directories. */
        const val MAX_DEPTH = 4

        /** The highest zoom a tile id is defined for. */
        const val MAX_ZOOM = 26

        /**
         * The most a directory may take, stored or unpacked: 2 MB. The largest of Switzerland's and
         * Baden-Württemberg's packs unpacks to 23 kB. A directory of 2 MB may name at most 512 k
         * entries (four bytes each at least), which the reader holds in about 14 MB.
         */
        internal const val MAX_DIRECTORY_BYTES = 2 shl 20

        /**
         * The most a tile may take, stored or unpacked: 8 MB. Switzerland's largest tile unpacks to
         * 530 kB, Baden-Württemberg's to 461 kB. A tile is read and unpacked in memory, so this caps
         * what one damaged or hostile tile can ask of the phone.
         */
        internal const val MAX_TILE_BYTES = 8 shl 20

        /** Leaf directories kept unpacked; one holds the tiles around a place at one zoom. */
        internal const val LEAF_CACHE_SIZE = 16

        /**
         * Opens the pack at [path]. Throws [PmtilesFormatException] for a file that is not a PMTiles
         * version 3 file or is compressed with something other than gzip (or nothing), and okio's
         * IOException when the file cannot be read.
         */
        fun open(
            fileSystem: FileSystem,
            path: Path,
            gunzip: (bytes: ByteArray, limit: Int) -> ByteArray,
        ): PmtilesArchive {
            val file = fileSystem.openReadOnly(path)
            try {
                val size = file.size()
                if (size < HEADER_LENGTH) throw PmtilesFormatException("The file is too short for a pack")
                val head = ByteArray(HEADER_LENGTH)
                var done = 0
                while (done < HEADER_LENGTH) {
                    val read = file.read(done.toLong(), head, done, HEADER_LENGTH - done)
                    if (read <= 0) throw PmtilesFormatException("The file is too short for a pack")
                    done += read
                }
                val header = PmtilesHeader.parse(head)
                val archive = PmtilesArchive(file, size, header, Directory.EMPTY, gunzip)
                val stored =
                    archive.read(
                        0,
                        size,
                        header.rootDirectoryOffset,
                        header.rootDirectoryLength.toIntOrThrow(),
                        MAX_DIRECTORY_BYTES,
                    )
                return PmtilesArchive(file, size, header, parseDirectoryBytes(header, stored, gunzip), gunzip)
            } catch (e: Throwable) {
                file.close()
                throw e
            }
        }

        /**
         * Where the tile [z]/[x]/[y] lies in a pack: the tiles of the lower zooms come first, then
         * the tile's place on the Hilbert curve of its zoom. Null outside zoom 0 to [MAX_ZOOM] or
         * outside the zoom's grid.
         */
        fun tileId(
            z: Int,
            x: Int,
            y: Int,
        ): Long? {
            if (z !in 0..MAX_ZOOM) return null
            val side = 1L shl z
            if (x < 0 || y < 0 || x >= side || y >= side) return null
            // The tiles of zoom 0 to z - 1: 1 + 4 + 16 + ...
            var id = ((1L shl (2 * z)) - 1) / 3
            var px = x.toLong()
            var py = y.toLong()
            var s = side shr 1
            while (s > 0) {
                val rx = if (px and s != 0L) 1L else 0L
                val ry = if (py and s != 0L) 1L else 0L
                id += s * s * ((3 * rx) xor ry)
                if (ry == 0L) {
                    if (rx == 1L) {
                        px = s - 1 - px
                        py = s - 1 - py
                    }
                    val swap = px
                    px = py
                    py = swap
                }
                s = s shr 1
            }
            return id
        }

        internal fun Long.toIntOrThrow(): Int =
            if (this in 0..Int.MAX_VALUE) toInt() else throw PmtilesFormatException("The pack names a part of $this bytes")
    }
}

internal fun validatedSectionOffset(
    sectionOffset: Long,
    sectionLength: Long,
    offset: Long,
    length: Int,
    limit: Int,
): Long {
    if (length <= 0 || length > limit || offset < 0 || offset > sectionLength - length) {
        throw PmtilesFormatException("The pack names $length bytes at $offset, outside its $sectionLength bytes")
    }
    return sectionOffset + offset
}

internal fun unpackPmtilesBytes(
    stored: ByteArray,
    limit: Int,
    gunzip: (bytes: ByteArray, limit: Int) -> ByteArray,
): ByteArray {
    val unpacked =
        try {
            gunzip(stored, limit)
        } catch (e: Exception) {
            throw PmtilesFormatException("A part of the pack could not be unpacked: ${e.message}")
        }
    if (unpacked.size > limit) throw PmtilesFormatException("A part of the pack unpacks to more than $limit bytes")
    return unpacked
}

internal fun parseDirectoryBytes(
    header: PmtilesHeader,
    stored: ByteArray,
    gunzip: (bytes: ByteArray, limit: Int) -> ByteArray,
): Directory =
    parseDirectory(
        if (header.internalCompression == PmtilesHeader.COMPRESSION_GZIP) {
            unpackPmtilesBytes(stored, PmtilesArchive.MAX_DIRECTORY_BYTES, gunzip)
        } else {
            stored
        },
    )

internal fun unpackTileBytes(
    header: PmtilesHeader,
    stored: ByteArray,
    gunzip: (bytes: ByteArray, limit: Int) -> ByteArray,
): ByteArray {
    val gzip = header.tileCompression == PmtilesHeader.COMPRESSION_GZIP && stored.isGzip()
    return if (gzip) unpackPmtilesBytes(stored, PmtilesArchive.MAX_TILE_BYTES, gunzip) else stored
}

/** A file that is not a pack this reader can read. */
class PmtilesFormatException(
    message: String,
    val sourceUrl: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/** The first [PmtilesArchive.HEADER_LENGTH] bytes of a pack: where its parts are and what it holds. */
data class PmtilesHeader(
    val rootDirectoryOffset: Long,
    val rootDirectoryLength: Long,
    val metadataOffset: Long,
    val metadataLength: Long,
    val leafDirectoriesOffset: Long,
    val leafDirectoriesLength: Long,
    val tileDataOffset: Long,
    val tileDataLength: Long,
    /** How many tiles the pack answers for, a tile stored once for several places counted for each. */
    val addressedTiles: Long,
    val internalCompression: Int,
    val tileCompression: Int,
    val tileType: Int,
    val minZoom: Int,
    val maxZoom: Int,
    /** The box around the pack's tiles, in degrees. */
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
) {
    companion object {
        const val COMPRESSION_NONE = 1
        const val COMPRESSION_GZIP = 2

        /** Mapbox Vector Tiles. */
        const val TILE_TYPE_MVT = 1
        private const val VERSION = 3
        private val magic = "PMTiles".encodeToByteArray()

        fun parse(bytes: ByteArray): PmtilesHeader {
            if (bytes.size < PmtilesArchive.HEADER_LENGTH || !magic.indices.all { bytes[it] == magic[it] }) {
                throw PmtilesFormatException("The file is not a PMTiles file")
            }
            val version = bytes[magic.size].toInt()
            if (version != VERSION) throw PmtilesFormatException("The pack is PMTiles version $version, not $VERSION")
            val header =
                PmtilesHeader(
                    rootDirectoryOffset = bytes.long(8),
                    rootDirectoryLength = bytes.long(16),
                    metadataOffset = bytes.long(24),
                    metadataLength = bytes.long(32),
                    leafDirectoriesOffset = bytes.long(40),
                    leafDirectoriesLength = bytes.long(48),
                    tileDataOffset = bytes.long(56),
                    tileDataLength = bytes.long(64),
                    addressedTiles = bytes.long(72),
                    internalCompression = bytes[97].toInt(),
                    tileCompression = bytes[98].toInt(),
                    tileType = bytes[99].toInt(),
                    minZoom = bytes[100].toInt() and 0xff,
                    maxZoom = bytes[101].toInt() and 0xff,
                    west = bytes.int(102) / 1e7,
                    south = bytes.int(106) / 1e7,
                    east = bytes.int(110) / 1e7,
                    north = bytes.int(114) / 1e7,
                )
            for (compression in listOf(header.internalCompression, header.tileCompression)) {
                if (compression != COMPRESSION_NONE && compression != COMPRESSION_GZIP) {
                    throw PmtilesFormatException("The pack is compressed with method $compression; only gzip or none is read")
                }
            }
            val parts =
                listOf(
                    header.rootDirectoryOffset to header.rootDirectoryLength,
                    header.metadataOffset to header.metadataLength,
                    header.leafDirectoriesOffset to header.leafDirectoriesLength,
                    header.tileDataOffset to header.tileDataLength,
                )
            if (parts.any { (offset, length) -> offset < 0 || length < 0 } || header.minZoom > header.maxZoom) {
                throw PmtilesFormatException("The pack's header is damaged")
            }
            return header
        }

        private fun ByteArray.long(at: Int): Long =
            (0 until 8).fold(0L) { value, i ->
                value or
                    ((this[at + i].toLong() and 0xff) shl (8 * i))
            }

        private fun ByteArray.int(at: Int): Int = (0 until 4).fold(0) { value, i -> value or ((this[at + i].toInt() and 0xff) shl (8 * i)) }
    }
}

/**
 * One directory of a pack, its entries in the order of their tile ids. An entry with a run length
 * names the bytes of that many tiles in a row (the same bytes for each); one with a run length of 0
 * names a leaf directory for the tiles from its id on.
 */
internal class Directory(
    val tileIds: LongArray,
    val runLengths: LongArray,
    val lengths: IntArray,
    val offsets: LongArray,
) {
    /** The last entry whose tile id is at most [id], or -1. */
    fun find(id: Long): Int {
        var low = 0
        var high = tileIds.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (tileIds[middle] <= id) low = middle + 1 else high = middle - 1
        }
        return high
    }

    companion object {
        val EMPTY = Directory(LongArray(0), LongArray(0), IntArray(0), LongArray(0))
    }
}

/**
 * Reads an unpacked directory: the number of entries, then for all entries in turn the steps
 * between their tile ids, their run lengths, their lengths and their offsets, each a varint. An
 * offset is stored plus one; 0 stands for "right after the entry before".
 */
internal fun parseDirectory(bytes: ByteArray): Directory {
    val reader = Varints(bytes)
    val count = reader.next()
    // Every entry takes at least four bytes, one for each of its numbers.
    if (count < 0 || count > bytes.size / 4) throw PmtilesFormatException("A directory of the pack is damaged")
    val n = count.toInt()
    val tileIds = LongArray(n)
    val runLengths = LongArray(n)
    val lengths = IntArray(n)
    val offsets = LongArray(n)
    var id = 0L
    for (i in 0 until n) {
        // The ids rise from entry to entry (the first may be 0); a step back would break the search.
        val step = reader.next()
        if (step < 0 || (step == 0L && i > 0) || id + step < id) throw PmtilesFormatException("A directory of the pack is damaged")
        id += step
        tileIds[i] = id
    }
    for (i in 0 until n) runLengths[i] = reader.next()
    for (i in 0 until n) {
        val length = reader.next()
        if (length <= 0 || length > Int.MAX_VALUE) throw PmtilesFormatException("A directory of the pack is damaged")
        lengths[i] = length.toInt()
    }
    for (i in 0 until n) {
        val stored = reader.next()
        offsets[i] = if (stored == 0L && i > 0) offsets[i - 1] + lengths[i - 1] else stored - 1
    }
    if (runLengths.any { it < 0 } || offsets.any { it < 0 }) throw PmtilesFormatException("A directory of the pack is damaged")
    return Directory(tileIds, runLengths, lengths, offsets)
}

private class Varints(
    private val bytes: ByteArray,
) {
    private var at = 0

    fun next(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            if (at >= bytes.size || shift > 63) throw PmtilesFormatException("A directory of the pack is damaged")
            val byte = bytes[at++].toInt()
            value = value or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return value
            shift += 7
        }
    }
}

/**
 * The last [capacity] leaf directories read, by their offset. Each change swaps in a new map, so
 * reads from several threads need no lock; two threads that add at once may keep only one of the
 * two, which is then read again when next needed.
 */
internal class LeafCache(
    private val capacity: Int,
) {
    @Volatile
    private var entries: Map<Long, Directory> = emptyMap()

    fun get(offset: Long): Directory? = entries[offset]

    fun put(
        offset: Long,
        directory: Directory,
    ) {
        val kept = entries.entries.toList().takeLast(capacity - 1)
        entries =
            LinkedHashMap<Long, Directory>().apply {
                for ((key, value) in kept) if (key != offset) put(key, value)
                put(offset, directory)
            }
    }
}

private fun ByteArray.isGzip(): Boolean = size >= 2 && this[0] == 0x1f.toByte() && this[1] == 0x8b.toByte()
