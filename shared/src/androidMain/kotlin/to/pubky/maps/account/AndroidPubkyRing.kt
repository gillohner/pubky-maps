package to.pubky.maps.account

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

private const val PUBKY_AUTH_SCHEME = "pubkyauth"

/** Pubky Ring (`to.pubky.ring`) through Android intents: Ring handles `pubkyauth://` links. */
class AndroidPubkyRing(
    private val context: Context,
) : PubkyRing {
    // Package visibility: the manifest's <queries> declares to.pubky.ring.
    override fun isInstalled(): Boolean {
        val intent = ringIntent("$PUBKY_AUTH_SCHEME://signin_grant") ?: return false
        return context.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo?.packageName == PUBKY_RING_PACKAGE }
    }

    override fun open(link: String): Boolean {
        val intent = ringIntent(link) ?: return false
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun ringIntent(link: String): Intent? {
        val uri = Uri.parse(link)
        if (!uri.scheme.equals(PUBKY_AUTH_SCHEME, ignoreCase = true) || uri.authority.isNullOrBlank()) return null
        return Intent(Intent.ACTION_VIEW, uri).setPackage(PUBKY_RING_PACKAGE)
    }
}
