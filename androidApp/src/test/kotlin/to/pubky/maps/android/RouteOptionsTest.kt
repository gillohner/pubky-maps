package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.LocalRouteOptions
import to.pubky.maps.routing.RouteOptions
import to.pubky.maps.routing.RoutePanel
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.PubkyMapsTheme

private fun stopsRoute() =
    RouteFixtures.ui(
        RouteFixtures.directions(
            status = RouteFixtures.multiStopFound,
            stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
        ),
        arrival = "12:09",
        legArrivals = listOf("12:03", "12:07", "12:09"),
    )

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class RouteOptionsTest {
    @get:Rule
    val compose = createComposeRule()

    private val original =
        VehicleProfile(
            kind = VehicleKind.Motorhome,
            heightMeters = 3.2,
            widthMeters = 2.3,
            lengthMeters = 7.4,
            weightTonnes = 3.5,
            fuelOrPlug = "fuel:diesel",
        )
    private var vehicle by mutableStateOf(original)
    private var route by mutableStateOf(RouteFixtures.ui())
    private val changes = mutableListOf<VehicleProfile>()
    private var openedMyVehicle = false
    private var holdWrites = false
    private val pending = mutableListOf<(VehicleProfile) -> VehicleProfile>()

    private fun store(change: (VehicleProfile) -> VehicleProfile) {
        vehicle = change(vehicle)
        changes += vehicle
    }

    private fun show(provideOptions: Boolean = true) {
        compose.setContent {
            PubkyMapsTheme {
                if (provideOptions) {
                    CompositionLocalProvider(
                        LocalRouteOptions provides
                            RouteOptions(
                                vehicle = vehicle,
                                onVehicleChange = { change -> if (holdWrites) pending += change else store(change) },
                                onOpenMyVehicle = { openedMyVehicle = true },
                            ),
                    ) {
                        RouteScreen(route)
                    }
                } else {
                    RouteScreen(route)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun carCanAvoidMotorwaysWithoutChangingTheRestOfTheVehicle() {
        show()
        compose.onNodeWithText("Route options").assertIsDisplayed().performClick()
        compose.onNodeWithText("Avoid motorways").performClick()
        compose.waitForIdle()

        assertEquals(listOf(original.copy(avoidMotorways = true)), changes)
        assertEquals(original.heightMeters, vehicle.heightMeters)
        assertEquals(original.widthMeters, vehicle.widthMeters)
        assertEquals(original.lengthMeters, vehicle.lengthMeters)
        assertEquals(original.weightTonnes, vehicle.weightTonnes)
        assertEquals(original.fuelOrPlug, vehicle.fuelOrPlug)

        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Avoids motorways").assertIsDisplayed()
    }

    /** Settings are written in the background: the second tap comes before the first is stored. */
    @Test
    fun twoQuickSwitchesBothStay() {
        holdWrites = true
        show()
        compose.onNodeWithText("Route options").performClick()
        compose.onNodeWithText("Avoid motorways").performClick()
        compose.onNodeWithText("Avoid tolls").performClick()
        compose.runOnIdle { pending.forEach(::store) }

        assertEquals(original.copy(avoidMotorways = true, avoidTolls = true), vehicle)
    }

    /** A phone on its side with stops: the time and Start keep their place under the taller panel. */
    @Test
    @Config(qualifiers = "w800dp-h360dp-notnight-mdpi")
    fun landscapePhoneWithStopsKeepsStart() {
        route = stopsRoute()
        show()
        compose.onNodeWithText("Route options").assertIsDisplayed()
        compose.onNodeWithText("9\u00A0min\u00A0· 2.5\u00A0km").assertIsDisplayed()
        val start = compose.onNode(hasText("Start") and hasClickAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Start ends at ${start.bottom}", start.bottom.value <= 360f)
        assertTrue("Start is ${start.bottom - start.top} high", (start.bottom - start.top).value >= 36f)
    }

    /** The panel alone: the sheet below it waits for a transit plan and never comes to rest. */
    @Test
    fun walkBikeAndTransitDoNotOfferRouteOptions() {
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRouteOptions provides RouteOptions(original, onVehicleChange = {}, onOpenMyVehicle = {})) {
                    RoutePanel(route, RouteFixtures.PLACE_NAME)
                }
            }
        }
        compose.onNodeWithText("Route options").assertIsDisplayed()
        for (mode in listOf(TravelMode.Walk, TravelMode.Bike, TravelMode.Transit)) {
            route = RouteFixtures.ui(RouteFixtures.directions(mode = mode))
            compose.waitForIdle()
            compose.onNodeWithText("Route options").assertDoesNotExist()
        }
    }

    @Test
    fun withoutProvidedOptionsCarDoesNotOfferTheControl() {
        show(provideOptions = false)
        compose.onNodeWithText("Route options").assertDoesNotExist()
    }

    @Test
    fun myVehicleClosesTheDialogAndOpensTheVehiclePage() {
        show()
        compose.onNodeWithText("Route options").performClick()
        compose.onNodeWithText("My vehicle").performClick()
        compose.waitForIdle()

        assertTrue(openedMyVehicle)
        compose.onNodeWithText("Done").assertDoesNotExist()
        compose.onNodeWithText("Size, weight and fuel").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun routeOptionToggleKeepsHorizontalGapBeforeSwitchOnNarrowLargeFontScreen() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    CompositionLocalProvider(
                        LocalRouteOptions provides
                            RouteOptions(
                                vehicle = vehicle,
                                onVehicleChange = { store(it) },
                                onOpenMyVehicle = {},
                            ),
                    ) {
                        RouteScreen(route)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Route options").performClick()
        compose.waitForIdle()

        val rowBounds =
            compose
                .onNode(
                    SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch) and hasText("Avoid motorways"),
                ).getUnclippedBoundsInRoot()
        val textBounds =
            compose.onNodeWithText("Avoid motorways", useUnmergedTree = true).getUnclippedBoundsInRoot()
        // Material 3 Switch width is 52.dp; text box must leave at least Space.md (12.dp) before it.
        val gapToSwitch = (rowBounds.right - 52.dp) - textBounds.right
        assertTrue("expected >= 12.dp gap before switch, got $gapToSwitch", gapToSwitch >= 12.dp)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun routeOptionToggleKeepsHorizontalGapBeforeSwitchInRtl() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    CompositionLocalProvider(
                        LocalRouteOptions provides
                            RouteOptions(
                                vehicle = vehicle,
                                onVehicleChange = { store(it) },
                                onOpenMyVehicle = {},
                            ),
                    ) {
                        RouteScreen(route)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Route options").performClick()
        compose.waitForIdle()

        val rowBounds =
            compose
                .onNode(
                    SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch) and hasText("Avoid motorways"),
                ).getUnclippedBoundsInRoot()
        val textBounds =
            compose.onNodeWithText("Avoid motorways", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val gapToSwitch = textBounds.left - (rowBounds.left + 52.dp)
        assertTrue("expected >= 12.dp gap before switch in RTL, got $gapToSwitch", gapToSwitch >= 12.dp)
    }
}

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RouteOptionsScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
        LandscapePhone(800, 360),
    }

    private val vehicle = VehicleProfile(avoidMotorways = true)
    private val route = RouteFixtures.ui(RouteFixtures.directions().copy(vehicle = vehicle))

    @Composable
    private fun Content(route: DirectionsUi) {
        CompositionLocalProvider(
            LocalRouteOptions provides RouteOptions(vehicle, onVehicleChange = {}, onOpenMyVehicle = {}),
        ) {
            RouteScreen(route)
        }
    }

    private fun capture(
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        name: String = "route-options-panel",
        ui: DirectionsUi = route,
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
            ScreenshotTheme { Content(ui) }
        }
    }

    @Test
    fun panelPhoneLight() = capture(Device.Phone, dark = false)

    @Test
    fun panelPhoneDark() = capture(Device.Phone, dark = true)

    @Test
    fun panelLargeFontPhoneLight() = capture(Device.Phone, dark = false, largeFont = true)

    @Test
    fun panelTabletLight() = capture(Device.Tablet, dark = false)

    @Test
    fun panelWithStopsLandscapePhoneLight() = capture(Device.LandscapePhone, dark = false, name = "route-options-stops", ui = stopsRoute())
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class RouteOptionsDialogScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val vehicle = VehicleProfile(avoidMotorways = true)

    private fun capture(
        name: String,
        dark: Boolean = false,
        largeFont: Boolean = false,
    ) {
        if (largeFont) RuntimeEnvironment.setFontScale(2f)
        compose.setContent {
            PubkyMapsTheme(darkTheme = dark) {
                CompositionLocalProvider(
                    LocalRouteOptions provides RouteOptions(vehicle, onVehicleChange = {}, onOpenMyVehicle = {}),
                ) {
                    RouteScreen(RouteFixtures.ui(RouteFixtures.directions().copy(vehicle = vehicle)))
                }
            }
        }
        compose.onNode(hasText("Avoids motorways") and hasClickAction()).performClick()
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    fun dialogPhoneLight() = capture("route-options-dialog-phone-light")

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun dialogPhoneDark() = capture("route-options-dialog-phone-dark", dark = true)

    @Test
    fun dialogLargeFontPhoneLight() = capture("route-options-dialog-large-font-phone-light", largeFont = true)
}
