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
import to.pubky.maps.ui.KeepFocusClearOfEdgeFade
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.scrollEdgeFade

/** One place-specific quick action in [PlaceQuickLinksRow] (Book/Reserve, Menu, Call, Website, Instagram, Facebook). */
internal data class PlaceQuickLink(
    val label: String,
    val icon: ImageVector,
    val url: String,
    val clickLabel: String,
)

/**
 * Builds the quick-action buttons available for [osm] and fallback [typedFacts] (from the
 * viewer's own `facts` posts only, never other people's posts) in order: Book/Reserve, Menu, Call,
 * Website, Instagram, Facebook.
 */
internal fun placeQuickLinks(
    osm: OsmDetails?,
    typedFacts: Map<String, String>? = null,
): List<PlaceQuickLink> {
    fun factUrl(
        vararg keys: String,
        parser: (String) -> String?,
    ): String? {
        val facts = typedFacts ?: return null
        for (key in keys) {
            val raw = facts[key] ?: continue
            val parsed = parser(raw)
            if (parsed != null) return parsed
        }
        return null
    }

    val factBooking = factUrl("website:booking", parser = OsmDetails::webLink)
    val factReservation = if (factBooking == null) factUrl("reservation:website", parser = OsmDetails::webLink) else null
    val bookingUrl = osm?.bookingUrl ?: factBooking ?: factReservation
    val bookingIsReservation =
        when {
            osm?.bookingUrl != null -> osm.bookingIsReservation
            factBooking != null -> false
            else -> factReservation != null
        }
    val menuUrl = osm?.menuUrl ?: factUrl("website:menu", parser = OsmDetails::webLink)
    val callUri = osm?.phone?.let(OsmDetails::telUri)
    val websiteUrl = osm?.website ?: factUrl("website", "contact:website", parser = OsmDetails::webLink)
    val instagramUrl = osm?.instagramUrl ?: factUrl("contact:instagram", "instagram", parser = OsmDetails::instagramLink)
    val facebookUrl = osm?.facebookUrl ?: factUrl("contact:facebook", "facebook", parser = OsmDetails::facebookLink)

    return buildList {
        bookingUrl?.let { url ->
            val label = if (bookingIsReservation) "Reserve" else "Book"
            val clickLabel = if (bookingIsReservation) "Reserve online" else "Book online"
            add(PlaceQuickLink(label = label, icon = AppIcons.Event, url = url, clickLabel = clickLabel))
        }
        menuUrl?.let { url ->
            add(PlaceQuickLink(label = "Menu", icon = AppIcons.Restaurant, url = url, clickLabel = "Open the menu"))
        }
        callUri?.let { tel ->
            add(PlaceQuickLink(label = "Call", icon = AppIcons.Phone, url = tel, clickLabel = "Call"))
        }
        websiteUrl?.let { url ->
            add(PlaceQuickLink(label = "Website", icon = AppIcons.Website, url = url, clickLabel = "Open the website"))
        }
        instagramUrl?.let { url ->
            add(PlaceQuickLink(label = "Instagram", icon = AppIcons.Camera, url = url, clickLabel = "Open Instagram"))
        }
        facebookUrl?.let { url ->
            add(PlaceQuickLink(label = "Facebook", icon = AppIcons.OpenInNew, url = url, clickLabel = "Open Facebook"))
        }
    }
}

/**
 * Horizontally scrollable row of quick buttons for what people do with a place (Book or Reserve,
 * Menu, Call, Website, Instagram, Facebook), shown only for the links the place has.
 */
@Composable
internal fun PlaceQuickLinksRow(
    osm: OsmDetails?,
    typedFacts: Map<String, String>? = null,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val links = placeQuickLinks(osm, typedFacts)
    if (links.isEmpty()) return
    val scroll = key(links) { rememberScrollState() }
    KeepFocusClearOfEdgeFade {
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .scrollEdgeFade(scroll)
                    .horizontalScroll(scroll)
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
}
