package to.pubky.maps.place

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.write.overnightSiteKind

/**
 * Rule summary on sleeping in a parked vehicle shown on a car park's place page. Never claims
 * sleeping is allowed at that spot: posted signs and municipal bylaws always take priority, and
 * every covered jurisdiction names its source and check date.
 */
data class OvernightSleepingRule(
    /** Jurisdiction name (such as `"Canton Luzern, Switzerland"` or `"Germany"`), or null for the global fallback. */
    val regionLabel: String?,
    val summary: String,
    /** Source cited for [summary], or null for the global fallback. */
    val source: String? = null,
    val sourceUrl: String? = null,
    val checkedDate: String? = null,
    /** Extra warning when the car park's own OpenStreetMap tags forbid or restrict overnight stays. */
    val localTagNotice: String? = null,
)

private const val SLEEPING_RULES_CHECKED = "2 Jan 2027"
private const val TCS_URL =
    "https://www.tcs.ch/de/camping-reisen/camping-insider/ratgeber/reisevorbereitung/wild-campen-in-der-schweiz.php"
private const val DE_STVO_URL = "https://www.gesetze-im-internet.de/stvo_2013/__12.html"
private const val ES_DGT_URL =
    "https://www.dgt.es/comunicacion/noticias/la-dgt-aclara-las-diferencias-entre-estacionar-y-acampar/"
private const val GB_SCOTLAND_URL = "https://www.outdooraccess-scotland.scot/practical-guide-all/camping"
private const val SE_VISIT_URL =
    "https://visitsweden.com/what-to-do/nature-outdoors/nature/sustainable-and-rural-tourism/the-right-of-public-access/"
private const val NZ_ACT_URL = "https://www.legislation.govt.nz/act/public/2011/0061/latest/DLM3742815.html"

private const val GLOBAL_FALLBACK_SUMMARY =
    "Sleeping in a parked vehicle is governed by local and municipal rules and landowner permission. " +
        "Posted signs apply first."

/**
 * Resolves the sleeping-in-a-vehicle rule for [page], returning null whenever [page] is not a
 * car park ([OsmSiteKind.Parking]).
 */
fun overnightSleepingRuleFor(page: PlacePageState): OvernightSleepingRule? {
    if (page.overnightSiteKind() != OsmSiteKind.Parking) return null
    val facts = page.parkingRuleFacts()
    val point = page.place.point ?: page.card?.point
    val countryCode = resolveCountryCode(facts, point)
    val cantonCode = if (countryCode == "CH") resolveSwissCantonCode(facts, point) else null
    val localTagNotice = localTagRestrictionNotice(facts)
    return overnightSleepingRuleFor(countryCode = countryCode, cantonCode = cantonCode)
        .copy(localTagNotice = localTagNotice)
}

/**
 * Returns the verified sleeping-in-a-vehicle rule for [countryCode] and optional Swiss [cantonCode],
 * or a plain global fallback when no jurisdiction-specific rule is listed.
 */
