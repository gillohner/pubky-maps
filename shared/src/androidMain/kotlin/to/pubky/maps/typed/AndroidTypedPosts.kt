package to.pubky.maps.typed

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import to.pubky.maps.account.mapped
import to.pubky.maps.config.Service
import to.pubky.maps.core.ConditionState
import to.pubky.maps.core.CoreException
import to.pubky.maps.core.HazardType
import to.pubky.maps.core.PaymentMethod
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.TypedPlace
import to.pubky.maps.core.TypedPost
import to.pubky.maps.core.TypedPostContent
import to.pubky.maps.core.normalizePlaceUri
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.HazardKind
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
        embed = embed,
        point = geo?.let { GeoPoint(it.lat, it.lon) },
        content =
            when (val c = content) {
                is TypedPostContent.Payment -> {
                    TypedContent.Paid(
                        accepted = c.accepted,
                        methods = c.methods.map { it.toApp() },
                        note = c.note,
                        at = c.atMs,
                    )
                }

                is TypedPostContent.Condition -> {
                    TypedContent.Condition(c.about, c.state.toApp(), c.note, c.expiresAtMs)
                }

                is TypedPostContent.Hazard -> {
                    TypedContent.Hazard(
                        type = c.hazardType.toApp(),
                        heading = c.heading?.toInt(),
                        note = c.note,
                        expiresAt = c.expiresAtMs,
                    )
                }

                is TypedPostContent.Rating -> {
                    TypedContent.Rating(c.rating.toInt(), c.text)
                }

                is TypedPostContent.Facts -> {
                    TypedContent.Facts(c.tags, c.note)
                }

                is TypedPostContent.Found -> {
                    TypedContent.Found(
                        scientificName = c.scientificName,
                        vernacularName = c.vernacularName,
                        count = c.individualCount?.toInt(),
                        eventDate = c.eventDate,
                        embed = c.embed,
                        note = c.note,
                    )
                }
            },
    )
}

private fun PaymentMethod.toApp(): PaidHow =
    when (this) {
        PaymentMethod.LIGHTNING -> PaidHow.Lightning
        PaymentMethod.LIGHTNING_CONTACTLESS -> PaidHow.LightningContactless
        PaymentMethod.ONCHAIN -> PaidHow.Onchain
    }

private fun ConditionState.toApp(): ConditionIs =
    when (this) {
        ConditionState.OK -> ConditionIs.Ok
        ConditionState.CLOSED -> ConditionIs.Closed
        ConditionState.DIRTY -> ConditionIs.Dirty
        ConditionState.BROKEN -> ConditionIs.Broken
        ConditionState.DRY -> ConditionIs.Dry
        ConditionState.BLOCKED -> ConditionIs.Blocked
        ConditionState.MUDDY -> ConditionIs.Muddy
        ConditionState.ICY -> ConditionIs.Icy
        ConditionState.SNOW -> ConditionIs.Snow
    }

private fun HazardType.toApp(): HazardKind =
    when (this) {
        HazardType.ACCIDENT -> HazardKind.Accident
        HazardType.CLOSURE -> HazardKind.Closure
        HazardType.ROADWORKS -> HazardKind.Roadworks
        HazardType.OBSTACLE -> HazardKind.Obstacle
        HazardType.CONGESTION -> HazardKind.Congestion
        HazardType.ICE -> HazardKind.Ice
        HazardType.FLOODING -> HazardKind.Flooding
        HazardType.POOR_VISIBILITY -> HazardKind.PoorVisibility
        HazardType.POLICE -> HazardKind.Police
        HazardType.SPEED_CAMERA -> HazardKind.SpeedCamera
        HazardType.OTHER -> HazardKind.Other
    }

/**
 * The app index in [file] (`typed-posts.json` in the no-backup folder): written to a temporary file
 * first and moved over the old one, so a crash mid-write leaves the last index. Old-format posts
 * kept from an earlier schema are skipped per entry; a corrupt file counts as none.
 */
class FileTypedIndexStore(
    private val file: File,
) : TypedIndexStore {
    private val json = Json { ignoreUnknownKeys = true }

    override fun read(): StoredTypedIndex? =
        if (!file.exists()) {
            null
        } else {
            val raw = runCatching { file.readText() }.getOrNull() ?: return null
            val decoded =
                runCatching { json.decodeFromString(StoredTypedIndex.serializer(), raw) }
                    .getOrNull()
            if (decoded != null && decoded.posts.all(::isCurrentSchema)) {
                decoded
            } else {
                decodeTolerant(raw)
            }
        }

    private fun isCurrentSchema(post: TypedPostView): Boolean =
        post.content !is TypedContent.Condition ||
            to.pubky.maps.write
                .isValidConditionAbout(post.content.about)

    private fun decodeTolerant(raw: String): StoredTypedIndex? =
        runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val viewer = obj["viewer"]?.jsonPrimitive?.content ?: return null
            val readAt = obj["readAt"]?.jsonPrimitive?.longOrNull ?: return null
            val posts =
                obj["posts"]?.jsonArray?.mapNotNull { el ->
                    runCatching { json.decodeFromJsonElement(TypedPostView.serializer(), el) }
                        .getOrNull()
                        ?.takeIf(::isCurrentSchema)
                } ?: emptyList()
            StoredTypedIndex(viewer, readAt, posts)
        }.getOrNull()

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
    followed: to.pubky.maps.place.FollowedPlaceSource? = null,
    people: (suspend (List<String>, String?) -> to.pubky.maps.search.SourceAnswer<List<to.pubky.maps.place.PlacePerson>>)? = null,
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
    val place =
        PlaceTypedPosts(
            nexus = nexus,
            reader = reader,
            enabled = { settings.settings.value?.typedPosts == true },
            scope = main,
            followedConfirmations = followed?.let { source -> { viewer, postUris -> source.confirmationsOf(postUris, viewer) } },
            peopleLoader = people,
        )
    return TypedServices(index, place)
}
