package to.pubky.maps.osm

import androidx.compose.runtime.saveable.SaverScope
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.OVERNIGHT_CATEGORY
import to.pubky.maps.search.OsmPlaceCategory
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.OvernightFilters
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.matchesOvernightFilter
import to.pubky.maps.search.osmPlaceCategories
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Add a missing place asks a new motorhome site, campsite or car park what the Overnight filters read. */
class OsmSiteServicesTest {
    private val categories = osmPlaceCategories()

    private fun category(
        key: String,
        value: String,
    ): OsmPlaceCategory = categories.first { it.tag == OsmTag(key, value) }

    private val caravanSite = category("tourism", "caravan_site")
    private val campSite = category("tourism", "camp_site")
    private val parking = category("amenity", "parking")
    private val cafe = category("amenity", "cafe")

    private val allYes = OsmSiteService.entries.associateWith { true } + (OsmSiteService.Fee to false)
    private val allNo = OsmSiteService.entries.associateWith { false } + (OsmSiteService.Fee to true)

    /** The place as an Overnight search lists it once OpenStreetMap has it with [tags]. */
    private fun listed(
        tags: Map<String, String>,
        kind: PlaceKind,
        point: GeoPoint,
    ): SearchResult =
        SearchResult(
            place =
                PlaceRef(
                    uri = "osm:node/1",
                    name = tags["name"],
                    point = point,
                    osm = OsmId(OsmType.Node, 1),
                    source = PlaceSource.Map,
                    facts = tags,
                ),
            kind = kind,
            osmDetails = OsmDetails.from(tags),
        )

    private val everyServiceFilter =
        listOf(
            OvernightFilters(free = true),
            OvernightFilters(power = true),
            OvernightFilters(water = true),
            OvernightFilters(dump = true),
            OvernightFilters(toilets = true),
            OvernightFilters(showers = true),
            OvernightFilters(dogs = true),
            OvernightFilters(laundry = true),
        )

    @Test
    fun aCampsiteAddedWithItsServicesPassesEveryOvernightFilterThatReadsThem() {
        // A campsite near Nairobi that has it all, free, and one near Tokyo that has none of it and charges.
        val nairobi = GeoPoint(-1.2921, 36.8219)
        val full = buildOsmCreateTags(OsmAddPlaceFormState(category = campSite, name = "Karura Camp", services = allYes))
        assertEquals("yes", full["power_supply"])
        assertEquals("yes", full["water_point"])
        assertEquals("no", full["fee"])
        assertEquals("yes", full["motorhome"])
        val site = listed(full, PlaceKind.CampSite, nairobi)
        assertTrue(OVERNIGHT_CATEGORY.admits("tourism", "camp_site", full))
        for (filter in everyServiceFilter) assertTrue(site.matchesOvernightFilter(filter), "$filter")
        assertTrue(site.matchesOvernightFilter(everyServiceFilter.reduce(::both)))

        val bare = buildOsmCreateTags(OsmAddPlaceFormState(category = campSite, name = "Okutama Camp", services = allNo))
        val none = listed(bare, PlaceKind.CampSite, GeoPoint(35.8098, 139.0965))
        for (filter in everyServiceFilter) assertFalse(none.matchesOvernightFilter(filter), "$filter")
        // A campsite that turns motorhomes away is no overnight site for one.
        assertFalse(OVERNIGHT_CATEGORY.admits("tourism", "camp_site", bare))
    }

    @Test
    fun theNewSitesPageSaysWhatWasAnswered() {
        val tags = buildOsmCreateTags(OsmAddPlaceFormState(category = caravanSite, services = allYes))
        val details = assertNotNull(OsmDetails.from(tags))
        assertEquals("Power hookup", details.powerSupply)
        assertEquals("Fresh water", details.waterPoint)
        assertEquals("Dump station", details.dumpStation)
        assertEquals("Washing machine", details.laundry)
        assertEquals("Dogs allowed", details.dogs)

        val none = assertNotNull(OsmDetails.from(buildOsmCreateTags(OsmAddPlaceFormState(category = caravanSite, services = allNo))))
        assertEquals("No power", none.powerSupply)
        assertEquals("No fresh water", none.waterPoint)
        assertEquals("No toilets", none.toilets)
        assertEquals("No showers", none.shower)
        assertEquals("No dogs", none.dogs)
        assertEquals("No laundry", none.laundry)
        assertEquals("No dump station", none.dumpStation)
    }

