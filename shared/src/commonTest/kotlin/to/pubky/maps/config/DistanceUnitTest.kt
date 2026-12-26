package to.pubky.maps.config

import org.maplibre.compose.overlay.ScaleBarMeasure
import to.pubky.maps.map.scaleBarMeasures
import kotlin.test.Test
import kotlin.test.assertEquals

class DistanceUnitTest {
    @Test
    fun automaticFollowsPhoneRegionAndMilesRespectsUkYards() {
        assertEquals(DistanceUnit.Kilometres, DistanceChoice.Automatic.resolve(DistanceUnit.Kilometres))
        assertEquals(DistanceUnit.MilesFeet, DistanceChoice.Automatic.resolve(DistanceUnit.MilesFeet))
        assertEquals(DistanceUnit.MilesYards, DistanceChoice.Automatic.resolve(DistanceUnit.MilesYards))

        assertEquals(DistanceUnit.Kilometres, DistanceChoice.Kilometres.resolve(DistanceUnit.MilesFeet))
        assertEquals(DistanceUnit.Kilometres, DistanceChoice.Kilometres.resolve(DistanceUnit.MilesYards))

        assertEquals(DistanceUnit.MilesFeet, DistanceChoice.Miles.resolve(DistanceUnit.Kilometres))
        assertEquals(DistanceUnit.MilesFeet, DistanceChoice.Miles.resolve(DistanceUnit.MilesFeet))
        assertEquals(DistanceUnit.MilesYards, DistanceChoice.Miles.resolve(DistanceUnit.MilesYards))
    }

    @Test
    fun rowSummaryDescribesActiveAutomaticRegion() {
        assertEquals("Automatic (Kilometres)", DistanceChoice.Automatic.rowSummary(DistanceUnit.Kilometres))
        assertEquals("Automatic (Miles, feet)", DistanceChoice.Automatic.rowSummary(DistanceUnit.MilesFeet))
        assertEquals("Automatic (Miles, yards)", DistanceChoice.Automatic.rowSummary(DistanceUnit.MilesYards))
        assertEquals("Kilometres", DistanceChoice.Kilometres.rowSummary(DistanceUnit.MilesFeet))
        assertEquals("Miles", DistanceChoice.Miles.rowSummary(DistanceUnit.Kilometres))
    }

    @Test
    fun regionFallbackMatchesUsUkAndMetricCountries() {
        for (us in listOf("US", "PR", "VI", "LR", "us")) {
            assertEquals(DistanceUnit.MilesFeet, distanceUnitForRegion(us), us)
        }
        for (uk in listOf("GB", "IM", "JE", "MM", "gb")) {
            assertEquals(DistanceUnit.MilesYards, distanceUnitForRegion(uk), uk)
        }
        for (metric in listOf("CH", "DE", "JP", "BR", "KE", "AE", "TH", "AU", "CA", null)) {
            assertEquals(DistanceUnit.Kilometres, distanceUnitForRegion(metric), "$metric")
        }
    }

    @Test
    fun formatsWrittenDistancesInKilometresMilesFeetAndMilesYards() {
        assertEquals("0 m", formatDistanceIn(3.0, DistanceUnit.Kilometres))
        assertEquals("350 m", formatDistanceIn(347.0, DistanceUnit.Kilometres))
        assertEquals("1 km", formatDistanceIn(998.0, DistanceUnit.Kilometres))
        assertEquals("1.2 km", formatDistanceIn(1_240.0, DistanceUnit.Kilometres))
        assertEquals("10 km", formatDistanceIn(9_960.0, DistanceUnit.Kilometres))

        assertEquals("20 ft", formatDistanceIn(5.0, DistanceUnit.MilesFeet))
        assertEquals("330 ft", formatDistanceIn(100.0, DistanceUnit.MilesFeet))
        assertEquals("500 ft", formatDistanceIn(152.0, DistanceUnit.MilesFeet))
        assertEquals("0.1 mi", formatDistanceIn(161.0, DistanceUnit.MilesFeet))
        assertEquals("0.5 mi", formatDistanceIn(790.0, DistanceUnit.MilesFeet))
        assertEquals("1 mi", formatDistanceIn(1_609.0, DistanceUnit.MilesFeet))
        assertEquals("1.2 mi", formatDistanceIn(1_931.0, DistanceUnit.MilesFeet))
        assertEquals("10 mi", formatDistanceIn(16_100.0, DistanceUnit.MilesFeet))

        assertEquals("10 yd", formatDistanceIn(5.0, DistanceUnit.MilesYards))
        assertEquals("110 yd", formatDistanceIn(100.0, DistanceUnit.MilesYards))
        assertEquals("170 yd", formatDistanceIn(152.0, DistanceUnit.MilesYards))
        assertEquals("0.1 mi", formatDistanceIn(161.0, DistanceUnit.MilesYards))
        assertEquals("0.5 mi", formatDistanceIn(790.0, DistanceUnit.MilesYards))
        assertEquals("1 mi", formatDistanceIn(1_609.0, DistanceUnit.MilesYards))
        assertEquals("10 mi", formatDistanceIn(16_100.0, DistanceUnit.MilesYards))
    }

