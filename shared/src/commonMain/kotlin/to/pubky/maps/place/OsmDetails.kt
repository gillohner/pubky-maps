package to.pubky.maps.place

import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import to.pubky.maps.search.SearchJson

/** How a place is for wheelchair users, from OSM `wheelchair`. */
enum class Wheelchair(
    val text: String,
) {
    Yes("Wheelchair accessible"),
    Limited("Partly wheelchair accessible"),
    No("Not wheelchair accessible"),
}

/** How a place caters for vegans, from OSM `diet:vegan`. */
enum class Vegan(
    val text: String,
) {
    Only("Vegan only"),
    Yes("Vegan options"),
    Limited("Limited vegan options"),
}

/**
 * A place's OpenStreetMap details, from the OSM tags on its Pinakes card or those an offline area
 * keeps for it. Only what the page shows;
 * every field is null (or empty) when OSM has none.
 */
data class OsmDetails(
    val openingHours: String?,
    val phone: String?,
    /** An https or http link. */
    val website: String?,
    val email: String?,
    val wheelchair: Wheelchair?,
    /** "Italian", "Coffee shop" (OSM `cuisine`, one per `;`). */
    val cuisine: List<String>,
    val operator: String?,
    /** The floor ("Floor 2"), from OSM `level`. */
    val level: String?,
    /** Payments in bitcoin, as OSM `payment:lightning`, `payment:onchain` and `currency:XBT` say. */
    val bitcoin: List<String>,
    val vegan: Vegan? = null,
) {
    val isEmpty: Boolean
        get() =
            openingHours == null && phone == null && website == null && email == null && wheelchair == null &&
                cuisine.isEmpty() && operator == null && level == null && bitcoin.isEmpty() && vegan == null

    companion object {
        /** Every OSM tag [from] reads: the offline areas keep these of their places. */
        val KEYS: List<String> =
            listOf(
                "opening_hours",
                "phone",
                "contact:phone",
                "website",
                "contact:website",
                "email",
                "contact:email",
                "wheelchair",
                "cuisine",
                "operator",
                "level",
                "payment:lightning",
                "payment:lightning_contactless",
                "payment:onchain",
                "currency:XBT",
                "diet:vegan",
            )

        /** The details in [facts] (OSM tag names as keys); null when there are none. */
        fun from(facts: Map<String, String>): OsmDetails? {
            fun first(vararg keys: String): String? =
                keys.firstNotNullOfOrNull { key ->
                    facts[key]
                        ?.split(';')
                        ?.map { it.trim() }
                        ?.firstOrNull { it.isNotEmpty() }
                }
            val details =
                OsmDetails(
                    openingHours = facts["opening_hours"]?.trim()?.ifEmpty { null },
                    phone = first("phone", "contact:phone"),
                    website = first("website", "contact:website")?.let(::webLink),
                    email = first("email", "contact:email")?.takeIf { '@' in it },
                    wheelchair = wheelchairOf(facts["wheelchair"]),
                    cuisine =
                        facts["cuisine"]
                            ?.split(';')
                            ?.map { it.trim() }
                            ?.filter { it.isNotEmpty() }
                            ?.map(::humanize)
                            .orEmpty(),
                    operator = first("operator"),
                    level = first("level")?.let { "Floor $it" },
                    bitcoin = bitcoinPayments(facts),
                    vegan = veganOf(facts["diet:vegan"]),
                )
            return details.takeUnless { it.isEmpty }
        }

        /** Bitcoin payment methods recorded in [facts] (`payment:lightning*`, `payment:onchain`, `currency:XBT`). */
        internal fun bitcoinPayments(facts: Map<String, String>): List<String> =
            buildList {
                if (facts["payment:lightning"] == "yes") add("Lightning")
                if (facts["payment:lightning_contactless"] == "yes") add("Lightning contactless")
                if (facts["payment:onchain"] == "yes") add("Bitcoin on-chain")
                if (isEmpty() && facts["currency:XBT"] == "yes") add("Bitcoin")
            }

        /** A website as OSM has it ("www.example.ch" or "https://..."), as a link the app may open. */
        internal fun webLink(value: String): String? {
            val trimmed = value.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            return when {
                trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                "://" in trimmed -> null
                else -> "https://$trimmed"
            }
        }

        private fun humanize(tag: String): String = tag.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }

        /** How [value] (an OpenStreetMap `wheelchair` tag) maps to [Wheelchair]; null when unknown. */
        internal fun wheelchairOf(value: String?): Wheelchair? =
            when (value?.trim()) {
                "yes", "designated" -> Wheelchair.Yes
                "limited" -> Wheelchair.Limited
                "no" -> Wheelchair.No
                else -> null
            }

        /** How [value] (an OpenStreetMap `diet:vegan` tag) maps to [Vegan]; null when unknown. */
        internal fun veganOf(value: String?): Vegan? =
            when (value?.trim()) {
                "only" -> Vegan.Only
                "yes" -> Vegan.Yes
                "limited" -> Vegan.Limited
                else -> null
            }
    }
}

private val factsMapSerializer = MapSerializer(String.serializer(), String.serializer())

private fun decodeFacts(json: String?): Map<String, String>? {
    if (json == null) return null
    return try {
        SearchJson.decodeFromString(factsMapSerializer, json)
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}

/** Reads a JSON object of OpenStreetMap tags (as kept in region search files and area details) and returns its `wheelchair` access. */
internal fun wheelchairFromFacts(json: String?): Wheelchair? = OsmDetails.wheelchairOf(decodeFacts(json)?.get("wheelchair"))

/**
 * Whether a JSON object of OpenStreetMap tags says the place accepts bitcoin (`currency:XBT`,
 * `payment:lightning*` or `payment:onchain`).
 */
internal fun hasBitcoinFromFacts(json: String?): Boolean = decodeFacts(json)?.let { OsmDetails.bitcoinPayments(it).isNotEmpty() } == true

/** Reads a JSON object of OpenStreetMap tags (as kept in region search files and area details) and returns its `diet:vegan` value. */
internal fun veganFromFacts(json: String?): Vegan? = OsmDetails.veganOf(decodeFacts(json)?.get("diet:vegan"))
