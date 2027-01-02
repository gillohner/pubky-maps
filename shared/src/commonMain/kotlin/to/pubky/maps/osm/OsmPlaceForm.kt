package to.pubky.maps.osm

import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.place.osmTagValues
import to.pubky.maps.search.OsmPlaceCategory
import to.pubky.maps.search.osmPlaceCategories
import to.pubky.maps.write.codePointCount

/** Diet level for `diet:vegan` and `diet:vegetarian` on OpenStreetMap. */
enum class OsmDietChoice(
    val osmValue: String,
    val label: String,
) {
    Only("only", "Only"),
    Yes("yes", "Yes"),
    Limited("limited", "Limited"),
    No("no", "No"),
}

/** Payment methods editable in the short OpenStreetMap place-correction form. */
enum class OsmPaymentKind(
    val osmKey: String,
    val label: String,
) {
    Cash("payment:cash", "Cash"),
    CreditCards("payment:credit_cards", "Credit cards"),
    DebitCards("payment:debit_cards", "Debit cards"),
    Contactless("payment:contactless", "Contactless"),
    Lightning("payment:lightning", "Lightning"),
    Onchain("payment:onchain", "Bitcoin on-chain"),
}

/** Editable fields of the short "Correct this place" form. */
data class OsmPlaceFormState(
    val openingHours: String = "",
    val phone: String = "",
    val website: String = "",
    val wheelchair: Wheelchair? = null,
    val vegan: OsmDietChoice? = null,
    val vegetarian: OsmDietChoice? = null,
    val payments: Map<OsmPaymentKind, Boolean?> = emptyMap(),
    val services: Map<OsmSiteService, Boolean?> = emptyMap(),
    val closedForGood: Boolean = false,
    val surveyed: Boolean = false,
) {
    companion object {
        fun fromOsmTags(tags: Map<String, String>): OsmPlaceFormState {
            val phone =
                tags["phone"]?.trim()?.ifEmpty { null }
                    ?: tags["contact:phone"]?.trim()?.ifEmpty { null }
                    ?: ""
            val website =
                tags["website"]?.trim()?.ifEmpty { null }
                    ?: tags["contact:website"]?.trim()?.ifEmpty { null }
                    ?: ""
            val wheelchair =
                when (tags["wheelchair"]?.trim()) {
                    "yes", "designated" -> Wheelchair.Yes
                    "limited" -> Wheelchair.Limited
                    "no" -> Wheelchair.No
                    else -> null
                }

            fun dietOf(value: String?): OsmDietChoice? = OsmDietChoice.entries.firstOrNull { it.osmValue == value?.trim() }

            fun booleanTagOf(key: String): Boolean? =
                when (tags[key]?.trim()) {
                    "yes" -> true
                    "no" -> false
                    else -> null
                }
            val payments =
                OsmPaymentKind.entries
                    .mapNotNull { kind -> booleanTagOf(kind.osmKey)?.let { kind to it } }
                    .toMap()
            val services =
                OsmSiteService.entries
                    .mapNotNull { service -> booleanTagOf(service.osmKey)?.let { service to it } }
                    .toMap()
            return OsmPlaceFormState(
                openingHours = tags["opening_hours"]?.trim().orEmpty(),
                phone = phone,
                website = website,
                wheelchair = wheelchair,
                vegan = dietOf(tags["diet:vegan"]),
                vegetarian = dietOf(tags["diet:vegetarian"]),
                payments = payments,
                services = services,
            )
        }
    }
}

/** One human-readable field change shown on the Review screen before sending. */
data class OsmEditChange(
    val key: String,
    val label: String,
    val oldDisplay: String?,
    val newDisplay: String,
)

/** Validation errors on the form fields, or null when valid. */
data class OsmFormValidation(
    val hoursTooLong: Boolean = false,
    val phoneError: String? = null,
    val websiteError: String? = null,
) {
    val valid: Boolean get() = !hoursTooLong && phoneError == null && websiteError == null
}

