package to.pubky.maps.config

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidDistanceUnitTest {
    @Test
    fun resolvesPhoneLocaleMeasurementSystems() {
        assertEquals(DistanceUnit.MilesFeet, distanceUnitForLocale(Locale.US))
        assertEquals(DistanceUnit.MilesYards, distanceUnitForLocale(Locale.UK))
        assertEquals(DistanceUnit.Kilometres, distanceUnitForLocale(Locale.forLanguageTag("de-CH")))
        assertEquals(DistanceUnit.Kilometres, distanceUnitForLocale(Locale.JAPAN))
        assertEquals(DistanceUnit.Kilometres, distanceUnitForLocale(Locale.forLanguageTag("pt-BR")))
        assertEquals(DistanceUnit.MilesFeet, distanceUnitForLocale(Locale.forLanguageTag("en-CH-u-ms-ussystem")))
        assertEquals(DistanceUnit.MilesYards, distanceUnitForLocale(Locale.forLanguageTag("en-CH-u-ms-uksystem")))
    }

    @Test
    fun phoneDistanceUnitReflectsDefaultLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals(DistanceUnit.MilesFeet, phoneDistanceUnit())
            Locale.setDefault(Locale.UK)
            assertEquals(DistanceUnit.MilesYards, phoneDistanceUnit())
            Locale.setDefault(Locale.forLanguageTag("de-CH"))
            assertEquals(DistanceUnit.Kilometres, phoneDistanceUnit())
        } finally {
            Locale.setDefault(original)
        }
    }
}
