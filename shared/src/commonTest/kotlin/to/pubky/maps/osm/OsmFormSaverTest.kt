package to.pubky.maps.osm

import androidx.compose.runtime.saveable.SaverScope
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.search.osmPlaceCategories
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OsmFormSaverTest {
    private val scope = SaverScope { true }

    @Test
    fun osmPlaceFormSaverRoundTripsAndRejectsCorruptSavedState() {
        val form =
            OsmPlaceFormState(
                openingHours = "Mo-Fr 08:00-18:00",
                phone = "+41 44 123 45 67",
                website = "https://example.org",
                wheelchair = Wheelchair.Yes,
                vegan = OsmDietChoice.Only,
                vegetarian = OsmDietChoice.Yes,
                payments = mapOf(OsmPaymentKind.CreditCards to true, OsmPaymentKind.Cash to false),
                services = mapOf(OsmSiteService.Power to true, OsmSiteService.Fee to false),
                closedForGood = false,
                surveyed = true,
            )
        val saved = with(OsmPlaceFormSaver) { scope.save(form) }
        assertEquals(form, OsmPlaceFormSaver.restore(assertNotNull(saved)))
        // A 9-item list saved before services (or passed by OsmAddPlaceFormSaver) restores with empty services.
        assertEquals(form.copy(services = emptyMap()), OsmPlaceFormSaver.restore((saved as List<*>).dropLast(1)))

        // Truncated or oversized lists
        assertNull(OsmPlaceFormSaver.restore(emptyList<Any?>()))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false)))
        assertNull(OsmPlaceFormSaver.restore(List(11) { "" }))
        // Wrong scalar / enum types
        assertNull(OsmPlaceFormSaver.restore(listOf(123, "", "", null, null, null, false, false, "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", 123, "", null, null, null, false, false, "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", 123, null, null, null, false, false, "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", 9, null, null, false, false, "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", "BOGUS", null, null, false, false, "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, "BOGUS", null, false, false, "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, "BOGUS", false, false, "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, "false", false, "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, "true", "")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false, 42)))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false, "BOGUS=true")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false, "Cash=maybe")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false, "Cash")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false, "", 42)))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false, "", "BOGUS=true")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false, "", "Power=maybe")))
        assertNull(OsmPlaceFormSaver.restore(listOf("", "", "", null, null, null, false, false, "", "Power")))
    }

    @Test
    fun osmAddPlaceFormSaverRoundTripsAndRejectsCorruptSavedState() {
        val category = osmPlaceCategories().first()
        val form =
            OsmAddPlaceFormState(
                category = category,
                name = "Café Aurora",
                nearbyConfirmed = true,
                confirmedOsmIds = setOf("node/1", "way/2"),
                details =
                    OsmPlaceFormState(
                        openingHours = "Mo-Su 09:00-17:00",
                        wheelchair = Wheelchair.Limited,
                        surveyed = true,
                    ),
                services = mapOf(OsmSiteService.Power to true),
            )
        val saved = with(OsmAddPlaceFormSaver) { scope.save(form) }
        assertEquals(form, OsmAddPlaceFormSaver.restore(assertNotNull(saved)))

        // Truncated or oversized lists
        assertNull(OsmAddPlaceFormSaver.restore(emptyList<Any?>()))
        assertNull(OsmAddPlaceFormSaver.restore(List(12) { null }))
        assertNull(OsmAddPlaceFormSaver.restore(List(15) { null }))
        // Half-null or unknown category
        assertNull(OsmAddPlaceFormSaver.restore(listOf(category.tag.key, null, "", false, "", "", "", "", null, null, null, false, "", "")))
        assertNull(OsmAddPlaceFormSaver.restore(listOf("unknown", "tag", "", false, "", "", "", "", null, null, null, false, "", "")))
        assertNull(OsmAddPlaceFormSaver.restore(listOf(1, "cafe", "", false, "", "", "", "", null, null, null, false, "", "")))
        // Wrong field types or corrupt nested details
        assertNull(OsmAddPlaceFormSaver.restore(listOf(null, null, 123, false, "", "", "", "", null, null, null, false, "", "")))
        assertNull(OsmAddPlaceFormSaver.restore(listOf(null, null, "", "false", "", "", "", "", null, null, null, false, "", "")))
        assertNull(OsmAddPlaceFormSaver.restore(listOf(null, null, "", false, 99, "", "", "", null, null, null, false, "", "")))
        assertNull(OsmAddPlaceFormSaver.restore(listOf(null, null, "", false, "", 123, "", "", null, null, null, false, "", "")))
        assertNull(OsmAddPlaceFormSaver.restore(listOf(null, null, "", false, "", "", "", "", null, null, null, false, "", 7)))
        assertNull(OsmAddPlaceFormSaver.restore(listOf(null, null, "", false, "", "", "", "", null, null, null, false, "", "Power=maybe")))
    }
}