/** Validates [form]; fields left untouched relative to [baseTags] never block the review. */
fun validateOsmPlaceForm(
    form: OsmPlaceFormState,
    baseTags: Map<String, String>? = null,
): OsmFormValidation {
    if (form.closedForGood) return OsmFormValidation()
    val initial = baseTags?.let { OsmPlaceFormState.fromOsmTags(it) }
    val hours = form.openingHours.trim()
    val hoursChanged = initial == null || hours != initial.openingHours.trim()
    val hoursTooLong = hoursChanged && hours.isNotEmpty() && (codePointCount(hours) > OSM_TAG_MAX_CHARS || hours.any { it.code < 0x20 })

    val phone = form.phone.trim()
    val phoneChanged = initial == null || phone != initial.phone.trim()
    val phoneError =
        when {
            !phoneChanged || phone.isEmpty() -> null
            codePointCount(phone) > OSM_TAG_MAX_CHARS || phone.any { it.code < 0x20 } -> "Too long for OpenStreetMap"
            !isValidPhoneList(phone) -> "Enter a phone number with digits"
            else -> null
        }

    val website = form.website.trim()
    val siteChanged = initial == null || website != initial.website.trim()
    val normalizedSite = if (siteChanged && website.isNotEmpty()) normalizeOsmWebsiteList(website) else null
    val websiteError =
        when {
            !siteChanged || website.isEmpty() -> null
            website.any { it.code < 0x20 } -> "Too long for OpenStreetMap"
            normalizedSite == null -> "Enter a valid website address"
            codePointCount(normalizedSite) > OSM_TAG_MAX_CHARS -> "Too long for OpenStreetMap"
            else -> null
        }
    return OsmFormValidation(hoursTooLong = hoursTooLong, phoneError = phoneError, websiteError = websiteError)
}

internal fun isValidPhoneList(raw: String): Boolean {
    val parts = raw.split(';')
    return parts.all { part ->
        val trimmed = part.trim()
        trimmed.isNotEmpty() && OsmDetails.telUri(trimmed) != null
    }
}

internal fun normalizeOsmWebsiteList(raw: String): String? {
    val parts = raw.split(';')
    val normalized = mutableListOf<String>()
    for (part in parts) {
        val trimmed = part.trim()
        if (trimmed.isEmpty()) return null
        val link = OsmDetails.webLink(trimmed) ?: return null
        normalized += link
    }
    return normalized.joinToString(";")
}

private fun rawTag(
    tags: Map<String, String>,
    key: String,
): String? = tags[key]?.trim()?.ifEmpty { null }

/** Returns the raw OSM tag value when [baseTags] carries one the short form's chips do not recognize. */
internal fun unmappedChipOsmValue(
    baseTags: Map<String, String>?,
    key: String,
): String? {
    val raw = baseTags?.let { rawTag(it, key) } ?: return null
    val mapped =
        when (key) {
            "wheelchair" -> raw in setOf("yes", "designated", "limited", "no")
            "diet:vegan", "diet:vegetarian" -> OsmDietChoice.entries.any { it.osmValue == raw }
            else -> raw == "yes" || raw == "no"
        }
    return if (mapped) null else raw
}

private fun relatedOsmServiceKeys(service: OsmSiteService): List<String> =
    when (service) {
        OsmSiteService.Laundry -> listOf("laundry")
        OsmSiteService.Fee -> listOf("charge")
        OsmSiteService.Dump -> listOf("sanitary_dump_station:grey_water", "sanitary_dump_station:chemical_toilet")
        else -> emptyList()
    }

/**
 * Returns the `"On OpenStreetMap: …"` note for [service] when [baseTags] holds an unmapped value on
 * [OsmSiteService.osmKey] or, if [OsmSiteService.osmKey] is unset, a related tag that affects how
 * the app reads that service (`laundry`, `charge`, `sanitary_dump_station:grey_water`,
 * `sanitary_dump_station:chemical_toilet`).
 */
