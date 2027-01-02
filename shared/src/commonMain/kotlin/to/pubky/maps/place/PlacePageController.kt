package to.pubky.maps.place

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.OsmId
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.osm.LocalCreatedOsmPlace
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.OvernightSpotExtras
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.write.overnightSiteKind
import kotlin.time.Clock

/** The OSM details a card brings; null when there is no card or it has none. */
private fun PlaceCardInfo?.osmDetails(): OsmDetails? = this?.facts?.let(OsmDetails::from)

private fun PlaceCardInfo?.types(): List<String> = this?.typePath.orEmpty().ifEmpty { listOfNotNull(this?.type) }

private val TRANSIT_VEHICLE_KEYS: Set<String> = StopVehicle.entries.mapTo(HashSet()) { it.osmKey }

private fun transitVehicleFacts(facts: Map<String, String>?): Map<String, String> =
    facts?.filterKeys { it in TRANSIT_VEHICLE_KEYS }.orEmpty()

private fun needsKeptTransitFacts(
    place: PlaceRef,
    card: PlaceCardInfo?,
): Boolean = card != null && isTransitStop(card.category, card.types(), place.category) && stopVehiclesFromFacts(card.facts).isEmpty()

/** A part of the place page that loads on its own. */
enum class PlacePart { Card, Social, Posts }

/**
 * The place page of [place]: what each source said so far. A part is in [loading] until its source
 * answered, in [failed] when no server of its list did; a failed part shows what the cache had.
 */
data class PlacePageState(
    val place: PlaceRef,
    val card: PlaceCardInfo? = null,
    val social: PlaceSocial? = null,
    /** Taggers and post authors by pubky id. */
    val people: Map<String, PlacePerson> = emptyMap(),
    /** Replies and embed posts about the place, newest first. */
    val posts: List<PlacePost> = emptyList(),
    /** More posts can be loaded. */
    val morePosts: Boolean = false,
    val loadingMorePosts: Boolean = false,
    val photos: List<PlacePhoto> = emptyList(),
    val loading: Set<PlacePart> = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
    val failed: Set<PlacePart> = emptySet(),
    /** When the cached card and posts shown were fetched (epoch ms); null when nothing came from the cache. */
    val savedAt: Long? = null,
    /**
     * When the tags shown were fetched (epoch ms), when they came from the cache or the offline areas;
     * null when Nexus gave them now or none are shown.
     */
    val socialAt: Long? = null,
    /** The signed-in user's pubky id when the page was opened; null when signed out. */
    val viewer: String? = null,
    /**
     * The district and town the offline areas give the place ("Hottingen, Zürich"), when it was
     * opened without an address or a locality; null when no area covers it.
     */
    val locality: String? = null,
    /** The offline areas are asked for [locality]: the page has no address yet and may get one. */
    val localityLoading: Boolean = false,
    /**
     * The OSM details kept for the offline areas, for a page whose card has none (no card could be
     * loaded, Pinakes has none, or it brings no OSM details); null when no area keeps any for the place.
     */
    val keptDetails: KeptDetails? = null,
    /**
     * Kept offline transit vehicle tags (`tram`, `bus`, `trolleybus`, `subway`, `train`, `ferry`)
     * preserved when a Pinakes card carries partial OSM details without vehicle tags.
     */
    internal val keptTransitFacts: Map<String, String> = emptyMap(),
    /**
     * Wikipedia introduction in the phone's language (else English), fetched on open or loaded from
     * the place cache; null when absent or not yet loaded.
     */
    val wikipedia: WikipediaSummary? = null,
    /** When [wikipedia] was fetched (epoch ms), when it came from the cache; null when fetched now or absent. */
    val wikipediaAt: Long? = null,
    /**
     * Wikivoyage travel guide introduction in the phone's language (else English), fetched on open
     * or loaded from the place cache; null when absent or not yet loaded.
     */
    val wikivoyage: WikipediaSummary? = null,
    /** When [wikivoyage] was fetched (epoch ms), when it came from the cache; null when fetched now or absent. */
    val wikivoyageAt: Long? = null,
    /** Open reviews from Mangrove (`mangrove.reviews`), fetched on open or loaded from the place cache; empty when absent. */
    val mangroveReviews: List<MangroveReview> = emptyList(),
    /** When [mangroveReviews] were fetched (epoch ms), when they came from the cache; null when fetched now or empty. */
    val mangroveAt: Long? = null,
    /** Preview card resolved from the place's own website when Details came into view; null when absent or not yet loaded. */
    val websitePreview: WebsitePreview? = null,
    /** The website URL whose preview request has been started or finished for this page; null when none yet. */
    val websitePreviewAskedFor: String? = null,
    /**
     * Nexus could not be reached, so tags and posts shown here include those read directly from
     * the homeservers of people the signed-in user follows.
     */
    val followedFallback: Boolean = false,
    /** Optimistic OpenStreetMap edit applied or queued on this phone, shown until the map catches up. */
    val localOsmEdit: LocalOsmEdit? = null,
    /** Optimistic newly created OpenStreetMap place at this pin, shown until the map catches up. */
    val localCreatedOsmPlace: LocalCreatedOsmPlace? = null,
    /** Live or cached official fuel prices matched to this fuel station (FR, ES, IT, AT, PT, SI, HR). */
    val fuelPrices: FuelStationPrices? = null,
    /** Live EV charger availability matched from a national feed (e.g. NDW Netherlands). */
    val chargerStatus: LiveChargerStatus? = null,
) {
    /** Some part could not be loaded: the page shows saved data, or less. */
    val offline: Boolean get() = failed.isNotEmpty()

    /**
     * No card is shown yet and its source has not answered: grey lines stand for it. A card from the
     * cache counts as shown while the fresh one loads, so the page lays out as it will stay.
     */
    val cardLoading: Boolean get() = card == null && PlacePart.Card in loading

    /** The date of the oldest saved or kept part shown (epoch ms), for the offline note; null when none is. */
    val shownAt: Long?
        get() =
            listOfNotNull(
                savedAt,
                socialAt,
                keptDetails?.takeIf { cardOsm == null && it.facts.let(OsmDetails::from) != null }?.fetchedAt,
                wikipedia?.let { wikipediaAt },
                wikivoyage?.let { wikivoyageAt },
                mangroveReviews.takeIf { it.isNotEmpty() }?.let { mangroveAt },
            ).minOrNull()

    /** Whether a website preview request has already been started for [url]. */
    fun isWebsitePreviewAsked(url: String?): Boolean = url != null && sameWebLink(websitePreviewAskedFor, url)

    /** Nexus answered and nobody tagged or wrote about the place. */
    val nothingOnPubky: Boolean
        get() =
            PlacePart.Social !in loading && PlacePart.Posts !in loading &&
                social != null && social.tags.isEmpty() && posts.isEmpty() && photos.isEmpty()

    private val nonCardOsmFacts: Map<String, String>?
        get() {
            val kept = keptDetails?.facts.orEmpty()
            val fromSearch = place.facts
            val created = localCreatedOsmPlace?.tags.orEmpty()
            if (kept.isEmpty() && fromSearch.isEmpty() && created.isEmpty()) return null
            return kept + fromSearch + created
        }

    private val baseOsmFacts: Map<String, String>?
        get() = if (cardOsm != null) card?.facts else nonCardOsmFacts

    /**
     * All OSM tags needed to resolve car-park overnight rules and posted restrictions, including
     * Pinakes [card] tags even when [card] carries no full [OsmDetails] block, with any optimistic
     * [localOsmEdit] applied on top.
     */
    internal fun parkingRuleFacts(): Map<String, String>? {
        if (cardOsm != null) return osmFacts
        val merged =
            keptDetails?.facts.orEmpty() +
                place.facts +
                card?.facts.orEmpty() +
                localCreatedOsmPlace?.tags.orEmpty()
        val local = localOsmEdit
        return when {
            local != null -> local.patch.applyTo(merged)
            merged.isNotEmpty() -> merged
            else -> null
        }
    }

    /**
     * The OSM tags active for this page: the card's facts when the card carries OSM details, else
     * kept offline area tags merged with search-carried tags ([PlaceRef.facts] winning per tag) and
     * any optimistic [localCreatedOsmPlace] tags, with any optimistic [localOsmEdit] applied on top.
     */
    internal val osmFacts: Map<String, String>?
        get() {
            val base = baseOsmFacts
            val local = localOsmEdit
            return when {
                local != null -> local.patch.applyTo(base.orEmpty())
                base != null -> base
                else -> null
            }
        }

    /**
     * The OSM details of the card, else those merged from offline kept details, search-carried
     * tags, and any newly created local place, with any optimistic [localOsmEdit] applied on top;
     * null when none has any. A card with details wins as a whole before any local edit, so the
     * page never mixes a card's fields with older kept tags.
     */
    val osm: OsmDetails?
        get() = osmFacts?.let(OsmDetails::from)

    /**
     * True when the active OSM source queried EV charger `socket:*` tags (a Pinakes card with OSM
     * details, Overpass category search, or an offline area saved after plug columns were added), or
     * the place's facts hold one ([PlaceRef.plugsAsked]).
     */
    internal val askedPlugs: Boolean
        get() =
            if (cardOsm != null) {
                true
            } else {
                keptDetails?.askedPlugs == true || place.plugsAsked
            }

    private val cardOsm: OsmDetails? get() = card.osmDetails()

    /** Tags, the user's own first, then by count; each tag's taggers friends first. */
    val tags: List<PlaceTag>
        get() =
            social
                ?.tags
                .orEmpty()
                .sortedWith(compareByDescending<PlaceTag> { it.mine }.thenByDescending { it.count })
                .map { tag -> tag.copy(taggers = tag.taggers.sortedByDescending { people[it]?.followed == true }) }
}

