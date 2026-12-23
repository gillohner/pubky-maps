package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.parsePhoton
import to.pubky.maps.search.photonReverseUrl
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Coarse administrative region of a 0.1° foraging cell from reverse geocoding its centre. */
data class ForagingRegion(
    val countryCode: String?,
    val country: String?,
    val state: String?,
)

/** State of looking up [ForagingRegion] for a tapped foraging cell. */
sealed interface CellRegionLookup {
    data object Loading : CellRegionLookup

    data class Ready(
        val region: ForagingRegion?,
    ) : CellRegionLookup

    data object Unavailable : CellRegionLookup
}

/** Whether mushroom picking in a region is allowed right now under local law. */
sealed interface ForagingRuleStatus {
    /** Allowed right now under the region's limits (closed days or night hours exist, not active now). */
    data class Open(
        val label: String,
    ) : ForagingRuleStatus

    /** Closed at this time under the region's ordinance. */
    data class Closed(
        val bannerTitle: String,
        val reason: String,
    ) : ForagingRuleStatus

    /** Country or region rule with no calendar-day or time-of-day closure encoded. */
    data object General : ForagingRuleStatus
}

/**
 * Verified local foraging rules for a country or sub-national region (such as a Swiss canton or
 * Austrian state). When [closedDaysOfMonth] or [nightClosedHours] is present, [statusAt]
 * evaluates whether picking is open or closed right now in [timeZoneId].
 */
data class ForagingRule(
    val regionLabel: String,
    val summary: String,
    val extraNote: String? = null,
    val timeZoneId: String? = null,
    val closedDaysOfMonth: IntRange? = null,
    val nightClosedHours: Pair<Int, Int>? = null,
) {
    fun statusAt(instant: Instant): ForagingRuleStatus {
        if (closedDaysOfMonth == null && nightClosedHours == null) return ForagingRuleStatus.General
        val zone = timeZoneId?.let(TimeZone::of) ?: TimeZone.currentSystemDefault()
        val local = instant.toLocalDateTime(zone)
        if (closedDaysOfMonth != null && local.day in closedDaysOfMonth) {
            return ForagingRuleStatus.Closed(
                bannerTitle = "Picking closed today",
                reason = "Closed ${ordinalDay(closedDaysOfMonth.first)}–${ordinalDay(closedDaysOfMonth.last)} of each month",
            )
        }
        if (nightClosedHours != null) {
            val (fromHour, toHour) = nightClosedHours
            val closed =
                if (fromHour > toHour) {
                    local.hour >= fromHour || local.hour < toHour
                } else {
                    local.hour in fromHour until toHour
                }
            if (closed) {
                return ForagingRuleStatus.Closed(
                    bannerTitle = "Picking closed at night",
                    reason = "Closed ${padTwo(fromHour)}:00–${padTwo(toHour)}:00",
                )
            }
        }
        return ForagingRuleStatus.Open(if (closedDaysOfMonth != null) "Open today" else "Open now")
    }
}

private fun ordinalDay(day: Int): String =
    when {
        day % 100 in 11..13 -> "${day}th"
        day % 10 == 1 -> "${day}st"
        day % 10 == 2 -> "${day}nd"
        day % 10 == 3 -> "${day}rd"
        else -> "${day}th"
    }

private fun padTwo(value: Int): String = value.toString().padStart(2, '0')

/** Looks up the administrative country and state/canton of a [ForagingCell]'s 0.1° centre. */
fun interface ForagingRegionSource {
    suspend fun regionOf(
        servers: List<String>,
        cell: ForagingCell,
    ): SourceAnswer<ForagingRegion?>
}

/** Photon `/reverse` over HTTP for the tapped foraging cell's 0.1° centre. */
class HttpForagingRegionSource(
    private val client: HttpClient,
    clock: Clock = Clock.System,
) : ForagingRegionSource {
    private val fallback = ServerFallback(clock)

    override suspend fun regionOf(
        servers: List<String>,
        cell: ForagingCell,
    ): SourceAnswer<ForagingRegion?> {
        if (servers.isEmpty()) return SourceAnswer.Unreachable
        return fallback.first(servers) { server ->
            val url = photonReverseUrl(server, GeoPoint(cell.centerLat, cell.centerLon), language = "en")
            val response =
                client.get(url) {
                    timeout { requestTimeoutMillis = REQUEST_TIMEOUT_MS }
                }
            if (!response.status.isSuccess()) {
                val retryAfter =
                    response.headers[HttpHeaders.RetryAfter]
                        ?.trim()
                        ?.toLongOrNull()
                        ?.seconds
                throw SearchHttpException(response.status.value, retryAfter)
            }
            val text = response.bodyAsText()
            withContext(Dispatchers.Default) { parsePhotonRegion(text) }
        }
    }

    private companion object {
        const val REQUEST_TIMEOUT_MS = 8_000L
    }
}