internal fun osmSiteServiceNote(
    baseTags: Map<String, String>?,
    service: OsmSiteService,
): String? {
    baseTags ?: return null
    if (rawTag(baseTags, service.osmKey) != null) {
        return unmappedChipOsmValue(baseTags, service.osmKey)?.let { "On OpenStreetMap: $it" }
    }
    val related =
        relatedOsmServiceKeys(service)
            .mapNotNull { key -> rawTag(baseTags, key)?.let { "$key=$it" } }
    return if (related.isEmpty()) null else "On OpenStreetMap: ${related.joinToString(", ")}"
}

/** Computes the [OsmEditPatch] and human-readable [OsmEditChange] list from [baseTags] and [form]. */
fun buildOsmPlaceDiff(
    baseTags: Map<String, String>?,
    form: OsmPlaceFormState,
): Pair<OsmEditPatch, List<OsmEditChange>> {
    val baseline = baseTags ?: emptyMap()
    val initial = OsmPlaceFormState.fromOsmTags(baseline)
    val hasSnapshot = baseTags != null

    if (form.closedForGood) {
        val primaries = primaryPoiTags(baseline)
        val first = primaries.entries.firstOrNull()
        val oldLabel =
            if (primaries.isNotEmpty()) {
                primaries.entries.joinToString(", ") { "${it.key}=${it.value}" }
            } else if (hasSnapshot) {
                "Open"
            } else {
                "Not loaded offline"
            }
        val patch =
            OsmEditPatch(
                closedForGood = true,
                expectedPrimaryKey = first?.key,
                expectedPrimaryValue = first?.value,
                expectedPrimaryTags = primaries,
                hasBaseline = hasSnapshot,
            )
        val changes =
            listOf(
                OsmEditChange(
                    key = first?.key ?: "disused",
                    label = "Place status",
                    oldDisplay = oldLabel,
                    newDisplay = "Closed for good",
                ),
            )
        return patch to changes
    }

    val setTags = linkedMapOf<String, String>()
    val removeTags = linkedSetOf<String>()
    val expectedOld = linkedMapOf<String, String?>()
    val changes = mutableListOf<OsmEditChange>()

    fun record(
        key: String,
        label: String,
        oldValue: String?,
        newValue: String?,
        oldDisplay: String,
        newDisplay: String,
    ) {
        if (hasSnapshot) expectedOld[key] = oldValue
        if (newValue == null) {
            removeTags += key
        } else {
            setTags[key] = newValue
        }
        changes += OsmEditChange(key, label, oldDisplay, newDisplay)
    }

    // 1. Opening hours
    val newHours = form.openingHours.trim().ifEmpty { null }
    val oldHours = initial.openingHours.trim().ifEmpty { null }
    if (newHours != oldHours) {
        record(
            key = "opening_hours",
            label = "Opening hours",
            oldValue = baseline["opening_hours"],
            newValue = newHours,
            oldDisplay = displayOld(oldHours, hasSnapshot),
            newDisplay = newHours ?: "Removed",
        )
    }

    // 2. Phone (update shown key, and the sibling contact:phone/phone when it held the same value)
    val newPhone = form.phone.trim().ifEmpty { null }
    val oldPhone = initial.phone.trim().ifEmpty { null }
    if (newPhone != oldPhone) {
        val phoneKey =
            if (!baseline["phone"].isNullOrBlank()) {
                "phone"
            } else if (!baseline["contact:phone"].isNullOrBlank()) {
                "contact:phone"
            } else {
                "phone"
            }
        val otherPhoneKey = if (phoneKey == "phone") "contact:phone" else "phone"
        record(
            key = phoneKey,
            label = "Phone",
            oldValue = baseline[phoneKey],
            newValue = newPhone,
            oldDisplay = displayOld(oldPhone, hasSnapshot),
            newDisplay = newPhone ?: "Removed",
        )
        if (hasSnapshot) {
            val otherVal = rawTag(baseline, otherPhoneKey)
            if (otherVal == null && !baseline.containsKey(otherPhoneKey)) {
                expectedOld[otherPhoneKey] = null
            } else if (otherVal != null && otherVal == oldPhone) {
                expectedOld[otherPhoneKey] = baseline[otherPhoneKey]
                if (newPhone == null) removeTags += otherPhoneKey else setTags[otherPhoneKey] = newPhone
            }
        }
    }

    // 3. Website (update shown key, and the sibling contact:website/website when it held the same value)
    val newSiteRaw = form.website.trim().ifEmpty { null }
    val oldSite = initial.website.trim().ifEmpty { null }
    val newSite = newSiteRaw?.let { normalizeOsmWebsiteList(it) ?: it }
    val oldSiteNormalized = oldSite?.let { normalizeOsmWebsiteList(it) ?: it }
    if (newSiteRaw != oldSite && newSite != oldSite && newSite != oldSiteNormalized) {
        val siteKey =
            if (!baseline["website"].isNullOrBlank()) {
                "website"
            } else if (!baseline["contact:website"].isNullOrBlank()) {
                "contact:website"
            } else {
                "website"
            }
        val otherSiteKey = if (siteKey == "website") "contact:website" else "website"
        record(
            key = siteKey,
            label = "Website",
            oldValue = baseline[siteKey],
            newValue = newSite,
            oldDisplay = displayOld(oldSite, hasSnapshot),
            newDisplay = newSite ?: "Removed",
        )
        if (hasSnapshot) {
            val otherVal = rawTag(baseline, otherSiteKey)
            val otherNorm = otherVal?.let { normalizeOsmWebsiteList(it) ?: it }
            if (otherVal == null && !baseline.containsKey(otherSiteKey)) {
                expectedOld[otherSiteKey] = null
            } else if (otherVal != null && (otherVal == oldSite || (otherNorm != null && otherNorm == oldSiteNormalized))) {
                expectedOld[otherSiteKey] = baseline[otherSiteKey]
                if (newSite == null) removeTags += otherSiteKey else setTags[otherSiteKey] = newSite
            }
        }
    }

    // 4. Wheelchair
    if (form.wheelchair != initial.wheelchair) {
        val osmVal =
            when (form.wheelchair) {
                Wheelchair.Yes -> "yes"
                Wheelchair.Limited -> "limited"
                Wheelchair.No -> "no"
                null -> null
            }
        record(
            key = "wheelchair",
            label = "Wheelchair access",
            oldValue = baseline["wheelchair"],
            newValue = osmVal,
            oldDisplay = displayOld(initial.wheelchair?.text ?: rawTag(baseline, "wheelchair"), hasSnapshot),
            newDisplay = form.wheelchair?.text ?: "Removed",
        )
    }

    // 5. Diet (vegan & vegetarian)
    if (form.vegan != initial.vegan) {
        record(
            key = "diet:vegan",
            label = "Vegan",
            oldValue = baseline["diet:vegan"],
            newValue = form.vegan?.osmValue,
            oldDisplay = displayOld(initial.vegan?.label ?: rawTag(baseline, "diet:vegan"), hasSnapshot),
            newDisplay = form.vegan?.label ?: "Removed",
        )
    }
    if (form.vegetarian != initial.vegetarian) {
        record(
            key = "diet:vegetarian",
            label = "Vegetarian",
            oldValue = baseline["diet:vegetarian"],
            newValue = form.vegetarian?.osmValue,
            oldDisplay = displayOld(initial.vegetarian?.label ?: rawTag(baseline, "diet:vegetarian"), hasSnapshot),
            newDisplay = form.vegetarian?.label ?: "Removed",
        )
    }

    fun recordYesNo(
        key: String,
        label: String,
        oldBool: Boolean?,
        newBool: Boolean?,
    ) {
        if (newBool != oldBool) {
            record(
                key = key,
                label = label,
                oldValue = baseline[key],
                newValue = newBool?.let { if (it) "yes" else "no" },
                oldDisplay = displayOld(oldBool?.let { if (it) "Yes" else "No" } ?: rawTag(baseline, key), hasSnapshot),
                newDisplay = newBool?.let { if (it) "Yes" else "No" } ?: "Removed",
            )
        }
    }

    // 6. Payment
    for (kind in OsmPaymentKind.entries) {
        recordYesNo(kind.osmKey, "Payment: ${kind.label}", initial.payments[kind], form.payments[kind])
    }

    // 7. Services (caravan site, camp site, parking)
    for (service in OsmSiteService.entries) {
        recordYesNo(service.osmKey, service.label, initial.services[service], form.services[service])
    }

    return OsmEditPatch(
        setTags = setTags,
        removeTags = removeTags,
        closedForGood = false,
        expectedOld = expectedOld,
        hasBaseline = hasSnapshot,
    ) to changes
}

