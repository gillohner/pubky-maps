package to.pubky.maps.place

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/** One place-specific quick action in [PlaceQuickLinksRow] (Book/Reserve, Menu, Call, Website, Instagram, Facebook). */
internal data class PlaceQuickLink(
    val label: String,
    val icon: ImageVector,
    val url: String,
    val clickLabel: String,
)

/** Builds the quick-action buttons available for [osm] in order: Book/Reserve, Menu, Call, Website, Instagram, Facebook. */
internal fun placeQuickLinks(osm: OsmDetails): List<PlaceQuickLink> =
    buildList {
        osm.bookingUrl?.let { url ->
            val label = if (osm.bookingIsReservation) "Reserve" else "Book"
            val clickLabel = if (osm.bookingIsReservation) "Reserve online" else "Book online"
            add(PlaceQuickLink(label = label, icon = AppIcons.Event, url = url, clickLabel = clickLabel))
        }
        osm.menuUrl?.let { url ->
            add(PlaceQuickLink(label = "Menu", icon = AppIcons.Restaurant, url = url, clickLabel = "Open the menu"))
        }
        osm.phone?.let(OsmDetails::telUri)?.let { tel ->
            add(PlaceQuickLink(label = "Call", icon = AppIcons.Phone, url = tel, clickLabel = "Call"))
        }
        osm.website?.let { url ->
            add(PlaceQuickLink(label = "Website", icon = AppIcons.Website, url = url, clickLabel = "Open the website"))
        }
        osm.instagramUrl?.let { url ->
            add(PlaceQuickLink(label = "Instagram", icon = AppIcons.Camera, url = url, clickLabel = "Open Instagram"))
        }
        osm.facebookUrl?.let { url ->
            add(PlaceQuickLink(label = "Facebook", icon = AppIcons.OpenInNew, url = url, clickLabel = "Open Facebook"))
        }
    }

/**
 * Horizontally scrollable row of quick buttons for what people do with a place (Book or Reserve,
 * Menu, Call, Website, Instagram, Facebook), shown only for the links the place has.
 */
@Composable
internal fun PlaceQuickLinksRow(
    osm: OsmDetails?,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val links = osm?.let(::placeQuickLinks).orEmpty()
    if (links.isEmpty()) return
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .horizontalScroll(key(links) { rememberScrollState() })
                .padding(horizontal = Space.lg)
                .padding(bottom = Space.sm),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        links.forEach { link ->
            OutlinedButton(
                onClick = { onOpenLink(link.url) },
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                modifier =
                    Modifier
                        .heightIn(min = TouchTarget)
                        .semantics { onClick(label = link.clickLabel, action = null) },
            ) {
                LabelIcon(link.icon)
                Spacer(Modifier.width(Space.sm))
                Text(link.label, maxLines = 1, softWrap = false)
            }
        }
    }
}
