package to.pubky.maps.place

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.number
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.METERS_PER_FOOT
import to.pubky.maps.config.VehicleDimension
import to.pubky.maps.config.formatVehicleLimit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.SearchJson
import kotlin.math.roundToLong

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

/** Common OpenStreetMap EV charger plug types (`socket:<osmKey>`), ordered for display and filtering. */
enum class ChargerPlug(
    val osmKey: String,
    val label: String,
    val inFilter: Boolean = true,
) {
    Type2Combo("type2_combo", "CCS"),
    Type2("type2", "Type 2"),
    Type2Cable("type2_cable", "Type 2 cable"),
    Chademo("chademo", "CHAdeMO"),
    TeslaSupercharger("tesla_supercharger", "Tesla Supercharger"),
    TeslaDestination("tesla_destination", "Tesla Destination", inFilter = false),
    Schuko("schuko", "Schuko"),
    CeeBlue("cee_blue", "CEE blue"),
    CeeRed16A("cee_red_16a", "CEE red 16 A", inFilter = false),
    CeeRed32A("cee_red_32a", "CEE red 32 A", inFilter = false),
    Type1("type1", "Type 1"),
    Type1Combo("type1_combo", "CCS1"),
    Nacs("nacs", "NACS"),
    TypeE("typee", "Type E", inFilter = false),
    TypeJ("typej", "Type J", inFilter = false),
    Sev1011("sev1011", "Swiss T13/T23", inFilter = false),
}

/** One EV charger plug type with optional socket count and maximum output in kW. */
data class ChargerSocket(
    val key: String,
    val label: String,
    val count: Int? = null,
    val powerKw: Double? = null,
) {
    /** Concise plug summary such as `"2× CCS 150 kW"`, `"Type 2 22 kW"`, or `"CHAdeMO"`. */
    fun displayText(): String {
        val prefix = count?.let { "$it× " }.orEmpty()
        val suffix = powerKw?.let { " ${formatPowerKw(it)}" }.orEmpty()
        return "$prefix$label$suffix"
    }
}

