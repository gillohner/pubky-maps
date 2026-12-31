package to.pubky.maps.config

/** ISO 3166-1 alpha-2 country entry used for vehicle registration selection in Settings → My vehicle. */
data class RegistrationCountry(
    val code: String,
    val name: String,
)

/** Returns all ISO 3166-1 alpha-2 countries supported by the platform locale database. */
expect fun allRegistrationCountries(): List<RegistrationCountry>

/** European and major countries with frequent LEZ or registration rules, shown first in the picker. */
private val PRIORITY_COUNTRY_ORDER: List<String> =
    listOf(
        "DE",
        "CH",
        "FR",
        "ES",
        "BE",
        "NL",
        "IT",
        "AT",
        "GB",
        "PL",
        "LU",
        "PT",
        "DK",
        "CZ",
        "SE",
        "NO",
        "IE",
        "US",
        "CA",
        "JP",
        "AU",
    )

private val PRIORITY_RANK: Map<String, Int> = PRIORITY_COUNTRY_ORDER.withIndex().associate { (i, c) -> c to i }

/** Normalized 2-letter uppercase ISO country code if valid, else null. */
internal fun normalizeCountryCode(raw: String?): String? {
    val trimmed = raw?.trim()?.uppercase() ?: return null
    return trimmed.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }
}

/** English display name for [code] (e.g. `"Germany"` for `"DE"`), or [code] if unknown. */
fun registrationCountryName(code: String?): String? {
    val normalized = normalizeCountryCode(code) ?: return null
    return allRegistrationCountries().firstOrNull { it.code == normalized }?.name ?: normalized
}

/** Countries ordered with [PRIORITY_COUNTRY_ORDER] first, then remaining countries alphabetically. */
fun sortedRegistrationCountries(): List<RegistrationCountry> {
    val all = allRegistrationCountries()
    return all.sortedWith(
        compareBy<RegistrationCountry>(
            { PRIORITY_RANK[it.code] ?: Int.MAX_VALUE },
            { it.name.lowercase() },
        ),
    )
}
