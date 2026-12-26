package to.pubky.maps.osm

import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.Wheelchair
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

            fun paymentOf(key: String): Boolean? =
                when (tags[key]?.trim()) {
                    "yes" -> true
                    "no" -> false
                    else -> null
                }
            val payments =
                OsmPaymentKind.entries
                    .mapNotNull { kind -> paymentOf(kind.osmKey)?.let { kind to it } }
                    .toMap()
            return OsmPlaceFormState(
                openingHours = tags["opening_hours"]?.trim().orEmpty(),
                phone = phone,
                website = website,
                wheelchair = wheelchair,
                vegan = dietOf(tags["diet:vegan"]),
                vegetarian = dietOf(tags["diet:vegetarian"]),
                payments = payments,
            )
        }
    }
}

/** One human-readable field change shown on the Review screen before sending. */
data class OsmEditChange(
    val key: String,
    val label: String,
    val oldDisplay: String,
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

fun validateOsmPlaceForm(form: OsmPlaceFormState): OsmFormValidation {
    if (form.closedForGood) return OsmFormValidation()
    val hours = form.openingHours.trim()
    val hoursTooLong = hours.isNotEmpty() && (codePointCount(hours) > OSM_TAG_MAX_CHARS || hours.any { it.code < 0x20 })
    val phone = form.phone.trim()
    val phoneError =
        when {
            phone.isEmpty() -> null
            codePointCount(phone) > OSM_TAG_MAX_CHARS || phone.any { it.code < 0x20 } -> "Too long for OpenStreetMap"
            OsmDetails.telUri(phone) == null -> "Enter a phone number with digits"
            else -> null
        }
    val website = form.website.trim()
    val websiteError =
        when {
            website.isEmpty() -> null
            codePointCount(website) > OSM_TAG_MAX_CHARS || website.any { it.code < 0x20 } -> "Too long for OpenStreetMap"
            OsmDetails.webLink(website) == null -> "Enter a valid website address"
            else -> null
        }
    return OsmFormValidation(hoursTooLong = hoursTooLong, phoneError = phoneError, websiteError = websiteError)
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
        val primary = primaryPoiTag(baseline)
        val oldLabel =
            if (primary != null) {
                "${primary.first}=${primary.second}"
            } else if (hasSnapshot) {
                "Open"
            } else {
                "Not loaded offline"
            }
        val patch =
            OsmEditPatch(
                closedForGood = true,
                expectedPrimaryKey = primary?.first,
                expectedPrimaryValue = primary?.second,
            )
        val changes =
            listOf(
                OsmEditChange(
                    key = primary?.first ?: "disused",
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

    // 2. Phone (prefer existing contact:phone if phone is absent)
    val newPhone = form.phone.trim().ifEmpty { null }
    val oldPhone = initial.phone.trim().ifEmpty { null }
    if (newPhone != oldPhone) {
        val phoneKey =
            if (baseline.containsKey("contact:phone") && !baseline.containsKey("phone")) {
                "contact:phone"
            } else {
                "phone"
            }
        record(
            key = phoneKey,
            label = "Phone",
            oldValue = baseline[phoneKey],
            newValue = newPhone,
            oldDisplay = displayOld(oldPhone, hasSnapshot),
            newDisplay = newPhone ?: "Removed",
        )
        if (newPhone == null && baseline.containsKey("phone") && baseline.containsKey("contact:phone")) {
            if (hasSnapshot) expectedOld["contact:phone"] = baseline["contact:phone"]
            removeTags += "contact:phone"
        }
    }

    // 3. Website (prefer existing contact:website if website is absent)
    val newSiteRaw = form.website.trim().ifEmpty { null }
    val oldSite = initial.website.trim().ifEmpty { null }
    val newSite = if (newSiteRaw != null) OsmDetails.webLink(newSiteRaw) ?: newSiteRaw else null
    if (newSiteRaw != oldSite && newSite != oldSite) {
        val siteKey =
            if (baseline.containsKey("contact:website") && !baseline.containsKey("website")) {
                "contact:website"
            } else {
                "website"
            }
        record(
            key = siteKey,
            label = "Website",
            oldValue = baseline[siteKey],
            newValue = newSite,
            oldDisplay = displayOld(oldSite, hasSnapshot),
            newDisplay = newSite ?: "Removed",
        )
        if (newSite == null && baseline.containsKey("website") && baseline.containsKey("contact:website")) {
            if (hasSnapshot) expectedOld["contact:website"] = baseline["contact:website"]
            removeTags += "contact:website"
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
            oldDisplay = displayOld(initial.wheelchair?.text, hasSnapshot),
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
            oldDisplay = displayOld(initial.vegan?.label, hasSnapshot),
            newDisplay = form.vegan?.label ?: "Removed",
        )
    }
    if (form.vegetarian != initial.vegetarian) {
        record(
            key = "diet:vegetarian",
            label = "Vegetarian",
            oldValue = baseline["diet:vegetarian"],
            newValue = form.vegetarian?.osmValue,
            oldDisplay = displayOld(initial.vegetarian?.label, hasSnapshot),
            newDisplay = form.vegetarian?.label ?: "Removed",
        )
    }

    // 6. Payment
    for (kind in OsmPaymentKind.entries) {
        val oldBool = initial.payments[kind]
        val newBool = form.payments[kind]
        if (newBool != oldBool) {
            record(
                key = kind.osmKey,
                label = "Payment: ${kind.label}",
                oldValue = baseline[kind.osmKey],
                newValue = newBool?.let { if (it) "yes" else "no" },
                oldDisplay = displayOld(oldBool?.let { if (it) "Yes" else "No" }, hasSnapshot),
                newDisplay = newBool?.let { if (it) "Yes" else "No" } ?: "Removed",
            )
        }
    }

    return OsmEditPatch(
        setTags = setTags,
        removeTags = removeTags,
        closedForGood = false,
        expectedOld = expectedOld,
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

internal fun osmTagLabel(key: String): String =
    when (key) {
        "opening_hours" -> "Opening hours"
        "phone", "contact:phone" -> "Phone"
        "website", "contact:website" -> "Website"
        "wheelchair" -> "Wheelchair access"
        "diet:vegan" -> "Vegan"
        "diet:vegetarian" -> "Vegetarian"
        else -> OsmPaymentKind.entries.firstOrNull { it.osmKey == key }?.let { "Payment: ${it.label}" } ?: key
    }
