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
 * `"50 Hz"`, `"16 Amp"`, `"230 volts"`), `"14.49 kr/L"`, `"1.85 CHF"`, `"5 min ago"`, `"2 days ago"`),
 * so facts joined elsewhere do not leave a number alone at a line's end while model names
 * (`"Type 2"`), dates (`"15 Nov"`, `"15 MAY"`), and clock phrases (`"2 a.m."`, `"2 A.M."`: a unit
 * followed by a dot and a letter is an abbreviation) keep their normal space.
 */
fun keepUnitSpaces(text: String): String = text.replace(numberBeforeUnit, "$1\u00A0$2")

private val numberBeforeWord = Regex("""(\d) """)
private val numberBeforeUnit =
    Regex(
        """(\d) (km|m|mi|ft|yd|min|h|days?|[kK][wW]|[kK]?[vV][aA]|[hH][zZ]|[aA][mM][pP][sS]?|[vV][oO][lL][tT][sS]?|""" +
            """[AVW]|kr|""" +
            """(?!(?:JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)\b)[A-Z]{3})\b(?!\.[A-Za-z])""",
    )
