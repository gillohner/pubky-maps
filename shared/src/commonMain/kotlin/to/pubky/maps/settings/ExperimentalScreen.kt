package to.pubky.maps.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.SectionHeader

/**
 * Whether the signed-in user's sign-in lets the app write typed posts, for Settings > Experimental:
 * [Allowed], [NotAllowed] (they sign in again to allow it), or [Unknown] (signed out, or the
 * homeserver was not reached yet since the app started).
 */
enum class TypedPostsGrant { Allowed, NotAllowed, Unknown }

/** The dialog Settings > Experimental shows after typed posts were switched on, while signed in without their permission. */
sealed interface SignInAgainDialog {
    /** Offers a new sign-in now. */
    data object Offer : SignInAgainDialog

    /** [waiting] changes wait on this phone: a sign-out would drop them, so the new sign-in waits for them. */
    data class AfterWaiting(
        val waiting: Int,
    ) : SignInAgainDialog
}

/**
 * Settings > Experimental: features still being tried. The switch "Typed posts (experimental)" (off by
 * default) and the Experimental Nexus server list its reads use. Signed in with a sign-in that does not allow typed
 * posts ([grant] [TypedPostsGrant.NotAllowed]), the page offers a new sign-in ([onSignInAgain]) under
 * the switch, and [dialog] asks once right after the switch went on.
 */
@Composable
fun ExperimentalScreen(
    settings: AppSettings,
    grant: TypedPostsGrant,
    onTypedPostsChange: (Boolean) -> Unit,
    onOpenService: (Service) -> Unit,
    onSignInAgain: () -> Unit,
    onBack: () -> Unit,
    dialog: SignInAgainDialog? = null,
    onDialogDone: () -> Unit = {},
) {
    SettingsPage(title = "Experimental", onBack = onBack) {
        item { PageIntro("Features still being tried out. They can change or go away in a later version.") }
        item {
            SwitchRow(
                title = "Typed posts (experimental)",
                summary = TYPED_POSTS_SUMMARY,
                checked = settings.typedPosts,
                onCheckedChange = onTypedPostsChange,
            )
        }
        if (settings.typedPosts && grant == TypedPostsGrant.NotAllowed) {
            item {
                LinkRow(
                    title = "Sign in again",
                    summary = "Your sign-in does not allow typed posts yet. Sign in again with Pubky Ring to allow them.",
                    onClick = onSignInAgain,
                )
            }
        }
        item { SectionHeader("Servers") }
        item { ServiceRow(Service.ExperimentalNexus, settings, onClick = { onOpenService(Service.ExperimentalNexus) }) }
    }
    when (dialog) {
        SignInAgainDialog.Offer -> {
            AlertDialog(
                onDismissRequest = onDialogDone,
                title = { Text("Sign in again?") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(SIGN_IN_AGAIN_TEXT)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        onDialogDone()
                        onSignInAgain()
                    }) { Text("Sign in again") }
                },
                dismissButton = { TextButton(onClick = onDialogDone) { Text("Not now") } },
            )
        }

        is SignInAgainDialog.AfterWaiting -> {
            AlertDialog(
                onDismissRequest = onDialogDone,
                title = { Text("Sign in again later") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(signInAfterWaitingText(dialog.waiting))
                    }
                },
                confirmButton = { TextButton(onClick = onDialogDone) { Text("OK") } },
            )
        }

        null -> {}
    }
}

/** The switch's one line: what it does, and that the format may change. */
internal const val TYPED_POSTS_SUMMARY =
    "Post facts about places (public) and keep routes on your homeserver (private). The format may change."

private const val SIGN_IN_AGAIN_TEXT =
    "Typed posts and private routes are kept in their own folders on your homeserver. Your sign-in does not allow writing there yet: " +
        "sign in again with Pubky Ring to allow it."

internal fun signInAfterWaitingText(waiting: Int): String {
    val changes = if (waiting == 1) "1 change waits" else "$waiting changes wait"
    return "Typed posts need a new sign-in with Pubky Ring. $changes on this phone to be sent, and signing out would drop " +
        "${if (waiting == 1) "it" else "them"}: sign in again from this page once ${if (waiting == 1) "it is" else "they are"} sent."
}
