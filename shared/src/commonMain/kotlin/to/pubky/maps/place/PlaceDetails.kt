package to.pubky.maps.place

import kotlinx.serialization.Serializable
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.geoPointOrNull

// What the place page shows about a place, each part from its own source. Plain data, so the page
// can be cached for offline reopening and screenshot without the network.

/** Where a card's image or description came from, and under which licence it is shown. */
@Serializable
data class PlaceCredit(
    /** `image` or `description`. */
    val field: String,
    val author: String?,
    val license: String?,
    val licenseUrl: String?,
    val sourceUrl: String,
    /** Who provided it (`wikimedia_commons`, `wikipedia`, `wikidata`, ...). */
    val provider: String,
)

/** The same place on another service ("Also on"). */
@Serializable
data class AlsoOnLink(
    val site: String,
    val uri: String,
    /** Found by a source (Wikidata names the official website), not referenced by anyone on Pubky. */
    val derived: Boolean,
    /**
     * The spellings of [uri] people referenced on Pubky (Pinakes' member `refs`, at most 5), so the page
     * reads the tags of this other member of the place's group under each of them. Empty on a derived link.
     */
    val refs: List<String> = emptyList(),
)

/** The schema.org type every place type comes from. */
private const val PLACE_TYPE = "Place"

/** The Pinakes card of a place: the link people referenced, read into a typed card. */
@Serializable
data class PlaceCardInfo(
    /** Pinakes' own id, for its routes (`/v1/resources/{id}/collections`). Never joined with Nexus. */
    val id: String,
    val uri: String,
    val name: String?,
    /** The schema.org type, e.g. `Museum`. */
    val type: String?,
    /** OpenStreetMap's `key/value` category, e.g. `tourism/museum`. */
    val category: String?,
    /** One line ("Heimplatz 1, 8001 Zürich"). */
    val address: String?,
    val lat: Double?,
    val lon: Double?,
    val description: String?,
    val image: String?,
    val credits: List<PlaceCredit>,
    /** The data licence notice to show with the card (OpenStreetMap's ODbL credit). */
    val attribution: String?,
    val alsoOn: List<AlsoOnLink>,
    /** The links people referenced that resolve to this card (ask Nexus by these). */
    val refs: List<String>,
    /** How many public collections hold the place. */
    val collections: Int,
    /** OpenStreetMap details, by OSM tag name (`opening_hours`, `phone`, ...). */
    val facts: Map<String, String>,
    /** The schema.org types from `Thing` down to [type], e.g. `Thing, Place, CivicStructure, Museum`. */
    val typePath: List<String> = emptyList(),
    /** When and where it takes place, for the card of an event whose start Pinakes read; null for any other card. */
    val event: CardEvent? = null,
    /** Website or publisher name reported by Pinakes (`site`), e.g. `"Hotel Schweizerhof Luzern"`; null when omitted. */
    val site: String? = null,
) {
    val point: GeoPoint? get() = if (lat != null && lon != null) geoPointOrNull(lat, lon) else null

    /**
     * Whether the card is of a place: its type is a schema.org Place, or it has a point on the map.
     * A card of a page that is something else (an article, a book) is not.
     */
    val isPlace: Boolean get() = PLACE_TYPE in typePath || type == PLACE_TYPE || point != null

    /** The credit for [field] (`image`, `description`), when Pinakes took it from another source. */
    fun credit(field: String): PlaceCredit? = credits.firstOrNull { it.field == field }
}

/** Who organises an event, as its Pinakes card read says. */
@Serializable
data class EventOrganizer(
    val name: String? = null,
    val url: String? = null,
)

/** When an event takes place, where, and whether it still does, as its Pinakes card read says. */
@Serializable
data class CardEvent(
    /** Its start, epoch milliseconds. */
    val startMillis: Long,
    /** Its end, epoch milliseconds; null when its page gives none. */
    val endMillis: Long? = null,
    /** It has days, not times: it starts at its first day's midnight and ends at the midnight after its last. */
    val allDay: Boolean = false,
    /** The zone its page tells its times in (`Europe/Zurich`); null when it names none. */
    val zone: String? = null,
    val status: EventStatus = EventStatus.Scheduled,
    /** Where it is held, as its page names it ("Hallenstadion", "Löwenstrasse 64"). */
    val venue: String? = null,
    /** Who organises it, as its page names them; null when its card gives neither name nor web link. */
    val organizer: EventOrganizer? = null,
)

/**
 * How an event stands, from Pinakes' `event_status` (schema.org's EventStatusType). A rescheduled one
 * is [Scheduled]: its card's times are the new ones.
 */
@Serializable
enum class EventStatus {
    Scheduled,
    Cancelled,

    /** Put off to a date not known yet: its card's times are the old ones. */
    Postponed,
    MovedOnline,
}

/** One label people put on the place, with who did. */
@Serializable
data class PlaceTag(
    val label: String,
    /** How many people used it (over every link of the place). */
    val count: Int,
    /** Some of them (Nexus lists a few per label), friends first once profiles are known. */
    val taggers: List<String>,
    /** The signed-in user used it. */
    val mine: Boolean,
)

