package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.EmissionZone
import to.pubky.maps.routing.EmissionZoneSeverity
import to.pubky.maps.routing.LocalRouteOptions
import to.pubky.maps.routing.RouteEmissionZoneDetail
import to.pubky.maps.routing.RouteEmissionZoneWarning
import to.pubky.maps.routing.RouteOptions
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TransitTimeChoice
import to.pubky.maps.routing.TransitTimeMode
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.ZoneCrossing
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

/**
 * Verifies that multi-action routing [androidx.compose.material3.AlertDialog]s stack or wrap their
 * buttons onto clean single-line non-overlapping rows at 200 % font size instead of squeezing labels
 * inside a non-wrapping `Row`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w280dp-h640dp-notnight-mdpi")
class RoutingDialogsLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun assertSingleLineButton(label: String): SemanticsNodeInteraction {
        val textNode = compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        textNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        val layout = layouts.single()
        assertEquals("'$label' should stay on one line at 200 % font", 1, layout.lineCount)
        assertFalse(
            "'$label' should not overflow or ellipsize",
            layout.didOverflowHeight || layout.isLineEllipsized(0),
        )
        val buttonNode = compose.onNode(hasClickAction() and hasText(label)).assertIsDisplayed()
        val bounds = buttonNode.getUnclippedBoundsInRoot()
        assertTrue("'$label' width must be positive", bounds.right > bounds.left)
        return buttonNode
    }

    private fun assertDisjoint(
        firstLabel: String,
        first: SemanticsNodeInteraction,
        secondLabel: String,
        second: SemanticsNodeInteraction,
    ) {
        val a = first.getUnclippedBoundsInRoot()
        val b = second.getUnclippedBoundsInRoot()
        assertTrue(
            "'$firstLabel' ($a) and '$secondLabel' ($b) must not overlap",
            a.bottom <= b.top || b.bottom <= a.top || a.right <= b.left || b.right <= a.left,
        )
    }

    private fun emissionZoneUi(): DirectionsUi {
        val munichZone =
            EmissionZone(
                id = "osm:r4016166",
                country = "DE",
                name = "Umweltzone München",
                isToll = false,
                unknownRule = false,
                vanOnly = false,
                zeroEmissionOnly = false,
                chargeNonCompliantOnly = false,
                dieselMinEuro = 5,
                petrolMinEuro = null,
                otherMinEuro = null,
                sticker = "de_green",
                weightMinTonnes = null,
                charge = "",
                hours = "24/7",
                validFrom = "",
                validTo = "",
                source = "Umweltbundesamt + OpenStreetMap",
                checkedDate = "2026-12-29",
                url = "https://stadt.muenchen.de/infos/umweltzone-muenchen.html",
                ruleNote = "Green sticker required; diesel Euro 5 or better",
            )
        val blockedWarning =
            RouteEmissionZoneWarning(
                severity = EmissionZoneSeverity.Blocked,
                line = "Munich: diesel below Euro 5 not allowed",
                details =
                    listOf(
                        RouteEmissionZoneDetail(
                            zone = munichZone,
                            shortName = "Munich",
                            crossing = ZoneCrossing.EndsInZone,
                            severity = EmissionZoneSeverity.Blocked,
                            ruleText = "Green sticker required; diesel Euro 5 or better",
                            hoursText = "24/7",
                            outOfHours = false,
                            needsEmissionClassAction = true,
                        ),
                    ),
                needsEmissionClassAction = true,
            )
        return RouteFixtures.ui(
            RouteFixtures.directions(mode = TravelMode.Car).copy(
                emissionZones = listOf(blockedWarning),
            ),
        )
    }

    private fun transitUi(onTime: (TransitTimeChoice) -> Unit = {}): DirectionsUi {
        val now = Instant.parse("2026-12-25T20:00:00Z")
        val luzern = GeoPoint(47.0502, 8.3093)
        val zurich = GeoPoint(47.3769, 8.5417)
        val leg =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = "1f6fb2",
                routeTextColorHex = "ffffff",
                headsign = "Zürich HB",
                agencyName = "SBB",
                from = TransitStopPoint("Luzern", luzern, track = "3", time = now, timeZoneId = "Europe/Zurich"),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        zurich,
                        track = "8",
                        time = Instant.parse("2026-12-25T20:45:00Z"),
                        timeZoneId = "Europe/Zurich",
                    ),
                durationSeconds = 2700,
                distanceMeters = null,
                points = listOf(luzern, zurich),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val plan =
            TransitPlan(
                itineraries =
                    listOf(
                        TransitItinerary(
                            id = "trip-1",
                            startTime = now,
                            endTime = Instant.parse("2026-12-25T20:45:00Z"),
                            durationSeconds = 2700,
                            transfers = 0,
                            legs = listOf(leg),
                        ),
                    ),
                server = "https://api.transitous.org",
            )
        return DirectionsUi(
            directions =
                Directions(
                    RouteFixtures.place.uri,
                    RouteFixtures.kunsthaus,
                    TravelMode.Transit,
                    RouteFixtures.hb,
                    RouteStatus.TransitFound(plan),
                ),
            onMode = {},
            onStep = {},
            onClose = {},
            onSwap = {},
            onRetry = {},
            onOpenSettings = {},
            onTransitTime = onTime,
            transitNow = now,
        )
    }

    @Test
    fun emissionZoneDialogButtonsWrapCleanlyAtLargeFontOnNarrowDialog() {
        RuntimeEnvironment.setFontScale(2f)
        var openedMyVehicle = false
        compose.setContent {
            CompositionLocalProvider(
                LocalRouteOptions provides
                    RouteOptions(
                        vehicle = VehicleProfile.Default,
                        onVehicleChange = {},
                        onOpenMyVehicle = { openedMyVehicle = true },
                    ),
            ) {
                PubkyMapsTheme { RouteScreen(emissionZoneUi(), SheetStop.Lowest, {}, startSearch = null) }
            }
        }
        compose.onNodeWithText("Munich: diesel below Euro 5 not allowed").performClick()
        compose.waitForIdle()
        val myVehicle = assertSingleLineButton("My vehicle")
        val close = assertSingleLineButton("Close")
        assertDisjoint("My vehicle", myVehicle, "Close", close)
        myVehicle.performClick()
        assertTrue(openedMyVehicle)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun emissionZoneDialogButtonsStaySingleLineAtLargeFontOnPhone() {
        RuntimeEnvironment.setFontScale(2f)
        compose.setContent {
            CompositionLocalProvider(
                LocalRouteOptions provides
                    RouteOptions(
                        vehicle = VehicleProfile.Default,
                        onVehicleChange = {},
                        onOpenMyVehicle = {},
                    ),
            ) {
                PubkyMapsTheme { RouteScreen(emissionZoneUi(), SheetStop.Lowest, {}, startSearch = null) }
            }
        }
        compose.onNodeWithText("Munich: diesel below Euro 5 not allowed").performClick()
        compose.waitForIdle()
        val myVehicle = assertSingleLineButton("My vehicle")
        val close = assertSingleLineButton("Close")
        assertDisjoint("My vehicle", myVehicle, "Close", close)
        close.performClick()
        compose.onNodeWithText("Umweltzone München").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun destinationEmissionZoneDialogButtonsStaySingleLineAtLargeFontOnPhone() {
        RuntimeEnvironment.setFontScale(2f)
        var started = false
        val ui = emissionZoneUi().copy(onStart = { started = true }, onParkAndRide = {})
        compose.setContent {
            PubkyMapsTheme { RouteScreen(ui, SheetStop.Lowest, {}, startSearch = null) }
        }
        compose.onNodeWithText("Start").performClick()
        compose.waitForIdle()
        val startAnyway = assertSingleLineButton("Start anyway")
        val cancel = assertSingleLineButton("Cancel")
        assertDisjoint("Start anyway", startAnyway, "Cancel", cancel)
        startAnyway.performClick()
        assertTrue(started)
    }

    @Test
    fun transitTimeDialogButtonsWrapCleanlyAtLargeFontOnNarrowDialog() {
        RuntimeEnvironment.setFontScale(2f)
        var picked: TransitTimeChoice? = null
        compose.setContent {
            PubkyMapsTheme { RouteScreen(transitUi(onTime = { picked = it }), SheetStop.Half) }
        }
        compose.onNodeWithText("Depart now").performClick()
        compose.waitForIdle()
        val cancel = assertSingleLineButton("Cancel")
        val nowBtn = assertSingleLineButton("Now")
        val apply = assertSingleLineButton("Apply")
        assertDisjoint("Cancel", cancel, "Now", nowBtn)
        assertDisjoint("Cancel", cancel, "Apply", apply)
        assertDisjoint("Now", nowBtn, "Apply", apply)
        apply.performClick()
        assertEquals(TransitTimeMode.DepartAt, picked?.mode)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w200dp-h640dp-notnight-mdpi")
    fun transitTimeDialogThreeButtonsWrapWithoutOverlappingWhenRowCannotFitTwoButtons() {
        RuntimeEnvironment.setFontScale(2f)
        var picked: TransitTimeChoice? = null
        compose.setContent {
            PubkyMapsTheme { RouteScreen(transitUi(onTime = { picked = it }), SheetStop.Half) }
        }
        compose.onNodeWithText("Depart now").performClick()
        compose.waitForIdle()
        val cancel = assertSingleLineButton("Cancel")
        val nowBtn = assertSingleLineButton("Now")
        val apply = assertSingleLineButton("Apply")
        assertDisjoint("Cancel", cancel, "Now", nowBtn)
        assertDisjoint("Cancel", cancel, "Apply", apply)
        assertDisjoint("Now", nowBtn, "Apply", apply)
        nowBtn.performClick()
        assertEquals(TransitTimeMode.DepartAt, picked?.mode)
        assertEquals(null, picked?.at)
    }
}