/** Label shown when an EV charging station carries no OSM `socket:*` tag. */
internal const val PLUG_NOT_KNOWN = "Plug not known"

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
    /** EV charger plug types (`socket:*` and `socket:*:output`), fastest first. */
    val sockets: List<ChargerSocket> = emptyList(),
    /** Fuel grades available (`fuel:*=yes`, including LPG and AdBlue). */
    val fuels: List<String> = emptyList(),
    /** Whether a fee applies (`"Free"`, `"Paid"`, or `"Paid (0.50 CHF/kWh)"`). */
    val fee: String? = null,
    /** Non-Bitcoin payment methods accepted (`payment:*=yes`). */
    val payments: List<String> = emptyList(),
    /** Motorhome or caravan access (`motorhome`, `caravan`), e.g. `"Motorhomes allowed"`. */
    val motorhome: String? = null,
    /** Power supply on pitches or service points (`power_supply`), e.g. `"Power hookup"`. */
    val powerSupply: String? = null,
    /** Fresh or drinking water availability (`water_point`, or `drinking_water` on motorhome sites). */
    val waterPoint: String? = null,
    /** Sanitary waste disposal availability (`sanitary_dump_station*`). */
    val dumpStation: String? = null,
    /** Seasonal opening (`seasonal`), e.g. `"Open all year"` or `"Season: Apr-Oct"`. */
    val season: String? = null,
    /**
     * Maximum vehicle length (`maxlength`) in metres, from its smallest to its largest part, or null when unknown,
     * unparseable or out of range (under 10 cm, over 100 m; a height over 50 m).
     */
    val maxLengthRange: ClosedFloatingPointRange<Double>? = null,
    /** Maximum vehicle height (`maxheight`, such as a car park's barrier) as [maxLengthRange] holds the length. */
    val maxHeightRange: ClosedFloatingPointRange<Double>? = null,
    /** Toilets on site (`toilets`), e.g. `"Toilets"` or `"No toilets"`. */
    val toilets: String? = null,
    /** Showers on site (`shower`), e.g. `"Hot showers"` or `"No showers"`. */
    val shower: String? = null,
    /** Whether dogs may come (`dog`), e.g. `"Dogs allowed"`, `"Dogs on a lead"` or `"No dogs"`. */
    val dogs: String? = null,
    /** A washing machine or laundry on site (`washing_machine`, `laundry`), e.g. `"Washing machine"` or `"No laundry"`. */
    val laundry: String? = null,
    /** Backcountry or wild camping site (`backcountry=yes|designated`), e.g. `"Backcountry"`. */
    val backcountry: String? = null,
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
                bitcoin.isNotEmpty() || vegan != null || vegetarian != null || sacScale != null ||
                trailVisibility != null || surface != null || sockets.isNotEmpty() ||
                fuels.isNotEmpty() || fee != null || payments.isNotEmpty() || hasMotorhomeFacts ||
                toilets != null || shower != null || dogs != null || laundry != null ||
                backcountry != null || maxHeightMeters != null

    /**
     * Whether any motorhome/camping fact is present. [maxHeightMeters] is none: a car park or petrol station
     * roof has one far more often than a site, and its row is no motorhome row for that.
     */
    val hasMotorhomeFacts: Boolean
        get() =
            motorhome != null || powerSupply != null || waterPoint != null ||
                dumpStation != null || maxLengthMeters != null || season != null

    /** The largest part of [maxLengthRange], which the search compares with My vehicle's length. */
    val maxLengthMeters: Double? get() = maxLengthRange?.endInclusive

    /** The largest part of [maxHeightRange], which the search compares with My vehicle's height. */
    val maxHeightMeters: Double? get() = maxHeightRange?.endInclusive

    /** [maxLengthRange] as the place page, the Overnight card and search rows read it in [unit], e.g. `"Max length 8.5 m"`. */
    fun maxLengthText(unit: DistanceUnit): String? {
        val range = maxLengthRange ?: return null
        return "Max length ${formatVehicleLimit(range, VehicleDimension.Length, unit)}"
    }

    /** [maxHeightRange] as [maxLengthText] reads the length: `"Max height 2.1 m"`, `"Max height 6.8 ft"`, `"Max height 2.5–3.5 m"`. */
    fun maxHeightText(unit: DistanceUnit): String? {
        val range = maxHeightRange ?: return null
        return "Max height ${formatVehicleLimit(range, VehicleDimension.Height, unit)}"
    }

    /** True when OpenStreetMap tags mark the site as backcountry (`backcountry=yes|designated`). */
    internal val isBackcountry: Boolean get() = backcountry != null

    /** True when [fee] explicitly states no charge (`"Free"`). */
    internal val isFreeFee: Boolean get() = fee == "Free"

    /** True when [powerSupply] confirms power hookup is available. */
    internal val hasPowerSupply: Boolean get() = powerSupply != null && !powerSupply.startsWith("No ")

    /** True when [waterPoint] confirms fresh or drinking water is available. */
    internal val hasWaterPoint: Boolean
        get() = waterPoint != null && !waterPoint.startsWith("No ") && !waterPoint.startsWith("Not ")

    /** True when [dumpStation] confirms sanitary/waste disposal is available. */
    internal val hasDumpStation: Boolean get() = dumpStation != null && !dumpStation.startsWith("No ")

    /** True when [toilets] says there are toilets (for customers too). */
    internal val hasToilets: Boolean get() = toilets != null && !toilets.startsWith("No ")

    /** True when [shower] says there are showers (for customers too, cold ones too). */
    internal val hasShower: Boolean get() = shower != null && !shower.startsWith("No ")

    /** True when [laundry] says there is a washing machine or a laundry on site (for customers too). */
    internal val hasLaundry: Boolean get() = laundry != null && laundry != NO_LAUNDRY

    /** True when [dogs] says dogs may stay on the site (on a lead too; "outside only" is a café's terrace, not a pitch). */
    internal val allowsDogs: Boolean get() = dogs == DOGS_ALLOWED || dogs == DOGS_ON_A_LEAD

    /** Whether these details satisfy the selected EV [plugKey] and [minPowerKw] filters. */
    fun matchesChargerFilter(
        plugKey: String?,
        minPowerKw: Int?,
    ): Boolean {
        if (plugKey == null && minPowerKw == null) return true
        return if (plugKey != null) {
            sockets.any { socket ->
                socket.key == plugKey && (minPowerKw == null || (socket.powerKw != null && socket.powerKw >= minPowerKw))
            }
        } else {
            sockets.any { socket -> socket.powerKw != null && socket.powerKw >= minPowerKw!! }
        }
    }

    /**
     * True when [plugKey] or [minPowerKw] cannot be evaluated for this station because the plug list
     * is missing or the relevant socket lacks a kW rating.
     */
    fun isMissingChargerFilterData(
        plugKey: String?,
        minPowerKw: Int?,
    ): Boolean {
        if (plugKey == null && minPowerKw == null) return false
        if (sockets.isEmpty()) return true
        if (matchesChargerFilter(plugKey, minPowerKw)) return false
        return if (plugKey != null) {
            sockets.any { it.key == plugKey && it.powerKw == null }
        } else {
            sockets.any { it.powerKw == null }
        }
    }

    companion object {
        internal val PAYMENT_TAG_LABELS: List<Pair<String, String>> =
            listOf(
                "payment:cash" to "Cash",
                "payment:credit_cards" to "Credit cards",
                "payment:debit_cards" to "Debit cards",
                "payment:contactless" to "Contactless",
                "payment:cards" to "Cards",
                "payment:app" to "App",
                "payment:rfid" to "RFID",
                "payment:membership_card" to "Membership card",
                "payment:fuel_card" to "Fuel card",
                "payment:dkv" to "DKV",
                "payment:uta" to "UTA",
            )

        internal val FUEL_TAG_LABELS: List<Pair<String, String>> =
            listOf(
                "fuel:diesel" to "Diesel",
                "fuel:HGV_diesel" to "HGV diesel",
                "fuel:octane_95" to "Petrol 95",
                "fuel:e10" to "E10",
                "fuel:e5" to "E5",
                "fuel:octane_98" to "Petrol 98",
                "fuel:octane_91" to "Petrol 91",
                "fuel:octane_92" to "Petrol 92",
                "fuel:octane_87" to "Petrol 87",
                "fuel:octane_100" to "Petrol 100",
                "fuel:e85" to "E85",
                "fuel:lpg" to "LPG",
                "fuel:cng" to "CNG",
                "fuel:lng" to "LNG",
                "fuel:adblue" to "AdBlue",
                "fuel:biodiesel" to "Biodiesel",
                "fuel:hydrogen" to "Hydrogen",
                "fuel:electricity" to "EV charging",
            )

        /** Extra charger/fuel keys fetched alongside [KEYS] whose `"yes"` value alone is not shown (`:output`, `charge`, `amenity`). */
        internal val CHARGER_OUTPUT_KEYS: List<String> =
            ChargerPlug.entries.map { "socket:${it.osmKey}:output" } +
                listOf("charge", "amenity", "fuel:hgv_diesel")

        /** Extra motorhome site keys fetched alongside [KEYS] (`tourism` kind and `drinking_water` context-gated in [from]). */
        internal val MOTORHOME_EXTRA_KEYS: List<String> = listOf("tourism", "drinking_water")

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
                "fee",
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
                "motorhome",
                "caravans",
                "caravan",
                "power_supply",
                "water_point",
                "sanitary_dump_station",
                "sanitary_dump_station:grey_water",
                "sanitary_dump_station:chemical_toilet",
                "maxlength",
                "maxheight",
                "seasonal",
                "toilets",
                "shower",
                "dog",
                "washing_machine",
                "laundry",
                "backcountry",
            ) +
                PAYMENT_TAG_LABELS.map { it.first } +
                ChargerPlug.entries.map { "socket:${it.osmKey}" } +
                FUEL_TAG_LABELS.map { it.first }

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
            val motorhomeSite = isMotorhomeSite(facts)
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
                    sacScale = sacScale,
                    trailVisibility = trailVisibility,
                    surface = surface,
                    bookingUrl = booking ?: reservation,
                    bookingIsReservation = booking == null && reservation != null,
                    menuUrl = first("website:menu")?.let(::webLink),
                    instagramUrl = first("contact:instagram", "instagram")?.let(::instagramLink),
                    facebookUrl = first("contact:facebook", "facebook")?.let(::facebookLink),
                    tripadvisorUrl = first("contact:tripadvisor", "tripadvisor")?.let(::tripadvisorLink),
                    sockets = chargerSockets(facts),
                    fuels = fuelTypes(facts),
                    fee = feeText(facts),
                    payments = standardPayments(facts),
                    motorhome = motorhomeAccessText(facts),
                    powerSupply = powerSupplyText(facts),
                    waterPoint = waterPointText(facts, motorhomeSite),
                    dumpStation = dumpStationText(facts),
                    season = seasonText(facts),
                    maxLengthRange = maxLengthRangeOf(facts),
                    maxHeightRange = maxHeightRangeOf(facts),
                    toilets = toiletsText(facts),
                    shower = showerText(facts),
                    dogs = dogsText(facts),
                    laundry = laundryText(facts),
                    backcountry = backcountryText(facts),
                )
            return details.takeUnless { it.isEmpty }
        }

        /** EV charger plugs from `socket:<key>` and `socket:<key>:output` in [facts], sorted fastest first. */
        internal fun chargerSockets(facts: Map<String, String>): List<ChargerSocket> {
            val socketKeys = LinkedHashSet<String>()
            for (tag in facts.keys) {
                if (!tag.startsWith("socket:")) continue
                val rest = tag.removePrefix("socket:")
                if (rest.isEmpty()) continue
                val key =
                    if (rest.endsWith(":output")) {
                        rest.removeSuffix(":output")
                    } else {
                        rest
                    }
                if (key.isNotEmpty() && ':' !in key) socketKeys += key
            }
            if (socketKeys.isEmpty()) return emptyList()
            val out = ArrayList<ChargerSocket>(socketKeys.size)
            for (key in socketKeys) {
                val rawValue = facts["socket:$key"]?.trim()?.lowercase()
                if (rawValue in ABSENT_SOCKET_VALUES) continue
                val powerKw = parsePowerKw(facts["socket:$key:output"])
                if (rawValue == null && powerKw == null) continue
                val count = rawValue?.let(::parseSocketCount)
                out +=
                    ChargerSocket(
                        key = key,
                        label = chargerPlugLabel(key),
                        count = count,
                        powerKw = powerKw,
                    )
            }
            return out.sortedWith(
                compareByDescending<ChargerSocket> { it.powerKw ?: -1.0 }
                    .thenBy { chargerPlugOrder(it.key) }
                    .thenBy { it.label },
            )
        }

        /** Fuel types accepted (`fuel:*=yes`, including LPG and AdBlue) in display order. */
        internal fun fuelTypes(facts: Map<String, String>): List<String> =
            buildList {
                for ((key, label) in FUEL_TAG_LABELS) {
                    val present =
                        facts[key]?.trim()?.equals("yes", ignoreCase = true) == true ||
                            (key == "fuel:HGV_diesel" && facts["fuel:hgv_diesel"]?.trim()?.equals("yes", ignoreCase = true) == true)
                    if (present && label !in this) add(label)
                }
            }

        /** Plain-word fee summary (`"Free"`, `"Paid"`, or `"Paid (0.50 CHF/kWh)"`), or null when omitted. */
        internal fun feeText(facts: Map<String, String>): String? {
            val rawFee = facts["fee"]?.trim()?.lowercase()
            val rawCharge = facts["charge"]?.trim()?.takeIf { it.isNotEmpty() }
            val freeCharge = rawCharge != null && isFreeChargeValue(rawCharge)
            val paidCharge =
                rawCharge?.takeIf {
                    !freeCharge && it.lowercase() !in IGNORED_DETAIL_VALUES && !it.equals("yes", ignoreCase = true)
                }
            return when (rawFee) {
                "no" -> "Free"
                "yes", "only" -> paidCharge?.let { "Paid ($it)" } ?: "Paid"
                else -> if (freeCharge) "Free" else paidCharge?.let { "Paid ($it)" }
            }
        }

        /** Standard payment methods recorded in [facts] (`payment:*=yes`). */
        internal fun standardPayments(facts: Map<String, String>): List<String> =
            buildList {
                for ((key, label) in PAYMENT_TAG_LABELS) {
                    if (key == "payment:cards" && ("Credit cards" in this || "Debit cards" in this)) continue
                    if (facts[key]?.trim()?.equals("yes", ignoreCase = true) == true) add(label)
                }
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

private val ABSENT_SOCKET_VALUES = setOf("no", "0", "none", "false", "")
private val FREE_CHARGE_VALUES = setOf("no", "free", "none")
private val EXPLICIT_POWER_REGEX =
    Regex("(?:^|(?<=[\\s;/,+(\\-*>~=:\u2013\u2014×])|(?<=\\d[x×]))(\\d+(?:[.,]\\d+)?)\\s*(kw|w)(?![a-z0-9])", RegexOption.IGNORE_CASE)
private val BARE_POWER_REGEX = Regex("^\\d+(?:[.,]\\d+)?$")
private const val MIN_POWER_KW = 0.1
private const val MAX_BARE_KW = 1000.0
private const val MIN_BARE_WATTS = 3000.0
private const val MAX_POWER_KW = 2000.0
private val PLUG_BY_KEY = ChargerPlug.entries.associateBy { it.osmKey }
private val PLUG_ORDER_BY_KEY = ChargerPlug.entries.withIndex().associate { (i, plug) -> plug.osmKey to i }

private fun isFreeChargeValue(raw: String): Boolean =
    raw.lowercase() in FREE_CHARGE_VALUES ||
        raw.replace(',', '.').toDoubleOrNull()?.let { it.isFinite() && it == 0.0 } == true

internal fun chargerPlugLabel(key: String): String =
    PLUG_BY_KEY[key]?.label ?: key.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }

internal fun chargerPlugOrder(key: String): Int = PLUG_ORDER_BY_KEY[key] ?: Int.MAX_VALUE

private fun parseSocketCount(raw: String): Int? {
    val parts = raw.split(';').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null
    val counts = parts.map { it.toIntOrNull()?.takeIf { n -> n > 0 } ?: return null }
    return counts.sum()
}

internal fun parsePowerKw(raw: String?): Double? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    var best: Double? = null
    for (match in EXPLICIT_POWER_REGEX.findAll(text)) {
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
        if (!number.isFinite()) continue
        val kw = if (match.groupValues[2].equals("w", ignoreCase = true)) number / 1000.0 else number
        if (kw in MIN_POWER_KW..MAX_POWER_KW && (best == null || kw > best)) {
            best = kw
        }
    }
    if (best != null) return best
    // Bare numbers count only when every semicolon-separated part is a plain number (no unknown units/text beside them).
    val parts = text.split(';').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty() || parts.any { !BARE_POWER_REGEX.matches(it) }) return null
    for (part in parts) {
        val number = part.replace(',', '.').toDoubleOrNull() ?: continue
        if (!number.isFinite()) continue
        val kw =
            when {
                number in MIN_POWER_KW..MAX_BARE_KW -> number
                number >= MIN_BARE_WATTS -> number / 1000.0
                else -> continue
            }
        if (kw in MIN_POWER_KW..MAX_POWER_KW && (best == null || kw > best)) {
            best = kw
        }
    }
    return best
}

internal fun formatPowerKw(kw: Double): String {
    val tenths = (kw * 10.0).roundToLong()
    return if (tenths % 10L == 0L) {
        "${tenths / 10L} kW"
    } else {
        "${tenths / 10L}.${tenths % 10L} kW"
    }
}

/**
 * Whether a place with [category], Pinakes [osmCategory], or [facts] is an EV charging station, also one whose
 * `amenity` is a `;` list such as `parking;charging_station`.
 */
internal fun isChargingStation(
    category: String? = null,
    osmCategory: String? = null,
    facts: Map<String, String>? = null,
): Boolean = isAmenity("charging_station", "Charging station", category, osmCategory, facts)

/**
 * Whether a place with [category], Pinakes [osmCategory], or [facts] is a petrol/fuel station, also one whose
 * `amenity` is a `;` list such as `fuel;car_wash`.
 */
internal fun isFuelStation(
    category: String? = null,
    osmCategory: String? = null,
    facts: Map<String, String>? = null,
): Boolean = isAmenity("fuel", "Petrol station", category, osmCategory, facts)

/**
 * Whether the first `amenity` value in [facts] (the one [to.pubky.maps.search.categoryOf] names the place by) is
 * neither `charging_station` nor `fuel`, as in `parking;charging_station`: a car park first that also has a
 * charger, so its search row keeps the overnight price and utility line a charger or petrol station drops.
 * With no `amenity` value in [facts], a raw Pinakes [category] such as `amenity/parking;charging_station` says
 * it, as it does for [isChargingStation].
 */
internal fun isNamedByOtherAmenity(
    category: String?,
    facts: Map<String, String>?,
): Boolean {
    val first =
        facts?.osmTagValues("amenity")?.firstOrNull()
            ?: amenityOsmCategoryValues(category).firstOrNull()
            ?: return false
    return first != "charging_station" && first != "fuel"
}

private fun isAmenity(
    value: String,
    label: String,
    category: String?,
    osmCategory: String?,
    facts: Map<String, String>?,
): Boolean =
    facts?.osmTagValues("amenity")?.contains(value) == true ||
        isAmenityOsmCategory(value, osmCategory) ||
        isAmenityOsmCategory(value, category) ||
        category == label

/** Whether [osmCategory] is `amenity/<value>`, also with a `;` list such as `amenity/parking;<value>`. */
private fun isAmenityOsmCategory(
    value: String,
    osmCategory: String?,
): Boolean = value in amenityOsmCategoryValues(osmCategory)

/** The values of an `amenity/<values>` [osmCategory] in their order (`amenity/parking;fuel`), else none. */
internal fun amenityOsmCategoryValues(osmCategory: String?): List<String> {
    if (osmCategory == null) return emptyList()
    val slash = osmCategory.indexOf('/')
    if (slash <= 0 || osmCategory.substring(0, slash).trim().lowercase() != "amenity") return emptyList()
    return osmCategory.substring(slash + 1).osmTagValues()
}

/** Whether a place with [facts] is a motorhome/camping/service place whose `drinking_water` tag is relevant. */
internal fun isMotorhomeSite(facts: Map<String, String>): Boolean {
    if (facts.isEmpty()) return false
    if (facts.osmTagValues("tourism").any { it in MOTORHOME_TOURISM_VALUES }) return true
    if (facts.osmTagValues("amenity").any { it in MOTORHOME_AMENITY_VALUES }) return true
    if (MOTORHOME_SITE_KEYS.any { hasNonRefusedTagValues(facts, it) }) return true
    for (rawKey in facts.keys) {
        val key = rawKey.normalizedOsmKey()
        if (key.startsWith(SANITARY_DUMP_PREFIX) && hasNonRefusedTagValues(facts, key)) return true
    }
    return false
}

