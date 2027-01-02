package to.pubky.maps.place

import to.pubky.maps.fuel.COUNTRY_MAX_BORDER_MARGIN_METERS
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.write.overnightSiteKind

/**
 * Rule summary on sleeping in a parked vehicle shown on a car park's place page. Never claims
 * sleeping is allowed at that spot: signs and local rules always come first, and every covered
 * jurisdiction names its linked source and check date. Outside verified jurisdictions or near
 * borders, only a car park's own restricting OpenStreetMap tags are shown.
 */
data class OvernightSleepingRule(
    /** Jurisdiction name (such as `"Canton Luzern, Switzerland"` or `"Germany"`), or null when tag-only. */
    val regionLabel: String?,
    /** Concise rule text, or null when only [localTagNotice] applies. */
    val summary: String? = null,
    /** Source cited for [summary], or null when tag-only. */
    val source: String? = null,
    val sourceUrl: String? = null,
    val checkedDate: String? = null,
    /** One-line warning when the car park's own OpenStreetMap tags forbid or restrict overnight stays. */
    val localTagNotice: String? = null,
)

private const val SLEEPING_RULES_CHECKED = "2 Jan 2027"
private const val SWISS_CANTON_BORDER_MARGIN_METERS = 400.0
private const val SIGNS_FIRST = "Signs and local rules come first."

private const val TCS_CH_URL =
    "https://www.tcs.ch/de/camping-reisen/camping-insider/ratgeber/reisevorbereitung/wild-campen-in-der-schweiz.php"
private const val TCS_EUROPE_URL =
    "https://www.tcs.ch/de/camping-reisen/camping-insider/ratgeber/reisevorbereitung/wild-campen-in-europa.php"
private const val IT_NORMATTIVA_URL =
    "https://www.normattiva.it/uri-res/N2Ls?urn:nir:stato:decreto.legislativo:1992-04-30;285~art185"
private const val PT_PGDL_URL =
    "https://www.pgdlisboa.pt/leis/lei_mostra_articulado.php?nid=349&tabela=leis"
private const val SE_NATURVARDSVERKET_URL =
    "https://www.naturvardsverket.se/en/topics/the-right-of-public-access/activities-and-places/camper-roof-top-tent-or-caravans"
private const val JP_MLIT_URL =
    "https://www.mlit.go.jp/road/soudan/soudan_03_04.html"

private val RESTRICTIVE_OVERNIGHT_VALUES =
    setOf("no", "prohibited", "private", "customers", "permit", "residents", "discouraged")

private val RESTRICTIVE_ACCESS_VALUES =
    setOf(
        "no",
        "prohibited",
        "private",
        "customers",
        "permit",
        "residents",
        "discouraged",
        "destination",
        "employees",
        "staff",
        "guests",
        "members",
    )

private val PERMITTED_OVERNIGHT_VALUES = setOf("yes", "designated", "permissive")

private val VEHICLE_ACCESS_TAG_KEYS = listOf("motorhome", "caravans", "caravan", "access", "motor_vehicle", "vehicle")

/**
 * Resolves the sleeping-in-a-vehicle rule for [page], returning null whenever [page] is not a
 * car park ([OsmSiteKind.Parking]) or when neither a verified jurisdiction rule nor a restricting
 * OpenStreetMap tag notice applies.
 */
fun overnightSleepingRuleFor(page: PlacePageState): OvernightSleepingRule? {
    if (page.overnightSiteKind() != OsmSiteKind.Parking) return null
    val facts = page.parkingRuleFacts()
    val point = page.place.point ?: page.card?.point
    val countryCode = resolveCountryCode(facts, point)
    val cantonCode = if (countryCode == "CH") resolveSwissCantonCode(facts, point) else null
    val localTagNotice = localTagRestrictionNotice(facts)
    val countryRule = overnightSleepingRuleFor(countryCode = countryCode, cantonCode = cantonCode)
    return when {
        countryRule != null -> countryRule.copy(localTagNotice = localTagNotice)
        localTagNotice != null -> OvernightSleepingRule(regionLabel = null, summary = null, localTagNotice = localTagNotice)
        else -> null
    }
}

/**
 * Returns the verified sleeping-in-a-vehicle rule for [countryCode] and optional Swiss [cantonCode],
 * or null when no verified jurisdiction rule is available.
 */
