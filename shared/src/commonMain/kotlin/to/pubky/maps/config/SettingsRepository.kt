package to.pubky.maps.config

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The user's settings, kept across app starts. */
interface SettingsRepository {
    /**
     * The current settings; null only until the stored settings have been read at start-up, or the
     * stand-in used while the file cannot be opened was taken instead.
     */
    val settings: StateFlow<AppSettings?>

    /**
     * The settings as read from the phone, then each change stored: unlike [settings], never the
     * stand-in used while the file cannot be opened at all, which holds the built-in server lists.
     * For what must follow the user's own lists, such as a request the user did not start or a
     * comparison with the lists of an earlier run.
     */
    val stored: Flow<AppSettings>

    /**
     * What was last read from the phone or stored, or null while the file has not been read yet
     * (including while it cannot be opened at all and [settings] shows the stand-in).
     */
    val storedState: StateFlow<AppSettings?>

    /**
     * Changes the settings and stores them, in the repository's own scope, so leaving a screen or
     * turning the phone does not cancel a change on its way to disk. [transform] gets the stored
     * settings at that moment. When the file cannot be written (a full disk), nothing changes, so the
     * screens keep showing what is stored.
     */
    fun update(transform: (AppSettings) -> AppSettings): Job

    /**
     * Like [update], suspending until the write finishes and returning whether the new settings were
     * stored.
     */
    suspend fun tryUpdate(transform: (AppSettings) -> AppSettings): Boolean {
        update(transform).join()
        return true
    }
}

/**
 * The addresses of [service]'s list in the first settings of this flow. On
 * [SettingsRepository.stored]: the user's list once the settings were read from the phone, or the
 * defaults when the settings file was lost ([AppSettings.afterLostFile]). For requests the user did
 * not start, such as a note sent from the outbox as the app starts: the built-in defaults used
 * before the file could be read could send to a server the user removed.
 */
suspend fun Flow<AppSettings>.loadedServers(service: Service): List<String> = first().servers[service].map { it.url }

/**
 * The settings for what keeps its servers for the whole run, such as the Rust core's Pkarr and
 * sign-in relays: the ones read from the phone ([SettingsRepository.stored]), or, when the file
 * still cannot be opened after [wait], the stand-in in [SettingsRepository.settings]. Taking the
 * stand-in at once would keep its built-in lists until the next start, though the file is usually
 * read a second later.
 */
suspend fun SettingsRepository.settingsForTheRun(wait: Duration = RUN_SETTINGS_WAIT): AppSettings =
    withTimeoutOrNull(wait) { stored.first() } ?: settings.filterNotNull().first()

/**
 * How long [settingsForTheRun] waits for the settings file: long enough for the reads
 * [DataStoreSettingsRepository] tries again after 1 s and 3 s, short enough that the core's first
 * use (a sign-in, a map link) on failing storage is not held long.
 */
val RUN_SETTINGS_WAIT: Duration = 5.seconds

/**
 * Settings in one JSON file at [path], written atomically by AndroidX DataStore. A file that cannot
 * be read is replaced by [AppSettings.afterLostFile]; while the file cannot be opened at all, the
 * same settings are used in [settings] (not in [stored]) and reading is tried again. Only one
 * instance may exist per file in a process.
 */
class DataStoreSettingsRepository(
    fileSystem: FileSystem,
    path: Path,
    private val scope: CoroutineScope,
    codec: SettingsCodec = SettingsCodec(),
) : SettingsRepository {
    private val store: DataStore<AppSettings> =
        DataStoreFactory.create(
            storage = OkioStorage(fileSystem, CodecSerializer(codec), producePath = { path }),
            corruptionHandler = ReplaceFileCorruptionHandler { AppSettings.afterLostFile() },
            scope = scope,
        )

    /** What was last read from the file or stored, null until the first read. */
    private val read = MutableStateFlow<AppSettings?>(null)

    override val settings: StateFlow<AppSettings?> =
        store.data
            .onEach { read.value = it }
            .retryWhen { cause, attempt ->
                if (cause !is IOException) return@retryWhen false
                if (attempt == 0L) emit(AppSettings.afterLostFile())
                delay(READ_RETRY_DELAY_MS * (attempt + 1).coerceAtMost(MAX_READ_RETRY_FACTOR))
                true
            }.stateIn(scope, SharingStarted.Eagerly, null)

    override val stored: Flow<AppSettings> = read.filterNotNull()

    override val storedState: StateFlow<AppSettings?> = read

    override fun update(transform: (AppSettings) -> AppSettings): Job = scope.launch { tryUpdate(transform) }

    override suspend fun tryUpdate(transform: (AppSettings) -> AppSettings): Boolean =
        scope
            .async {
                try {
                    store.updateData(transform)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Not stored (disk full, or a change that no longer applies); the settings flow still
                    // holds the stored state, so the screens show it.
                    false
                }
            }.await()

    private companion object {
        const val READ_RETRY_DELAY_MS = 1_000L
        const val MAX_READ_RETRY_FACTOR = 30L
    }
}

private class CodecSerializer(
    private val codec: SettingsCodec,
) : OkioSerializer<AppSettings> {
    override val defaultValue: AppSettings = AppSettings()

    override suspend fun readFrom(source: BufferedSource): AppSettings =
        try {
            codec.decode(source.readUtf8())
        } catch (e: UnreadableSettingsException) {
            throw CorruptionException("Unreadable settings file", e)
        }

    override suspend fun writeTo(
        t: AppSettings,
        sink: BufferedSink,
    ) {
        sink.writeUtf8(codec.encode(t))
    }
}
