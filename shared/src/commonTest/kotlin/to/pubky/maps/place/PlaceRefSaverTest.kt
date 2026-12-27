package to.pubky.maps.place

import androidx.compose.runtime.saveable.SaverScope
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * [PlaceRefSaver] preserves every field of [PlaceRef] (including event metadata, carried OSM
 * facts, plug-query flag, and link flags) while remaining compatible with older saved lists and
 * resilient to invalid restored values.
 */
class PlaceRefSaverTest {
    @Test
    fun fullPlaceRefRoundTripsThroughPlaceRefSaver() {
        val full =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/424242",
                name = "Zurich Meetup & Charger",
                point = GeoPoint(47.3769, 8.5417),
                osm = OsmId(OsmType.Node, 424242L),
                source = PlaceSource.Pinakes,
                zoom = 16.5,
                query = "charging station",
                offline = true,
                shortLinkUnfollowed = true,
                pointIsView = true,
                address = "Bahnhofstrasse 1, 8001 Zürich",
                category = "Charging station",
                locality = "Kreis 1, Zürich",
                description = "Line 1\nLine 2 = fast charger",
                overtureId = "ov-123",
                hasPubkyUri = false,
                event =
                    CardEvent(
                        startMillis = 1_800_000_000_000L,
                        endMillis = 1_800_010_800_000L,
                        allDay = true,
                        zone = "Europe/Zurich",
                        status = EventStatus.Postponed,
                        venue = "Hallenstadion",
                        organizer = EventOrganizer(name = "Bitcoin Switzerland", url = "https://example.org/org"),
                    ),
                facts =
                    linkedMapOf(
                        "amenity" to "charging_station",
                        "socket:type2" to "2",
                        "opening_hours" to "Mo-Fr 08:00-18:00, Sa 09:00-12:00",
                        "note" to "key=value\nwith, commas",
                    ),
                askedPlugs = true,
            )

        val saved = with(PlaceRefSaver) { SaverScope { true }.save(full) }
        val restored = PlaceRefSaver.restore(assertNotNull(saved))

