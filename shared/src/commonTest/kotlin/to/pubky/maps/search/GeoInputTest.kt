package to.pubky.maps.search

import to.pubky.maps.links.GeoPoint
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeoInputTest {
    private fun point(
        text: String,
        reference: GeoPoint? = null,
    ): GeoPoint? = (parseGeoInput(text, reference) as? GeoInput.Point)?.point

    private fun assertNear(
        expected: GeoPoint,
        actual: GeoPoint?,
        tolerance: Double = 1e-4,
    ) {
        requireNotNull(actual) { "no point" }
        assertTrue(
            abs(expected.lat - actual.lat) < tolerance && abs(expected.lon - actual.lon) < tolerance,
            "expected $expected, got $actual",
        )
    }

    @Test
    fun everyPrefixOfATypedPointIsHeldUntilItIsRead() {
        val points =
            listOf(
                "47.37, 8.54",
                "47.37,8.54",
                "47.37 8.54",
                "47.37; 8.54",
                "-33.8568, 151.2153",
                "47.37N 8.54E",
                "N 47.37 E 8.54",
                "47°22'N 8°32'E",
                "47°22'12.5\"N 8°32'4\"E",
                "47° 22' 12.5\" N, 8° 32' 4\" E",
                "8FVC9G8F+6X",
                "9G8F+6X",
                "9G8F+6XQ",
                "CFGH+2W",
            )
        for (typed in points) {
            assertTrue(point(typed, Fixtures.zurich.centre) != null, typed)
            // Every prefix the search would ask for (3 characters or more) that is not read as a point yet.
            val asked = (3..typed.length).map { typed.take(it) }.filter { parseGeoInput(it, Fixtures.zurich.centre) == null }
            val sent = asked.filterNot { mayBePointBeingTyped(it) }
            // A whole-degree latitude with a hemisphere letter before it ("N 47") reads like a road's
            // name and names a band of 100 km or more. A plus code's start waits from its 3rd character
            // on: a short one's first 3 ("9G8") and the map centre the search sends name a 300 m strip.
            val expected = if (typed.startsWith("N ")) listOf("N 4", "N 47") else emptyList()
            assertEquals(expected, sent, typed)
        }
    }

    @Test
    fun aGeoLinkHoldsTheStartOfEveryPointItsQueryReads() {
        val links =
            listOf(
                "geo:0,0?q=47.37,8.54",
                "geo:0,0?q=47.37%2C8.54",
                "geo:0,0?q=47.37%2c+8.54",
                "geo:0,0?q=47.37+8.54",
                "geo:0,0?q=47.37N+8.54E",
                "geo:0,0?q=8FVC9G8F+6X",
                "geo:0,0?q=8FVC9G8F%2B6X",
                "geo:0,0?q=8FVC9G8F+6X+",
                // A label typed after a plus code or hemisphere coordinates.
                "geo:0,0?q=8FVC9G8F+6X(Home)",
                "geo:0,0?q=8FVC9G8F+6X+(Home)",
                "geo:0,0?q=47.37N+8.54E(Home)",
                "geo:0,0?q=47%C2%B022%27N+8%C2%B032%27E%28Home%29",
                "geo:0,0?q=8FVC9G8F+6X%28Home%29",
                "geo:0,0?q=8FVC9G8F+6X+%28Home%29",
                "geo:0,0?q=9G8F%2B6X",
                "geo:0,0?z=15&q=CFGH%2B2W",
                // Every character as an escape, degree and minute signs of 2 and 1 bytes.
                "geo:0,0?q=47%C2%B022%27N+8%C2%B032%27E",
                "geo:0,0?q=47%C2%B022%E2%80%B2N+8%C2%B032%E2%80%B2E",
            )
        for (typed in links) {
            assertTrue(point(typed, Fixtures.zurich.centre) != null, typed)
            val start = typed.indexOf("q=") + 2
            // Search asks for a link's text only when it reads as a search ([GeoInput.Query]) of 3
            // characters or more ("47" is a whole number, searched as in the bar).
            val sent =
                (start + 1..typed.length)
                    .map { typed.take(it) }
                    .filter { ((parseGeoInput(it, Fixtures.zurich.centre) as? GeoInput.Query)?.text?.length ?: 0) >= 3 }
                    .filterNot { mayBePointBeingTyped(it) }
            assertEquals(emptyList(), sent, typed)
        }
    }

    @Test
    fun aShortPlusCodeWithATypedPlusInAGeoLinkWaitsForSearch() {
        // As a URI, "+" is a space: "3584+CX" is a postcode, so it is no point, but it is not sent as typed.
        assertEquals(GeoInput.Query("3584 CX"), parseGeoInput("geo:0,0?q=3584+CX", Fixtures.zurich.centre))
        assertEquals(GeoInput.Query("9G8F 6X"), parseGeoInput("geo:0,0?q=9G8F+6X", Fixtures.zurich.centre))
        val typed = "geo:0,0?q=9G8F+6X"
        for (i in typed.indexOf("q=") + 5..typed.length) {
            assertTrue(mayBePointBeingTyped(typed.take(i)), typed.take(i))
        }
    }

    @Test
    fun aShortPlusCodeWithALabelInAGeoLinkWaitsForSearch() {
        // No point either (its "+" may be a space), but the code and the map centre would name it.
        assertEquals(GeoInput.Query("9G8F 6X(Home)"), parseGeoInput("geo:0,0?q=9G8F+6X(Home)", Fixtures.zurich.centre))
        for (typed in listOf(
            "geo:0,0?q=9G8F+6X(Home)",
            "geo:0,0?q=9G8F+6X+(Home)",
            "geo:0,0?q=9G8F+6X%28Home%29",
            "geo:0,0?q=9G8F+6X+%28Caf%C3%A9%29",
            "geo:0,0?z=15&q=CFGH+2W(Ho",
            "geo:0,0?q=9G8F+6X()",
            // The start of a full code or of coordinates before a label waits too.
            "geo:0,0?q=8FVC9G8F+6(Ho",
            "geo:0,0?q=47.37,(Ho",
        )) {
            for (i in typed.indexOf("q=") + 5..typed.length) {
                assertTrue(mayBePointBeingTyped(typed.take(i)), typed.take(i))
            }
        }
        // A code that starts with digits only is searched as a postcode until its first letter or "+";
        // from then on it waits, as in the bar.
        assertTrue(mayBePointBeingTyped("geo:0,0?q=3584+CX+(Utr"))
    }

    @Test
    fun aGeoLinkThatSearchesIsNoPointBeingTyped() {
        for (text in listOf(
            "geo:0,0?q=Kunsthaus+Z%C3%BC",
            "geo:0,0?q=Kunsthaus%",
            "geo:0,0?q=Z%C3",
            "geo:0,0?q=Kunsthaus(Z%C3%BCrich)",
            "geo:0,0?q=Kunsthaus+%28Z",
            "geo:0,0?q=8001(Z",
            "geo:0,0?q=(Ho",
            // Text after the label's ")" makes the whole query a search, as after decimal coordinates.
            "geo:0,0?q=9G8F+6X(Home)+x",
            "geo:0,0?q=8001",
            "geo:0,0",
            "geo:47.3",
        )) {
            assertFalse(mayBePointBeingTyped(text), text)
        }
    }

    @Test
    fun wholeNumbersAndWordsAreNoPointBeingTyped() {
        val words =
            listOf(
                "",
                "  ",
                "8001",
                "8001 2",
                "E35",
                "N47",
                "A12",
                "M2 5",
                "1.5 km",
                "SEW 5.1",
                "Route 66, Zürich",
                "Gare",
                "2345",
                ".,;",
            )
        for (text in words) {
            assertFalse(mayBePointBeingTyped(text), text)
        }
    }

    @Test
    fun namesMadeOfPlusCodeCharactersWaitForSearch() {
        // A short code's characters can come in any order, so no shape tells these from one.
        for (text in listOf("9G8", "CFG", "M25", "WC2H", "3584CX", "2595cg", "CHF")) {
            assertTrue(mayBePointBeingTyped(text), text)
        }
    }

    @Test
    fun decimalCoordinates() {
        assertEquals(GeoPoint(47.37, 8.54), point("47.37, 8.54"))
        assertEquals(GeoPoint(47.37, 8.54), point("47.37,8.54"))
        assertEquals(GeoPoint(47.37, 8.54), point("  47.37 8.54 "))
        assertEquals(GeoPoint(-33.8568, 151.2153), point("-33.8568, 151.2153"))
        assertEquals(GeoPoint(47.0, 8.0), point("47, 8"))
        assertEquals(GeoPoint(47.37, 8.54), point("47.37; 8.54"))
    }

    @Test
    fun hemisphereLetters() {
        assertEquals(GeoPoint(47.37, 8.54), point("47.37N 8.54E"))
        assertEquals(GeoPoint(-47.37, -8.54), point("47.37 S, 8.54 W"))
        assertEquals(GeoPoint(47.37, 8.54), point("N 47.37 E 8.54"))
        // Longitude first, named as such.
        assertEquals(GeoPoint(47.37, 8.54), point("8.54E 47.37N"))
        assertNull(point("47.37N 8.54N"))
        assertNull(point("-47.37N 8.54E"))
    }

    @Test
    fun degreesMinutesSeconds() {
        assertNear(GeoPoint(47.366667, 8.533333), point("47°22'N 8°32'E"))
        assertNear(GeoPoint(47.370139, 8.534444), point("47°22'12.5\"N 8°32'4\"E"))
        assertNear(GeoPoint(47.370139, 8.534444), point("47°22′12.5″N 8°32′4″E"))
        assertNear(GeoPoint(-33.856667, 151.215), point("33° 51.4' S, 151° 12.9' E"))
        assertNear(GeoPoint(47.37, 8.54), point("47.37° 8.54°"))
        assertNull(point("47°61'N 8°32'E"))
    }

    @Test
    fun theStartOfDegreesMinutesAndSecondsReadsNoOtherPoint() {
        val points =
            listOf(
                "47°22'12.5\"N 8°32'4\"E",
                "47° 22' 12.5\" N, 8° 32' 4\" E",
                "33° 51' 24\" S 151° 12' 54\" E",
                "47°22'N 8°32'E",
            )
        for (typed in points) {
            // Up to its hemisphere letter the first coordinate is not whole: its next number is
            // its minutes or seconds ("47° 22" is 47°22', not 47, 22).
            val firstEnd = typed.indexOfFirst { it == 'N' || it == 'S' }
            val read = (1 until firstEnd).map { typed.take(it) }.filter { parseGeoInput(it) != null }
            assertEquals(emptyList(), read, typed)
        }
        // Its minutes or seconds still being typed are no longitude.
        assertNull(point("47°22'1"))
        assertNull(point("47° 22"))
        // A second coordinate in the same form, a hemisphere letter or a separator end the first one.
        assertNear(GeoPoint(47.366667, 8.533333), point("47°22' 8°32'"))
        assertNear(GeoPoint(47.0, 8.0), point("47° 8°"))
        assertNear(GeoPoint(47.366667, 8.0), point("47°22'N 8"))
        assertNear(GeoPoint(47.366667, 8.0), point("47°22', 8"))
        assertNear(GeoPoint(47.37, 8.0), point("47°22'12\" 8"))
        assertNear(GeoPoint(47.37, 8.54), point("47.37° 8.54"))
        assertNear(GeoPoint(47.366667, 8.54), point("47°22' 8.54E"))
        // A number that cannot be minutes or seconds: signed, or 3 digits before its decimals.
        assertNear(GeoPoint(47.0, -8.0), point("47° -8"))
        assertNear(GeoPoint(47.366667, -8.54), point("47°22' -8.54"))
        assertNear(GeoPoint(-33.0, 151.0), point("-33° 151"))
    }

    @Test
    fun aBareLongitudeAfterALetteredLatitudeMayStillGetItsLetter() {
        val waiting =
            listOf(
                "40.446 N 79.982",
                "40.446N, 79.982",
                "40°26.767' N 79°58.933'",
                "33° 51' 24\" S 151° 12'",
                "47°22'N 8",
                "33.86 S 151.2",
                "40.446 n; 79.982",
                "geo:0,0?q=40.446N+79.982",
                "geo:0,0?z=12&q=40.446N+79.982",
            )
        for (typed in waiting) {
            assertTrue(mayBeLongitudeBeforeItsLetter(typed), typed)
            // Search still reads it, the longitude east.
            assertTrue(point(typed)!!.lon > 0, typed)
        }
        val whole =
            listOf(
                "40.446 N 79.982 W",
                "40.446 N -79.982",
                "40.446 N +79.982",
                "N 40.446 W 79.982",
                "40.446, -79.982",
                "8.54E 47.37N",
                "geo:0,0?q=40.446N+79.982(Home)",
                "geo:0,0?q=40.446N+79.982(Ho",
                "geo:0,0?q=40.446N+79.982&z=12",
                // Points with no hemisphere letter on the latitude.
                "40.446 79.982",
                "47.37° 8.54",
                "geo:0,0?q=40.446,79.982",
            )
        for (typed in whole) {
            assertTrue(point(typed) != null, typed)
            assertFalse(mayBeLongitudeBeforeItsLetter(typed), typed)
        }
        // Every start of a point with hemisphere letters either waits or reads as that point.
        val lettered =
            listOf(
                "40.446 N 79.982 W" to GeoPoint(40.446, -79.982),
                "40°26.767' N 79°58.933' W" to GeoPoint(40.446117, -79.982217),
                "33° 51' 24\" S 151° 12' 54\" E" to GeoPoint(-33.856667, 151.215),
                "47.37N, 8.54E" to GeoPoint(47.37, 8.54),
            )
        for ((typed, expected) in lettered) {
            val shown =
                (1..typed.length)
                    .map { typed.take(it) }
                    .filterNot { mayBeLongitudeBeforeItsLetter(it) }
                    .mapNotNull { point(it) }
            assertTrue(shown.isNotEmpty(), typed)
            shown.forEach { assertNear(expected, it) }
        }
    }

    @Test
    fun twoNumbersThatTouchAreNoCoordinates() {
        // One number with a second decimal point is not split into two coordinates.
        assertNull(point("47.37698.54"))
        assertNull(point("12.34.5"))
        // A sign right after a digit joins a range, not two coordinates: opening hours, a span of
        // kilometres. A sign after a space, a separator, a mark or a letter starts the second one.
        for (text in listOf("12.05-14.30", "1.5-2.5", "47.37-8.54", "47.37+8.54")) {
            assertNull(parseGeoInput(text), text)
        }
        assertEquals(GeoPoint(47.37, -8.54), point("47.37 -8.54"))
        assertEquals(GeoPoint(47.37, -8.54), point("47.37,-8.54"))
        assertEquals(GeoPoint(47.37, 8.54), point("47.37 +8.54"))
        assertEquals(GeoPoint(47.37, -8.54), point("47.37N-8.54"))
        assertNear(GeoPoint(47.366667, -8.533333), point("47°22'-8°32'"))
        assertNear(GeoPoint(47.0, -8.0), point("47°,-8°"))
    }

    @Test
    fun aRangeIsSearchedAsYouTypeOnceItsSignFollowsADigit() {
        // Its start may still be a point; from the sign on it is text, searched as any other.
        assertTrue(mayBePointBeingTyped("12.05"))
        for (text in listOf("12.05-", "12.05-1", "12.05-14.30", "1.5-2.5", "47.37+8")) {
            assertFalse(mayBePointBeingTyped(text), text)
        }
        // A sign after a space or a separator starts a longitude; in a geo: URI a `+` is a space.
        for (text in listOf("47.37 -8", "47.37,-8", "47.37, +8", "geo:0,0?q=47.37+8", "geo:0,0?q=47.37+-8")) {
            assertTrue(mayBePointBeingTyped(text), text)
        }
    }

    @Test
    fun textAndNumbersThatAreNoCoordinates() {
        assertNull(parseGeoInput("Bahnhofstrasse 1"))
        assertNull(parseGeoInput("8001 2"))
        assertNull(parseGeoInput("47 8"))
        assertNull(parseGeoInput("1234"))
        assertNull(parseGeoInput("95.0, 8.0"))
        assertNull(parseGeoInput("47.0, 181.0"))
        assertNull(parseGeoInput(""))
        assertNull(parseGeoInput("E 47.37 N 8.54 extra"))
    }

    @Test
    fun geoUris() {
        assertEquals(GeoInput.Point(GeoPoint(47.37, 8.54)), parseGeoInput("geo:47.37,8.54"))
        assertEquals(GeoInput.Point(GeoPoint(47.37, 8.54)), parseGeoInput("GEO:47.37,8.54,410;u=35"))
        assertEquals(GeoInput.Point(GeoPoint(47.37, 8.54), zoom = 15.0), parseGeoInput("geo:47.37,8.54?z=15"))
        assertEquals(
            GeoInput.Point(GeoPoint(47.1, 8.2), label = "Grandma's"),
            parseGeoInput("geo:0,0?q=47.1,8.2(Grandma%27s)"),
        )
        assertEquals(GeoInput.Query("Kunsthaus Zürich"), parseGeoInput("geo:0,0?q=Kunsthaus+Z%C3%BCrich"))
        // A label whose ")" is not typed yet still names the point.
        assertEquals(GeoInput.Point(GeoPoint(47.1, 8.2), label = "Ho"), parseGeoInput("geo:0,0?q=47.1,8.2(Ho"))
        assertEquals(GeoInput.Point(GeoPoint(47.1, 8.2)), parseGeoInput("geo:0,0?q=47.1,8.2("))
        assertEquals(GeoInput.Query("47.1,8.2(Home) x"), parseGeoInput("geo:0,0?q=47.1,8.2(Home) x"))
        assertNull(parseGeoInput("geo:47.37,8.54;crs=utm"))
        assertNull(parseGeoInput("geo:147.37,8.54"))
        assertNull(parseGeoInput("geo:hello"))
        assertNull(parseGeoInput("geo:0,0"))
        assertEquals(GeoInput.Point(GeoPoint(47.37, 8.54)), parseGeoInput("geo:47.37,8.54?z=99"))
        // The query holds a point in any form the search bar reads.
        assertEquals(GeoInput.Point(GeoPoint(47.37, 8.54), zoom = 15.0), parseGeoInput("geo:0,0?q=47.37N+8.54E&z=15"))
        assertNear(GeoPoint(47.365562, 8.524813), point("geo:0,0?q=8FVC9G8F+6W"))
        assertNear(GeoPoint(47.365562, 8.524813), point("geo:0,0?q=8FVC9G8F%2B6W"))
        assertEquals(18.0, (parseGeoInput("geo:0,0?q=8FVC9G8F+6W") as GeoInput.Point).zoom)
        assertEquals(15.0, (parseGeoInput("geo:0,0?z=15&q=8FVC9G8F+6W") as GeoInput.Point).zoom)
        // A short code needs the map centre, as in the bar, and its "+" as `%2B`.
        assertNear(GeoPoint(47.365562, 8.524813), point("geo:0,0?q=9G8F%2B6W", Fixtures.zurich.centre))
        assertEquals(GeoInput.Query("9G8F+6W"), parseGeoInput("geo:0,0?q=9G8F%2B6W"))
        assertNear(GeoPoint(47.365562, 8.524813), point("geo:0,0?q=+8FVC9G8F+6W+"))
    }

    @Test
    fun aFullPlusCodeWithNothingAfterItsPlusIsItsAreaInAGeoLink() {
        // As in the bar: the 8 characters name an area of about 275 m, which is the point, not a search.
        val area = parseGeoInput("8FVC9G8F+")
        assertEquals(GeoInput.Point(point("8FVC9G8F+")!!, zoom = 18.0), area)
        assertEquals(area, parseGeoInput("geo:0,0?q=8FVC9G8F+"))
        assertEquals(area, parseGeoInput("geo:0,0?q=8FVC9G8F%2B"))
        assertEquals(area, parseGeoInput("geo:0,0?q=+8FVC9G8F+++"))
        // With no "+" it is no point, as in the bar ("8FVC9G8F" is held while typed, searched on Search).
        assertNull(parseGeoInput("8FVC9G8F"))
        assertEquals(GeoInput.Query("8FVC9G8F"), parseGeoInput("geo:0,0?q=8FVC9G8F"))
        // Not a full code: a word and a space, searched.
        assertEquals(GeoInput.Query("9G8F"), parseGeoInput("geo:0,0?q=9G8F+", Fixtures.zurich.centre))
    }

    @Test
    fun aLabelAfterAnyPointInAGeoLinkNamesIt() {
        val zurich = GeoPoint(47.365562, 8.524813)
        for ((link, label) in listOf(
            "geo:0,0?q=8FVC9G8F+6W(Home)" to "Home",
            "geo:0,0?q=8FVC9G8F%2B6W(Home)" to "Home",
            "geo:0,0?q=8FVC9G8F+6W+(My+home)" to "My home",
            "geo:0,0?q=8FVC9G8F+6W(Ho" to "Ho",
            "geo:0,0?q=8FVC9G8F+6W%28Caf%C3%A9%29" to "Café",
            "geo:0,0?q=8FVC9G8F+6W(" to null,
            // A character whose escapes are not all typed yet is left out of the label.
            "geo:0,0?q=8FVC9G8F+6W(Caf%C3" to "Caf",
            "geo:0,0?q=8FVC9G8F+6W(Caf%" to "Caf",
        )) {
            val read = parseGeoInput(link) as? GeoInput.Point
            requireNotNull(read) { link }
            assertNear(zurich, read.point)
            assertEquals(label, read.label, link)
            assertEquals(18.0, read.zoom, link)
        }
        assertNear(zurich, point("geo:0,0?q=9G8F%2B6W(Home)", Fixtures.zurich.centre))
        assertEquals(
            GeoInput.Point(GeoPoint(47.37, 8.54), label = "Home", zoom = 15.0),
            parseGeoInput("geo:0,0?q=47.37N+8.54E(Home)&z=15"),
        )
        assertEquals(GeoInput.Point(GeoPoint(47.37, 8.54), label = "Ho"), parseGeoInput("geo:0,0?q=47.37+8.54(Ho"))
        assertEquals(GeoInput.Point(GeoPoint(47.37, 8.54), label = "Ho"), parseGeoInput("geo:0,0?q=47.37N+8.54E%28Ho"))
        // A postcode written the URI way stays a search with a bracket after it too.
        assertEquals(GeoInput.Query("3584 CX (Utrecht)"), parseGeoInput("geo:0,0?q=3584+CX+(Utrecht)", Fixtures.zurich.centre))
        // Text after the label's ")" is a search, as after decimal coordinates.
        assertEquals(GeoInput.Query("8FVC9G8F 6W(Home) x"), parseGeoInput("geo:0,0?q=8FVC9G8F+6W(Home)+x"))
        assertEquals(GeoInput.Query("47.37N 8.54E(Home) x"), parseGeoInput("geo:0,0?q=47.37N+8.54E(Home)+x"))
        // A search with brackets stays a search.
        assertEquals(GeoInput.Query("Café (Zürich)"), parseGeoInput("geo:0,0?q=Caf%C3%A9+(Z%C3%BCrich)"))
    }

    @Test
    fun plusCodes() {
        // The plus code specification's example (Zürich).
        assertNear(GeoPoint(47.365562, 8.524813), point("8FVC9G8F+6W"), 1e-4)
        assertNear(GeoPoint(47.365562, 8.524813), point("8fvc9g8f+6w"), 1e-4)
        assertNear(GeoPoint(47.365562, 8.524813), point("8FVC9G8F+6WQ"), 1e-4)
        // A short code needs a place nearby: the map centre.
        assertNear(GeoPoint(47.365562, 8.524813), point("9G8F+6W", GeoPoint(47.37, 8.54)), 1e-4)
        assertNull(parseGeoInput("9G8F+6W"))
        assertNull(parseGeoInput("8FVC9G8F+6"))
        assertNull(parseGeoInput("WFVC9G8F+6X"))
    }

    @Test
    fun aShortPlusCodeNearAnAreaEdgeGoesToTheNearerSide() {
        // The reference sits just across the 1-degree line from the code's area.
        assertNear(GeoPoint(47.365562, 8.524813), point("9G8F+6W", GeoPoint(46.9, 8.5)), 1e-4)
        // The nearest of the repeating areas wins: from 9.4 E that is the one at 9.5 E, not 8.5 E.
        assertNear(GeoPoint(47.365562, 9.524813), point("9G8F+6W", GeoPoint(47.3, 9.4)), 1e-4)
    }

    @Test
    fun coordinatesAreOneResultWithNoNetwork() {
        val result = coordinateResult(parseGeoInput("47.37, 8.54") as GeoInput.Point)
        assertEquals("geo:47.37,8.54", result.place.uri)
        assertEquals("47.37, 8.54", result.place.title)
        assertEquals(SearchController.COORDINATE_ZOOM, result.place.zoom)
        val labelled = coordinateResult(parseGeoInput("geo:0,0?q=47.1,8.2(Home)") as GeoInput.Point)
        assertEquals("Home", labelled.place.title)
    }

    @Test
    fun aShortPlusCodeWithItsTownIsReadAsBoth() {
        assertEquals(PlusCodeNearTown("9G8F+6X", "Zürich"), plusCodeNearTown("9G8F+6X Zürich"))
        // As Google Maps copies a place's plus code; lower case and a comma too.
        assertEquals(PlusCodeNearTown("2X32+XJ", "Lugano, Switzerland"), plusCodeNearTown("2X32+XJ Lugano, Switzerland"))
        assertEquals(PlusCodeNearTown("2X32+XJ", "Lugano"), plusCodeNearTown(" 2x32+xj,  Lugano "))
        assertEquals(PlusCodeNearTown("VC9G8F+6X", "Zürich"), plusCodeNearTown("VC9G8F+6X Zürich"))
        assertEquals(PlusCodeNearTown("9G8F+6XQ", "St. Gallen"), plusCodeNearTown("9G8F+6XQ St. Gallen"))
        // No short code, or no town after it.
        listOf(
            "9G8F+6X",
            "9G8F+6X ",
            "8FVC9G8F+6X Zürich",
            "9G8+6X Zürich",
            "9G+6X Zürich",
            "22+22 Main Street",
            "M4+M5 Bus",
            "C9G8F+6X Zürich",
            "9G8F+6 Zürich",
            "9G8F+ Zürich",
            "9G8F 6X Zürich",
            "9G8F+6XZürich",
            "9G8F+6X 8001",
            "9G8F+6X (Home)",
            "9G8F+6X(Home)",
            "M25 London",
        ).forEach { assertNull(plusCodeNearTown(it), it) }
        // Such text is no point of its own, nor one being typed: it is looked up by its town.
        assertNull(parseGeoInput("9G8F+6X Zürich", GeoPoint(47.37, 8.54)))
        assertFalse(mayBePointBeingTyped("9G8F+6X Zürich"))
        // The comma before the town is typed first: the code waits for it.
        listOf(
            "9G8F+6X,",
            "8FVC9G8F+6X, ",
            "geo:0,0?q=8fvc9g8f+6x,",
            "geo:0,0?q=8fvc9g8f+6x,+",
            "geo:0,0?q=8FVC9G8F%2B6X%2C",
            "geo:0,0?q=8FVC9G8F%2B6X%2C%2",
            "geo:0,0?q=8FVC9G8F%2B6X%2C%20",
        ).forEach { assertTrue(mayBePointBeingTyped(it), it) }
        // A full code needs no town: it is its own point, with nothing to look up.
        val full = assertNotNull(point("8FVC9G8F+6X"))
        assertEquals(full, point("8FVC9G8F+6X Zürich"))
        assertEquals(full, point("8fvc9g8f+6x, Zürich, Switzerland"))
        // With only a postcode too: a full code needs no town.
        assertEquals(full, point("8FVC9G8F+6X 8001"))
    }

    @Test
    fun aPlusCodeWithItsTownBeforeItIsReadAsWithItsTownAfterIt() {
        assertEquals(PlusCodeNearTown("9G8F+6X", "Zürich"), plusCodeNearTown("Zürich 9G8F+6X"))
        assertEquals(PlusCodeNearTown("2X32+XJ", "Lugano, Switzerland"), plusCodeNearTown(" Lugano, Switzerland, 2x32+xj "))
        assertEquals(PlusCodeNearTown("9G8F+6X", "8001 Zürich"), plusCodeNearTown("8001 Zürich 9G8F+6X"))
        assertEquals(PlusCodeNearTown("VC9G8F+6XQ", "St. Gallen"), plusCodeNearTown("St. Gallen VC9G8F+6XQ"))
        // Such text is no point of its own: it is looked up by its town, also from a `geo:` URI.
        assertNull(parseGeoInput("Zürich 9G8F+6X", GeoPoint(47.37, 8.54)))
        val linked = assertIs<GeoInput.Query>(parseGeoInput("geo:0,0?q=Lugano+2X32%2BXJ", GeoPoint(47.37, 8.54)))
        assertEquals(PlusCodeNearTown("2X32+XJ", "Lugano"), plusCodeNearTown(linked.text))
        // No town before the code, no code a town would place, or no space or comma between them.
        listOf(
            "8001 9G8F+6X",
            "Zürich 9G8+6X",
            "Zürich 9G8F+6",
            "Zürich9G8F+6X",
            "Zürich 22+22",
            "Main Street 22+22",
            "Bus M4+M5",
            "(Home) 9G8F+6X",
        ).forEach { assertNull(plusCodeNearTown(it), it) }
        // A full code needs no town: it is its own point, in the bar and in a `geo:` URI's `q=`,
        // its `+` typed or escaped.
        val full = assertNotNull(point("8FVC9G8F+6X"))
        listOf(
            "Zürich 8FVC9G8F+6X",
            "Zürich, Switzerland, 8fvc9g8f+6x",
            "geo:0,0?q=Zürich+8FVC9G8F+6X",
            "geo:0,0?q=Z%C3%BCrich+8FVC9G8F%2B6X",
            "geo:0,0?q=Zürich,+Switzerland,+8FVC9G8F+6X+",
        ).forEach { assertEquals(full, point(it, GeoPoint(10.0, 10.0)), it) }
        listOf("8001 8FVC9G8F+6X", "geo:0,0?q=8FVC9G8F%2B6X+8001", "geo:0,0?q=8FVC9G8F+6X+8001").forEach {
            assertEquals(full, point(it), it)
        }
    }

    @Test
    fun aPlusCodeTypedAfterItsTownWaitsUntilItIsWhole() {
        // From its 4th character until it is whole, the code would go out with its town.
        for (typed in listOf("Zürich 9G8F+6X", "Lugano, 2x32+xj", "Zürich 8FVC9G8F+6X")) {
            val codeStart = typed.indexOfLast { it == ' ' } + 1
            assertFalse(mayBePointBeingTyped(typed.take(codeStart + 3)), typed.take(codeStart + 3))
            for (i in codeStart + 4..typed.length - 1) {
                assertTrue(mayBePointBeingTyped(typed.take(i)), typed.take(i))
            }
            // Whole, it is read: a short code by its town, a full one as its own point.
            assertTrue(plusCodeNearTown(typed) != null || point(typed) != null, typed)
            assertFalse(mayBePointBeingTyped(typed), typed)
        }
        // A comma typed after it, or a character left out before its `+`, while it is edited.
        listOf("Zürich, 9G8F+6X,", "Zürich 9G8+6X", "8001 9G8F", "Bus M4+M5").forEach { assertTrue(mayBePointBeingTyped(it), it) }
        // In a `geo:` URI's `q=` too, its `+` typed or escaped; a short code's typed `+` may be a
        // space, so such a code with a town waits for Search, as it does alone.
        listOf(
            "geo:0,0?q=Zürich+9G8F",
            "geo:0,0?q=Zürich+9G8F%2B6",
            "geo:0,0?q=Zürich+9G8F+6",
            "geo:0,0?q=Zürich+9G8F+6X",
            "geo:0,0?q=9G8F+6X+Zürich",
            "geo:0,0?q=Zürich+8FVC9G8F+",
            "geo:0,0?q=Zürich+8FVC9G8F%2",
        ).forEach { assertTrue(mayBePointBeingTyped(it), it) }
        // A code edited before its town: its `+` and what is left of it.
        listOf("9G8F+6 Zürich", "9G8F+ Zürich", "8fvc9g8f+, Zürich", "9G8+6X Zürich", "M4+M5 Bus").forEach {
            assertTrue(mayBePointBeingTyped(it), it)
        }
        // A last word of 4 or more plus-code characters waits as it does alone (`WC2H`); house
        // numbers, the end of a postcode and other text are searched.
        assertTrue(mayBePointBeingTyped("London WC2H"))
        listOf(
            "Zürich Hauptbahnhof",
            "Route 66",
            "Zürich 8001",
            "Hotel H2",
            "Zürich 9G8",
            "Musterstraße 23c",
            "London EC1V 9HX",
            "Gate 22C",
            "9G8F+6 8001",
            "9G8F+ (Home) x",
        ).forEach { assertFalse(mayBePointBeingTyped(it), it) }
    }

    @Test
    fun aPlusCodeAfterItsTownStaysACodeWithTextOrALabelAfterIt() {
        // More after the code is part of its town, but for a label.
        assertEquals(PlusCodeNearTown("9G8F+6X", "Zürich, Switzerland"), plusCodeNearTown("Zürich 9G8F+6X, Switzerland"))
        assertEquals(PlusCodeNearTown("9G8F+6X", "Zürich, Sw"), plusCodeNearTown("Zürich 9G8F+6X Sw"))
        assertEquals(PlusCodeNearTown("9G8F+6X", "Zürich"), plusCodeNearTown("Zürich 9G8F+6X (Ho"))
        assertEquals(PlusCodeNearTown("9G8F+6X", "Zürich"), plusCodeNearTown("Zürich 9G8F+6X(Home)"))
        // A full code is its own point, in the bar and in a `geo:` URI's `q=`, its `+` typed or escaped.
        val full = assertNotNull(point("8FVC9G8F+6X"))
        listOf(
            "Zürich 8FVC9G8F+6X Switzerland",
            "Zürich 8FVC9G8F+6X (Home)",
            "geo:0,0?q=Zürich+8FVC9G8F+6X+Switzerland",
            "geo:0,0?q=Zürich+8FVC9G8F%2B6X%2C+Switzerland",
            "geo:0,0?q=Zürich+8FVC9G8F+6X(Home)",
        ).forEach { assertEquals(full, point(it, GeoPoint(10.0, 10.0)), it) }
        // In a `geo:` URI a short code with its town and a label is looked up by its town alone, also
        // while the label is typed, the code first or last.
        listOf(
            "geo:0,0?q=Lugano+2X32%2BXJ(",
            "geo:0,0?q=Lugano+2X32%2BXJ(Ho",
            "geo:0,0?q=Lugano+2X32%2BXJ(Home)",
            "geo:0,0?q=Lugano+2X32%2BXJ+%28Home%29",
        ).forEach { assertEquals(GeoInput.Query("Lugano 2X32+XJ"), parseGeoInput(it, GeoPoint(47.37, 8.54)), it) }
        assertEquals(GeoInput.Query("2X32+XJ Lugano"), parseGeoInput("geo:0,0?q=2X32%2BXJ+Lugano(Ho", GeoPoint(47.37, 8.54)))
        // A code with a label in the bar is the code's point with that label, as in a `geo:` URI.
        assertEquals(GeoInput.Point(full, label = "Home", zoom = 18.0), parseGeoInput("8FVC9G8F+6X (Home)"))
        assertEquals(GeoInput.Point(full, label = "Ho", zoom = 18.0), parseGeoInput("Zürich 8FVC9G8F+6X(Ho"))
        val nearCentre = assertNotNull(point("9G8F+6X", GeoPoint(47.37, 8.54)))
        assertEquals(GeoInput.Point(nearCentre, label = null, zoom = 18.0), parseGeoInput("9G8F+6X (", GeoPoint(47.37, 8.54)))
        assertNull(parseGeoInput("9G8F+6X (Home) x", GeoPoint(47.37, 8.54)))
        // A code with its `+` edited with text after it waits too; plain text with a `+` in a `geo:`
        // URI is searched as text.
        listOf("Zürich 9G8F+6, Switzerland", "Zürich 9G8F+ Switzerland", "Zürich 9G8+6X, Switzerland").forEach {
            assertTrue(mayBePointBeingTyped(it), it)
        }
        assertEquals(GeoInput.Query("London WC2H 9JQ UK"), parseGeoInput("geo:0,0?q=London+WC2H+9JQ+UK"))
        // Typed one character at a time, the code is never search text: held, read by its town or a point.
        for (typed in listOf(
            "9G8F+6X (Home)",
            "8FVC9G8F+6X 8001",
            "geo:0,0?q=8FVC9G8F+6X+8001",
            "Zürich 9G8F+6X, Switzerland",
            "Zürich 9G8F+6X (Home)",
            "Zürich 8FVC9G8F+6X Switzerland",
            "geo:0,0?q=Lugano+2X32%2BXJ(Home)",
            "geo:0,0?q=Lugano+2X32%2BXJ+Switzerland",
            "geo:0,0?q=Zürich+9G8F+6X+Switzerland",
            "geo:0,0?q=Zürich+8FVC9G8F+6X+Switzerland",
        )) {
            // From the code's 4th character on (the first 3 may go out, as house numbers look the same).
            val codeStart = typed.substringAfter("q=").let { typed.length - it.length + it.indexOfFirst(Char::isDigit) }
            for (i in codeStart + 4..typed.length) {
                val text = typed.take(i)
                val geo = parseGeoInput(text, GeoPoint(47.37, 8.54))
                val searchText = (geo as? GeoInput.Query)?.text ?: text
                assertTrue(
                    geo is GeoInput.Point || plusCodeNearTown(searchText) != null || mayBePointBeingTyped(text),
                    text,
                )
            }
        }
    }

    @Test
    fun aPlusCodeWithThePostcodeBeforeItsTownWaitsForTheTown() {
        // The postcode comes before the town's first letter: until then the code would go out as text.
        for ((typed, postcode, town) in listOf(
            Triple("9G8F+6X 8001 Zürich", "8001", "Zürich"),
            Triple("2x32+xj, 6900 Lugano", "6900", "Lugano"),
            Triple("9G8F+6XQ 8001, Zürich", "8001", "Zürich"),
            Triple("8FVC9G8F+6X 8001 Zürich", "8001", "Zürich"),
            Triple("geo:0,0?q=9G8F%2B6X+8001+Zürich", "8001", "Zürich"),
            Triple("geo:0,0?q=8FVC9G8F+6X+8001+Zürich", "8001", "Zürich"),
            Triple("geo:0,0?q=8FVC9G8F+6X+8001%2C+Zürich", "8001", "Zürich"),
            // Postcodes with a hyphen (Poland, Portugal, Japan).
            Triple("9G8F+6X 00-950 Warszawa", "00-950", "Warszawa"),
            Triple("geo:0,0?q=9G8F%2B6X+1000-001+Lisboa", "1000-001", "Lisboa"),
        )) {
            val townStart = typed.lastIndexOf(town)
            for (i in typed.indexOf(postcode) + 1..townStart) {
                assertTrue(mayBePointBeingTyped(typed.take(i)), typed.take(i))
            }
            // From the town's first letter on, the town is looked up alone.
            assertFalse(mayBePointBeingTyped(typed.take(townStart + 1)), typed.take(townStart + 1))
        }
        assertEquals(PlusCodeNearTown("9G8F+6X", "8001 Zürich"), plusCodeNearTown("9G8F+6X 8001 Zürich"))
        // Digits after something that is no code a town would place stay a text search.
        for (text in listOf("9G8+6X 8001", "9G8F+6 8001", "9G8F 6X 8001", "2222 8001", "9G8F+6X 8001 2.5")) {
            assertFalse(mayBePointBeingTyped(text), text)
        }
    }

    @Test
    fun aFullPlusCodeWithItsTownInAGeoUriIsItsOwnPoint() {
        val full = assertNotNull(point("8FVC9G8F+6X"))
        // Its `+` escaped or typed, the town after an escaped or typed space, with or without a label.
        listOf(
            "geo:0,0?q=8FVC9G8F%2B6X+Z%C3%BCrich",
            "geo:0,0?q=8FVC9G8F%2B6X%20Zürich",
            "geo:0,0?q=8FVC9G8F+6X+Zürich",
            "geo:0,0?q=8fvc9g8f+6x,+Z%C3%BCrich,+Switzerland",
            "geo:0,0?q=+8FVC9G8F+6X++Zürich+",
        ).forEach { uri ->
            val read = assertIs<GeoInput.Point>(parseGeoInput(uri, GeoPoint(10.0, 10.0)), uri)
            assertEquals(full, read.point, uri)
            assertEquals(18.0, read.zoom, uri)
            assertNull(read.label, uri)
        }
        val labelled = assertIs<GeoInput.Point>(parseGeoInput("geo:0,0?q=8FVC9G8F+6X+Zürich(Home)&z=15"))
        assertEquals(GeoInput.Point(full, label = "Home", zoom = 15.0), labelled)
        // A short code's `+` may be a space: with a town that stays its town's search; no code, no point.
        assertEquals(GeoInput.Query("9G8F+6X Zürich"), parseGeoInput("geo:0,0?q=9G8F%2B6X+Zürich", GeoPoint(47.37, 8.54)))
        assertEquals(GeoInput.Query("8FVC9G8 6X Zürich"), parseGeoInput("geo:0,0?q=8FVC9G8+6X+Zürich"))
    }

    @Test
    fun aShortPlusCodeIsPlacedNearItsTown() {
        val lugano = GeoPoint(46.0038, 8.9512)
        assertEquals(18.0, plusCodeNearTown("2X32+XJ Lugano")?.placedNear(lugano)?.zoom)
        assertNear(GeoPoint(46.005, 8.9515), plusCodeNearTown("2X32+XJ Lugano")?.placedNear(lugano)?.point, 2e-4)
        // The same code near Zürich is 110 km north: the town decides.
        assertNear(GeoPoint(47.005, 8.9515), point("2X32+XJ", GeoPoint(47.3769, 8.5417)), 2e-4)
    }

    @Test
    fun anUnfinishedPlusCodeBeforeALabelInTheBarWaitsForSearch() {
        for (text in listOf(
            "9G8F+6(H",
            "9G8F+6 (H",
            "9G8F+(H",
            "9G8F+ (Home)",
            "9G8F+6(",
            "9G8F+6()",
            "9G8F(H",
            "8FVC9G8F+6(Ho",
            "8FVC9G8F+(Ho",
            "8FVC9G8F+ (Home)",
            "Zürich 9G8F+6(Ho",
            "Zürich 9G8F+(Ho",
            "Zürich 9G8F(Ho",
            "Zürich 8FVC9G8F+6(Ho",
            "9G8F+6 Zürich(Ho",
            "9G8F+6X, (Home)",
        )) {
            assertTrue(mayBePointBeingTyped(text), text)
        }
        // Text after `)` makes it no label, and normal words or short tails in brackets stay searches.
        for (text in listOf(
            "9G8F+6 (Home) x",
            "9G8F+ (Home) x",
            "9G8F+6X (Home) x",
            "Zürich 9G8 (Home)",
            "Café (Home)",
            "Route 66 (Zürich)",
            "8001 (Zürich)",
            "1.5 (km)",
            "12.05-14.30 (Monday)",
        )) {
            assertFalse(mayBePointBeingTyped(text), text)
        }
    }

    @Test
    fun aFullPlusCodeWithASpaceInAGeoUriIsReadAndHeldWhileTyped() {
        val zurich = assertNotNull(point("8FVC9G8F+6X"))
        for ((uri, expectedLabel, expectedZoom) in listOf(
            Triple("geo:0,0?q=8FVC9G8F 6X", null, 18.0),
            Triple("geo:0,0?q=8FVC9G8F%206X", null, 18.0),
            Triple("geo:0,0?q=8fvc9g8f 6x", null, 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X(Home)", "Home", 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X (Home)", "Home", 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X%28Home%29", "Home", 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X(Ho", "Ho", 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X Zürich", null, 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X, Zürich, Switzerland", null, 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X 8001", null, 18.0),
            Triple("geo:0,0?q=Zürich 8FVC9G8F 6X", null, 18.0),
            Triple("geo:0,0?q=Zürich, Switzerland, 8FVC9G8F 6X", null, 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X+Zürich", null, 18.0),
            Triple("geo:0,0?q=8FVC9G8F 6X&z=15", null, 15.0),
        )) {
            val read = assertIs<GeoInput.Point>(parseGeoInput(uri, GeoPoint(10.0, 10.0)), uri)
            assertEquals(zurich, read.point, uri)
            assertEquals(expectedLabel, read.label, uri)
            assertEquals(expectedZoom, read.zoom, uri)
        }
        // Typing past the space (1 character after, comma, label, percent escape or town + partial code) waits for Search.
        for (typed in listOf(
            "geo:0,0?q=8FVC9G8F 6",
            "geo:0,0?q=8FVC9G8F%206",
            "geo:0,0?q=8FVC9G8F 6(Ho",
            "geo:0,0?q=8FVC9G8F 6 (Home)",
            "geo:0,0?q=8FVC9G8F 6%28Ho",
            "geo:0,0?q=8FVC9G8F 6 Zürich",
            "geo:0,0?q=Zürich 8FVC9G8F 6",
            "geo:0,0?q=8FVC9G8F 6X,",
            "geo:0,0?q=8FVC9G8F 6%2",
            "geo:0,0?q=8FVC9G8F 6X%2",
        )) {
            assertTrue(mayBePointBeingTyped(typed), typed)
        }
        // Typed one character at a time, nothing is ever searched.
        for (typed in listOf(
            "geo:0,0?q=8FVC9G8F 6X",
            "geo:0,0?q=8FVC9G8F 6X (Home)",
            "geo:0,0?q=8FVC9G8F%206X",
            "geo:0,0?q=8FVC9G8F 6X Zürich",
        )) {
            val start = typed.indexOf("q=") + 2
            val sent =
                (start + 1..typed.length)
                    .map { typed.take(it) }
                    .filter { ((parseGeoInput(it, Fixtures.zurich.centre) as? GeoInput.Query)?.text?.length ?: 0) >= 3 }
                    .filterNot { mayBePointBeingTyped(it) }
            assertEquals(emptyList(), sent, typed)
        }
        // Short codes/postcodes with a space, invalid OLC prefixes, digits-only words, text after `)` and plain bar text stay searches.
        for (query in listOf(
            "geo:0,0?q=9G8F 6X",
            "geo:0,0?q=3584 CX",
            "geo:0,0?q=WC2H 9JQ",
            "geo:0,0?q=CF24 4HQ",
            "geo:0,0?q=WFVC9G8F 6X",
            "geo:0,0?q=22222222 22",
            "geo:0,0?q=8FVC9G8F Zürich",
            "geo:0,0?q=8FVC9G8F Café",
            "geo:0,0?q=8FVC9G8F 67890123",
            "geo:0,0?q=8FVC9G8F 6W(Home) x",
        )) {
            assertIs<GeoInput.Query>(parseGeoInput(query, Fixtures.zurich.centre), query)
            assertFalse(mayBePointBeingTyped(query), query)
        }
        assertNull(parseGeoInput("8FVC9G8F 6X", Fixtures.zurich.centre))
        assertFalse(mayBePointBeingTyped("8FVC9G8F 6X"))
    }
}
