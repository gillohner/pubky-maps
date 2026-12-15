package to.pubky.maps.android

import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.regions.CatalogState
import to.pubky.maps.offline.regions.DownloadPhase
import to.pubky.maps.offline.regions.ManifestRegion
import to.pubky.maps.offline.regions.RegionDownload
import to.pubky.maps.offline.regions.RegionFile
import to.pubky.maps.offline.regions.RegionFileKind
import to.pubky.maps.offline.regions.RegionManifest
import to.pubky.maps.offline.regions.RegionPack
import to.pubky.maps.offline.regions.RegionTree
import to.pubky.maps.offline.regions.RegionsState
import to.pubky.maps.offline.regions.WaitReason
import to.pubky.maps.offline.regions.WorldPack
import to.pubky.maps.offline.regions.packOf
import to.pubky.maps.offline.regions.worldPack
import kotlin.time.Instant

/** A list of regions for the screens' tests: Europe with countries of real sizes, Germany with parts. */
internal object RegionFixtures {
    private const val BASE = "https://packs.example/2026-12-13-europe"

    private fun file(
        name: String,
        size: Long,
        seed: Int,
    ) = RegionFile("$BASE/$name", size, seed.toString(16).padStart(2, '0').repeat(32))

    private fun region(
        id: String,
        name: String,
        parent: String,
        megabytes: Double,
        seed: Int,
    ) = ManifestRegion(
        id,
        name,
        parent,
        AreaBounds(5.95, 45.81, 10.49, 47.81),
        mapOf(
            RegionFileKind.Tiles to file("$id.osm-vector.pmtiles", (megabytes * 1_000_000).toLong(), seed),
            RegionFileKind.Landcover to file("$id.landcover-vector.pmtiles", (megabytes * 12_000).toLong(), seed + 100),
        ),
    )

    private fun heading(
        id: String,
        name: String,
        parent: String?,
    ) = ManifestRegion(id, name, parent, AreaBounds(-32.68, 29.63, 46.75, 81.47))

    val manifest =
        RegionManifest(
            built = Instant.parse("2026-12-13T18:56:05Z"),
            schema = "shortbread@1.1",
            mapData = Instant.parse("2026-10-19T00:00:04Z"),
            boundaries = file("boundaries-europe.geojson.gz", 562_737, 250),
            world = WorldPack(6, mapOf(RegionFileKind.Tiles to file("world.osm-vector.pmtiles", 34_132_697, 251))),
            regions =
                listOf(
                    heading("europe", "Europe", null),
                    heading("germany", "Germany", "europe"),
                    region("albania", "Albania", "europe", 51.9, 1),
                    region("austria", "Austria", "europe", 597.0, 2),
                    region("belgium", "Belgium", "europe", 312.0, 3),
                    region("denmark", "Denmark", "europe", 287.4, 4),
                    region("iceland", "Iceland", "europe", 49.2, 5),
                    region("liechtenstein", "Liechtenstein", "europe", 4.2, 6),
                    region("luxembourg", "Luxembourg", "europe", 28.6, 7),
                    region("sweden", "Sweden", "europe", 1_178.7, 8),
                    region("switzerland", "Switzerland", "europe", 350.6, 9),
                    region("bayern", "Bayern", "germany", 603.2, 10),
                    region("berlin", "Berlin", "germany", 61.8, 11),
                    region("hamburg", "Hamburg", "germany", 44.1, 12),
                ),
        )
    val tree = RegionTree(manifest)
    val catalog = CatalogState(loaded = true, tree = tree)

    fun pack(id: String): RegionPack = tree.packOf(tree[id]!!, external = false)

    private fun download(
        id: String,
        phase: DownloadPhase,
        share: Double = 0.0,
    ): RegionDownload {
        val pack = pack(id)
        return RegionDownload(pack, phase, (pack.bytes * share).toLong(), auto = false)
    }

    /** The map of Switzerland on the phone as an older build's, so the list names an update for it. */
    private val olderSwitzerland =
        pack("switzerland").let { pack ->
            pack.copy(files = listOf(pack.files[0].copy(sha256 = "ab".repeat(32)), pack.files[1]))
        }

    /** One region in every state a row can show. */
    val everyState =
        RegionsState(
            loaded = true,
            installed = listOf(pack("liechtenstein"), olderSwitzerland, pack("berlin")),
            world = tree.worldPack(),
            downloads =
                listOf(
                    download("austria", DownloadPhase.Downloading, share = 0.41),
                    download("belgium", DownloadPhase.Paused, share = 0.64),
                    download("denmark", DownloadPhase.Waiting(WaitReason.WiFi)),
                    download("iceland", DownloadPhase.Waiting(WaitReason.Connection)),
                    download("luxembourg", DownloadPhase.Failed("The file is no longer on the server.")),
                ),
        )

    /**
     * As [everyState], with a download whose file is being checked (a ring that turns) and Berlin,
     * on the phone, whose update failed ("Update failed:" in red, with its menu).
     */
    val withChecking =
        everyState.copy(
            downloads =
                everyState.downloads +
                    download("albania", DownloadPhase.Checking, share = 1.0) +
                    RegionDownload(pack("berlin"), DownloadPhase.Failed("The server is busy."), 0, auto = true),
        )

    /** A phone with two regions, one of them downloading. */
    val some =
        RegionsState(
            loaded = true,
            installed = listOf(pack("liechtenstein"), olderSwitzerland),
            world = tree.worldPack(),
            downloads = listOf(download("austria", DownloadPhase.Downloading, share = 0.41)),
        )
}

/** When the custom areas of the screenshots were downloaded: 2026-12-14T12:00Z, so a done area's row reads "December 2026". */
internal const val DOWNLOADED_DEC_2026 = 1_797_249_600_000L
