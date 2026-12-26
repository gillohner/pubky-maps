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

/** How a place caters for vegetarians, from OSM `diet:vegetarian`. */
enum class Vegetarian(
    val text: String,
) {
    Only("Vegetarian only"),
    Yes("Vegetarian options"),
    Limited("Limited vegetarian options"),
    No("No vegetarian options"),
}

/** Difficulty tier of an OpenStreetMap `sac_scale` hiking trail. */
enum class TrailDifficultyTier {
    /** Strolling and T1 hiking trails (yellow). */
    Easy,

    /** T2 mountain and T3 demanding mountain trails (red). */
    Mountain,

    /** T4–T6 alpine trails (blue). */
    Alpine,
}

/** Mountain hiking scale from OpenStreetMap `sac_scale`. */
enum class SacScale(
    val osmValue: String,
    val title: String,
    val tier: TrailDifficultyTier,
) {
    Strolling("strolling", "Strolling path", TrailDifficultyTier.Easy),
    Hiking("hiking", "Hiking trail (T1)", TrailDifficultyTier.Easy),
    MountainHiking("mountain_hiking", "Mountain trail (T2)", TrailDifficultyTier.Mountain),
    DemandingMountainHiking("demanding_mountain_hiking", "Demanding mountain trail (T3)", TrailDifficultyTier.Mountain),
    AlpineHiking("alpine_hiking", "Alpine trail (T4)", TrailDifficultyTier.Alpine),
    DemandingAlpineHiking("demanding_alpine_hiking", "Demanding alpine trail (T5)", TrailDifficultyTier.Alpine),
    DifficultAlpineHiking("difficult_alpine_hiking", "Difficult alpine trail (T6)", TrailDifficultyTier.Alpine),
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
    val vegetarian: Vegetarian? = null,
    /** Payment methods accepted (`payment:cash`, `payment:credit_cards`, `payment:debit_cards`, `payment:contactless`). */
    val payments: List<String> = emptyList(),
    val sacScale: SacScale? = null,
    val trailVisibility: String? = null,
    val surface: String? = null,
    /** An https or http link for booking or reservations (`website:booking` or `reservation:website`). */
    val bookingUrl: String? = null,
    /** True when [bookingUrl] came from `reservation:website` instead of `website:booking`. */
    val bookingIsReservation: Boolean = false,
    /** An https or http link to the menu (`website:menu`). */
    val menuUrl: String? = null,
    /** An https or http link to the place's Instagram (`contact:instagram` / `instagram`). */
    val instagramUrl: String? = null,
    /** An https or http link to the place's Facebook (`contact:facebook` / `facebook`). */
    val facebookUrl: String? = null,
    /** An https or http link to the place's Tripadvisor page (`contact:tripadvisor` / `tripadvisor`). */
    val tripadvisorUrl: String? = null,
) {
    val isEmpty: Boolean
        get() =
            !hasDetailRows &&
                bookingUrl == null &&
                menuUrl == null &&
                instagramUrl == null &&
                facebookUrl == null &&
                tripadvisorUrl == null

    /** Whether [OsmDetails] has any field shown in the Details section (booking, menu and social links live in [PlaceQuickLinksRow]). */
    val hasDetailRows: Boolean
        get() =
            openingHours != null || phone != null || website != null || email != null ||
                wheelchair != null || cuisine.isNotEmpty() || operator != null || level != null ||
                bitcoin.isNotEmpty() || vegan != null || vegetarian != null || payments.isNotEmpty() ||
                sacScale != null || trailVisibility != null || surface != null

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
                "website:booking",
                "reservation:website",
                "website:menu",
                "contact:instagram",
                "instagram",
                "contact:facebook",
                "facebook",
                "contact:tripadvisor",
                "tripadvisor",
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
            val sacScale = sacScaleOf(facts["sac_scale"])
            val trailVisibility = trailVisibilityOf(facts["trail_visibility"])
            val surface = if (sacScale != null || trailVisibility != null) trailSurfaceOf(facts["surface"]) else null
            val booking = first("website:booking")?.let(::webLink)
            val reservation = if (booking == null) first("reservation:website")?.let(::webLink) else null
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
                    vegetarian = vegetarianOf(facts["diet:vegetarian"]),
                    payments = standardPayments(facts),
                    sacScale = sacScale,
                    trailVisibility = trailVisibility,
                    surface = surface,
                    bookingUrl = booking ?: reservation,
                    bookingIsReservation = booking == null && reservation != null,
                    menuUrl = first("website:menu")?.let(::webLink),
                    instagramUrl = first("contact:instagram", "instagram")?.let(::instagramLink),
                    facebookUrl = first("contact:facebook", "facebook")?.let(::facebookLink),
                    tripadvisorUrl = first("contact:tripadvisor", "tripadvisor")?.let(::tripadvisorLink),
                )
            return details.takeUnless { it.isEmpty }
        }

        /** Standard payment methods recorded in [facts]. */
        internal fun standardPayments(facts: Map<String, String>): List<String> =
            buildList {
                if (facts["payment:cash"] == "yes") add("Cash")
                if (facts["payment:credit_cards"] == "yes") add("Credit cards")
                if (facts["payment:debit_cards"] == "yes") add("Debit cards")
                if (facts["payment:contactless"] == "yes") add("Contactless")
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
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() } ||
                trimmed.lowercase() in NON_LINK_VALUES
            ) {
                return null
            }
            val candidate =
                when {
                    trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true) -> {
                        trimmed
                    }

                    "://" in trimmed || trimmed.startsWith('/') || trimmed.startsWith('?') || trimmed.startsWith('#') -> {
                        return null
                    }

                    else -> {
                        val authority = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
                        // Reject schemeless `<scheme>:<digits>` tags (e.g. `tel:12345`) while keeping `host:port`.
                        if (':' in authority && !authority.startsWith('[')) {
                            val host = authority.substringBefore(':')
                            if ('.' !in host && !host.equals("localhost", ignoreCase = true)) return null
                        }
                        "https://$trimmed"
                    }
                }
            return httpLink(candidate)
        }

        /** A `tel:` URI when [phone] contains at least one digit; null otherwise. */
        internal fun telUri(phone: String): String? {
            val dialable = phone.filter { it.isDigit() || it == '+' }
            return dialable.takeIf { it.any(Char::isDigit) }?.let { "tel:$it" }
        }

        /** Normalizes an OSM `contact:instagram` / `instagram` URL or handle to an http(s) URL; null when invalid. */
        internal fun instagramLink(value: String): String? =
            socialLink(
                value = value,
                canonicalBase = "https://www.instagram.com/",
                allowedHosts = INSTAGRAM_HOSTS,
                trailingSlashForHandle = true,
            )

        /** Normalizes an OSM `contact:facebook` / `facebook` URL, path or handle to an http(s) URL; null when invalid. */
        internal fun facebookLink(value: String): String? =
            socialLink(
                value = value,
                canonicalBase = "https://www.facebook.com/",
                allowedHosts = FACEBOOK_HOSTS,
                extraPaths = FACEBOOK_PATH_PREFIXES,
                trailingSlashForHandle = false,
            )

        /** Normalizes an OSM `contact:tripadvisor` / `tripadvisor` URL to an http(s) URL on Tripadvisor; null when invalid. */
        internal fun tripadvisorLink(value: String): String? =
            hostCheckedLink(value) { host, path ->
                path.isNotEmpty() && isTripadvisorHost(host)
            }

        private fun socialLink(
            value: String,
            canonicalBase: String,
            allowedHosts: Set<String>,
            extraPaths: List<String> = emptyList(),
            trailingSlashForHandle: Boolean,
        ): String? {
            val trimmed = value.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
            if (trimmed.lowercase() in NON_LINK_VALUES) return null
            val hasHttpScheme =
                trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)
            if (hasHttpScheme) {
                val normalized = httpLink(trimmed) ?: return null
                val afterScheme = normalized.substringAfter("://")
                val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
                val host = authority.substringBefore(':').lowercase()
                val path =
                    afterScheme
                        .substringAfter('/', "")
                        .substringBefore('?')
                        .substringBefore('#')
                        .trim('/')
                return normalized.takeIf { host in allowedHosts && path.isNotEmpty() }
            }
            if ("://" in trimmed) return null
            val bareAuthority = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
            if ('@' in bareAuthority || '\\' in bareAuthority) {
                if (!trimmed.startsWith("@") || '/' in trimmed || '\\' in trimmed || '?' in trimmed || '#' in trimmed) return null
            }
            val bareHost = bareAuthority.substringBefore(':').lowercase()
            if (bareHost in allowedHosts) {
                val normalized = httpLink("https://$trimmed") ?: return null
                val path =
                    trimmed
                        .substringAfter('/', "")
                        .substringBefore('?')
                        .substringBefore('#')
                        .trim('/')
                return normalized.takeIf { path.isNotEmpty() }
            }
            if (":" in trimmed) return null
            val handle = trimmed.removePrefix("@")
            if (handle.isNotEmpty() && handle.lowercase() !in NON_LINK_VALUES && HANDLE_CHARS.matches(handle) &&
                handle.any { it.isLetterOrDigit() }
            ) {
                return if (trailingSlashForHandle) "$canonicalBase$handle/" else "$canonicalBase$handle"
            }
            val matchedPrefix = extraPaths.firstOrNull { trimmed.startsWith(it, ignoreCase = true) }
            if (matchedPrefix != null && trimmed.length > matchedPrefix.length) {
                return canonicalBase + trimmed.trimStart('/')
            }
            return null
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

        /** How [value] (an OpenStreetMap `diet:vegetarian` tag) maps to [Vegetarian]; null when unknown. */
        internal fun vegetarianOf(value: String?): Vegetarian? =
            when (value?.trim()) {
                "only" -> Vegetarian.Only
                "yes" -> Vegetarian.Yes
                "limited" -> Vegetarian.Limited
                "no" -> Vegetarian.No
                else -> null
            }

        /** How [value] (an OpenStreetMap `sac_scale` tag) maps to [SacScale]; null when unknown. */
        internal fun sacScaleOf(value: String?): SacScale? {
            val trimmed = value?.trim()?.lowercase() ?: return null
            return SacScale.entries.firstOrNull { it.osmValue == trimmed }
        }

        /** Humanized OpenStreetMap `trail_visibility`, or null when blank. */
        internal fun trailVisibilityOf(value: String?): String? =
            value
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?.let(::humanize)

        /** Humanized OpenStreetMap `surface` for a trail, or null when blank. */
        internal fun trailSurfaceOf(value: String?): String? =
            value
                ?.trim()
                ?.split(';')
                ?.map { it.trim().lowercase() }
                ?.firstOrNull { it.isNotEmpty() }
                ?.let(::humanize)
    }
}

