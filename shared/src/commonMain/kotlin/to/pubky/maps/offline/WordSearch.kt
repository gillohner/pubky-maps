package to.pubky.maps.offline

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.normalizeForMatch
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
        val counts = words.associateWith { index.countFrom(it) }
        val centre = area.centre

        // Every word looks up the places it names, the rarest first (often the name, not the
        // category every restaurant has); a word too common to look up cheaply only filters.
        // A place's district and town are not in the index, so its own word finds it and the
        // others may match where it lies: "bahnhofstrasse winterthur", and a town's name finds
        // the town and its streets, not every shop in it.
        val asked = words.sortedBy { counts.getValue(it) }.filterIndexed { i, w -> i == 0 || counts.getValue(w) <= COMMON }
        val candidates = asked.associateWith { candidates(it, centre, counts.getValue(it)) }
        val nearCentre = candidates.values.flatMap { it.all }
        // The map in view too: an upright phone's view reaches twice as far up and down as to its
        // sides, so the places nearest its centre can all lie beside it while its own lie farther.
        // A view that holds all the nearest were read from (zoomed out) has them as its nearest already.
        val view = area.viewToAsk
        val inView =
            view
                ?.let { v ->
                    asked
                        .filterNot { candidates.getValue(it).nearestIn(v, centre) }
                        .flatMap { within(it, v, centre, counts.getValue(it)) }
                }.orEmpty()
        // "cafe uster": the other words, common ones too (but not one or two letters still being
        // typed), are looked up around the town or district as well, which can be farther than
        // the nearest few hundred cafés.
        // A town is told by the words of its name alone: its names in other languages are words it is
        // found by, not words the query must have.
        val town =
            nearCentre
                .filter { it.key == "place" && Localities.names(it.value) }
                .filter { nameWordsOf(it).let { own -> own.size < words.size && words.containsAll(own) } }
                .minByOrNull { distanceMeters(it.point, centre) }
        val aroundTown = words.filter { it in asked || it.length >= MIN_COMMON_LETTERS }
        val nearTown =
            town
                ?.let { t ->
                    (aroundTown - nameWordsOf(t)).flatMap { named(it, t.point, counts.getValue(it)) }
                }.orEmpty()
        val found = (nearCentre + nearTown + inView).distinct().sortedBy { distanceMeters(it.point, centre) }
        val matching =
            found
                .filter { place ->
                    val placeWords = wordsOf(place) + localityWords(place.locality)
                    words.all { w -> placeWords.any { it.startsWith(w) } }
                }
        // A place named exactly as typed passes the cut also when farther than the others: the ranking puts it first.
        val (exact, others) = matching.partition { normalizeForMatch(it.name) == typed }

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
    ): List<OfflinePlace> {
        val inView = Box(view.south, view.north, view.west, view.east)
        return nearest(at, count, within = inView) { box ->
            if (box == null) index.fromWithin(word, view, at, CANDIDATES) else index.fromIn(word, box.geo, at, CANDIDATES)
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
            nearest(at, count) {
                if (it ==
                    null
                ) {
                    index.from(word, at, CANDIDATES)
                } else {
                    index.fromIn(word, it.geo, at, CANDIDATES)
                }
            }
        if (count <= CANDIDATES) return Candidates(starting)
        // Too many start with it for the nearest few hundred to hold every one: those with
        // the word itself ("Uster", not "Usterstrasse") are looked up too, town and
        // district labels first.
        val exact = index.count(word)
        if (exact <= boxFrom) return Candidates(starting, index.exact(word, at, CANDIDATES))
        val labels = index.labels(word, at, CANDIDATES)
        if (labels.size >= CANDIDATES) return Candidates(starting, labels)
        val others =
            nearest(at, exact) {
                if (it == null) {
                    index.exact(word, at, CANDIDATES).filter { p -> p.key != "place" }
                } else {
                    index.exactIn(word, it.geo, at, CANDIDATES)
                }
            }
        return Candidates(starting, labels + others.take(CANDIDATES.toInt() - labels.size))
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
            val reach = sqrt(starting.maxOf { squared(it.point.lat - at.lat) + squared(it.point.lon - at.lon) })
            return view.south <= at.lat - reach && view.north >= at.lat + reach && view.west <= at.lon - reach &&
                view.east >= at.lon + reach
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
        within: Box? = null,
        find: (Box?) -> List<OfflinePlace>,
    ): List<OfflinePlace> {
        if (count <= boxFrom) return find(null)
        var half = FIRST_BOX_DEGREES
        repeat(BOX_STEPS) {
            val around = Box(at.lat - half, at.lat + half, at.lon - half, at.lon + half)
            val box = within?.let(around::cutTo) ?: around
            if (index.countIn(box.geo) >= count) return find(null)
            val found = find(box)
            if (within != null && around.holds(within)) return found
            val inCircle = found.count { squared(it.point.lat - at.lat) + squared(it.point.lon - at.lon) <= half * half }
            if (inCircle >= CANDIDATES) return found
            // A box with the places of the word as dense as this circle has them holds the nearest;
            // with none in the circle, the largest step. Reading every place of a word that a whole
            // country has a hundred thousand times costs far more than a few larger boxes.
            half *= if (inCircle == 0) MAX_GROWTH else (sqrt(CANDIDATES.toDouble() / inCircle) * SPARE).coerceIn(MIN_GROWTH, MAX_GROWTH)
        }
        return find(null)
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

private fun squared(x: Double) = x * x
