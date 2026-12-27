package to.pubky.maps.offline.regions

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.update.SignatureVerifier
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/** A kind of file a region has. [key] is its name in the manifest's `files`. */
enum class RegionFileKind(
    val key: String,
) {
    /** The map: PMTiles 3, gzip, vector tiles of zoom 0 to 14. */
    Tiles("tiles"),

    /** The land cover the map draws under it: PMTiles 3, gzip, zoom 0 to 10. */
    Landcover("landcover"),

    /** The region's search index, once the pipeline builds one. */
    Search("search"),

    /** The region's Overture Maps places index, separate from OpenStreetMap's [Search]. */
    Overture("overture"),

    /** The region's routing data, once the pipeline builds it. */
    Routing("routing"),

    /** The region's passenger public transport routes and stops: PMTiles 3, gzip, zoom 6 to 14. */
    Transit("transit"),
    ;

    companion object {
        fun fromKey(key: String): RegionFileKind? = entries.firstOrNull { it.key == key }
    }
}

/** One file of the manifest: where it is, how large it is and its SHA-256 (64 lower-case hex digits). */
data class RegionFile(
    val url: String,
    val size: Long,
    val sha256: String,
) {
    /** The file's name, the last part of its address: unique in a manifest, and its name on the phone. */
    val name: String get() = url.substringAfterLast('/')
}

/**
 * A region of the manifest. One with [files] can be downloaded and has no parts; one without is a
 * heading (a continent, a country with parts) for the regions that name it as their [parent].
 */
data class ManifestRegion(
    val id: String,
    val name: String,
    val parent: String?,
    val bounds: AreaBounds,
    val files: Map<RegionFileKind, RegionFile> = emptyMap(),
    /** The time of the OpenStreetMap data in the region's files, when the manifest names it for the region. */
    val mapData: Instant? = null,
) {
    val downloadable: Boolean get() = files.isNotEmpty()

    /** What a download of the region fetches. */
    val bytes: Long get() = files.values.sumOf { it.size }
}

/**
 * The map of the whole world up to [maxZoom], drawn around the downloaded regions. Its tiles may be
 * in another [schema] than the regions' (the pipeline cuts the world from another source).
 */
data class WorldPack(
    val maxZoom: Int,
    val files: Map<RegionFileKind, RegionFile>,
    val schema: String? = null,
    val mapData: Instant? = null,
)

/** The list of regions as signed: `regions.json` of the region packs' pipeline, format 1. */
data class RegionManifest(
    /** When the manifest was written. A manifest older than the one kept is not taken. */
    val built: Instant,
    /**
     * The tile schema of the regions' maps (`openmaptiles@3.16.0`, `shortbread@1.1`), which says which
     * style draws them; null when not named.
     */
    val schema: String?,
    /** The time of the OpenStreetMap data in the packs, when the manifest names one for all; null when not. */
    val mapData: Instant?,
    /** The regions' polygons, one GeoJSON file; null when the manifest names none. */
    val boundaries: RegionFile?,
    val world: WorldPack?,
    /** Every region, each parent before its parts. */
    val regions: List<ManifestRegion>,
)

/** Why a manifest file was not accepted. */
enum class ManifestProblem(
    val message: String,
) {
    Unreadable("The list of regions could not be read."),
    BadSignature("The list of regions is not signed with the Pubky Maps key, so it was ignored."),
    WrongType("The file is not a list of regions, so it was ignored."),
    UnknownFormat("The list of regions is in a newer format. Update the app to read it."),
    Damaged("The list of regions names something this app cannot use, so it was ignored."),
}

sealed interface ManifestReadResult {
    data class Valid(
        val manifest: RegionManifest,
    ) : ManifestReadResult

    data class Invalid(
        val problem: ManifestProblem,
    ) : ManifestReadResult
}

const val MANIFEST_FORMAT = 1
const val MANIFEST_TYPE = "pubky-maps-regions"

/** A file of a GitHub release is under 2 GiB; the manifest never names a larger one. */
const val MAX_REGION_FILE_BYTES: Long = 2_147_483_648

/** Far above a manifest of every region of the world (Europe's 232 regions are about 100 kB). */
const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024

/**
 * The update feed's top-level names. One key signs the update feed and the manifest, the outer names
 * of both signed files are not signed, and the feed's reader ignores names it does not know: a
 * manifest that carried these could be handed to the app as an update, so a manifest with one of
 * them is refused (the pipeline never signs one either).
 */
