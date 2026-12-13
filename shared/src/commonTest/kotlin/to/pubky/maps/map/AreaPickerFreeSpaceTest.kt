package to.pubky.maps.map

import to.pubky.maps.update.formatStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AreaPickerFreeSpaceTest {
    @Test
    fun freeSpaceIsNamedInMegabytesUnderAGigabyteAndInGigabytesFromOne() {
        assertEquals("40.0 MB", formatStorage(40_000_000))
        assertEquals("999.9 MB", formatStorage(999_949_999))
        assertEquals("1.0 GB", formatStorage(999_950_000))
        assertEquals("12.3 GB", formatStorage(12_340_000_000))
        assertEquals("128.0 GB", formatStorage(128_000_000_000))
    }

    @Test
    fun enoughRoomOnlyNamesTheFreeSpace() {
        assertEquals("12.3 GB free on this phone.", freeSpaceText(12_340_000_000))
        assertFalse(lowOnSpace(100_000_000))
        assertEquals("100.0 MB free on this phone.", freeSpaceText(100_000_000))
    }

    @Test
    fun lessThanTwoDownloadLimitsWarnsThatTheDownloadMayNotFit() {
        // Two styles, each at most 50 MB of tiles.
        assertTrue(lowOnSpace(99_949_999))
        // Shown as 100.0 MB, so not "only 100.0 MB, less than a download may take".
        assertFalse(lowOnSpace(99_950_000))
        assertEquals(
            "Only 40.0 MB free on this phone, less than a download may take. Free some space first.",
            freeSpaceText(40_000_000),
        )
        assertTrue(lowOnSpace(0))
    }
}
