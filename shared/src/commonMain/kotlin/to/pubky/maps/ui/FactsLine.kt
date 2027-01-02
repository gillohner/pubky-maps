package to.pubky.maps.ui

/**
 * The dot between the facts of one line ("Car · 1.4 km · 5 min"). The space before the dot does not
 * break, so a line that wraps ends with the dot after the fact it follows: at 200 % font on a narrow
 * screen a plain " · " let the next line start with it ("0 places / · not sent yet"), where it reads
 * as a list mark before a new item instead of a link between two facts.
 */
const val FACT_SEPARATOR = "\u00A0· "

/** The [parts] that are there, as one line of facts joined with [FACT_SEPARATOR]; "" when none is. */
fun factsLine(vararg parts: String?): String = parts.filterNotNull().joinToString(FACT_SEPARATOR)

/**
 * [text] with each plain " · " written as [FACT_SEPARATOR]: for facts joined elsewhere before they
 * reach a row, such as a place's stored summary ("Café · Napfgasse 4, 8001 Zürich").
 */
fun keepFactSeparators(text: String): String = text.replace(" · ", FACT_SEPARATOR)

/**
 * [fact] with its spaces as no-break spaces, so a short fact such as a distance ("350 m") never
 * leaves its unit alone on the next line once the dot before it holds on to the word in front.
 */
fun unbrokenFact(fact: String): String = fact.replace(' ', '\u00A0')

/**
 * [fact] with each number held to the word after it by a no-break space, so a count or a time in a
 * line of facts breaks only between its words: "2 stops in view" never leaves "2" over "stops",
 * and "1 h 5 min" breaks only between "1 h" and "5 min".
 */
fun numberedFact(fact: String): String = fact.replace(numberBeforeWord, "$1\u00A0")

/**
 * [text] with a no-break space between a number and its unit (`"8.5 m"`, `"180 kW"`, `"16 A"`,
 * `"230 V"`, `"500 W"`, power words in any case as OSM values write them (`"3600 VA"`, `"3.7 kva"`,
 * `"50 Hz"`, `"16 Amp"`, `"230 volts"`, `"230 VAC"`, `"22 kWh"`), `"14.49 kr/L"`, `"1.85 CHF"`, `"5 min ago"`, `"2 days ago"`),
 * so facts joined elsewhere do not leave a number alone at a line's end while model names
 * (`"Type 2"`, `"Type 2 CCS"`, `"2 LPG"`), dates (`"15 Nov"`, `"15 MAY"`, `"3 OKT"`),
 * and clock phrases (`"2 a.m."`, `"2 A.M."`: a unit followed by a dot and a letter is an
 * abbreviation) keep their normal space. Three capitals count as a unit only when they are one of
 * [currencyCodes].
 */
fun keepUnitSpaces(text: String): String =
    text.replace(numberBeforeUnit) { match ->
        val capitals = match.groupValues[3]
        if (capitals.isEmpty() || capitals in currencyCodes) "${match.groupValues[1]}\u00A0${match.groupValues[2]}" else match.value
    }

private val numberBeforeWord = Regex("""(\d) """)
private val numberBeforeUnit =
    Regex(
        """(\d) (km|m|mi|ft|yd|min|h|days?|[kK][wW]|[kK]?[vV][aA]|[hH][zZ]|[aA][mM][pP][sS]?|[vV][oO][lL][tT][sS]?|""" +
            """[kK][wW][hH]|[vV][aA][cC]|[vV][dD][cC]|[AVW]|kr|""" +
            """([A-Z]{3}))\b(?!\.[A-Za-z])""",
    )

/**
 * The currency codes of ISO 4217, as fuel prices and OSM `fee`/`charge` values write them
 * ("1.85 CHF", "5 EUR/h"), plus the codes replaced since 2023 that OSM values still carry (ANG, BGN,
 * HRK, SLL, ZWL). No short month name in English, German, French, Italian, Spanish, Portuguese or
 * Dutch and no plug or fuel name ("CCS", "LPG", "CNG") is one; the fund and metal codes (CHE, XAU, …)
 * are left out, as no price is written in them.
 */
private val currencyCodes: Set<String> =
    (
        "AED AFN ALL AMD ANG AOA ARS AUD AWG AZN BAM BBD BDT BGN BHD BIF BMD BND BOB BRL BSD BTN BWP BYN BZD " +
            "CAD CDF CHF CLP CNY COP CRC CUP CVE CZK DJF DKK DOP DZD EGP ERN ETB EUR FJD FKP GBP GEL GHS GIP GMD " +
            "GNF GTQ GYD HKD HNL HRK HTG HUF IDR ILS INR IQD IRR ISK JMD JOD JPY KES KGS KHR KMF KPW KRW KWD KYD " +
            "KZT LAK LBP LKR LRD LSL LYD MAD MDL MGA MKD MMK MNT MOP MRU MUR MVR MWK MXN MYR MZN NAD NGN NIO NOK " +
            "NPR NZD OMR PAB PEN PGK PHP PKR PLN PYG QAR RON RSD RUB RWF SAR SBD SCR SDG SEK SGD SHP SLE SLL SOS " +
            "SRD SSP STN SVC SYP SZL THB TJS TMT TND TOP TRY TTD TWD TZS UAH UGX USD UYU UZS VED VES VND VUV WST " +
            "XAF XCD XCG XOF XPF YER ZAR ZMW ZWG ZWL"
    ).split(' ').toSet()
