package to.pubky.maps.map

import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.offline.regions.WaitReason
import to.pubky.maps.offline.regions.text
import to.pubky.maps.status.ServicePart
import to.pubky.maps.update.AvailableUpdate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MapNoticesTest {
    private val download = RegionNotice.Download("ch-zh", "Zürich", 180_000_000)
    private val two = setOf(ServicePart.Homeserver, ServicePart.Pinakes)

    /** Everything that can be said at once, online; each test takes some of it away. */
    private fun shown(
        mapUnavailable: Boolean = false,
        offline: Boolean = false,
        connected: Boolean = true,
        regions: Boolean = true,
        region: RegionNotice? = null,
        searchThisArea: Boolean = false,
        missing: Set<ServicePart> = emptySet(),
        dismissedParts: Set<ServicePart> = emptySet(),
        update: Boolean = false,
    ) = shownNotices(mapUnavailable, offline, connected, regions, region, searchThisArea, missing, dismissedParts, update)

    @Test
    fun oneChipAtATimeByPriority() {
        // Highest first: each one waits while the one above it shows, and shows when that one leaves.
        assertEquals(MapNotice.UpdateReady, shown(update = true).chip)
        assertEquals(MapNotice.Missing(two), shown(missing = two, update = true).chip)
        assertEquals(MapNotice.SearchThisArea, shown(searchThisArea = true, missing = two, update = true).chip)
        assertEquals(
            MapNotice.Region(download),
            shown(offline = true, region = download, searchThisArea = true, missing = two, update = true).chip,
        )
        assertEquals(
            MapNotice.MapFailed(connected = true),
            shown(mapUnavailable = true, missing = two, update = true).chip,
        )
        assertEquals(ShownNotices(), shown())
    }

    @Test
    fun searchThisAreaIsAnActionAndShowsUnderAPriorityOneChipOnly() {
        assertEquals(
            ShownNotices(MapNotice.MapFailed(connected = true), searchThisAreaUnder = true),
            shown(mapUnavailable = true, searchThisArea = true),
        )
        assertEquals(
            ShownNotices(MapNotice.NoMap, searchThisAreaUnder = true),
            shown(offline = true, region = RegionNotice.NoMap, searchThisArea = true),
        )
        // Under the download chip it waits, as every lower notice does.
        assertEquals(ShownNotices(MapNotice.Region(download)), shown(offline = true, region = download, searchThisArea = true))
    }

    @Test
    fun theTwoPriorityOneNoticesNeverMeet() {
        // Online with Offline mode off: the map could not load.
        assertEquals(MapNotice.MapFailed(connected = true), shown(mapUnavailable = true).chip)
        // Without a connection, with the regions: the phone has no map of the view.
        assertEquals(MapNotice.NoMap, shown(mapUnavailable = true, offline = true, connected = false).chip)
        assertEquals(MapNotice.NoMap, shown(mapUnavailable = true, offline = true, connected = false, region = RegionNotice.NoMap).chip)
        // ... unless the download chip says why.
        assertEquals(MapNotice.Region(download), shown(mapUnavailable = true, offline = true, connected = false, region = download).chip)
        // A build without regions keeps the sentence with the connection in it.
        assertEquals(
            MapNotice.MapFailed(connected = false),
            shown(mapUnavailable = true, offline = true, connected = false, regions = false).chip,
        )
        // The map draws but holds nothing here.
        assertEquals(MapNotice.NoMap, shown(offline = true, region = RegionNotice.NoMap).chip)
    }

    @Test
    fun inOfflineModeOrWithoutAConnectionNoPartIsNamed() {
        assertNull(shown(offline = true, missing = two).chip)
        assertEquals(MapNotice.UpdateReady, shown(offline = true, missing = two, update = true).chip)
    }

    @Test
    fun aSwipeCoversOnlyThePartsMissingAtThatMoment() {
        assertNull(shown(missing = two, dismissedParts = two).chip)
        // The update waits no longer.
        assertEquals(MapNotice.UpdateReady, shown(missing = two, dismissedParts = two, update = true).chip)
        // Another part goes missing: the chip comes back and names all of them.
        val three = two + ServicePart.StreetPhotos
        assertEquals(MapNotice.Missing(three), shown(missing = three, dismissedParts = two).chip)
    }

    @Test
    fun theChipNamesOnePartOrSaysSomeServices() {
        assertEquals("Can't reach your homeserver", MapNotice.Missing(setOf(ServicePart.Homeserver)).text())
        assertEquals("Can't reach Pubky places", MapNotice.Missing(setOf(ServicePart.Pinakes)).text())
        assertEquals("Some services can't be reached", MapNotice.Missing(two).text())
        assertEquals("The map could not load", MapNotice.MapFailed(connected = true).text())
        assertEquals("The map could not load. Check your connection.", MapNotice.MapFailed(connected = false).text())
        assertEquals("No map of this area on this phone", MapNotice.NoMap.text())
        assertEquals(download.text(), MapNotice.Region(download).text())
        assertEquals("Zürich waits for Wi-Fi", MapNotice.Region(RegionNotice.Waiting("ch-zh", "Zürich", WaitReason.WiFi)).text())
        assertEquals("Search this area", MapNotice.SearchThisArea.text())
        assertEquals("Update ready", MapNotice.UpdateReady.text())
    }

    @Test
    fun noPartNamesServerSoftware() {
        for (part in ServicePart.entries) {
            for (name in listOf("Pinakes", "Photon", "Nexus", "Valhalla", "Panoramax")) {
                assertEquals(false, name in part.missingText, "${part.name}: ${part.missingText}")
            }
        }
    }

    @Test
    fun aFailureIsSaidWhereItHappens() {
        val all = ServicePart.entries.toSet()
        // Search in its results, routing in the route sheet, departures on the stop's page.
        assertEquals(
            setOf(
                ServicePart.Homeserver,
                ServicePart.Pinakes,
                ServicePart.StreetPhotos,
                ServicePart.MapLayers,
                ServicePart.Bitcoin,
                ServicePart.Wheelchair,
                ServicePart.Vegan,
                ServicePart.Motorhomes,
                ServicePart.TrailConditions,
                ServicePart.Foraging,
            ),
            partsOnTheChip(all),
        )
        // Open results that say Pubky places do not answer.
        assertEquals(
            setOf(
                ServicePart.Homeserver,
                ServicePart.StreetPhotos,
                ServicePart.MapLayers,
                ServicePart.Bitcoin,
                ServicePart.Wheelchair,
                ServicePart.Vegan,
                ServicePart.Motorhomes,
                ServicePart.TrailConditions,
                ServicePart.Foraging,
            ),
            partsOnTheChip(all, resultsSayPubkyPlaces = true),
        )
        assertEquals(emptySet(), partsOnTheChip(setOf(ServicePart.Search, ServicePart.Routing, ServicePart.Departures)))
    }

    @Test
    fun theUpdateChipInstallsMarksTheVersionOfferedAndASwipeHidesThatVersionOnly() {
        val update = AvailableUpdate(versionCode = 1001, versionName = "0.3.0", sizeBytes = 30_000_000)
        val calls = mutableListOf<String>()
        val chip = updateNotice(update, dismissedVersion = 0, { calls += "shown" }, { calls += "install" }, { calls += "dismissed $it" })
        checkNotNull(chip).onInstall()
        assertEquals(listOf("shown", "install"), calls)
        chip.onDismiss()
        assertEquals("dismissed 1001", calls.last())
        // Swiped away: no chip for that version until the app starts again; a newer one shows.
        assertNull(updateNotice(update, dismissedVersion = 1001, {}, {}, {}))
        assertEquals(true, updateNotice(update.copy(versionCode = 1002), dismissedVersion = 1001, {}, {}, {}) != null)
        assertNull(updateNotice(null, dismissedVersion = 0, {}, {}, {}))
    }

    @Test
    fun guidanceSaysFirstWhyTheMapCannotFollow() {
        val approximate =
            guidanceNotice(offline = true, missing = two, dismissedParts = two, PositionTrouble.Approximate, troubleFixable = true)
        assertEquals(MapNotice.NoPosition(PositionTrouble.Approximate, fixable = true), approximate)
        assertEquals("The map can't follow you: only approximate location is allowed", approximate?.text())
    }

    @Test
    fun guidanceHasTheMissingPartsOnly() {
        assertEquals(MapNotice.Missing(two), guidanceNotice(offline = false, missing = two, dismissedParts = emptySet()))
        assertNull(guidanceNotice(offline = true, missing = two, dismissedParts = emptySet()))
        assertNull(guidanceNotice(offline = false, missing = two, dismissedParts = two))
        assertNull(guidanceNotice(offline = false, missing = emptySet(), dismissedParts = emptySet()))
    }

    @Test
    fun pinakesFallbackDetailDescribesEachFallback() {
        assertEquals(
            "Showing places from people you follow (no cards or other users' places)",
            pinakesFallbackDetail(MapPlacesFallback.Followed),
        )
        assertEquals(
            "Showing places from your offline areas",
            pinakesFallbackDetail(MapPlacesFallback.OfflineAreas),
        )
        assertEquals(
            "Showing places from people you follow and your offline areas",
            pinakesFallbackDetail(MapPlacesFallback.FollowedAndOffline),
        )
        assertNull(pinakesFallbackDetail(null))
    }
}
