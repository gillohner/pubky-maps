package to.pubky.maps.map

import kotlinx.datetime.LocalDateTime
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.VehicleSticker
import to.pubky.maps.routing.EmissionZoneMapCompliance
import to.pubky.maps.routing.EmissionZoneStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EmissionZoneLayersTest {
    private val weekdayMorning = LocalDateTime(2026, 12, 28, 10, 0)

    @Test
    fun buildsClosedPolygonsWithHolesAndPrioritizesStrictestZoneOnTap() {
        val raw =
            "Z\tosm:r1\tDE\tOuter Allowed Zone\tlez\t\t3\t\t\t\t\t\t24/7\t\t\tUBA\t2026-12-29\thttps://example.org/1\tEuro 3\t\n" +
                "P\t11.4,48.0,11.7,48.3\t11.4,48.0;11.7,48.0;11.7,48.3;11.4,48.3\n" +
                "H\t11.5,48.1;11.6,48.1;11.6,48.2;11.5,48.2;11.5,48.1\n" +
                "Z\tosm:r2\tDE\tInner Blocked Zone\tlez\t\t5\t\t\tde_green\t\t\t24/7\t\t\t" +
                "UBA\t2026-12-29\thttps://example.org/2\tEuro 5\t\n" +
                "P\t11.5,48.1,11.6,48.2\t11.5,48.1;11.6,48.1;11.6,48.2;11.5,48.2;11.5,48.1\n" +
                "Z\tosm:r3\tFR\tFuture 2027 Zone\tlez\t\t6\t\t\t\t\t\t24/7\t2027-01-01\t\t" +
                "BNZFE\t2026-12-29\t\tFuture\t\n" +
                "P\t2.2,48.8,2.4,48.9\t2.2,48.8;2.4,48.8;2.4,48.9;2.2,48.9;2.2,48.8\n"
        val zones = EmissionZoneStore.parse(raw)
        val euro4Diesel =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro4,
                stickers = setOf(VehicleSticker.GermanGreen),
            )

        val data = emissionZoneMapData(zones, euro4Diesel) { weekdayMorning }
        // Future 2027 zone is omitted in Dec 2026; remaining two active zones emit 2 features.
        assertEquals(2, data.features.features.size)
        assertEquals(setOf("osm:r1", "osm:r2"), data.detailsById.keys)

        val outerFeat = data.features.features.first { tapKeyOf(it.properties) == "osm:r1" }
        // Unclosed outer ring in source is closed to 5 positions, and hole ring is preserved.
        assertEquals(2, outerFeat.geometry.coordinates.size)
        assertEquals(5, outerFeat.geometry.coordinates[0].size)
        assertEquals(Position(11.4f.toDouble(), 48.0f.toDouble()), outerFeat.geometry.coordinates[0].first())
        assertEquals(Position(11.4f.toDouble(), 48.0f.toDouble()), outerFeat.geometry.coordinates[0].last())

        assertEquals(EmissionZoneMapCompliance.Allowed, data.detailsById.getValue("osm:r1").compliance)
        assertEquals(EmissionZoneMapCompliance.Blocked, data.detailsById.getValue("osm:r2").compliance)

        // When both zones are returned for a tap, Blocked wins over Allowed regardless of list order.
        val innerFeat = data.features.features.first { tapKeyOf(it.properties) == "osm:r2" }
        val picked = pickTappedEmissionZone(listOf(outerFeat.properties, innerFeat.properties), data.detailsById)
        assertTrue(picked?.zone?.id == "osm:r2")
    }
}
