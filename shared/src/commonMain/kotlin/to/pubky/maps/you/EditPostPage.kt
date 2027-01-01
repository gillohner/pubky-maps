package to.pubky.maps.you

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.floatingLabelClearance
import to.pubky.maps.write.ALT_MAX
import to.pubky.maps.write.AddPhotosButton
import to.pubky.maps.write.ComposerPhoto
import to.pubky.maps.write.EditPostAttachment
import to.pubky.maps.write.POST_COUNT_FROM
import to.pubky.maps.write.POST_MAX
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoResult
import to.pubky.maps.write.PostAltField
import to.pubky.maps.write.PublicPostIcon
import to.pubky.maps.write.ThumbnailAltBadge
import to.pubky.maps.write.ThumbnailRemoveBadge
import to.pubky.maps.write.altLength
import to.pubky.maps.write.countText
import to.pubky.maps.write.frozenTrim
import to.pubky.maps.write.isStayOnPoint
import to.pubky.maps.write.photoAlt
import to.pubky.maps.write.postLength

private val EditThumbnailSize = 96.dp

/** Submission payload returned when saving edits in [EditPostPage]. */
data class EditPostSubmission(
    val item: YouPostItem,
    val text: String,
    val keptAttachments: List<EditPostAttachment>?,
    val addedPhotos: List<ComposerPhoto>,
    val baseAttachments: List<String>? = if (keptAttachments != null) item.photoAttachments else null,
)

internal data class KeptPhotoItem(
    val id: Int,
    val attachment: EditPostAttachment,
)

internal val KeptAttachmentsSaver: Saver<List<KeptPhotoItem>, Any> =
    listSaver<List<KeptPhotoItem>, Any?>(
        save = { list -> list.flatMap { listOf(it.id.toString(), it.attachment.fileUri, it.attachment.alt) } },
        restore = { raw ->
            if (raw.size % 3 != 0) return@listSaver null
            val seenIds = HashSet<Int>(raw.size / 3)
            buildList(raw.size / 3) {
                var i = 0
                while (i < raw.size) {
                    val id = (raw[i++] as? String)?.toIntOrNull() ?: return@listSaver null
                    if (!seenIds.add(id)) return@listSaver null
                    val fileUri = (raw[i++] as? String)?.takeIf { it.isNotBlank() } ?: return@listSaver null
                    val alt =
                        when (val rawAlt = raw[i++]) {
                            null -> null
                            is String -> rawAlt
                            else -> return@listSaver null
                        }
                    add(
                        KeptPhotoItem(
                            id = id,
                            attachment =
                                EditPostAttachment(
                                    fileUri = fileUri,
                                    alt = alt,
                                ),
                        ),
                    )
                }
            }
        },
    )

/**
 * Full page for editing one of the user's own public `note` or `image` place posts, writing a new
 * version on the homeserver. Supports text/caption editing, editing/removing/adding photos and
 * their alt text, and asks before discarding unsaved edits.
 */
