package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.CritAirSticker
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.GermanPlate
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.RegisteredCityZone
import to.pubky.maps.config.SpanishDgtLabel
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.settings.EmissionsAndStickersScreen
import to.pubky.maps.settings.RegistrationCountryDialog
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class EmissionsAndStickersScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
        TallPhone(412, 2950),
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
            kind = VehicleKind.Car,
            fuelOrPlug = "fuel:diesel",
            firstRegistrationYear = 2008,
            emissionClass = EmissionClass.Euro4,
            particleFilter = true,
            registrationCountry = "DE",
            germanSticker = GermanSticker.Green,
            critAirSticker = CritAirSticker.CritAir3,
            spanishDgtLabel = SpanishDgtLabel.B,
            registeredZones = setOf(RegisteredCityZone.Brussels, RegisteredCityZone.London),
        )

    @Test
    fun phoneLight() = capture("settings-emissions-and-stickers", Device.Phone, dark = false) { Page(configured) }

    @Test
    fun phoneDark() = capture("settings-emissions-and-stickers", Device.Phone, dark = true) { Page(configured) }

    @Test
    fun tabletLight() = capture("settings-emissions-and-stickers", Device.Tablet, dark = false) { Page(configured) }

    @Test
    fun tabletDark() = capture("settings-emissions-and-stickers", Device.Tablet, dark = true) { Page(configured) }

    @Test
    fun largeFontTallPhoneLight() =
        capture("settings-emissions-and-stickers", Device.TallPhone, dark = false, largeFont = true) { Page(configured) }

    @Test
    fun countryDialogPhoneLight() =
        capture("settings-emissions-country", Device.Phone, dark = false) {
            RegistrationCountryDialog(
                selectedCode = "DE",
                onSelect = {},
                onDismiss = {},
            )
        }

    @Test
    fun suggestionsPhoneLight() =
        capture("settings-emissions-suggestions", Device.Phone, dark = false) {
            Page(
                VehicleProfile(
                    kind = VehicleKind.Car,
                    fuelOrPlug = "fuel:diesel",
                    firstRegistrationYear = 2008,
                    particleFilter = true,
                    germanPlate = GermanPlate.Electric,
                ),
            )
        }

    @Test
    fun suggestionsLargeFontTallPhoneLight() =
        capture("settings-emissions-suggestions", Device.TallPhone, dark = false, largeFont = true) {
            Page(
                VehicleProfile(
                    kind = VehicleKind.Car,
                    fuelOrPlug = "fuel:diesel",
                    firstRegistrationYear = 2008,
                    particleFilter = true,
                    germanPlate = GermanPlate.Electric,
                ),
            )
        }

    @Composable
    private fun Page(profile: VehicleProfile) {
        EmissionsAndStickersScreen(
            vehicle = profile,
            onVehicleChange = {},
            onBack = {},
        )
    }
}

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EmissionsAndStickersInteractionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun fillsSuggestionsFromYearAndParticleFilterAndHandlesPlatesCountriesAndZones() {
        var current by mutableStateOf(VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel"))
        compose.setContent {
            PubkyMapsTheme {
                EmissionsAndStickersScreen(
                    vehicle = current,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }

        // Entering an invalid year keeps the dialog open; 2004 shows live suggestions without storing them, and one-tap Use adopts them.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("First registration"))
        compose.onNodeWithText("First registration").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("1850")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Enter a 4-digit year (1900–2035)").assertExists()

        compose.onNode(hasSetTextAction()).performTextReplacement("2004")
        compose.onNodeWithText("Save").performClick()
        assertEquals(2004, current.firstRegistrationYear)
        assertNull(current.emissionClass)
        assertNull(current.germanSticker)
        assertNull(current.critAirSticker)
        assertNull(current.spanishDgtLabel)
        compose.onNodeWithText("Not known\u00A0· Probably Euro 3").assertExists()

        // One-tap Use on Emission class stores Euro 3 and removes the suggestion line.
        compose.onNodeWithContentDescription("Use Euro 3 for Emission class").performClick()
        assertEquals(EmissionClass.Euro3, current.emissionClass)
        compose.onNodeWithText("Euro 3").assertExists()

        // Particle filter updates displayed German sticker suggestion from Yellow (3) to Green (4) without storing it.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Particle filter"))
        compose.onNodeWithText("Particle filter").performClick()
        assertTrue(current.particleFilter)
        assertNull(current.germanSticker)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("German sticker"))
        compose.onNodeWithText("Not set\u00A0· Probably Green (4)").assertExists()
        compose.onNodeWithContentDescription("Use Green (4) for German sticker").performClick()
        assertEquals(GermanSticker.Green, current.germanSticker)

        // Pick Dutch registration country via search and verify Belgian city rows show exempt summary.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Country of registration"))
        compose.onNodeWithText("Country of registration").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Netherlands")
        compose.onNodeWithText("Netherlands (NL)").performClick()
        assertEquals("NL", current.registrationCountry)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Brussels"))
        compose.onNodeWithText("Brussels").assertExists()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Ghent"))
        assertEquals(3, compose.onAllNodesWithText("Netherlands plates do not need separate registration").fetchSemanticsNodes().size)

        // German E plate leaves picked German sticker and Dutch country intact, and shows exemption when sticker is cleared.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("German E plate"))
        compose.onNodeWithText("German E plate").performClick()
        assertEquals(GermanPlate.Electric, current.germanPlate)
        assertEquals("NL", current.registrationCountry)
        assertEquals(GermanSticker.Green, current.germanSticker)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Historic H plate"))
        compose.onNodeWithText("Historic H plate").performClick()
        assertEquals(GermanPlate.Historic, current.germanPlate)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Exempt under 35. BImSchV Annex 3"))
        compose.onNodeWithText("Exempt under 35. BImSchV Annex 3").performClick()
        assertTrue(current.germanAnnex3Exempt)

        // Pick Spanish DGT label manually.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Spanish DGT label"))
        compose.onNodeWithText("Spanish DGT label").performClick()
        compose.onNodeWithText("ECO").performClick()
        assertEquals(SpanishDgtLabel.Eco, current.spanishDgtLabel)

        // Toggle Brussels and London registration.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Brussels"))
        compose.onNodeWithText("Brussels").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("London"))
        compose.onNodeWithText("London").performClick()
        assertEquals(setOf(RegisteredCityZone.Brussels, RegisteredCityZone.London), current.registeredZones)
    }

    @Test
    fun point1And2_changingFuelOrPlateKeepsUserChoicesAndNeverStoresSuggestions() {
        var current by mutableStateOf(
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro4,
                registrationCountry = "DE",
                germanSticker = GermanSticker.Green,
                critAirSticker = CritAirSticker.CritAir3,
            ),
        )
        compose.setContent {
            PubkyMapsTheme {
                EmissionsAndStickersScreen(
                    vehicle = current,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }

        // Point 1: toggling German E plate on then off keeps manual DE country and Green sticker.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("German E plate"))
        compose.onNodeWithText("German E plate").performClick()
        compose.onNodeWithText("German E plate").performClick()
        assertEquals("DE", current.registrationCountry)
        assertEquals(GermanSticker.Green, current.germanSticker)

        // Point 2: clearing registrationCountry while German E plate is on suggests Germany (DE) and one-tap Use adopts it.
        current = current.copy(registrationCountry = null, germanPlate = GermanPlate.Electric)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Vehicle details"))
        compose.onNodeWithText("Not set\u00A0· Probably Germany (DE)").assertExists()
        compose.onNodeWithContentDescription("Use Germany (DE) for Country of registration").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        assertEquals("DE", current.registrationCountry)
    }
}
