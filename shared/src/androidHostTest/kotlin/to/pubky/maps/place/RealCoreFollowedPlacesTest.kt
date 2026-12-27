package to.pubky.maps.place

import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.buildTag
import to.pubky.maps.core.defaultCoreConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RealCoreFollowedPlacesTest {
    @Test
    fun coreNormalizesPlaceUrisAndRejectsInvalidUserKeys() =
        runTest {
            val core = PubkyMapsCore.create(defaultCoreConfig())
            try {
                val reader = UniffiFollowedPlaceReader { core }
                assertEquals("https://www.openstreetmap.org/node/42", reader.normalizeUri("https://osm.org/node/42"))
                assertFailsWith<CoreFailure.Other> {
                    reader.scanUser("not-a-valid-key", 10, null, 10, 4_000)
                }
            } finally {
                core.close()
            }
        }

    @Test
    fun coreBuildsStillThereAndGoneSocialTagsOnTypedPosts() {
        val author = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val postUri = "pubky://$author/pub/maps/v1/posts/0034GTJ9NFM00"
        val still = buildTag(author, postUri, "still-there")
        val gone = buildTag(author, postUri, "gone")
        assertEquals(true, still.json.contains("\"still-there\""))
        assertEquals(true, gone.json.contains("\"gone\""))
        assertEquals(true, still.path.startsWith("/pub/social/v1/tags/"))
    }
}
