package to.pubky.maps.place

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.typed.ConditionLine
import to.pubky.maps.typed.FactLinkLine
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPlaceUi
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.typed.TypedSummary
import to.pubky.maps.typed.toDraftSummary
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.conditionAboutTitle
import to.pubky.maps.write.factLinkTitle
import to.pubky.maps.write.factLinkUrl
import to.pubky.maps.write.formatFactTag
import to.pubky.maps.write.pendingText
import to.pubky.maps.write.title
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * A place page's typed posts (experimental, only while Settings > Experimental's switch is on): the
 * title with **Add** ([writes]' `onTypedPost`), what the typed posts about the place say grouped by
 * kind ([typed]), and the user's own: those waiting to be sent, and those sent, each with Delete.
 */
@Composable
internal fun TypedPostsSection(
    writes: PlaceWriteActions?,
    typed: TypedPlaceUi?,
    context: PlacePageContext,
    people: Map<String, PlacePerson> = emptyMap(),
    onOpenLink: (String) -> Unit = {},
) {
    val onAdd = writes?.onTypedPost
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    SectionTitle(
        "Typed posts",
        action = onAdd?.let { add -> { SectionAction(AppIcons.Add, "Add", add) } },
        actionInset = SectionActionInset,
    )
    val summary = typed?.summary ?: TypedSummary()
    val viewer = typed?.viewer ?: writes?.viewer
    val waiting =
        writes
            ?.own
            ?.typedPosts
            .orEmpty()
            .filter { it.uri == null }
    val mine = typed?.mine.orEmpty()
    when {
        !summary.isEmpty -> SummaryBlocks(summary, context, people, viewer, onOpenLink)
        typed?.loading == true -> Line("Reading typed posts…")
        waiting.isEmpty() && mine.isEmpty() -> Line(EMPTY)
    }
    if (typed?.unreachable == true) {
        Line(
            if (writes?.viewer != null) {
                "No Experimental Nexus server answered: these are the typed posts of you and the people you follow."
            } else {
                "No Experimental Nexus server answered."
            },
        )
    }
    if (waiting.isNotEmpty() || mine.isNotEmpty()) {
        Group("Yours")
        waiting.forEach { post -> WaitingRow(post, writes?.waiting == true, writes?.busy == true) }
        val hasUndeletableMapsPost =
            typed?.canDelete != true && mine.any { it.content !is TypedContent.Rating }
        mine.forEach { post ->
            val canDeleteThis = typed?.canDelete == true || post.content is TypedContent.Rating
            SentRow(post, context, onDelete = if (canDeleteThis) ({ deleting = post.uri }) else null)
        }
        if (hasUndeletableMapsPost) {
            Line("Your sign-in does not allow typed posts: sign in again in Settings → Experimental to delete them.")
        }
    }
    deleting?.let { uri ->
        // A typed post is public: as Google Maps asks before a review goes, the delete is confirmed.
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this typed post?") },
            text = { Text("It is deleted from your homeserver. Apps and indexers that read it may still show it for a while.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    typed?.onDelete?.invoke(uri)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

private const val EMPTY =
    "Experimental: Bitcoin accepted, conditions, ratings, place facts and species found, as facts others can use."

@Composable
private fun SummaryBlocks(
    summary: TypedSummary,
    context: PlacePageContext,
    people: Map<String, PlacePerson>,
    viewer: String?,
    onOpenLink: (String) -> Unit,
) {
    if (summary.conditions.isNotEmpty()) {
        Group("Conditions")
        summary.conditions.forEach { ConditionRow(it, context) }
    }
    summary.paid?.let { paid ->
        Group("Paid with Bitcoin here")
        val status = if (paid.accepted) "Worked" else "Refused"
        val methods = paid.methods.joinToString(", ") { it.title }
        val times = if (paid.count == 1) "once" else "${paid.count} times"
        Fact("Last on ${dateOf(paid.at, context)} · $status · $methods", listOfNotNull(times, paid.note).joinToString(" · "))
    }
    summary.rating?.let { rating ->
        Group("Rating")
        val average = (rating.average * 10).roundToInt() / 10.0
        val count = if (rating.count == 1) "1 rating" else "${rating.count} ratings"
        Fact("★ $average", count)
    }
    summary.facts?.let { facts ->
        val linkFacts =
            facts.links.ifEmpty {
                facts.tags.entries.mapNotNull { (k, v) ->
                    if (factLinkTitle(k) == null) return@mapNotNull null
                    val url = factLinkUrl(k, v) ?: return@mapNotNull null
                    FactLinkLine(k, url, author = "")
                }
            }
        val nonLinkFormatted =
            facts.tags.entries
                .filter { (k, _) -> factLinkTitle(k) == null }
                .map { (k, v) -> formatFactTag(k, v) }
        if (linkFacts.isNotEmpty() || nonLinkFormatted.isNotEmpty() || facts.notes.isNotEmpty()) {
            Group("Facts")
            if (nonLinkFormatted.isNotEmpty()) Fact(nonLinkFormatted.joinToString(" · "), null)
            linkFacts.forEach { link ->
                val title = factLinkTitle(link.key) ?: return@forEach
                val authorLine =
                    link.author.takeIf { it.isNotEmpty() }?.let { author ->
                        val name = if (viewer != null && author == viewer) "you" else personName(author, people[author])
                        "Posted by $name"
                    }
                FactLinkRow(
                    title = title,
                    url = link.url,
                    authorLine = authorLine,
                    onClick = { onOpenLink(link.url) },
                )
            }
            facts.notes.forEach { Fact(it, null) }
        }
    }
    if (summary.found.isNotEmpty()) {
        Group("Found here")
        summary.found.forEach { found ->
            val name = found.vernacularName?.let { "$it (${found.scientificName})" } ?: found.scientificName
            val details =
                listOfNotNull(
                    found.count?.let { "$it seen" },
                    dateOf(found.at, context),
                    if (found.finds > 1) "${found.finds} finds" else null,
                    if (found.embed != null) "Wikidata" else null,
                ).joinToString(" · ")
            Fact(name, details)
        }
    }
}

/** A condition: current ones say until when, past ones say so (an expired condition is never shown as current). */
@Composable
private fun ConditionRow(
    line: ConditionLine,
    context: PlacePageContext,
) {
    val state = if (line.state == ConditionIs.Ok) "OK" else line.state.title.lowercase()
    val time =
        if (line.current) {
            "Now · ${ageText(context.nowMillis, line.at, localDate(line.at, context))} · until ${dateOf(line.expiresAt, context)}"
        } else {
            "Past · ${ageText(context.nowMillis, line.at, localDate(line.at, context))}"
        }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(
            "${conditionAboutTitle(line.about)}: $state",
            style = MaterialTheme.typography.bodyLarge,
            color = if (line.current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            listOfNotNull(time, line.note).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WaitingRow(
    post: OwnTypedPost,
    waiting: Boolean,
    busy: Boolean,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            "${post.kind.title} · ${pendingText(waiting, busy)}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(post.summary, style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SentRow(
    post: TypedPostView,
    context: PlacePageContext,
    /** Null while the sign-in cannot delete it: no Delete is shown then. */
    onDelete: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "${post.content.kind.title} · ${ageText(context.nowMillis, post.createdAt, localDate(post.createdAt, context))}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(post.content.toDraftSummary(), style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        onDelete?.let { IconButton(onClick = it) { Icon(AppIcons.Delete, contentDescription = "Delete typed post") } }
    }
}

@Composable
private fun Group(title: String) {
    SectionHeader(title, padding = GroupPadding)
}

/** A group of facts inside the typed posts' section: the list pages' title, closer to its facts. */
private val GroupPadding = PaddingValues(start = Space.lg, end = Space.lg, top = Space.md, bottom = Space.xs)

@Composable
private fun FactLinkRow(
    title: String,
    url: String,
    authorLine: String?,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .clickable(onClickLabel = "Open $title", role = Role.Button, onClick = onClick)
                .padding(horizontal = Space.lg, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Space.lg))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "$title: ${webUrlDisplayText(url)}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            if (authorLine != null) {
                Text(
                    authorLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Fact(
    text: String,
    detail: String?,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun Line(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

private fun localDate(
    millis: Long,
    context: PlacePageContext,
) = Instant.fromEpochMilliseconds(millis).toLocalDateTime(context.timeZone).date

private fun dateOf(
    millis: Long,
    context: PlacePageContext,
): String = dateText(localDate(millis, context))