internal fun parsePhotonRegion(json: String): ForagingRegion? {
    val places = parsePhoton(json)
    val countryCode = places.firstNotNullOfOrNull { it.countryCode }
    val country =
        places.firstNotNullOfOrNull { place ->
            place.country?.trim()?.ifEmpty { null }
                ?: place.name
                    ?.takeIf { place.type == "country" }
                    ?.trim()
                    ?.ifEmpty { null }
        }
    val state =
        places.firstNotNullOfOrNull { place ->
            place.state?.trim()?.ifEmpty { null }
                ?: place.name
                    ?.takeIf { place.type == "state" }
                    ?.trim()
                    ?.ifEmpty { null }
        }
    if (countryCode == null && country == null && state == null) return null
    return ForagingRegion(countryCode = countryCode, country = country, state = state)
}

private const val CH_ZONE = "Europe/Zurich"
private const val AT_ZONE = "Europe/Vienna"
private const val CH_VAPKO_NOTE = "Have wild mushrooms checked at an official VAPKO mushroom control point before eating."

/** Returns verified foraging rules for [region], or null when the app holds no rule for it. */
fun foragingRuleFor(region: ForagingRegion): ForagingRule? {
    val code = normalizedCountryCode(region) ?: return null
    return when (code) {
        "CH" -> {
            swissRule(region.state)
        }

        "DE" -> {
            ForagingRule(
                regionLabel = "Germany",
                summary =
                    "Small amounts for personal use only (BNatSchG § 39(3)), where forest entry is allowed; " +
                        "protected species and nature reserves are excluded.",
            )
        }

        "AT" -> {
            austrianRule(region.state)
        }

        "FR" -> {
            ForagingRule(
                regionLabel = "France",
                summary =
                    "State forests (ONF): personal consumption only (~5 L/person/day guideline) in daylight; " +
                        "private forests require the owner's permission. Check municipal decrees.",
            )
        }

        "IT" -> {
            ForagingRule(
                regionLabel = "Italy",
                summary =
                    "Regional daily limits apply (often 1–3 kg/person/day) and most regions require a paid permit " +
                        "(tesserino). No rakes or hooks; carry finds in open baskets.",
            )
        }

        "GB" -> {
            ForagingRule(
                regionLabel = "United Kingdom",
                summary =
                    "Non-commercial personal picking is generally permitted (Theft Act 1968 s. 4(3)), " +
                        "unless local byelaws prohibit it (such as Epping Forest) or in protected sites.",
            )
        }

        else -> {
            null
        }
    }
}

private fun normalizedCountryCode(region: ForagingRegion): String? {
    region.countryCode
        ?.trim()
        ?.uppercase()
        ?.takeIf { it.length == 2 }
        ?.let { return it }
    return when (normalizeKey(region.country ?: return null)) {
        "switzerland", "schweiz", "suisse", "svizzera", "svizra" -> "CH"
        "germany", "deutschland" -> "DE"
        "austria", "osterreich" -> "AT"
        "france" -> "FR"
        "italy", "italia" -> "IT"
        "united kingdom", "great britain" -> "GB"
        else -> null
    }
}

private fun austrianRule(state: String?): ForagingRule {
    val norm = state?.let(::normalizeKey)
    return if (norm == "tyrol" || norm == "tirol") {
        ForagingRule(
            regionLabel = "Tyrol, Austria",
            summary =
                "Up to 2 kg/person/day for personal use (07:00–19:00 only, no rakes or hooks), " +
                    "unless the landowner posts a ban or fee.",
            timeZoneId = AT_ZONE,
            nightClosedHours = 19 to 7,
        )
    } else {
        ForagingRule(
            regionLabel = "Austria",
            summary =
                "Up to 2 kg/person/day for personal use (Forstgesetz) unless the landowner posts a ban or fee; " +
                    "commercial or organised picking requires a permit.",
        )
    }
}

