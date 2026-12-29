package to.pubky.maps.map

import androidx.compose.ui.unit.dp
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClusterPinPainterTest {
    @Test
    fun fontScaleCappingClampsToOneThroughOnePointThree() {
        assertEquals(1f, cappedClusterFontScale(0.85f))
        assertEquals(1f, cappedClusterFontScale(Float.NaN))
        assertEquals(100, clusterFontScaleKey(1.0f))
        assertEquals(115, clusterFontScaleKey(1.15f))
        assertEquals(130, clusterFontScaleKey(1.3f))
        assertEquals(130, clusterFontScaleKey(2.0f))
    }

    @Test
    fun clusterImageIdRoundTripsValidPrefixesAndRejectsMalformedOnes() {
        val pubkyId = "${clusterImageIdPrefix(ClusterLayerKind.PubkyPlaces.prefix, 100)}14"
        assertEquals("pubky-cluster@100:14", pubkyId)
        assertEquals(
            ClusterImageRequest(ClusterLayerKind.PubkyPlaces, 100, "14"),
            parseClusterImageId(pubkyId),
        )

        val btcId = "${clusterImageIdPrefix(ClusterLayerKind.Bitcoin.prefix, 130)}99+"
        assertEquals("bitcoin-cluster@130:99+", btcId)
        assertEquals(
            ClusterImageRequest(ClusterLayerKind.Bitcoin, 130, "99+"),
            parseClusterImageId(btcId),
        )
        assertTrue(clusterLabelExpression(ClusterLayerKind.Bitcoin.prefix, 130).toString().contains("99+"))

        assertNull(parseClusterImageId("unknown@100:4"))
        assertNull(parseClusterImageId("pubky-cluster@99:4"))
        assertNull(parseClusterImageId("pubky-cluster@131:4"))
        assertNull(parseClusterImageId("pubky-cluster@100:"))
        assertNull(parseClusterImageId("pubky-cluster:14"))
    }

    @Test
    fun clusterExpansionTargetZoomOpensClusterWithoutZoomingOut() {
        assertEquals(14.25, clusterExpansionTargetZoom(currentZoom = 11.0, expansionZoom = 14.0), 1e-6)
        assertEquals(14.5, clusterExpansionTargetZoom(currentZoom = 14.0, expansionZoom = 14.0), 1e-6)
        assertEquals(13.0, clusterExpansionTargetZoom(currentZoom = 11.0, expansionZoom = null), 1e-6)
        assertEquals(13.0, clusterExpansionTargetZoom(currentZoom = 11.0, expansionZoom = Double.NaN), 1e-6)
        assertEquals(20.0, clusterExpansionTargetZoom(currentZoom = 19.2, expansionZoom = 21.0), 1e-6)
        assertEquals(20.5, clusterExpansionTargetZoom(currentZoom = 20.5, expansionZoom = 19.0), 1e-6)
    }

    @Test
    fun clusterImageCacheCapsEntriesWithLruEviction() =
        runTest {
            val cache = ClusterImageCache<String>(limit = CLUSTER_IMAGE_CACHE_LIMIT)
            var created = 0

            for (i in 1..CLUSTER_IMAGE_CACHE_LIMIT) {
                cache.getOrPut("k$i") {
                    created++
                    "img-$i"
                }
            }
            assertEquals(CLUSTER_IMAGE_CACHE_LIMIT, cache.size())
            // Touch k1 so k2 becomes least recently used.
            assertEquals(
                "img-1",
                cache.getOrPut("k1") {
                    created++
                    "stale"
                },
            )
            assertEquals(CLUSTER_IMAGE_CACHE_LIMIT, created)

            for (i in (CLUSTER_IMAGE_CACHE_LIMIT + 1)..(CLUSTER_IMAGE_CACHE_LIMIT + 6)) {
                cache.getOrPut("k$i") {
                    created++
                    "img-$i"
                }
            }
            assertEquals(CLUSTER_IMAGE_CACHE_LIMIT, cache.size())

            val beforeK1 = created
            assertEquals(
                "img-1",
                cache.getOrPut("k1") {
                    created++
                    "stale"
                },
            )
            assertEquals(beforeK1, created, "recently accessed key k1 must stay cached")

            assertEquals(
                "img-2-recreated",
                cache.getOrPut("k2") {
                    created++
                    "img-2-recreated"
                },
            )
            assertEquals(beforeK1 + 1, created, "evicted LRU key k2 must be re-created")
            assertTrue(ClusterLayerKind.PubkyPlaces.glyphPath.isNotBlank())
            assertTrue(ClusterLayerKind.Bitcoin.glyphPath.isNotBlank())
        }

    @Test
    fun clusterPillSizeGrowsWithTextAndCappedScale() {
        val small = clusterPillSize(8.dp, 1.0f)
        val wide = clusterPillSize(24.dp, 1.0f)
        val scaled = clusterPillSize(24.dp, 1.3f)
        assertEquals(24.dp, small.height)
        assertTrue(small.width >= 38.dp)
        assertTrue(wide.width > small.width)
        assertTrue(scaled.width > wide.width)
        assertTrue(scaled.height > wide.height)
    }
}