fun overnightSleepingRuleFor(
    countryCode: String?,
    cantonCode: String? = null,
): OvernightSleepingRule? {
    val cc = countryCode?.trim()?.uppercase()?.takeIf { it.length == 2 } ?: return null
    return when (cc) {
        "CH" -> {
            swissSleepingRule(cantonCode)
        }

        "DE" -> {
            OvernightSleepingRule(
                regionLabel = "Germany",
                summary =
                    "One night inside a parked vehicle is allowed only to restore fitness to drive, " +
                        "while wild camping is banned. $SIGNS_FIRST",
                source = "TCS (tcs.ch)",
                sourceUrl = TCS_EUROPE_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "FR" -> {
            OvernightSleepingRule(
                regionLabel = "France",
                summary =
                    "Overnighting on public car parks requires local authority permission, and wild " +
                        "camping is generally banned. $SIGNS_FIRST",
                source = "TCS (tcs.ch)",
                sourceUrl = TCS_EUROPE_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "BE" -> {
            OvernightSleepingRule(
                regionLabel = "Belgium",
                summary =
                    "One night inside a parked vehicle on a public car park is allowed, while wild " +
                        "camping is banned. $SIGNS_FIRST",
                source = "TCS (tcs.ch)",
                sourceUrl = TCS_EUROPE_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "NO" -> {
            OvernightSleepingRule(
                regionLabel = "Norway",
                summary =
                    "Motorhome or caravan overnight stays are limited to 24 hours and allowed only on " +
                        "marked spaces. $SIGNS_FIRST",
                source = "TCS (tcs.ch)",
                sourceUrl = TCS_EUROPE_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "IT" -> {
            OvernightSleepingRule(
                regionLabel = "Italy",
                summary =
                    "Motorhome parking where permitted is not camping if resting only on wheels, emitting " +
                        "only engine exhaust, and staying within its footprint. $SIGNS_FIRST",
                source = "Codice della Strada (normattiva.it)",
                sourceUrl = IT_NORMATTIVA_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "PT" -> {
            OvernightSleepingRule(
                regionLabel = "Portugal",
                summary =
                    "Overnight stays are banned in Natura 2000, protected and coastal zones, and limited " +
                        "to 48 hours for homologated campervans elsewhere. $SIGNS_FIRST",
                source = "Código da Estrada (pgdlisboa.pt)",
                sourceUrl = PT_PGDL_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "SE" -> {
            OvernightSleepingRule(
                regionLabel = "Sweden",
                summary =
                    "Public rest stops allow up to 24 hours on weekdays and longer at weekends, while " +
                        "driving off-road is illegal. $SIGNS_FIRST",
                source = "Naturvårdsverket (naturvardsverket.se)",
                sourceUrl = SE_NATURVARDSVERKET_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "JP" -> {
            OvernightSleepingRule(
                regionLabel = "Japan",
                summary =
                    "Short naps for driving fatigue are allowed at Michi-no-Eki rest areas, while overnight " +
                        "lodging in public car parks is generally asked against. $SIGNS_FIRST",
                source = "MLIT (mlit.go.jp)",
                sourceUrl = JP_MLIT_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        else -> {
            null
        }
    }
}

private fun swissSleepingRule(cantonCode: String?): OvernightSleepingRule? {
    val code = cantonCode?.trim()?.uppercase()?.takeIf { it in SWISS_CANTON_NAMES } ?: return null
    val cantonName = SWISS_CANTON_NAMES.getValue(code)
    val summary =
        when (code) {
            "LU" -> {
                "A night inside a vehicle is allowed where road law, reserves or the owner do not forbid " +
                    "it, though camping is not. $SIGNS_FIRST"
            }

            "AG" -> {
                "One night inside a parked vehicle on a public car park without camping gear is allowed " +
                    "unless forbidden locally. $SIGNS_FIRST"
            }

            "OW" -> {
                "One night without a permit outside campsites is allowed at your own risk if no public " +
                    "or private interests are affected. $SIGNS_FIRST"
            }

            "SZ" -> {
                "Overnight parking has no blanket cantonal ban, though stays over 48 hours require a " +
                    "permitted campsite. $SIGNS_FIRST"
            }

            "UR" -> {
                "Overnight parking has no general cantonal ban unless restricted by signs or reserves. " +
                    SIGNS_FIRST
            }

            "AI" -> {
                "Overnight stays on car parks are prohibited except on spaces marked for campers. " +
                    SIGNS_FIRST
            }

            "BS" -> {
                "Overnight stays on public car parks and rest stops are prohibited except on marked " +
                    "spaces on Bäumlihofstrasse. $SIGNS_FIRST"
            }

            "FR" -> {
                "Overnight stays in vehicles on car parks and rest stops are prohibited outside official " +
                    "motorhome sites. $SIGNS_FIRST"
            }

            "GE" -> {
                "Some municipalities limit camper parking to under 24 hours, and camping on public land " +
                    "requires authority permission. $SIGNS_FIRST"
            }

            "NW" -> {
                "Overnight stays on car parks and rest stops are prohibited without the landowner's " +
                    "consent. $SIGNS_FIRST"
            }

            "TI" -> {
                "Overnight stays in vehicles on public car parks and rest stops are prohibited. " +
                    SIGNS_FIRST
            }

            "VS" -> {
                "Overnight stays are prohibited along national roads, require a permit along cantonal " +
                    "roads, and follow municipal bans elsewhere. $SIGNS_FIRST"
            }

            "BE" -> {
                "No cantonal rule for car parks, though the City of Bern bans overnight stays on public " +
                    "land outside designated sites. $SIGNS_FIRST"
            }

            else -> {
                "No cantonal rule for car parks; site, municipal and owner rules govern, with no camping " +
                    "gear outside. $SIGNS_FIRST"
            }
        }
    return OvernightSleepingRule(
        regionLabel = "Canton $cantonName, Switzerland",
        summary = summary,
        source = "TCS (tcs.ch)",
        sourceUrl = TCS_CH_URL,
        checkedDate = SLEEPING_RULES_CHECKED,
    )
}

internal fun explicitCountryCode(facts: Map<String, String>?): String? =
    facts
        ?.get("addr:country")
        ?.trim()
        ?.uppercase()
        ?.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }

internal fun explicitSwissCantonCode(facts: Map<String, String>?): String? {
    val state = facts?.get("addr:state") ?: facts?.get("is_in:state") ?: return null
    if (state.isBlank()) return null
    val trimmed = state.trim().uppercase().removePrefix("CH-")
    if (trimmed in SWISS_CANTON_NAMES) return trimmed
    return swissCantonCode(state)
}

private fun resolveCountryCode(
    facts: Map<String, String>?,
    point: GeoPoint?,
): String? {
    explicitCountryCode(facts)?.let { return it }
    if (point == null) return null
    val detected = CountryLanguages.countryCodeIfLoaded(point) ?: return null
    if (CountryLanguages.isNearAnotherCountryIfLoaded(point, detected, COUNTRY_MAX_BORDER_MARGIN_METERS)) {
        return null
    }
    return detected
}

private fun resolveSwissCantonCode(
    facts: Map<String, String>?,
    point: GeoPoint?,
): String? {
    explicitSwissCantonCode(facts)?.let { return it }
    if (point == null) return null
    val detected = SwissCantons.cantonCodeIfLoaded(point) ?: return null
    val mySummary = swissSleepingRule(detected)?.summary
    val nearby = SwissCantons.nearbyCantonCodesIfLoaded(point, SWISS_CANTON_BORDER_MARGIN_METERS)
    if (nearby.any { other -> !other.equals(detected, ignoreCase = true) && swissSleepingRule(other)?.summary != mySummary }) {
        return null
    }
    return detected
}

private fun Map<String, String>.osmValuesWithConditionals(key: String): List<String> =
    (osmTagValues(key) + osmTagValues("$key:conditional"))
        .map { it.substringBefore('@').trim() }
        .filter { it.isNotEmpty() }

private fun localTagRestrictionNotice(facts: Map<String, String>?): String? {
    if (facts.isNullOrEmpty()) return null
    val overnightUnconditional = facts.osmTagValues("overnight").filter { '@' !in it }
    val overnightAllValues = facts.osmValuesWithConditionals("overnight")
    val overnightAllowed = overnightUnconditional.any { it in PERMITTED_OVERNIGHT_VALUES }
    if (overnightAllValues.any { it in RESTRICTIVE_OVERNIGHT_VALUES }) {
        return if ("no" in overnightUnconditional || "prohibited" in overnightUnconditional) {
            "OpenStreetMap tags: no overnight stays."
        } else {
            "OpenStreetMap tags restrict overnight stays."
        }
    }
    val vehicleRestricted =
        VEHICLE_ACCESS_TAG_KEYS.any { key ->
            facts.osmValuesWithConditionals(key).any { it in RESTRICTIVE_ACCESS_VALUES }
        }
    if (vehicleRestricted) {
        return "OpenStreetMap tags restrict vehicle access."
    }
    val campingUnconditional = facts.osmTagValues("camping").filter { '@' !in it }
    val campingRestricted = facts.osmValuesWithConditionals("camping").any { it in RESTRICTIVE_OVERNIGHT_VALUES }
    if (campingRestricted) {
        val plainNoCamping = "no" in campingUnconditional || "prohibited" in campingUnconditional
        return when {
            overnightAllowed && plainNoCamping -> "OpenStreetMap tags: no camping here."
            overnightAllowed -> "OpenStreetMap tags restrict camping here."
            plainNoCamping -> "OpenStreetMap tags: no overnight stays."
            else -> "OpenStreetMap tags restrict overnight stays."
        }
    }
    return null
}
