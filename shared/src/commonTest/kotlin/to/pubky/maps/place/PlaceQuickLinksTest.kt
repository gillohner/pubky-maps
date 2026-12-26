package to.pubky.maps.place

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaceQuickLinksTest {
    @Test
    fun parsesBookingMenuInstagramAndFacebookFromOsmFacts() {
        val details =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "website:booking" to "book.example.ch",
                        "website:menu" to "https://example.ch/menu",
                        "phone" to "+41 44 251 00 00",
                        "website" to "https://example.ch",
                        "contact:instagram" to "@cafe.schurter",
                        "contact:facebook" to "cafeschurter",
                    ),
                ),
            )
        assertEquals("https://book.example.ch", details.bookingUrl)
        assertFalse(details.bookingIsReservation)
        assertEquals("https://example.ch/menu", details.menuUrl)
        assertEquals("https://www.instagram.com/cafe.schurter/", details.instagramUrl)
        assertEquals("https://www.facebook.com/cafeschurter", details.facebookUrl)

        val links = placeQuickLinks(details)
        assertEquals(listOf("Book", "Menu", "Call", "Website", "Instagram", "Facebook"), links.map { it.label })
        assertEquals(
            listOf(
                "https://book.example.ch",
                "https://example.ch/menu",
                "tel:+41442510000",
                "https://example.ch",
                "https://www.instagram.com/cafe.schurter/",
                "https://www.facebook.com/cafeschurter",
            ),
            links.map { it.url },
        )
    }

    @Test
    fun reservationWebsiteLabelsButtonReserveAndPrefersWebsiteBooking() {
        val reserveOnly = assertNotNull(OsmDetails.from(mapOf("reservation:website" to "https://reserve.example.ch/table")))
        assertTrue(reserveOnly.bookingIsReservation)
        assertEquals(listOf("Reserve"), placeQuickLinks(reserveOnly).map { it.label })

        val both =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "website:booking" to "https://book.example.ch",
                        "reservation:website" to "https://reserve.example.ch",
                    ),
                ),
            )
        assertFalse(both.bookingIsReservation)
        assertEquals("https://book.example.ch", both.bookingUrl)
        assertEquals(listOf("Book"), placeQuickLinks(both).map { it.label })
    }

    @Test
    fun socialLinksNormalizeHandlesPathsAndRejectInvalidOrNegativeValues() {
        assertEquals("https://instagram.com/kunsthaus", OsmDetails.instagramLink("instagram.com/kunsthaus"))
        assertEquals("https://www.instagram.com/kunsthaus/", OsmDetails.instagramLink("@kunsthaus"))
        assertEquals("https://www.instagram.com/kunsthaus/", OsmDetails.instagramLink("https://www.instagram.com/kunsthaus/"))
        assertEquals("https://www.instagram.com/Kunsthaus/", OsmDetails.instagramLink("HTTPS://www.instagram.com/Kunsthaus/"))
        assertEquals("http://instagram.com/kunsthaus", OsmDetails.instagramLink("HTTP://instagram.com/kunsthaus"))
        assertEquals("https://www.facebook.com/pages/Kunsthaus/12345", OsmDetails.facebookLink("pages/Kunsthaus/12345"))
        assertEquals("https://fb.com/kunsthaus", OsmDetails.facebookLink("https://fb.com/kunsthaus"))
        assertEquals("https://fb.com/Kunsthaus", OsmDetails.facebookLink("HTTPS://fb.com/Kunsthaus"))
        assertEquals("http://www.facebook.com/kunsthaus", OsmDetails.facebookLink("HTTP://www.facebook.com/kunsthaus"))
        assertEquals("https://www.facebook.com/profile.php?id=10001", OsmDetails.facebookLink("profile.php?id=10001"))

        for (bad in listOf(
            "",
            "   ",
            "no",
            "none",
            "yes",
            "-",
            "@",
            "...",
            "https://instagram.com/",
            "https://www.instagram.com/?hl=en",
            "instagram.com/#top",
            "https://evil.example@www.instagram.com/a",
            "https://evil.example\\@www.instagram.com/a",
            "https://evil.example/instagram.com/a",
            "https://instagram.com:bad/kunsthaus",
            "instagram.com:bad/kunsthaus",
            "https://instagram.com/a\u0000",
            "javascript:alert(1)",
            "bad handle",
        )) {
            assertNull(OsmDetails.instagramLink(bad), "instagram should reject '$bad'")
        }
        for (bad in listOf(
            "",
            "   ",
            "no",
            "none",
            "yes",
            "-",
            "@",
            "---",
            "https://facebook.com/",
            "https://www.facebook.com/?ref=ts",
            "facebook.com/#top",
            "https://evil.example@www.facebook.com/a",
            "https://evil.example\\@www.facebook.com/a",
            "https://evil.example/facebook.com/a",
            "https://facebook.com:99999/a",
            "facebook.com:bad/a",
            "https://facebook.com/a\u0000",
            "javascript:alert(1)",
            "bad page",
        )) {
            assertNull(OsmDetails.facebookLink(bad), "facebook should reject '$bad'")
        }
        for (badWeb in listOf(
            "",
            "   ",
            "no",
            "none",
            "yes",
            "-",
            "https://",
            "http://",
            "https://evil.example@good.example",
            "javascript:alert(1)",
            "tel:12345",
            "tel:12345/foo",
            "sms:12345",
            "foo:8080",
            "tel:+41440000000",
            "mailto:a@b.ch",
        )) {
            assertNull(OsmDetails.webLink(badWeb), "webLink should reject '$badWeb'")
        }
        assertEquals("https://example.ch:8443/menu", OsmDetails.webLink("example.ch:8443/menu"))
        assertNull(
            OsmDetails.from(
                mapOf(
                    "contact:instagram" to "no",
                    "contact:facebook" to "none",
                    "website:menu" to "javascript:alert(1)",
                    "website:booking" to "no",
                ),
            ),
        )
        val menuOnly = assertNotNull(OsmDetails.from(mapOf("website:menu" to "https://example.ch/menu")))
        assertFalse(menuOnly.hasDetailRows)
    }

    @Test
    fun nonDialablePhoneProducesNoCallLink() {
        assertNull(OsmDetails.telUri("N/A"))
        assertNull(OsmDetails.telUri("+"))
        assertEquals("tel:+41442538484", OsmDetails.telUri("+41 44 253 84 84"))
        val details = assertNotNull(OsmDetails.from(mapOf("phone" to "N/A", "website" to "https://example.ch")))
        assertEquals(listOf("Website"), placeQuickLinks(details).map { it.label })
    }
}