private fun displayOld(
    value: String?,
    hasSnapshot: Boolean,
): String =
    when {
        value != null -> value
        hasSnapshot -> "Not set"
        else -> "Not loaded offline"
    }

/** Plain-English changeset comment describing [changes] for [placeName], capped at [OSM_TAG_MAX_CHARS]. */
fun buildOsmChangesetComment(
    placeName: String?,
    changes: List<OsmEditChange>,
    closedForGood: Boolean,
): String {
    val cleanPlace = placeName?.trim()?.ifEmpty { null }
    val base =
        if (closedForGood) {
            if (cleanPlace != null) "Mark $cleanPlace closed for good" else "Mark place closed for good"
        } else {
            val parts =
                changes
                    .map {
                        when (it.key) {
                            "opening_hours" -> "opening hours"
                            "phone", "contact:phone" -> "phone"
                            "website", "contact:website" -> "website"
                            "wheelchair" -> "wheelchair access"
                            "diet:vegan" -> "vegan options"
                            "diet:vegetarian" -> "vegetarian options"
                            in OSM_SITE_SERVICE_KEYS -> "services"
                            else -> if (it.key.startsWith("payment:")) "payment" else it.label.lowercase()
                        }
                    }.distinct()
            val summary =
                when (parts.size) {
                    0 -> "place details"
                    1 -> parts.single()
                    2 -> "${parts[0]} and ${parts[1]}"
                    else -> "${parts.dropLast(1).joinToString(", ")} and ${parts.last()}"
                }
            if (cleanPlace != null) "Update $summary for $cleanPlace" else "Update $summary"
        }
    return if (base.length <= OSM_TAG_MAX_CHARS) base else base.take(OSM_TAG_MAX_CHARS - 1).trimEnd() + "…"
}

