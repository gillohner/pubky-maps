package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.Waypoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TrackStartTest {
    private val start = GeoPoint(47.377912345, 8.5403)

    /** Zürich HB up to Uto Kulm in two parts, with a waypoint before its start in the file. */
    private val uetliberg =
        OpenTrack(
            track =
                Track(
                    name = "Uetliberg",
                    lines =
                        listOf(
                            listOf(start, GeoPoint(47.37, 8.52)),
                            listOf(GeoPoint(47.355, 8.495), GeoPoint(47.3497, 8.4914)),
                        ),
                    waypoints = listOf(Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914))),
                ),
            title = "Uetliberg & Felsenegg",
            openedAt = 1,
        )

    private val waypointsOnly =
        OpenTrack(
            track = Track(name = null, lines = emptyList(), waypoints = listOf(Waypoint("Waid", GeoPoint(47.39, 8.52)))),
            title = "Waypoints",
            openedAt = 2,
        )

    @Test
    fun theStartIsTheFirstPointOfTheFirstLineNamedAsTheTrack() {
        val place = assertNotNull(trackStartPlace(uetliberg))
        assertEquals(start, place.point)
        assertEquals("geo:47.37791,8.5403", place.uri)
        // The track's title, so the route reads "To Uetliberg & Felsenegg on foot".
        assertEquals("Uetliberg & Felsenegg", place.name)
        assertEquals(TRACK_START, place.category)
        // Asked of no server, as a waypoint's page.
        assertEquals(PlaceSource.Coordinates, place.source)
        assertNull(place.osm)
    }

    @Test
    fun aFileOfWaypointsOnlyHasNoStart() {
        assertNull(trackStartPlace(waypointsOnly))
        assertNull(trackStartDirections(waypointsOnly, start = { _, _, _, _, _, _, _, _ -> }, open = {}))
    }

    @Test
    fun withoutRoutingThereIsNoDirectionsToStart() {
        assertNull(trackStartDirections(uetliberg, start = null, open = {}))
    }

    @Test
    fun directionsToStartOpensTheStartsPageThenAsksARouteThere() {
        val calls = mutableListOf<String>()
        var opened: PlaceRef? = null
        var asked: List<Any?>? = null
        val action =
            assertNotNull(
                trackStartDirections(
                    uetliberg,
                    start = { uri: String, to: GeoPoint, osm: OsmId?, reversed: Boolean, _, _, _, _ ->
                        calls += "start"
                        asked = listOf(uri, to, osm, reversed)
                    },
                    open = { place ->
                        calls += "open"
                        opened = place
                    },
                ),
            )
        assertEquals(emptyList(), calls)
        action()
        // Both, once each: the start's page, and directions on it (they belong to the place shown).
        assertEquals(listOf("open", "start"), calls.sorted())
        assertEquals(trackStartPlace(uetliberg), opened)
        assertEquals(listOf<Any?>("geo:47.37791,8.5403", start, null, false), asked)
    }
}
