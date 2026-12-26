package to.pubky.maps.write

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.nexusImage
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.MapSurfaces

/** Maximum byte size accepted for a collection cover photo cached on the phone (matches core file cap). */
internal const val MAX_COLLECTION_COVER_BYTES = 4 * 1024 * 1024

internal val COLLECTION_COVER_MAX_HEIGHT = 220.dp
private val COLLECTION_THUMBNAIL_SIZE = 48.dp

/** Keeps phone-only collection covers and cached homeserver collection covers in the no-backup folder. */
interface CollectionCoverStore {
    /** Returns the cached local `file://...` URI for [coverUri], or null when not cached. */
    fun uri(coverUri: String): String?

    /** Stores [bytes] for a phone-only collection and returns its `file://...` URI, or null on failure. */
    fun writePhoneCover(bytes: ByteArray): String?

    /** Caches [bytes] for a homeserver [coverUri] and returns its `file://...` URI, or null on failure. */
    fun writeAccountCover(
        coverUri: String,
        bytes: ByteArray,
    ): String?

    /** Removes cached homeserver cover files whose source URI is not in [keepCoverUris]. */
    fun pruneAccountCovers(keepCoverUris: Set<String>)

    /** Removes phone-only cover files whose `file://...` URI is not in [keepFileUris]. */
    fun prunePhoneCovers(keepFileUris: Set<String>)

    /** Deletes every cached homeserver cover file (called on sign-out). */
    fun clearAccountCovers()
}

/** No-op [CollectionCoverStore] used when no disk store is wired (such as unit tests). */
object NoCollectionCoverStore : CollectionCoverStore {
    override fun uri(coverUri: String): String? = null

    override fun writePhoneCover(bytes: ByteArray): String? = null

    override fun writeAccountCover(
        coverUri: String,
        bytes: ByteArray,
    ): String? = null

    override fun pruneAccountCovers(keepCoverUris: Set<String>) {}

    override fun prunePhoneCovers(keepFileUris: Set<String>) {}

    override fun clearAccountCovers() {}
}

/** Text shared when the user shares a public collection's link. */
internal fun collectionShareText(list: OwnList): String = "${list.name}\n${list.uri}"

/**
 * Resolves the ordered image URLs to try for [coverImage]: local cached `file://` copy first (for
 * phone-only covers, private homeserver covers, and offline/Synonym-blocked public covers), direct
 * `file://` / `https://` URIs next, then Nexus static file URLs across [nexusServers] in order for
 * public `pubky://.../pub/social/v1/files/...` attachments.
 */
internal fun collectionCoverCandidates(
    coverImage: String?,
    coverFiles: Map<String, String>,
    nexusServers: List<String>,
): List<String> {
    val raw = coverImage?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    coverFiles[raw]?.let { return listOf(it) }
    if (raw.startsWith("file://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
        return listOf(raw)
    }
    if (raw.startsWith("pubky://", ignoreCase = true)) {
        return nexusServers.mapNotNull { server -> nexusImage(raw, server)?.url }.distinct()
    }
    return emptyList()
}

/** Draws an in-memory picked cover image; UI and screenshot tests may provide a stand-in. */
val LocalBytesImage =
    staticCompositionLocalOf<@Composable (ByteArray, String?, Modifier, ContentScale, () -> Unit) -> Unit> {
        { bytes, contentDescription, modifier, contentScale, onError ->
            val grey = ColorPainter(MapSurfaces.skeleton)
            AsyncImage(
                model = bytes,
                contentDescription = contentDescription,
                modifier = modifier,
                placeholder = grey,
                error = grey,
                onError = { onError() },
                contentScale = contentScale,
            )
        }
    }

/** Draws the first candidate cover URL that loads; invokes [onAllFailed] once every candidate fails. */
@Composable
internal fun CollectionCoverImage(
    candidates: List<String>,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    placeholder: Boolean = true,
    onAllFailed: () -> Unit = {},
) {
    var index by remember(candidates) { mutableIntStateOf(0) }
    val url = candidates.getOrNull(index) ?: return
    LocalRemoteImage.current(url, contentDescription, modifier, placeholder, ContentScale.Crop) {
        if (index + 1 < candidates.size) {
            index++
        } else {
            onAllFailed()
        }
    }
}

@Composable
internal fun Modifier.collectionCoverBannerFrame(): Modifier =
    fillMaxWidth()
        .layout { measurable, constraints ->
            val width = constraints.maxWidth
            val targetHeight = (width * 9 / 16).coerceIn(1, COLLECTION_COVER_MAX_HEIGHT.roundToPx())
            val placeable = measurable.measure(Constraints.fixed(width, targetHeight))
            layout(placeable.width, placeable.height) {
                placeable.place(0, 0)
            }
        }.clip(MaterialTheme.shapes.medium)

/** Wide 16:9 cover banner shown at the top of a collection's page; hides cleanly when unavailable. */
@Composable
internal fun CollectionCoverBanner(
    coverImage: String?,
    coverFiles: Map<String, String>,
    nexusServers: List<String>,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val candidates =
        remember(coverImage, coverFiles, nexusServers) {
            collectionCoverCandidates(coverImage, coverFiles, nexusServers)
        }
    if (candidates.isEmpty()) return
    var failed by remember(candidates) { mutableStateOf(false) }
    if (failed) return
    CollectionCoverImage(
        candidates = candidates,
        contentDescription = contentDescription,
        modifier = modifier.collectionCoverBannerFrame(),
        placeholder = true,
        onAllFailed = { failed = true },
    )
}

/** 48 dp square rounded thumbnail for collection rows, falling back to the list icon when unavailable. */
@Composable
internal fun CollectionCoverThumbnail(
    coverImage: String?,
    coverFiles: Map<String, String>,
    nexusServers: List<String>,
    modifier: Modifier = Modifier,
) {
    val candidates =
        remember(coverImage, coverFiles, nexusServers) {
            collectionCoverCandidates(coverImage, coverFiles, nexusServers)
        }
    var failed by remember(candidates) { mutableStateOf(false) }
    Box(
        modifier =
            modifier
                .size(COLLECTION_THUMBNAIL_SIZE)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            AppIcons.SavedList,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (candidates.isNotEmpty() && !failed) {
            CollectionCoverImage(
                candidates = candidates,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                placeholder = false,
                onAllFailed = { failed = true },
            )
        }
    }
}