        assertEquals(full, restored)
    }

    @Test
    fun nullAndEventVariantsRoundTripThroughPlaceRefSaver() {
        val nullSaved = with(PlaceRefSaver) { SaverScope { true }.save(null) }
        assertNull(nullSaved)

        val minimalEvent =
            PlaceRef(
                uri = "https://example.org/events/1",
                name = "No Organizer Event",
                point = GeoPoint(47.37, 8.54),
                osm = null,
                source = PlaceSource.Pinakes,
                event =
                    CardEvent(
                        startMillis = 1_800_000_000_000L,
                        endMillis = null,
                        allDay = false,
                        zone = null,
                        status = EventStatus.Cancelled,
                        venue = null,
                        organizer = null,
                    ),
            )
        val savedMinimal = with(PlaceRefSaver) { SaverScope { true }.save(minimalEvent) }
        assertEquals(minimalEvent, PlaceRefSaver.restore(assertNotNull(savedMinimal)))

        val urlOnlyOrganizer =
            minimalEvent.copy(
                event =
                    minimalEvent.event!!.copy(
                        status = EventStatus.MovedOnline,
                        organizer = EventOrganizer(name = null, url = "https://example.org/host"),
                    ),
            )
        val savedOrgUrl = with(PlaceRefSaver) { SaverScope { true }.save(urlOnlyOrganizer) }
        assertEquals(urlOnlyOrganizer, PlaceRefSaver.restore(assertNotNull(savedOrgUrl)))

        val standaloneFuel =
            PlaceRef(
                uri = "fuel:fr:75004002",
                name = "Intermarché Express",
                point = GeoPoint(48.854, 2.356),
                osm = null,
                source = PlaceSource.FuelPrice,
                address = "Boulevard Henri IV 18, Paris",
                category = "Petrol station",
                hasPubkyUri = false,
                facts = mapOf("amenity" to "fuel", "brand" to "Intermarché"),
            )
        val savedFuel = with(PlaceRefSaver) { SaverScope { true }.save(standaloneFuel) }
        assertEquals(standaloneFuel, PlaceRefSaver.restore(assertNotNull(savedFuel)))
    }

    @Test
    fun legacySavedListsAndCorruptPayloadsRestoreSafely() {
        val legacy10 =
            listOf<Any?>(
                "https://www.openstreetmap.org/node/1",
                "Old Café",
                47.37,
                8.54,
                OsmType.Node.name,
                1L,
                PlaceSource.Map.name,
                15.0,
                "Street 1",
                "Café",
            )
        val restored10 = assertNotNull(PlaceRefSaver.restore(legacy10))
        assertEquals("Old Café", restored10.name)
        assertEquals(true, restored10.hasPubkyUri)
        assertNull(restored10.event)
        assertEquals(emptyMap<String, String>(), restored10.facts)
        assertEquals(false, restored10.askedPlugs)

        val legacy14 =
            listOf<Any?>(
                "https://www.openstreetmap.org/way/2",
                "Legacy Bookshop",
                47.38,
                8.55,
                OsmType.Way.name,
                2L,
                PlaceSource.Pinakes.name,
                16.0,
                "Street 2",
                "Bookshop",
                "Kreis 1, Zürich",
                "Saved description",
                "ov-legacy",
                false,
            )
        val restored14 = assertNotNull(PlaceRefSaver.restore(legacy14))
        assertEquals("Kreis 1, Zürich", restored14.locality)
        assertEquals("Saved description", restored14.description)
        assertEquals("ov-legacy", restored14.overtureId)
        assertEquals(false, restored14.hasPubkyUri)
        assertNull(restored14.query)
        assertEquals(false, restored14.offline)
        assertEquals(false, restored14.shortLinkUnfollowed)
        assertEquals(false, restored14.pointIsView)
        assertNull(restored14.event)
        assertEquals(emptyMap<String, String>(), restored14.facts)
        assertEquals(false, restored14.askedPlugs)

        assertNull(PlaceRefSaver.restore(listOf<Any?>("too", "short")))
        assertNull(PlaceRefSaver.restore(List<Any?>(14) { null }))

        val corruptFields =
            listOf<Any?>(
                "geo:0,0",
                "Corrupt",
                Double.NaN,
                181.0,
                "UnknownOsmType",
                1L,
                "UnknownSource",
                Double.POSITIVE_INFINITY,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                false,
                false,
                false,
                true,
                1_800_000_000_000L,
                null,
                false,
                null,
                "UnknownEventStatus",
                null,
                null,
                null,
                listOf("amenity", "charging_station", 123, "bad", "dangling"),
            )
        val restoredCorrupt = assertNotNull(PlaceRefSaver.restore(corruptFields))
        assertNull(restoredCorrupt.point)
        assertNull(restoredCorrupt.osm)
        assertEquals(PlaceSource.Map, restoredCorrupt.source)
        assertNull(restoredCorrupt.zoom)
        assertEquals(true, restoredCorrupt.askedPlugs)
        assertEquals(EventStatus.Scheduled, restoredCorrupt.event?.status)
        assertEquals(mapOf("amenity" to "charging_station"), restoredCorrupt.facts)

        val eventWithoutStart =
            listOf<Any?>(
                "https://example.org/events/missing-start",
                "Broken Event",
                47.37,
                8.54,
                null,
                null,
                PlaceSource.Pinakes.name,
                null,
                null,
                null,
                null,
                null,
                null,
                true,
                null,
                false,
                false,
                false,
                false,
                null,
                1_800_010_800_000L,
                true,
                "Europe/Zurich",
                EventStatus.Cancelled.name,
                "Hallenstadion",
                "Org",
                "https://example.org/org",
                null,
            )
        val restoredMissingStart = assertNotNull(PlaceRefSaver.restore(eventWithoutStart))
        assertNull(restoredMissingStart.event)
    }
}
