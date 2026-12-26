package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.ui.isAppDark

/**
 * The colour standing in for the map in screenshots, the land of the default styles: light near
 * OpenFreeMap Liberty's #F8F4F0, dark OpenFreeMap Dark's rgb(12,12,12). So the shots show how the
 * controls and notices stand out from the map users see (a grey dark placeholder hid near-black ones).
 */
internal fun placeholderMapColor(dark: Boolean): Color = if (dark) Color(0xFF0C0C0C) else Color(0xFFF2EFE9)

/** The map with [placePage], [collection], [track], [search] or [layers] over a flat placeholder where MapLibre would draw. */
@Composable
internal fun PlaceholderMap(
    placePage: PlacePageSlot? = null,
    collection: PlacePageSlot? = null,
    track: PlacePageSlot? = null,
    search: MapSearch? = null,
    layers: MapLayersUi? = null,
) {
    val dark = isAppDark
    MapScreen(
        attribution =
            ServerDefaults.lists
                .mapStyles(darkTheme = false)
                .first()
                .attribution,
        mapUnavailable = false,
        onRetryMap = {},
        onMyLocation = {},
        onOpenYou = {},
        search = search,
        layers = layers,
        placePage = placePage,
        collection = collection,
        track = track,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(placeholderMapColor(dark)),
            contentAlignment = Alignment.Center,
        ) {
            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
        }
    }
}
