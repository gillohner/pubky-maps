package to.pubky.maps.settings

import to.pubky.maps.offline.OfflineMap
import to.pubky.maps.offline.OfflineMapStatus
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.areaLine
import to.pubky.maps.offline.areaStateWord
import to.pubky.maps.offline.offlineMapsSummary
import to.pubky.maps.osm.NotesWaiting
import to.pubky.maps.osm.notesWaitingSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The one line each Settings row and each custom area's row shows, for every state it has. */
class SettingsRowTextsTest {
    @Test
    fun serverListsSayHowManyUseSynonym() {
        assertEquals("4 of 17 lists use Synonym servers", serverListsSummary(4, 17))
        assertEquals("No list uses a Synonym server", serverListsSummary(0, 17))
    }

    @Test
    fun openInSaysHowManyAppsAreOffered() {
        assertEquals("10 of 11 offered for a place", openInSummary(10, 11))
    }

    @Test
    fun clearSearchHistorySaysWhatThereIs() {
        assertEquals("No recent searches", recentSearchesSummary(0))
        assertEquals("1 recent search, on this phone only", recentSearchesSummary(1))
        assertEquals("12 recent searches, on this phone only", recentSearchesSummary(12))
    }

    @Test
    fun offlineMapsCountsRegionsAndAreas() {
        val two = OfflineMapsState.Ready(List(2) { OfflineMap("$it", "Map", 1, OfflineMapStatus.Ready, 0) })
        val none = OfflineMapsState.Ready(emptyList())
        assertEquals("2 areas on this phone", offlineMapsSummary(two))
        assertEquals("3 regions and 2 areas on this phone", offlineMapsSummary(two, regions = 3))
        assertEquals("1 region on this phone", offlineMapsSummary(none, regions = 1))
        assertEquals("Download regions to use the map offline", offlineMapsSummary(none, regions = 0))
        assertEquals("Download areas to use the map offline", offlineMapsSummary(none))
    }

    @Test
    fun notesWaitingCountsTheNotes() {
        // No row while none waits.
        assertNull(notesWaitingSummary(null))
        assertNull(notesWaitingSummary(NotesWaiting(emptyList())))
    }

    private fun area(
        status: OfflineMapStatus,
        bytes: Long = 6_300_000,
        createdAt: Long = DEC_2026,
        newDataAt: Long = 0,
    ) = OfflineMap("a", "Bern", createdAt, status, bytes, newDataAt = newDataAt)

    @Test
    fun anAreaSaysItsStateAndSizeOnce() {
        // Done: the size and the month of the map data, as a region's row.
        assertEquals("6.3 MB\u00A0· December 2026", areaLine(area(OfflineMapStatus.Ready)))
        assertEquals("6.3 MB\u00A0· March 2027", areaLine(area(OfflineMapStatus.Ready, newDataAt = MAR_2027)))
        assertEquals("6.3 MB", areaLine(area(OfflineMapStatus.Ready, createdAt = 0)))
        // A download: what it fetched so far; the share is the ring's.
        assertEquals("6.3 MB so far", areaLine(area(OfflineMapStatus.Downloading(42))))
        assertEquals("Updating\u00A0· 6.3 MB so far", areaLine(area(OfflineMapStatus.Downloading(42, update = true))))
        assertEquals("Trying again: No connection", areaLine(area(OfflineMapStatus.Downloading(42, "No connection"))))
        assertEquals("Paused\u00A0· 6.3 MB so far", areaLine(area(OfflineMapStatus.Paused(64))))
        // A paused update names no size: MapLibre counts only the new release's tiles fetched so far.
        assertEquals("Update paused: parts may be missing offline", areaLine(area(OfflineMapStatus.Paused(64, update = true))))
        assertEquals("Stopped at 49.8 MB: too large for one download", areaLine(area(OfflineMapStatus.TooLarge, 49_800_000)))
    }

    @Test
    fun talkBackHearsTheStateWithTheShareTheRingShows() {
        assertEquals("Downloading, 42 %", areaStateWord(OfflineMapStatus.Downloading(42)))
        assertEquals("Updating, 42 %", areaStateWord(OfflineMapStatus.Downloading(42, update = true)))
        assertEquals("Paused at 64 %", areaStateWord(OfflineMapStatus.Paused(64)))
        assertEquals("On this phone", areaStateWord(OfflineMapStatus.Ready))
        // Their lines say it.
        assertNull(areaStateWord(OfflineMapStatus.Paused(64, update = true)))
        assertNull(areaStateWord(OfflineMapStatus.TooLarge))
    }

    private companion object {
        /** 2026-12-14T12:00Z. */
        const val DEC_2026 = 1_797_249_600_000L

        /** 2027-03-15T12:00Z. */
        const val MAR_2027 = 1_805_112_000_000L
    }
}
