package to.pubky.maps.you

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.emptyFlow
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.config.AppSettings
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.WriteUi

/** The You page wired to live [account] and [writes] state. */
@Composable
fun YouRoute(
    account: AccountUi?,
    writes: WriteUi?,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccount: (() -> Unit)? = null,
    onOpenPlace: ((place: String) -> Unit)? = null,
    onOpenAllBookmarks: (() -> Unit)? = null,
    onOpenCollection: ((uri: String) -> Unit)? = null,
    onOpenAllCollections: (() -> Unit)? = null,
    settings: AppSettings? = null,
    updateReady: Boolean = false,
) {
    val accountState =
        account
            ?.controller
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value ?: AccountState.SignedOut()
    val own =
        writes
            ?.controller
            ?.own
            ?.collectAsStateWithLifecycle()
            ?.value ?: OwnData()
    LaunchedEffect(account, writes) {
        account?.controller?.refresh()
        writes?.controller?.refreshLists()
    }
    val controller = writes?.controller
    val names = own.names
    val normalize: (String) -> String = remember(controller) { { controller?.normalize(it) ?: it } }
    val placeLabel: (String) -> String = remember(names, normalize) { { place -> accountPlaceLabel(place, names, normalize) } }
    YouScreen(
        state = youUiState(account = accountState, own = own, placeLabel = placeLabel, refreshing = own.listsLoading, settings = settings),
        onBack = onBack,
        onOpenSettings = onOpenSettings,
        onOpenAccount = onOpenAccount,
        onOpenPlace = onOpenPlace,
        onOpenAllBookmarks = onOpenAllBookmarks,
        onOpenCollection = onOpenCollection,
        onOpenAllCollections = onOpenAllCollections,
        onCreateCollection = controller?.let { c -> { name, description, kept -> c.createList(null, name, kept, description) } },
        writeMessages = controller?.messages ?: emptyFlow(),
        updateReady = updateReady,
    )
}
