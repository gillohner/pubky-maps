package to.pubky.maps.search

import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox

/** The recorded service answers in src/commonTest/fixtures/search (tests run in the module directory). */
internal object Fixtures {
    private val dir = "src/commonTest/fixtures/search".toPath()

    fun read(name: String): String = FileSystem.SYSTEM.read(dir / name) { readUtf8() }

    fun photon(slug: String): List<PhotonPlace> = parsePhoton(read("$slug.photon.json"))

    fun pinakes(slug: String): List<PinakesPlace> = parsePinakes(read("$slug.pinakes.json"))

    /** The map of the query set: Zürich at zoom 13 on a phone. */
    val zurich = SearchArea(centre = GeoPoint(47.3769, 8.5417), zoom = 13.0, halfDiagonalMeters = 3333.0)

    /** Zürich's old town on a phone at zoom 16: the view the cafe-oldtown answers were recorded for. */
    val oldTown = GeoBox(west = 8.5418, south = 47.3692, east = 8.5462, north = 47.3758)
    val oldTownArea = SearchArea(centre = GeoPoint(47.3725, 8.544), zoom = 16.0, halfDiagonalMeters = 400.0, view = oldTown)
}

internal fun registerTestSearchAssets() {
    registerSearchAssets { path ->
        val file =
            listOf(
                "../androidApp/src/main/assets/$path".toPath(),
                "androidApp/src/main/assets/$path".toPath(),
                "src/main/assets/$path".toPath(),
            ).firstOrNull { FileSystem.SYSTEM.exists(it) } ?: return@registerSearchAssets null
        FileSystem.SYSTEM.read(file) { readByteArray() }
    }
}