fun overnightSleepingRuleFor(
    countryCode: String?,
    cantonCode: String? = null,
): OvernightSleepingRule {
    val cc = countryCode?.trim()?.uppercase()?.takeIf { it.length == 2 }
    return when (cc) {
        "CH" -> {
            swissSleepingRule(cantonCode)
        }

        "LI" -> {
            OvernightSleepingRule(
                regionLabel = "Liechtenstein",
                summary =
                    "No general permission for overnight stays in parked vehicles outside official sites; " +
                        "municipal ordinances, parking limits and private property rules govern. Posted signs apply first.",
                source = "Liechtensteinische Gesetzessammlung (gesetze.li)",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "DE" -> {
            OvernightSleepingRule(
                regionLabel = "Germany",
                summary =
                    "Road law covers a single night inside a parked vehicle to restore fitness to drive " +
                        "without camping gear outside, never in reserves or on private land without consent. " +
                        "Posted signs and municipal rules apply first.",
                source = "StVO § 12 (gesetze-im-internet.de)",
                sourceUrl = DE_STVO_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "FR" -> {
            OvernightSleepingRule(
                regionLabel = "France",
                summary =
                    "Sleeping inside a legally parked vehicle without camping gear is distinguished from " +
                        "camping, though municipalities often ban overnight stays in car parks and coastal or " +
                        "protected areas. Posted signs and municipal decrees apply first.",
                source = "Code de l'urbanisme Art. R111-32 & local decrees",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "IT" -> {
            OvernightSleepingRule(
                regionLabel = "Italy",
                summary =
                    "Under Art. 185, a vehicle is not camping only while resting solely on its wheels with " +
                        "nothing extended outside; mayors often ban overnight stays near coasts, lakes and " +
                        "cities. Posted signs and local ordinances apply first.",
                source = "Codice della Strada Art. 185",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "AT" -> {
            OvernightSleepingRule(
                regionLabel = "Austria",
                summary =
                    "State laws (Landesgesetze) strictly limit overnight stays outside campsites (especially " +
                        "in Tyrol, Salzburg and Vienna), though brief rest for driver fitness may be tolerated " +
                        "locally. Posted signs and state rules apply first.",
                source = "Austrian state camping laws (ris.bka.gv.at)",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "ES" -> {
            OvernightSleepingRule(
                regionLabel = "Spain",
                summary =
                    "DGT Instruction PROT 2023/14 separates sleeping inside a legally parked vehicle from " +
                        "camping with external gear, while regions, municipalities and Coastal Law zones often " +
                        "ban overnight stays. Posted signs and local rules apply first.",
                source = "DGT PROT 2023/14 (dgt.es)",
                sourceUrl = ES_DGT_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "PT" -> {
            OvernightSleepingRule(
                regionLabel = "Portugal",
                summary =
                    "Highway Code Art. 50-A restricts overnight stays outside designated sites (up to 48 hours " +
                        "in one municipality only for homologated campervans outside coastal Natura 2000 and " +
                        "protected zones). Posted signs and local rules apply first.",
                source = "Código da Estrada Art. 50-A",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "NL" -> {
            OvernightSleepingRule(
                regionLabel = "Netherlands",
                summary =
                    "Municipal bylaws (APV) widely prohibit sleeping in a parked vehicle in public car parks and " +
                        "streets; overnight stays usually require a designated camper site or campsite. Posted signs " +
                        "and municipal bylaws apply first.",
                source = "Dutch municipal bylaws (APV)",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "BE" -> {
            OvernightSleepingRule(
                regionLabel = "Belgium",
                summary =
                    "Municipal police ordinances regulate overnight stays in parked vehicles and frequently prohibit " +
                        "sleeping in public car parks, especially along the coast and in cities. Posted signs and " +
                        "local ordinances apply first.",
                source = "Belgian municipal police ordinances",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "GB" -> {
            OvernightSleepingRule(
                regionLabel = "United Kingdom",
                summary =
                    "Public car parks and roadsides in England, Wales and Northern Ireland are governed by council " +
                        "traffic orders and landowner permission; Scotland's Outdoor Access Code does not cover " +
                        "motorised vehicles. Posted signs and local bylaws apply first.",
                source = "Scottish Outdoor Access Code & local bylaws",
                sourceUrl = GB_SCOTLAND_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "NO" -> {
            OvernightSleepingRule(
                regionLabel = "Norway",
                summary =
                    "Norway's right to roam applies on foot and not to motorised vehicles; overnight parking on " +
                        "public roadsides or rest areas is subject to traffic rules, distance from houses and local " +
                        "bans. Posted signs and landowner rules apply first.",
                source = "Friluftsloven & traffic rules",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "SE" -> {
            OvernightSleepingRule(
                regionLabel = "Sweden",
                summary =
                    "Sweden's Right of Public Access excludes motorised off-road driving; public road and rest-area " +
                        "parking is generally limited to 24 hours on weekdays (longer at weekends) unless signed " +
                        "otherwise, and private car parks require permission. Posted signs apply first.",
                source = "Visit Sweden / Terrängkörningslagen",
                sourceUrl = SE_VISIT_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "US" -> {
            OvernightSleepingRule(
                regionLabel = "United States",
                summary =
                    "Rules differ by state, county, city and land manager: many municipal lots and some state " +
                        "rest areas ban overnight sleeping, while private lots require owner permission. Posted signs " +
                        "and local ordinances apply first.",
                source = "State & municipal parking rules",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "CA" -> {
            OvernightSleepingRule(
                regionLabel = "Canada",
                summary =
                    "Provincial, territorial and municipal bylaws regulate overnight parking and sleeping in vehicles, " +
                        "and cities generally prohibit it on public car parks and streets; private lots require owner " +
                        "permission. Posted signs apply first.",
                source = "Provincial & municipal bylaws",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "AU" -> {
            OvernightSleepingRule(
                regionLabel = "Australia",
                summary =
                    "Local councils regulate overnight vehicle stays and many coastal and urban car parks prohibit " +
                        "sleeping in vehicles, while signed roadside rest areas have time limits for driver fatigue. " +
                        "Posted signs and council bylaws apply first.",
                source = "State & local council rules",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "NZ" -> {
            OvernightSleepingRule(
                regionLabel = "New Zealand",
                summary =
                    "Under the Freedom Camping Act, local council bylaws decide where overnight stays are restricted " +
                        "and many sites require a certified self-contained vehicle with a fixed toilet. Posted signs " +
                        "and council bylaws apply first.",
                source = "Freedom Camping Act 2011 (legislation.govt.nz)",
                sourceUrl = NZ_ACT_URL,
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        "JP" -> {
            OvernightSleepingRule(
                regionLabel = "Japan",
                summary =
                    "Sleeping inside a legally parked vehicle at roadside stations (Michi-no-Eki) and rest stops " +
                        "is often tolerated only without camping gear and where not prohibited, while many urban and " +
                        "commercial car parks forbid overnight stays. Posted signs (such as 車中泊禁止) apply first.",
                source = "Road traffic & facility rules",
                checkedDate = SLEEPING_RULES_CHECKED,
            )
        }

        else -> {
            OvernightSleepingRule(regionLabel = null, summary = GLOBAL_FALLBACK_SUMMARY)
        }
    }
}

private fun swissSleepingRule(cantonCode: String?): OvernightSleepingRule {
    val code = cantonCode?.trim()?.uppercase()?.takeIf { it in SWISS_CANTON_NAMES }
    val cantonName = code?.let { SWISS_CANTON_NAMES.getValue(it) }
    val regionLabel = cantonName?.let { "Canton $it, Switzerland" } ?: "Switzerland"
    val summary =
        when (code) {
            "LU" -> {
                "Sources conflict: TCS says cantonal law does not ban a night inside a parked vehicle " +
                    "without camping gear unless prohibited by road, reserve or owner rules, while other " +
                    "guides and municipal police ordinances forbid it outside campsites. Posted signs and " +
                    "municipal rules apply first."
            }

            "AG" -> {
                "TCS notes one night inside a parked vehicle on a public car park without camping gear where no " +
                    "prohibition applies, though municipal police rules take priority. Posted signs and local " +
                    "bylaws apply first."
            }

            "OW" -> {
                "Cantonal camping law (Art. 8 Campinggesetz) covers one unpermitted night outside campsites only " +
                    "where no public or private interests are affected and without camping gear. Municipal ordinances " +
                    "and posted signs apply first."
            }

            "SZ" -> {
                "No blanket cantonal ban on overnight parking (stays over 48 hours require a permitted campsite), " +
                    "though municipalities may restrict it. Posted signs, parking limits and local bylaws apply first."
            }

            "UR" -> {
                "No general cantonal ban on overnight parking unless restricted by night-parking or time-limit " +
                    "signs or municipal ordinances. Posted signs and local bylaws apply first."
            }

            "AI" -> {
                "Overnight stays in a vehicle are prohibited on car parks except on spaces specifically marked " +
                    "for campers. Posted signs and landowner rules apply first."
            }

            "BS" -> {
                "Overnight stays in vehicles on public car parks and rest stops are prohibited (except designated " +
                    "24-hour motorhome spaces on Bäumlihofstrasse). Posted signs apply first."
            }

            "FR" -> {
                "Overnight stays in vehicles on car parks and rest stops are prohibited outside official motorhome " +
                    "sites. Posted signs apply first."
            }

            "GE" -> {
                "Municipal rules limit camping vehicles and trailers on public streets and car parks to under " +
                    "24 hours; overnight camping on public land requires authority approval. Posted signs apply first."
            }

            "JU" -> {
                "Overnight stays outside official sites are prohibited without municipal or landowner permission. " +
                    "Posted signs and local rules apply first."
            }

            "NW" -> {
                "Overnight stays on car parks and rest stops are prohibited without the landowner's consent. " +
                    "Posted signs apply first."
            }

            "TI" -> {
                "Overnight stays in vehicles on public car parks and rest stops are prohibited under cantonal law. " +
                    "Posted signs apply first."
            }

            "VS" -> {
                "Overnight stays are prohibited along national roads, require a permit along cantonal roads, and " +
                    "are restricted or banned by municipal ordinances. Posted signs apply first."
            }

            else -> {
                "No uniform cantonal rule on sleeping in a parked vehicle; municipalities and landowners set local " +
                    "bans (for example, the City of Bern bans overnight camping on public land), and no camping gear " +
                    "may be set out. Posted signs and municipal bylaws apply first."
            }
        }
    return OvernightSleepingRule(
        regionLabel = regionLabel,
        summary = summary,
        source = if (code == "LU") "TCS (tcs.ch) & SRF" else "TCS (tcs.ch)",
        sourceUrl = TCS_URL,
        checkedDate = SLEEPING_RULES_CHECKED,
    )
}

private fun resolveCountryCode(
    facts: Map<String, String>?,
    point: GeoPoint?,
): String? {
    val explicit =
        facts
            ?.get("addr:country")
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }
    if (explicit != null) return explicit
    return point?.let(CountryLanguages::countryCodeIfLoaded)
}

private fun resolveSwissCantonCode(
    facts: Map<String, String>?,
    point: GeoPoint?,
): String? {
    val state =
        facts?.get("addr:state")
            ?: facts?.get("is_in:state")
    if (!state.isNullOrBlank()) {
        val trimmed = state.trim().uppercase().removePrefix("CH-")
        if (trimmed in SWISS_CANTON_NAMES) return trimmed
        swissCantonCode(state)?.let { return it }
    }
    return point?.let(SwissCantons::cantonCodeIfLoaded)
}

private fun localTagRestrictionNotice(facts: Map<String, String>?): String? {
    if (facts.isNullOrEmpty()) return null
    val overnight = facts.osmTagValues("overnight").map { it.lowercase() }
    val camping = facts.osmTagValues("camping").map { it.lowercase() }
    if ("no" in overnight || "no" in camping) {
        return "OpenStreetMap tags state no overnight stays here. Posted signs always take priority."
    }
    val motorhome = facts.osmTagValues("motorhome").map { it.lowercase() }
    val caravans = facts.osmTagValues("caravans").map { it.lowercase() }
    val caravan = facts.osmTagValues("caravan").map { it.lowercase() }
    val access = facts.osmTagValues("access").map { it.lowercase() }
    if ("no" in motorhome ||
        "no" in caravans ||
        "no" in caravan ||
        access.any { it == "private" || it == "no" || it == "customers" }
    ) {
        return "OpenStreetMap tags restrict vehicle access or motorhomes here. Posted signs always take priority."
    }
    return null
}
