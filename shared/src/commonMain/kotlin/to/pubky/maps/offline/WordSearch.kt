package to.pubky.maps.offline

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.splitViewBoxes
import to.pubky.maps.place.squaredDegreeDistance
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.hasNormalizedWordStartingWith
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.search.umlautSpellingFolded
import to.pubky.maps.search.umlautsSpelled
import to.pubky.maps.search.withUmlautSpelling
import kotlin.math.sqrt

/**
 * Places by the words they are found by, as [WordSearch] reads them: the offline areas' own index
 * ([SqlOfflinePlaceIndex]) and a downloaded region's search file
 * ([to.pubky.maps.offline.regions.RegionSearchFile]). A word is one of a place's name or of its
 * category, as [normalizeForMatch] writes it. Distances are in degrees, which is enough to pick the
 * nearest few hundred. Calls block on disk.
 */
internal interface PlaceWords {
    /** How many places have a word that starts with [word]. */
    fun countFrom(word: String): Long

    /** How many places have [word] itself. */
    fun count(word: String): Long

    /** The [limit] places nearest [at] with a word that starts with [word], read through the words. */
    fun from(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace>

    /** [from] among the places in [box], read through the places of the box. */
    fun fromIn(
        word: String,
        box: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace>

    /** [from] among the places in [view], read through the words. */
    fun fromWithin(
        word: String,
        view: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace>

    /** The [limit] places with [word] itself: town and district labels first, then nearest [at] first. */
    fun exact(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace>

    /** The [limit] places nearest [at] in [box] with [word] itself that are no town or district labels. */
    fun exactIn(
        word: String,
        box: GeoBox,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace>

    /** The [limit] town and district labels nearest [at] with [word] itself. */
    fun labels(
        word: String,
        at: GeoPoint,
        limit: Long,
    ): List<OfflinePlace>

    /** How many places lie in [box]; a count by whole grid cells is enough. */
    fun countIn(box: GeoBox): Long
}

/**
 * Offline search in [index]: the places matching a query (every word starts a word of the name, the
 * category or the locality, accents and case ignored), those in the map's view first
 * ([SearchArea.viewToAsk]), then those elsewhere, each part with a place named exactly as typed first
 * and the others nearest to the map centre first.
 */
internal class WordSearch(
    private val index: PlaceWords,
    /** A word with this many places or fewer is read through its words alone ([nearest]); tests set it to read every word so. */
    private val boxFrom: Long = BOX_FROM,
) {
    fun search(
        query: String,
        area: SearchArea,
    ): List<OfflinePlace> {
        val typed = normalizeForMatch(query)
        val words = typed.split(' ').filter { it.isNotEmpty() }.distinct()
        if (words.isEmpty()) return emptyList()
        val looked = HashMap<String, Long>()

        fun countFrom(word: String) = looked.getOrPut(word) { index.countFrom(word) }

        // "baeckerei" for Bäckerei, as a keyboard without umlauts writes it: the index folds "ä" to
        // "a", so such a word also looks up "backerei", and a place found so must have "ä" where
        // "ae" was typed ([umlautsSpelled]): "blue" looks up "blu" too, but never finds "Blumen".
        // Not for a shorter word, still being typed or French ("rue de berne" is no "Rüti").
        val spelled = words.mapNotNull { w -> umlautSpellingFolded(w)?.takeIf { countFrom(it) > 0 }?.let { w to it } }.toMap()

        // The words the index is asked for: [word] as typed, and its umlauts' spelling unless that
        // is too common to look up beside it ("coeur" is not read through every "cour").
        fun forms(word: String): List<String> {
            val folded = spelled[word] ?: return listOf(word)
            return when {
                countFrom(word) == 0L -> listOf(folded)
                countFrom(folded) <= COMMON -> listOf(word, folded)
                else -> listOf(word)
            }
        }
        // How rare a word is: as typed, or as its spelling when no place has it as typed.
        val counts = words.associateWith { w -> countFrom(forms(w).first()) }
        val centre = area.centre

        // Every word looks up the places it names, the rarest first (often the name, not the
        // category every restaurant has); a word too common to look up cheaply only filters.
        // A place's district and town are not in the index, so its own word finds it and the
        // others may match where it lies: "bahnhofstrasse winterthur", and a town's name finds
        // the town and its streets, not every shop in it.
        val asked = words.sortedBy { counts.getValue(it) }.filterIndexed { i, w -> i == 0 || counts.getValue(w) <= COMMON }
        val candidates = asked.flatMap(::forms).distinct().associateWith { candidates(it, centre, countFrom(it)) }
        val nearCentre = candidates.values.flatMap { it.all }
        // The map in view too: an upright phone's view reaches twice as far up and down as to its
        // sides, so the places nearest its centre can all lie beside it while its own lie farther.
        // A view that holds all the nearest were read from (zoomed out) has them as its nearest already.
        val view = area.viewToAsk
        val inView =
            view
                ?.let { v ->
                    candidates.keys
                        .filterNot { candidates.getValue(it).nearestIn(v, centre) }
                        .flatMap { within(it, v, centre, countFrom(it)) }
                }.orEmpty()
        // "cafe uster": the other words, common ones too (but not one or two letters still being
        // typed), are looked up around the town or district as well, which can be farther than
        // the nearest few hundred cafés.
        // A town is the label all of whose name is typed ("uster"), the nearest of them; and a city
        // or a town of which one name is typed ("biel" for Biel/Bienne, "genf" for Genève), the one
        // with the most typed words, then the nearest. Both are looked around: a hamlet named Biel
        // does not hide the city's shops.
        val labels = nearCentre.filter { it.key == "place" && Localities.names(it.value) }.distinct()
        val wholeCandidates = labels.map { it to Town.byName(it, words) }
        val whole = wholeCandidates.mapNotNull { it.second }.minByOrNull { distanceMeters(it.label.point, centre) }
        // Once a city or town matched in full, identical town names do not run twice, and a city or
        // town beside the one looked around and named only by words of the cities and towns typed in
        // full that lie beside it counts only by a whole part of its name or a word of its other names:
        // "coop bern" does not look around Muri bei Bern too, nor does "coop bern ostermundigen", while
        // "coop bern muri" does, Biel/Bienne still counts beside a city named Biel, and Landsberg am
        // Lech when the Landsberg typed in full lies far away ([NEIGHBOUR_METERS]). "coop zurich bern"
        // still looks around Muri bei Bern: nothing near it is looked around but itself.
        val wholeTown = whole?.takeIf { it.label.value in TOWNS }
        val wholeTowns =
            if (wholeTown == null) emptyList() else wholeCandidates.mapNotNull { it.second }.filter { it.label.value in TOWNS }
        val wholeTyped = wholeTowns.flatMapTo(HashSet()) { it.typed }
        val byPart =
            wholeCandidates
                .filter { (label, asWhole) -> label != whole?.label && (wholeTown == null || asWhole == null) }
                .mapNotNull { (label, _) ->
                    // Kind and words first: the distances only for a town the typed ones could hide.
                    val town = Town.byPart(label, words, wholeNamesOnly = false)
                    val hidden =
                        town != null &&
                            wholeTown != null &&
                            wholeTyped.containsAll(town.typed) &&
                            distanceMeters(label.point, wholeTown.label.point) <= NEIGHBOUR_METERS &&
                            wholeTowns
                                .filter { distanceMeters(label.point, it.label.point) <= NEIGHBOUR_METERS }
                                .flatMapTo(HashSet()) { it.typed }
                                .containsAll(town.typed)
                    if (hidden) Town.byPart(label, words, wholeNamesOnly = true) else town
                }.minWithOrNull(compareByDescending<Town> { it.typed.size }.thenBy { distanceMeters(it.label.point, centre) })
        val aroundTown = words.filter { it in asked || it.length >= MIN_COMMON_LETTERS }
        val nearTown =
            listOfNotNull(whole, byPart).flatMap { town ->
                (aroundTown - town.typed).flatMap(::forms).distinct().flatMap { named(it, town.label.point, countFrom(it)) }
            }
        val found = (nearCentre + nearTown + inView).distinct()
        // "coop genf": the places of Genève have "Genève" as their town, so there the word typed for
        // the town by another of its names stands for the town's own.
        val townName = byPart?.label?.let(::nameWordsOf).orEmpty()
        val otherName = byPart?.typed.orEmpty().filter { word -> townName.none { it.startsWith(word) } }
        // Categories and localities repeat across candidates, so normalize each distinct string once per search.
        val normalized = HashMap<String, String>()

        fun norm(text: String?): String = if (text.isNullOrEmpty()) "" else normalized.getOrPut(text) { normalizeForMatch(text) }
        val withUmlauts = HashMap<String, String>()

        fun spell(text: String?): String = if (text.isNullOrEmpty()) "" else withUmlauts.getOrPut(text) { umlautsSpelled(text).orEmpty() }

        fun matching(otherName: List<String>) =
            found
                .filter { place ->
                    val name = normalizeForMatch(place.name)
                    val category = norm(place.category)
                    val locality = norm(place.locality)
                    val other = place.otherWords.orEmpty()
                    val inTown = otherName.isNotEmpty() && locality.isNotEmpty() && locality.split(' ').containsAll(townName)
                    words.all { w ->
                        hasNormalizedWordStartingWith(name, w) ||
                            hasNormalizedWordStartingWith(category, w) ||
                            hasNormalizedWordStartingWith(other, w) ||
                            hasNormalizedWordStartingWith(locality, w) ||
                            (inTown && w in otherName) ||
                            (
                                w in spelled &&
                                    (
                                        hasNormalizedWordStartingWith(spell(place.name), w) ||
                                            hasNormalizedWordStartingWith(spell(place.category), w) ||
                                            hasNormalizedWordStartingWith(spell(place.locality), w) ||
                                            // A region's other names are kept without accents ("backerei konditorei"): there the spelling alone.
                                            hasNormalizedWordStartingWith(other, spelled.getValue(w))
                                    )
                            )
                    }
                }.sortedBy { distanceMeters(it.point, centre) }
        // Only when nothing has the words as typed: a town's other names are a bag of words ("arbor
        // felix" for Arbon), and "restaurant felix" is the restaurant named Felix, not Arbon's restaurants.
        val matching = matching(emptyList()).ifEmpty { if (otherName.isEmpty()) emptyList() else matching(otherName) }
        // A place named exactly as typed passes the cut also when farther than the others: the ranking puts it first.
        val (exact, others) = matching.partition { it.isNamed(typed) }

        fun inView(place: OfflinePlace) = view?.contains(place.point) == true
        val (inside, outside) = (exact + others).partition(::inView)
        // A street's piece in view stands for its pieces beside the view, which may be nearer the centre.
        val (shownInside, shownOutside) = (inside + outside).withoutRepeatedPieces().partition(::inView)
        // As many in view as the ranking lists there, and as many elsewhere as it lists for Everywhere.
        return shownInside.take(RESULTS) + shownOutside.take(RESULTS)
    }

    /**
     * [search]'s candidates for [word] in [view]: the [CANDIDATES] places nearest [at] in it with a
     * word of their name or category that starts with it ([count] such words in the index), read as
     * [nearest] reads them, its boxes cut to the view.
     */
    private fun within(
        word: String,
        view: GeoBox,
        at: GeoPoint,
        count: Long,
    ): List<OfflinePlace> =
        nearest(at, count, within = view) { boxes ->
            if (boxes == null) {
                index.fromWithin(word, view, at, CANDIDATES)
            } else {
                searchBoxes(boxes, at) { box -> index.fromIn(word, box, at, CANDIDATES) }
            }
        }

    /**
     * [search]'s candidates for [word]: the places nearest [at] with a word of their name or
     * category that starts with it ([count] such words in the index), and when there are more than
     * the nearest few hundred, also those with the word itself, town and district labels first.
     */
    fun named(
        word: String,
        at: GeoPoint,
        count: Long = index.countFrom(word),
    ): List<OfflinePlace> = candidates(word, at, count).all

    /** [named]'s places, those with a word that starts with [word] apart from those with the word itself. */
    private fun candidates(
        word: String,
        at: GeoPoint,
        count: Long,
    ): Candidates {
        val starting =
            nearest(at, count) { boxes ->
                if (boxes == null) {
                    index.from(word, at, CANDIDATES)
                } else {
                    searchBoxes(boxes, at) { box -> index.fromIn(word, box, at, CANDIDATES) }
                }
            }
        if (count <= CANDIDATES) return Candidates(starting)
        // Too many start with it for the nearest few hundred to hold every one: those with
        // the word itself ("Uster", not "Usterstrasse") are looked up too, town and
        // district labels first.
        val exact = index.count(word)
        if (exact == 0L) return Candidates(starting)
        if (exact <= boxFrom) return Candidates(starting, index.exact(word, at, CANDIDATES))
        val labels = index.labels(word, at, CANDIDATES)
        if (labels.size >= CANDIDATES) return Candidates(starting, labels)
        val others =
            nearest(at, exact) { boxes ->
                if (boxes == null) {
                    index.exact(word, at, CANDIDATES).filter { p -> p.key != "place" }
                } else {
                    searchBoxes(boxes, at) { box -> index.exactIn(word, box, at, CANDIDATES) }
                }
            }
        return Candidates(starting, labels + others.take(CANDIDATES.toInt() - labels.size))
    }

    /** A town or district label a query names beside what it looks for ("cafe uster"), with the [typed] words that name it. */
    private class Town(
        val label: OfflinePlace,
        val typed: Set<String>,
    ) {
        companion object {
            /**
             * [label] as the town [words] name by all the words of its name ("uster", "la chaux de
             * fonds"), or null. Never by every typed word: a query that is a town's name alone asks
             * for the town.
             */
            fun byName(
                label: OfflinePlace,
                words: List<String>,
            ): Town? {
                val name = typedNameWords(label, words) ?: return null
                return Town(label, name).takeIf { name.isNotEmpty() && name.size < words.size }
            }

            /**
             * The [words] that name each word of [label]'s name, as written or by its umlauts'
             * spelling ("zuerich" for Zürich), or null when one of its words is not typed.
             */
            private fun typedNameWords(
                label: OfflinePlace,
                words: List<String>,
            ): Set<String>? {
                val spelled = umlautsSpelled(label.name)?.split(' ')
                val name = normalizeForMatch(label.name).split(' ')
                if (spelled == null || spelled.size != name.size) return nameWordsOf(label).takeIf { words.containsAll(it) }
                val typed = HashSet<String>()
                for (i in name.indices) {
                    typed +=
                        when {
                            name[i] in words -> name[i]
                            withUmlautSpelling(spelled[i]) && spelled[i] in words -> spelled[i]
                            else -> return null
                        }
                }
                return typed
            }

            /**
             * [label] as the city or town [words] name by a whole word of its name ("biel" for
             * Biel/Bienne, "yverdon" for Yverdon-les-Bains) or of its other names ("genf" for Genève,
             * "muenster" for Moutier: [hasOtherName]), of [MIN_TOWN_LETTERS] letters or more; null
             * for other labels and when every typed word is such a word. With [wholeNamesOnly], a
             * word of its name counts only as all of one of its names: "biel" of Biel/Bienne, not
             * "bern" of Muri bei Bern.
             */
            fun byPart(
                label: OfflinePlace,
                words: List<String>,
                wholeNamesOnly: Boolean,
            ): Town? {
                if (label.value !in TOWNS) return null
                val names =
                    if (wholeNamesOnly) {
                        namesTypedWhole(label, words)
                    } else {
                        nameWordsOf(label) +
                            umlautsSpelled(label.name)?.split(' ').orEmpty()
                    }
                val other = label.otherWords.orEmpty().split(' ')
                val typed = words.filter { it.length >= MIN_TOWN_LETTERS && (it in names || other.hasOtherName(it)) }.toSet()
                return if (typed.isEmpty() || typed.size == words.size) null else Town(label, typed)
            }

            /**
             * The words of those of [label]'s names (Biel/Bienne has two) all of whose words are
             * among [words], as written or with umlauts spelled out ("zuerich").
             */
            private fun namesTypedWhole(
                label: OfflinePlace,
                words: List<String>,
            ): Set<String> =
                label.name
                    .split('/')
                    .flatMap { name ->
                        listOfNotNull(normalizeForMatch(name), umlautsSpelled(name))
                            .map { written -> written.split(' ').filter { it.isNotEmpty() } }
                            .firstOrNull { words.containsAll(it) }
                            .orEmpty()
                    }.toSet()
        }
    }

    /**
     * A word's candidates: [starting], the [CANDIDATES] places nearest the centre with a word that
     * starts with it (all of them when fewer), and [more] with the word itself.
     */
    private class Candidates(
        val starting: List<OfflinePlace>,
        val more: List<OfflinePlace> = emptyList(),
    ) {
        val all: List<OfflinePlace>
            get() = starting + more

        /**
         * Whether [starting] are also the nearest to [at] in [view]: they are all the word's places,
         * or [view] holds the circle around [at] they lie in (in degrees, as the queries measure).
         */
        fun nearestIn(
            view: GeoBox,
            at: GeoPoint,
        ): Boolean {
            if (starting.size < CANDIDATES) return true
            val reach = sqrt(starting.maxOf { squaredDegreeDistance(it.point, at) })
            val reachBoxes = splitViewBoxes(at.lon - reach, at.lat - reach, at.lon + reach, at.lat + reach)
            return reachBoxes.size == 1 && view.contains(reachBoxes[0])
        }
    }

    /**
     * The [CANDIDATES] places nearest [at] that [find] gives, nearest first, for a word with [count]
     * rows in the word index. [find] reads them within a box (half its side in degrees, as the
     * queries measure distances), or everywhere for null, through the word's index, which reads
     * all [count]. A common word's nearest places mostly lie close by, and a box around [at] reads
     * only the places in it: the box grows until its nearest [CANDIDATES] lie within its circle, so
     * that no place outside is nearer (by as much as it can at a step while a circle has none of the
     * word's places: in the mountains the next street is kilometres away). It reads everywhere instead
     * when the box would hold as many places as [count], or after [BOX_STEPS].
     * [within] cuts each box to it, and null then reads all of it: once a box holds all of it, what
     * the box holds is the answer.
     */
    private fun nearest(
        at: GeoPoint,
        count: Long,
        within: GeoBox? = null,
        find: (List<GeoBox>?) -> List<OfflinePlace>,
    ): List<OfflinePlace> {
        if (count <= boxFrom) return find(null)
        var half = FIRST_BOX_DEGREES
        repeat(BOX_STEPS) {
            val around = splitViewBoxes(at.lon - half, at.lat - half, at.lon + half, at.lat + half)
            val boxes = if (within != null) around.mapNotNull { it.intersectedWith(within) } else around
            if (boxes.sumOf(index::countIn) >= count) return find(null)
            val found = find(boxes)
            if (within != null && around.any { it.contains(within) }) return found
            val inCircle = found.count { squaredDegreeDistance(it.point, at) <= half * half }
            if (inCircle >= CANDIDATES) return found
            // A box with the places of the word as dense as this circle has them holds the nearest;
            // with none in the circle, the largest step. Reading every place of a word that a whole
            // country has a hundred thousand times costs far more than a few larger boxes.
            half *= if (inCircle == 0) MAX_GROWTH else (sqrt(CANDIDATES.toDouble() / inCircle) * SPARE).coerceIn(MIN_GROWTH, MAX_GROWTH)
        }
        return find(null)
    }

    private fun searchBoxes(
        boxes: List<GeoBox>,
        at: GeoPoint,
        query: (GeoBox) -> List<OfflinePlace>,
    ): List<OfflinePlace> =
        when (boxes.size) {
            0 -> {
                emptyList()
            }

            1 -> {
                query(boxes[0])
            }

            else -> {
                boxes
                    .flatMap(query)
                    .distinct()
                    .sortedBy { squaredDegreeDistance(it.point, at) }
                    .take(CANDIDATES.toInt())
            }
        }

    companion object {
        /** Places read for one search, nearest first, before the words are checked. */
        const val CANDIDATES = 400L

        /** Places in view, and places elsewhere, handed to the ranking, which shows the best of them. */
        const val RESULTS = 30

        /** A word in more places than this ("s" while typing "strasse") is not looked up unless it is the rarest. */
        const val COMMON = 5_000L

        /** A common word shorter than this is not looked up around a town either. */
        const val MIN_COMMON_LETTERS = 3

        /**
         * How far from a city or town named in full another one lies beside it: a town that close
         * and named after it (Muri bei Bern, 3 km from Bern) is not the place meant unless another
         * word of its name is typed ("coop bern muri"), so it is not looked around too; one farther
         * away (Landsberg am Lech, 400 km from Landsberg) still is.
         */
        const val NEIGHBOUR_METERS = 10_000.0

        /** The labels one word of several names ("biel", "genf"), and how long that word is at least. */
        val TOWNS = setOf("city", "town")
        const val MIN_TOWN_LETTERS = 4

        /**
         * Reading this many places through a word's index takes a few milliseconds; below it a box
         * that misses would cost more than it can save.
         */
        const val BOX_FROM = 5_000L

        /** Half the side of the first box [nearest] reads, in degrees (about 1 km). */
        const val FIRST_BOX_DEGREES = 0.01

        /** How much the box's side grows at a step, at least and at most. */
        const val MIN_GROWTH = 1.5
        const val MAX_GROWTH = 8.0

        /** How much larger the next box is than the density in the last circle asks. */
        const val SPARE = 1.2

        /** How many boxes [nearest] tries before it reads everywhere. */
        const val BOX_STEPS = 6
    }
}

/**
 * Whether the place is named exactly as [typed] ([normalizeForMatch]): by its name, or a city or a
 * town by words of its other names ("geneva" for Genève, [hasOtherName]), each of
 * [WordSearch.MIN_TOWN_LETTERS] letters or more: its other names also hold "an", "bei" and "de".
 */
internal fun OfflinePlace.isNamed(typed: String): Boolean {
    if (normalizeForMatch(name) == typed) return true
    // "zuerich" names Zürich: a keyboard without umlauts writes them so.
    if (withUmlautSpelling(typed) && umlautsSpelled(name) == typed) return true
    val other = otherWords?.takeIf { key == "place" && value in WordSearch.TOWNS }?.split(' ') ?: return false
    return typed.split(' ').all { it.length >= WordSearch.MIN_TOWN_LETTERS && other.hasOtherName(it) }
}

/**
 * Whether [typed] is one of these words of a town's other names: as typed, or by its umlauts'
 * spelling ("muenster" for Moutier, whose other names hold "munster"), as a region keeps them
 * without accents. A spelling of fewer than [WordSearch.MIN_TOWN_LETTERS] letters is no name.
 */
private fun List<String>.hasOtherName(typed: String): Boolean =
    typed in this ||
        umlautSpellingFolded(typed)?.let { it.length >= WordSearch.MIN_TOWN_LETTERS && it in this } == true
