package to.pubky.maps.offline.regions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class RegionRowsTest {
    private val tree = treeOf()

    private fun packOf(id: String): RegionPack = tree.packOf(tree[id]!!, external = false)

    private fun rowOf(
        id: String,
        phone: RegionsState,
    ): RegionRow = rowOf(tree[id]!!, tree, phone)

    private fun downloading(
        id: String,
        phase: DownloadPhase,
        done: Long = 0,
        auto: Boolean = false,
    ) = RegionDownload(packOf(id), phase, done, auto)

    @Test
    fun aRegionThatIsNotOnThePhoneShowsItsSize() {
        val row = rowOf("switzerland", RegionsState(loaded = true))
        assertEquals(RegionRowState.NotOnPhone(385_000), row.state)
        assertEquals("0.4\u00A0MB", row.supportingLine)
        assertEquals("Switzerland", row.name)
        assertNull(row.progress)
    }

    @Test
    fun sizesReadAsOnAndroidsStorageScreens() {
        assertEquals("4.6\u00A0MB", formatRegionSize(4_640_000))
        assertEquals("0.0\u00A0MB", formatRegionSize(0))
        assertEquals("9.9\u00A0MB", formatRegionSize(9_940_000))
        assertEquals("10\u00A0MB", formatRegionSize(9_960_000))
        assertEquals("355\u00A0MB", formatRegionSize(354_920_950))
        assertEquals("999\u00A0MB", formatRegionSize(999_400_000))
        assertEquals("1.0\u00A0GB", formatRegionSize(999_600_000))
        assertEquals("1.2\u00A0GB", formatRegionSize(1_178_697_026))
        assertEquals("26.7\u00A0GB", formatRegionSize(26_720_000_000))
    }

    @Test
    fun aHeadingCountsItsPartsOnThePhone() {
        val none = rowOf("germany", RegionsState(loaded = true))
        assertEquals(RegionRowState.Heading(onPhone = 0, regions = 2, bytes = 616_000), none.state)
        assertEquals("2 regions\u00A0· 0.6\u00A0MB", none.supportingLine)
        val one = rowOf("germany", RegionsState(loaded = true, installed = listOf(packOf("berlin"))))
        assertEquals("1 of 2 on this phone\u00A0· 0.6\u00A0MB", one.supportingLine)
        // A continent counts the regions of its countries too.
        val europe = rowOf("europe", RegionsState(loaded = true, installed = listOf(packOf("berlin"), packOf("liechtenstein"))))
        assertEquals(RegionRowState.Heading(onPhone = 2, regions = 4, bytes = 1_005_400), europe.state)
        assertEquals("1 region\u00A0· 1.0\u00A0MB", stateLine(RegionRowState.Heading(0, 1, 1_000_000)))
    }

    @Test
    fun aDownloadShowsItsStateOnceInTheLine() {
        fun line(
            phase: DownloadPhase,
            done: Long = 0,
        ) = rowOf("switzerland", RegionsState(loaded = true, downloads = listOf(downloading("switzerland", phase, done)))).supportingLine
        assertEquals("Waits for Wi-Fi\u00A0· 0.4\u00A0MB", line(DownloadPhase.Waiting(WaitReason.WiFi)))
        assertEquals("Waits for a connection\u00A0· 0.4\u00A0MB", line(DownloadPhase.Waiting(WaitReason.Connection)))
        assertEquals("Waits its turn\u00A0· 0.4\u00A0MB", line(DownloadPhase.Waiting(WaitReason.Turn)))
        assertEquals("0.1 of 0.4\u00A0MB", line(DownloadPhase.Downloading, done = 128_000))
        assertEquals("Paused\u00A0· 0.1 of 0.4\u00A0MB", line(DownloadPhase.Paused, done = 128_000))
        assertEquals("Checking the download…", line(DownloadPhase.Checking, done = 385_000))
        assertEquals("Failed: The downloaded file was damaged.", line(DownloadPhase.Failed("The downloaded file was damaged.")))
        assertEquals("128 of 312\u00A0MB", doneOf(128_000_000, 312_000_000))
        assertEquals("128\u00A0MB of 1.2\u00A0GB", doneOf(128_000_000, 1_200_000_000))
        // Never more than the whole, whatever the phone counted.
        assertEquals("312 of 312\u00A0MB", doneOf(400_000_000, 312_000_000))
    }

    @Test
    fun aDownloadsRingShowsItsShare() {
        val state = RegionsState(loaded = true, downloads = listOf(downloading("switzerland", DownloadPhase.Downloading, done = 96_250)))
        assertEquals(0.25f, rowOf("switzerland", state).progress)
        val paused = RegionsState(loaded = true, downloads = listOf(downloading("switzerland", DownloadPhase.Paused, done = 385_000)))
        assertEquals(1f, rowOf("switzerland", paused).progress)
        assertNull(
            rowOf(
                "switzerland",
                RegionsState(loaded = true, downloads = listOf(downloading("switzerland", DownloadPhase.Checking))),
            ).progress,
        )
    }

    @Test
    fun aRegionOnThePhoneShowsItsSizeAndTheMonthOfItsMapData() {
        val row = rowOf("switzerland", RegionsState(loaded = true, installed = listOf(packOf("switzerland"))))
        assertEquals(RegionRowState.OnPhone(385_000, "October 2026"), row.state)
        assertEquals("0.4\u00A0MB\u00A0· October 2026", row.supportingLine)
        // Without a date of the map data, the month the list was written.
        val undated = packOf("switzerland").copy(mapData = null, built = Instant.parse("2026-12-13T18:56:05Z").toEpochMilliseconds())
        assertEquals("December 2026", monthOf(undated))
        assertEquals("January 2027", monthOf(undated.copy(built = Instant.parse("2027-01-01T00:00:00Z").toEpochMilliseconds())))
    }

    @Test
    fun aRegionWhoseFilesTheListChangedShowsItsUpdate() {
        // The phone holds an older map; the land cover is the list's.
        val current = packOf("switzerland")
        val old = current.copy(files = listOf(current.files[0].copy(sha256 = sha(60)), current.files[1]))
        val phone = RegionsState(loaded = true, installed = listOf(old))
        assertEquals(350_000, updateBytes(old, tree))
        val row = rowOf("switzerland", phone)
        assertEquals(RegionRowState.UpdateWaits(350_000), row.state)
        assertEquals("Update\u00A0· 0.4\u00A0MB", row.supportingLine)
        assertNull(updateBytes(current, tree))
        // An update the app began and that waits for Wi-Fi reads the same; one that runs shows as a download.
        val waiting =
            phone.copy(
                downloads = listOf(downloading("switzerland", DownloadPhase.Waiting(WaitReason.WiFi), done = 35_000, auto = true)),
            )
        assertEquals(RegionRowState.UpdateWaits(350_000), rowOf("switzerland", waiting).state)
        val running = phone.copy(downloads = listOf(downloading("switzerland", DownloadPhase.Downloading, done = 135_000, auto = true)))
        assertEquals(RegionRowState.Downloading(135_000, 385_000), rowOf("switzerland", running).state)
    }

    @Test
    fun onThisPhoneListsDownloadsThenRegionsWithTheirCountry() {
        val gone = packOf("berlin").copy(id = "west-berlin", name = "West Berlin")
        val phone =
            RegionsState(
                loaded = true,
                installed = listOf(packOf("berlin"), gone),
                world = tree.worldPack(),
                downloads =
                    listOf(
                        downloading("switzerland", DownloadPhase.Downloading, done = 100),
                        // The world pack downloads out of sight.
                        RegionDownload(tree.worldPack()!!, DownloadPhase.Waiting(WaitReason.Turn), 0, auto = false),
                    ),
            )
        val rows = onPhoneRows(tree, phone)
        assertEquals(listOf("switzerland", "berlin", "west-berlin"), rows.map { it.id })
        assertEquals("Europe\u00A0· 0.0 of 0.4\u00A0MB", rows[0].supportingLine)
        assertEquals("Germany\u00A0· 0.1\u00A0MB\u00A0· October 2026", rows[1].supportingLine)
        // A region the list no longer names stays, with no update.
        assertEquals(RegionRowState.OnPhone(66_000, "October 2026"), rows[2].state)
        // The total counts the world pack.
        assertEquals(66_000 + 66_000 + 34_000, phone.installedBytes)
        // Without a list (not fetched yet) the regions on the phone still show.
        assertEquals(listOf("switzerland", "berlin", "west-berlin"), onPhoneRows(null, phone).map { it.id })
    }

    @Test
    fun anUpdateDownloadIsListedOnce() {
        val phone =
            RegionsState(
                loaded = true,
                installed = listOf(packOf("berlin")),
                downloads = listOf(downloading("berlin", DownloadPhase.Downloading, done = 10)),
            )
        assertEquals(listOf("berlin"), onPhoneRows(tree, phone).map { it.id })
    }

    @Test
    fun updateAllAndDownloadAllNameWhatTheyFetch() {
        val rows =
            listOf(
                RegionRow("a", "A", RegionRowState.UpdateWaits(300)),
                RegionRow("b", "B", RegionRowState.OnPhone(900, null)),
                RegionRow("c", "C", RegionRowState.UpdateWaits(200)),
            )
        assertEquals(500, updateAllBytes(rows))
        assertNull(updateAllBytes(rows.filter { it.id == "b" }))
        assertEquals(2 to 616_000L, downloadAllOf("germany", tree, RegionsState(loaded = true)))
        val one = RegionsState(loaded = true, installed = listOf(packOf("berlin")))
        assertEquals(1 to 550_000L, downloadAllOf("germany", tree, one))
        val both = one.copy(downloads = listOf(downloading("bayern", DownloadPhase.Paused)))
        assertNull(downloadAllOf("germany", tree, both))
    }

    @Test
    fun aRegionWhoseUpdateFailedStaysARegionOnThePhone() {
        val phone =
            RegionsState(
                loaded = true,
                installed = listOf(packOf("berlin")),
                downloads = listOf(downloading("berlin", DownloadPhase.Failed("The file is no longer on the server."))),
            )
        val row = rowOf("berlin", phone)
        assertEquals(RegionRowState.UpdateFailed("The file is no longer on the server."), row.state)
        assertEquals("Update failed: The file is no longer on the server.", row.supportingLine)
    }

    @Test
    fun aFailedRowNamesOnlyItsReason() {
        val row = RegionRow("a", "A", RegionRowState.Failed("The file is no longer on the server."), context = "Germany")
        assertEquals("Failed: The file is no longer on the server.", row.supportingLine)
    }
}