private fun hasNonRefusedTagValues(
    facts: Map<String, String>,
    key: String,
): Boolean {
    val values = facts.osmTagValues(key)
    return values.isNotEmpty() && values.none { it in MOTORHOME_REFUSAL_VALUES }
}

/**
 * Whether an `amenity=water_point` carries an explicit vehicle access tag (`motorhome`,
 * `caravans`, `caravan` other than `no`), so public water points outside Europe without vehicle
 * tags are omitted from the Motorhomes layer.
 */
internal fun hasVehicleWaterPointTags(facts: Map<String, String>): Boolean =
    listOf("motorhome", "caravans", "caravan").any { key ->
        val raw = facts[key]?.trim()?.lowercase() ?: return@any false
        raw.isNotEmpty() && raw != "no" && raw !in IGNORED_DETAIL_VALUES
    }

/** Whether an `amenity=water_point` explicitly forbids motorhomes/caravans without a positive tag. */
internal fun forbidsVehicleWaterPoint(facts: Map<String, String>): Boolean =
    !hasVehicleWaterPointTags(facts) &&
        listOf("motorhome", "caravans", "caravan").any { key ->
            facts[key]?.trim()?.lowercase() == "no"
        }

/** Whether a place with [category], Pinakes [osmCategory], or [facts] is a motorhome/camping/service place. */
internal fun isMotorhomePlace(
    category: String? = null,
    osmCategory: String? = null,
    facts: Map<String, String>? = null,
): Boolean =
    (facts != null && isMotorhomeSite(facts)) ||
        isMotorhomeOsmCategory(osmCategory) ||
        isMotorhomeOsmCategory(category) ||
        category in MOTORHOME_CATEGORIES

private fun isMotorhomeOsmCategory(osmCategory: String?): Boolean {
    if (osmCategory == null) return false
    if (osmCategory in MOTORHOME_CATEGORY_TAGS) return true
    val slash = osmCategory.indexOf('/')
    if (slash <= 0) return false
    val key = osmCategory.substring(0, slash).trim().lowercase()
    return osmCategory.substring(slash + 1).osmTagValues().any { "$key/$it" in MOTORHOME_CATEGORY_TAGS }
}

/**
 * Concise charger/fuel summary for a search result row: plugs (or [PLUG_NOT_KNOWN] when missing on a
 * charging station), fuel types (including LPG and AdBlue), operator (when not already in [title]),
 * fee (unless [includeFee] is false), and payment methods. Null for non-charger/non-fuel places without
 * sockets or fuels.
 */
internal fun chargerFuelSummaryText(
    title: String,
    isChargingStation: Boolean,
    isFuelStation: Boolean,
    osm: OsmDetails?,
    includeMissingPlug: Boolean = true,
    includeFuels: Boolean = true,
    includeFee: Boolean = true,
): String? {
    val sockets = osm?.sockets.orEmpty()
    val fuels = if (includeFuels) osm?.fuels.orEmpty() else emptyList()
    val operatorPart = osm?.operator?.takeIf { op -> !title.contains(op, ignoreCase = true) }
    val feePart = osm?.fee?.takeIf { includeFee }
    val payPart = osm?.let { (it.payments + it.bitcoin).distinct() }?.takeIf { it.isNotEmpty() }?.joinToString(", ")
    if (!isChargingStation && !isFuelStation && sockets.isEmpty() && fuels.isEmpty()) return null
    val plugsPart =
        when {
            sockets.isNotEmpty() -> sockets.joinToString(", ") { it.displayText() }
            isChargingStation && includeMissingPlug -> PLUG_NOT_KNOWN
            else -> null
        }
    val fuelsPart = fuels.takeIf { it.isNotEmpty() }?.joinToString(", ")
    return listOfNotNull(plugsPart, fuelsPart, operatorPart, feePart, payPart)
        .joinToString(" · ")
        .ifEmpty { null }
}

/** First-line summary for overnight, motorhome, and camping search rows: price or `"Free"` and available utilities. */
internal data class OvernightRowSummary(
    val priceText: String? = null,
    val hasPower: Boolean = false,
    val hasWater: Boolean = false,
    val hasDump: Boolean = false,
)

private const val MAX_OVERNIGHT_ROW_PRICE_CHARS = 20

/**
 * Extracts price/`"Free"` (collapsing long tariff texts to `"Paid"`) and known utility flags
 * (power, water, dump) for the first line of an overnight/motorhome/camping search result row, or
 * null when no overnight fact is known or when the place is primarily an EV charger or petrol
 * station.
 */
internal fun overnightRowSummary(
    isOvernightPlace: Boolean,
    isChargingStation: Boolean,
    isFuelStation: Boolean,
    osm: OsmDetails?,
): OvernightRowSummary? {
    if (!isOvernightPlace || isChargingStation || isFuelStation || osm == null) return null
    val priceText =
        when (val fee = osm.fee) {
            null -> {
                null
            }

            "Free", "Paid" -> {
                fee
            }

            else -> {
                val raw =
                    if (fee.startsWith("Paid (") && fee.endsWith(")")) {
                        fee.removePrefix("Paid (").removeSuffix(")").trim()
                    } else {
                        fee
                    }
                if (raw.length <= MAX_OVERNIGHT_ROW_PRICE_CHARS && ';' !in raw && '\n' !in raw) raw else "Paid"
            }
        }
    val hasPower = osm.hasPowerSupply
    val hasWater = osm.hasWaterPoint
    val hasDump = osm.hasDumpStation
    if (priceText == null && !hasPower && !hasWater && !hasDump) return null
    return OvernightRowSummary(priceText = priceText, hasPower = hasPower, hasWater = hasWater, hasDump = hasDump)
}

/**
 * Concise search-row summary for a charging station, fuel station or motorhome/camping place
 * (motorhome access, power, water, dump, max length, max height, season and fee), sizes in [unit].
 */
internal fun placeDetailsSummaryText(
    title: String,
    isChargingStation: Boolean,
    isFuelStation: Boolean,
    isMotorhomePlace: Boolean,
    osm: OsmDetails?,
    includeMissingPlug: Boolean = true,
    includeFuels: Boolean = true,
    includeOvernightAmenities: Boolean = true,
    unit: DistanceUnit,
): String? {
    // With the overnight line shown above ([includeOvernightAmenities] false), it already says the price.
    val chargerFuel =
        chargerFuelSummaryText(
            title,
            isChargingStation,
            isFuelStation,
            osm,
            includeMissingPlug,
            includeFuels,
            includeFee = includeOvernightAmenities,
        )
    if (!isMotorhomePlace && osm?.hasMotorhomeFacts != true) return chargerFuel
    val feePart = if (chargerFuel != null || !includeOvernightAmenities) null else osm?.fee
    val powerPart =
        osm?.powerSupply?.takeIf { includeOvernightAmenities || it.startsWith("No ") }
    val waterPart =
        osm?.waterPoint?.takeIf {
            includeOvernightAmenities || it.startsWith("No ") || it.contains("not drinking", ignoreCase = true)
        }
    val dumpPart =
        osm?.dumpStation?.takeIf { includeOvernightAmenities || it.startsWith("No ") }
    val mhParts =
        listOfNotNull(
            osm?.motorhome,
            powerPart,
            waterPart,
            dumpPart,
            osm?.maxLengthText(unit),
            osm?.maxHeightText(unit),
            osm?.season,
            feePart,
        )
    return (listOfNotNull(chargerFuel) + mhParts).joinToString(" · ").ifEmpty { null }
}