    @Test
    fun aCarParkListsInOvernightSearchesOnlyWhenItSaysMotorhomesMayPark() {
        // São Paulo: the car park answered Motorhomes allowed, Power and Water; the next one left it out.
        val saoPaulo = GeoPoint(-23.5505, -46.6333)
        val answered =
            OsmAddPlaceFormState(
                category = parking,
                services = mapOf(OsmSiteService.Motorhomes to true, OsmSiteService.Power to true, OsmSiteService.Water to true),
            )
        val tags = buildOsmCreateTags(answered)
        assertEquals("yes", tags["motorhome"])
        assertTrue(OVERNIGHT_CATEGORY.admits("amenity", "parking", tags))
        val carPark = listed(tags, PlaceKind.Parking, saoPaulo)
        assertTrue(carPark.matchesOvernightFilter(OvernightFilters(power = true, water = true)))

        val silent = buildOsmCreateTags(answered.copy(services = answered.services - OsmSiteService.Motorhomes))
        assertFalse(OVERNIGHT_CATEGORY.admits("amenity", "parking", silent))
        val refused = buildOsmCreateTags(answered.copy(services = answered.services + (OsmSiteService.Motorhomes to false)))
        assertFalse(OVERNIGHT_CATEGORY.admits("amenity", "parking", refused))
    }

    @Test
    fun eachPlaceTypeIsAskedOnlyItsOwnServicesAndSendsOnlyThose() {
        // The place-type chips the docs name.
        assertEquals(listOf("Caravan site", "Camp site", "Parking"), listOf(caravanSite, campSite, parking).map { it.label })
        assertEquals(OsmSiteService.entries, osmSiteServicesFor(campSite))
        assertFalse(OsmSiteService.Motorhomes in osmSiteServicesFor(caravanSite))
        assertEquals(
            listOf(
                OsmSiteService.Motorhomes,
                OsmSiteService.Fee,
                OsmSiteService.Power,
                OsmSiteService.Water,
                OsmSiteService.Dump,
                OsmSiteService.Toilets,
            ),
            osmSiteServicesFor(parking),
        )
        assertEquals(emptyList(), osmSiteServicesFor(cafe))
        assertEquals(emptyList(), osmSiteServicesFor(null))

        // Answers stay in the form when the type changes, but only the chosen type's are sent.
        val asCafe = OsmAddPlaceFormState(category = cafe, name = "Café Lima", services = allYes)
        assertEquals(mapOf("amenity" to "cafe", "name" to "Café Lima"), buildOsmCreateTags(asCafe))
        assertEquals(listOf("Place type", "Name"), buildOsmCreateChanges(asCafe).map { it.label })
        val asCaravanSite = buildOsmCreateTags(asCafe.copy(category = caravanSite))
        assertNull(asCaravanSite["motorhome"])
        val asParking = buildOsmCreateTags(asCafe.copy(category = parking))
        assertNull(asParking["shower"])
        assertNull(asParking["washing_machine"])
        assertNull(asParking["dog"])
    }

    @Test
    fun reviewListsTheAnswersInTheFormsOrder() {
        val form =
            OsmAddPlaceFormState(
                category = caravanSite,
                name = "Aire de Lyon",
                services = mapOf(OsmSiteService.Dump to true, OsmSiteService.Fee to true, OsmSiteService.Showers to false),
            )
        assertEquals(
            listOf("Place type" to "Caravan site", "Name" to "Aire de Lyon", "Fee" to "Yes", "Dump station" to "Yes", "Showers" to "No"),
            buildOsmCreateChanges(form).map { it.label to it.newDisplay },
        )
    }

