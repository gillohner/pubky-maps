package to.pubky.maps.account

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.ui.AppIcons

/** Maximum byte size accepted for a user profile picture fetched from a homeserver. */
internal const val MAX_AVATAR_BYTES = 2 * 1024 * 1024

/** Keeps the signed-in user's homeserver profile picture on the phone so it shows offline and at start. */
interface AvatarStore {
    /** Returns the kept local URI (`file://...`) for [publicKey], or null when none is stored. */
    fun uri(publicKey: String): String?

    /** Writes [bytes] for [publicKey] and returns its local URI, or null when storing fails. */
    fun write(
        publicKey: String,
        bytes: ByteArray,
    ): String?

    /** Deletes any stored profile picture. */
    fun clear()
}

/** No-op [AvatarStore] used when no disk folder is configured (e.g. unit tests). */
object NoAvatarStore : AvatarStore {
    override fun uri(publicKey: String): String? = null

    override fun write(
        publicKey: String,
        bytes: ByteArray,
    ): String? = null

    override fun clear() {}
}

/** Returns true when [bytes] begins with a supported JPEG, PNG or WebP header. */
internal fun isSupportedImageBytes(bytes: ByteArray): Boolean {
    if (bytes.size >= 3 &&
        bytes[0] == 0xFF.toByte() &&
        bytes[1] == 0xD8.toByte() &&
        bytes[2] == 0xFF.toByte()
    ) {
        return true
    }
    if (bytes.size >= 8 &&
        bytes[0] == 0x89.toByte() &&
        bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() &&
        bytes[3] == 0x47.toByte() &&
        bytes[4] == 0x0D.toByte() &&
        bytes[5] == 0x0A.toByte() &&
        bytes[6] == 0x1A.toByte() &&
        bytes[7] == 0x0A.toByte()
    ) {
        return true
    }
    if (bytes.size >= 12 &&
        bytes[0] == 0x52.toByte() &&
        bytes[1] == 0x49.toByte() &&
        bytes[2] == 0x46.toByte() &&
        bytes[3] == 0x46.toByte() &&
        bytes[8] == 0x57.toByte() &&
        bytes[9] == 0x45.toByte() &&
        bytes[10] == 0x42.toByte() &&
        bytes[11] == 0x50.toByte()
    ) {
        return true
    }
    return false
}

/**
 * The signed-in user's circular profile picture: [AccountUser.avatarUrl] when available and loaded,
 * falling back cleanly to the first letter of [AccountUser.name] or [AppIcons.AccountCircle].
 */
@Composable
fun ProfileAvatar(
    user: AccountUser,
    size: Dp = 48.dp,
    modifier: Modifier = Modifier,
) {
    val initial = user.name?.firstOrNull()?.uppercaseChar()
    val url = user.avatarUrl
    var failed by remember(url) { mutableStateOf(false) }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (initial != null) {
            Text(
                initial.toString(),
                style = if (size >= 40.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.clearAndSetSemantics {},
            )
        } else {
            Icon(
                AppIcons.AccountCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = if (size >= 40.dp) Modifier else Modifier.size(size * 0.75f),
            )
        }
        if (url != null && !failed) {
            // No placeholder: the initial or icon underneath stays visible until the image draws.
            LocalRemoteImage.current(url, null, Modifier.matchParentSize(), false, ContentScale.Crop) {
                failed = true
            }
        }
    }
}
