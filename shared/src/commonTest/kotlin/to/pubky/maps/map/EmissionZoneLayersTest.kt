@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.map

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.routing.EmissionZoneMapCompliance
import to.pubky.maps.routing.EmissionZoneStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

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
                germanSticker = GermanSticker.Green,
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
        assertTrue(data.ready)
        assertEquals(listOf("osm:r1", "osm:r2"), data.activeZones.map { it.id })
    }

    @Test
    fun resolveEmissionZoneMapDataRefreshesAcrossHoursAndMidnightWhilePreservingUnchangedInstance() =
        runTest {
            val zones =
                EmissionZoneStore.parse(
                    "Z\tosm:timed\tCH\tTimed Zone\tlez\t\t5\t\t\t\t\t\tMo-Fr 07:00-20:00\t\t2026-12-31\tUBA\t2026-12-29\t\tEuro 5\t\n" +
                        "P\t8.50,47.30,8.60,47.40\t8.50,47.30;8.60,47.30;8.60,47.40;8.50,47.40;8.50,47.30\n" +
                        "Z\tosm:next\tCH\t2027 Zone\tlez\t\t5\t\t\t\t\t\t24/7\t2027-01-01\t\tUBA\t2026-12-29\t\tEuro 5\t\n" +
                        "P\t8.50,47.30,8.60,47.40\t8.50,47.30;8.60,47.30;8.60,47.40;8.50,47.40;8.50,47.30\n",
                )
            val euro4Diesel =
                VehicleProfile(
                    kind = VehicleKind.Car,
                    fuelOrPlug = "fuel:diesel",
                    emissionClass = EmissionClass.Euro4,
                )
            val work = Dispatchers.Unconfined

            // 06:59 CET (before 07:00) -> CheckOrNote (outside active hours), 2027 phase not yet active.
            val beforeOpen =
                resolveEmissionZoneMapData(
                    zones = zones,
                    vehicle = euro4Diesel,
                    clockInstant = Instant.parse("2026-12-28T05:59:00Z"),
                    previous = EmptyEmissionZoneMapData,
                    previousZones = null,
                    previousVehicle = null,
                    workDispatcher = work,
                )
            assertEquals(EmissionZoneMapCompliance.CheckOrNote, beforeOpen.detailsById["osm:timed"]?.compliance)
            assertEquals(listOf("osm:timed"), beforeOpen.activeZones.map { it.id })

            // 07:01 CET -> flips to Blocked.
            val afterOpen =
                resolveEmissionZoneMapData(
                    zones = zones,
                    vehicle = euro4Diesel,
                    clockInstant = Instant.parse("2026-12-28T06:01:00Z"),
                    previous = beforeOpen,
                    previousZones = zones,
                    previousVehicle = euro4Diesel,
                    workDispatcher = work,
                )
            assertEquals(EmissionZoneMapCompliance.Blocked, afterOpen.detailsById["osm:timed"]?.compliance)

            // 07:02 CET -> unchanged compliance preserves the exact EmissionZoneMapData instance.
            val oneMinuteLater =
                resolveEmissionZoneMapData(
                    zones = zones,
                    vehicle = euro4Diesel,
                    clockInstant = Instant.parse("2026-12-28T06:02:00Z"),
                    previous = afterOpen,
                    previousZones = zones,
                    previousVehicle = euro4Diesel,
                    workDispatcher = work,
                )
            assertTrue(oneMinuteLater === afterOpen)

            // 2027-01-01 00:01 CET -> 2026 phase expires and 2027 phase activates.
            val afterMidnight =
                resolveEmissionZoneMapData(
                    zones = zones,
                    vehicle = euro4Diesel,
                    clockInstant = Instant.parse("2026-12-31T23:01:00Z"),
                    previous = oneMinuteLater,
                    previousZones = zones,
                    previousVehicle = euro4Diesel,
                    workDispatcher = work,
                )
            assertEquals(listOf("osm:next"), afterMidnight.activeZones.map { it.id })
        }

    @Test
    fun electricAndHydrogenVehiclesOfferEmissionZonesLayerToggle() {
        val ev = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "socket:type2_combo", emissionClass = null)
        val hydrogen = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:hydrogen", emissionClass = null)
        val petrolNoClass = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:octane_95", emissionClass = null)
        val unknown = VehicleProfile.Default
        assertTrue(showsEmissionZonesToggle(ev))
        assertTrue(showsEmissionZonesToggle(hydrogen))
        assertFalse(showsEmissionZonesToggle(petrolNoClass))
        assertFalse(showsEmissionZonesToggle(unknown))
    }

    @Test
    fun emissionZoneMapDataSuppressesStuttgartOuterInnerNoteFromPassedZonesListWithoutStoreLoaded() {
        EmissionZoneStore.clearLoadedForTest()
        val zones =
            EmissionZoneStore.parse(
                "Z\tosm:r271888\tDE\tUmweltzone Stuttgart\tlez\t\t5\t\t\tde_green\t" +
                    "\t\t24/7\t\t\tTest\t2026-12-31\t\tOuter Euro 5+\n" +
                    "P\t9.0,48.65,9.3,48.88\t9.0,48.65;9.3,48.65;9.3,48.88;9.0,48.88\n" +
                    "Z\tde:stuttgart-kleine-umweltzone\tDE\tKleine Umweltzone Stuttgart\tlez\t\t" +
                    "6\t\t\tde_green\t\t\t24/7\t\t\tTest\t2026-12-31\t\tInner Euro 6+\n" +
                    "P\t9.1,48.74,9.25,48.84\t9.1,48.74;9.25,48.74;9.25,48.84;9.1,48.84\n",
            )
        val euro5Green =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro5,
                germanSticker = GermanSticker.Green,
            )
        val data =
            emissionZoneMapData(
                zones = zones,
                vehicle = euro5Green,
                nowAtPoint = { LocalDateTime(2026, 12, 31, 12, 0) },
            )
        assertEquals(EmissionZoneMapCompliance.Allowed, data.detailsById["osm:r271888"]?.compliance)
        assertEquals(EmissionZoneMapCompliance.Blocked, data.detailsById["de:stuttgart-kleine-umweltzone"]?.compliance)
    }
}