    @Test
    fun aWaitingNewSiteOpensWithItsAnswers() {
        val form = OsmAddPlaceFormState(category = campSite, name = "Camp Bondi", services = allYes)
        val restored = OsmAddPlaceFormState.fromTags(buildOsmCreateTags(form), category = null)
        assertEquals(campSite, restored.category)
        assertEquals(allYes, restored.services)
        // A value the form does not write is no answer.
        assertEquals(emptyMap(), OsmAddPlaceFormState.fromTags(mapOf("tourism" to "camp_site", "shower" to "hot"), null).services)
    }

    @Test
    fun theFormKeepsItsAnswersAcrossARestartOfThePage() {
        val scope = SaverScope { true }
        val form = OsmAddPlaceFormState(category = campSite, services = mapOf(OsmSiteService.Power to true, OsmSiteService.Fee to false))
        val saved = assertNotNull(with(OsmAddPlaceFormSaver) { scope.save(form) })
        assertEquals(form, OsmAddPlaceFormSaver.restore(saved))
        // A page saved before the services were asked restores with none answered.
        val older = (saved as List<*>).dropLast(1)
        assertEquals(form.copy(services = emptyMap()), OsmAddPlaceFormSaver.restore(older))
        assertNull(decodeOsmSiteServices("Power=maybe"))
        assertNull(decodeOsmSiteServices("Sauna=true"))
        assertNull(decodeOsmSiteServices("Power"))
        assertEquals(emptyMap(), decodeOsmSiteServices(""))
    }

    private fun both(
        a: OvernightFilters,
        b: OvernightFilters,
    ): OvernightFilters =
        OvernightFilters(
            free = a.free || b.free,
            power = a.power || b.power,
            water = a.water || b.water,
            dump = a.dump || b.dump,
            toilets = a.toilets || b.toilets,
            showers = a.showers || b.showers,
            dogs = a.dogs || b.dogs,
            laundry = a.laundry || b.laundry,
        )

    @Test
    fun fromTheOvernightViewTheCampsiteCaravanSiteAndCarParkComeFirst() {
        val first = overnightCategoriesFirst(categories)
        assertEquals(listOf(campSite, caravanSite, parking), first.take(3))
        // Every other type is still there once, in its order.
        assertEquals(categories.size, first.size)
        assertEquals(categories - setOf(campSite, caravanSite, parking), first.drop(3))
    }

    @Test
    fun choosingACarParkFromTheOvernightViewAnswersMotorhomesAllowedYesAndLeavingItTakesThatBack() {
        val motorhomes = OsmSiteService.Motorhomes
        val start = OvernightAddPlaceForm(OsmAddPlaceFormState())
        val onParking = start.changedTo(start.form.copy(category = parking))
        assertEquals(true, onParking.form.services[motorhomes])
        assertTrue(onParking.motorhomesPreset)
        // Sent as the tag that lists a car park in an Overnight search.
        assertEquals("yes", buildOsmCreateTags(onParking.form)["motorhome"])

        // Another answer keeps it; a campsite (which asks it too) gets it back open.
        val withFee = onParking.changedTo(onParking.form.copy(services = onParking.form.services + (OsmSiteService.Fee to false)))
        assertEquals(true, withFee.form.services[motorhomes])
        val onCampsite = withFee.changedTo(withFee.form.copy(category = campSite))
        assertNull(onCampsite.form.services[motorhomes])
        assertEquals(false, onCampsite.form.services[OsmSiteService.Fee])
        assertFalse(onCampsite.motorhomesPreset)

        // The user's own answer stays: No on the car park, or Yes tapped again before leaving it.
        val saidNo = onParking.changedTo(onParking.form.copy(services = onParking.form.services + (motorhomes to false)))
        assertEquals(false, saidNo.form.services[motorhomes])
        assertEquals(false, saidNo.changedTo(saidNo.form.copy(category = caravanSite)).form.services[motorhomes])
        val cleared = onParking.changedTo(onParking.form.copy(services = onParking.form.services - motorhomes))
        val saidYes = cleared.changedTo(cleared.form.copy(services = cleared.form.services + (motorhomes to true)))
        assertEquals(true, saidYes.changedTo(saidYes.form.copy(category = campSite)).form.services[motorhomes])

        // A café is asked nothing and gets nothing.
        val onCafe = start.changedTo(start.form.copy(category = cafe))
        assertEquals(emptyMap(), onCafe.form.services)
    }

