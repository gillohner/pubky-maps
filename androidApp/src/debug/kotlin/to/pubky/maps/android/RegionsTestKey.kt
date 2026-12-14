package to.pubky.maps.android

import android.content.Context
import to.pubky.maps.update.decodePublicKey
import java.io.File

/**
 * Debug builds only: a public key the regions emulator test (scripts/ci/emulator-regions.sh) puts
 * into `files/region-probe/regions-key.pub` with `run-as`, to sign its fixture list of regions with
 * a key it makes for the run. The release and dev keys' private halves are secrets of the release
 * workflow, which a test job never sees. No file, no extra key. Reads the disk: called when a list is
 * checked, off the main thread.
 */
internal fun regionsTestKeys(context: Context): List<ByteArray> =
    File(context.filesDir, "region-probe/regions-key.pub")
        .takeIf { it.isFile }
        ?.let { runCatching { listOf(decodePublicKey(it.readText())) }.getOrNull() }
        .orEmpty()
