package to.pubky.maps.typed

import to.pubky.maps.core.FoundSpot
import to.pubky.maps.core.TypedPostDraft
import to.pubky.maps.core.buildTypedPost
import to.pubky.maps.core.readTypedPost
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.write.PaidHow
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val AUTHOR = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"

/** The kept app index on disk, and typed posts the real Rust core reads, as common code sees them. */
class AndroidTypedPostsTest {
    private val dir = Files.createTempDirectory("typed").toFile()
    private val file = File(dir, "typed-posts.json")

    @Test
    fun theIndexIsKeptReplacedWholeAndCleared() {
        val store = FileTypedIndexStore(file)
        assertNull(store.read(), "none yet")
        val index =
            StoredTypedIndex(
                AUTHOR,
                5,
                listOf(
                    TypedPostView(
                        "pubky://$AUTHOR/pub/maps/v1/posts/A",
                        AUTHOR,
                        1,
                        "geo:1,1",
                        content = TypedContent.Paid(PaidHow.Both, 1),
                    ),
                ),
            )

        store.write(index)
        assertEquals(index, store.read())
        store.write(index.copy(readAt = 6, posts = emptyList()))
        assertEquals(6, store.read()?.readAt)

        File(dir, "typed-posts.json.new").writeText("left over")
        store.clear()
        assertFalse(file.exists())
        assertFalse(File(dir, "typed-posts.json.new").exists(), "a write cut short goes too")
    }

    @Test
    fun anUnreadableFileIsNoIndex() {
        file.writeText("{not json")
        assertNull(FileTypedIndexStore(file).read())
    }

    @Test
    fun aPostTheCoreReadsIsTheSamePostForCommonCode() {
        val built =
            buildTypedPost(
                AUTHOR,
                "geo:47.37689,8.54169",
                TypedPostDraft.Found("Bufo bufo", "Common toad", 3u, FoundSpot.Coarse(47.37689, 8.54169)),
            )
        val view = readTypedPost("pubky://$AUTHOR${built.path}", built.json.encodeToByteArray()).toView()

        assertEquals(built.uri, view.uri)
        assertEquals(AUTHOR, view.author)
        assertEquals("geo:47.38,8.54;u=1000", view.parent)
        assertEquals(GeoPoint(47.38, 8.54), view.point)
        assertEquals(TypedContent.Found("Bufo bufo", "Common toad", 3), view.content)
        assertTrue(view.createdAt > 1_700_000_000_000)
    }
}
