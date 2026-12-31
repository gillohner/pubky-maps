package to.pubky.maps.config

import java.util.Locale

private val cachedCountries: List<RegistrationCountry> by lazy {
    Locale
        .getISOCountries()
        .mapNotNull { rawCode ->
            val code = normalizeCountryCode(rawCode) ?: return@mapNotNull null
            val name =
                Locale
                    .Builder()
                    .setRegion(code)
                    .build()
                    .getDisplayCountry(Locale.ENGLISH)
                    .trim()
            if (name.isEmpty()) return@mapNotNull null
            RegistrationCountry(code = code, name = name)
        }.sortedBy { it.name.lowercase() }
}

actual fun allRegistrationCountries(): List<RegistrationCountry> = cachedCountries