private fun dynamicOsmTagLabel(key: String): String =
    OsmPaymentKind.entries.firstOrNull { it.osmKey == key }?.let { "Payment: ${it.label}" }
        ?: OsmSiteService.entries.firstOrNull { it.osmKey == key }?.label
        ?: key

internal fun osmTagLabel(key: String): String =
    when (key) {
        "name" -> "Name"
        "opening_hours" -> "Opening hours"
        "phone", "contact:phone" -> "Phone"
        "website", "contact:website" -> "Website"
        "wheelchair" -> "Wheelchair access"
        "diet:vegan" -> "Vegan"
        "diet:vegetarian" -> "Vegetarian"
        else -> dynamicOsmTagLabel(key)
    }

/**
 * A service a motorhome site, campsite or car park can say it has, as a Yes/No answer written to [osmKey]
 * (`yes`/`no`), the tag the Overnight filters read: **Fee** for Free, **Water to fill a tank** (`water_point`,
 * not a tap to drink from) for Water, **Washing machine** for Laundry. [onParking] is what a car park offers: a car park lists
 * in an Overnight search only with `motorhome=yes` ([Motorhomes]), and showers or a laundry are no car
 * park's. [Motorhomes] is not asked on a motorhome site, which is one.
 */
enum class OsmSiteService(
    val osmKey: String,
    val label: String,
    val onParking: Boolean,
) {
    Motorhomes("motorhome", "Motorhomes allowed", onParking = true),
    Fee("fee", "Fee", onParking = true),
    Power("power_supply", "Power hookup", onParking = true),
    Water("water_point", "Water to fill a tank", onParking = true),
    Dump("sanitary_dump_station", "Dump station", onParking = true),
    Toilets("toilets", "Toilets", onParking = true),
    Showers("shower", "Showers", onParking = false),
    Dogs("dog", "Dogs allowed", onParking = false),
    Laundry("washing_machine", "Washing machine", onParking = false),
}