private fun swissRule(state: String?): ForagingRule {
    val canton = state?.let(::swissCantonCode)
    return when (canton) {
        "ZH" -> {
            ForagingRule(
                regionLabel = "Canton Zürich, Switzerland",
                summary = "Closed 1st–10th of each month · Max 1 kg/person/day · No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
                timeZoneId = CH_ZONE,
                closedDaysOfMonth = 1..10,
            )
        }

        "GR" -> {
            ForagingRule(
                regionLabel = "Canton Graubünden, Switzerland",
                summary =
                    "Closed 1st–10th of each month · Max 2 kg/person/day · No groups over 3 (except families), " +
                        "no rakes or hooks · No picking in nature or mushroom reserves.",
                extraNote = CH_VAPKO_NOTE,
                timeZoneId = CH_ZONE,
                closedDaysOfMonth = 1..10,
            )
        }

        "GL" -> {
            ForagingRule(
                regionLabel = "Canton Glarus, Switzerland",
                summary =
                    "Closed 1st–10th of each month · Max 2 kg/person/day · No organised picking (except guided " +
                        "education) · No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
                timeZoneId = CH_ZONE,
                closedDaysOfMonth = 1..10,
            )
        }

        "LU" -> {
            ForagingRule(
                regionLabel = "Canton Luzern, Switzerland",
                summary =
                    "Closed 1st–7th of each month · Max 2 kg/person/day (max 0.5 kg morels or chanterelles) · " +
                        "No organised picking or picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
                timeZoneId = CH_ZONE,
                closedDaysOfMonth = 1..7,
            )
        }

        "OW" -> {
            ForagingRule(
                regionLabel = "Canton Obwalden, Switzerland",
                summary =
                    "Closed 1st–7th of each month · Daylight only · Max 2 kg/person/day (max 0.5 kg morels) · " +
                        "No organised picking or picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
                timeZoneId = CH_ZONE,
                closedDaysOfMonth = 1..7,
            )
        }

        "SO" -> {
            ForagingRule(
                regionLabel = "Canton Solothurn, Switzerland",
                summary =
                    "Closed 1st–7th of each month · Max 2 kg/person/day · No rakes, hooks or organised picking · " +
                        "No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
                timeZoneId = CH_ZONE,
                closedDaysOfMonth = 1..7,
            )
        }

        "FR" -> {
            ForagingRule(
                regionLabel = "Canton Fribourg, Switzerland",
                summary = "No picking at night (20:00–07:00) · Max 2 kg/person/day · No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
                timeZoneId = CH_ZONE,
                nightClosedHours = 20 to 7,
            )
        }

        "TI" -> {
            ForagingRule(
                regionLabel = "Canton Ticino, Switzerland",
                summary =
                    "No picking at night (20:00–07:00) · Check municipal closed days and daily limits · " +
                        "No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
                timeZoneId = CH_ZONE,
                nightClosedHours = 20 to 7,
            )
        }

        "TG" -> {
            ForagingRule(
                regionLabel = "Canton Thurgau, Switzerland",
                summary = "No cantonal closed days · Max 1 kg/person/day · No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
            )
        }

        "AG" -> {
            ForagingRule(
                regionLabel = "Canton Aargau, Switzerland",
                summary =
                    "No cantonal closed days · Customary personal amounts only · Organised picking prohibited · " +
                        "No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
            )
        }

        "SH" -> {
            ForagingRule(
                regionLabel = "Canton Schaffhausen, Switzerland",
                summary =
                    "No canton-wide closed days, but several municipalities (such as Buchberg and Rüdlingen) close " +
                        "1st–10th of each month with a 1 kg/day limit · No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
            )
        }

        "UR" -> {
            ForagingRule(
                regionLabel = "Canton Uri, Switzerland",
                summary =
                    "No morels before 1 April; daily and species limits apply · No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
            )
        }

        "BE", "AI", "AR", "GE", "JU", "BS", "BL" -> {
            val cantonName = SWISS_CANTON_NAMES[canton] ?: canton
            ForagingRule(
                regionLabel = "Canton $cantonName, Switzerland",
                summary =
                    "No cantonal closed days · Max 2 kg/person/day · Check municipal rules · " +
                        "No picking in nature reserves.",
                extraNote = CH_VAPKO_NOTE,
            )
        }

        else -> {
            val label = canton?.let { SWISS_CANTON_NAMES[it] }?.let { "Canton $it, Switzerland" } ?: "Switzerland"
            ForagingRule(
                regionLabel = label,
                summary =
                    "Customary personal amounts allowed outside nature and plant reserves (Swiss Civil Code Art. 699); " +
                        "check municipal closed days and daily limits.",
                extraNote = CH_VAPKO_NOTE,
            )
        }
    }
}

