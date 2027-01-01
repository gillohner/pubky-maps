package to.pubky.maps.routes

import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.RouteThroughPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.GpxCopyright
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.Waypoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class SavedRoutesTest {
    private val zurich = GeoPoint(47.3769, 8.5417)
    private val bern = GeoPoint(46.9480, 7.4474)
    private val geneva = GeoPoint(46.2044, 6.1432)

    @Test
    fun normalizeSavedRouteNameCollapsesWhitespaceAndCutsSafely() {
        assertEquals("Morning run", normalizeSavedRouteName("  Morning\n\trun  "))
        val long = "a".repeat(120)
        assertEquals(MAX_SAVED_ROUTE_NAME, normalizeSavedRouteName(long).length)
        // Never splits a surrogate pair emoji at the 100-char limit.
        val emojis = "a".repeat(99) + "🏔️"
        val cut = normalizeSavedRouteName(emojis)
        assertTrue(cut.length <= MAX_SAVED_ROUTE_NAME)
        assertEquals("a".repeat(99), cut)
    }

    @Test
    fun downsamplePreviewPointsPreservesEndsAndHandlesSmallInputs() {
        val raw = (0..100).map { i -> GeoPoint(47.0 + i * 0.01, 8.0 + i * 0.01) }
        val preview = downsamplePreviewPoints(raw, maxPoints = 20)
        assertEquals(20, preview.size)
        assertEquals(GeoPoint(47.0, 8.0), preview.first())
        assertEquals(GeoPoint(48.0, 9.0), preview.last())
        assertEquals(listOf(GeoPoint(47.0, 8.0)), downsamplePreviewPoints(raw, maxPoints = 1))
        assertEquals(emptyList(), downsamplePreviewPoints(emptyList(), maxPoints = 20))
    }

    @Test
    fun plannedRouteGpxIncludesStopsAndParsesBackWithGpxReader() {
        val stops = listOf(RouteStop("osm:node/1", bern, "Bern"))
        val route = Route(points = listOf(zurich, bern, geneva), seconds = 7200.0, meters = 278_000.0)
        val directions =
            Directions(
                placeUri = "osm:relation/168",
                place = geneva,
                mode = TravelMode.Car,
                position = zurich,
                status = RouteStatus.Found(route, "https://valhalla.invalid"),
                stops = stops,
            )

        val shared = assertNotNull(savedRouteGpxForDirections("Geneva", directions))
        assertEquals("To Geneva by car.gpx", shared.name)
        val parsed = assertNotNull(Gpx.read(shared.text))
        assertEquals(1, parsed.lines.size)
        assertEquals(3, parsed.lines.first().size)
        assertEquals(listOf("Bern"), parsed.waypoints.map { it.name })

        val saved = assertNotNull(savedRouteFromDirections("r1", "Geneva", directions, shared.text, 1000L))
        assertEquals(SavedRouteKind.Planned, saved.kind)
        assertEquals(TravelMode.Car, saved.mode)
        assertEquals(1, saved.waypointsCount)
        assertEquals(1, saved.previewLines.size)
        assertEquals(1, saved.previewWaypoints.size)
        assertNotNull(saved.routeSignature)
    }

    @Test
    fun routeSignatureDiffersWhenModeOrStopsOrWayRoundOrThroughPointsChange() {
        val route = Route(points = listOf(zurich, bern), seconds = 3600.0, meters = 120_000.0)
        val base = Directions("u", bern, TravelMode.Car, zurich, RouteStatus.Found(route, "s"))
        val bike = base.copy(mode = TravelMode.Bike)
        val reversed = base.copy(reversed = true)
        val shaped = base.copy(throughPoints = listOf(RouteThroughPoint(GeoPoint(47.15, 7.95), legIndex = 0)))
        assertNotEquals(plannedRouteSignature("Bern", base), plannedRouteSignature("Bern", bike))
        assertNotEquals(plannedRouteSignature("Bern", base), plannedRouteSignature("Bern", reversed))
        assertNotEquals(plannedRouteSignature("Bern", base), plannedRouteSignature("Bern", shaped))
        assertNull(plannedRouteSignature("Bern", base.copy(status = RouteStatus.Finding)))

        // GPX export keeps the dragged route's track line without writing unnamed `through` points as <wpt>.
        val draggedGpx =
            assertNotNull(
                savedRouteGpxForDirections(
                    "Bern",
                    shaped.copy(status = RouteStatus.Found(route.copy(points = listOf(zurich, GeoPoint(47.15, 7.95), bern)), "s")),
                ),
            )
        val parsed = assertNotNull(Gpx.read(draggedGpx.text))
        assertEquals(3, parsed.lines.single().size)
        assertTrue(parsed.waypoints.isEmpty())
    }

    @Test
    fun savedRouteFactsFormatPlannedAndTrackInMetricAndImperial() {
        val planned =
            SavedRoute(
                id = "1",
                name = "To Kunsthaus",
                kind = SavedRouteKind.Planned,
                mode = TravelMode.Walk,
                meters = 1400.0,
                seconds = 900.0,
            )
        assertEquals("On foot\u00A0· 1.4\u00A0km\u00A0· 15\u00A0min", savedRouteFactsText(planned, DistanceUnit.Kilometres))
        assertEquals("On foot, 1.4 km, 15 minutes", savedRouteFactsText(planned, DistanceUnit.Kilometres, spoken = true))
        assertEquals("On foot\u00A0· 0.9\u00A0mi\u00A0· 15\u00A0min", savedRouteFactsText(planned, DistanceUnit.MilesYards))

        val plannedWithClimb =
            planned.copy(
                climbUpMeters = 468.0,
                climbDownMeters = 7.0,
            )
        assertEquals(
            "On foot\u00A0· 1.4\u00A0km\u00A0· 15\u00A0min\u00A0· ↑\u00A0468\u00A0m ↓\u00A07\u00A0m",
            savedRouteFactsText(plannedWithClimb, DistanceUnit.Kilometres),
        )
        assertEquals(
            "On foot, 1.4 km, 15 minutes, 468 m up, 7 m down",
            savedRouteFactsText(plannedWithClimb, DistanceUnit.Kilometres, spoken = true),
        )
        assertEquals(
            "On foot\u00A0· 0.9\u00A0mi\u00A0· 15\u00A0min\u00A0· ↑\u00A01535\u00A0ft ↓\u00A023\u00A0ft",
            savedRouteFactsText(plannedWithClimb, DistanceUnit.MilesYards),
        )
        assertEquals(
            "On foot\u00A0· 1.4\u00A0km\u00A0· 15\u00A0min\u00A0· ↑\u00A0120\u00A0m ↓\u00A00\u00A0m",
            savedRouteFactsText(planned.copy(climbUpMeters = 120.0, climbDownMeters = null)),
        )
        assertEquals(
            "On foot\u00A0· 1.4\u00A0km\u00A0· 15\u00A0min",
            savedRouteFactsText(planned.copy(climbUpMeters = 0.0, climbDownMeters = 0.0)),
        )
        assertEquals(
            "On foot\u00A0· 1.4\u00A0km\u00A0· 15\u00A0min",
            savedRouteFactsText(planned.copy(climbUpMeters = Double.NaN, climbDownMeters = -5.0)),
        )

        val track =
            SavedRoute(
                id = "2",
                name = "Uetliberg",
                kind = SavedRouteKind.Track,
                meters = 4300.0,
                seconds = 5700.0,
                climbUpMeters = 468.0,
                climbDownMeters = 7.0,
                waypointsCount = 2,
                previewLines = listOf(listOf(zurich, bern)),
            )
        assertEquals(
            "Track\u00A0· 4.3\u00A0km\u00A0· 1\u00A0h\u00A035\u00A0min\u00A0· ↑\u00A0468\u00A0m ↓\u00A07\u00A0m\u00A0· 2\u00A0waypoints",
            savedRouteFactsText(track),
        )
        assertEquals("Track, 4.3 km, 1 hour 35 minutes, 468 m up, 7 m down, 2 waypoints", savedRouteFactsText(track, spoken = true))

        val waypointsOnly =
            SavedRoute(
                id = "3",
                name = "Spots",
                kind = SavedRouteKind.Track,
                meters = 0.0,
                waypointsCount = 4,
            )
        assertEquals("4\u00A0waypoints", savedRouteFactsText(waypointsOnly))
    }

    @Test
    fun savedRouteFromTrackPreservesDurationClimbAndWaypoints() {
        val open =
            OpenTrack(
                track =
                    Track(
                        name = "Hike",
                        lines = listOf(listOf(zurich, bern)),
                        waypoints = listOf(Waypoint("View", bern)),
                        climb = Climb(up = 420.0, down = 15.0),
                        duration = 1.hours + 20.minutes,
                        copyright = GpxCopyright(author = "Trail Club", license = "https://creativecommons.org/licenses/by/4.0/"),
                    ),
                title = "Hike",
                openedAt = 10L,
            )
        val gpx = fallbackGpxForTrack(open)
        // The file's credit stays when the route is kept from what was read of it.
        assertEquals(open.track.copyright, Gpx.read(gpx)?.copyright)
        val waypointsOnly = open.copy(track = open.track.copy(lines = emptyList()))
        assertEquals(open.track.copyright, Gpx.read(fallbackGpxForTrack(waypointsOnly))?.copyright)
        val saved = savedRouteFromTrack("id1", open, gpx, 999L)
        assertEquals(SavedRouteKind.Track, saved.kind)
        assertEquals(4800.0, saved.seconds)
        assertEquals(420.0, saved.climbUpMeters)
        assertEquals(1, saved.waypointsCount)
        assertEquals(1, saved.previewLines.size)
        assertEquals(1, saved.previewWaypoints.size)
    }

    @Test
    fun trackPreviewLinesCapsTotalVerticesAcrossManySegments() {
        val fiveThousandSegments =
            List(5_000) { i ->
                val baseLat = 47.0 + i * 0.0001
                val baseLon = 8.0 + i * 0.0001
                listOf(GeoPoint(baseLat, baseLon), GeoPoint(baseLat + 0.00005, baseLon + 0.00005))
            }
        val manyPreview = trackPreviewLines(Track(name = "Many", lines = fiveThousandSegments))
        val totalMany = manyPreview.sumOf { it.size }
        assertTrue(totalMany in 2..MAX_PREVIEW_POINTS, "expected <= $MAX_PREVIEW_POINTS points, got $totalMany")
        assertTrue(manyPreview.all { it.size >= 2 })
        assertEquals(fiveThousandSegments.first().first(), manyPreview.first().first())
        assertEquals(fiveThousandSegments.last().last(), manyPreview.last().last())

        val mixed =
            List(23) { i ->
                listOf(GeoPoint(47.0 + i * 0.001, 8.0), GeoPoint(47.0 + i * 0.001 + 0.0005, 8.0))
            } + listOf(List(100) { j -> GeoPoint(47.1 + j * 0.001, 8.1) })
        val mixedPreview = trackPreviewLines(Track(name = "Mixed", lines = mixed))
        assertTrue(mixedPreview.sumOf { it.size } <= MAX_PREVIEW_POINTS)
        assertTrue(mixedPreview.all { it.size >= 2 })

        val fiveTens = List(5) { s -> List(10) { p -> GeoPoint(47.0 + s * 0.01, 8.0 + p * 0.001) } }
        val fiveTensPreview = trackPreviewLines(Track(name = "FiveTens", lines = fiveTens))
        assertEquals(MAX_PREVIEW_POINTS, fiveTensPreview.sumOf { it.size })
        assertTrue(fiveTensPreview.all { it.size >= 2 })

        assertTrue(trackPreviewLines(Track(name = "TinyBudget", lines = fiveTens), maxPoints = 1).isEmpty())
        assertTrue(trackPreviewLines(Track(name = "SinglePoint", lines = listOf(listOf(zurich)))).isEmpty())
    }

    @Test
    fun miniMapProjectionHandlesDegenerateSinglePointAndPreservesNorthUp() {
        val single = projectMiniMap(emptyList(), listOf(zurich))
        assertEquals(listOf(0.5f to 0.5f), single.waypoints)

        val two = projectMiniMap(listOf(listOf(zurich, bern)), emptyList())
        val (sx, sy) = two.lines.first().first()
        val (ex, ey) = two.lines.first().last()
        assertTrue(sy < ey, "zurich is further north than bern so it maps higher (smaller y)")
        assertTrue(ex < sx, "bern is further west than zurich so it maps left (smaller x)")
    }

    @Test
    fun miniMapProjectionFramesAntimeridianAlongShorterArc() {
        val westSide = GeoPoint(-16.80, 179.95)
        val eastSide = GeoPoint(-16.75, -179.95)
        val projected = projectMiniMap(listOf(listOf(westSide, eastSide)), listOf(eastSide))
        val (wx, wy) = projected.lines.first().first()
        val (ex, ey) = projected.lines.first().last()
        assertTrue(wx < ex, "179.95 is west of -179.95 across the antimeridian: wx=$wx, ex=$ex")
        assertTrue(ey < wy, "-16.75 is further north than -16.80: wy=$wy, ey=$ey")
        assertTrue(ex - wx > 0.8f, "shorter arc fills the horizontal span instead of collapsing at edges: ${ex - wx}")
        assertEquals(ex, projected.waypoints.first().first)
    }
}
