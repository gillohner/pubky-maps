package to.pubky.maps.place

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.pendingText
import to.pubky.maps.write.title
import kotlin.time.Instant

/**
 * A place page's typed posts (experimental, only while Settings > Experimental's switch is on): the
 * title with **Add**, and the typed posts the user wrote about the place on this phone, newest first,
 * each with its kind and when (or that it waits to be sent).
 */
@Composable
internal fun TypedPostsSection(
    own: List<OwnTypedPost>,
    waiting: Boolean,
    busy: Boolean,
    context: PlacePageContext,
    onAdd: () -> Unit,
) {
    SectionTitle(
        "Typed posts",
        action = { SectionAction(AppIcons.Add, "Add", onAdd) },
        actionInset = SectionActionInset,
    )
    if (own.isEmpty()) {
        Text(
            "Experimental: Bitcoin accepted, conditions, ratings, access and species found, as facts others can use.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    own.forEach { post ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val time =
                if (post.uri == null) {
                    pendingText(waiting, busy)
                } else {
                    val then = Instant.fromEpochMilliseconds(post.at).toLocalDateTime(context.timeZone)
                    ageText(context.nowMillis, post.at, then.date)
                }
            Text(
                "You · ${post.kind.title} · $time",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(post.summary, style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}
