package to.pubky.maps.account

import java.io.File
import java.security.MessageDigest

/**
 * Keeps the signed-in user's profile picture in [directory] (in the no-backup folder, deleted on
 * sign-out). File names carry a content hash so updating the picture changes its URI and busts the
 * image cache. Calls touch disk; invoke off the main thread.
 */
class AndroidAvatarStore(
    private val directory: File,
) : AvatarStore {
    override fun uri(publicKey: String): String? {
        if (!PUBLIC_KEY_SAFE.matches(publicKey)) return null
        val file =
            directory
                .listFiles()
                ?.filter { entry ->
                    entry.isFile &&
                        entry.length() in 1..MAX_AVATAR_BYTES.toLong() &&
                        isAvatarFileForKey(entry.name, publicKey)
                }?.maxByOrNull { it.lastModified() }
                ?: return null
        return file.toURI().toString()
    }

    override fun write(
        publicKey: String,
        bytes: ByteArray,
    ): String? {
        if (bytes.isEmpty() || bytes.size > MAX_AVATAR_BYTES) return null
        if (!PUBLIC_KEY_SAFE.matches(publicKey)) return null
        val file = File(directory, "$publicKey-${contentHash(bytes)}$IMAGE_EXT")
        return runCatching {
            if (!directory.exists() && !directory.mkdirs()) return null
            val tmp = File(directory, "${file.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
            clearExcept(file.name)
            file.toURI().toString()
        }.getOrNull()
    }

    override fun clear() {
        runCatching { clearExcept(null) }
    }

    private fun clearExcept(keep: String?) {
        directory.listFiles()?.forEach { entry ->
            if (entry.name != keep) entry.deleteRecursively()
        }
    }

    private fun isAvatarFileForKey(
        name: String,
        publicKey: String,
    ): Boolean =
        name == "$publicKey$IMAGE_EXT" ||
            (name.startsWith("$publicKey-") && name.endsWith(IMAGE_EXT))

    private fun contentHash(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(8) {
            for (i in 0 until 4) {
                append(((digest[i].toInt() ushr 4) and 0xF).toString(16))
                append((digest[i].toInt() and 0xF).toString(16))
            }
        }
    }

    private companion object {
        const val IMAGE_EXT = ".img"
        val PUBLIC_KEY_SAFE = Regex("[a-z0-9]{1,80}")
    }
}
