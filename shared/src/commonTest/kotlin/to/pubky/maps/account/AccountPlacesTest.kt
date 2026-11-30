package to.pubky.maps.account

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.write.OwnData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccountPlacesTest {
    // Spells places as the core does for these: https, www., no trailing slash.
    private val normalize: (String) -> String = { place ->
        place
            .removeSuffix("/")
            .replace("http://", "https://")
            .replace("https://openstreetmap.org/", "https://www.openstreetmap.org/")
    }

    private val names = mapOf("https://www.openstreetmap.org/node/2405123" to "Café Henrici")

    @Test
    fun aPlaceReadsAsItsStoredNameHoweverTheHomeserverSpellsIt() {
        assertEquals("Café Henrici", accountPlaceLabel("https://www.openstreetmap.org/node/2405123", names, normalize))
        assertEquals("Café Henrici", accountPlaceLabel("http://openstreetmap.org/node/2405123/", names, normalize))
    }

    @Test
    fun aPlaceWithoutANameReadsAsItsLinkInWordsHoweverTheHomeserverSpellsIt() {
        assertEquals("OpenStreetMap way 48210334", accountPlaceLabel("https://openstreetmap.org/way/48210334/", names, normalize))
        assertEquals("47.37689, 8.54169", accountPlaceLabel("geo:47.37689,8.54169", names, normalize))
    }

    @Test
    fun aRowOpensThePlaceAsTheAppSpellsIt() {
        val (place, point) = accountRowTarget("http://openstreetmap.org/node/2405123/", OwnData(names = names), normalize)

        assertEquals("https://www.openstreetmap.org/node/2405123", place)
        assertNull(point, "an OSM place is read as its link is")
    }

    @Test
    fun aRowOfAPointBookmarkedFromItsOwnPageOpensThatPageAgain() {
        val own = OwnData(names = mapOf("geo:47.37031,8.55601" to "Home"), pointPlaces = setOf("geo:47.37031,8.55601"))

        val (_, home) = accountRowTarget("geo:47.37031,8.55601", own, normalize)
        val (_, bench) = accountRowTarget("geo:47.37689,8.54169", own, normalize)

        assertEquals(PlaceSource.Coordinates, home?.source)
        assertEquals("Home", home?.name)
        assertEquals(GeoPoint(47.37031, 8.55601), home?.point)
        assertNull(bench, "a geo: place tagged elsewhere is read as its link is")
    }
}