private val OSM_SITE_SERVICE_KEYS: Set<String> = OsmSiteService.entries.mapTo(HashSet()) { it.osmKey }

private val CARAVAN_SITE = OsmSiteKind.CaravanSite.tag
private val CAMP_SITE = OsmSiteKind.CampSite.tag
private val PARKING = OsmSiteKind.Parking.tag

/**
 * The [OsmSiteKind] of an OpenStreetMap element with [tags], or null when [tags] is not a
 * caravan site, camp site, or car park. Semicolon-delimited `tourism`/`amenity` lists are
 * admitted, prioritizing `caravan_site` over `camp_site` and both over `parking`.
 */
fun osmSiteKindForTags(tags: Map<String, String>?): OsmSiteKind? {
    if (tags == null) return null
    val tourism = tags.osmTagValues("tourism")
    if ("caravan_site" in tourism) return OsmSiteKind.CaravanSite
    if ("camp_site" in tourism) return OsmSiteKind.CampSite
    val amenity = tags.osmTagValues("amenity")
    if ("parking" in amenity) return OsmSiteKind.Parking
    return null
}

internal fun osmSiteKindOfTag(
    key: String,
    value: String,
): OsmSiteKind? =
    when (key.trim().lowercase() to value.trim().lowercase()) {
        "tourism" to "caravan_site" -> OsmSiteKind.CaravanSite
        "tourism" to "camp_site" -> OsmSiteKind.CampSite
        "amenity" to "parking" -> OsmSiteKind.Parking
        else -> null
    }

/**
 * Parses a card category like `"tourism/caravan_site;camp_site"` into [OsmSiteKind],
 * prioritizing `caravan_site` over `camp_site` and both over `parking`.
 */
internal fun osmSiteKindOfCardCategory(raw: String?): OsmSiteKind? {
    val slash = raw?.indexOf('/') ?: return null
    if (slash <= 0 || slash >= raw.lastIndex) return null
    return osmSiteKindForTags(mapOf(raw.substring(0, slash).trim().lowercase() to raw.substring(slash + 1)))
}

/** The [OsmSiteService]s asked for [siteKind] in the form's order; empty when null. */
fun osmSiteServicesForKind(siteKind: OsmSiteKind?): List<OsmSiteService> =
    when (siteKind) {
        OsmSiteKind.CaravanSite -> OsmSiteService.entries - OsmSiteService.Motorhomes
        OsmSiteKind.CampSite -> OsmSiteService.entries
        OsmSiteKind.Parking -> OsmSiteService.entries.filter { it.onParking }
        null -> emptyList()
    }

/** The [OsmSiteService]s a new place of [category] is asked about, in the form's order; empty for any other kind. */
fun osmSiteServicesFor(category: OsmPlaceCategory?): List<OsmSiteService> =
    osmSiteServicesForKind(category?.tag?.let { osmSiteKindOfTag(it.key, it.value) })

/**
 * The [OsmSiteService]s asked when correcting a place whose live OSM tags are [baseTags] (winning
 * when loaded) and whose page/opener site kind is [fallbackKind].
 */