@Composable
fun EditPostPage(
    item: YouPostItem,
    nexusServers: List<String>,
    onSave: (EditPostSubmission) -> Unit,
    onClose: () -> Unit,
    photos: PhotoInput? = null,
    maxPhotoAttachments: Int? = null,
    saving: Boolean = false,
    snackbars: SnackbarHostState? = null,
    photoLocationsPublic: Boolean = false,
) {
    val postKey = item.uri ?: "${item.place}:${item.at}"
    // A stay on a point of its own may be rounded to about 100 m; its photo must not say the spot to the metre.
    val keepPhotoLocations = photoLocationsPublic && !isStayOnPoint(item.place, item.rawPost?.text ?: item.text)
    val originalText = rememberSaveable(postKey) { frozenTrim(item.editableText) }
    val originalItems =
        rememberSaveable(postKey, stateSaver = KeptAttachmentsSaver) {
            mutableStateOf(
                item.photoAttachments.mapIndexed { index, uri ->
                    KeptPhotoItem(
                        index,
                        EditPostAttachment(fileUri = uri, alt = item.attachmentAlts.getOrNull(index)),
                    )
                },
            )
        }.value
    val originalAttachments = remember(originalItems) { originalItems.map { it.attachment } }
    val localFileByUri =
        remember(postKey, item.localFiles, item.photoAttachments, item.photoFiles) {
            item.localFiles.ifEmpty {
                if (item.photoAttachments.size == item.photoFiles.size) {
                    item.photoAttachments.zip(item.photoFiles).toMap()
                } else {
                    emptyMap()
                }
            }
        }

    var text by rememberSaveable(postKey) { mutableStateOf(item.editableText) }
    var keptItems by rememberSaveable(postKey, stateSaver = KeptAttachmentsSaver) {
        mutableStateOf(originalItems)
    }
    val keptAttachments = keptItems.map { it.attachment }
    var addedPhotos by remember(postKey) { mutableStateOf<List<ComposerPhoto>>(emptyList()) }
    var nextPhotoId by rememberSaveable(postKey) { mutableIntStateOf(1) }
    var preparing by remember { mutableStateOf(false) }
    var photoError by rememberSaveable(postKey) { mutableStateOf<String?>(null) }
    var editingAltKey by rememberSaveable(postKey) { mutableStateOf<String?>(null) }
    var confirmDiscard by rememberSaveable(postKey) { mutableStateOf(false) }

    val launchers =
        photos?.rememberLaunchers { result ->
            when (result) {
                PhotoResult.Preparing -> {
                    preparing = true
                    photoError = null
                }

                is PhotoResult.Ready -> {
                    val room =
                        maxPhotoAttachments?.let { (it - keptAttachments.size - addedPhotos.size).coerceAtLeast(0) }
                            ?: result.photos.size
                    val accepted = result.photos.take(room)
                    val dropped = result.photos.size - accepted.size
                    var id = nextPhotoId
                    addedPhotos = addedPhotos + accepted.map { photo -> ComposerPhoto(id = id++, photo = photo) }
                    nextPhotoId = id
                    preparing = false
                    photoError =
                        if (dropped > 0 && maxPhotoAttachments != null) {
                            "Up to $maxPhotoAttachments photos per post ($dropped skipped)."
                        } else {
                            null
                        }
                }

                is PhotoResult.Failed -> {
                    preparing = false
                    photoError = result.reason
                }

                PhotoResult.Cancelled -> {
                    preparing = false
                }
            }
        }

    val busy = preparing || saving
    val totalPhotos = keptAttachments.size + addedPhotos.size
    val textLen = postLength(text)
    val textValid = if (item.photo) textLen <= POST_MAX else textLen in 1..POST_MAX
    val photosValid = !item.photo || (totalPhotos >= 1 && (maxPhotoAttachments == null || totalPhotos <= maxPhotoAttachments))
    val altsValid =
        keptAttachments.all { altLength(it.alt.orEmpty()) <= ALT_MAX } &&
            addedPhotos.all { altLength(it.alt) <= ALT_MAX }
    val hasChanges =
        frozenTrim(text) != originalText ||
            addedPhotos.isNotEmpty() ||
            keptAttachments.map { it.fileUri } != originalAttachments.map { it.fileUri } ||
            keptAttachments.map { photoAlt(it.alt) } != originalAttachments.map { photoAlt(it.alt) }
    val canSave = !busy && textValid && photosValid && altsValid && hasChanges

    fun handleBack() {
        when {
            saving -> return
            editingAltKey != null -> editingAltKey = null
            hasChanges -> confirmDiscard = true
            else -> onClose()
        }
    }

    SystemBack { handleBack() }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard changes?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Your edits to this post have not been saved.")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDiscard = false
                        onClose()
                    },
                ) {
                    Text("Discard")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") }
            },
        )
    }

    val altFocus = remember { FocusRequester() }
    val altBringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(editingAltKey) {
        if (editingAltKey != null) {
            altBringIntoView.bringIntoView()
            altFocus.requestFocus()
        }
    }

    Scaffold(
        snackbarHost = { snackbars?.let { SnackbarHost(it) } },
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle("Edit post", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = ::handleBack, enabled = !saving) {
                        Icon(AppIcons.Close, contentDescription = "Close")
                    }
                },
                actions = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = Space.xs),
                    ) {
                        PublicPostIcon()
                        Spacer(Modifier.width(Space.sm))
                        Button(
                            onClick = {
                                if (canSave) {
                                    onSave(
                                        EditPostSubmission(
                                            item = item,
                                            text = frozenTrim(text),
                                            keptAttachments = if (item.photo) keptAttachments else null,
                                            addedPhotos = if (item.photo) addedPhotos else emptyList(),
                                            baseAttachments = if (item.photo) originalAttachments.map { it.fileUri } else null,
                                        ),
                                    )
                                }
                            },
                            enabled = canSave,
                        ) {
                            Text("Save")
                        }
                    }
                },
            )
        },
    ) { barsPadding ->
        PageColumnBox(barsPadding) { columnPadding ->
            val layoutDirection = LocalLayoutDirection.current
            Column(
                modifier =
                    Modifier
                        .widthIn(max = PageWidth)
                        .fillMaxWidth()
                        .padding(top = columnPadding.calculateTopPadding()),
            ) {
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                Column(
                    verticalArrangement = Arrangement.spacedBy(Space.md),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(
                                start = columnPadding.calculateStartPadding(layoutDirection),
                                end = columnPadding.calculateEndPadding(layoutDirection),
                                bottom = columnPadding.calculateBottomPadding(),
                            ).padding(horizontal = Space.lg, vertical = Space.md)
                            .imePadding(),
                ) {
                    Text(
                        item.placeName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val bodyLabel = if (item.photo) "Caption (optional)" else "Post"
                    val showTextCount = textLen >= POST_MAX - POST_COUNT_FROM
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        enabled = !busy,
                        label = { Text(bodyLabel) },
                        placeholder = { Text(if (item.photo) "Add a caption" else "Share your experience") },
                        supportingText = if (showTextCount) ({ Text(countText(textLen, POST_MAX)) }) else null,
                        isError = textLen > POST_MAX,
                        minLines = 3,
                        maxLines = 8,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().floatingLabelClearance(bodyLabel),
                    )
                    if (item.photo) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                            itemsIndexed(keptItems, key = { _, entry -> "kept:${entry.id}" }) { index, entry ->
                                val att = entry.attachment
                                val altKey = "kept:${entry.id}"
                                val localPath = localFileByUri[att.fileUri]
                                Box(
                                    Modifier
                                        .size(EditThumbnailSize)
                                        .clip(MaterialTheme.shapes.medium)
                                        .background(MapSurfaces.skeleton),
                                ) {
                                    PostPhotoTile(
                                        localUrl = localPath?.let { "file://$it" },
                                        attachment = if (localPath == null) att.fileUri else null,
                                        nexusServers = nexusServers,
                                        size = EditThumbnailSize,
                                        onOpenLink = null,
                                        contentDescription = att.alt?.ifBlank { null } ?: "Photo ${index + 1}",
                                    )
                                    if (totalPhotos > 1) {
                                        ThumbnailRemoveBadge(
                                            index = index,
                                            enabled = !busy,
                                            onRemove = {
                                                if (editingAltKey == altKey) editingAltKey = null
                                                keptItems = keptItems.filterNot { it.id == entry.id }
                                                photoError = null
                                            },
                                            modifier = Modifier.align(Alignment.TopEnd),
                                        )
                                    }
                                    ThumbnailAltBadge(
                                        index = index,
                                        alt = att.alt.orEmpty(),
                                        enabled = !busy,
                                        altEditing = editingAltKey == altKey,
                                        onToggleAlt = { editingAltKey = if (editingAltKey == altKey) null else altKey },
                                        modifier = Modifier.align(Alignment.BottomStart),
                                    )
                                }
                            }
                            itemsIndexed(addedPhotos, key = { _, added -> "added:${added.id}" }) { offset, added ->
                                val displayIndex = keptAttachments.size + offset
                                val altKey = "added:${added.id}"
                                Box(
                                    Modifier
                                        .size(EditThumbnailSize)
                                        .clip(MaterialTheme.shapes.medium)
                                        .background(MapSurfaces.skeleton),
                                ) {
                                    AsyncImage(
                                        model = added.photo.bytes,
                                        contentDescription = added.alt.ifBlank { "Photo ${displayIndex + 1}" },
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    if (totalPhotos > 1) {
                                        ThumbnailRemoveBadge(
                                            index = displayIndex,
                                            enabled = !busy,
                                            onRemove = {
                                                if (editingAltKey == altKey) editingAltKey = null
                                                addedPhotos = addedPhotos.filterNot { it.id == added.id }
                                                photoError = null
                                            },
                                            modifier = Modifier.align(Alignment.TopEnd),
                                        )
                                    }
                                    ThumbnailAltBadge(
                                        index = displayIndex,
                                        alt = added.alt,
                                        enabled = !busy,
                                        altEditing = editingAltKey == altKey,
                                        onToggleAlt = { editingAltKey = if (editingAltKey == altKey) null else altKey },
                                        modifier = Modifier.align(Alignment.BottomStart),
                                    )
                                }
                            }
                            if (preparing) {
                                item(key = "preparing") {
                                    Box(
                                        Modifier
                                            .size(EditThumbnailSize)
                                            .clip(MaterialTheme.shapes.medium)
                                            .background(MapSurfaces.skeleton),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator()
                                    }
                                }
                            }
                        }

                        val activeKeptIndex =
                            editingAltKey
                                ?.removePrefix("kept:")
                                ?.takeIf { editingAltKey?.startsWith("kept:") == true }
                                ?.toIntOrNull()
                                ?.let { targetId -> keptItems.indexOfFirst { it.id == targetId }.takeIf { it >= 0 } }
                                ?: keptItems.indexOfFirst { altLength(it.attachment.alt.orEmpty()) > ALT_MAX }.takeIf { it >= 0 }
                        val activeAddedIndex =
                            if (activeKeptIndex == null) {
                                val id =
                                    editingAltKey
                                        ?.removePrefix("added:")
                                        ?.takeIf { editingAltKey?.startsWith("added:") == true }
                                        ?.toIntOrNull()
                                id?.let { targetId -> addedPhotos.indexOfFirst { it.id == targetId }.takeIf { it >= 0 } }
                                    ?: addedPhotos.indexOfFirst { altLength(it.alt) > ALT_MAX }.takeIf { it >= 0 }
                            } else {
                                null
                            }
                        if (activeKeptIndex != null) {
                            val entry = keptItems[activeKeptIndex]
                            val att = entry.attachment
                            PostAltField(
                                photoNumber = activeKeptIndex + 1,
                                alt = att.alt.orEmpty(),
                                enabled = !busy,
                                onAltChange = { updatedAlt ->
                                    keptItems =
                                        keptItems.map { existing ->
                                            if (existing.id == entry.id) {
                                                existing.copy(attachment = existing.attachment.copy(alt = updatedAlt))
                                            } else {
                                                existing
                                            }
                                        }
                                },
                                onDone = { editingAltKey = null },
                                modifier = Modifier.focusRequester(altFocus).bringIntoViewRequester(altBringIntoView),
                            )
                        } else if (activeAddedIndex != null) {
                            val added = addedPhotos[activeAddedIndex]
                            PostAltField(
                                photoNumber = keptAttachments.size + activeAddedIndex + 1,
                                alt = added.alt,
                                enabled = !busy,
                                onAltChange = { updatedAlt ->
                                    addedPhotos =
                                        addedPhotos.map { existing ->
                                            if (existing.id == added.id) existing.copy(alt = updatedAlt) else existing
                                        }
                                },
                                onDone = { editingAltKey = null },
                                modifier = Modifier.focusRequester(altFocus).bringIntoViewRequester(altBringIntoView),
                            )
                        }

                        if (totalPhotos == 1) {
                            Text(
                                "A photo post needs at least one photo.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        photoError?.let { error ->
                            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (launchers != null) {
                            val atLimit = maxPhotoAttachments != null && totalPhotos >= maxPhotoAttachments
                            AddPhotosButton(
                                enabled = !busy && !atLimit,
                                onChoose = {
                                    val remaining = maxPhotoAttachments?.let { (it - totalPhotos).coerceAtLeast(0) }
                                    launchers.choose(keepPhotoLocations, remaining)
                                },
                                onTake = launchers.take?.let { take -> { take(keepPhotoLocations) } },
                            )
                            if (atLimit) {
                                Text(
                                    "Up to $maxPhotoAttachments photos per post.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
