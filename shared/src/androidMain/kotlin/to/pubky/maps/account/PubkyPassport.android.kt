package to.pubky.maps.account

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * The extra that makes a browser open a view intent as a Custom Tab (the Custom Tabs protocol;
 * `CustomTabsIntent.EXTRA_SESSION`). A browser without Custom Tabs opens it as a normal tab.
 */
internal const val CUSTOM_TABS_SESSION = "android.support.customtabs.extra.SESSION"

/** [url] as a Custom Tab, from [context] (the activity: the tab then sits in the app's task). */
internal fun browserTabIntent(
    context: Context,
    url: String,
): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .putExtras(Bundle().apply { putBinder(CUSTOM_TABS_SESSION, null) })
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .apply { if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

@Composable
actual fun rememberBrowserTabOpener(): (url: String) -> Boolean {
    val context = LocalContext.current
    return remember(context) {
        { url ->
            try {
                context.startActivity(browserTabIntent(context, url))
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }
}