fun osmSiteServicesForEdit(
    baseTags: Map<String, String>?,
    fallbackKind: OsmSiteKind?,
): List<OsmSiteService> {
    val kind = if (baseTags != null) osmSiteKindForTags(baseTags) else fallbackKind
    return osmSiteServicesForKind(kind)
}

/** The place types a spot to sleep is on OpenStreetMap, first in Add a missing place opened from the Overnight view. */
private val OVERNIGHT_PLACE_TAGS = listOf(CAMP_SITE, CARAVAN_SITE, PARKING)

/** [categories] with the campsite, caravan site and car park first, for Add a missing place from the Overnight view. */
fun overnightCategoriesFirst(categories: List<OsmPlaceCategory>): List<OsmPlaceCategory> {
    val first = OVERNIGHT_PLACE_TAGS.mapNotNull { tag -> categories.firstOrNull { it.tag == tag } }
    return first + categories.filterNot { it.tag in OVERNIGHT_PLACE_TAGS }
}

/** An Add a missing place form opened from the Overnight view, and whether its Motorhomes allowed Yes is the form's own. */
data class OvernightAddPlaceForm(
    val form: OsmAddPlaceFormState,
    val motorhomesPreset: Boolean = false,
)

/**
 * [next] after a change of an overnight form ([OvernightAddPlaceForm]): choosing a car park answers Motorhomes
 * allowed Yes while it is unanswered, as a car park lists in an Overnight search only with `motorhome=yes`; leaving
 * the car park takes that answer back, unless the user has answered it since.
 */
fun OvernightAddPlaceForm.changedTo(next: OsmAddPlaceFormState): OvernightAddPlaceForm {
    val motorhomes = OsmSiteService.Motorhomes
    val preset = motorhomesPreset && form.services[motorhomes] == next.services[motorhomes]
    val toParking = next.category?.tag == PARKING && form.category?.tag != PARKING
    return when {
        toParking && motorhomes !in next.services -> {
            OvernightAddPlaceForm(next.copy(services = next.services + (motorhomes to true)), motorhomesPreset = true)
        }

        preset && next.category?.tag != PARKING -> {
            OvernightAddPlaceForm(next.copy(services = next.services - motorhomes))
        }

        else -> {
            OvernightAddPlaceForm(next, preset)
        }
    }
}

/** Editable fields of the "Add a missing place" form at a pin. */
data class OsmAddPlaceFormState(
    val category: OsmPlaceCategory? = null,
    val name: String = "",
    val details: OsmPlaceFormState = OsmPlaceFormState(),
    val nearbyConfirmed: Boolean = false,
    val confirmedOsmIds: Set<String> = emptySet(),
    /**
     * Yes/No answers to the site's [OsmSiteService]s. Kept when the place type changes, so going back to a
     * campsite finds them again, but only those [osmSiteServicesFor] the chosen type asks are sent.
     */
    val services: Map<OsmSiteService, Boolean> = emptyMap(),
) {
    /** The [services] answers the chosen place type asks, in the form's order. */
    val askedServices: List<Pair<OsmSiteService, Boolean>>
        get() = osmSiteServicesFor(category).mapNotNull { service -> services[service]?.let { service to it } }

    companion object {
        fun fromTags(
            tags: Map<String, String>,
            category: OsmPlaceCategory?,
            surveyed: Boolean = false,
            nearbyConfirmed: Boolean = false,
            confirmedOsmIds: Set<String> = emptySet(),
        ): OsmAddPlaceFormState {
            val parsed = OsmPlaceFormState.fromOsmTags(tags)
            return OsmAddPlaceFormState(
                category =
                    category
                        ?: primaryPoiTag(tags)?.let { (k, v) ->
                            osmPlaceCategories().firstOrNull { it.tag.key == k && it.tag.value == v }
                        },
                name = tags["name"]?.trim().orEmpty(),
                details = parsed.copy(services = emptyMap(), surveyed = surveyed),
                nearbyConfirmed = nearbyConfirmed,
                confirmedOsmIds = confirmedOsmIds,
                services = parsed.services.mapNotNull { (k, v) -> v?.let { k to it } }.toMap(),
            )
        }
    }
}

