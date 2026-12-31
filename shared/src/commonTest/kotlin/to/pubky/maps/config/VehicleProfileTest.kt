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
        assertEquals(
            "Motorhome\u00A0· 3.2 m high\u00A0· 2.3 m wide\u00A0· Diesel\u00A0· Avoids tolls and ferries",
            vehicleSettingsSummary(motorhome),
        )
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
    fun emissionClassStickersAndSuggestionsRoundTrip() {
        for (e in EmissionClass.entries) {
            assertEquals(e, EmissionClass.fromKey(e.key))
        }
        for (s in GermanSticker.entries) {
            assertEquals(s, GermanSticker.fromKey(s.key))
        }
        for (c in CritAirSticker.entries) {
            assertEquals(c, CritAirSticker.fromKey(c.key))
        }
        for (d in SpanishDgtLabel.entries) {
            assertEquals(d, SpanishDgtLabel.fromKey(d.key))
        }
        for (p in GermanPlate.entries) {
            assertEquals(p, GermanPlate.fromKey(p.key))
        }
        for (z in RegisteredCityZone.entries) {
            assertEquals(z, RegisteredCityZone.fromKey(z.key))
        }

        val euro4Diesel =
            VehicleProfile(
                fuelOrPlug = "fuel:diesel",
                firstRegistrationYear = 2008,
                emissionClass = EmissionClass.Euro4,
                germanSticker = GermanSticker.Green,
                critAirSticker = CritAirSticker.CritAir3,
                spanishDgtLabel = SpanishDgtLabel.B,
            )
        assertTrue(euro4Diesel.isDiesel())
        assertFalse(euro4Diesel.isElectricOrHydrogen())
        assertEquals(3, euro4Diesel.bestCritAirLevel())
        assertEquals(3, euro4Diesel.inferredMinCritAirLevel())
        assertEquals(GermanSticker.Green, euro4Diesel.suggestedGermanSticker())
        assertEquals(SpanishDgtLabel.B, euro4Diesel.suggestedSpanishDgtLabel())
        assertEquals(
            "Car\u00A0· Diesel\u00A0· Euro 4\u00A0· Green sticker\u00A0· Crit'Air 3\u00A0· DGT B",
            vehicleSettingsSummary(euro4Diesel),
        )

        val euro5Diesel = VehicleProfile(fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro5)
        assertEquals(2, euro5Diesel.inferredMinCritAirLevel())

        // inferredMinCritAirLevel() reads only picked fuel/plug and emissionClass, never unconfirmed registration year.
        val dieselYearOnly = VehicleProfile(fuelOrPlug = "fuel:diesel", firstRegistrationYear = 2008)
        assertNull(dieselYearOnly.inferredMinCritAirLevel())
        assertEquals(CritAirSticker.CritAir3, dieselYearOnly.suggestedCritAirSticker())

        val ev = VehicleProfile(fuelOrPlug = "socket:type2_combo")
        assertTrue(ev.isElectricOrHydrogen())
        assertEquals(0, ev.inferredMinCritAirLevel())
        assertEquals(GermanSticker.Green, ev.suggestedGermanSticker())
        assertEquals(SpanishDgtLabel.Zero, ev.suggestedSpanishDgtLabel())

        val petrol87 = VehicleProfile(fuelOrPlug = "fuel:octane_87", emissionClass = EmissionClass.Euro5)
        assertTrue(petrol87.isPetrol())
        assertFalse(petrol87.isDiesel())
        assertEquals(1, petrol87.inferredMinCritAirLevel())

        // Gas (LPG/CNG/LNG) with unknown Euro class and unknown/pre-1993 year never defaults to ECO.
        val lpgUnknown = VehicleProfile(fuelOrPlug = "fuel:lpg")
        assertNull(lpgUnknown.suggestedSpanishDgtLabel())
        val lpgPreEuro = VehicleProfile(fuelOrPlug = "fuel:lpg", firstRegistrationYear = 1990)
        assertEquals(SpanishDgtLabel.None, lpgPreEuro.suggestedSpanishDgtLabel())
        val lpgEuro4With2008 = VehicleProfile(fuelOrPlug = "fuel:lpg", firstRegistrationYear = 2008, emissionClass = EmissionClass.Euro4)
        assertEquals(SpanishDgtLabel.Eco, lpgEuro4With2008.suggestedSpanishDgtLabel())
        assertNull(VehicleProfile(fuelOrPlug = "fuel:lpg", emissionClass = EmissionClass.Euro4).suggestedSpanishDgtLabel())

        // Routing-only profile strips all emission, plate, country, sticker, and city registration fields.
        val full =
            euro4Diesel.copy(
                particleFilter = true,
                registrationCountry = "DE",
                germanPlate = GermanPlate.Historic,
                germanAnnex3Exempt = true,
                registeredZones = setOf(RegisteredCityZone.Brussels, RegisteredCityZone.London),
            )
        assertEquals(VehicleProfile.Default, full.withoutAvoidsForRouting())
    }

    @Test
    fun displaySuggestionsAreComputedWithoutStoringOrOverwritingPickedFields() {
        val year2004Diesel = VehicleProfile(fuelOrPlug = "fuel:diesel", firstRegistrationYear = 2004)
        assertNull(year2004Diesel.emissionClass)
        assertNull(year2004Diesel.germanSticker)
        assertNull(year2004Diesel.critAirSticker)
        assertNull(year2004Diesel.spanishDgtLabel)
        assertEquals(EmissionClass.Euro3, year2004Diesel.suggestedEmissionClass())
        assertEquals(GermanSticker.Yellow, year2004Diesel.suggestedGermanSticker())
        assertEquals(CritAirSticker.CritAir4, year2004Diesel.suggestedCritAirSticker())
        assertEquals(SpanishDgtLabel.None, year2004Diesel.suggestedSpanishDgtLabel())

        // Adding particle filter upgrades displayed German sticker suggestion without touching stored stickers.
        val withFilter = year2004Diesel.copy(particleFilter = true)
        assertNull(withFilter.germanSticker)
        assertEquals(GermanSticker.Green, withFilter.suggestedGermanSticker())

        // German E plate suggests DE for display and suppresses German sticker suggestion without mutating stored fields.
        val evWithEPlate = VehicleProfile(fuelOrPlug = "socket:type2_combo", germanPlate = GermanPlate.Electric)
        assertNull(evWithEPlate.registrationCountry)
        assertNull(evWithEPlate.germanSticker)
        assertEquals("DE", evWithEPlate.suggestedRegistrationCountry())
        assertTrue(evWithEPlate.hasGermanStickerExemption())
        assertNull(evWithEPlate.suggestedGermanSticker())
        assertEquals(CritAirSticker.CritAir0, evWithEPlate.suggestedCritAirSticker())
        assertEquals(SpanishDgtLabel.Zero, evWithEPlate.suggestedSpanishDgtLabel())
    }

    @Test
    fun parsesRegistrationYearAndNormalizesCountries() {
        assertEquals(ParseYearResult.Cleared, parseFirstRegistrationYear("  "))
        assertEquals(ParseYearResult.Valid(2018), parseFirstRegistrationYear("2018"))
        assertTrue(parseFirstRegistrationYear("99") is ParseYearResult.Invalid)
        assertTrue(parseFirstRegistrationYear("1899") is ParseYearResult.Invalid)
        assertTrue(parseFirstRegistrationYear("2036") is ParseYearResult.Invalid)
        assertTrue(parseFirstRegistrationYear("abcd") is ParseYearResult.Invalid)

        val dirty =
            VehicleProfile(
                firstRegistrationYear = 1800,
                registrationCountry = " de ",
            ).sanitized()
        assertNull(dirty.firstRegistrationYear)
        assertEquals("DE", dirty.registrationCountry)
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

    @Test
    fun spanishDgtSuggestionChecksBothRegistrationYearAndEuroClassAndCarKind() {
        // Point 3: 2010 diesel marked Euro 6 disagrees with DGT's Sep 2015 diesel C rule -> null.
        val diesel2010Euro6 =
            VehicleProfile(
                fuelOrPlug = "fuel:diesel",
                firstRegistrationYear = 2010,
                emissionClass = EmissionClass.Euro6,
            )
        assertNull(diesel2010Euro6.suggestedSpanishDgtLabel())

        // Ambiguous 2015 diesel without Euro class -> null; 2015 Euro 5 -> B; 2015 Euro 6 -> C; 2016 Euro 5 -> null.
        assertNull(VehicleProfile(fuelOrPlug = "fuel:diesel", firstRegistrationYear = 2015).suggestedSpanishDgtLabel())
        assertEquals(
            SpanishDgtLabel.B,
            VehicleProfile(fuelOrPlug = "fuel:diesel", firstRegistrationYear = 2015, emissionClass = EmissionClass.Euro5)
                .suggestedSpanishDgtLabel(),
        )
        assertEquals(
            SpanishDgtLabel.C,
            VehicleProfile(fuelOrPlug = "fuel:diesel", firstRegistrationYear = 2015, emissionClass = EmissionClass.Euro6)
                .suggestedSpanishDgtLabel(),
        )
        assertNull(
            VehicleProfile(fuelOrPlug = "fuel:diesel", firstRegistrationYear = 2016, emissionClass = EmissionClass.Euro5)
                .suggestedSpanishDgtLabel(),
        )

        // Petrol 2004 marked Euro 4 disagrees with DGT's Jan 2006 petrol C rule -> null; 2006 Euro 4 -> C; 2004 Euro 3 -> B.
        assertNull(
            VehicleProfile(fuelOrPlug = "fuel:octane_95", firstRegistrationYear = 2004, emissionClass = EmissionClass.Euro4)
                .suggestedSpanishDgtLabel(),
        )
        assertEquals(
            SpanishDgtLabel.C,
            VehicleProfile(fuelOrPlug = "fuel:octane_95", firstRegistrationYear = 2006, emissionClass = EmissionClass.Euro4)
                .suggestedSpanishDgtLabel(),
        )
        assertEquals(
            SpanishDgtLabel.B,
            VehicleProfile(fuelOrPlug = "fuel:octane_95", firstRegistrationYear = 2004, emissionClass = EmissionClass.Euro3)
                .suggestedSpanishDgtLabel(),
        )

        // Other vehicle classes and heavy vehicles (> 3.5 t) differ -> null for combustion/gas, Zero for EV/H2.
        assertNull(
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                fuelOrPlug = "fuel:diesel",
                firstRegistrationYear = 2018,
                emissionClass = EmissionClass.Euro6,
            ).suggestedSpanishDgtLabel(),
        )
        assertNull(
            VehicleProfile(
                kind = VehicleKind.Van,
                fuelOrPlug = "fuel:diesel",
                firstRegistrationYear = 2018,
                emissionClass = EmissionClass.Euro6,
            ).suggestedSpanishDgtLabel(),
        )
        assertNull(
            VehicleProfile(
                kind = VehicleKind.Car,
                weightTonnes = 4.2,
                fuelOrPlug = "fuel:diesel",
                firstRegistrationYear = 2018,
                emissionClass = EmissionClass.Euro6,
            ).suggestedSpanishDgtLabel(),
        )
        assertEquals(
            SpanishDgtLabel.Zero,
            VehicleProfile(kind = VehicleKind.Van, weightTonnes = 4.2, fuelOrPlug = "socket:type2_combo").suggestedSpanishDgtLabel(),
        )
    }
}
