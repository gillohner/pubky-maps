package to.pubky.maps.account

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.RUN_SETTINGS_WAIT
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.core.defaultCoreConfig
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The relays the app's one Rust core is built with: the user's Pkarr and sign-in relay lists, each
 * in its own order, from the settings read from the phone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CoreServersTest {
    private val ownPkarr = listOf("https://pkarr.example.org", "https://pkarr.example.net")
    private val ownAuth = listOf("https://relay.example.org/inbox", "https://relay.example.net/inbox")

    /** The user's own lists, both in an order the built-in lists do not have. */
    private val own =
        AppSettings(
            serverOverrides =
                mapOf(
                    Service.PkarrRelay to ownPkarr.map { ServerEntry("", it) },
                    Service.AuthRelay to ownAuth.map { ServerEntry("", it) },
                ),
        )

    /**
     * Settings whose stand-in (the built-in lists, as while the file cannot be opened) is in
     * [settings] at once and whose stored settings come only when [stored] emits them.
     */
    private class OpeningSettings : SettingsRepository {
        override val settings: StateFlow<AppSettings?> = MutableStateFlow(AppSettings.afterLostFile())
        val storedSettings = MutableSharedFlow<AppSettings>(replay = 1)
        override val stored: Flow<AppSettings> = storedSettings
        override val storedState: StateFlow<AppSettings?> = MutableStateFlow(null)

        override fun update(transform: (AppSettings) -> AppSettings): Job = error("not used")
    }

    @Test
    fun theCoreGetsTheUsersRelaysEachListInItsOwnOrder() =
        runTest {
            val repository = OpeningSettings()
            repository.storedSettings.emit(own)

            assertEquals(CoreServers(pkarrRelays = ownPkarr, authRelays = ownAuth), repository.coreServersForTheRun())
            assertEquals(0L, currentTime)
        }

    @Test
    fun theCoreWaitsForTheStoredListsRatherThanTakeTheBuiltInStandIn() =
        runTest {
            val repository = OpeningSettings()
            // The file opens within the wait (the real repository reads it again after 1 s and 3 s).
            backgroundScope.launch {
                delay(2_500)
                repository.storedSettings.emit(own)
            }

            assertEquals(CoreServers(pkarrRelays = ownPkarr, authRelays = ownAuth), repository.coreServersForTheRun())
            assertEquals(2_500L, currentTime)
        }

    @Test
    fun theCoreTakesTheBuiltInRelaysWhenTheFileStillCannotBeOpened() =
        runTest {
            val repository = OpeningSettings()

            assertEquals(
                CoreServers(
                    pkarrRelays = ServerDefaults.lists[Service.PkarrRelay].map { it.url },
                    authRelays = ServerDefaults.lists[Service.AuthRelay].map { it.url },
                ),
                repository.coreServersForTheRun(),
            )
            assertEquals(RUN_SETTINGS_WAIT.inWholeMilliseconds, currentTime)
        }

    @Test
    fun theCoreConfigHoldsTheRelaysAndTheCoresOtherDefaults() {
        val config = coreConfig(CoreServers(pkarrRelays = ownPkarr, authRelays = ownAuth))

        assertEquals(ownPkarr, config.pkarrRelays)
        assertEquals(ownAuth, config.authRelayUrls)
        assertEquals(defaultCoreConfig().copy(pkarrRelays = ownPkarr, authRelayUrls = ownAuth), config)
    }
}