private val FEED_NAMES = setOf("feed", "app", "channel", "versionCode", "versionName", "minSdk", "apk", "published")

private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

/** Names the app keeps beside the packs (its own files, a file coming in): no pack may take one. */
private val RESERVED = Regex("(^manifest\\.json|^regions\\.json|\\.part|\\.new|\\.checked)$")

/** A file's name becomes a file on the phone: letters, digits, dots, dashes and underscores, not starting with a dot. */
private val FILE_NAME = Regex("^[A-Za-z0-9_-][A-Za-z0-9._-]{0,199}$")
private val json = Json { ignoreUnknownKeys = true }

/**
 * Reads a signed manifest file: `{"manifest": "<json>", "signature": "<base64>"}`. The signature must
 * verify with one of [trustedKeys] over the exact UTF-8 bytes of the manifest string, which is only
 * parsed after that. The manifest must name its `type` ([MANIFEST_TYPE]) and a known `format`, and
 * have none of the update feed's names. Names this version does not know are ignored at every level,
 * and so is a kind of file it does not know. [allowLocalHttp] also takes plain HTTP addresses on the
 * phone itself (127.0.0.1); only debug builds set it, for the emulator test's fixture server.
 */
fun readSignedManifest(
    file: ByteArray,
    trustedKeys: List<ByteArray>,
    verifier: SignatureVerifier,
    allowLocalHttp: Boolean = false,
): ManifestReadResult {
    if (file.size > MAX_MANIFEST_BYTES) return ManifestReadResult.Invalid(ManifestProblem.Unreadable)
    val signed = parseObject(file.decodeToString()) ?: return ManifestReadResult.Invalid(ManifestProblem.Unreadable)
    val text = signed.string("manifest") ?: return ManifestReadResult.Invalid(ManifestProblem.Unreadable)
    val signature =
        try {
            Base64.decode(signed.string("signature") ?: return ManifestReadResult.Invalid(ManifestProblem.BadSignature))
        } catch (_: IllegalArgumentException) {
            return ManifestReadResult.Invalid(ManifestProblem.BadSignature)
        }
    val message = text.encodeToByteArray()
    val signedByUs = signature.size == 64 && trustedKeys.any { verifier.verify(it, message, signature) }
    if (!signedByUs) return ManifestReadResult.Invalid(ManifestProblem.BadSignature)

    val document = parseObject(text) ?: return ManifestReadResult.Invalid(ManifestProblem.Unreadable)
    if (document.string("type") != MANIFEST_TYPE || document.keys.any { it in FEED_NAMES }) {
        return ManifestReadResult.Invalid(ManifestProblem.WrongType)
    }
    if ((document["format"] as? JsonPrimitive)?.intOrNull != MANIFEST_FORMAT) {
        return ManifestReadResult.Invalid(ManifestProblem.UnknownFormat)
    }
    return try {
        ManifestReadResult.Valid(ManifestParser(allowLocalHttp).manifest(document))
    } catch (_: DamagedManifest) {
        ManifestReadResult.Invalid(ManifestProblem.Damaged)
    }
}

private class DamagedManifest : Exception()

private fun parseObject(text: String): JsonObject? =
    try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.child(name: String): JsonObject? = this[name] as? JsonObject