    @Test
    fun correctThisPlacePrefillsServicesBuildsDiffsKeepsUnmappedTagsAndLabelsConflicts() {
        val baseTags =
            mapOf(
                "tourism" to "camp_site",
                "name" to "Karura Camp",
                "fee" to "15 EUR",
                "power_supply" to "cee_17_230v",
                "water_point" to "yes",
                "toilets" to "yes",
                "shower" to "no",
                "dog" to "leashed",
            )
        val initial = OsmPlaceFormState.fromOsmTags(baseTags)
        assertEquals(
            mapOf(
                OsmSiteService.Water to true,
                OsmSiteService.Toilets to true,
                OsmSiteService.Showers to false,
            ),
            initial.services,
        )
        // Unmapped OSM values stay untouched with their raw value ready for the form note.
        assertEquals("15 EUR", unmappedChipOsmValue(baseTags, OsmSiteService.Fee.osmKey))
        assertEquals("cee_17_230v", unmappedChipOsmValue(baseTags, OsmSiteService.Power.osmKey))
        assertEquals("leashed", unmappedChipOsmValue(baseTags, OsmSiteService.Dogs.osmKey))
        assertNull(unmappedChipOsmValue(baseTags, OsmSiteService.Water.osmKey))

        // Leaving unmapped tags untouched produces no change; editing services records diffs, removals, and baselines.
        val edited =
            initial.copy(
                openingHours = "Mo-Su 07:00-22:00",
                services =
                    (initial.services - OsmSiteService.Toilets) +
                        (OsmSiteService.Power to true) +
                        (OsmSiteService.Showers to true) +
                        (OsmSiteService.Laundry to false),
            )
        val (patch, changes) = buildOsmPlaceDiff(baseTags, edited)
        assertEquals(
            mapOf(
                "opening_hours" to "Mo-Su 07:00-22:00",
                "power_supply" to "yes",
                "shower" to "yes",
                "washing_machine" to "no",
            ),
            patch.setTags,
        )
        assertEquals(setOf("toilets"), patch.removeTags)
        assertEquals("cee_17_230v", patch.expectedOld["power_supply"])
        assertEquals("yes", patch.expectedOld["toilets"])
        assertEquals("no", patch.expectedOld["shower"])
        assertNull(patch.expectedOld["washing_machine"])
        assertFalse("fee" in patch.setTags)
        assertFalse("dog" in patch.setTags)
        assertEquals(
            listOf(
                OsmEditChange("opening_hours", "Opening hours", "Not set", "Mo-Su 07:00-22:00"),
                OsmEditChange("power_supply", "Power hookup", "cee_17_230v", "Yes"),
                OsmEditChange("toilets", "Toilets", "Yes", "Removed"),
                OsmEditChange("shower", "Showers", "No", "Yes"),
                OsmEditChange("washing_machine", "Washing machine", "Not set", "No"),
            ),
            changes,
        )
        assertEquals(
            "Update opening hours and services for Karura Camp",
            buildOsmChangesetComment("Karura Camp", changes, closedForGood = false),
        )
        assertEquals("Water to fill a tank", osmTagLabel("water_point"))
        assertEquals("Dump station", osmTagLabel("sanitary_dump_station"))
        assertEquals("Washing machine", osmTagLabel("washing_machine"))
    }

    @Test
    fun osmSiteServicesForEditUsesLiveTagsAndFallsBackToTargetSiteKindOffline() {
        assertEquals(
            OsmSiteService.entries - OsmSiteService.Motorhomes,
            osmSiteServicesForEdit(mapOf("tourism" to "caravan_site"), fallbackKind = null),
        )
        assertEquals(
            OsmSiteService.entries - OsmSiteService.Motorhomes,
            osmSiteServicesForEdit(mapOf("tourism" to "caravan_site;camp_site"), fallbackKind = null),
        )
        assertEquals(
            OsmSiteService.entries,
            osmSiteServicesForEdit(mapOf("tourism" to "camp_site"), fallbackKind = null),
        )
        assertEquals(
            OsmSiteService.entries.filter { it.onParking },
            osmSiteServicesForEdit(mapOf("amenity" to "parking;sanitary_dump_station"), fallbackKind = null),
        )
        // Live non-site tags override a stale fallback site kind.
        assertEquals(
            emptyList(),
            osmSiteServicesForEdit(mapOf("amenity" to "cafe"), fallbackKind = OsmSiteKind.CampSite),
        )
        // Offline (no live tags) uses the page's site kind.
        assertEquals(
            OsmSiteService.entries,
            osmSiteServicesForEdit(baseTags = null, fallbackKind = OsmSiteKind.CampSite),
        )
        assertEquals(
            OsmSiteService.entries.filter { it.onParking },
            osmSiteServicesForEdit(baseTags = null, fallbackKind = OsmSiteKind.Parking),
        )
    }

