package to.pubky.maps.place

import to.pubky.maps.core.geoPlaceUri
import to.pubky.maps.core.normalizePlaceUri
import kotlin.test.Test
import kotlin.test.assertEquals

/** Verifies [ForagingFindCell.geoUri] matches the real Rust core's `geo_place_uri`. */
class RealCoreForagingFindsTest {
    @Test
    fun gridCellGeoUriMatchesCoreGeoPlaceUriAndNormalizesIdempotently() {
        val cases =
            listOf(
                4738 to 854,
                4740 to 854,
                4738 to 850,
                4740 to 850,
                4700 to 800,
                0 to 0,
                0 to -1,
                -10 to -100,
                -855 to 4701,
            )
        for ((latH, lonH) in cases) {
            val cell = ForagingFindCell(latH, lonH)
            assertEquals(geoPlaceUri(cell.centerLat, cell.centerLon, 2u), cell.geoUri, "$latH,$lonH")
            assertEquals(cell.geoUri, normalizePlaceUri(cell.geoUri), "$latH,$lonH")
        }
    }
}
