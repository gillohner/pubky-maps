package to.pubky.maps.typed

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import to.pubky.maps.account.mapped
import to.pubky.maps.config.Service
import to.pubky.maps.core.AccessEntrance
import to.pubky.maps.core.ConditionState
import to.pubky.maps.core.ConditionSubject
import to.pubky.maps.core.CoreException
import to.pubky.maps.core.PaidMethod
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.TypedPlace
import to.pubky.maps.core.TypedPost
import to.pubky.maps.core.TypedPostContent
import to.pubky.maps.core.normalizePlaceUri
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.write.ConditionAbout
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.EntranceIs
import to.pubky.maps.write.PaidHow
import java.io.File

/** [TypedPostReader] on the Rust core's UniFFI bindings. */
class UniffiTypedPostReader(
    private val core: PubkyMapsCore,
) : TypedPostReader {
    override suspend fun own(limit: Int): List<TypedPostView> = mapped { core.listTypedPosts(limit.toUInt()).posts.map { it.toView() } }

    override suspend fun of(
        user: String,
        limit: Int,
    ): List<TypedPostView> = mapped { core.listPublicTypedPosts(user, limit.toUInt()).posts.map { it.toView() } }

    override suspend fun follows(): List<String> = mapped { core.listFollows() }

    override suspend fun read(versionUri: String): TypedPostView = mapped { core.readPublicTypedPost(versionUri).toView() }

    override fun normalize(link: String): String =
        try {
            normalizePlaceUri(link)
        } catch (_: CoreException) {
            link
        }
}

/** A typed post as common code reads it. */
internal fun TypedPost.toView(): TypedPostView {
    val geo = place as? TypedPlace.Geo
    return TypedPostView(
        uri = uri,
        author = author,
        createdAt = createdAtMs,
        parent = parent,
        point = geo?.let { GeoPoint(it.lat, it.lon) },
        content =
            when (val c = content) {
                is TypedPostContent.Paid -> {
                    TypedContent.Paid(
                        when (c.method) {
                            PaidMethod.LIGHTNING -> PaidHow.Lightning
                            PaidMethod.ONCHAIN -> PaidHow.Onchain
                            PaidMethod.BOTH -> PaidHow.Both
                        },
                        c.atMs,
                    )
                }

                is TypedPostContent.Condition -> {
                    TypedContent.Condition(c.subject.toApp(), c.state.toApp(), c.note, c.expiresAtMs)
                }

                is TypedPostContent.Review -> {
                    TypedContent.Review(c.rating.toInt(), c.text)
                }

                is TypedPostContent.Access -> {
                    TypedContent.Access(
                        c.entrance?.let {
                            when (it) {
                                AccessEntrance.STEP_FREE -> EntranceIs.StepFree
                                AccessEntrance.STEPS -> EntranceIs.Steps
                                AccessEntrance.RAMP -> EntranceIs.Ramp
                            }
                        },
                        c.toilet,
                        c.note,
                    )
                }

                is TypedPostContent.Found -> {
                    TypedContent.Found(c.taxon, c.common, c.count?.toInt())
                }
            },
    )
}

private fun ConditionSubject.toApp(): ConditionAbout =
    when (this) {
        ConditionSubject.WATER -> ConditionAbout.Water
        ConditionSubject.TOILET -> ConditionAbout.Toilet
        ConditionSubject.TRAIL -> ConditionAbout.Trail
        ConditionSubject.BENCH -> ConditionAbout.Bench
        ConditionSubject.SHELTER -> ConditionAbout.Shelter
        ConditionSubject.OTHER -> ConditionAbout.Other
    }

private fun ConditionState.toApp(): ConditionIs =
    when (this) {
        ConditionState.OK -> ConditionIs.Ok
        ConditionState.CLOSED -> ConditionIs.Closed
        ConditionState.DIRTY -> ConditionIs.Dirty
        ConditionState.BROKEN -> ConditionIs.Broken
        ConditionState.DRY -> ConditionIs.Dry
    }

/**
 * The app index in [file] (`typed-posts.json` in the no-backup folder): written to a temporary file
 * first and moved over the old one, so a crash mid-write leaves the last index. A file that cannot be
 * read counts as none.
 */
class FileTypedIndexStore(
    private val file: File,
) : TypedIndexStore {
    private val json = Json { ignoreUnknownKeys = true }

    override fun read(): StoredTypedIndex? =
        if (!file.exists()) {
            null
        } else {
            runCatching { json.decodeFromString(StoredTypedIndex.serializer(), file.readText()) }.getOrNull()
        }

    override fun write(index: StoredTypedIndex) {
        val next = File(file.parentFile, file.name + ".new")
        next.writeText(json.encodeToString(StoredTypedIndex.serializer(), index))
        if (!next.renameTo(file)) {
            file.delete()
            next.renameTo(file)
        }
    }

    override fun clear() {
        file.delete()
        File(file.parentFile, file.name + ".new").delete()
    }
}

/**
 * Typed post reads for the app process: the app index kept in `typed-posts.json` in the no-backup
 * folder (never in an Android backup), the core ([core]) reading homeservers, and the Experimental
 * Nexus list of [settings] through [client]. State lives on [main]; the file is read and written on IO.
 */
fun androidTypedServices(
    context: android.content.Context,
    main: kotlinx.coroutines.CoroutineScope,
    core: suspend () -> PubkyMapsCore,
    account: kotlinx.coroutines.flow.Flow<to.pubky.maps.account.AccountState>,
    deleted: kotlinx.coroutines.flow.Flow<Set<String>>,
    settings: to.pubky.maps.config.SettingsRepository,
    client: io.ktor.client.HttpClient,
): TypedServices {
    val reader: suspend () -> TypedPostReader = { mapped { UniffiTypedPostReader(core()) } }
    val enabled = settings.settings.map { it?.typedPosts == true }.distinctUntilChanged()
    val index =
        TypedPostIndex(
            reader = reader,
            store = FileTypedIndexStore(File(context.noBackupFilesDir, "typed-posts.json")),
            account = account,
            enabled = enabled,
            scope = main,
            io = Dispatchers.IO,
            now = System::currentTimeMillis,
            deleted = deleted,
        )
    index.start()
    val nexus =
        HttpTypedNexus(client) {
            settings.settings.value
                ?.servers
                ?.get(Service.ExperimentalNexus)
                ?.map { it.url }
                .orEmpty()
        }
    val place = PlaceTypedPosts(nexus, reader, enabled = { settings.settings.value?.typedPosts == true }, scope = main)
    return TypedServices(index, place)
}
