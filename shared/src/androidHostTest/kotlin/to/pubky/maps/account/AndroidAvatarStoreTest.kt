package to.pubky.maps.account

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidAvatarStoreTest {
    private val validKey = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"

    private fun store(): Pair<File, AndroidAvatarStore> {
        val dir = Files.createTempDirectory("avatar-store-test").toFile()
        return dir to AndroidAvatarStore(dir)
    }

    @Test
    fun writesCacheBustedFileDeletesPreviousAndClears() {
        val (dir, store) = store()
        try {
            val firstBytes = byteArrayOf(1, 2, 3, 4)
            val firstUri = store.write(validKey, firstBytes)
            assertTrue(firstUri != null && firstUri.startsWith("file:"))
            assertEquals(firstUri, store.uri(validKey))
            assertEquals(1, dir.listFiles()?.size)

            // Updating the image yields a distinct URI so image caches reload it, and removes the old file.
            val secondBytes = byteArrayOf(5, 6, 7, 8, 9)
            val secondUri = store.write(validKey, secondBytes)
            assertTrue(secondUri != null && secondUri.startsWith("file:"))
            assertNotEquals(firstUri, secondUri)
            assertEquals(secondUri, store.uri(validKey))
            assertEquals(1, dir.listFiles()?.size)

            store.clear()
            assertNull(store.uri(validKey))
            assertEquals(0, dir.listFiles()?.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsUnsafeKeysEmptyAndOversizedPayloads() {
        val (dir, store) = store()
        try {
            assertNull(store.write("../escape", byteArrayOf(1, 2, 3)))
            assertNull(store.write("UpperCaseKey", byteArrayOf(1, 2, 3)))
            assertNull(store.write("", byteArrayOf(1, 2, 3)))
            assertNull(store.uri("../escape"))
            assertNull(store.write(validKey, ByteArray(0)))
            assertNull(store.write(validKey, ByteArray(MAX_AVATAR_BYTES + 1)))
            assertNull(store.uri(validKey))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun readsLegacyFilenameAndReplacesItOnWrite() {
        val (dir, store) = store()
        try {
            val legacy = File(dir, "$validKey.img")
            legacy.writeBytes(byteArrayOf(1, 2, 3))
            assertEquals(legacy.toURI().toString(), store.uri(validKey))

            val updated = store.write(validKey, byteArrayOf(9, 8, 7))
            assertNotEquals(legacy.toURI().toString(), updated)
            assertEquals(false, legacy.exists())
            assertEquals(updated, store.uri(validKey))
        } finally {
            dir.deleteRecursively()
        }
    }
}
