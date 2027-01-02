package to.pubky.maps.write

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypedPostsTest {
    private val point = GeoPoint(47.376887, 8.541694)

    @Test
    fun aDraftCanBePostedOnlyWithWhatTheSpecRequires() {
        assertTrue(TypedDraft.Paid(accepted = true, methods = listOf(PaidHow.Lightning, PaidHow.Onchain)).canPost())
        assertTrue(TypedDraft.Paid(accepted = false, methods = listOf(PaidHow.LightningContactless)).canPost())
        assertFalse(TypedDraft.Paid(accepted = true, methods = emptyList()).canPost(), "needs at least one method")
        assertFalse(
            TypedDraft.Paid(accepted = true, methods = listOf(PaidHow.Lightning, PaidHow.Lightning)).canPost(),
            "methods must not repeat",
        )
        assertFalse(TypedDraft.Rating(0, null).canPost(), "no stars yet")
        assertFalse(TypedDraft.Rating(11, null).canPost(), "max 10 half stars")
        assertTrue(TypedDraft.Rating(7, null).canPost(), "3.5 stars")
        assertFalse(TypedDraft.Rating(6, "x".repeat(2001)).canPost())
        assertFalse(TypedDraft.Facts(emptyMap(), "  ").canPost(), "facts need at least one tag")
        assertTrue(TypedDraft.Facts(mapOf("wheelchair" to "yes"), null).canPost())
        assertFalse(TypedDraft.Facts(mapOf("bad key" to "yes"), null).canPost())
        assertFalse(TypedDraft.Condition("bad", ConditionIs.Broken, null).canPost())
        assertFalse(TypedDraft.Condition("amenity=bench", ConditionIs.Broken, "é".repeat(281)).canPost())
        assertTrue(TypedDraft.Condition("amenity=bench", ConditionIs.Broken, "é".repeat(280)).canPost())
        assertFalse(TypedDraft.Found(" ", where = FoundWhere.Place).canPost(), "a find needs its scientific name")
        assertFalse(TypedDraft.Found("Bufo bufo", count = 0, where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", count = 10_001, where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", eventDate = "2026-13-40", where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", eventDate = "2026-02-31", where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", eventDate = "2025-02-29", where = FoundWhere.Place).canPost())
        assertTrue(TypedDraft.Found("Bufo bufo", eventDate = "2024-02-29", where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", embed = "https://", where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", embed = "https://example.org/with space", where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", embed = "https://[::1", where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", embed = "HTTPS://example.org/", where = FoundWhere.Place).canPost())
        assertFalse(
            TypedDraft.Found("Bufo bufo", embed = "https://example.org/" + "a".repeat(1005), where = FoundWhere.Place).canPost(),
        )
        assertFalse(TypedDraft.Paid(true, listOf(PaidHow.Lightning), note = "bad\u0000note").canPost())
        assertFalse(TypedDraft.Rating(6, "bad\u0007text").canPost())
        assertFalse(TypedDraft.Facts(mapOf("wheelchair" to "yes\u0000")).canPost())
        assertFalse(TypedDraft.Found("Bufo\u0000bufo", where = FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Condition("amenity=bench\u0000", ConditionIs.Broken, null).canPost())
        assertTrue(
            TypedDraft
                .Found(
                    scientificName = "Bufo bufo",
                    vernacularName = "Common toad",
                    count = 10_000,
                    eventDate = "2026-09-12",
                    embed = "https://www.wikidata.org/wiki/Q14056",
                    where = FoundWhere.Place,
                ).canPost(),
        )
    }

    @Test
    fun aDraftIsSentTrimmedWithBlankTextsAsNone() {
        assertEquals(
            TypedDraft.Facts(mapOf("wheelchair" to "yes"), null),
            TypedDraft.Facts(mapOf("wheelchair" to " yes "), " 　").trimmed(),
        )
        assertEquals(
            TypedDraft.Found(
                scientificName = "Cantharellus cibarius",
                vernacularName = null,
                count = 2,
                embed = "https://www.wikidata.org/wiki/Q188749",
                where = FoundWhere.Place,
            ),
            TypedDraft
                .Found(
                    scientificName = "  Cantharellus cibarius ",
                    vernacularName = "  ",
                    count = 2,
                    embed = " http://wikidata.org/wiki/q188749/ ",
                    where = FoundWhere.Place,
                ).trimmed(),
        )
    }

    @Test
    fun conditionsLastAsTheSpecSaysAndPrefillFromPlaceTags() {
        assertEquals(7, conditionLifetimeDays("amenity=drinking_water"))
        assertEquals(3, conditionLifetimeDays("amenity=toilets"))
        assertEquals(14, conditionLifetimeDays("highway=path"))
        assertEquals(30, conditionLifetimeDays("amenity=bench"))
        assertEquals(14, conditionLifetimeDays("amenity=shelter"))
        assertEquals(7, conditionLifetimeDays("amenity=waste_basket"))

        assertEquals("amenity=toilets", prefillConditionAbout("amenity/toilets", emptyMap()))
        assertEquals("amenity=shelter", prefillConditionAbout(null, mapOf("amenity" to "shelter")))
        assertEquals("highway=footway", prefillConditionAbout("highway/footway", emptyMap()))
        assertEquals("tourism=museum", prefillConditionAbout("tourism/museum", emptyMap()))
        assertNull(prefillConditionAbout(null, emptyMap()), "unknown place must not prefill Drinking water")
        assertNull(prefillConditionAbout(null, mapOf("outdoor_seating" to "yes")))
    }

    @Test
    fun builtInSpeciesKeepTheEightVerifiedWikidataPairs() {
        assertEquals(
            listOf(
                Triple("Cantharellus cibarius", "Chanterelle", "https://www.wikidata.org/wiki/Q188749"),
                Triple("Boletus edulis", "Porcini", "https://www.wikidata.org/wiki/Q19740"),
                Triple("Morchella esculenta", "Morel", "https://www.wikidata.org/wiki/Q1129282"),
                Triple("Craterellus cornucopioides", "Black trumpet", "https://www.wikidata.org/wiki/Q857903"),
                Triple("Macrolepiota procera", "Parasol mushroom", "https://www.wikidata.org/wiki/Q243381"),
                Triple("Amanita muscaria", "Fly agaric", "https://www.wikidata.org/wiki/Q131227"),
                Triple("Allium ursinum", "Wild garlic", "https://www.wikidata.org/wiki/Q130882"),
                Triple("Sambucus nigra", "Elder", "https://www.wikidata.org/wiki/Q22701"),
            ),
            BuiltInSpecies.map { Triple(it.scientificName, it.commonName, it.wikidataUrl) },
        )
    }

    @Test
    fun factQuestionsAdaptToPlaceTypeWithoutRawTagKeysInLabels() {
        val cafe = factQuestionsFor("amenity/cafe")
        assertTrue(cafe.any { it.key == "outdoor_seating" })
        assertTrue(cafe.none { it.key == "shelter" })
        val wifi = cafe.first { it.key == "internet_access" }
        assertEquals("Wi-Fi", wifi.options.first { it.value == "wlan" }.label)

        val trail = factQuestionsFor("highway/path")
        assertTrue(trail.any { it.key == "drinking_water" })
        assertTrue(trail.any { it.key == "shelter" })
        assertTrue(trail.none { it.key == "outdoor_seating" })

        assertEquals("Step-free entrance", formatFactTag("wheelchair", "yes"))
        assertEquals("No accessible toilet", formatFactTag("toilets:wheelchair", "no"))
    }

    @Test
    fun aFindOnAMappedPlaceIsAtThatPlaceByDefault() {
        val choices = FoundChoices.of("https://www.openstreetmap.org/way/5", point)
        assertEquals(listOf(FoundChoice.Place, FoundChoice.Coarse, FoundChoice.Exact), choices.offered)
        assertEquals(FoundChoice.Place, choices.default)
        assertEquals(FoundWhere.Place, choices.where(choices.default!!))
    }

    @Test
    fun aFindOnANodesPageIsRoundedTheNodeIsAPoint() {
        val choices = FoundChoices.of("https://www.openstreetmap.org/node/270803095", point)
        assertEquals(listOf(FoundChoice.Coarse, FoundChoice.Exact), choices.offered, "a node's link is its exact point")
        assertEquals(FoundChoice.Coarse, choices.default)
        assertTrue(FoundChoices.of("https://www.openstreetmap.org/node/1", null).offered.isEmpty())
        assertEquals(FoundChoice.Place, FoundChoices.of("https://www.openstreetmap.org/relation/1682248", null).default)
    }

    @Test
    fun aMapAppsLinkIsNeverTheFindsPlaceItMayNameAnExactPoint() {
        val google = "https://www.google.com/maps/@47.376912,8.541694,17z"
        val withPoint = FoundChoices.of(google, point)
        assertEquals(listOf(FoundChoice.Coarse, FoundChoice.Exact), withPoint.offered)
        assertEquals(FoundChoice.Coarse, withPoint.default)
        assertEquals(FoundChoice.Coarse, withPoint.chosen(FoundChoice.Place), "a choice not offered falls back to the default")
        val noPoint = FoundChoices.of(google, null)
        assertTrue(noPoint.offered.isEmpty())
        assertNull(TypedForm(kind = TypedKind.Found, scientificName = "Bufo bufo").draft(noPoint), "nowhere to place it")
    }

    @Test
    fun aFindAtAPointIsRoundedToAboutOneKilometreUnlessTheUserPicksTheExactPoint() {
        val choices = FoundChoices.of("geo:47.37689,8.54169", null)
        assertEquals(listOf(FoundChoice.Coarse, FoundChoice.Exact), choices.offered, "never the bare point by itself")
        assertEquals(FoundChoice.Coarse, choices.default)
        val coarse = choices.where(FoundChoice.Coarse) as FoundWhere.Coarse
        assertEquals(47.37689, coarse.point.lat, 1e-9)
        assertEquals("About 1 km around it (47.38, 8.54)", foundChoiceText(FoundChoice.Coarse, choices.point))
        assertEquals(FoundWhere.Exact(choices.point!!), choices.where(FoundChoice.Exact))
    }

    @Test
    fun theFormKeepsEveryKindAndMakesTheChosenOnesDraft() {
        val choices = FoundChoices.of("geo:47.37689,8.54169", null)
        val form = TypedForm(kind = TypedKind.Found, scientificName = "Morchella", count = "3", ratingText = "kept")
        assertEquals(TypedDraft.Found("Morchella", count = 3, where = choices.where(FoundChoice.Coarse)), form.draft(choices))
        assertEquals(TypedDraft.Rating(0, "kept"), form.copy(kind = TypedKind.Rating).draft(choices))
        assertNull(form.copy(count = "1e3").draft(choices), "a count that is no whole number")
        assertEquals(
            TypedDraft.Found("Morchella", count = 3, where = FoundWhere.Exact(choices.point!!)),
            form.copy(found = FoundChoice.Exact).draft(choices),
        )
    }

    @Test
    fun twoDecimalsRoundsAsTheCoreDoes() {
        assertEquals("47.38", twoDecimals(47.376887))
        assertEquals("8.50", twoDecimals(8.4999))
        assertEquals("-0.01", twoDecimals(-0.0051))
        assertEquals("0.00", twoDecimals(-0.0049))
        assertEquals("-8.54", twoDecimals(-8.545))
        assertEquals("47.01", twoDecimals(47.005))
    }

    @Test
    fun summariesSayWhatThePostSays() {
        assertEquals(
            "Paid with Lightning, On-chain",
            TypedDraft.Paid(true, listOf(PaidHow.Lightning, PaidHow.Onchain)).summary(),
        )
        assertEquals(
            "Bitcoin refused (Lightning)",
            TypedDraft.Paid(false, listOf(PaidHow.Lightning)).summary(),
        )
        assertEquals(
            "Toilet: closed · Locked at night",
            TypedDraft.Condition("amenity=toilets", ConditionIs.Closed, "Locked at night").summary(),
        )
        assertEquals("★ 3.5", TypedDraft.Rating(7, null).summary())
        assertEquals(
            "Step-free entrance · Accessible toilet",
            TypedDraft.Facts(mapOf("wheelchair" to "yes", "toilets:wheelchair" to "yes")).summary(),
        )
        assertEquals(
            "Chanterelle (Cantharellus cibarius) · 12",
            TypedDraft.Found("Cantharellus cibarius", "Chanterelle", 12, where = FoundWhere.Place).summary(),
        )
    }

    @Test
    fun factLinksNormalizeValidateAndFormatWithoutManglingUnderscores() {
        assertEquals("https://cafe.example", normalizeFactLink(FactLinkKind.Website, "cafe.example"))
        assertEquals("https://cafe.example/menu_2026", normalizeFactLink(FactLinkKind.Menu, "https://cafe.example/menu_2026"))
        assertEquals("https://book.cafe.example", normalizeFactLink(FactLinkKind.Booking, "book.cafe.example"))
        assertEquals("https://www.instagram.com/cafe_zurich/", normalizeFactLink(FactLinkKind.Instagram, "@cafe_zurich"))
        assertEquals("https://www.facebook.com/cafe_zurich", normalizeFactLink(FactLinkKind.Facebook, "cafe_zurich"))
        assertEquals(
            "https://www.tripadvisor.com/Restaurant_Review-g188113.html",
            normalizeFactLink(FactLinkKind.Tripadvisor, "https://www.tripadvisor.com/Restaurant_Review-g188113.html"),
        )

        assertNull(normalizeFactLink(FactLinkKind.Website, "javascript:alert(1)"))
        assertNull(normalizeFactLink(FactLinkKind.Tripadvisor, "https://example.com/place"))
        assertEquals("Enter a valid website address", factLinkError(FactLinkKind.Website, "tel:12345"))
        assertEquals("Enter an Instagram link or @handle", factLinkError(FactLinkKind.Instagram, "https://example.com/a"))
        assertEquals("Enter a Tripadvisor link", factLinkError(FactLinkKind.Tripadvisor, "https://example.com/a"))
        val tooLong = "https://example.com/" + "a".repeat(TypedLimits.TAG_VALUE_MAX)
        assertNull(normalizeFactLink(FactLinkKind.Website, tooLong))
        assertEquals("Too long (max ${TypedLimits.TAG_VALUE_MAX} characters)", factLinkError(FactLinkKind.Website, tooLong))

        assertEquals("Website: cafe.example", formatFactTag("website", "https://cafe.example"))
        assertEquals("Menu: cafe.example/menu_2026", formatFactTag("website:menu", "https://cafe.example/menu_2026"))
        assertEquals("Instagram: www.instagram.com/cafe_zurich", formatFactTag("contact:instagram", "@cafe_zurich"))
        assertEquals("Facebook: www.facebook.com/cafe_zurich", formatFactTag("contact:facebook", "cafe_zurich"))
        assertEquals(
            "Tripadvisor: www.tripadvisor.com/Restaurant_Review-g188113.html",
            formatFactTag("contact:tripadvisor", "https://www.tripadvisor.com/Restaurant_Review-g188113.html"),
        )
        assertNull(factLinkUrl("website", "javascript:alert(1)"))

        val choices = FoundChoices.of("geo:47.37689,8.54169", null)
        val linkDraft =
            TypedForm(
                kind = TypedKind.Facts,
                factLinkKind = FactLinkKind.Instagram,
                factLinkValue = "@cafe_zurich",
            ).draft(choices) as TypedDraft.Facts
        assertEquals(mapOf("contact:instagram" to "https://www.instagram.com/cafe_zurich/"), linkDraft.tags)
        assertTrue(linkDraft.canPost())
        assertNull(
            TypedForm(
                kind = TypedKind.Facts,
                factTags = mapOf("wheelchair" to "yes"),
                factLinkKind = FactLinkKind.Website,
                factLinkValue = "javascript:alert(1)",
            ).draft(choices),
        )
    }

    @Test
    fun hazardDraftsCheckHeadingOtherNoteAndLocalRulesSeparately() {
        val choices = FoundChoices.of("geo:47.37689,8.54169", null)
        assertTrue(TypedDraft.Hazard(HazardKind.Obstacle, heading = 0, note = null).canPost())
        assertTrue(TypedDraft.Hazard(HazardKind.Accident, heading = 359, note = "Lane closed").canPost())
        assertFalse(TypedDraft.Hazard(HazardKind.Accident, heading = -1).canPost())
        assertFalse(TypedDraft.Hazard(HazardKind.Accident, heading = 360).canPost())
        assertFalse(TypedDraft.Hazard(HazardKind.Accident, note = "é".repeat(281)).canPost())
        assertFalse(TypedDraft.Hazard(HazardKind.Other, note = "  ").canPost(), "other requires a note")
        assertTrue(TypedDraft.Hazard(HazardKind.Other, note = "  Rockfall ").canPost())
        assertEquals(TypedDraft.Hazard(HazardKind.Ice, heading = 90, note = null), TypedDraft.Hazard(HazardKind.Ice, 90, "  ").trimmed())

        // Speed cameras and police are gated by their own independent switches.
        val visibleNeither = HazardKind.visibleFor(allowSpeedCameras = false, allowPolice = false)
        assertFalse(HazardKind.SpeedCamera in visibleNeither)
        assertFalse(HazardKind.Police in visibleNeither)
        val visibleCamOnly = HazardKind.visibleFor(allowSpeedCameras = true, allowPolice = false)
        assertTrue(HazardKind.SpeedCamera in visibleCamOnly)
        assertFalse(HazardKind.Police in visibleCamOnly)
        val visiblePoliceOnly = HazardKind.visibleFor(allowSpeedCameras = false, allowPolice = true)
        assertFalse(HazardKind.SpeedCamera in visiblePoliceOnly)
        assertTrue(HazardKind.Police in visiblePoliceOnly)

        val camForm = TypedForm(kind = TypedKind.Hazard, hazardType = HazardKind.SpeedCamera, hazardHeading = "120")
        assertNull(camForm.draft(choices, allowSpeedCameraHazards = false, allowPoliceHazards = true))
        assertEquals(
            TypedDraft.Hazard(HazardKind.SpeedCamera, 120, null),
            camForm.draft(choices, allowSpeedCameraHazards = true, allowPoliceHazards = false),
        )
        val policeForm = TypedForm(kind = TypedKind.Hazard, hazardType = HazardKind.Police)
        assertNull(policeForm.draft(choices, allowSpeedCameraHazards = true, allowPoliceHazards = false))
        assertEquals(
            TypedDraft.Hazard(HazardKind.Police, null, null),
            policeForm.draft(choices, allowSpeedCameraHazards = false, allowPoliceHazards = true),
        )
    }
}