/** Validation state for [OsmAddPlaceFormState]. */
data class OsmAddPlaceValidation(
    val missingCategory: Boolean = false,
    val nameError: String? = null,
    val details: OsmFormValidation = OsmFormValidation(),
) {
    val valid: Boolean get() = !missingCategory && nameError == null && details.valid
}

/** Validates [form]; [OsmAddPlaceFormState.name] is required unless the chosen category allows unnamed POIs. */
fun validateOsmAddPlaceForm(form: OsmAddPlaceFormState): OsmAddPlaceValidation {
    val missingCategory = form.category == null
    val trimmedName = form.name.trim()
    val nameError =
        when {
            trimmedName.isEmpty() -> {
                if (form.category != null && !form.category.allowsUnnamed) "Enter the place's name" else null
            }

            codePointCount(trimmedName) > OSM_TAG_MAX_CHARS || trimmedName.any { it.code < 0x20 } -> {
                "Too long for OpenStreetMap"
            }

            else -> {
                null
            }
        }
    return OsmAddPlaceValidation(
        missingCategory = missingCategory,
        nameError = nameError,
        details = validateOsmPlaceForm(form.details, baseTags = null),
    )
}

/** Builds the complete OpenStreetMap tag map for a new node from [form]. */
fun buildOsmCreateTags(form: OsmAddPlaceFormState): Map<String, String> {
    val category = form.category ?: return emptyMap()
    val tags = linkedMapOf(category.tag.key to category.tag.value)
    val trimmedName = form.name.trim()
    if (trimmedName.isNotEmpty()) {
        tags["name"] = trimmedName
    }
    for ((service, yes) in form.askedServices) tags[service.osmKey] = if (yes) "yes" else "no"
    val (detailsPatch, _) = buildOsmPlaceDiff(baseTags = null, form.details.copy(services = emptyMap(), closedForGood = false))
    tags.putAll(detailsPatch.setTags)
    return tags
}

/** Builds the human-readable Review summary entries for adding a new OpenStreetMap place. */
fun buildOsmCreateChanges(form: OsmAddPlaceFormState): List<OsmEditChange> {
    val category = form.category ?: return emptyList()
    val changes = mutableListOf<OsmEditChange>()
    changes +=
        OsmEditChange(
            key = category.tag.key,
            label = "Place type",
            oldDisplay = null,
            newDisplay = category.label,
        )
    val trimmedName = form.name.trim()
    if (trimmedName.isNotEmpty()) {
        changes +=
            OsmEditChange(
                key = "name",
                label = "Name",
                oldDisplay = null,
                newDisplay = trimmedName,
            )
    }
    for ((service, yes) in form.askedServices) {
        changes += OsmEditChange(key = service.osmKey, label = service.label, oldDisplay = null, newDisplay = if (yes) "Yes" else "No")
    }
    val (_, detailChanges) = buildOsmPlaceDiff(baseTags = emptyMap(), form.details.copy(services = emptyMap(), closedForGood = false))
    changes += detailChanges.map { it.copy(oldDisplay = null) }
    return changes
}

/** Plain-English changeset comment for adding a missing OpenStreetMap place. */
fun buildOsmCreateChangesetComment(
    categoryLabel: String,
    name: String?,
): String {
    val cleanName = name?.trim()?.ifEmpty { null }
    val cleanCategory = categoryLabel.trim().ifEmpty { "place" }
    val base = if (cleanName != null) "Add $cleanName ($cleanCategory)" else "Add $cleanCategory"
    return if (base.length <= OSM_TAG_MAX_CHARS) base else base.take(OSM_TAG_MAX_CHARS - 1).trimEnd() + "…"
}