/** The Pubky profile of someone who tagged or wrote about the place. */
@Serializable
data class PlacePerson(
    val id: String,
    val name: String?,
    /** Their profile picture as Nexus serves it; null when they have none. */
    val avatarUrl: String?,
    /** The signed-in user follows them. */
    val followed: Boolean,
)

/** A post about the place: a reply to it, or a post that embeds it. */
@Serializable
data class PlacePost(
    val uri: String,
    val author: String,
    val kind: String,
    val content: String,
    /** When Nexus indexed it, epoch milliseconds. */
    val indexedAt: Long,
    /** The image files it carries, as Nexus serves them. */
    val images: List<PlacePhoto>,
    /** Written on this phone and not sent yet (no connection). */
    val pending: Boolean = false,
)

/** A photo of the place, as Nexus serves the author's file. */
@Serializable
data class PlacePhoto(
    val author: String,
    /** The full-size file. */
    val url: String,
    /** A small variant for thumbnails. */
    val thumbnailUrl: String,
    /** Original Pubky attachment URI when known, so another Nexus server can be tried if one fails. */
    val attachment: String? = null,
)

/** An attached photo on a [MangroveReview]. */
@Serializable
data class MangroveReviewImage(
    val url: String,
    val label: String? = null,
)

/** One open review from Mangrove (`mangrove.reviews`), kept in the place cache. */
@Serializable
data class MangroveReview(
    val signature: String,
    /** Subject URI the review was written for (e.g. `geo:47.37,8.52?q=...&u=30`), for web links. */
    val subject: String,
    val author: String? = null,
    /** Rating on Mangrove's 0–100 scale (`rating / 25.0 + 1.0` on a 1–5 star scale), or null when unrated. */
    val rating: Int? = null,
    val opinion: String? = null,
    /** When the review was written, epoch milliseconds. */
    val writtenAtMillis: Long,
    /** SPDX licence identifier from the review (`CC-BY-4.0` when omitted). */
    val license: String = "CC-BY-4.0",
    val images: List<MangroveReviewImage> = emptyList(),
    val affiliated: Boolean = false,
    val generated: Boolean = false,
)

/** Pubky's social data about the place, from Nexus. */
@Serializable
data class PlaceSocial(
    val tags: List<PlaceTag>,
    /** Nexus' resource ids of the place's links, for its replies and embeds. */
    val resourceIds: List<String>,
    val replyCount: Int,
    val embedCount: Int,
)

/** Preview card resolved from a place's own website via Pinakes. */
@Serializable
data class WebsitePreview(
    val url: String,
    val siteName: String,
    val text: String? = null,
    val imageUrl: String? = null,
    val imageCredit: PlaceCredit? = null,
)

/** Everything the page showed, as cached for offline reopening. */
@Serializable
data class PlaceSnapshot(
    val uri: String,
    val card: PlaceCardInfo? = null,
    val social: PlaceSocial? = null,
    val people: List<PlacePerson> = emptyList(),
    val posts: List<PlacePost> = emptyList(),
    val photos: List<PlacePhoto> = emptyList(),
    /** When it was saved, epoch milliseconds: the cache keeps the newest. */
    val savedAt: Long = 0,
    /**
     * How old its card and posts are (epoch ms): the date of the saved copy they came from when a part
     * failed, else [savedAt]; null in copies saved before this field: [savedAt].
     */
    val contentAt: Long? = null,
    /**
     * When its tags and counts were fetched (epoch ms): [savedAt] when Nexus gave them, older when the
     * page showed saved or kept ones; null when it has no tags, or in copies saved before this field
     * ([savedAt]).
     */
    val socialAt: Long? = null,
    /**
     * Whose page it was (the signed-in user's pubky id, null signed out): their own tags and whom they
     * follow are true only for them.
     */
    val viewer: String? = null,
    /** Wikipedia article introduction cached for offline reopening; null when the place had none. */
    val wikipedia: WikipediaSummary? = null,
    /** When [wikipedia] was fetched (epoch ms); null when absent or in copies saved before this field ([savedAt]). */
    val wikipediaAt: Long? = null,
    /** Wikivoyage travel guide introduction cached for offline reopening; null when the place had none. */
    val wikivoyage: WikipediaSummary? = null,
    /** When [wikivoyage] was fetched (epoch ms); null when absent or in copies saved before this field ([savedAt]). */
    val wikivoyageAt: Long? = null,
    /** Open reviews from Mangrove cached for offline reopening; empty when absent. */
    val mangroveReviews: List<MangroveReview> = emptyList(),
    /** When [mangroveReviews] were fetched (epoch ms); null when empty or in older copies ([savedAt]). */
    val mangroveAt: Long? = null,
    /** Website preview card resolved from the place's own website via Pinakes; null when absent. */
    val websitePreview: WebsitePreview? = null,
) {
    /**
     * This snapshot as [viewer] may see it: for someone else (another account, or signed out), nothing
     * is theirs and they follow nobody.
     */
    fun forViewer(viewer: String?): PlaceSnapshot {
        if (viewer == this.viewer) return this
        return copy(
            social = social?.copy(tags = social.tags.map { it.copy(mine = false) }),
            people = people.map { it.copy(followed = false) },
            viewer = viewer,
        )
    }
}
