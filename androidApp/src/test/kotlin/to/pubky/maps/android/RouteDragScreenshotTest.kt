package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.RouteDragActive
import to.pubky.maps.map.RouteDragFingerDot
import to.pubky.maps.map.RouteThroughRemovePill
import to.pubky.maps.map.routeCredits
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.title
import to.pubky.maps.routing.RoutePanel
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.isAppDark

/**
 * Screenshots of dragging a route point on a phone (412x915 dp, plus 200 % font) and a tablet
 * (1280x800 dp), light and dark: route line, small shaped `through` dot, dragged finger dot, and
 * floating `"Remove"` pill.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class RouteDragScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    @Composable
    private fun RouteDragScene() {
        val routeUi = remember { RouteFixtures.ui() }
        val page = RouteFixtures.page
        val actions = remember(routeUi) { RouteFixtures.placeActions(routeUi) }
        val credits =
            ServerDefaults.lists
                .mapStyles(darkTheme = isAppDark)
                .first()
                .attribution
        var safeBounds by remember { mutableStateOf<DpRect?>(null) }

        MapScreen(
            attribution = credits,
            mapUnavailable = false,
            onRetryMap = {},
            onMyLocation = {},
            onOpenYou = {},
            onUncoveredMap = { safeBounds = it },
            search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
            layers = MapLayersUi(MapLayerChoice.atStart()),
            mapData = MapDataUi(credits, routing = routeCredits(ServerDefaults.lists, RouteFixtures.found.server)),
            placePage =
                PlacePageSlot(
                    full = false,
                    sheet = { frame ->
                        PlaceSheet(
                            page,
                            RouteFixtures.context,
                            actions,
                            SheetStop.Lowest,
                            {},
                            frame,
                            sheetModifier = Modifier.testTag("sheet"),
                        )
                    },
                    panel = { modifier -> PlacePanel(page, RouteFixtures.context, actions, modifier) },
                    bar = { modifier -> RoutePanel(routeUi, page.title, modifier) },
                ),
        ) {
            Box(Modifier.fillMaxSize()) {
                PlaceholderMapBox(showLabel = false)
                val dotAnchorDp =
                    safeBounds?.let { b ->
                        DpOffset(b.left + (b.right - b.left) * 0.45f, b.top + (b.bottom - b.top) * 0.56f)
                    } ?: DpOffset(200.dp, 420.dp)
                val dragOffsetDp =
                    safeBounds?.let { b ->
                        DpOffset(b.left + (b.right - b.left) * 0.68f, b.top + (b.bottom - b.top) * 0.42f)
                    } ?: DpOffset(280.dp, 360.dp)
                val fingerPx = with(LocalDensity.current) { Offset(dragOffsetDp.x.toPx(), dragOffsetDp.y.toPx()) }

                Canvas(Modifier.fillMaxSize()) {
                    val startPx = Offset(dotAnchorDp.x.toPx() - 75.dp.toPx(), dotAnchorDp.y.toPx() - 60.dp.toPx())
                    val dotPx = Offset(dotAnchorDp.x.toPx(), dotAnchorDp.y.toPx())
                    val endPx = Offset(dotAnchorDp.x.toPx() + 80.dp.toPx(), dotAnchorDp.y.toPx() + 75.dp.toPx())

                    val path =
                        Path().apply {
                            moveTo(startPx.x, startPx.y)
                            lineTo(dotPx.x, dotPx.y)
                            lineTo(endPx.x, endPx.y)
                        }
                    drawPath(
                        path = path,
                        color = MapColors.RouteCasing,
                        style = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    drawPath(
                        path = path,
                        color = MapColors.Route,
                        style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    drawCircle(color = Color.White, radius = 5.5.dp.toPx(), center = dotPx)
                    drawCircle(
                        color = MapColors.RouteCasing,
                        radius = 5.5.dp.toPx(),
                        center = dotPx,
                        style = Stroke(width = 2.5.dp.toPx()),
                    )
                }
                RouteDragFingerDot(RouteDragActive(screenOffset = fingerPx, editingIndex = null))
                RouteThroughRemovePill(
                    anchorDp = dotAnchorDp,
                    safeBounds = safeBounds,
                    onRemove = {},
                )
            }
        }
    }

    @Test
    fun dragOverlayPhoneLight() = capture("route-drag", Device.Phone, dark = false) { RouteDragScene() }

    @Test
    fun dragOverlayPhoneDark() = capture("route-drag", Device.Phone, dark = true) { RouteDragScene() }

    @Test
    fun dragOverlayLargeFontPhoneLight() = capture("route-drag", Device.Phone, dark = false, largeFont = true) { RouteDragScene() }

    @Test
    fun dragOverlayTabletLight() = capture("route-drag", Device.Tablet, dark = false) { RouteDragScene() }

    @Test
    fun dragOverlayTabletDark() = capture("route-drag", Device.Tablet, dark = true) { RouteDragScene() }
}
