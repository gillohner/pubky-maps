package to.pubky.maps.android

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import to.pubky.maps.BuildConfig
import to.pubky.maps.android.crypto.Ed25519Verifier
import to.pubky.maps.offline.regions.ManifestProblem
import to.pubky.maps.offline.regions.ManifestReadResult
import to.pubky.maps.offline.regions.readSignedManifest
import to.pubky.maps.update.decodePublicKey
import java.io.File
import java.security.SecureRandom
import kotlin.io.encoding.Base64

/**
 * The list of offline regions checked with real Ed25519 (Bouncy Castle), the way both flavours do it:
 * the verifier lives in the code both share, and the build's keys are the update feed's.
 */
class RegionManifestSignatureTest {
    private val private = Ed25519PrivateKeyParameters(SecureRandom())
    private val public = private.generatePublicKey().encoded

    private val manifest =
        """{"format":1,"type":"pubky-maps-regions","built":"2026-12-13T18:56:05Z","regions":[""" +
            """{"id":"europe","name":"Europe","parent":null,"bbox":[-32.68,29.63,46.75,81.47]},""" +
            """{"id":"liechtenstein","name":"Liechtenstein","parent":"europe","bbox":[9.47,47.04,9.64,47.28],"files":{"tiles":""" +
            """{"url":"https://packs.example/liechtenstein.osm-vector.pmtiles","size":4242227,"sha256":"${"ab".repeat(32)}"}}}]}"""

    private fun sign(message: String): ByteArray =
        Ed25519Signer().run {
            init(true, private)
            val bytes = message.encodeToByteArray()
            update(bytes, 0, bytes.size)
            generateSignature()
        }

    private fun file(
        manifest: String,
        signature: ByteArray = sign(manifest),
    ): ByteArray {
        val escaped = manifest.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"manifest":"$escaped","signature":"${Base64.encode(signature)}"}""".encodeToByteArray()
    }

    @Test
    fun acceptsAListSignedWithTheKeyAndNothingElse() {
        val valid = readSignedManifest(file(manifest), listOf(public), Ed25519Verifier)
        assertEquals(listOf("europe", "liechtenstein"), (valid as ManifestReadResult.Valid).manifest.regions.map { it.id })
        val changed = manifest.replace("4242227", "4242228")
        assertEquals(
            ManifestReadResult.Invalid(ManifestProblem.BadSignature),
            readSignedManifest(file(changed, signature = sign(manifest)), listOf(public), Ed25519Verifier),
        )
        // The app's own keys did not sign this one.
        val appKeys = BuildConfig.REGIONS_PUBLIC_KEYS.split(',').map(::decodePublicKey)
        assertEquals(ManifestReadResult.Invalid(ManifestProblem.BadSignature), readSignedManifest(file(manifest), appKeys, Ed25519Verifier))
    }

    @Test
    fun theBuildTrustsTheUpdateFeedsKeys() {
        val keys = BuildConfig.REGIONS_PUBLIC_KEYS.split(',')
        val release = File("../release/update-feed-key.pub").readText().trim()
        val dev = File("../release/update-feed-key-dev.pub").readText().trim()
        // A debug build (these tests) also takes the dev key, for the emulator test's fixture list.
        assertEquals(listOf(release, dev), keys)
        assertTrue(keys.all { decodePublicKey(it).size == 32 })
    }
}
