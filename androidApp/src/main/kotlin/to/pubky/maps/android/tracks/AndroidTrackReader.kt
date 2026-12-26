package to.pubky.maps.android.tracks

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import to.pubky.maps.tracks.TrackFile
import to.pubky.maps.tracks.TrackFiles
import to.pubky.maps.tracks.TrackReader
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Reads a GPX file another app handed over through [resolver], off the main thread: its name and
 * size from the provider, then at most [TrackFiles.MAX_BYTES] of it decoded to text (BOM, XML
 * `encoding`, or strict UTF-8 falling back to Windows-1252). A file the provider says is larger is
 * not opened; one that turns out larger is not kept.
 */
class AndroidTrackReader(
    private val resolver: ContentResolver,
    private val maxBytes: Long = TrackFiles.MAX_BYTES,
) : TrackReader {
    override suspend fun read(uri: String): TrackFile =
        withContext(Dispatchers.IO) {
            val file = Uri.parse(uri)
            val (name, size) = nameAndSize(file)
            if (size != null && size > maxBytes) return@withContext TrackFile.TooLarge
            val stream = resolver.openInputStream(file) ?: return@withContext TrackFile.Unreadable
            val bytes =
                stream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(BUFFER_BYTES)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) return@withContext TrackFile.TooLarge
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
            TrackFile.Read(name = name, text = decodeGpxBytes(bytes))
        }

    /**
     * The file's display name and size as its provider knows them; nulls where it says nothing or
     * cannot be asked (the file is read anyway).
     */
    private fun nameAndSize(file: Uri): Pair<String?, Long?> =
        try {
            queryNameAndSize(file)
        } catch (e: Exception) {
            null to null
        }

    private fun queryNameAndSize(file: Uri): Pair<String?, Long?> =
        resolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val nameAt = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeAt = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name = if (nameAt >= 0 && !cursor.isNull(nameAt)) cursor.getString(nameAt) else null
            val size = if (sizeAt >= 0 && !cursor.isNull(sizeAt)) cursor.getLong(sizeAt) else null
            name to size
        } ?: (null to null)

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}

/**
 * Decodes GPX [bytes] into text for display and UTF-8 storage/sharing, checking UTF-8/UTF-16 BOMs,
 * BOM-less UTF-16 XML starts, ASCII-compatible XML `encoding` declarations, and strict UTF-8 with
 * a Windows-1252 fallback (or UTF-8 replacement when a file declared as UTF-8 has nearly all
 * non-ASCII bytes valid). Rewrites any non-UTF-8 `encoding` attribute in the leading `<?xml ...?>`
 * declaration to `UTF-8`.
 */
internal fun decodeGpxBytes(bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    val bom = detectBom(bytes)
    if (bom != null) {
        val (offset, charset) = bom
        val decoded =
            if (charset == Charsets.UTF_8) {
                decodeUtf8OrLegacy(bytes, offset, preferUtf8 = true)
            } else {
                decodeWith(bytes, offset, charset)
            }
        return rewriteNonUtf8XmlEncoding(decoded)
    }

    detectBomlessUtf16(bytes)?.let { charset ->
        return rewriteNonUtf8XmlEncoding(decodeWith(bytes, 0, charset))
    }

    val prolog = String(bytes, 0, minOf(bytes.size, PROLOG_SCAN_BYTES), Charsets.ISO_8859_1)
    val declared =
        XML_ENCODING
            .find(prolog)
            ?.groupValues
            ?.get(2)
            ?.trim()
    if (declared == null) {
        return decodeUtf8OrLegacy(bytes, 0, preferUtf8 = false)
    }
    if (isUtf8Label(declared)) {
        return decodeUtf8OrLegacy(bytes, 0, preferUtf8 = true)
    }

    val charset = resolveDeclaredCharset(declared)
    val decoded =
        when {
            charset == Charsets.UTF_8 -> decodeUtf8OrLegacy(bytes, 0, preferUtf8 = true)
            charset == null -> decodeUtf8OrLegacy(bytes, 0, preferUtf8 = false)
            else -> decodeWith(bytes, 0, charset)
        }
    return rewriteNonUtf8XmlEncoding(decoded)
}

private val XML_ENCODING =
    Regex("""^(\s*<\?xml(?=\s)[^?]*?\bencoding\s*=\s*["'])([^"']+)(["'][^?]*\?>)""", RegexOption.IGNORE_CASE)
private val LATIN1_NAMES =
    setOf("iso-8859-1", "iso8859-1", "iso_8859-1", "latin1", "latin-1", "l1", "8859_1", "cp819", "ibm819")
private val ASCII_HEADER_STRING =
    "\t\n\r" + (' '..'}').filter { it != '\\' }.joinToString("")
private val ASCII_HEADER_BYTES = ASCII_HEADER_STRING.encodeToByteArray()
private const val PROLOG_SCAN_BYTES = 512

private fun isUtf8Label(name: String): Boolean {
    val clean = name.trim()
    return clean.equals("UTF-8", ignoreCase = true) || clean.equals("UTF8", ignoreCase = true)
}

