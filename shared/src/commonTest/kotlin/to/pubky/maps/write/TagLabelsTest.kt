package to.pubky.maps.write

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class TagLabelsTest {
    private fun valid(text: String) = assertIs<LabelResult.Valid>(tagLabel(text)).label

    @Test
    fun labelsFollowTheSpecRules() {
        assertEquals("cafe", valid("Café"))
        assertEquals("strasse", valid("Straße"))
        assertEquals("good-coffee", valid("  Good   coffee "))
        assertEquals("fast-food", valid("fast_food"))
        assertEquals("ab", valid("a:b"))
        assertEquals("ab", valid("a,b"))
        assertEquals("smorrebrod", valid("Smørrebrød"))
        // Other scripts are kept as they are.
        assertEquals("咖啡", valid("咖啡"))
        assertEquals(TAG_LABEL_MAX, valid("a".repeat(TAG_LABEL_MAX)).length)
    }

    @Test
    fun theSpecsWhitespaceInsideALabelBecomesADash() {
        for (c in SPEC_WHITESPACE) {
            val code = "U+" + c.code.toString(16)
            // A Japanese keyboard types U+3000 between words, a French one U+202F before a colon.
            assertEquals("good-coffee", valid("${c}Good$c${c}coffee$c"), code)
            assertIs<LabelResult.Invalid>(tagLabel("$c"), code)
        }
        assertEquals("ラーメン-屋", valid("ラーメン\u3000屋"))
    }

    @Test
    fun inlineFeedbackIsSilentWhileValidUnderSixteenAndShowsCounterOrErrorOnlyWhenNeeded() {
        assertNull(inlineTagFeedback(""))
        assertNull(inlineTagFeedback("   "))
        assertNull(inlineTagFeedback("Café crème"))
        assertNull(inlineTagFeedback("a".repeat(15)))

        val sixteen = inlineTagFeedback("a".repeat(16))
        assertEquals(InlineTagFeedback("16\u00A0/\u00A020", isError = false), sixteen)
        assertEquals(InlineTagFeedback("20\u00A0/\u00A020", isError = false), inlineTagFeedback("a".repeat(20)))
        assertEquals(InlineTagFeedback("21\u00A0/\u00A020", isError = true), inlineTagFeedback("a".repeat(21)))
        assertEquals(InlineTagFeedback("Type a word for the tag.", isError = true), inlineTagFeedback(":,"))
    }

    @Test
    fun spaceCommaAndDoneSubmitSilentlyAndKeepTheFieldOpen() {
        val mine = setOf("cozy")
        assertEquals(InlineTagInputResult(text = "", submit = "cafe"), inlineTagInput("Café", "Café ", mine))
        assertEquals(InlineTagInputResult(text = "", submit = "cafe"), inlineTagInput("Café", "Café,", mine))
        assertEquals(InlineTagInputResult(text = "", submit = "good-coffee"), inlineTagInput("good", "good coffee ", mine))
        assertEquals(InlineTagInputResult(text = "", submit = null), inlineTagInput("", " ", mine))
        assertEquals(InlineTagInputResult(text = "", submit = null), inlineTagInput("coz", "cozy ", mine))
        assertEquals(InlineTagInputResult(text = ":"), inlineTagInput(":", ": ", mine))

        assertEquals(InlineTagDoneResult(text = "", close = true), inlineTagDone("  ", mine))
        assertEquals(InlineTagDoneResult(text = "", submit = "cafe-creme", close = false), inlineTagDone("Café crème", mine))
        assertEquals(InlineTagDoneResult(text = ":"), inlineTagDone(":", mine))
    }

    @Test
    fun emptyAndLongLabelsAreRefusedWithAReason() {
        assertIs<LabelResult.Invalid>(tagLabel("   "))
        assertIs<LabelResult.Invalid>(tagLabel(":,"))
        val long = assertIs<LabelResult.Invalid>(tagLabel("a".repeat(TAG_LABEL_MAX + 1)))
        assertEquals("A tag has at most 20 characters (21 now).", long.reason)
    }

    @Test
    fun suggestionsAreThePlacesTopTagsThenItsCategoryWords() {
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        "https://www.openstreetmap.org/node/1",
                        "Schober",
                        GeoPoint(47.0, 8.0),
                        null,
                        PlaceSource.Map,
                        category = "Café",
                    ),
                card =
                    PlaceCardInfo(
                        id = "p1",
                        uri = "https://www.openstreetmap.org/node/1",
                        name = "Schober",
                        type = null,
                        category = "amenity/cafe",
                        address = null,
                        lat = null,
                        lon = null,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = emptyList(),
                        collections = 0,
                        facts = mapOf("cuisine" to "coffee_shop;cake"),
                    ),
                social =
                    PlaceSocial(
                        tags = listOf(PlaceTag("hot-chocolate", 2, emptyList(), false), PlaceTag("cozy", 5, emptyList(), false)),
                        resourceIds = emptyList(),
                        replyCount = 0,
                        embedCount = 0,
                    ),
            )

        val suggestions = tagSuggestions(page, mine = setOf("cozy"))

        assertEquals("hot-chocolate", suggestions.first())
        assertEquals(setOf("hot-chocolate", "cafe", "coffee-shop", "cake"), suggestions.toSet())
    }

    @Test
    fun suggestionsAreCappedAtSix() {
        val many = (1..10).map { PlaceTag("tag-$it", 20 - it, emptyList(), false) }
        val page =
            PlacePageState(
                place = PlaceRef("https://www.openstreetmap.org/node/1", "Schober", GeoPoint(47.0, 8.0), null, PlaceSource.Map),
                social = PlaceSocial(many, emptyList(), 0, 0),
            )
        assertEquals(listOf("tag-1", "tag-2", "tag-3", "tag-4", "tag-5", "tag-6"), tagSuggestions(page, emptySet()))
    }

    @Test
    fun withoutAPageThereIsNothingToSuggest() {
        assertEquals(emptyList(), tagSuggestions(null, emptySet()))
    }
}