private val SWISS_CANTON_NAMES =
    mapOf(
        "AG" to "Aargau",
        "AI" to "Appenzell Innerrhoden",
        "AR" to "Appenzell Ausserrhoden",
        "BE" to "Bern",
        "BL" to "Basel-Landschaft",
        "BS" to "Basel-Stadt",
        "FR" to "Fribourg",
        "GE" to "Geneva",
        "GL" to "Glarus",
        "GR" to "Graubünden",
        "JU" to "Jura",
        "LU" to "Luzern",
        "NE" to "Neuchâtel",
        "NW" to "Nidwalden",
        "OW" to "Obwalden",
        "SG" to "St. Gallen",
        "SH" to "Schaffhausen",
        "SO" to "Solothurn",
        "SZ" to "Schwyz",
        "TG" to "Thurgau",
        "TI" to "Ticino",
        "UR" to "Uri",
        "VD" to "Vaud",
        "VS" to "Valais",
        "ZG" to "Zug",
        "ZH" to "Zürich",
    )

internal fun swissCantonCode(state: String): String? {
    val norm =
        normalizeKey(state)
            .removePrefix("canton of the ")
            .removePrefix("canton of ")
            .removePrefix("canton de ")
            .removePrefix("canton du ")
            .removePrefix("canton d'")
            .removePrefix("cantone ")
            .removePrefix("kanton ")
            .trim()
    return when (norm) {
        "zurich" -> "ZH"
        "graubunden", "grisons", "grigioni", "grischun" -> "GR"
        "glarus", "glaris", "glarona" -> "GL"
        "luzern", "lucerne", "lucerna" -> "LU"
        "obwalden", "obwald", "obvaldo" -> "OW"
        "nidwalden", "nidwald", "nidvaldo" -> "NW"
        "solothurn", "soleure", "soletta" -> "SO"
        "fribourg", "freiburg", "friburgo" -> "FR"
        "ticino", "tessin" -> "TI"
        "thurgau", "thurgovie", "turgovia" -> "TG"
        "aargau", "argovie", "argovia" -> "AG"
        "schaffhausen", "schaffhouse", "sciaffusa" -> "SH"
        "uri" -> "UR"
        "bern", "berne", "berna" -> "BE"
        "appenzell innerrhoden", "appenzell inner-rhodes", "appenzell rhodes-interieures" -> "AI"
        "appenzell ausserrhoden", "appenzell outer-rhodes", "appenzell rhodes-exterieures" -> "AR"
        "geneva", "geneve", "genf", "ginevra" -> "GE"
        "jura", "giura" -> "JU"
        "basel-stadt", "basel-city", "bale-ville", "basilea citta" -> "BS"
        "basel-landschaft", "basel-country", "bale-campagne", "basilea campagna" -> "BL"
        "schwyz", "schwytz", "svitto" -> "SZ"
        "zug", "zoug", "zugo" -> "ZG"
        "valais", "wallis", "vallese" -> "VS"
        "st. gallen", "st gallen", "saint-gall", "sankt gallen", "san gallo" -> "SG"
        "vaud", "waadt" -> "VD"
        "neuchatel", "neuenburg" -> "NE"
        else -> null
    }
}

private fun normalizeKey(raw: String): String =
    buildString(raw.length) {
        for (ch in raw.trim().lowercase()) {
            when (ch) {
                'ä', 'à', 'á', 'â' -> append('a')
                'é', 'è', 'ê', 'ë' -> append('e')
                'í', 'ì', 'î', 'ï' -> append('i')
                'ö', 'ò', 'ó', 'ô' -> append('o')
                'ü', 'ù', 'ú', 'û' -> append('u')
                'ç' -> append('c')
                else -> append(ch)
            }
        }
    }