private fun detectBom(bytes: ByteArray): Pair<Int, Charset>? =
    when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> {
            3 to Charsets.UTF_8
        }

        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> {
            2 to Charsets.UTF_16BE
        }

        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> {
            2 to Charsets.UTF_16LE
        }

        else -> {
            null
        }
    }

private fun detectBomlessUtf16(bytes: ByteArray): Charset? {
    if (bytes.size < 4) return null
    val isBe =
        bytes[0] == 0.toByte() &&
            bytes[1] == '<'.code.toByte() &&
            bytes[2] == 0.toByte() &&
            (bytes[3] == '?'.code.toByte() || bytes[3] == 'g'.code.toByte())
    if (isBe) return Charsets.UTF_16BE
    val isLe =
        bytes[0] == '<'.code.toByte() &&
            bytes[1] == 0.toByte() &&
            (bytes[2] == '?'.code.toByte() || bytes[2] == 'g'.code.toByte()) &&
            bytes[3] == 0.toByte()
    return if (isLe) Charsets.UTF_16LE else null
}

private fun legacySingleByteCharset(): Charset =
    if (Charset.isSupported("windows-1252")) Charset.forName("windows-1252") else Charsets.ISO_8859_1

private fun resolveDeclaredCharset(name: String): Charset? {
    if (name.lowercase() in LATIN1_NAMES) return legacySingleByteCharset()
    val charset =
        try {
            Charset.forName(name)
        } catch (_: IllegalArgumentException) {
            return null
        }
    // The encoding attribute was read byte-for-byte, so non-ASCII-compatible charsets (e.g. UTF-16)
    // cannot describe this file's bytes and must be ignored.
    return charset.takeIf(::mapsAsciiToSelf)
}

private fun mapsAsciiToSelf(charset: Charset): Boolean =
    try {
        charset
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(ASCII_HEADER_BYTES))
            .toString() == ASCII_HEADER_STRING
    } catch (_: CharacterCodingException) {
        false
    }

private fun decodeUtf8OrLegacy(
    bytes: ByteArray,
    offset: Int,
    preferUtf8: Boolean,
): String {
    decodeStrictUtf8(bytes, offset)?.let { return it }
    if (preferUtf8 && isMostlyValidUtf8(bytes, offset)) {
        return decodeWith(bytes, offset, Charsets.UTF_8)
    }
    return decodeWith(bytes, offset, legacySingleByteCharset())
}

private fun isMostlyValidUtf8(
    bytes: ByteArray,
    offset: Int,
): Boolean {
    var valid = 0
    var total = 0
    var i = offset
    while (i < bytes.size) {
        val b0 = bytes[i].toInt() and 0xFF
        if (b0 < 0x80) {
            i++
            continue
        }
        val len = utf8SequenceLength(bytes, i)
        if (len > 0) {
            valid += len
            total += len
            i += len
        } else {
            total++
            i++
        }
    }
    return valid > 0 && valid.toLong() * 4 >= total.toLong() * 3
}

private fun utf8SequenceLength(
    bytes: ByteArray,
    index: Int,
): Int {
    val b0 = bytes[index].toInt() and 0xFF
    return when {
        b0 in 0xC2..0xDF && index + 1 < bytes.size -> {
            val b1 = bytes[index + 1].toInt() and 0xFF
            if (b1 in 0x80..0xBF) 2 else 0
        }

        b0 in 0xE0..0xEF && index + 2 < bytes.size -> {
            val b1 = bytes[index + 1].toInt() and 0xFF
            val b2 = bytes[index + 2].toInt() and 0xFF
            val b1Valid =
                when (b0) {
                    0xE0 -> b1 in 0xA0..0xBF
                    0xED -> b1 in 0x80..0x9F
                    else -> b1 in 0x80..0xBF
                }
            if (b1Valid && b2 in 0x80..0xBF) 3 else 0
        }

        b0 in 0xF0..0xF4 && index + 3 < bytes.size -> {
            val b1 = bytes[index + 1].toInt() and 0xFF
            val b2 = bytes[index + 2].toInt() and 0xFF
            val b3 = bytes[index + 3].toInt() and 0xFF
            val b1Valid =
                when (b0) {
                    0xF0 -> b1 in 0x90..0xBF
                    0xF4 -> b1 in 0x80..0x8F
                    else -> b1 in 0x80..0xBF
                }
            if (b1Valid && b2 in 0x80..0xBF && b3 in 0x80..0xBF) 4 else 0
        }

        else -> {
            0
        }
    }
}

private fun decodeStrictUtf8(
    bytes: ByteArray,
    offset: Int,
): String? =
    try {
        Charsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

private fun decodeWith(
    bytes: ByteArray,
    offset: Int,
    charset: Charset,
): String =
    charset
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
        .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
        .toString()

private fun rewriteNonUtf8XmlEncoding(text: String): String {
    val match = XML_ENCODING.find(text) ?: return text
    if (isUtf8Label(match.groupValues[2])) return text
    return text.replaceRange(match.range, "${match.groupValues[1]}UTF-8${match.groupValues[3]}")
}