private class ManifestParser(
    private val allowLocalHttp: Boolean,
) {
    /** Every file's name, to refuse a name two files share: a mirror serves each file under its name. */
    private val names = mutableSetOf<String>()

    fun manifest(document: JsonObject): RegionManifest {
        val built = document.string("built")?.let(::instant) ?: throw DamagedManifest()
        val tiles = tilesSource(document)
        val boundaries = document.child("boundaries")?.let(::file)
        val world =
            document.child("world")?.let { world ->
                val maxZoom = (world["maxzoom"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..PmtilesArchive.MAX_ZOOM }
                val files = files(world)
                if (maxZoom == null || RegionFileKind.Tiles !in files) throw DamagedManifest()
                // The world names its own sources; a manifest from before that has the regions' ones.
                val source = tilesSource(world) ?: tiles
                WorldPack(maxZoom, files, source?.string("schema"), source?.string("data")?.let(::instant))
            }
        val regions = mutableListOf<ManifestRegion>()
        val ids = mutableSetOf<String>()
        for (element in document["regions"] as? JsonArray ?: throw DamagedManifest()) {
            val region = region(element as? JsonObject ?: throw DamagedManifest())
            // Each parent comes before its parts, so the tree has no loop and no part without a parent.
            if (!ids.add(region.id) || (region.parent != null && region.parent !in ids)) throw DamagedManifest()
            regions += region
        }
        // A heading's parts name it; a region with files has none.
        val parents = regions.mapNotNull { it.parent }.toSet()
        if (regions.any { it.downloadable && it.id in parents }) throw DamagedManifest()
        return RegionManifest(
            built = built,
            schema = tiles?.string("schema"),
            mapData = tiles?.string("data")?.let(::instant),
            boundaries = boundaries,
            world = world,
            regions = regions,
        )
    }

    private fun region(region: JsonObject): ManifestRegion {
        val id = region.string("id")?.takeIf { it.isNotBlank() && it.length <= MAX_TEXT } ?: throw DamagedManifest()
        val name = region.string("name")?.let(::plainName)?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT } ?: throw DamagedManifest()
        val parent =
            when (val value = region["parent"]) {
                null, JsonNull -> null
                else -> (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw DamagedManifest()
            }
        val box = (region["bbox"] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull ?: throw DamagedManifest() }
        if (box == null || box.size != 4) throw DamagedManifest()
        val (west, south, east, north) = box
        if (west !in -180.0..180.0 || east !in -180.0..180.0 || south !in -90.0..90.0 || north !in -90.0..90.0) throw DamagedManifest()
        if (west >= east || south >= north) throw DamagedManifest()
        val files = if (region["files"] == null) emptyMap() else files(region)
        if (region["files"] != null && RegionFileKind.Tiles !in files) throw DamagedManifest()
        val data = region.string("data")?.let(::instant)
        return ManifestRegion(id, name, parent, AreaBounds(west, south, east, north), files, data)
    }

    /**
     * What [holder]'s `sources` says of the map's tiles: `tiles`, by the kind of file it describes, or
     * `osm-vector`, by the planet file, as the first builds wrote it.
     */
    private fun tilesSource(holder: JsonObject): JsonObject? = holder.child("sources")?.let { it.child("tiles") ?: it.child("osm-vector") }

    /** The files of [holder]'s `files` by kind; a kind this version does not know is left out. */
    private fun files(holder: JsonObject): Map<RegionFileKind, RegionFile> {
        val files = holder.child("files") ?: throw DamagedManifest()
        return files.entries
            .mapNotNull { (key, value) ->
                val kind = RegionFileKind.fromKey(key) ?: return@mapNotNull null
                kind to file(value)
            }.toMap()
    }

    private fun file(element: JsonElement): RegionFile {
        val file = element as? JsonObject ?: throw DamagedManifest()
        val url = file.string("url") ?: throw DamagedManifest()
        val size = (file["size"] as? JsonPrimitive)?.longOrNull ?: throw DamagedManifest()
        val sha256 = file.string("sha256") ?: throw DamagedManifest()
        val allowed = url.startsWith("https://") || (allowLocalHttp && url.startsWith("http://127.0.0.1:"))
        if (!allowed || url.any { it.isWhitespace() } || '?' in url || '#' in url) throw DamagedManifest()
        if (size !in 1 until MAX_REGION_FILE_BYTES || !SHA256_HEX.matches(sha256)) throw DamagedManifest()
        val result = RegionFile(url, size, sha256)
        if (!FILE_NAME.matches(result.name) || RESERVED.containsMatchIn(result.name) || !names.add(result.name)) throw DamagedManifest()
        return result
    }

    /**
     * A region's name as one line of text: Geofabrik writes some with HTML line breaks
     * ("Sørlandet<br />(Southern Norway)"), which become a space.
     */
    private fun plainName(name: String): String = name.replace(TAG, " ").replace(SPACES, " ").trim()

    private fun instant(text: String): Instant =
        try {
            Instant.parse(text)
        } catch (_: IllegalArgumentException) {
            throw DamagedManifest()
        }

    private companion object {
        const val MAX_TEXT = 200
        val TAG = Regex("<[^>]*>")
        val SPACES = Regex("\\s+")
    }
}
