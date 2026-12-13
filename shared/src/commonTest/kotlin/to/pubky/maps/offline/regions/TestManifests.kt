package to.pubky.maps.offline.regions

import okio.ByteString.Companion.toByteString
import to.pubky.maps.update.SignatureVerifier
import kotlin.io.encoding.Base64

/**
 * A stand-in for Ed25519 in tests that run without a crypto library: a "signature" is the key
 * followed by the SHA-256 of the message. The real check is tested where Bouncy Castle is
 * (androidApp's RegionManifestSignatureTest).
 */
internal object TestSignatures : SignatureVerifier {
    val key = ByteArray(32) { 7 }
    val otherKey = ByteArray(32) { 9 }

    fun sign(
        message: ByteArray,
        key: ByteArray = this.key,
    ): ByteArray = key + message.toByteString().sha256().toByteArray()

    override fun verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean = signature.contentEquals(sign(message, publicKey))
}

internal fun sha(seed: Int): String = seed.toString(16).padStart(2, '0').repeat(32)

internal fun fileJson(
    name: String,
    size: Long = 1_000,
    sha256: String = sha(1),
    base: String = "https://packs.example/2026-12-13",
): String = """{"url":"$base/$name","size":$size,"sha256":"$sha256"}"""

/** A manifest of Europe: Liechtenstein and Switzerland, and Germany with Berlin and Bayern. */
internal fun manifestJson(
    built: String = "2026-12-13T18:56:05Z",
    type: String? = MANIFEST_TYPE,
    format: Int = 1,
    extraTop: String = "",
    regions: String = defaultRegions(),
    world: String? = """{"maxzoom":6,"files":{"tiles":${fileJson("world.osm-vector.pmtiles", 34_000)},"landcover":${
        fileJson("world.landcover-vector.pmtiles", 27_000)
    }}}""",
): String =
    buildString {
        append("""{"format":$format,""")
        if (type != null) append(""""type":"$type",""")
        append(""""built":"$built",""")
        append(
            """"sources":{"osm-vector":{"release":"2026-10-27","data":"2026-10-19T00:00:04Z","schema":"shortbread@1.1"},""" +
                """"landcover-vector":{"release":"2026-11-02","schema":"versatiles/landcover@1.0"}},""",
        )
        append(""""boundaries":${fileJson("boundaries-europe.geojson.gz", 500)},""")
        if (world != null) append(""""world":$world,""")
        append(extraTop)
        append(""""regions":[$regions]}""")
    }

internal fun regionJson(
    id: String,
    name: String,
    parent: String?,
    files: Boolean = true,
    size: Long = 1_000,
    seed: Int = 1,
    bbox: String = "[9.47,47.04,9.64,47.28]",
    extra: String = "",
): String =
    buildString {
        append("""{"id":"$id","name":"$name","parent":${if (parent == null) "null" else "\"$parent\""},"bbox":$bbox$extra""")
        if (files) {
            append(
                ""","files":{"tiles":${fileJson("$id.osm-vector.pmtiles", size, sha(seed))},""" +
                    """"landcover":${fileJson("$id.landcover-vector.pmtiles", size / 10, sha(seed + 100))}}""",
            )
        }
        append("}")
    }

internal fun defaultRegions(): String =
    listOf(
        regionJson("europe", "Europe", null, files = false, bbox = "[-32.68,29.63,46.75,81.47]"),
        regionJson("germany", "Germany", "europe", files = false, bbox = "[5.86,47.26,15.05,55.15]"),
        regionJson("liechtenstein", "Liechtenstein", "europe", size = 4_000, seed = 2),
        regionJson("switzerland", "Switzerland", "europe", size = 350_000, seed = 3, bbox = "[5.95,45.81,10.49,47.81]"),
        regionJson("berlin", "Berlin", "germany", size = 60_000, seed = 4, bbox = "[13.08,52.33,13.76,52.68]"),
        regionJson("bayern", "Bayern", "germany", size = 500_000, seed = 5, bbox = "[8.97,47.27,13.84,50.56]"),
    ).joinToString(",")

/** The signed file of [manifest]: the manifest as a string and its signature. */
internal fun signedFile(
    manifest: String,
    key: ByteArray = TestSignatures.key,
    signature: ByteArray = TestSignatures.sign(manifest.encodeToByteArray(), key),
): ByteArray {
    val escaped = manifest.replace("\\", "\\\\").replace("\"", "\\\"")
    return """{"manifest":"$escaped","signature":"${Base64.encode(signature)}"}""".encodeToByteArray()
}

internal fun readTest(
    file: ByteArray,
    keys: List<ByteArray> = listOf(TestSignatures.key),
    allowLocalHttp: Boolean = false,
): ManifestReadResult = readSignedManifest(file, keys, TestSignatures, allowLocalHttp)

internal fun treeOf(manifest: String = manifestJson()): RegionTree =
    RegionTree((readTest(signedFile(manifest)) as ManifestReadResult.Valid).manifest)
