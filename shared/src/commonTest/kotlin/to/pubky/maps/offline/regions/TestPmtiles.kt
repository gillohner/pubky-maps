package to.pubky.maps.offline.regions

/** A tile's place: zoom, column, row. */
internal data class Zxy(
    val z: Int,
    val x: Int,
    val y: Int,
)

/**
 * A PMTiles version 3 file holding [tiles], as a pack is written: the tiles in the order of their
 * ids, bytes that repeat stored once (tiles in a row as one entry with a run length), and with
 * [leafEntries] above 0 a root directory that names leaf directories of that many entries each.
 * [pack] compresses each directory, the metadata and each tile, and [compression] is what the header
 * says of both.
 */
internal fun pmtilesOf(
    tiles: Map<Zxy, ByteArray>,
    compression: Int = PmtilesHeader.COMPRESSION_NONE,
    pack: (ByteArray) -> ByteArray = { it },
    leafEntries: Int = 0,
    metadata: String = "{}",
): ByteArray {
    class Entry(
        val id: Long,
        var run: Long,
        val offset: Long,
        val length: Int,
    )

    val data = ArrayList<Byte>()
    val stored = HashMap<List<Byte>, Pair<Long, Int>>()
    val entries = ArrayList<Entry>()
    for ((place, bytes) in tiles.entries.sortedBy { PmtilesArchive.tileId(it.key.z, it.key.x, it.key.y)!! }) {
        val id = PmtilesArchive.tileId(place.z, place.x, place.y)!!
        val known = stored[bytes.toList()]
        val last = entries.lastOrNull()
        if (known != null && last != null && last.offset == known.first && last.id + last.run == id) {
            last.run++
            continue
        }
        val at =
            known ?: pack(bytes).let { packed ->
                (data.size.toLong() to packed.size).also {
                    data += packed.toList()
                    stored[bytes.toList()] = it
                }
            }
        entries += Entry(id, 1, at.first, at.second)
    }

    fun directory(of: List<Entry>): ByteArray {
        val out = ArrayList<Byte>()
        out.varint(of.size.toLong())
        var before = 0L
        for (entry in of) {
            out.varint(entry.id - before)
            before = entry.id
        }
        for (entry in of) out.varint(entry.run)
        for (entry in of) out.varint(entry.length.toLong())
        of.forEachIndexed { i, entry ->
            val follows = i > 0 && entry.offset == of[i - 1].offset + of[i - 1].length
            out.varint(if (follows) 0 else entry.offset + 1)
        }
        return pack(out.toByteArray())
    }

    val leaves = ArrayList<Byte>()
    val root =
        if (leafEntries <= 0) {
            directory(entries)
        } else {
            directory(
                entries.chunked(leafEntries).map { chunk ->
                    val leaf = directory(chunk)
                    Entry(chunk.first().id, 0, leaves.size.toLong(), leaf.size).also { leaves += leaf.toList() }
                },
            )
        }
    val meta = pack(metadata.encodeToByteArray())

    val header = ByteArray(PmtilesArchive.HEADER_LENGTH)
    "PMTiles".encodeToByteArray().copyInto(header)
    header[7] = 3
    var at = PmtilesArchive.HEADER_LENGTH.toLong()
    for ((field, part) in listOf(8 to root.size, 24 to meta.size, 40 to leaves.size, 56 to data.size)) {
        header.long(field, at)
        header.long(field + 8, part.toLong())
        at += part
    }
    header.long(72, tiles.size.toLong())
    header.long(80, entries.size.toLong())
    header.long(88, stored.size.toLong())
    header[96] = 1
    header[97] = compression.toByte()
    header[98] = compression.toByte()
    header[99] = PmtilesHeader.TILE_TYPE_MVT.toByte()
    header[100] = tiles.keys.minOf { it.z }.toByte()
    header[101] = tiles.keys.maxOf { it.z }.toByte()
    // The box around Liechtenstein, as a pack of it has.
    header.int(102, 94_711_000)
    header.int(106, 470_477_000)
    header.int(110, 96_362_000)
    header.int(114, 472_713_000)
    return header + root + meta + leaves.toByteArray() + data.toByteArray()
}

private fun MutableList<Byte>.varint(value: Long) {
    var rest = value
    while (rest >= 0x80) {
        add(((rest and 0x7f) or 0x80).toByte())
        rest = rest ushr 7
    }
    add(rest.toByte())
}

internal fun ByteArray.long(
    at: Int,
    value: Long,
) {
    for (i in 0 until 8) this[at + i] = (value ushr (8 * i)).toByte()
}

private fun ByteArray.int(
    at: Int,
    value: Int,
) {
    for (i in 0 until 4) this[at + i] = (value ushr (8 * i)).toByte()
}
