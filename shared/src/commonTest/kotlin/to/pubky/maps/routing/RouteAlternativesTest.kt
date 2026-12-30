package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RouteAlternativesTest {
    private val start = GeoPoint(52.5200, 13.4050)
    private val end = GeoPoint(52.3906, 13.0645)

    // Distinct corridors (~3 km+ apart in the middle) sharing only the endpoints.
    private val primaryPoints = listOf(start, GeoPoint(52.4900, 13.2400), end)
    private val southPoints = listOf(start, GeoPoint(52.4100, 13.2600), end)
    private val northPoints = listOf(start, GeoPoint(52.5400, 13.2200), end)

    @Test
    fun dropsAlternativesOverOnePointFiveTimesPrimaryDuration() {
        val primary = Route(primaryPoints, seconds = 2_400.0, meters = 30_000.0)
        val okAlt = Route(southPoints, seconds = 3_600.0, meters = 36_000.0) // exactly 1.5x
        val slowAlt = Route(northPoints, seconds = 3_601.0, meters = 38_000.0) // > 1.5x
        val filtered = filterRouteAlternatives(primary, listOf(slowAlt, okAlt))
        assertEquals(listOf(okAlt), filtered)
    }

    @Test
    fun dropsAlternativesSharingOverEightyPercentOfTheirWayIncludingParallelCarriageways() {
        val a = GeoPoint(47.3700, 8.5400)
        val b = GeoPoint(47.4200, 8.5400) // ~5.56 km north
        val c = GeoPoint(47.4700, 8.5400) // ~11.12 km north
        val primary = Route(listOf(a, b, c), seconds = 600.0, meters = 11_120.0)

        // ~15 m east offset for 90% of the way (dual carriageway), slight ~200 m bend at the end -> > 80% shared.
        val parallelCarriageway =
            Route(
                listOf(
                    GeoPoint(47.3700, 8.5402),
                    GeoPoint(47.4600, 8.5402),
                    GeoPoint(47.4650, 8.5430),
                    GeoPoint(47.4700, 8.5400),
                ),
                seconds = 660.0,
                meters = 11_200.0,
            )
        // Same corridor for first 20%, diverges ~1 km east for the remaining 80% -> < 80% shared.
        val distinctRoute =
            Route(
                listOf(
                    a,
                    GeoPoint(47.3900, 8.5400),
                    GeoPoint(47.3900, 8.5550),
                    GeoPoint(47.4700, 8.5550),
                    c,
                ),
                seconds = 720.0,
                meters = 13_000.0,
            )
        // Duplicate of distinctRoute (shares ~95% with distinctRoute): dropped against earlier kept alternative.
        val duplicateOfDistinct =
            Route(
                listOf(
                    a,
                    GeoPoint(47.3900, 8.5401),
                    GeoPoint(47.3900, 8.5552),
                    GeoPoint(47.4700, 8.5552),
                    c,
                ),
                seconds = 730.0,
                meters = 13_020.0,
            )

        val filtered = filterRouteAlternatives(primary, listOf(parallelCarriageway, distinctRoute, duplicateOfDistinct))
        assertEquals(listOf(distinctRoute), filtered)
    }

    @Test
    fun formatsRelativeTimeAndShowsNoMotorwayOnlyWhenServerReportedMotorwayData() {
        val primary =
            Route(
                primaryPoints,
                seconds = 2_700.0, // 45 min
                meters = 35_000.0,
                hasHighway = true,
                hasHighwayKnown = true,
            )
        val noMotorwayAlt =
            Route(
                southPoints,
                seconds = 3_420.0, // 57 min (+12 min)
                meters = 40_000.0,
                hasHighway = false,
                hasHighwayKnown = true,
            )
        val unknownMotorwayAlt =
            Route(
                northPoints,
                seconds = 3_180.0, // 53 min (+8 min)
                meters = 42_000.0,
                hasHighway = false,
                hasHighwayKnown = false,
            )

        val fromPrimary = buildAlternativeOptions(TravelMode.Car, listOf(primary, noMotorwayAlt, unknownMotorwayAlt), selectedIndex = 0)
        assertEquals(2, fromPrimary.size)
        assertEquals(1, fromPrimary[0].routeIndex)
        assertEquals("+12 min", fromPrimary[0].timeText)
        assertTrue(fromPrimary[0].noMotorway)
        assertEquals("+12 min\nNo motorway", alternativeRouteLabelText(fromPrimary[0]))

        assertEquals(2, fromPrimary[1].routeIndex)
        assertEquals("+8 min", fromPrimary[1].timeText)
        assertFalse(fromPrimary[1].noMotorway, "Missing has_highway field must not invent No motorway")

        // Picking the slower no-motorway route flips the primary route's diff to negative.
        val fromAlt = buildAlternativeOptions(TravelMode.Car, listOf(primary, noMotorwayAlt), selectedIndex = 1)
        assertEquals(1, fromAlt.size)
        assertEquals(0, fromAlt[0].routeIndex)
        assertEquals("-12 min", fromAlt[0].timeText)
        assertFalse(fromAlt[0].noMotorway)

        // Bike/Walk never show "No motorway", and Car routes where none uses a motorway omit it too.
        val bikeOptions = buildAlternativeOptions(TravelMode.Bike, listOf(primary, noMotorwayAlt), selectedIndex = 0)
        assertFalse(bikeOptions.single().noMotorway)

        val cityRoutes =
            listOf(
                primary.copy(hasHighway = false, hasHighwayKnown = true),
                noMotorwayAlt.copy(seconds = 2_700.0),
            )
        val sameTimeCity = buildAlternativeOptions(TravelMode.Car, cityRoutes, selectedIndex = 0).single()
        assertEquals("Same time", sameTimeCity.timeText)
        assertFalse(sameTimeCity.noMotorway)
    }

    @Test
    fun labelPointSitsOnDivergentPortionAndTapDisambiguatesSharedTrunk() {
        val trunkEnd = GeoPoint(52.5000, 13.3400)
        val chosen = Route(listOf(start, trunkEnd, GeoPoint(52.4700, 13.2000), end), seconds = 2_400.0, meters = 30_000.0)
        val alt = Route(listOf(start, trunkEnd, GeoPoint(52.4100, 13.2600), end), seconds = 3_000.0, meters = 35_000.0)
        val options = buildAlternativeOptions(TravelMode.Car, listOf(chosen, alt), selectedIndex = 0)
        val labelPoint = options.single().labelPoint
        // Label must be well clear of the chosen route (> 2 km away on this Berlin-Potsdam geometry).
        val distToChosen = chosen.points.minOf { metersBetween(labelPoint, it) }
        assertTrue(distToChosen > 2_000.0, "expected label far from chosen route, was $distToChosen m")

        // Tap on the shared trunk passes through; tap on the divergent section selects the alternative.
        val onTrunk = GeoPoint(52.5100, 13.3725)
        val onAltDivergence = GeoPoint(52.4120, 13.2580)
        assertFalse(isTapCloserToAlternative(onTrunk, chosen.points, alt.points))
        assertTrue(isTapCloserToAlternative(onAltDivergence, chosen.points, alt.points))
    }

    @Test
    fun antimeridianRoutesHandleOverlapLabelsAndWrappedTapLongitudes() {
        val west = GeoPoint(-17.7500, 179.9800)
        val crossPrimary = GeoPoint(-17.7500, -179.9800) // ~4.2 km east across 180 deg
        val crossParallel = GeoPoint(-17.7501, -179.9800) // ~11 m south, parallel across 180 deg
        val southWest = GeoPoint(-17.7700, 179.9900)
        val southEast = GeoPoint(-17.7700, -179.9900)

        val primary = Route(listOf(west, crossPrimary), seconds = 300.0, meters = 4_200.0)
        val parallelAlt = Route(listOf(west, crossParallel), seconds = 330.0, meters = 4_210.0)
        val distinctAlt = Route(listOf(west, southWest, southEast, crossPrimary), seconds = 420.0, meters = 6_500.0)

        val filtered = filterRouteAlternatives(primary, listOf(parallelAlt, distinctAlt))
        assertEquals(listOf(distinctAlt), filtered)

        val options = buildAlternativeOptions(TravelMode.Car, listOf(primary, distinctAlt), selectedIndex = 0)
        val labelPoint = options.single().labelPoint
        assertTrue(
            labelPoint.lon > 179.9 || labelPoint.lon < -179.9,
            "labelPoint must stay near the antimeridian, got $labelPoint",
        )

        // Wrapped MapLibre tap longitude (> 180) still detects closer route across +-180.
        val tapNearDistinct = GeoPoint(-17.7700, wrapLongitude(180.005))
        val tapOnPrimary = GeoPoint(-17.7500, wrapLongitude(180.005))
        assertTrue(isTapCloserToAlternative(tapNearDistinct, primary.points, distinctAlt.points))
        assertFalse(isTapCloserToAlternative(tapOnPrimary, primary.points, distinctAlt.points))
    }

    @Test
    fun tapOnSharedDualCarriagewayStaysWithSelectedRouteEvenWhenCloserToAlternativeCarriageway() {
        val chosen =
            Route(
                listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3800, 8.5400), GeoPoint(47.3900, 8.5400)),
                seconds = 600.0,
                meters = 2_200.0,
            )
        // Northbound dual carriageway ~18 m east of chosen along the trunk, then diverges > 100 m east.
        val alt =
            Route(
                listOf(
                    GeoPoint(47.3700, 8.54024),
                    GeoPoint(47.3800, 8.54024),
                    GeoPoint(47.3850, 8.54200),
                    GeoPoint(47.3900, 8.5400),
                ),
                seconds = 660.0,
                meters = 2_400.0,
            )
        // ~3 m from the alternative carriageway and ~15 m from the chosen carriageway on the shared trunk.
        val tapOnSharedDualCarriageway = GeoPoint(47.3750, 8.54020)
        assertFalse(isTapCloserToAlternative(tapOnSharedDualCarriageway, chosen.points, alt.points))

        val tapOnDivergentBranch = GeoPoint(47.3850, 8.54200)
        assertTrue(isTapCloserToAlternative(tapOnDivergentBranch, chosen.points, alt.points))

        val options = buildAlternativeOptions(TravelMode.Car, listOf(chosen, alt), selectedIndex = 0)
        assertEquals(null, pickTappedAlternative(tapOnSharedDualCarriageway, chosen.points, options))
        assertEquals(1, pickTappedAlternative(tapOnDivergentBranch, chosen.points, options)?.routeIndex)
    }

    @Test
    fun emissionZoneNotesLabelBlockedAndAvoidingAlternatives() {
        val primary = Route(primaryPoints, seconds = 1_440.0, meters = 25_000.0)
        val bypass =
            Route(
                southPoints,
                seconds = 1_680.0,
                meters = 39_000.0,
                hasHighway = false,
                hasHighwayKnown = true,
            )

        // When primary (0) is blocked and bypass (1) is auto-selected, primary pill explains why.
        val fromBypass =
            buildAlternativeOptions(
                TravelMode.Car,
                listOf(primary.copy(hasHighway = true, hasHighwayKnown = true), bypass),
                selectedIndex = 1,
                blockedRouteIndices = setOf(0),
            ).single()
        assertEquals(AlternativeEmissionNote.BlockedZone, fromBypass.emissionNote)
        assertEquals("-4 min\nEmission zone", alternativeRouteLabelText(fromBypass))

        // When user switches back to blocked primary (0), bypass pill shows Avoids zone (+ No motorway).
        val fromPrimary =
            buildAlternativeOptions(
                TravelMode.Car,
                listOf(primary.copy(hasHighway = true, hasHighwayKnown = true), bypass),
                selectedIndex = 0,
                blockedRouteIndices = setOf(0),
            ).single()
        assertEquals(AlternativeEmissionNote.AvoidsBlockedZone, fromPrimary.emissionNote)
        assertEquals("+4 min\nNo motorway · Avoids zone", alternativeRouteLabelText(fromPrimary))

        // Walk/Bike never attach emission zone notes even if blockedRouteIndices is passed.
        val walkOption =
            buildAlternativeOptions(
                TravelMode.Walk,
                listOf(primary, bypass),
                selectedIndex = 0,
                blockedRouteIndices = setOf(0),
            ).single()
        assertEquals(null, walkOption.emissionNote)
    }

    @Test
    fun avoidsZoneShownOnlyWhenAlternativeHasNoEmissionWarnings() {
        val primary = Route(primaryPoints, seconds = 1_440.0, meters = 25_000.0)
        val checkAlt = Route(northPoints, seconds = 1_560.0, meters = 27_000.0)
        val clearAlt = Route(southPoints, seconds = 1_680.0, meters = 39_000.0)

        val options =
            buildAlternativeOptions(
                TravelMode.Car,
                listOf(primary, checkAlt, clearAlt),
                selectedIndex = 0,
                blockedRouteIndices = setOf(0),
                warningRouteIndices = setOf(0, 1),
            )
        assertEquals(null, options.first { it.routeIndex == 1 }.emissionNote)
        assertEquals(AlternativeEmissionNote.AvoidsBlockedZone, options.first { it.routeIndex == 2 }.emissionNote)
    }
}
