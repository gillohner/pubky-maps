package to.pubky.maps.place

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import to.pubky.maps.ui.LinkLabelText
import to.pubky.maps.ui.Space

/**
 * Street-level photos that show the place, nearest first, as Google Maps shows Street View beside a
 * place's photos: each with who took it and when (its licence asks for the author), a tap opens it in
 * the app's photo viewer ([onOpenPhoto]). Under them, the licences of the photos shown, each opening
 * its text. A photo whose thumbnail fails is left out; with none left, so is the section.
 */
@Composable
internal fun StreetPhotosSection(
    photos: List<StreetPhoto>,
    onOpenPhoto: (StreetPhoto) -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val failed = remember(photos) { mutableStateListOf<String>() }
    val shown = photos.filterNot { it.id in failed }
    if (shown.isEmpty()) return
    Column {
        SectionTitle("Street-level photos")
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            items(shown, key = { it.id }) { photo ->
                StreetPhotoTile(photo, onOpen = { onOpenPhoto(photo) }, onFailed = { failed += photo.id })
            }
        }
        val licences =
            shown
                .mapNotNull { photo -> licenceLabel(photo.licence)?.let { it to photo.licenceUrl } }
                .groupBy({ it.first }, { it.second })
                .map { (name, urls) -> name to urls.firstNotNullOfOrNull { it } }
        Column(Modifier.padding(horizontal = Space.lg, vertical = Space.xs)) {
            if (licences.isEmpty()) LicenceLine("Photos: Panoramax", null, onOpenLink)
            licences.forEach { (name, url) -> LicenceLine("Photos: Panoramax, $name", url, onOpenLink) }
        }
    }
}

/** A credit line; with a [link] it is a touch target of its own (48 dp high) that opens the licence. */
@Composable
internal fun LicenceLine(
    text: String,
    link: String?,
    onOpenLink: (String) -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (link != null) 48.dp else 40.dp)
            .then(link?.let { Modifier.clickable(onClickLabel = "Open the licence") { onOpenLink(it) } } ?: Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        // A timetable's credit may be a host name ("opentransportdata.swiss"): it breaks after its dot.
        LinkLabelText(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One photo: the thumbnail, then its author (up to four lines; TalkBack reads it whole) and month; one TalkBack stop. */
@Composable
private fun StreetPhotoTile(
    photo: StreetPhoto,
    onOpen: () -> Unit,
    onFailed: () -> Unit,
) {
    val description = streetPhotoDescription(photo)
    Column(
        Modifier
            .width(TILE_WIDTH)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick(label = "Open the photo") {
                    onOpen()
                    true
                }
            },
        horizontalAlignment = Alignment.Start,
    ) {
        CompositionLocalProvider(
            LocalPublicPhotoRedirects provides true,
            LocalAllowedPhotoOrigin provides photo.sourceOrigin,
        ) {
            LocalRemoteImage.current(
                photo.thumbnailUrl,
                null,
                Modifier.size(TILE_WIDTH, TILE_HEIGHT).clip(MaterialTheme.shapes.small),
                true,
                ContentScale.Crop,
                onFailed,
            )
        }
        Spacer(Modifier.size(Space.xs))
        photo.author?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = AUTHOR_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
        photo.taken?.let { SmallText(it) }
    }
}

/** What TalkBack says of a street-level photo: who took it and when. */
internal fun streetPhotoDescription(photo: StreetPhoto): String =
    listOfNotNull(
        "Street-level photo",
        photo.author?.let { "by $it" },
        photo.taken?.let { "taken $it" },
    ).joinToString(" ")

/** 4:3, as most street-level cameras take them. */
private val TILE_WIDTH = 160.dp
private val TILE_HEIGHT = 120.dp
private const val AUTHOR_MAX_LINES = 4