    @Test
    fun osmAddPlaceFormFromTagsDoesNotLeakDetailsServicesWhenSwitchingToCafe() {
        val fullCamp =
            OsmAddPlaceFormState.fromTags(
                tags =
                    mapOf(
                        "tourism" to "camp_site",
                        "name" to "Karura Camp",
                        "motorhome" to "yes",
                        "shower" to "yes",
                        "dog" to "no",
                    ),
                category = null,
            )
        assertEquals(emptyMap(), fullCamp.details.services)
        val switchedToCafe = fullCamp.copy(category = cafe, name = "Café Nairobi")
        assertEquals(mapOf("amenity" to "cafe", "name" to "Café Nairobi"), buildOsmCreateTags(switchedToCafe))
    }

    @Test
    fun offlineServiceEditsBuildPatchWithOfflineBaseline() {
        val offlineForm =
            OsmPlaceFormState(
                services =
                    mapOf(
                        OsmSiteService.Motorhomes to true,
                        OsmSiteService.Fee to false,
                    ),
            )
        val (patch, changes) = buildOsmPlaceDiff(baseTags = null, form = offlineForm)
        assertFalse(patch.hasBaseline)
        assertEquals(mapOf("motorhome" to "yes", "fee" to "no"), patch.setTags)
        assertEquals(
            listOf(
                OsmEditChange("motorhome", "Motorhomes allowed", "Not loaded offline", "Yes"),
                OsmEditChange("fee", "Fee", "Not loaded offline", "No"),
            ),
            changes,
        )
    }

    @Test
    fun detectOsmConflictsHandlesServicesOnlineAndOffline() {
        val onlineBase = mapOf("tourism" to "camp_site", "water_point" to "yes")
        val onlineEdited = OsmPlaceFormState.fromOsmTags(onlineBase).copy(services = mapOf(OsmSiteService.Water to false))
        val (onlinePatch, _) = buildOsmPlaceDiff(onlineBase, onlineEdited)
        val onlineConflicts =
            detectOsmConflicts(
                liveTags = mapOf("tourism" to "camp_site", "water_point" to "drinking_water"),
                patch = onlinePatch,
            )
        assertEquals(
            listOf(
                OsmTagConflict(
                    key = "water_point",
                    label = "Water to fill a tank",
                    expectedOld = "yes",
                    yourValue = "no",
                    currentOsmValue = "drinking_water",
                ),
            ),
            onlineConflicts,
        )

        val offlineForm = OsmPlaceFormState(services = mapOf(OsmSiteService.Dump to false))
        val (offlinePatch, _) = buildOsmPlaceDiff(baseTags = null, form = offlineForm)
        val offlineConflicts =
            detectOsmConflicts(
                liveTags = mapOf("tourism" to "caravan_site", "sanitary_dump_station" to "yes"),
                patch = offlinePatch,
            )
        assertEquals(
            listOf(
                OsmTagConflict(
                    key = "sanitary_dump_station",
                    label = "Dump station",
                    expectedOld = null,
                    yourValue = "no",
                    currentOsmValue = "yes",
                ),
            ),
            offlineConflicts,
        )
    }