/** The values of a semicolon-delimited OpenStreetMap tag string, trimmed, lower case and non-empty. */
internal fun String?.osmTagValues(): List<String> =
    this
        ?.split(';')
        ?.map { it.trim().lowercase() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()

/**
 * The values of OpenStreetMap [key] in [this], split at `;`, trimmed, lower case and non-empty.
 * Collects every matching entry when keys differ by case or whitespace without allocating new
 * strings for keys that are already trimmed lowercase ASCII.
 */
internal fun Map<String, String>.osmTagValues(key: String): List<String> {
    if (isEmpty()) return emptyList()
    val normalizedKey = key.normalizedOsmKey()
    var singleRaw: String? = null
    var multiple: MutableList<String>? = null
    for ((entryKey, entryValue) in this) {
        if (!entryKey.matchesNormalizedOsmKey(normalizedKey)) continue
        if (entryValue.isBlank()) continue
        if (singleRaw == null) {
            singleRaw = entryValue
        } else {
            if (multiple == null) {
                multiple = singleRaw.osmTagValues().toMutableList()
            }
            multiple.addAll(entryValue.osmTagValues())
        }
    }
    val raw = singleRaw ?: return emptyList()
    return multiple ?: raw.osmTagValues()
}

internal fun String.normalizedOsmKey(): String {
    if (isEmpty()) return this
    if (this[0].isWhitespace() || this[length - 1].isWhitespace()) return trim().lowercase()
    for (i in 0 until length) {
        val ch = this[i]
        if (ch in 'A'..'Z' || ch.code >= ASCII_LIMIT) return trim().lowercase()
    }
    return this
}

private fun String.matchesNormalizedOsmKey(normalizedKey: String): Boolean {
    if (this == normalizedKey) return true
    var start = 0
    var end = length
    while (start < end && this[start].isWhitespace()) start++
    while (end > start && this[end - 1].isWhitespace()) end--
    if (end - start != normalizedKey.length) {
        for (i in start until end) {
            if (this[i].code >= ASCII_LIMIT) return substring(start, end).lowercase() == normalizedKey
        }
        return false
    }
    for (i in 0 until normalizedKey.length) {
        val ch = this[start + i]
        val expected = normalizedKey[i]
        if (ch == expected) continue
        if (ch in 'A'..'Z' && (ch.code + ASCII_CASE_DELTA).toChar() == expected) continue
        if (ch.code >= ASCII_LIMIT || expected.code >= ASCII_LIMIT) {
            return substring(start, end).lowercase() == normalizedKey
        }
        return false
    }
    return true
}

private const val ASCII_LIMIT = 128
private const val ASCII_CASE_DELTA = 'a'.code - 'A'.code
private val MOTORHOME_SITE_KEYS =
    listOf("motorhome", "caravan", "caravans", "power_supply", "water_point", "sanitary_dump_station")
private val MOTORHOME_REFUSAL_VALUES = setOf("no", "discouraged", "false", "none", "0")
private const val SANITARY_DUMP_PREFIX = "sanitary_dump_station:"

private val MOTORHOME_TOURISM_VALUES = setOf("caravan_site", "camp_site")
private val MOTORHOME_AMENITY_VALUES = setOf("sanitary_dump_station", "water_point")
private val MOTORHOME_CATEGORY_TAGS =
    setOf("tourism/caravan_site", "tourism/camp_site", "amenity/sanitary_dump_station", "amenity/water_point")
private val MOTORHOME_CATEGORIES =
    setOf("Caravan site", "Motorhome site", "Campsite", "Camp site", "Dump station", "Water point") + MOTORHOME_CATEGORY_TAGS

internal fun motorhomeAccessText(facts: Map<String, String>): String? {
    fun labelFor(
        raw: String?,
        plural: String,
    ): Pair<String, String>? {
        val norm = raw?.trim()?.lowercase() ?: return null
        val text =
            when (norm) {
                "yes", "designated", "permissive" -> "$plural allowed"
                "only" -> "$plural only"
                "no" -> "No ${plural.lowercase()}"
                "customers" -> "$plural (customers)"
                "discouraged" -> "$plural discouraged"
                "destination" -> "$plural (destination only)"
                "permit" -> "$plural (permit)"
                else -> return null
            }
        return norm to text
    }
    val mh = labelFor(facts["motorhome"], "Motorhomes")
    val caravan = labelFor(facts["caravans"], "Caravans") ?: labelFor(facts["caravan"], "Caravans")
    if (mh == null) return caravan?.second
    if (caravan == null) return mh.second
    if (mh.first == caravan.first) return mh.second
    return "${mh.second} · ${caravan.second}"
}

private val POWER_YES_TOKENS = setOf("yes", "y", "designated", "permissive", "public", "true", "electricity", "power")
private val POWER_NO_TOKENS = setOf("no", "false", "0")
private val POWER_SOCKET_EXACT =
    setOf(
        "schuko",
        "europlug",
        "bs_1363",
        "bs1363",
        "bs_546",
        "as_3112",
        "as3112",
        "as_3123",
        "as3123",
        "as3123_5pin",
        "sev_1011",
        "sev1011",
        "iec_60309",
        "iec60309",
        "type_e",
        "type_f",
        "type_g",
        "type_j",
        "type_k",
        "type_l",
        "type_b",
        "type_c",
        "type_2",
        "ccs",
        "chademo",
        "caravan_socket",
        "socket",
        "sockets",
    )
private val POWER_COUNT_PREFIX_REGEX = Regex("""^([1-9]\d*)\s*x\s*(.+)$""")
private val POWER_CEE_REGEX = Regex("""^cee(?:_?[a-z0-9]+)*$""")
private val POWER_NEMA_REGEX = Regex("""^(?:nema(?:[_ -]?[a-z0-9]+)+|(?:tt|l?\d+)-\d+r)$""")
private val POWER_USB_REGEX = Regex("""^usb(?:[_ -]?[ac])?$""")
private val POWER_AMOUNT_REGEX = Regex("""^(?:max\s+)?(\d+(?:[.,]\d+)?)(?:\s*(?:a|amp|amps|v|volt|volts|w|kw|va|kva|hz))?$""")

private fun isRecognizedPowerSocketOrAmount(tokenLower: String): Boolean {
    val stripped =
        POWER_COUNT_PREFIX_REGEX
            .matchEntire(tokenLower)
            ?.groupValues
            ?.get(2)
            ?.trim()
            ?: tokenLower
    if (stripped in POWER_SOCKET_EXACT ||
        POWER_CEE_REGEX.matches(stripped) ||
        POWER_NEMA_REGEX.matches(stripped) ||
        POWER_USB_REGEX.matches(stripped)
    ) {
        return true
    }
    val amountMatch = POWER_AMOUNT_REGEX.matchEntire(tokenLower) ?: return false
    val numeric = amountMatch.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return false
    return numeric.isFinite() && numeric > 0.0
}

internal fun powerSupplyText(facts: Map<String, String>): String? {
    val raw = facts["power_supply"]?.trim()?.ifEmpty { null } ?: return null
    val lower = raw.lowercase()
    if (lower in IGNORED_DETAIL_VALUES) return null
    return when (lower) {
        in POWER_NO_TOKENS -> {
            "No power"
        }

        in POWER_YES_TOKENS -> {
            "Power hookup"
        }

        "customers" -> {
            "Power hookup (customers)"
        }

        else -> {
            var sawYes = false
            var sawNo = false
            val parts =
                raw
                    .split(';')
                    .mapNotNull { token ->
                        val trimmed = token.trim()
                        val tokenLower = trimmed.lowercase()
                        when {
                            trimmed.isEmpty() || tokenLower in IGNORED_DETAIL_VALUES -> {
                                null
                            }

                            tokenLower in POWER_NO_TOKENS -> {
                                sawNo = true
                                null
                            }

                            tokenLower in POWER_YES_TOKENS -> {
                                sawYes = true
                                null
                            }

                            isRecognizedPowerSocketOrAmount(tokenLower) -> {
                                trimmed
                                    .replace('_', ' ')
                                    .split(' ')
                                    .filter { it.isNotEmpty() }
                                    .joinToString(" ") { w ->
                                        when {
                                            w.equals("cee", ignoreCase = true) -> "CEE"
                                            w.matches(POWER_AMP_REGEX) -> w.uppercase()
                                            else -> w
                                        }
                                    }
                            }

                            else -> {
                                null
                            }
                        }
                    }.distinct()
            when {
                parts.isNotEmpty() && !sawNo -> "Power hookup (${parts.joinToString(", ")})"
                sawYes && !sawNo -> "Power hookup"
                sawNo && !sawYes && parts.isEmpty() -> "No power"
                else -> null
            }
        }
    }
}

private val POWER_AMP_REGEX = Regex("\\d+[va]", RegexOption.IGNORE_CASE)

internal fun waterPointText(
    facts: Map<String, String>,
    motorhomeSite: Boolean,
): String? {
    val wp = facts["water_point"]?.trim()?.lowercase()
    val dw = if (motorhomeSite) facts["drinking_water"]?.trim()?.lowercase() else null
    return when (wp) {
        "yes", "designated", "permissive" -> {
            if (dw == "no") "Fresh water (not drinking)" else "Fresh water"
        }

        "customers" -> {
            if (dw == "no") "Fresh water (customers, not drinking)" else "Fresh water (customers)"
        }

        "no" -> {
            if (dw == "yes") "Drinking water" else "No fresh water"
        }

        else -> {
            when (dw) {
                "yes" -> "Drinking water"
                "no" -> "Not drinking water"
                else -> null
            }
        }
    }
}

private val AMENITY_YES_TOKENS = setOf("yes", "designated", "permissive", "public", "true")

/** Whether [facts] say the place is [key]=[value] itself, such as `amenity=toilets`. */
private fun Map<String, String>.isKind(
    key: String,
    value: String,
): Boolean = this[key]?.trim()?.equals(value, ignoreCase = true) == true

/**
 * `toilets` as a place page line: `"Toilets"`, `"Toilets (customers)"` or `"No toilets"`; null when unknown,
 * and the plain `"Toilets"` is left out on a public toilet (`amenity=toilets`), where it only repeats the kind.
 */
internal fun toiletsText(facts: Map<String, String>): String? =
    when (facts["toilets"]?.trim()?.lowercase()) {
        in AMENITY_YES_TOKENS -> "Toilets".takeUnless { facts.isKind("amenity", "toilets") }
        "customers" -> "Toilets (customers)"
        "no", "false" -> "No toilets"
        else -> null
    }

/**
 * `shower` as a place page line: `"Showers"`, `"Hot showers"`, `"Cold showers"`, `"Showers (customers)"` or
 * `"No showers"`; the plain `"Showers"` is left out on a shower place (`amenity=shower`), where it only repeats the kind.
 */
internal fun showerText(facts: Map<String, String>): String? =
    when (facts["shower"]?.trim()?.lowercase()) {
        in AMENITY_YES_TOKENS -> "Showers".takeUnless { facts.isKind("amenity", "shower") }
        "hot" -> "Hot showers"
        "cold" -> "Cold showers"
        "customers" -> "Showers (customers)"
        "no", "false" -> "No showers"
        else -> null
    }

internal const val DOGS_ALLOWED = "Dogs allowed"
internal const val DOGS_ON_A_LEAD = "Dogs on a lead"

/**
 * `dog` as a place page line: `"Dogs allowed"`, `"Dogs on a lead"`, `"Dogs outside only"` or `"No dogs"`; null when
 * unknown, and the plain `"Dogs allowed"` is left out on a dog park (`leisure=dog_park`), where it only repeats the kind.
 */
internal fun dogsText(facts: Map<String, String>): String? =
    when (facts["dog"]?.trim()?.lowercase()) {
        "yes", "designated", "permissive", "unleashed", "true" -> DOGS_ALLOWED.takeUnless { facts.isKind("leisure", "dog_park") }
        "leashed" -> DOGS_ON_A_LEAD
        "outside" -> "Dogs outside only"
        "no", "false" -> "No dogs"
        else -> null
    }

internal const val NO_LAUNDRY = "No laundry"

/**
 * `washing_machine` or `laundry` on a site as a place page line: `"Washing machine"` (also seasonal, limited, a count
 * or for a fee), `"Washing machine (customers)"`, `"Laundry"` (`laundry=yes|self_service|machine`) or `"No laundry"`
 * when the one that is tagged says no; null when unknown (a hand-wash `sink` is no laundry), and left out on a
 * launderette (`shop=laundry`), where it only repeats the kind. A washing machine wins over a laundry that says no.
 */
internal fun laundryText(facts: Map<String, String>): String? {
    if (facts.isKind("shop", "laundry") || facts.isKind("shop", "dry_cleaning")) return null
    val machine =
        facts["washing_machine"]
            ?.split(';')
            ?.map { it.trim().lowercase() }
            ?.firstOrNull { it.isNotEmpty() }
    val laundry = facts["laundry"]?.trim()?.lowercase()
    val machineLine =
        when {
            machine == null -> null
            machine in AMENITY_YES_TOKENS || machine in setOf("seasonal", "limited", "fee") -> "Washing machine"
            machine.toIntOrNull()?.let { it > 0 } == true -> "Washing machine"
            machine == "customers" -> "Washing machine (customers)"
            machine == "no" || machine == "false" || machine == "0" -> NO_LAUNDRY
            else -> null
        }
    val laundryLine =
        when (laundry) {
            "yes", "self_service", "machine", "true" -> "Laundry"
            "customers" -> "Laundry (customers)"
            "no", "false" -> NO_LAUNDRY
            else -> null
        }
    return listOfNotNull(machineLine, laundryLine).firstOrNull { it != NO_LAUNDRY } ?: machineLine ?: laundryLine
}

/** `backcountry` on a site as a place page line: `"Backcountry"` when tagged positive; null otherwise. */
internal fun backcountryText(facts: Map<String, String>): String? =
    "Backcountry".takeIf { facts.osmTagValues("backcountry").any { it in AMENITY_YES_TOKENS } }

internal fun dumpStationText(facts: Map<String, String>): String? {
    val main = facts["sanitary_dump_station"]?.trim()?.lowercase()
    val grey = facts["sanitary_dump_station:grey_water"]?.trim()?.lowercase()
    val chem = facts["sanitary_dump_station:chemical_toilet"]?.trim()?.lowercase()
    val extras =
        buildList {
            if (grey in POSITIVE_DUMP_VALUES) add("grey water")
            if (chem in POSITIVE_DUMP_VALUES) add("chemical toilet")
        }
    return when (main) {
        "customers" -> {
            if (extras.isNotEmpty()) {
                "Dump station (customers, ${extras.joinToString(", ")})"
            } else {
                "Dump station (customers)"
            }
        }

        "yes", "designated", "permissive", "public" -> {
            if (extras.isNotEmpty()) "Dump station (${extras.joinToString(", ")})" else "Dump station"
        }

        "no" -> {
            if (extras.isNotEmpty()) "Dump station (${extras.joinToString(", ")})" else "No dump station"
        }

        else -> {
            when {
                extras.isNotEmpty() -> "Dump station (${extras.joinToString(", ")})"
                grey == "no" || chem == "no" -> "No dump station"
                else -> null
            }
        }
    }
}

// The size regexes spell out ASCII digits (`[0-9]`) and a plain space (` `), and [plainSizeToken] makes every space a
// plain one first: Android's regexes (ICU) read `\d` and `\s` as every script's digits and spaces, the JVM's as ASCII
// only, so the host tests would pass on values the phone reads otherwise. No-break spaces read as spaces on both;
// other scripts' digits are no size on both (`toDoubleOrNull` reads ASCII digits only).
private val IMPERIAL_FEET_INCHES_REGEX =
    Regex("""^([+-]?[0-9]+(?:[.,][0-9]+)?) *'(?: *([+-]?[0-9]+(?:[.,][0-9]+)?) *(?:"|''|in|inch|inches)?)?$""")
private val IMPERIAL_FEET_WORD_REGEX =
    Regex("""^([+-]?[0-9]+(?:[.,][0-9]+)?) *(?:ft|feet|foot)(?: *([+-]?[0-9]+(?:[.,][0-9]+)?) *(?:in|inch|inches|"|''))?$""")
private val METRIC_LENGTH_REGEX = Regex("""^([+-]?[0-9]+(?:[.,][0-9]+)?) *(?:m|metres|meters)?$""")
private val CENTIMETRE_LENGTH_REGEX = Regex("""^([+-]?[0-9]+(?:[.,][0-9]+)?) *cm$""")

/**
 * A `;` part of a size, trimmed and lower-case, with every space (also a no-break or thin one) a plain one and the
 * typographic feet and inch marks (`7’0”`, `6′2″`) the plain `'` and `"` the regexes read.
 */
private fun plainSizeToken(part: String): String =
    part
        .trim()
        .lowercase()
        .map {
            when {
                it.isWhitespace() -> ' '
                it == '’' || it == '′' -> '\''
                it == '”' || it == '″' -> '"'
                else -> it
            }
        }.joinToString("")

/**
 * Parses OSM `maxlength` into metres (`"8.5m"`, `"850 cm"`, `"65'"`, `"26'6\""`, `"26’6”"`, `"26 ft 6 in"`; a bare
 * number is metres; the largest part of a `;` list), or null when any part is unknown, unparseable or over 100 m.
 */
internal fun parseMaxLengthMeters(facts: Map<String, String>): Double? = maxLengthRangeOf(facts)?.endInclusive

/**
 * Parses OSM `maxheight` into metres as [parseMaxLengthMeters] reads `maxlength`, or null when any part
 * is unknown, over 50 m or only says there is a limit (`below_default`, `no_sign`).
 */
internal fun parseMaxHeightMeters(facts: Map<String, String>): Double? = maxHeightRangeOf(facts)?.endInclusive

private fun maxLengthRangeOf(facts: Map<String, String>) =
    parseMaxDimensionRange(facts["maxlength"], MAXLENGTH_IGNORED, MAX_LENGTH_LIMIT_METERS)

private fun maxHeightRangeOf(facts: Map<String, String>) =
    parseMaxDimensionRange(facts["maxheight"], MAXHEIGHT_IGNORED, MAX_HEIGHT_LIMIT_METERS)

/**
 * [value]'s `;` parts in metres, from the smallest to the largest, or null when any part is in [ignored], unknown,
 * under [MIN_SIZE_LIMIT_METERS] (`0`, or a typo such as `0.004` that no unit shows) or above [most] (`maxheight=210`,
 * centimetres without their unit).
 */
private fun parseMaxDimensionRange(
    value: String?,
    ignored: Set<String>,
    most: Double,
): ClosedFloatingPointRange<Double>? {
    val raw = value?.trim()?.ifEmpty { null } ?: return null
    var least: Double? = null
    var largest: Double? = null
    for (part in raw.split(';')) {
        val token = plainSizeToken(part)
        if (token.isEmpty()) continue
        if (token in ignored) return null
        val meters =
            (IMPERIAL_FEET_INCHES_REGEX.matchEntire(token) ?: IMPERIAL_FEET_WORD_REGEX.matchEntire(token))?.let { match ->
                val feet = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@let null
                val inches =
                    match.groupValues[2]
                        .ifEmpty { "0" }
                        .replace(',', '.')
                        .toDoubleOrNull() ?: return@let null
                if (feet < 0.0 || inches < 0.0) return@let null
                (feet + inches / 12.0) * METERS_PER_FOOT
            }
                ?: CENTIMETRE_LENGTH_REGEX.matchEntire(token)?.let { match ->
                    match.groupValues[1]
                        .replace(',', '.')
                        .toDoubleOrNull()
                        ?.div(100.0)
                }
                ?: METRIC_LENGTH_REGEX.matchEntire(token)?.let { match ->
                    match.groupValues[1].replace(',', '.').toDoubleOrNull()
                }
        if (meters == null || !meters.isFinite() || meters < MIN_SIZE_LIMIT_METERS || meters > most) return null
        if (least == null || meters < least) least = meters
        if (largest == null || meters > largest) largest = meters
    }
    return if (least != null && largest != null) least..largest else null
}

/** No car park barrier or pitch is under 10 cm: a smaller size is a typo, shown in no unit (0.3 ft is the least). */
private const val MIN_SIZE_LIMIT_METERS = 0.1

// No barrier, bridge or tunnel over a road is 50 m high and no vehicle limit or pitch 100 m long: a larger size is
// centimetres without their unit (`maxheight=210`) or a typo, and a guessed unit would show a size the tag never says.
private const val MAX_HEIGHT_LIMIT_METERS = 50.0
private const val MAX_LENGTH_LIMIT_METERS = 100.0

private val POSITIVE_DUMP_VALUES = setOf("yes", "designated", "permissive", "only")
internal val IGNORED_DETAIL_VALUES = setOf("none", "default", "unlimited", "unknown", "unknow", "unset", "n/a", "na", "?", "-", "*")
private val MAXLENGTH_IGNORED = IGNORED_DETAIL_VALUES

// `below_default`, `no_sign` and `no_indications` say a height limit is there but not how high.
private val MAXHEIGHT_IGNORED = IGNORED_DETAIL_VALUES + setOf("below_default", "no_sign", "no_indications")

internal fun seasonText(facts: Map<String, String>): String? {
    val raw = facts["seasonal"]?.trim()?.ifEmpty { null } ?: return null
    val lower = raw.lowercase()
    if (lower in IGNORED_DETAIL_VALUES) return null
    return when (lower) {
        "yes" -> {
            "Seasonal"
        }

        in SEASON_ALL_YEAR_VALUES -> {
            "Open all year"
        }

        "summer", "winter", "spring", "autumn" -> {
            "Open in $lower"
        }

        else -> {
            val parts =
                raw
                    .split(';')
                    .flatMap { part ->
                        val trimmed = part.trim()
                        if ('/' in trimmed &&
                            trimmed.split('/').all { seg ->
                                seg.trim().let { s ->
                                    s.isNotEmpty() &&
                                        s.all { it.isLetter() || it == '_' || it == ' ' }
                                }
                            }
                        ) {
                            trimmed.split('/')
                        } else {
                            listOf(trimmed)
                        }
                    }.mapNotNull { token ->
                        val cleaned = token.trim().replace('_', ' ')
                        val tokenLower = cleaned.lowercase()
                        cleaned.takeIf { it.isNotEmpty() && tokenLower !in IGNORED_DETAIL_VALUES }
                    }.distinct()
            if (parts.isEmpty()) null else "Season: ${parts.joinToString(", ")}"
        }
    }
}

/** Whether an OSM `seasonal` value puts a place in season on [LocalDate] at [latitude]. */
internal enum class SeasonState {
    OpenAllYear,
    InSeason,
    OutOfSeason,
    Unknown,
}

private val SEASON_MONTH_NUMBERS: Map<String, Int> =
    mapOf(
        "jan" to 1,
        "january" to 1,
        "feb" to 2,
        "february" to 2,
        "mar" to 3,
        "march" to 3,
        "apr" to 4,
        "april" to 4,
        "may" to 5,
        "jun" to 6,
        "june" to 6,
        "jul" to 7,
        "july" to 7,
        "aug" to 8,
        "august" to 8,
        "sep" to 9,
        "sept" to 9,
        "september" to 9,
        "oct" to 10,
        "october" to 10,
        "nov" to 11,
        "november" to 11,
        "dec" to 12,
        "december" to 12,
    )

private val SEASON_RANGE_REGEX = Regex("""^([a-z0-9]+)\s*(?:-|\.\.|–|to)\s*([a-z0-9]+)$""")

/** `seasonal` values that say a place is open the whole year (the place page's line and the **Open all year** filter). */
internal val SEASON_ALL_YEAR_VALUES = setOf("no", "all", "yearlong", "all_year", "all year", "year_round", "year-round", "always")

private fun parseMonthToken(raw: String): Int? {
    val token = raw.trim().lowercase().trimEnd('.')
    SEASON_MONTH_NUMBERS[token]?.let { return it }
    val num = token.toIntOrNull()
    return num?.takeIf { it in 1..12 }
}

private fun seasonMonthBounds(
    token: String,
    southernHemisphere: Boolean?,
): Pair<Int, Int>? {
    val southern = southernHemisphere ?: return null
    return when (token.trim().lowercase()) {
        "spring" -> if (southern) 9 to 11 else 3 to 5
        "summer" -> if (southern) 12 to 2 else 6 to 8
        "autumn", "fall" -> if (southern) 3 to 5 else 9 to 11
        "winter" -> if (southern) 6 to 8 else 12 to 2
        else -> null
    }
}

private fun monthInCyclicRange(
    month: Int,
    start: Int,
    end: Int,
): Boolean = if (start <= end) month in start..end else month >= start || month <= end

private fun evaluateSeasonalSegment(
    segment: String,
    date: LocalDate,
    southernHemisphere: Boolean?,
): SeasonState {
    val norm = segment.trim().lowercase().replace('_', ' ')
    if (norm.isEmpty() || norm in IGNORED_DETAIL_VALUES || norm == "yes") return SeasonState.Unknown
    if (norm in SEASON_ALL_YEAR_VALUES) return SeasonState.OpenAllYear
    val month = date.month.number
    var sawKnown = false
    for (entry in norm.split(',')) {
        val item = entry.trim()
        if (item.isEmpty()) continue
        seasonMonthBounds(item, southernHemisphere)?.let { (start, end) ->
            sawKnown = true
            if (monthInCyclicRange(month, start, end)) return SeasonState.InSeason
            continue
        }
        parseMonthToken(item)?.let { single ->
            sawKnown = true
            if (month == single) return SeasonState.InSeason
            continue
        }
        val rangeMatch = SEASON_RANGE_REGEX.matchEntire(item)
        if (rangeMatch != null) {
            val left = rangeMatch.groupValues[1]
            val right = rangeMatch.groupValues[2]
            val leftSeason = seasonMonthBounds(left, southernHemisphere)
            val rightSeason = seasonMonthBounds(right, southernHemisphere)
            if (leftSeason != null && rightSeason != null) {
                sawKnown = true
                if (monthInCyclicRange(month, leftSeason.first, rightSeason.second)) return SeasonState.InSeason
                continue
            }
            val leftMonth = parseMonthToken(left)
            val rightMonth = parseMonthToken(right)
            if (leftMonth != null && rightMonth != null) {
                sawKnown = true
                if (monthInCyclicRange(month, leftMonth, rightMonth)) return SeasonState.InSeason
                continue
            }
        }
        if (item.split(' ', '-', ',', '.').any { parseMonthToken(it) != null }) {
            val scheduleStatus =
                OpeningSchedule
                    .parse(item)
                    ?.status(LocalDateTime(date, LocalTime(12, 0)))
            when (scheduleStatus) {
                is OpeningStatus.Open -> return SeasonState.InSeason
                is OpeningStatus.Closed -> sawKnown = true
                OpeningStatus.Unknown, null -> Unit
            }
        }
    }
    return if (sawKnown) SeasonState.OutOfSeason else SeasonState.Unknown
}

private val SEASON_OFF_REGEX = Regex("""\b(?:off|closed)\b""", RegexOption.IGNORE_CASE)

/**
 * Evaluates an OSM `seasonal` value at [date] (adjusting named seasons for southern-hemisphere
 * [latitude], returning [SeasonState.Unknown] for named seasons without a finite [latitude]).
 * Unknown or ambiguous values (`"yes"`, `"none"`, empty) return [SeasonState.Unknown].
 */
internal fun seasonStateAt(
    seasonal: String?,
    date: LocalDate,
    latitude: Double? = null,
): SeasonState {
    val raw = seasonal?.trim()?.ifEmpty { null } ?: return SeasonState.Unknown
    if (SEASON_OFF_REGEX.containsMatchIn(raw)) {
        val scheduleStatus =
            OpeningSchedule
                .parse(raw)
                ?.status(LocalDateTime(date, LocalTime(12, 0)))
        return when (scheduleStatus) {
            is OpeningStatus.Open -> SeasonState.InSeason
            is OpeningStatus.Closed -> SeasonState.OutOfSeason
            OpeningStatus.Unknown, null -> SeasonState.Unknown
        }
    }
    val southern = latitude?.takeIf { it.isFinite() }?.let { it < 0.0 }
    val parts =
        raw.split(';').flatMap { part ->
            val trimmed = part.trim()
            if ('/' in trimmed &&
                trimmed.split('/').all { seg ->
                    seg.trim().let { s -> s.isNotEmpty() && s.all { it.isLetter() || it == '_' || it == ' ' } }
                }
            ) {
                trimmed.split('/')
            } else {
                listOf(trimmed)
            }
        }
    var sawOutOfSeason = false
    for (part in parts) {
        when (evaluateSeasonalSegment(part, date, southern)) {
            SeasonState.OpenAllYear -> return SeasonState.OpenAllYear
            SeasonState.InSeason -> return SeasonState.InSeason
            SeasonState.OutOfSeason -> sawOutOfSeason = true
            SeasonState.Unknown -> Unit
        }
    }
    return if (sawOutOfSeason) SeasonState.OutOfSeason else SeasonState.Unknown
}

/**
 * True when an overnight place is proven open right now by [openingHours] (and not out of season
 * by [seasonal]), or in season by [seasonal] when [openingHours] is blank, at [point]'s local
 * clock (`clock.at(point)`). A non-blank [openingHours] that cannot be parsed or evaluates to
 * [OpeningStatus.Unknown] returns false.
 */
internal fun isOvernightOpenOrInSeason(
    openingHours: String?,
    seasonal: String?,
    point: GeoPoint?,
    clock: PlaceClock,
): Boolean {
    val local = clock.at(point)
    val seasonStatus = seasonStateAt(seasonal, local.date, point?.lat)
    if (seasonStatus == SeasonState.OutOfSeason) return false
    val rawHours = openingHours?.trim()?.takeIf { it.isNotEmpty() }
    if (rawHours != null) {
        return OpeningSchedule.parse(rawHours)?.status(local) is OpeningStatus.Open
    }
    return seasonStatus == SeasonState.OpenAllYear || seasonStatus == SeasonState.InSeason
}