/**
 * Loads place pages: one at a time, the newest [open] replacing any page still loading. Each part
 * loads on its own and never waits for a part that does not need it: the card from Pinakes, then
 * tags and posts from Nexus for every link of the card. A place whose links
 * Pinakes does not know yet gets the card Pinakes makes of its OpenStreetMap element when asked to
 * read it ([PlaceData.resolve]), under the card's grey lines meanwhile. What was shown is
 * saved in [cache] and shown first the next time, so a place reopens offline. When Nexus does not
 * answer, the tags kept for the offline areas ([kept]) are shown if they are newer than the cache's,
 * so a place of a downloaded area shows its tags offline also when its page was never opened. A
 * place opened with a point but no address gets its district and town from the offline areas
 * ([localities]), so its page says where it is with no connection too, and a page whose card has no
 * OSM details the opening hours, phone, ... the offline areas keep for its element ([details]).
 */
class PlacePageController(
    private val data: PlaceData,
    private val cache: PlaceCache?,
    private val scope: CoroutineScope,
    private val kept: KeptPlaceSocial? = null,
    /** The signed-in user's pubky id, for their own tags and lists and friends first; null when signed out. */
    private val viewer: () -> String? = { null },
    private val clock: Clock = Clock.System,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val localities: OfflineLocality? = null,
    private val details: KeptPlaceDetails? = null,
    private val wikipedia: WikipediaSource? = null,
    private val wikivoyage: WikipediaSource? = null,
    private val mangrove: MangroveSource? = null,
    /** The phone's ISO 639-1 language code, for choosing the Wikipedia and Wikivoyage language. */
    private val language: () -> String = { "en" },
    /**
     * Direct reader for the homeservers of people the signed-in user follows, used when Nexus
     * cannot be reached.
     */
    private val followed: FollowedPlaceSource? = null,
    private val offlineMode: () -> Boolean = { OfflineMode.on },
    private val localOsmEdits: StateFlow<Map<OsmId, LocalOsmEdit>>? = null,
    private val onLocalOsmEditCheck: ((OsmId, Map<String, String>?, KeptDetails?) -> Unit)? = null,
    private val localCreatedOsmPlaces: StateFlow<List<LocalCreatedOsmPlace>>? = null,
    private val fuelPrices: FuelPriceLookup? = null,
    private val chargerStatus: ChargerStatusLookup? = null,
) {
    private val _state = MutableStateFlow<PlacePageState?>(null)

    /** The open page, null when none is. */
    val state: StateFlow<PlacePageState?> = _state.asStateFlow()

    private var job: Job? = null
    private var moreJob: Job? = null
    private var localityJob: Job? = null
    private var websiteJob: Job? = null
    private var localEditsJob: Job? = null
    private var localCreatedJob: Job? = null
    private var fuelJob: Job? = null
    private var fuelLookupKey: String? = null
    private var chargerResolvedForOpen: Boolean = false

    /** Per Nexus resource and stream (replies vs embeds): how many items it has and how many were loaded. */
    private val postPages = mutableMapOf<PostStream, PageProgress>()

    /** Pre-fallback Tags, Posts, and date so followed-homeserver results never write into the cache as Nexus data. */
    private var beforeFollowed: SocialBeforeFollowed? = null

    private data class PostStream(
        val resourceId: String,
        val embeds: Boolean,
    )

    private data class PageProgress(
        val total: Int,
        val loaded: Int,
    )

    private data class PostPagesResult(
        val posts: List<PlacePost>,
        val failed: Boolean,
    )

    private data class SocialBeforeFollowed(
        val social: PlaceSocial?,
        val socialAt: Long?,
        val posts: List<PlacePost>,
    )

    /**
     * Opens the page of [place]; the same place again keeps what is loaded, its district and town
     * too (a search result's, when the same place is then tapped on the map). When [chargerStatusResolved]
     * or [initialChargerStatus] carries a 1-to-1 resolved search result, preserves it so unmatched
     * neighbors never steal a nearby NDW station.
     */
    fun open(
        place: PlaceRef,
        initialChargerStatus: LiveChargerStatus? = null,
        chargerStatusResolved: Boolean = false,
    ) {
        val resolvedStatus = initialChargerStatus != null || chargerStatusResolved
        val current = _state.value
        if (current != null &&
            current.place.uri == place.uri &&
            !(current.place.shortLinkUnfollowed && !place.shortLinkUnfollowed)
        ) {
            if (resolvedStatus) chargerResolvedForOpen = true
            if (current.place != place || (resolvedStatus && current.chargerStatus != initialChargerStatus)) {
                val locality = current.locality ?: current.place.locality
                val lookUp = locality == null && localityJob?.isActive != true && needsLocality(place)
                val matchCreated = localCreatedOsmPlaces?.value?.let { findMatchingCreatedPlace(place, it) }
                val targetOsm = place.osm ?: matchCreated?.osm
                val matchEdit = targetOsm?.let { localOsmEdits?.value?.get(it) }
                // Marked in the same update, as in [load]: a save meanwhile keeps no summary without the district and town.
                _state.value =
                    current.copy(
                        place = place,
                        locality = locality,
                        localityLoading = current.localityLoading || lookUp,
                        localCreatedOsmPlace = matchCreated,
                        localOsmEdit = matchEdit,
                        chargerStatus = if (resolvedStatus) initialChargerStatus else current.chargerStatus,
                    )
                if (lookUp) localityJob = scope.launch { loadLocality(place) }
                scope.launch { ensureParkingBoundariesLoaded(place) }
            }
            return
        }
        job?.cancel()
        moreJob?.cancel()
        localityJob?.cancel()
        websiteJob?.cancel()
        localEditsJob?.cancel()
        localCreatedJob?.cancel()
        fuelJob?.cancel()
        localityJob = null
        websiteJob = null
        localEditsJob = null
        localCreatedJob = null
        fuelJob = null
        fuelLookupKey = null
        chargerResolvedForOpen = resolvedStatus
        postPages.clear()
        beforeFollowed = null
        val initialCreated = localCreatedOsmPlaces?.value?.let { findMatchingCreatedPlace(place, it) }
        val initialEditOsm = place.osm ?: initialCreated?.osm
        _state.value =
            PlacePageState(
                place,
                viewer = viewer(),
                localOsmEdit = initialEditOsm?.let { localOsmEdits?.value?.get(it) },
                localCreatedOsmPlace = initialCreated,
                chargerStatus = initialChargerStatus,
            )
        if (localOsmEdits != null && (place.osm != null || localCreatedOsmPlaces != null)) {
            localEditsJob =
                scope.launch {
                    localOsmEdits.collect { edits ->
                        update(place) { state ->
                            val targetOsm = state.place.osm ?: state.localCreatedOsmPlace?.osm
                            val match = targetOsm?.let { edits[it] }
                            if (state.localOsmEdit == match) state else state.copy(localOsmEdit = match)
                        }
                    }
                }
        }
        if (localCreatedOsmPlaces != null) {
            localCreatedJob =
                scope.launch {
                    localCreatedOsmPlaces.collect { created ->
                        val match = findMatchingCreatedPlace(place, created)
                        update(place) { state ->
                            val targetOsm = state.place.osm ?: match?.osm
                            val editMatch = targetOsm?.let { localOsmEdits?.value?.get(it) }
                            if (state.localCreatedOsmPlace == match && state.localOsmEdit == editMatch) {
                                state
                            } else {
                                state.copy(localCreatedOsmPlace = match, localOsmEdit = editMatch)
                            }
                        }
                    }
                }
        }
        job = scope.launch { load(place) }
    }

    private fun findMatchingCreatedPlace(
        place: PlaceRef,
        created: List<LocalCreatedOsmPlace>,
    ): LocalCreatedOsmPlace? {
        val osm = place.osm
        if (osm != null) return created.lastOrNull { it.osm == osm }
        if (place.source != PlaceSource.Coordinates || !place.pinned || place.point == null) return null
        return created.lastOrNull { distanceMeters(it.point, place.point) <= 2.0 }
    }

    /** Closes the page. */
    fun close() {
        job?.cancel()
        moreJob?.cancel()
        localityJob?.cancel()
        websiteJob?.cancel()
        localEditsJob?.cancel()
        localCreatedJob?.cancel()
        fuelJob?.cancel()
        job = null
        localityJob = null
        websiteJob = null
        localEditsJob = null
        localCreatedJob = null
        fuelJob = null
        fuelLookupKey = null
        beforeFollowed = null
        _state.value = null
    }

    /**
     * Resolves a preview card for [websiteUrl] via Pinakes when the place's Details section comes into
     * view. Asked at most once per open page and skipped in Offline mode.
     */
    fun loadWebsitePreview(websiteUrl: String) {
        val current = _state.value ?: return
        if (current.isWebsitePreviewAsked(websiteUrl) || websitePreviewTarget(current) != websiteUrl) return
        if (offlineMode()) return
        val place = current.place
        update(place) { it.copy(websitePreviewAskedFor = websiteUrl) }
        websiteJob?.cancel()
        websiteJob =
            scope.launch {
                when (val answer = data.resolveWebsite(websiteUrl)) {
                    is SourceAnswer.Answered -> {
                        val preview = answer.value?.let { websitePreviewFromCard(websiteUrl, it) }
                        var changed = false
                        update(place) { state ->
                            if (websitePreviewTarget(state) == websiteUrl) {
                                changed = state.websitePreview != preview
                                state.copy(websitePreview = preview)
                            } else {
                                state
                            }
                        }
                        if (place.hasPubkyUri && changed) {
                            save(place, websiteUpdated = true)
                        }
                    }

                    SourceAnswer.Unreachable -> {}
                }
            }
    }

    /** Loads the next posts of the open page. */
    fun loadMorePosts() {
        val page = _state.value ?: return
        if (!page.morePosts || page.loadingMorePosts) return
        val viewer = viewer()
        update(page.place) { it.copy(loadingMorePosts = true) }
        moreJob =
            scope.launch {
                val result = morePostPages()
                update(page.place) {
                    val merged =
                        if (result.posts.isEmpty()) {
                            it.posts
                        } else {
                            (it.posts + result.posts).distinctBy { post -> post.uri }.sortedByDescending { post -> post.indexedAt }
                        }
                    it.copy(
                        posts = merged,
                        photos = merged.flatMap { post -> post.images }.distinctBy { photo -> photo.url },
                        morePosts = merged.isNotEmpty() && hasMorePosts(),
                        loadingMorePosts = false,
                        failed = if (result.failed) it.failed + PlacePart.Posts else it.failed - PlacePart.Posts,
                    )
                }
                if (result.posts.isNotEmpty()) loadPeople(page.place, result.posts.map { it.author } + listOfNotNull(viewer), viewer)
            }
    }

    /**
     * The district and town of a pinned place opened without them or an address (a map tap, a Pubky
     * pin, a saved place, a link), from the phone alone: also for typed coordinates.
     */
    private suspend fun loadLocality(place: PlaceRef) {
        val localities = localities ?: return
        val point = place.point?.takeIf { needsLocality(place) } ?: return
        try {
            val locality = withContext(io) { runCatching { localities.localityOf(place.osm, point, place.name) }.getOrNull() }
            update(place) { it.copy(locality = locality ?: it.locality, localityLoading = false) }
        } finally {
            update(place) { it.copy(localityLoading = false) }
        }
    }

    /** Whether the offline areas are asked for [place]'s district and town ([loadLocality]). */
    private fun needsLocality(place: PlaceRef): Boolean =
        localities != null && place.point != null && place.pinned && place.address == null && place.locality == null

    /**
     * The OSM details the offline areas keep for the element of a place whose card has none. Read before
     * the update that shows the card (or ends its loading), and set in it: the header holds the hours
     * line while the card loads ([holdsHoursLine]), and kept hours that came one update later would
     * take that line away and bring it back, raising the sheet's lowest stop after all.
     */
    private suspend fun keptDetailsOf(place: PlaceRef): KeptDetails? {
        val details = details ?: return null
        val osm = place.osm
        if (osm != null) return withContext(io) { runCatching { details.detailsOf(osm) }.getOrNull() }
        val overtureId = place.overtureId ?: return null
        return withContext(io) { runCatching { details.detailsOfOverture(overtureId, place.point) }.getOrNull() }
    }

    private suspend fun load(place: PlaceRef) {
        maybeLoadFuelPrices(place)
        // Coordinates the user typed or a pin dropped on the map never leave the phone (search's rule);
        // an Overture place with no Pubky URI has no shared target on Pinakes or Nexus either.
        if (place.source == PlaceSource.Coordinates || !place.hasPubkyUri) {
            val kept = if (place.source == PlaceSource.Overture) keptDetailsOf(place) else null
            // Marked at once, so a dropped pin's page does not offer "Dropped pin" alone as its summary to a save.
            update(place) { it.copy(keptDetails = kept, loading = emptySet(), localityLoading = needsLocality(place)) }
            if (kept != null) maybeLoadFuelPrices(place)
            ensureParkingBoundariesLoaded(place)
            if (place.source == PlaceSource.ChargerStatus) {
                loadChargerStatus(place, card = null, keptFacts = null)
            }
            loadLocality(place)
            return
        }
        val viewer = viewer()
        // Saved for another account (or signed in when the user now is not): nothing in it is theirs.
        val cached = cache?.let { withContext(io) { runCatching { it.read(place.uri) }.getOrNull() } }?.forViewer(viewer)
        // After the cache, so a saved street address is not replaced by the district and town for a moment;
        // marked in the same update, so the page never looks settled without them (a save keeps its summary).
        val lookUpLocality = cached?.card?.address == null && needsLocality(place)
        // A cached card without OSM details (or a transit stop card lacking vehicle tags) reads kept
        // details before Pinakes is asked again so the page lays out as it stays.
        val cachedCard = cached?.card
        val needKeptEarly =
            cachedCard != null &&
                (cachedCard.osmDetails() == null || needsKeptTransitFacts(place, cachedCard))
        val keptEarly = if (needKeptEarly) keptDetailsOf(place) else null
        if (cached != null) {
            val cachedKeptTransit =
                if (cachedCard.osmDetails() != null && needsKeptTransitFacts(place, cachedCard)) {
                    transitVehicleFacts(keptEarly?.facts)
                } else {
                    emptyMap()
                }
            update(place) {
                it.copy(
                    localityLoading = lookUpLocality,
                    card = cached.card,
                    keptDetails = keptEarly?.takeIf { cachedCard.osmDetails() == null } ?: it.keptDetails,
                    keptTransitFacts = cachedKeptTransit,
                    social = cached.social,
                    people = cached.people.associateBy { p -> p.id },
                    posts = cached.posts,
                    photos = cached.photos,
                    savedAt = cached.contentAt ?: cached.savedAt,
                    socialAt = cached.social?.let { cached.socialAt ?: cached.savedAt },
                    wikipedia = cached.wikipedia,
                    wikipediaAt = cached.wikipedia?.let { cached.wikipediaAt ?: cached.savedAt },
                    wikivoyage = cached.wikivoyage,
                    wikivoyageAt = cached.wikivoyage?.let { cached.wikivoyageAt ?: cached.savedAt },
                    mangroveReviews = cached.mangroveReviews,
                    mangroveAt = cached.mangroveReviews.takeIf { it.isNotEmpty() }?.let { cached.mangroveAt ?: cached.savedAt },
                    websitePreview = cached.websitePreview,
                )
            }
        }
        if (lookUpLocality) {
            if (cached == null) update(place) { it.copy(localityLoading = true) }
            localityJob = scope.launch { loadLocality(place) }
        }
        val answer = data.card(listOfNotNull(place.uri, place.osm?.url))
        val card = if (answer is SourceAnswer.Answered) answer.value else cached?.card
        // Only an OpenStreetMap element is read on demand: it is public, says nothing of the user, and
        // Pinakes makes a place card of it. A link the user had (a web page, a map link) is not given to Pinakes to fetch.
        val resolveLink = place.osm?.url?.takeIf { answer is SourceAnswer.Answered && answer.value == null }
        val activeCard = if (resolveLink != null) cachedCard else card
        val needKept = card.osmDetails() == null || needsKeptTransitFacts(place, card)
        val kept = if (needKept && !needKeptEarly) keptDetailsOf(place) else null
        val activeKept = keptEarly ?: kept
        val keptTransit =
            if (activeCard.osmDetails() != null && needsKeptTransitFacts(place, activeCard)) {
                transitVehicleFacts(activeKept?.facts)
            } else {
                emptyMap()
            }
        update(place) {
            when (answer) {
                // While Pinakes reads the place, a card from the cache stays, else the card's grey lines do.
                is SourceAnswer.Answered if resolveLink != null -> it

                is SourceAnswer.Answered -> it.copy(card = answer.value, loading = it.loading - PlacePart.Card)

                SourceAnswer.Unreachable -> it.copy(loading = it.loading - PlacePart.Card, failed = it.failed + PlacePart.Card)
            }.copy(
                keptDetails = if (activeCard.osmDetails() != null) null else activeKept ?: it.keptDetails,
                keptTransitFacts = keptTransit,
            )
        }
        val keptFacts = activeKept?.facts
        val checkedKept = needKeptEarly || needKept
        maybeLoadFuelPrices(place)
        if (resolveLink == null) {
            place.osm?.let { osm ->
                val freshCardFacts = if (answer is SourceAnswer.Answered) card?.facts else null
                onLocalOsmEditCheck?.invoke(osm, freshCardFacts, activeKept.takeIf { card.osmDetails() == null })
            }
        }
        coroutineScope {
            // Its tags and posts need no card: a link nobody referenced has none, and the place's own links are asked.
            if (resolveLink != null) {
                launch { loadResolved(place, resolveLink, activeKept) }
            } else {
                launch { loadGuides(place, card, keptFacts, checkedKept, clearIfEmpty = answer is SourceAnswer.Answered) }
                launch { loadChargerStatus(place, card, keptFacts) }
                launch { ensureParkingBoundariesLoaded(place) }
            }
            launch { loadSocial(place, card, viewer) }
        }
        save(place)
    }

    /**
     * The card Pinakes makes of [link] when asked to read it. None when it could not or did not answer,
     * also in place of one from the cache, as Pinakes no longer knows the place; Pinakes answered the
     * card read, so the page does not say Pubky details could not load.
     */
    private suspend fun loadResolved(
        place: PlaceRef,
        link: String,
        keptDetails: KeptDetails?,
    ) {
        val keptFacts = keptDetails?.facts
        val resolved = data.resolve(link)
        val card = (resolved as? SourceAnswer.Answered)?.value
        val resolvedHasOsm = card.osmDetails() != null
        update(place) { state ->
            val keptTransit =
                if (resolvedHasOsm && needsKeptTransitFacts(place, card)) {
                    transitVehicleFacts(keptFacts ?: state.keptDetails?.facts ?: state.keptTransitFacts)
                } else {
                    emptyMap()
                }
            state.copy(
                card = card,
                loading = state.loading - PlacePart.Card,
                keptDetails = if (resolvedHasOsm) null else keptDetails ?: state.keptDetails,
                keptTransitFacts = keptTransit,
            )
        }
        place.osm?.let { osm ->
            val freshCardFacts = if (resolved is SourceAnswer.Answered) card?.facts else null
            onLocalOsmEditCheck?.invoke(osm, freshCardFacts, keptDetails.takeIf { !resolvedHasOsm })
        }
        maybeLoadFuelPrices(place)
        coroutineScope {
            launch { loadGuides(place, card, keptFacts, checkedKept = true, clearIfEmpty = resolved is SourceAnswer.Answered) }
            launch { loadChargerStatus(place, card, keptFacts) }
            launch { ensureParkingBoundariesLoaded(place) }
        }
    }

    /**
     * Loads bundled country and (inside Switzerland) Swiss canton polygons off the main thread when
     * opening a car park, so [overnightSleepingRuleFor] resolves offline without blocking UI.
     */
    private suspend fun ensureParkingBoundariesLoaded(place: PlaceRef) {
        val current = _state.value?.takeIf { it.place.uri == place.uri } ?: return
        if (current.overnightSiteKind() != OsmSiteKind.Parking) return
        val point = current.place.point ?: current.card?.point ?: return
        val facts = current.parkingRuleFacts()
        val explicitCountry = explicitCountryCode(facts)
        val explicitCanton = explicitSwissCantonCode(facts)
        val needsCountries = explicitCountry == null
        val needsCantons =
            explicitCanton == null &&
                (explicitCountry == "CH" || (explicitCountry == null && SwissCantons.isNearSwitzerland(point)))
        if (!needsCountries && !needsCantons) return
        coroutineScope {
            if (needsCountries) launch { CountryLanguages.ensureLoaded(io) }
            if (needsCantons) launch { SwissCantons.ensureLoaded(io) }
        }
    }

    private suspend fun loadChargerStatus(
        place: PlaceRef,
        card: PlaceCardInfo?,
        keptFacts: Map<String, String>?,
    ) {
        if (chargerResolvedForOpen) return
        val lookup = chargerStatus ?: return
        val point = place.point ?: card?.point ?: return
        val facts = card?.facts ?: keptFacts ?: place.facts
        val isCharger =
            place.source == PlaceSource.ChargerStatus ||
                isChargingStation(category = place.category, osmCategory = card?.category, facts = facts)
        if (!isCharger) return
        val status = lookup.lookupForPlace(place.copy(point = point), facts) ?: return
        if (!chargerResolvedForOpen) {
            update(place) { it.copy(chargerStatus = status) }
        }
    }

    private fun maybeLoadFuelPrices(place: PlaceRef) {
        val lookup = fuelPrices ?: return
        val current = _state.value?.takeIf { it.place.uri == place.uri } ?: return
        val point = place.point ?: current.card?.point ?: return
        // Re-evaluate country-wide prices when OSM fuel:* tags later arrive from card or
        // kept details, while keeping matched station-level prices untouched.
        if (current.fuelPrices != null && !current.fuelPrices.isCountryWide) return
        val looksFuel =
            place.source == PlaceSource.FuelPrice ||
                isFuelStation(place.category, current.card?.category, current.osmFacts)
        if (!looksFuel) return
        val baseFacts = current.osmFacts ?: place.facts
        val cardIdentityFacts =
            current.card
                ?.facts
                ?.filterKeys { key ->
                    key.equals("brand", ignoreCase = true) ||
                        key.equals("brand:zh", ignoreCase = true) ||
                        key.equals("brand:en", ignoreCase = true) ||
                        key.equals("operator", ignoreCase = true) ||
                        key.equals("operator:zh", ignoreCase = true) ||
                        key.equals("operator:en", ignoreCase = true) ||
                        key.equals("name:zh", ignoreCase = true) ||
                        key.equals("name:en", ignoreCase = true) ||
                        key.equals("addr:country", ignoreCase = true)
                }.orEmpty()
        val facts = if (cardIdentityFacts.isEmpty()) baseFacts else baseFacts + cardIdentityFacts
        val fuelTagSig =
            to.pubky.maps.fuel
                .fuelTagSignature(facts)
        val addrCountry =
            to.pubky.maps.fuel
                .explicitFuelCountryCode(facts)
                .orEmpty()

        fun tagIgnoreCase(key: String): String =
            (facts[key] ?: facts.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value).orEmpty()
        val identitySig =
            listOf(
                tagIgnoreCase("brand"),
                tagIgnoreCase("brand:zh"),
                tagIgnoreCase("brand:en"),
                tagIgnoreCase("operator"),
                tagIgnoreCase("operator:zh"),
                tagIgnoreCase("operator:en"),
                tagIgnoreCase("name:zh"),
                tagIgnoreCase("name:en"),
            ).joinToString("|")
        val key = "${place.uri}|${current.card?.name ?: place.name}|$identitySig|${point.lat},${point.lon}|$addrCountry|$fuelTagSig"
        if (fuelLookupKey == key) return
        fuelLookupKey = key
        fuelJob?.cancel()
        val queryPlace =
            place.copy(
                name = current.card?.name ?: place.name,
                point = point,
                facts = facts,
            )
        fuelJob =
            scope.launch {
                val found = runCatching { lookup.lookupForPlace(queryPlace) }.getOrElse { return@launch }
                update(place) { state ->
                    when {
                        found != null -> state.copy(fuelPrices = found)
                        state.fuelPrices?.isCountryWide == true -> state.copy(fuelPrices = null)
                        else -> state
                    }
                }
            }
    }

    private suspend fun loadGuides(
        place: PlaceRef,
        card: PlaceCardInfo?,
        keptFacts: Map<String, String>?,
        checkedKept: Boolean,
        clearIfEmpty: Boolean,
    ) = coroutineScope {
        val lang = language()
        // When the card brought its own OSM Details, keptDetailsOf was skipped above so the card's
        // Details win as a whole; still read kept Wikimedia tags for About / Travel guide if needed.
        val facts = if (checkedKept) keptFacts else keptFacts ?: keptGuideFacts(place, card, lang)
        val wikiJob = launch { loadWikipedia(place, card, facts, lang, clearIfEmpty) }
        val mangroveJob = launch { loadMangrove(place, card, clearIfEmpty) }
        if (wikivoyageTargets(card, facts, lang).isEmpty()) {
            // No Wikidata or Wikivoyage link yet: Wikipedia's pageprops may bring a Wikidata id.
            wikiJob.join()
        }
        loadWikivoyage(place, card, facts, lang, clearIfEmpty)
        mangroveJob.join()
    }

    private suspend fun keptGuideFacts(
        place: PlaceRef,
        card: PlaceCardInfo?,
        lang: String,
    ): Map<String, String>? {
        if (wikipedia == null && wikivoyage == null) return null
        val preferred = normalizePhoneLanguage(lang)
        val hasPreferredWiki =
            wikipedia == null ||
                wikipediaTargets(card, null, lang).any { it is WikipediaTarget.Article && it.lang == preferred }
        val hasPreferredVoyage =
            wikivoyage == null ||
                wikivoyageTargets(card, null, lang).any { it is WikipediaTarget.Article && it.lang == preferred }
        if (hasPreferredWiki && hasPreferredVoyage) return null
        return keptDetailsOf(place)?.facts
    }

    /**
     * Wikipedia's introduction in the phone's language (else English), from the card's links or the
     * place's explicit OSM `wikipedia`/`wikidata` tag.
     */
    private suspend fun loadWikipedia(
        place: PlaceRef,
        card: PlaceCardInfo?,
        keptFacts: Map<String, String>?,
        lang: String,
        clearIfEmpty: Boolean,
    ) {
        val targets = wikipediaTargets(card, keptFacts, lang)
        if (targets.isEmpty()) {
            if (clearIfEmpty) update(place) { it.copy(wikipedia = null, wikipediaAt = null) }
            return
        }
        val source = wikipedia ?: return
        when (val answer = source.summary(targets, lang)) {
            is SourceAnswer.Answered -> {
                update(place) { state ->
                    if (keepCachedSummary(state.wikipedia, answer.value, lang)) {
                        state
                    } else {
                        state.copy(wikipedia = answer.value, wikipediaAt = null)
                    }
                }
            }

            SourceAnswer.Unreachable -> {}
        }
    }

    /**
     * Wikivoyage's travel guide introduction in the phone's language (else English), for towns,
     * districts, sights and places with an explicit Wikivoyage link or tag.
     */
    private suspend fun loadWikivoyage(
        place: PlaceRef,
        card: PlaceCardInfo?,
        keptFacts: Map<String, String>?,
        lang: String,
        clearIfEmpty: Boolean,
    ) {
        if (!isTravelGuidePlace(place, card, keptFacts)) {
            if (clearIfEmpty) update(place) { it.copy(wikivoyage = null, wikivoyageAt = null) }
            return
        }
        val wikibaseItem =
            _state.value
                ?.takeIf { it.place.uri == place.uri }
                ?.wikipedia
                ?.wikibaseItem
        val targets = wikivoyageTargets(card, keptFacts, lang, wikibaseItem)
        if (targets.isEmpty()) {
            if (clearIfEmpty) update(place) { it.copy(wikivoyage = null, wikivoyageAt = null) }
            return
        }
        val source = wikivoyage ?: return
        when (val answer = source.summary(targets, lang)) {
            is SourceAnswer.Answered -> {
                update(place) { state ->
                    if (keepCachedSummary(state.wikivoyage, answer.value, lang)) {
                        state
                    } else {
                        state.copy(wikivoyage = answer.value, wikivoyageAt = null)
                    }
                }
            }

            SourceAnswer.Unreachable -> {}
        }
    }

    private fun keepCachedSummary(
        cached: WikipediaSummary?,
        incoming: WikipediaSummary?,
        language: String,
    ): Boolean = cached != null && cached.lang == normalizePhoneLanguage(language) && incoming?.partialFallback == true

    /** Open reviews from Mangrove (`mangrove.reviews`), kept silent when empty or unreachable. */
    private suspend fun loadMangrove(
        place: PlaceRef,
        card: PlaceCardInfo?,
        clearIfEmpty: Boolean,
    ) {
        val subject = mangroveSubjectFor(place, card)
        if (subject == null) {
            if (clearIfEmpty) update(place) { it.copy(mangroveReviews = emptyList(), mangroveAt = null) }
            return
        }
        val source = mangrove ?: return
        when (val answer = source.reviews(subject, place.osm)) {
            is SourceAnswer.Answered -> {
                update(place) { it.copy(mangroveReviews = answer.value, mangroveAt = null) }
            }

            SourceAnswer.Unreachable -> {}
        }
    }

    /**
     * Reads cached Overnight card photo and Mangrove rating preview for [uri] from local storage
     * without making network calls.
     */
    suspend fun cachedOvernightPreview(uri: String): OvernightSpotExtras? {
        val snapshot =
            cache?.let {
                withContext(io) { runCatching { it.read(uri) }.getOrNull() }
            } ?: return null
        val photoUrl = snapshot.photos.firstOrNull()?.url ?: snapshot.card?.image ?: snapshot.websitePreview?.imageUrl
        val summary = mangroveStarSummary(snapshot.mangroveReviews)
        if (photoUrl == null && summary == null) return null
        return OvernightSpotExtras(
            photoUrl = photoUrl,
            stars = summary?.second,
            reviewCount = summary?.first ?: 0,
        )
    }

    /**
     * Fetches the 1.0–5.0 Mangrove star rating and review count for [place] on [io], distinguishing
     * a reachable answer with no rated reviews ([SourceAnswer.Answered] with `null`) from an
     * unreachable server ([SourceAnswer.Unreachable]).
     */
    suspend fun fetchMangroveRating(
        place: PlaceRef,
        card: PlaceCardInfo? = null,
    ): SourceAnswer<Pair<Int, Double>?> {
        val subject = mangroveSubjectFor(place, card) ?: return SourceAnswer.Answered(null, "")
        val source = mangrove ?: return SourceAnswer.Answered(null, "")
        return when (val answer = withContext(io) { source.reviews(subject, place.osm) }) {
            is SourceAnswer.Answered -> SourceAnswer.Answered(mangroveStarSummary(answer.value), answer.server)
            SourceAnswer.Unreachable -> SourceAnswer.Unreachable
        }
    }

    private fun mangroveStarSummary(reviews: List<MangroveReview>): Pair<Int, Double>? {
        val rated = reviews.mapNotNull { it.rating }
        if (rated.isEmpty()) return null
        val stars = rated.average().coerceIn(0.0, 100.0) / 25.0 + 1.0
        return rated.size to stars
    }

    /** Tags and counts of every link of the place, then its posts and photos, then the people in them. */
    private suspend fun loadSocial(
        place: PlaceRef,
        card: PlaceCardInfo?,
        viewer: String?,
    ) {
        val views =
            when (val answer = data.views(placeLinks(place, card), viewer)) {
                is SourceAnswer.Answered -> {
                    answer.value
                }

                SourceAnswer.Unreachable -> {
                    val links = placeLinks(place, card)
                    val keptSocial = kept?.let { withContext(io) { runCatching { it.socialOf(links) }.getOrNull() } }
                    val waitFollowed = viewer != null && followed != null
                    update(place) {
                        val newer = keptSocial?.takeIf { k -> it.social == null || (it.socialAt ?: 0) < k.fetchedAt }
                        it.copy(
                            social = newer?.social?.forViewer(viewer) ?: it.social,
                            socialAt = newer?.fetchedAt ?: it.socialAt,
                            loading =
                                if (waitFollowed) {
                                    it.loading
                                } else {
                                    it.loading - PlacePart.Social - PlacePart.Posts
                                },
                            failed = it.failed + PlacePart.Social + PlacePart.Posts,
                        )
                    }
                    if (!waitFollowed) return
                    val followedSocial = (followed.socialOf(links, viewer) as? SourceAnswer.Answered)?.value
                    val hasFollowed =
                        followedSocial != null && (followedSocial.social.tags.isNotEmpty() || followedSocial.posts.isNotEmpty())
                    update(place) {
                        if (hasFollowed) {
                            beforeFollowed = SocialBeforeFollowed(it.social, it.socialAt, it.posts)
                        }
                        it.copy(
                            social = mergeFollowedSocial(it.social, followedSocial?.social),
                            people = if (followedSocial == null) it.people else mergePeople(it.people, followedSocial.people),
                            posts = mergeFollowedPosts(it.posts, followedSocial?.posts.orEmpty()),
                            socialAt = if (hasFollowed && keptSocial == null && it.socialAt == null) null else it.socialAt,
                            followedFallback = hasFollowed,
                            loading = it.loading - PlacePart.Social - PlacePart.Posts,
                        )
                    }
                    return
                }
            }
        val social = mergeResourceViews(views)
        update(place) { it.copy(social = social, socialAt = null, loading = it.loading - PlacePart.Social) }
        views.filter { it.replies > 0 }.forEach {
            postPages[PostStream(it.id, embeds = false)] =
                PageProgress(total = it.replies, loaded = 0)
        }
        views.filter { it.embeds > 0 }.forEach { postPages[PostStream(it.id, embeds = true)] = PageProgress(total = it.embeds, loaded = 0) }

        val result = morePostPages()
        val fetched = result.posts.distinctBy { it.uri }.sortedByDescending { it.indexedAt }
        var shownPosts: List<PlacePost> = fetched
        update(place) {
            // When every stream answered, replace cached posts so deleted ones leave; on a partial
            // failure, keep cached posts together with whatever streams did answer.
            val merged =
                if (!result.failed) {
                    fetched
                } else {
                    (it.posts + fetched).distinctBy { post -> post.uri }.sortedByDescending { post -> post.indexedAt }
                }
            shownPosts = merged
            it.copy(
                posts = merged,
                photos = merged.flatMap { post -> post.images }.distinctBy { photo -> photo.url },
                morePosts = merged.isNotEmpty() && hasMorePosts(),
                loading = it.loading - PlacePart.Posts,
                failed = if (result.failed) it.failed + PlacePart.Posts else it.failed - PlacePart.Posts,
            )
        }
        loadPeople(place, social.tags.flatMap { it.taggers } + shownPosts.map { it.author } + listOfNotNull(viewer), viewer)
    }

    /**
     * The next page of replies and embeds of every stream that still has more. Streams that answer
     * advance their page so retries only ask failed or remaining streams again.
     */
    private suspend fun morePostPages(): PostPagesResult {
        val asked = postPages.filter { (_, page) -> page.loaded < page.total }
        if (asked.isEmpty()) return PostPagesResult(emptyList(), failed = false)
        val answers =
            coroutineScope {
                asked
                    .map { (stream, page) ->
                        val limit = if (stream.embeds) PHOTO_POSTS else POSTS_PAGE
                        async { stream to data.posts(stream.resourceId, embeds = stream.embeds, skip = page.loaded, limit = limit) }
                    }.awaitAll()
            }
        var anyFailed = false
        val collected =
            answers.flatMap { (stream, answer) ->
                when (answer) {
                    SourceAnswer.Unreachable -> {
                        anyFailed = true
                        emptyList()
                    }

                    is SourceAnswer.Answered -> {
                        val posts = answer.value
                        val page = asked.getValue(stream)
                        val limit = if (stream.embeds) PHOTO_POSTS else POSTS_PAGE
                        // An empty page means Nexus has no more (some were deleted or are not posts).
                        postPages[stream] = page.copy(loaded = if (posts.isEmpty()) page.total else page.loaded + limit)
                        posts
                    }
                }
            }
        return PostPagesResult(collected, failed = anyFailed)
    }

    private fun hasMorePosts(): Boolean = postPages.values.any { it.loaded < it.total }

    /** Names and pictures of [ids] not known yet. Optional: without them the page shows short keys. */
    private suspend fun loadPeople(
        place: PlaceRef,
        ids: List<String>,
        viewer: String?,
    ) {
        val known = _state.value?.people.orEmpty()
        val wanted = ids.distinct().filter { it !in known }
        if (wanted.isEmpty()) return
        val answer = data.people(wanted, viewer) as? SourceAnswer.Answered ?: return
        update(place) { it.copy(people = mergePeople(it.people, answer.value.associateBy { p -> p.id })) }
    }

    private suspend fun save(
        place: PlaceRef,
        websiteUpdated: Boolean = false,
    ) {
        val page = _state.value?.takeIf { it.place.uri == place.uri } ?: return
        // Nothing new to keep when every part failed and no fresh guide summary or website preview came in.
        if (page.failed.containsAll(listOf(PlacePart.Card, PlacePart.Social)) &&
            (page.wikipedia == null || page.wikipediaAt != null) &&
            (page.wikivoyage == null || page.wikivoyageAt != null) &&
            (page.mangroveReviews.isEmpty() || page.mangroveAt != null) &&
            !websiteUpdated
        ) {
            return
        }
        val now = clock.now().toEpochMilliseconds()
        val savedBefore = beforeFollowed?.takeIf { page.followedFallback }
        val socialToSave = if (savedBefore != null) savedBefore.social else page.social
        val socialAtToSave = if (savedBefore != null) savedBefore.socialAt else page.social?.let { page.socialAt ?: now }
        val postsToSave = if (savedBefore != null) savedBefore.posts else page.posts.take(POSTS_PAGE)
        val peopleToSave =
            if (savedBefore != null) {
                val keptIds =
                    buildSet {
                        socialToSave?.tags?.forEach { addAll(it.taggers) }
                        postsToSave.forEach { add(it.author) }
                        page.viewer?.let(::add)
                    }
                page.people
                    .filterKeys { it in keptIds }
                    .values
                    .toList()
            } else {
                page.people.values.toList()
            }
        val snapshot =
            PlaceSnapshot(
                uri = place.uri,
                card = page.card,
                social = socialToSave,
                people = peopleToSave,
                posts = postsToSave,
                photos = page.photos,
                // The cache keeps the newest; the parts shown from a saved or kept copy keep their dates, for
                // the offline note, and the tags' also to be compared with kept ones.
                savedAt = now,
                contentAt = page.savedAt?.takeIf { page.failed.any { it != PlacePart.Social } } ?: now,
                socialAt = socialAtToSave,
                viewer = page.viewer,
                wikipedia = page.wikipedia,
                wikipediaAt = page.wikipedia?.let { page.wikipediaAt ?: now },
                wikivoyage = page.wikivoyage,
                wikivoyageAt = page.wikivoyage?.let { page.wikivoyageAt ?: now },
                mangroveReviews = page.mangroveReviews,
                mangroveAt = page.mangroveReviews.takeIf { it.isNotEmpty() }?.let { page.mangroveAt ?: now },
                websitePreview = page.websitePreview,
            )
        cache?.let { withContext(io) { runCatching { it.write(snapshot) } } }
    }

    /**
     * Kept tags were read with no viewer: the [viewer]'s own are the ones they are listed under. Nexus
     * lists a few taggers per label, so on a label more people used the user's own can show as not theirs.
     */
    private fun PlaceSocial.forViewer(viewer: String?): PlaceSocial =
        if (viewer == null) this else copy(tags = tags.map { it.copy(mine = it.mine || viewer in it.taggers) })

    /** Applies [change] to the page of [place], if it is still the open one. */
    private fun update(
        place: PlaceRef,
        change: (PlacePageState) -> PlacePageState,
    ) = _state.update { if (it != null && it.place.uri == place.uri) change(it) else it }

    companion object {
        const val POSTS_PAGE = 20

        /** Embedding posts read for photos. */
        const val PHOTO_POSTS = 40

        /**
         * The links Nexus is asked about for [place]: the link the user had, its OSM element, the card's
         * own link and the links people referenced for it, the card's "Also on" links people
         * referenced (the other members of its Pinakes group: the same place on another service; not the
         * ones a source derived), then each member's own referenced spellings, at most 100. Pinakes names
         * the members and their spellings on the card, so the group's tags need no `/v1/groups` read.
         */
        fun placeLinks(
            place: PlaceRef,
            card: PlaceCardInfo?,
        ): List<String> {
            val members = card?.alsoOn?.filterNot { it.derived }.orEmpty()
            return (
                listOfNotNull(place.uri, place.osm?.url, card?.uri) + card?.refs.orEmpty() +
                    members.map { it.uri } + members.flatMap { it.refs }
            ).distinct()
                .take(100)
        }
    }
}

