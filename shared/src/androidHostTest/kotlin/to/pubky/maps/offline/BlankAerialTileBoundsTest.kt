package to.pubky.maps.offline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlankAerialTileBoundsTest {
    @Test
    fun aerialTileDimensionsEnforceLimitAndAvoidIntOverflow() {
        assertEquals(2048L * 2048L, MAX_AERIAL_TILE_PIXELS)
        assertTrue(aerialTileDimensionsAllowed(256, 256))
        assertTrue(aerialTileDimensionsAllowed(512, 512))
        assertTrue(aerialTileDimensionsAllowed(2048, 2048))

        assertFalse(aerialTileDimensionsAllowed(2049, 2048))
        assertFalse(aerialTileDimensionsAllowed(2048, 2049))
        assertFalse(aerialTileDimensionsAllowed(0, 256))
        assertFalse(aerialTileDimensionsAllowed(256, 0))
        assertFalse(aerialTileDimensionsAllowed(-1, 256))
        assertFalse(aerialTileDimensionsAllowed(256, -1))
        // 32-bit Int multiplication wraps 65536*65536 to 0 and 46341*46341 to negative.
        assertFalse(aerialTileDimensionsAllowed(65536, 65536))
        assertFalse(aerialTileDimensionsAllowed(46341, 46341))
        assertFalse(aerialTileDimensionsAllowed(Int.MAX_VALUE, 2))
    }
}
