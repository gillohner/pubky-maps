package to.pubky.maps.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VehicleProfileTest {
    @Test
    fun kindKeysRoundTrip() {
        for (kind in VehicleKind.entries) {
            assertEquals(kind, VehicleKind.fromKey(kind.key))
        }
        assertNull(VehicleKind.fromKey("submarine"))
    }

    @Test
    fun plugKeyAndFuelKeySeparateSocketsFromFuels() {
        val ccs = VehicleProfile(fuelOrPlug = "socket:type2_combo")
        assertEquals("type2_combo", ccs.plugKey())
        assertNull(ccs.fuelKey())

        val diesel = VehicleProfile(fuelOrPlug = "fuel:diesel")
        assertNull(diesel.plugKey())
        assertEquals("fuel:diesel", diesel.fuelKey())

        val unknown = VehicleProfile(fuelOrPlug = "socket:unknown_plug")
        assertNull(unknown.plugKey())
        assertNull(unknown.fuelKey())
    }

    @Test
    fun sanitizedDropsInvalidDimensionsAndUnknownFuelOrPlug() {
        val dirty =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                heightMeters = Double.NaN,
                widthMeters = 9.0,
                lengthMeters = 0.2,
                weightTonnes = Double.POSITIVE_INFINITY,
                fuelOrPlug = "fuel:nuclear",
                avoidTolls = true,
            )
        val clean = dirty.sanitized()
        assertEquals(VehicleKind.Motorhome, clean.kind)
        assertNull(clean.heightMeters)
        assertNull(clean.widthMeters)
        assertNull(clean.lengthMeters)
        assertNull(clean.weightTonnes)
        assertNull(clean.fuelOrPlug)
        assertTrue(clean.avoidTolls)
    }

    @Test
    fun dimensionsFormatAndParseInMetricAndImperial() {
        assertEquals("3.2 m", formatVehicleDimension(3.2, VehicleDimension.Height, DistanceUnit.Kilometres))
        assertEquals("2.35 m", formatVehicleDimension(2.35, VehicleDimension.Width, DistanceUnit.Kilometres))
        assertEquals("3.5 t", formatVehicleDimension(3.5, VehicleDimension.Weight, DistanceUnit.Kilometres))
        assertEquals("3.44 t", formatVehicleDimension(3.44, VehicleDimension.Weight, DistanceUnit.Kilometres))
        assertEquals("3.44 t", formatVehicleDimension(3.44, VehicleDimension.Weight, DistanceUnit.MilesYards))
        assertEquals("3.45 t", formatVehicleDimension(3.444, VehicleDimension.Weight, DistanceUnit.Kilometres))
        assertEquals(
            "In metres (0.5–10). Leave blank to clear.",
            vehicleDimensionRangeHint(VehicleDimension.Height, DistanceUnit.Kilometres),
        )
        assertEquals(
            "In tonnes (0.1–100). Leave blank to clear.",
            vehicleDimensionRangeHint(VehicleDimension.Weight, DistanceUnit.Kilometres),
        )

        // US imperial converts metres -> feet and metric tonnes -> short tons without rounding down.
        assertEquals("10.5 ft", formatVehicleDimension(3.2, VehicleDimension.Height, DistanceUnit.MilesFeet))
        assertEquals("11.4 ft", formatVehicleDimension(3.45, VehicleDimension.Height, DistanceUnit.MilesFeet))
        assertEquals("11.4 ft", formatVehicleDimension(3.45, VehicleDimension.Height, DistanceUnit.MilesYards))
        assertEquals("3.9 tons", formatVehicleDimension(3.5, VehicleDimension.Weight, DistanceUnit.MilesFeet))
        assertEquals("3.8 tons", formatVehicleDimension(3.4, VehicleDimension.Weight, DistanceUnit.MilesFeet))
        val elevenFeet =
            assertIs<ParseDimensionResult.Valid>(parseVehicleDimension("11", VehicleDimension.Height, DistanceUnit.MilesFeet))
        assertEquals("11 ft", formatVehicleDimension(elevenFeet.canonicalValue, VehicleDimension.Height, DistanceUnit.MilesFeet))
        val threeEightTons =
            assertIs<ParseDimensionResult.Valid>(parseVehicleDimension("3.8", VehicleDimension.Weight, DistanceUnit.MilesFeet))
        assertEquals("3.8 tons", formatVehicleDimension(threeEightTons.canonicalValue, VehicleDimension.Weight, DistanceUnit.MilesFeet))
        assertEquals(
            "In feet (1.7–32.8). Leave blank to clear.",
            vehicleDimensionRangeHint(VehicleDimension.Height, DistanceUnit.MilesFeet),
        )
        assertEquals(
            "In short tons (0.2–110.2). Leave blank to clear.",
            vehicleDimensionRangeHint(VehicleDimension.Weight, DistanceUnit.MilesFeet),
        )
        // Advertised imperial boundary values themselves parse validly without rounding rejection.
        assertIs<ParseDimensionResult.Valid>(parseVehicleDimension("1.7", VehicleDimension.Height, DistanceUnit.MilesFeet))
        assertIs<ParseDimensionResult.Valid>(parseVehicleDimension("32.8", VehicleDimension.Height, DistanceUnit.MilesFeet))
        assertIs<ParseDimensionResult.Valid>(parseVehicleDimension("0.2", VehicleDimension.Weight, DistanceUnit.MilesFeet))
        assertIs<ParseDimensionResult.Valid>(parseVehicleDimension("110.2", VehicleDimension.Weight, DistanceUnit.MilesFeet))
        val invalidImperial =
            assertIs<ParseDimensionResult.Invalid>(parseVehicleDimension("1.6", VehicleDimension.Height, DistanceUnit.MilesFeet))
        assertEquals("Enter between 1.7 ft and 32.8 ft", invalidImperial.reason)

        // Parsing accepts blank (clear), comma or dot decimals, and imperial inputs.
        assertIs<ParseDimensionResult.Cleared>(parseVehicleDimension("  ", VehicleDimension.Height, DistanceUnit.Kilometres))
        val comma = assertIs<ParseDimensionResult.Valid>(parseVehicleDimension("3,2", VehicleDimension.Height, DistanceUnit.Kilometres))
        assertEquals(3.2, comma.canonicalValue, 0.001)

        val feet = assertIs<ParseDimensionResult.Valid>(parseVehicleDimension("10.5", VehicleDimension.Height, DistanceUnit.MilesFeet))
        assertEquals(3.2, feet.canonicalValue, 0.01)

        assertIs<ParseDimensionResult.Invalid>(parseVehicleDimension("abc", VehicleDimension.Height, DistanceUnit.Kilometres))
        assertIs<ParseDimensionResult.Invalid>(parseVehicleDimension("50", VehicleDimension.Height, DistanceUnit.Kilometres))
    }

    @Test
    fun settingsSummaryAndAvoidPhraseCoverOptionsUniformly() {
        val defaults = VehicleProfile.Default
        assertTrue(defaults.isDefault)
        assertFalse(defaults.hasRoutingOptions)
        assertEquals("Car", vehicleSettingsSummary(defaults))

        val motorhome =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                heightMeters = 3.2,
                widthMeters = 2.3,
                fuelOrPlug = "fuel:diesel",
                avoidTolls = true,
                avoidFerries = true,
            )
        assertTrue(motorhome.hasRoutingOptions)
        assertEquals("Motorhome · 3.2 m high · 2.3 m wide · Diesel · Avoids tolls and ferries", vehicleSettingsSummary(motorhome))
        assertEquals(
            "Avoids tolls, ferries and motorways",
            avoidPhrase(VehicleProfile(avoidTolls = true, avoidFerries = true, avoidMotorways = true)),
        )
    }

    @Test
    fun boundaryCanonicalValuesDisplayAndPrefillInsideAcceptedRangeAcrossUnits() {
        assertEquals("32.8 ft", formatVehicleDimension(10.0, VehicleDimension.Height, DistanceUnit.MilesFeet))
        assertEquals("16.4 ft", formatVehicleDimension(5.0, VehicleDimension.Width, DistanceUnit.MilesFeet))
        assertEquals("98.4 ft", formatVehicleDimension(30.0, VehicleDimension.Length, DistanceUnit.MilesFeet))
        assertEquals("110.2 tons", formatVehicleDimension(100.0, VehicleDimension.Weight, DistanceUnit.MilesFeet))
        assertEquals("100 t", formatVehicleDimension(100.0, VehicleDimension.Weight, DistanceUnit.MilesYards))

        for (dimension in VehicleDimension.entries) {
            for (unit in DistanceUnit.entries) {
                val minPrefill = editVehicleDimensionText(dimension.minCanonical, dimension, unit)
                assertIs<ParseDimensionResult.Valid>(
                    parseVehicleDimension(minPrefill, dimension, unit),
                    "min prefill '$minPrefill' rejected for $dimension in $unit",
                )
                val maxPrefill = editVehicleDimensionText(dimension.maxCanonical, dimension, unit)
                assertIs<ParseDimensionResult.Valid>(
                    parseVehicleDimension(maxPrefill, dimension, unit),
                    "max prefill '$maxPrefill' rejected for $dimension in $unit",
                )
            }
        }

        // Unsanitized values above maxCanonical are not silently clamped down to the edit ceiling.
        assertEquals("39.4 ft", formatVehicleDimension(12.0, VehicleDimension.Height, DistanceUnit.MilesFeet))
    }

    @Test
    fun withoutAvoidsPhraseAndRoutingProfileNormalizeAllCombinations() {
        assertEquals("", withoutAvoidsPhrase(VehicleProfile.Default))
        assertEquals("without tolls", withoutAvoidsPhrase(VehicleProfile(avoidTolls = true)))
        assertEquals("without ferries", withoutAvoidsPhrase(VehicleProfile(avoidFerries = true)))
        assertEquals("without motorways", withoutAvoidsPhrase(VehicleProfile(avoidMotorways = true)))
        assertEquals("without tolls or ferries", withoutAvoidsPhrase(VehicleProfile(avoidTolls = true, avoidFerries = true)))
        assertEquals("without tolls or motorways", withoutAvoidsPhrase(VehicleProfile(avoidTolls = true, avoidMotorways = true)))
        assertEquals("without ferries or motorways", withoutAvoidsPhrase(VehicleProfile(avoidFerries = true, avoidMotorways = true)))
        assertEquals(
            "without tolls, ferries or motorways",
            withoutAvoidsPhrase(VehicleProfile(avoidTolls = true, avoidFerries = true, avoidMotorways = true)),
        )

        val motorhome =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                heightMeters = 3.2,
                weightTonnes = 4.2,
                fuelOrPlug = "fuel:diesel",
                avoidTolls = true,
                avoidMotorways = true,
            )
        assertEquals(
            VehicleProfile(kind = VehicleKind.Car, heightMeters = 3.2, weightTonnes = 4.2),
            motorhome.withoutAvoidsForRouting(),
        )
        assertEquals(
            VehicleProfile.Default,
            VehicleProfile(kind = VehicleKind.Van, fuelOrPlug = "socket:type2", avoidTolls = true).withoutAvoidsForRouting(),
        )
    }

    @Test
    fun emissionClassAndStickersRoundTripAndInferCritAir() {
        for (e in EmissionClass.entries) {
            assertEquals(e, EmissionClass.fromKey(e.key))
        }
        for (s in VehicleSticker.entries) {
            assertEquals(s, VehicleSticker.fromKey(s.key))
        }
        val euro4Diesel =
            VehicleProfile(
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro4,
                stickers = setOf(VehicleSticker.GermanGreen, VehicleSticker.CritAir3),
            )
        assertTrue(euro4Diesel.isDiesel())
        assertFalse(euro4Diesel.isElectricOrHydrogen())
        assertEquals(3, euro4Diesel.bestCritAirLevel())
        assertEquals(3, euro4Diesel.inferredMinCritAirLevel())
        assertEquals("Car · Diesel · Euro 4 · Green sticker, Crit'Air 3", vehicleSettingsSummary(euro4Diesel))

        val euro5Diesel = VehicleProfile(fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro5)
        assertEquals(2, euro5Diesel.inferredMinCritAirLevel())

        val ev = VehicleProfile(fuelOrPlug = "socket:type2_combo")
        assertTrue(ev.isElectricOrHydrogen())
        assertEquals(0, ev.inferredMinCritAirLevel())

        val petrol87 = VehicleProfile(fuelOrPlug = "fuel:octane_87", emissionClass = EmissionClass.Euro5)
        assertTrue(petrol87.isPetrol())
        assertFalse(petrol87.isDiesel())
        assertEquals(1, petrol87.inferredMinCritAirLevel())

        // Routing-only profile strips emission class and stickers so Valhalla never receives them.
        assertEquals(VehicleProfile.Default, euro4Diesel.withoutAvoidsForRouting())
    }

    @Test
    fun sameAvoidsAsComparesOnlyAvoidFlags() {
        val tollsOnly = VehicleProfile(avoidTolls = true)
        val tollsAndSize = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, fuelOrPlug = "fuel:diesel", avoidTolls = true)
        val motorwaysOnly = VehicleProfile(avoidMotorways = true)
        val tollsAndFerries = VehicleProfile(avoidTolls = true, avoidFerries = true)

        assertTrue(tollsOnly.sameAvoidsAs(tollsAndSize))
        assertTrue(VehicleProfile.Default.sameAvoidsAs(VehicleProfile(heightMeters = 3.2)))
        assertFalse(tollsOnly.sameAvoidsAs(motorwaysOnly))
        assertFalse(tollsOnly.sameAvoidsAs(tollsAndFerries))
        assertFalse(tollsOnly.sameAvoidsAs(VehicleProfile.Default))
        assertFalse(tollsOnly.sameAvoidsAs(null))
    }
}