    @Test
    fun formatsSpokenDistancesInMetricAndImperialUnits() {
        assertEquals("50 meters", spokenDistanceIn(20.0, DistanceUnit.Kilometres))
        assertEquals("450 meters", spokenDistanceIn(430.0, DistanceUnit.Kilometres))
        assertEquals("1 kilometer", spokenDistanceIn(980.0, DistanceUnit.Kilometres))
        assertEquals("1.2 kilometers", spokenDistanceIn(1_240.0, DistanceUnit.Kilometres))
        assertEquals("12 kilometers", spokenDistanceIn(12_400.0, DistanceUnit.Kilometres))

        assertEquals("50 feet", spokenDistanceIn(10.0, DistanceUnit.MilesFeet))
        assertEquals("450 feet", spokenDistanceIn(137.0, DistanceUnit.MilesFeet))
        assertEquals("500 feet", spokenDistanceIn(152.0, DistanceUnit.MilesFeet))
        assertEquals("0.1 miles", spokenDistanceIn(161.0, DistanceUnit.MilesFeet))
        assertEquals("1 mile", spokenDistanceIn(1_609.0, DistanceUnit.MilesFeet))
        assertEquals("1.2 miles", spokenDistanceIn(1_931.0, DistanceUnit.MilesFeet))
        assertEquals("10 miles", spokenDistanceIn(16_100.0, DistanceUnit.MilesFeet))

        assertEquals("50 yards", spokenDistanceIn(20.0, DistanceUnit.MilesYards))
        assertEquals("150 yards", spokenDistanceIn(140.0, DistanceUnit.MilesYards))
        assertEquals("0.1 miles", spokenDistanceIn(161.0, DistanceUnit.MilesYards))
        assertEquals("1 mile", spokenDistanceIn(1_609.0, DistanceUnit.MilesYards))
        assertEquals("1.2 miles", spokenDistanceIn(1_931.0, DistanceUnit.MilesYards))
    }

    @Test
    fun formatsElevationsAndStepDistancesAndScaleBarMeasures() {
        assertEquals(612 to "m", elevationValueAndUnit(611.6, DistanceUnit.Kilometres))
        assertEquals(2007 to "ft", elevationValueAndUnit(611.6, DistanceUnit.MilesFeet))
        assertEquals(2007 to "ft", elevationValueAndUnit(611.6, DistanceUnit.MilesYards))

        assertEquals("8 m", formatStepDistanceIn(8.0, DistanceUnit.Kilometres))
        assertEquals("26 ft", formatStepDistanceIn(8.0, DistanceUnit.MilesFeet))
        assertEquals("9 yd", formatStepDistanceIn(8.0, DistanceUnit.MilesYards))

        assertEquals(ScaleBarMeasure.Metric, scaleBarMeasures(DistanceUnit.Kilometres).primary)
        assertEquals(ScaleBarMeasure.FeetAndMiles, scaleBarMeasures(DistanceUnit.MilesFeet).primary)
        assertEquals(ScaleBarMeasure.YardsAndMiles, scaleBarMeasures(DistanceUnit.MilesYards).primary)
    }
}