    @Test
    fun osmSiteKindOfCardCategoryPrioritizesSiteLists() {
        assertEquals(OsmSiteKind.CaravanSite, osmSiteKindOfCardCategory("tourism/caravan_site;camp_site"))
        assertEquals(OsmSiteKind.CampSite, osmSiteKindOfCardCategory("tourism/camp_site"))
        assertEquals(OsmSiteKind.Parking, osmSiteKindOfCardCategory("amenity/parking;toilets"))
        assertNull(osmSiteKindOfCardCategory("amenity/cafe"))
        assertNull(osmSiteKindOfCardCategory(null))
    }

    @Test
    fun laundryOnlyShowsNoteWritesNothingUntouchedAndLeavesLaundryIntactAfterAnswer() {
        val baseTags =
            mapOf(
                "tourism" to "camp_site",
                "name" to "Karura Camp",
                "laundry" to "yes",
            )
        val initial = OsmPlaceFormState.fromOsmTags(baseTags)
        assertNull(initial.services[OsmSiteService.Laundry])
        assertEquals("On OpenStreetMap: laundry=yes", osmSiteServiceNote(baseTags, OsmSiteService.Laundry))

        // Untouched form produces no diff at all.
        val (untouchedPatch, untouchedChanges) = buildOsmPlaceDiff(baseTags, initial)
        assertTrue(untouchedPatch.isEmpty)
        assertTrue(untouchedChanges.isEmpty())

        // Answering No writes washing_machine=no only, leaving laundry=yes untouched.
        val answered = initial.copy(services = initial.services + (OsmSiteService.Laundry to false))
        val (patch, changes) = buildOsmPlaceDiff(baseTags, answered)
        assertEquals(mapOf("washing_machine" to "no"), patch.setTags)
        assertTrue(patch.removeTags.isEmpty())
        assertEquals(mapOf<String, String?>("washing_machine" to null), patch.expectedOld)
        assertEquals(
            listOf(OsmEditChange("washing_machine", "Washing machine", "Not set", "No")),
            changes,
        )
        assertEquals("yes", patch.applyTo(baseTags)["laundry"])
        assertEquals("no", patch.applyTo(baseTags)["washing_machine"])

        // When washing_machine is already set, laundry is not shown; unmapped washing_machine wins.
        assertNull(osmSiteServiceNote(baseTags + ("washing_machine" to "yes"), OsmSiteService.Laundry))
        assertEquals(
            "On OpenStreetMap: customers",
            osmSiteServiceNote(baseTags + ("washing_machine" to "customers"), OsmSiteService.Laundry),
        )
    }

    @Test
    fun chargeAndDumpSubtagsShowNoteWhenMainTagUnsetAndStayUntouchedAfterAnswer() {
        val baseTags =
            mapOf(
                "tourism" to "caravan_site",
                "charge" to "15 EUR",
                "sanitary_dump_station:grey_water" to "yes",
                "sanitary_dump_station:chemical_toilet" to "no",
            )
        assertEquals("On OpenStreetMap: charge=15 EUR", osmSiteServiceNote(baseTags, OsmSiteService.Fee))
        assertEquals(
            "On OpenStreetMap: sanitary_dump_station:grey_water=yes, sanitary_dump_station:chemical_toilet=no",
            osmSiteServiceNote(baseTags, OsmSiteService.Dump),
        )

        val initial = OsmPlaceFormState.fromOsmTags(baseTags)
        assertTrue(buildOsmPlaceDiff(baseTags, initial).first.isEmpty)

        val answered =
            initial.copy(
                services = mapOf(OsmSiteService.Fee to true, OsmSiteService.Dump to true),
            )
        val (patch, _) = buildOsmPlaceDiff(baseTags, answered)
        assertEquals(mapOf("fee" to "yes", "sanitary_dump_station" to "yes"), patch.setTags)
        assertTrue(patch.removeTags.isEmpty())
        val applied = patch.applyTo(baseTags)
        assertEquals("15 EUR", applied["charge"])
        assertEquals("yes", applied["sanitary_dump_station:grey_water"])
        assertEquals("no", applied["sanitary_dump_station:chemical_toilet"])

        // Main tag suppresses the related-tag note.
        assertNull(osmSiteServiceNote(baseTags + ("fee" to "no"), OsmSiteService.Fee))
        assertNull(osmSiteServiceNote(baseTags + ("sanitary_dump_station" to "yes"), OsmSiteService.Dump))
    }
}
