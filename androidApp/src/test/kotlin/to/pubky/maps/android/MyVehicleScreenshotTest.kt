package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.CritAirSticker
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.VehicleDimension
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.settings.MyVehicleScreen
import to.pubky.maps.settings.VehicleDimensionDialog
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * Tests and screenshots for Settings -> My vehicle: choosing vehicle kind, editing sizes with
 * validation in metric or imperial, picking fuel or EV plug, toggling avoid options, and resetting.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class MyVehicleScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
        TallPhone(412, 2200),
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

    private val configured =
        VehicleProfile(
            kind = VehicleKind.Motorhome,
            heightMeters = 3.2,
            widthMeters = 2.3,
            lengthMeters = 7.4,
            weightTonnes = 3.5,
            fuelOrPlug = "socket:type2_combo",
            avoidTolls = true,
            avoidFerries = true,
            avoidMotorways = false,
            emissionClass = EmissionClass.Euro4,
            germanSticker = GermanSticker.Green,
            critAirSticker = CritAirSticker.CritAir3,
        )

    @Test
    fun phoneLight() = capture("settings-my-vehicle", Device.Phone, dark = false) { MyVehicle(configured) }

    @Test
    fun phoneDark() = capture("settings-my-vehicle", Device.Phone, dark = true) { MyVehicle(configured) }

    @Test
    fun tabletLight() = capture("settings-my-vehicle", Device.Tablet, dark = false) { MyVehicle(configured) }

    @Test
    fun tabletDark() = capture("settings-my-vehicle", Device.Tablet, dark = true) { MyVehicle(configured) }

    @Test
    fun largeFontTallPhoneLight() =
        capture("settings-my-vehicle", Device.TallPhone, dark = false, largeFont = true) { MyVehicle(configured) }

    @Test
    fun heightDialogPhoneLight() =
        capture("settings-my-vehicle-height", Device.Phone, dark = false) {
            VehicleDimensionDialog(
                dimension = VehicleDimension.Height,
                initialCanonical = 3.2,
                distanceUnit = DistanceUnit.Kilometres,
                onSave = {},
                onDismiss = {},
            )
        }

    @Composable
    private fun MyVehicle(profile: VehicleProfile) {
        MyVehicleScreen(
            vehicle = profile,
            distanceUnit = DistanceUnit.Kilometres,
            onVehicleChange = {},
            onBack = {},
        )
    }
}

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MyVehicleInteractionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun editsDimensionsWithValidationSelectsFuelAndResets() {
        var current by mutableStateOf(VehicleProfile.Default)
        compose.setContent {
            PubkyMapsTheme {
                MyVehicleScreen(
                    vehicle = current,
                    distanceUnit = DistanceUnit.Kilometres,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }

        // Select Motorhome
        compose.onNodeWithText("Motorhome").performClick()
        assertEquals(VehicleKind.Motorhome, current.kind)
        compose.onNodeWithText("Motorhome").assertIsSelected()

        // Open Height dialog, verify out-of-range error keeps dialog open, then save 3.2 m
        compose.onNodeWithText("Height").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("50")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Enter between 0.5 m and 10 m").assertExists()

        compose.onNode(hasSetTextAction()).performTextReplacement("3.2")
        compose.onNodeWithText("Save").performClick()
        assertEquals(3.2, current.heightMeters ?: 0.0, 0.001)

        // Pick Diesel in Fuel or EV plug dialog
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Fuel or EV plug"))
        compose.onNodeWithText("Fuel or EV plug").performClick()
        compose.onNodeWithText("Diesel").performScrollTo().performClick()
        assertEquals("fuel:diesel", current.fuelOrPlug)

        // Toggle Avoid ferries
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Avoid ferries"))
        compose.onNodeWithText("Avoid ferries").performClick()
        assertEquals(true, current.avoidFerries)

        // Reset restores defaults and hides the Reset vehicle row
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Reset vehicle"))
        compose.onNodeWithText("Reset vehicle").performClick()
        assertEquals(VehicleProfile.Default, current)
        compose.onNodeWithText("Reset vehicle").assertDoesNotExist()
    }

    @Test
    fun vehicleRadioRowsAlignWithPageMargin() {
        compose.setContent {
            PubkyMapsTheme {
                MyVehicleScreen(
                    vehicle = VehicleProfile.Default,
                    distanceUnit = DistanceUnit.Kilometres,
                    onVehicleChange = {},
                    onBack = {},
                )
            }
        }
        val headerLeft = compose.onNodeWithText("Vehicle").getBoundsInRoot().left
        assertEquals(16f, headerLeft.value, 0.5f)
        for (label in listOf("Car", "Motorhome", "Van")) {
            assertEquals(
                headerLeft.value,
                compose
                    .onNodeWithText(label)
                    .getBoundsInRoot()
                    .left.value,
                0.5f,
            )
        }
    }

    @Test
    fun savingUneditedSizeKeepsStoredValueInKilometres() = assertSavingUneditedSizeKeepsStoredValue(DistanceUnit.Kilometres)

    @Test
    fun savingUneditedSizeKeepsStoredValueInMilesYards() = assertSavingUneditedSizeKeepsStoredValue(DistanceUnit.MilesYards)

    @Test
    fun savingUneditedSizeKeepsStoredValueInMilesFeet() = assertSavingUneditedSizeKeepsStoredValue(DistanceUnit.MilesFeet)

    private fun assertSavingUneditedSizeKeepsStoredValue(unit: DistanceUnit) {
        var current by mutableStateOf(
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                heightMeters = 3.45,
                weightTonnes = 3.444,
            ),
        )
        compose.setContent {
            PubkyMapsTheme {
                MyVehicleScreen(
                    vehicle = current,
                    distanceUnit = unit,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }

        compose.onNodeWithText("Height").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals("height unchanged in $unit", 3.45, current.heightMeters ?: 0.0, 0.0)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Weight"))
        compose.onNodeWithText("Weight").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals("weight unchanged in $unit", 3.444, current.weightTonnes ?: 0.0, 0.0)
    }

    @Test
    fun editingMaxMetricSizesInImperialPrefillsWithinHintRangeAndSaves() {
        var current by mutableStateOf(
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                heightMeters = 10.0,
                widthMeters = 5.0,
                lengthMeters = 30.0,
                weightTonnes = 100.0,
            ),
        )
        compose.setContent {
            PubkyMapsTheme {
                MyVehicleScreen(
                    vehicle = current,
                    distanceUnit = DistanceUnit.MilesFeet,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("32.8 ft"))
        compose.onNodeWithText("32.8 ft").assertExists()

        // Editing Height after touching the prefilled text must stay within the advertised range and save.
        compose.onNodeWithText("Height").performClick()
        compose.onNodeWithText("In feet (1.7–32.8). Leave blank to clear.").assertExists()
        compose.onNodeWithText("32.8").assertExists()
        compose.onNode(hasSetTextAction()).performTextReplacement("32.7")
        compose.onNode(hasSetTextAction()).performTextReplacement("32.8")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("In feet (1.7–32.8). Leave blank to clear.").assertDoesNotExist()
        assertEquals(9.99744, current.heightMeters ?: 0.0, 0.001)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("16.4 ft"))
        compose.onNodeWithText("16.4 ft").assertExists()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("98.4 ft"))
        compose.onNodeWithText("98.4 ft").assertExists()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("110.2 tons"))
        compose.onNodeWithText("110.2 tons").assertExists()

        // Editing Weight at the imperial ceiling also stays within the advertised range and saves.
        compose.onNodeWithText("Weight").performClick()
        compose.onNodeWithText("In short tons (0.2–110.2). Leave blank to clear.").assertExists()
        compose.onNodeWithText("110.2").assertExists()
        compose.onNode(hasSetTextAction()).performTextReplacement("110.1")
        compose.onNode(hasSetTextAction()).performTextReplacement("110.2")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("In short tons (0.2–110.2). Leave blank to clear.").assertDoesNotExist()
        assertEquals(99.971758348, current.weightTonnes ?: 0.0, 0.001)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun fuelDialogPhoneLight() {
        compose.setContent {
            PubkyMapsTheme {
                MyVehicleScreen(
                    vehicle = VehicleProfile(kind = VehicleKind.Motorhome, fuelOrPlug = "socket:type2_combo"),
                    distanceUnit = DistanceUnit.Kilometres,
                    onVehicleChange = {},
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Fuel or EV plug"))
        compose.onNodeWithText("Fuel or EV plug").performClick()
        compose.onNodeWithText("Cancel").assertExists()
        captureScreenRoboImage("screenshots/settings-my-vehicle-fuel-phone-light.png")
    }

    @Test
    fun opensEmissionsAndStickersRow() {
        var openedEmissions = 0
        compose.setContent {
            PubkyMapsTheme {
                MyVehicleScreen(
                    vehicle = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro4),
                    distanceUnit = DistanceUnit.Kilometres,
                    onVehicleChange = {},
                    onOpenEmissionsAndStickers = { openedEmissions++ },
                    onBack = {},
                )
            }
        }

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Emissions and stickers"))
        compose.onNodeWithText("Euro 4").assertExists()
        compose.onNodeWithText("Emissions and stickers").performClick()
        assertEquals(1, openedEmissions)
    }

    @Test
    fun changingFuelKeepsPickedStickersAndPickingEvPlugDoesNotStoreStickers() {
        var current by mutableStateOf(
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro4,
                critAirSticker = CritAirSticker.CritAir3,
            ),
        )
        compose.setContent {
            PubkyMapsTheme {
                MyVehicleScreen(
                    vehicle = current,
                    distanceUnit = DistanceUnit.Kilometres,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }

        // Changing fuel from Diesel to Petrol 95 keeps user-picked Crit'Air 3.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Fuel or EV plug"))
        compose.onNodeWithText("Fuel or EV plug").performClick()
        compose.onNodeWithText("Petrol 95").performScrollTo().performClick()
        assertEquals("fuel:octane_95", current.fuelOrPlug)
        assertEquals(CritAirSticker.CritAir3, current.critAirSticker)

        // Switching to an EV plug on a fresh profile never stores German, Crit'Air, or DGT stickers.
        current = VehicleProfile.Default
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Fuel or EV plug"))
        compose.onNodeWithText("Fuel or EV plug").performClick()
        compose.onNodeWithText("CCS").performScrollTo().performClick()
        assertEquals("socket:type2_combo", current.fuelOrPlug)
        assertNull(current.germanSticker)
        assertNull(current.critAirSticker)
        assertNull(current.spanishDgtLabel)
    }
}