private val NON_LINK_VALUES = setOf("no", "none", "yes", "true", "false", "na", "n/a", "-")
private val INSTAGRAM_HOSTS = setOf("instagram.com", "www.instagram.com", "m.instagram.com", "instagr.am")
private val FACEBOOK_HOSTS = setOf("facebook.com", "www.facebook.com", "m.facebook.com", "fb.com", "www.fb.com", "fb.me")
private val HANDLE_CHARS = Regex("^[A-Za-z0-9._-]+$")
private val FACEBOOK_PATH_PREFIXES = listOf("pages/", "people/", "groups/", "events/", "p/", "profile.php?id=")

internal fun hostCheckedLink(
    value: String,
    predicate: (host: String, path: String) -> Boolean,
): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() } || trimmed.lowercase() in NON_LINK_VALUES) return null
    val hasHttpScheme =
        trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)
    if (!hasHttpScheme && "://" in trimmed) return null
    val afterScheme = if (hasHttpScheme) trimmed.substringAfter("://") else trimmed
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isEmpty() || '@' in authority || '\\' in authority) return null
    val host = authority.substringBefore(':').lowercase()
    val path =
        afterScheme
            .substringAfter('/', "")
            .substringBefore('?')
            .substringBefore('#')
            .trim('/')
    if (!predicate(host, path)) return null
    return httpLink(if (hasHttpScheme) trimmed else "https://$trimmed")
}

internal fun isTripadvisorHost(host: String): Boolean {
    val labels = host.split('.')
    val tldLabels =
        when {
            labels.size >= 2 && labels[0] == "tripadvisor" -> {
                labels.drop(1)
            }

            labels.size >= 3 &&
                labels[1] == "tripadvisor" &&
                (labels[0] == "www" || labels[0] == "m" || labels[0].length == 2) -> {
                labels.drop(2)
            }

            else -> {
                return false
            }
        }
    return when (tldLabels.size) {
        1 -> tldLabels[0].length in 2..3 && tldLabels[0].all { it in 'a'..'z' }
        2 -> (tldLabels[0] == "co" || tldLabels[0] == "com") && tldLabels[1].length in 2..3 && tldLabels[1].all { it in 'a'..'z' }
        else -> false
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
