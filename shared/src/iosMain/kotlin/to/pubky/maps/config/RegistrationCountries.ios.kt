package to.pubky.maps.config

import platform.Foundation.ISOCountryCodes
import platform.Foundation.NSLocale
import platform.Foundation.NSLocaleCountryCode

private val cachedCountries: List<RegistrationCountry> by lazy {
    val english = NSLocale("en")
    NSLocale.ISOCountryCodes
        .mapNotNull { rawCode ->
            val code = normalizeCountryCode(rawCode as? String) ?: return@mapNotNull null
            val name = english.displayNameForKey(NSLocaleCountryCode, code)?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            RegistrationCountry(code = code, name = name)
        }.sortedBy { it.name.lowercase() }
}

actual fun allRegistrationCountries(): List<RegistrationCountry> = cachedCountries