private fun mergeFollowedSocial(
    base: PlaceSocial?,
    followed: PlaceSocial?,
): PlaceSocial? {
    if (followed == null || followed.tags.isEmpty()) return base
    if (base == null) return followed
    val byLabel = base.tags.associateBy { it.label }.toMutableMap()
    for (tag in followed.tags) {
        val existing = byLabel[tag.label]
        byLabel[tag.label] =
            if (existing == null) {
                tag
            } else {
                val taggers = (existing.taggers + tag.taggers).distinct()
                existing.copy(
                    count = maxOf(existing.count, taggers.size),
                    taggers = taggers,
                    mine = existing.mine || tag.mine,
                )
            }
    }
    return base.copy(tags = byLabel.values.toList())
}

internal fun mergePeople(
    existing: Map<String, PlacePerson>,
    incoming: Map<String, PlacePerson>,
): Map<String, PlacePerson> {
    if (incoming.isEmpty()) return existing
    val merged = existing.toMutableMap()
    for ((id, person) in incoming) {
        val prev = merged[id]
        merged[id] =
            if (prev == null) {
                person
            } else {
                prev.copy(
                    name = person.name ?: prev.name,
                    avatarUrl = person.avatarUrl ?: prev.avatarUrl,
                    followed = prev.followed || person.followed,
                )
            }
    }
    return merged
}

private fun mergeFollowedPosts(
    base: List<PlacePost>,
    followed: List<PlacePost>,
): List<PlacePost> =
    if (followed.isEmpty()) {
        base
    } else {
        (followed + base).distinctBy { it.uri }.sortedByDescending { it.indexedAt }
    }
