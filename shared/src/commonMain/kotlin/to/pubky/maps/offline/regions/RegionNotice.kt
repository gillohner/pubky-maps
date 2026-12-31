package to.pubky.maps.offline.regions

import to.pubky.maps.config.reaches
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.holds
import to.pubky.maps.ui.factsLine

/** What the map says about the downloaded regions in Offline mode or without a connection. */
sealed interface RegionNotice {
    /** The smallest region around the map's centre is not on the phone: "Download Zürich · 180 MB". */
    data class Download(
        val id: String,
        val name: String,
        val bytes: Long,
    ) : RegionNotice

    /** Its download waits: "Zürich waits for Wi-Fi", or "for a connection". */
    data class Waiting(
        val id: String,
        val name: String,
        val reason: WaitReason,
    ) : RegionNotice

    /** Its download runs, or is paused: "Zürich · 42 %". */
    data class Downloading(
        val id: String,
        val name: String,
        val percent: Int,
        val paused: Boolean = false,
    ) : RegionNotice

    /** Its download failed: "Zürich: the download failed". */
    data class Failed(
        val id: String,
        val name: String,
    ) : RegionNotice

    /** Its download just ended: "Zürich is ready", for [READY_FOR] after it. */
    data class Ready(
        val name: String,
    ) : RegionNotice

    /** The phone holds no map of the view and the chip does not apply: "No map of this area on this phone". */
    data object NoMap : RegionNotice

    companion object {
        const val READY_FOR_MS = 2_000L

        /** The chip shows from this zoom on: further out the world map draws, and a region would be a guess. */
        const val MIN_ZOOM = 7.0
    }
}

/** The text of the notice on the map. */
fun RegionNotice.text(): String =
    when (this) {
        is RegionNotice.Download -> factsLine("Download $name", formatRegionSize(bytes))
        is RegionNotice.Waiting -> "$name waits for " + if (reason == WaitReason.Connection) "a connection" else "Wi-Fi"
        is RegionNotice.Downloading -> if (paused) factsLine(name, "paused at $percent %") else factsLine(name, "$percent %")
        is RegionNotice.Failed -> "$name: the download failed"
        is RegionNotice.Ready -> "$name is ready"
        RegionNotice.NoMap -> "No map of this area on this phone"
    }

/**
 * The notice for a map resting at [zoom] around [lon], [lat]: none online with Offline mode off
 * ([offline] false), else the region around the centre and its state, or "No map of this area on
 * this phone" where the phone has no map and no region can be offered (no list or boundaries yet,
 * the region's chip dismissed). [ready] is the region whose download just ended, while its "is
 * ready" shows.
 */
fun regionNotice(
    offline: Boolean,
    zoom: Double,
    lon: Double,
    lat: Double,
    tree: RegionTree?,
    boundaries: RegionBoundaries?,
    phone: RegionsState,
    dismissed: Set<String> = emptySet(),
    ready: String? = null,
    /** The custom areas on the phone: one that holds the centre draws the map there. */
    areas: List<AreaBounds> = emptyList(),
): RegionNotice? {
    if (!offline) return null
    if (areas.any { it.holds(lon, lat) }) return null
    if (ready != null) phone.installed(ready)?.let { return RegionNotice.Ready(it.name) }
    val hasWorld = phone.world != null
    // Only the packs the regions' style draws make a map (a pack in another schema waits for its update).
    val drawn = phone.installed.filter(RegionMapFiles::drawn)
    // Further out the world map draws; with none, nothing does.
    if (!(zoom reaches RegionNotice.MIN_ZOOM)) return if (hasWorld || drawn.isNotEmpty()) null else RegionNotice.NoMap
    // A region on the phone that holds the centre draws the map, whatever the list says now.
    if (drawn.any { pack -> boundaries?.smallestAt(lon, lat, listOf(pack.id)) != null }) return null
    if (tree == null || boundaries == null) {
        val inBox = drawn.any { lon in it.west..it.east && lat in it.south..it.north }
        return if (inBox) null else RegionNotice.NoMap
    }
    val downloadable =
        tree.manifest.regions
            .filter { it.downloadable }
            .map { it.id }
    // Out at sea, or outside every region of the list: the world map draws what there is.
    val id = boundaries.smallestAt(lon, lat, downloadable) ?: return if (hasWorld) null else RegionNotice.NoMap
    val region = tree[id] ?: return RegionNotice.NoMap
    phone.download(id)?.let { download ->
        val percent = if (download.fetchBytes > 0) (download.fetchedBytes * 100 / download.fetchBytes).toInt() else 0
        return when (val phase = download.phase) {
            is DownloadPhase.Waiting -> {
                if (phase.reason == WaitReason.Turn) {
                    RegionNotice.Downloading(id, region.name, percent)
                } else {
                    RegionNotice.Waiting(id, region.name, phase.reason)
                }
            }

            DownloadPhase.Downloading, DownloadPhase.Checking -> {
                RegionNotice.Downloading(id, region.name, percent)
            }

            DownloadPhase.Paused -> {
                RegionNotice.Downloading(id, region.name, percent, paused = true)
            }

            is DownloadPhase.Failed -> {
                RegionNotice.Failed(id, region.name)
            }
        }
    }
    // On the phone but not drawn (another schema): its update is what the map needs.
    if (phone.installed(id) != null) return RegionNotice.NoMap
    if (id in dismissed) return RegionNotice.NoMap
    return RegionNotice.Download(id, region.name, region.bytes)
}
